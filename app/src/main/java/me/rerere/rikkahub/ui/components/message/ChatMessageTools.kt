package me.rerere.rikkahub.ui.components.message

import me.rerere.rikkahub.data.chat.QuestionDrafts
import android.content.res.Configuration

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import me.rerere.rikkahub.data.chat.QuestionDraft
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessagePart
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.BubbleChatQuestion
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Notification01
import me.rerere.hugeicons.stroke.Tick01
import me.rerere.hugeicons.stroke.Tools
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.guidanceText
import me.rerere.rikkahub.data.ai.todoReminderText
import me.rerere.rikkahub.data.ai.tools.local.ASK_USER_TOOL_NAME
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.ui.components.message.tools.DefaultToolPreview
import me.rerere.rikkahub.ui.components.message.tools.LocalToolDetailHost
import me.rerere.rikkahub.ui.components.message.tools.ToolDetailRequest
import me.rerere.rikkahub.ui.components.message.tools.ToolUIContext
import me.rerere.rikkahub.ui.components.message.tools.ToolUIRegistry
import me.rerere.rikkahub.ui.components.richtext.ZoomableAsyncImage
import me.rerere.rikkahub.ui.components.ui.ChainOfThoughtScope
import me.rerere.rikkahub.ui.components.ui.shadow.FilledTonalButton
import me.rerere.rikkahub.ui.components.ui.shadow.FilledTonalIconButton
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.modifier.shimmer
import me.rerere.rikkahub.ui.terminal.TextButton
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.ui.components.AnimatedAlertDialog
import me.rerere.ui.components.DotLoading
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.DurationUnit

@Composable
fun ChainOfThoughtScope.ChatMessageServerToolStep(tool: UIMessagePart.ServerTool, live: Boolean = false) {
    val loading = live && !tool.isFinished
    ChainOfThoughtStep(
        icon = {
            if (loading) {
                DotLoading(size = 10.dp)
            } else {
                Icon(
                    imageVector = HugeIcons.Tools,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = LocalContentColor.current.copy(alpha = 0.7f),
                )
            }
        },
        label = {
            Text(
                text = stringResource(R.string.chat_message_tool_call_generic, tool.toolName),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.shimmer(isLoading = loading),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        },
    )
}

/** 发给模型的运行时通知，例如后台命令结束；展开后显示发给模型的原文 */
@Composable
fun ChainOfThoughtScope.ChatMessageNoticeStep(notice: UIMessagePart.Notice) {
    ChainOfThoughtStep(
        icon = {
            Icon(
                imageVector = HugeIcons.Notification01,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = LocalContentColor.current.copy(alpha = 0.7f),
            )
        },
        label = {
            Text(
                text = notice.title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.secondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        },
        content = {
            Text(
                text = notice.text,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
    )
}

/** 应用注入的引导：模型看到的是工具结果，界面上是一张提示卡片 */
@Composable
fun ChainOfThoughtScope.GuidanceToolStep(text: String) {
    ChainOfThoughtStep(
        icon = {
            Icon(
                imageVector = HugeIcons.Notification01,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = LocalContentColor.current.copy(alpha = 0.7f),
            )
        },
        label = {
            Text(
                text = stringResource(R.string.guidance_tool_label),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.secondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        },
        content = {
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
    )
}

/** 应用注入的任务清单：每次清单变动后在工具间隙补一份 */
@Composable
fun ChainOfThoughtScope.TodoReminderToolStep(text: String) {
    ChainOfThoughtStep(
        icon = {
            Icon(
                imageVector = HugeIcons.Tick01,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = LocalContentColor.current.copy(alpha = 0.7f),
            )
        },
        label = {
            Text(
                text = stringResource(R.string.todo_reminder_tool_label),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.secondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        },
        content = {
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
    )
}

@Composable
fun ChainOfThoughtScope.ChatMessageToolStep(
    messageKey: String,
    tool: UIMessagePart.Tool,
    loading: Boolean = false,
    assistant: Assistant? = null,
    onToolApproval: ((toolCallId: String, approved: Boolean, reason: String) -> Unit)? = null,
    onToolAnswer: ((toolCallId: String, answer: String) -> Unit)? = null,
) {
    // 引导和任务清单是应用注入的合成工具调用：模型没有真的调用过它们，
    // 走下面的通用渲染会显示成一个不存在的工具，这里单独画成提示卡片
    tool.guidanceText()?.let { text ->
        GuidanceToolStep(text = text)
        return
    }
    tool.todoReminderText()?.let { text ->
        TodoReminderToolStep(text = text)
        return
    }

    // ask_user 是交互式问答流程, 不走注册式渲染框架
    if (tool.toolName == ASK_USER_TOOL_NAME) {
        val focus = LocalAskFocus409.current
        key(focus?.conversationId, messageKey, tool.toolCallId, tool.isPending) {
            AskUserToolStep(tool, loading, onToolAnswer, onToolApproval, focus, messageKey)
        }
        return
    }

    val renderer = remember(tool.toolName) { ToolUIRegistry.resolve(tool.toolName) }
    val outputJson = remember(tool) {
        if (tool.isExecuted) {
            runCatching {
                JsonInstant.parseToJsonElement(
                    tool.output.filterIsInstance<UIMessagePart.Text>().joinToString("\n") { it.text }
                )
            }.getOrNull()
        } else {
            null
        }
    }
    // 输出不是 JSON (例如超长被截断后只剩文本预览) 时, 定制渲染器读不到任何字段, 详情改用默认渲染展示原文
    val outputUnparsable = tool.isExecuted && outputJson == null
    val context = remember(tool, loading, assistant) {
        ToolUIContext(
            tool = tool,
            arguments = tool.inputAsJson(),
            content = if (tool.isExecuted) outputJson ?: JsonObject(emptyMap()) else null,
            loading = loading,
            assistant = assistant,
        )
    }

    val displaySetting = LocalSettings.current.displaySetting
    // 横屏时详情交给聊天页的右侧看板；没有宿主（或竖屏）就还是弹 BottomSheet
    val toolDetailHost = LocalToolDetailHost.current
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    var showResult by remember { mutableStateOf(false) }
    var showDenyDialog by remember { mutableStateOf(false) }
    var expanded by remember(tool.toolCallId, displaySetting.showToolCallOutput) {
        mutableStateOf(displaySetting.showToolCallOutput)
    }
    val isPending = tool.isPending
    val isDenied = tool.approvalState is ToolApprovalState.Denied
    val images = tool.output.filterIsInstance<UIMessagePart.Image>()
    val duration = rememberToolDuration(tool, loading)

    // 摘要由注册的渲染器决定; 图片输出与拒绝原因为所有工具通用
    val hasExtraContent = renderer.hasSummary(context) || isDenied || images.isNotEmpty()

    ControlledChainOfThoughtStep(
        expanded = expanded,
        onExpandedChange = { expanded = it },
        icon = {
            if (loading) {
                DotLoading(
                    size = 10.dp
                )
            } else {
                Icon(
                    imageVector = renderer.icon(context),
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = LocalContentColor.current.copy(alpha = 0.7f)
                )
            }
        },
        label = {
            Text(
                text = renderer.title(context),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.shimmer(isLoading = loading),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        },
        extra = if (isPending && onToolApproval != null) {
            {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilledTonalIconButton(
                        onClick = { showDenyDialog = true },
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(
                            imageVector = HugeIcons.Cancel01,
                            contentDescription = stringResource(R.string.chat_message_tool_deny),
                            modifier = Modifier.size(14.dp)
                        )
                    }
                    Text("会话页顶部查看待批", style = MaterialTheme.typography.labelSmall,
                        maxLines = 1, color = MaterialTheme.colorScheme.primary)
                }
            }
        } else if (duration != null && duration >= 100.milliseconds) {
            {
                Text(
                    text = duration.toString(DurationUnit.SECONDS, 1),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.shimmer(isLoading = loading),
                )
            }
        } else {
            null
        },
        onClick = {
            if (landscape && toolDetailHost != null) {
                toolDetailHost.request = ToolDetailRequest(
                    context = context,
                    renderer = renderer,
                    outputUnparsable = outputUnparsable,
                )
            } else {
                showResult = true
            }
        },
        content = if (hasExtraContent) {
            {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    renderer.Summary(context)
                    if (images.isNotEmpty()) {
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.wrapContentWidth(),
                        ) {
                            items(images) { image ->
                                ZoomableAsyncImage(
                                    model = image.url,
                                    contentDescription = null,
                                    modifier = Modifier
                                        .height(64.dp)
                                        .wrapContentWidth(),
                                )
                            }
                        }
                    }
                    if (isDenied) {
                        val reason = (tool.approvalState as ToolApprovalState.Denied).reason
                        Text(
                            text = stringResource(R.string.chat_message_tool_denied) +
                                if (reason.isNotBlank()) ": $reason" else "",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        } else {
            null
        },
    )

    if (showDenyDialog && onToolApproval != null) {
        ToolDenyReasonDialog(
            onDismiss = { showDenyDialog = false },
            onConfirm = { reason ->
                showDenyDialog = false
                onToolApproval(tool.toolCallId, false, reason)
            }
        )
    }

    if (showResult) {
        ModalBottomSheet(
            sheetState = rememberBottomSheetState(
                initialValue = SheetValue.Hidden,
                enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
            ),
            onDismissRequest = { showResult = false },
            content = {
                if (outputUnparsable) {
                    DefaultToolPreview(context = context)
                } else {
                    renderer.Preview(
                        context = context,
                        onDismissRequest = { showResult = false },
                    )
                }
            },
        )
    }
}

/**
 * 工具执行耗时；执行中随时间刷新，没有计时（拒绝、问答、旧消息）时为 null
 */
@Composable
private fun rememberToolDuration(tool: UIMessagePart.Tool, loading: Boolean): Duration? {
    val startedAt = tool.startedAt
    val finishedAt = tool.finishedAt
    val running = loading && tool.isExecutingStep()
    val now by produceState(Clock.System.now(), running, startedAt) {
        while (running) {
            value = Clock.System.now()
            delay(500)
        }
    }
    return when {
        startedAt == null -> null
        finishedAt != null -> finishedAt - startedAt
        running -> now - startedAt
        else -> null
    }
}

internal data class AskFocus409(
    val conversationId: String,
    val callId: String,
    val showChat: Boolean,
    val inlineVisible: androidx.compose.runtime.MutableState<Boolean>,
    val turns: List<me.rerere.rikkahub.service.AskTurn>,
    val resolve: (me.rerere.rikkahub.service.AskTurn, String?, String) -> Unit,
    val toggle: () -> Unit,
)

internal val LocalAskFocus409 = staticCompositionLocalOf<AskFocus409?> { null }

private data class AskAnswer409(
    val field: TextFieldValue = TextFieldValue(),
    val selected: Set<String> = emptySet(),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChainOfThoughtScope.AskUserToolStep(
    tool: UIMessagePart.Tool,
    loading: Boolean,
    onToolAnswer: ((toolCallId: String, answer: String) -> Unit)?,
    onToolApproval: ((String, Boolean, String) -> Unit)?,
    focus: AskFocus409?,
    messageKey: String,
) {
    val isPending = tool.isPending
    val isAnswered = tool.approvalState is ToolApprovalState.Answered
    val arguments = tool.inputAsJson()

    // Parse questions from arguments
    val questions = remember(arguments) {
        runCatching {
            arguments.jsonObject["questions"]?.jsonArray?.map { q ->
                val obj = q.jsonObject
                AskUserQuestion(
                    id = obj["id"]?.jsonPrimitive?.contentOrNull ?: "",
                    question = obj["question"]?.jsonPrimitive?.contentOrNull ?: "",
                    options = obj["options"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: emptyList(),
                    selectionType = obj["selection_type"]?.jsonPrimitive?.contentOrNull ?: "text"
                )
            } ?: emptyList()
        }.getOrElse { emptyList() }
    }

    val store = QuestionDrafts.prefs(LocalContext.current)
    val call = focus?.conversationId?.takeIf { it.isNotBlank() && tool.toolCallId.isNotBlank() }
        ?.let { QuestionDrafts.key(it, messageKey, tool.toolCallId) }
    val candidates = focus?.turns.orEmpty().filter { it.key == messageKey && it.tool == tool }
    val turn = candidates.singleOrNull() ?: candidates.singleOrNull { it.tool === tool }
    val matchingFocus = focus?.takeIf { turn?.current == true && call != null && it.callId == tool.toolCallId }
    val validIds = questions.isNotEmpty() && questions.all { it.id.isNotBlank() } &&
        questions.distinctBy { it.id }.size == questions.size
    var answers by remember(call, questions, isPending) {
        val restored = if (isPending && validIds && call != null) {
            QuestionDrafts.decode(store.getString(call, null)).associateBy { it.id }
        } else emptyMap()
        mutableStateOf(questions.mapNotNull { q ->
            restored[q.id]?.let { row ->
                q to AskAnswer409(TextFieldValue(row.text, TextRange(row.start, row.end)),
                    row.selected.filter { it in q.options }.toSet())
            }
        }.toMap())
    }
    fun update(q: AskUserQuestion, answer: AskAnswer409) {
        val old = answers[q]
        answers = answers + (q to answer)
        if (call == null || !isPending || !validIds) return
        if (old?.field?.text == answer.field.text && old?.field?.selection == answer.field.selection &&
            old?.selected == answer.selected) return
        val raw = QuestionDrafts.encode(answers.map { (question, a) ->
            QuestionDraft(question.id, a.field.text, a.field.selection.start, a.field.selection.end, a.selected.toList())
        })
        // Update the process snapshot immediately; disk writes are asynchronous.
        store.edit().putString(call, raw).apply()
    }
    var confirmCancel by remember(call, turn) { mutableStateOf(false) }
    if (confirmCancel && isPending && onToolApproval != null) {
        ToolDenyReasonDialog(
            onDismiss = { confirmCancel = false },
            onConfirm = { reason ->
                confirmCancel = false
                if (turn != null) focus?.resolve?.invoke(turn, null, reason)
            },
        )
    }

    val firstQuestion = questions.firstOrNull()?.question ?: "..."

    var expanded by remember { mutableStateOf(true) }

    ControlledChainOfThoughtStep(
        expanded = expanded,
        onExpandedChange = { expanded = it },
        icon = {
            if (loading) {
                DotLoading(size = 10.dp)
            } else {
                Icon(
                    imageVector = HugeIcons.BubbleChatQuestion,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = LocalContentColor.current.copy(alpha = 0.7f)
                )
            }
        },
        label = {
            Text(
                text = if (questions.size <= 1) firstQuestion else stringResource(
                    R.string.chat_message_tool_ask_questions,
                    questions.size
                ),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.shimmer(isLoading = loading),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        },
        content = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                questions.forEachIndexed { index, q ->
                    val answer = answers[q] ?: AskAnswer409()
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = q.question,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )

                        if (isPending && onToolAnswer != null && validIds) {
                            if (q.options.isNotEmpty()) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    q.options.forEach { option ->
                                        val selectedOptions = answer.selected
                                        FilterChip(
                                            selected = if (q.selectionType == "multi") {
                                                option in selectedOptions
                                            } else {
                                                answer.field.text == option
                                            },
                                            onClick = {
                                                val current = answers[q] ?: AskAnswer409()
                                                if (q.selectionType == "multi") {
                                                    val options = current.selected
                                                    update(q, current.copy(selected =
                                                        if (option in options) options - option else options + option
                                                    ))
                                                } else {
                                                    update(q, current.copy(field = TextFieldValue(
                                                        option, TextRange(option.length)
                                                    )))
                                                }
                                            },
                                            label = {
                                                Text(
                                                    text = option,
                                                    style = MaterialTheme.typography.labelSmall,
                                                )
                                            },
                                        )
                                    }
                                }
                            }

                            key(index, q) {
                                AskUserAnswerField(
                                    question = q.question,
                                    value = answer.field,
                                    onValueChange = { field ->
                                        update(q, (answers[q] ?: AskAnswer409()).copy(field = field))
                                    },
                                )
                            }
                        } else if (isAnswered) {
                            // Show the user's answer
                            val answeredState = tool.approvalState as ToolApprovalState.Answered
                            val answerJson = runCatching {
                                JsonInstant.parseToJsonElement(answeredState.answer)
                            }.getOrNull()
                            val answerText = answerJson?.jsonObject?.get("answers")
                                ?.jsonObject?.get(q.id)?.jsonPrimitive?.contentOrNull
                                ?: answeredState.answer
                            Text(
                                text = answerText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }

                if (isPending && onToolAnswer != null) {
                    if (turn?.current != true) {
                        Text("旧提问或调用冲突：不能续答。取消只关闭这一项，不会发送答案。", color = MaterialTheme.colorScheme.error)
                    }
                    if (!validIds) {
                        Text("问题 ID 缺失或重复，请取消后重试", color = MaterialTheme.colorScheme.error)
                    }
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (onToolApproval != null) {
                            TextButton(enabled = turn != null, onClick = { confirmCancel = true }) {
                                Text(stringResource(R.string.cancel))
                            }
                        }
                        if (matchingFocus != null) {
                            val visible = matchingFocus.inlineVisible
                            DisposableEffect(visible) {
                                onDispose { visible.value = false }
                            }
                            androidx.compose.foundation.layout.Box(Modifier.onGloballyPositioned { coords ->
                                val bounds = coords.boundsInWindow()
                                visible.value = bounds.width > 0f && bounds.height >= coords.size.height * 0.5f
                            }) {
                                TextButton(onClick = matchingFocus.toggle) {
                                    Text(if (matchingFocus.showChat) "收起" else "聊天")
                                }
                            }
                        }
                        FilledTonalButton(
                            onClick = {
                                val answerPayload = buildJsonObject {
                                    put("answers", buildJsonObject {
                                        questions.forEach { q ->
                                            when (q.selectionType) {
                                                "multi" -> put(q.id, JsonPrimitive(
                                                    (answers[q]?.selected.orEmpty().toList() +
                                                        listOfNotNull(answers[q]?.field?.text?.takeIf { it.isNotBlank() }))
                                                        .joinToString(", ")
                                                ))
                                                else -> put(q.id, JsonPrimitive(answers[q]?.field?.text.orEmpty()))
                                            }
                                        }
                                    })
                                }
                                if (turn != null) focus?.resolve?.invoke(turn, answerPayload.toString(), "")
                            },
                            enabled = turn?.current == true && validIds && questions.all { q ->
                                !answers[q]?.field?.text.isNullOrBlank() ||
                                    (q.selectionType == "multi" && !answers[q]?.selected.isNullOrEmpty())
                            },
                        ) {
                            Icon(
                                imageVector = HugeIcons.Tick01,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = stringResource(R.string.chat_message_tool_submit),
                                modifier = Modifier.padding(start = 4.dp),
                            )
                        }
                    }
                }
            }
        },
    )
}

@Composable
private fun AskUserAnswerField(
    question: String,
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
) {
    var fullscreen by remember(question) { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    Column(modifier = Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = value,
            onValueChange = { if (!fullscreen) onValueChange(it) },
            modifier = Modifier.fillMaxWidth(),
            textStyle = MaterialTheme.typography.bodyMedium,
            minLines = 4,
            maxLines = 10,
        )
        TextButton(
            onClick = {
                fullscreen = true
                onValueChange(value.copy(composition = null))
                focusManager.clearFocus()
            },
            modifier = Modifier.align(Alignment.End),
        ) {
            Text(stringResource(R.string.text_area_fullscreen_edit))
        }
    }

    if (fullscreen) {
        val closeEditor = {
            fullscreen = false
            onValueChange(value.copy(composition = null))
        }
        Dialog(
            onDismissRequest = closeEditor,
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
        ) {
            Surface(modifier = Modifier.fillMaxSize()) {
                BoxWithConstraints(
                    modifier = Modifier.fillMaxSize().safeDrawingPadding().imePadding()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    val questionLimit = maxHeight * 0.35f
                    Column(modifier = Modifier.fillMaxSize()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = question,
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f).heightIn(max = questionLimit)
                                    .verticalScroll(rememberScrollState()),
                            )
                            TextButton(onClick = closeEditor) {
                                Text(stringResource(R.string.chat_message_collapse_content))
                            }
                        }
                        val editorFocus = remember { FocusRequester() }
                        LaunchedEffect(editorFocus) { editorFocus.requestFocus() }
                        OutlinedTextField(
                            value = value,
                            onValueChange = { if (fullscreen) onValueChange(it) },
                            modifier = Modifier.padding(top = 8.dp).fillMaxWidth().weight(1f)
                                .focusRequester(editorFocus),
                            textStyle = MaterialTheme.typography.bodyLarge,
                            singleLine = false,
                        )
                    }
                }
            }
        }
    }
}

private data class AskUserQuestion(
    val id: String,
    val question: String,
    val options: List<String>,
    val selectionType: String = "text", // "text" | "single" | "multi"
)

@Composable
private fun ToolDenyReasonDialog(
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var reason by remember { mutableStateOf("") }

    AnimatedAlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(stringResource(R.string.chat_message_tool_deny_dialog_title))
        },
        text = {
            OutlinedTextField(
                value = reason,
                onValueChange = { reason = it },
                label = { Text(stringResource(R.string.chat_message_tool_deny_dialog_hint)) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = false,
                minLines = 2,
                maxLines = 4
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(reason) }) {
                Text(stringResource(R.string.chat_message_tool_deny))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(android.R.string.cancel))
            }
        }
    )
}

internal fun UIMessagePart.Tool.isExecutingStep() = !isExecuted && startedAt != null && finishedAt == null &&
    (approvalState == ToolApprovalState.Auto || approvalState == ToolApprovalState.Approved)

// Only fixed local identifiers, never renderer.title(context), arguments or a remote tool name.
private val stepLabels = listOf(
    "search_web", "get_time_info", "eval_javascript", "chart_display", "calendar_query", "calendar_create",
    "clipboard_tool", "get_screen_time", "phone_use", "dispatch_sub_agent", "await_sub_agent", "text_to_speech",
    "memory_read", "memory_write", "memory_list", "memory_append", "memory_str_replace", "memory_delete",
    "todo_read", "todo_write", "todo_update", "todo_append", "todo_edit", "use_skill",
    "conversation_search", "conversation_read", "recent_chats", "web_search", "scrape_web", "request_child_review",
    "workspace_read_file", "workspace_write_file", "workspace_edit_file", "workspace_apply_patch",
    "workspace_list", "workspace_glob", "workspace_grep", "workspace_repo_map", "workspace_git", "workspace_test",
    "workspace_shell", "workspace_shell_output", "workspace_shell_kill",
).associateBy { it }

internal fun UIMessagePart.Tool.safeStepLabel(): String? = stepLabels[toolName]
