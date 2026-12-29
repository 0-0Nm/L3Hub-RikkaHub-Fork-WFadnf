package me.rerere.rikkahub.data.ai.tools

import android.content.Context
import android.util.Log
import kotlinx.serialization.json.*
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.rikkahub.service.NativeApprovals
import me.rerere.ai.core.Tool
import me.rerere.ai.provider.BuiltInTools
import me.rerere.ai.provider.Model
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.mcp.McpManager
import me.rerere.rikkahub.data.ai.tools.local.ASK_USER_TOOL_NAME
import me.rerere.rikkahub.data.ai.tools.local.LocalTools
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.files.FileFolders
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.ai.provider.ModelAbility
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.repository.MemoryRepository
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.data.repository.memoryId
import me.rerere.rikkahub.data.skills.SkillManager
import me.rerere.rikkahub.service.BackgroundShellManager
import java.io.File
import kotlin.uuid.Uuid

private const val TAG = "ChatToolFactory"

/**
 * 子任务保留原工具逐次审批策略。
 * `ask_user` 需要真人回答，子代理只能自己决定，这里直接给模型回一条提示。
 */
internal fun Tool.forSubAgent(): Tool {
    if (name == ASK_USER_TOOL_NAME) {
        return copy(
            needsApproval = { false },
            execute = {
                listOf(
                    UIMessagePart.Text(
                        "This is a sub-agent conversation, so there is no user to answer questions. Decide on your own from the information you already have and do not call ask_user."
                    )
                )
            },
        )
    }
    return this
}

private const val MAX_TOOL_OUTPUT_CHARS = 32 * 1024
private const val TOOL_OUTPUT_PREVIEW_CHARS = 4 * 1024

// 搜索结果的体积由用户设置的结果数决定，且结果列表 UI 与引用跳转都依赖完整的 JSON 结构，不参与截断
private val TOOLS_WITHOUT_OUTPUT_TRUNCATION = setOf("search_web")

internal fun shouldUseExternalWebSearch(assistant: Assistant, model: Model): Boolean {
    return assistant.enableWebSearch && BuiltInTools.Search !in model.tools
}

class InvalidMcpServerNamesException(val names: List<String>) :
    IllegalStateException("Invalid MCP server names: ${names.joinToString(", ")}")

/** Whether this request may expose the native conversation checklist. */
internal fun shouldExposeTodoTools(
    conversationId: Uuid?,
    assistant: Assistant,
    model: Model,
): Boolean = conversationId != null &&
    (assistant.allWorkspaceIds.isNotEmpty() || ModelAbility.TOOL in model.abilities)

/** Creates the complete tool set for one generation run, including approval resumption. */
class ChatToolFactory(
    private val context: Context,
    private val memoryRepository: MemoryRepository,
    private val conversationRepository: ConversationRepository,
    private val localTools: LocalTools,
    private val mcpManager: McpManager,
    private val skillManager: SkillManager,
    private val workspaceRepository: WorkspaceRepository,
    private val backgroundShellManager: BackgroundShellManager,
) {
    suspend fun createTools(
        settings: Settings,
        assistant: Assistant,
        model: Model,
        workspaceCwds: Map<String, String> = emptyMap(),
        conversationId: Uuid? = null,
        isSubAgentConversation: Boolean = false,
        backupRun: Uuid? = null,
        proposalOptions: Set<String> = emptySet(),
    ): List<Tool> {
        val workspaceTools = createWorkspaceTools(
            workspaceIds = assistant.allWorkspaceIds.map { it.toString() },
            workspaceRepository = workspaceRepository,
            cwds = workspaceCwds,
            conversationId = conversationId,
            planMode = assistant.planMode,
            executionPermission = assistant.executionPermission,
            backgroundShellManager = backgroundShellManager,
        )
        val tools = buildList<Tool> {
            if (assistant.enableMemory) {
                addAll(
                    buildMemoryTools(
                        repository = memoryRepository,
                        assistantId = assistant.memoryId,
                        allowWrite = assistant.enableMemoryWrite,
                    )
                )
            }
            if (shouldUseExternalWebSearch(assistant, model)) {
                addAll(createSearchTools(settings))
            }
            addAll(
                localTools.getTools(
                    // 被派发只决定会话关系，不授予向下派发权限。
                    options = assistant.localTools,
                    conversationId = conversationId,
                    assistants = settings.assistants,
                    dispatcher = assistant,
                )
            )
            if (conversationId != null && any { it.name == me.rerere.rikkahub.data.ai.tools.local.SUB_AGENT_TOOL_NAME }) {
                add(Tool(
                    name = "request_child_review",
                    description = "List pending Studio requests for one direct child. Supply request_id and exact tool to ask the user to review that existing single operation. Never grants permission or proves execution.",
                    parameters = { me.rerere.ai.core.InputSchema.Obj(buildJsonObject {
                        for (key in listOf("child", "request_id", "tool")) put(key, buildJsonObject { put("type", "string") })
                    }, listOf("child")) },
                    execute = { args ->
                        val obj = args.jsonObject
                        val summary = NativeApprovals.review(conversationId, obj["child"]?.jsonPrimitive?.content,
                            obj["request_id"]?.jsonPrimitive?.content, obj["tool"]?.jsonPrimitive?.content)
                        listOf(UIMessagePart.Text(summary))
                    },
                ))
            }
            if (assistant.enableRecentChatsReference) {
                addAll(createConversationTools(conversationRepository, assistant.id))
            }
            if (isSubAgentConversation && conversationId != null && proposalOptions.isNotEmpty() &&
                !assistant.planMode && assistant.executionPermission != me.rerere.rikkahub.data.model.ExecutionPermission.READ_ONLY &&
                ModelAbility.TOOL in model.abilities) add(workspaceProposalTool(proposalOptions))
            addAll(workspaceTools)
            if (conversationId != null && !isSubAgentConversation &&
                !assistant.planMode && ModelAbility.TOOL in model.abilities) {
                add(handoverDraftTool(conversationId, conversationRepository))
                if (relayPrefs(context).getInt("mode", 0) >= 1) {
                    add(handoverDraftTool(conversationId, conversationRepository, context.applicationContext))
                }
            }
            if (conversationId != null && backupRun != null && !isSubAgentConversation &&
                !assistant.planMode && ModelAbility.TOOL in model.abilities &&
                me.rerere.rikkahub.data.sync.DevelopmentBackup.enabled(context)
            ) {
                addAll(me.rerere.rikkahub.data.sync.DevelopmentBackup.tools(context, conversationId, backupRun))
            }
            // 原生清单只依赖会话和模型工具能力，不再要求绑定工作区；
            // 已有工作区会话保持原注册行为，未声明工具能力的模型不会被强制调用。
            if (conversationId != null && shouldExposeTodoTools(conversationId, assistant, model)) {
                addAll(createTodoTools(conversationRepository, conversationId))
            }
            if (assistant.enabledSkills.isNotEmpty()) {
                addAll(
                    createSkillTools(
                        enabledSkills = assistant.enabledSkills,
                        allSkills = skillManager.listSkills(),
                    )
                )
            }

            val mcpTools = mcpManager.getAllAvailableTools(assistant, settings)
            val invalidNames = mcpTools
                .map { it.second }
                .distinct()
                .filter { name -> name.isEmpty() || !name.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' } }
            if (invalidNames.isNotEmpty()) {
                throw InvalidMcpServerNamesException(invalidNames)
            }
            mcpTools.forEach { (serverId, serverName, tool) ->
                add(
                    Tool(
                        name = "mcp__${serverName}__${tool.name}",
                        description = tool.description ?: "",
                        parameters = { tool.inputSchema },
                        needsApproval = { tool.needsApproval },
                        execute = { mcpManager.callTool(settings.mcpServers.single { s -> s.id == serverId }, tool.name, it.jsonObject) },
                    )
                )
            }
        }
        // 过长的输出存成文件让模型用 shell 按需读取；没有 shell 时模型读不到文件，只能原样返回。
        // 文件放在本机, 只有本地 Rootfs 挂载了 /tool_outputs, 远程工作区同样读不到
        val canReadToolOutputs = workspaceTools.isNotEmpty() && assistant.allWorkspaceIds.any { workspaceId ->
            workspaceRepository.getById(workspaceId.toString())?.capabilities()?.rootfs == true
        }
        val truncated = if (canReadToolOutputs) tools.map(::withOutputTruncation) else tools
        return if (isSubAgentConversation) truncated.map { it.forSubAgent() } else truncated
    }

    private fun withOutputTruncation(tool: Tool): Tool {
        if (tool.name in TOOLS_WITHOUT_OUTPUT_TRUNCATION) return tool
        val execute = tool.execute
        return tool.copy(execute = { truncateOutput(execute(it)) })
    }

    private fun truncateOutput(output: List<UIMessagePart>): List<UIMessagePart> {
        val textParts = output.filterIsInstance<UIMessagePart.Text>()
        val totalChars = textParts.sumOf { it.text.length }
        if (totalChars <= MAX_TOOL_OUTPUT_CHARS) return output

        val fileName = "${Uuid.random()}.txt"
        Log.i(TAG, "truncateOutput: saving $totalChars chars to $fileName")
        val fullText = textParts.joinToString("\n") { it.text }
        val outputDir = File(context.filesDir, FileFolders.TOOL_OUTPUTS).apply { mkdirs() }
        File(outputDir, fileName).writeText(fullText)

        return listOf(
            UIMessagePart.Text(
                buildString {
                    appendLine("[Tool output truncated: $totalChars characters total]")
                    appendLine("Full output saved to: /tool_outputs/$fileName")
                    appendLine("Use shell to read: `cat /tool_outputs/$fileName`")
                    appendLine("Use shell to search: `grep \"pattern\" /tool_outputs/$fileName`")
                    appendLine()
                    append(fullText.take(TOOL_OUTPUT_PREVIEW_CHARS))
                }
            )
        ) + output.filter { it !is UIMessagePart.Text }
    }
}

// Declaration only: even a direct executor or generic approval cannot submit a request.
internal fun workspaceProposalTool(options: Set<String>): Tool {
    val mapping = me.rerere.rikkahub.data.agentlab.AlbpMcp.proposalCapabilities(options)
    fun choices(values: Collection<String>) = buildJsonObject {
        put("type", "string")
        putJsonArray("enum") { values.distinct().sorted().forEach { add(it) } }
    }
    fun selection(values: Collection<String>) = buildJsonObject {
        put("type", "array"); put("minItems", 1); put("uniqueItems", true); put("items", choices(values))
    }
    val fields = buildJsonObject {
        put("workspace_type", choices(listOf("TEXT")))
        putJsonObject("reason") { put("type", "string"); put("minLength", 1); put("maxLength", 1024) }
        putJsonObject("duration_ms") { put("type", "integer"); put("minimum", 1); put("maximum", 28800000) }
        putJsonObject("allow_rebind") { put("type", "boolean") }
        put("requested_operations", selection(mapping.keys))
        put("requested_capabilities", selection(mapping.values))
    }
    return Tool(name = "workspace_request",
        description = "Propose your own new TEXT workspace if needed. Call alone, once. Only intent; no IDs or grants. " +
            "Use the exact capability union for chosen operations: $mapping. Reason <=1024 UTF-8 bytes. " +
            "Local preview only. User confirmation to submit and separate USER approval required. Never retry.",
        parameters = { me.rerere.ai.core.InputSchema.Obj(buildJsonObject {
            putJsonObject("intent") {
                put("type", "object"); put("additionalProperties", false); put("properties", fields)
                putJsonArray("required") { fields.keys.forEach { add(it) } }
            }
        }, listOf("intent")) }, execute = { error("Native preview only") })
}
