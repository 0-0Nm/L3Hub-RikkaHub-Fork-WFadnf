package me.rerere.rikkahub.data.model

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.executionAnchor
import me.rerere.rikkahub.service.sameExecutionContext
import me.rerere.rikkahub.service.nativeApprovalLive
import me.rerere.rikkahub.service.sameOperation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class ConversationMessagesTest {
    @Test fun foregroundSelectionDoesNotMoveAuthority() {
        val a = Assistant()
        val b = Assistant()
        val base = me.rerere.rikkahub.data.datastore.Settings(assistantId = a.id, assistants = listOf(a, b))
        val switched = base.copy(assistantId = b.id)
        fun failure(next: me.rerere.rikkahub.data.datastore.Settings, auto: Boolean = false) =
            me.rerere.rikkahub.service.approvalSettingsFailure(base, next, a, "workspace_read_file", auto)
        for (auto in listOf(true, false)) {
            assertNull(failure(base, auto))
            assertNull(failure(switched, auto))
            assertEquals("助手身份失效", failure(switched.copy(assistants = listOf(b)), auto))
            assertEquals("助手身份失效", failure(switched.copy(assistants = listOf(a, a, b)), auto))
            assertEquals("助手权限变化", failure(switched.copy(assistants = listOf(a.copy(planMode = !a.planMode), b)), auto))
            assertEquals("模型或路由变化", failure(switched.copy(chatModelId = Uuid.random()), auto))
        }
    }

    @Test fun selectedUserSurvivesOnlyMetadataAndSteering() {
        val human = UIMessage.user("[checkpoint] 子代理通知")
        val node = human.toMessageNode()
        val cfg = ConversationConfig()
        val a = conversationOf(node).copy(config = cfg)
        fun same(c: Conversation) = a.sameExecutionContext(c, toolAdmission = true)
        val checkpoint = UIMessage.user("same").copy(isContextCheckpoint = true).toMessageNode()
        val notice = UIMessage.user("same").copy(isSubAgentNotice = true).toMessageNode()
        val tail = a.copy(messageNodes = listOf(node, checkpoint, notice))
        assertEquals(node.id to human.id, tail.executionAnchor())
        assertTrue(same(tail.copy(config = cfg.copy(liveGuidance = LiveGuidance(content = "guide")))))
        assertTrue(!same(tail.copy(messageNodes = tail.messageNodes + UIMessage.user("same").toMessageNode())))
        assertTrue(!same(a.copy(messageNodes = listOf(node.copy(messages = listOf(human, UIMessage.user("same")), selectIndex = 1)))))
        assertTrue(!same(a.copy(id = Uuid.random())))
        assertTrue(!same(a.copy(assistantId = Uuid.random())))
        assertTrue(!same(a.copy(workspaceCwd = "/other")))
        assertTrue(!same(a.copy(config = cfg.copy(workspaceIds = setOf(Uuid.random())))))
        assertTrue(!same(a.copy(config = cfg.copy(dispatchToolLimit = emptySet()))))
        assertTrue(!same(a.copy(config = cfg.copy(mcpServers = setOf(Uuid.random())))))
        assertTrue(!same(a.copy(config = cfg.copy(modelRoute = "changed"))))
    }

    @Test fun onlyKnownNativeAutoIgnoresMcpChurn() {
        val server = me.rerere.rikkahub.data.ai.mcp.McpServerConfig.SseTransportServer()
        val owner = Assistant(mcpServers = setOf(server.id))
        val base = me.rerere.rikkahub.data.datastore.Settings(assistants = listOf(owner), mcpServers = listOf(server))
        val next = base.copy(mcpServers = emptyList())
        fun failure(name: String, auto: Boolean = true, fallback: Boolean = false, current: Assistant = owner) =
            me.rerere.rikkahub.service.approvalSettingsFailure(base, next.copy(assistants = listOf(current)),
                owner, name, auto, fallback)
        assertNull(failure("todo_write"))
        assertNull(failure("workspace_read_file", current = owner.copy(mcpServers = emptySet())))
        assertEquals("助手权限变化", failure("todo_write", current = owner.copy(planMode = !owner.planMode)))
        assertEquals("MCP 权限变化", failure("todo_write", auto = false))
        assertEquals("MCP 权限变化", failure("todo_write", fallback = true))
        for (name in listOf("mcp__x__todo_write", "dispatch_sub_agent", "workspace_unknown", "request_child_review")) {
            assertEquals("MCP 权限变化", failure(name))
        }
    }

    @Test
    fun `approval tolerates only known cosmetic and unrelated changes`() {
        val owner = Assistant()
        val other = Assistant()
        val base = me.rerere.rikkahub.data.datastore.Settings(assistants = listOf(owner, other))
        fun failure(next: me.rerere.rikkahub.data.datastore.Settings, name: String = "todo_write") =
            me.rerere.rikkahub.service.approvalSettingsFailure(base, next, owner, name)
        assertNull(failure(base.copy(displaySetting = base.displaySetting.copy(fontSizeRatio = 1.5f))))
        val changed = base.copy(assistants = listOf(owner, other.copy(isSubAgent = true)))
        assertNull(failure(changed))
        assertEquals("派发权限变化", failure(changed, "dispatch_sub_agent"))
        assertEquals("助手权限变化", failure(base.copy(assistants = listOf(owner.copy(planMode = !owner.planMode)))))
        assertEquals("配置变化", failure(base.copy(developerMode = !base.developerMode)))
    }

    @Test
    fun `approval binds selected MCP and rejects ambiguous identity`() {
        val server = me.rerere.rikkahub.data.ai.mcp.McpServerConfig.SseTransportServer()
        val owner = Assistant(mcpServers = setOf(server.id))
        val base = me.rerere.rikkahub.data.datastore.Settings(assistants = listOf(owner), mcpServers = listOf(server))
        fun failure(next: me.rerere.rikkahub.data.datastore.Settings) =
            me.rerere.rikkahub.service.approvalSettingsFailure(base, next, owner, "mcp__a__b")
        assertNull(failure(base.copy(mcpServers = listOf(server, server.copy(id = Uuid.random())))))
        assertEquals("MCP 权限变化", failure(base.copy(mcpServers = emptyList())))
        assertEquals("MCP 权限变化", failure(base.copy(mcpServers = listOf(server, server))))
        assertEquals("MCP 权限变化", failure(base.copy(mcpServers = listOf(server.copy(url = "changed")))))
    }

    @Test
    fun `deleting the only message of a node removes the node`() {
        val user = UIMessage.user("hi")
        val reply = UIMessage.assistant("hello")
        val conversation = conversationOf(user.toMessageNode(), reply.toMessageNode())

        val updated = conversation.deleteMessage(reply.id)!!

        assertEquals(listOf(user.id), updated.currentMessages.map { it.id })
    }

    @Test
    fun `deleting the selected last branch selects the previous one`() {
        val first = UIMessage.assistant("first")
        val second = UIMessage.assistant("second")
        val conversation = conversationOf(MessageNode(messages = listOf(first, second), selectIndex = 1))

        val updated = conversation.deleteMessage(second.id)!!

        assertEquals(listOf(first.id), updated.currentMessages.map { it.id })
    }

    @Test
    fun `deleting a missing message returns null`() {
        assertNull(conversationOf(UIMessage.user("hi").toMessageNode()).deleteMessage(Uuid.random()))
    }

    @Test
    fun `editing a message adds a branch that keeps its model`() {
        val modelId = Uuid.random()
        val reply = UIMessage.assistant("old").copy(modelId = modelId)
        val conversation = conversationOf(reply.toMessageNode())

        val node = conversation.editMessage(reply.id, listOf(UIMessagePart.Text("new"))).messageNodes.single()

        assertEquals(2, node.messages.size)
        assertEquals(1, node.selectIndex)
        assertNotEquals(reply.id, node.currentMessage.id)
        assertEquals("new", node.currentMessage.toText())
        assertEquals(MessageRole.ASSISTANT, node.currentMessage.role)
        assertEquals(modelId, node.currentMessage.modelId)
    }

    @Test
    fun `editing a checkpoint rewrites it in place`() {
        val checkpoint = UIMessage.user("summary").copy(isContextCheckpoint = true)
        val conversation = conversationOf(checkpoint.toMessageNode())

        val node = conversation.editMessage(checkpoint.id, listOf(UIMessagePart.Text("edited"))).messageNodes.single()

        assertEquals(listOf(checkpoint.id), node.messages.map { it.id })
        assertTrue(node.currentMessage.isContextCheckpoint)
        assertEquals("edited", node.currentMessage.toText())
    }

    @Test
    fun `editing a sub-agent notice rewrites it in place and keeps the flag`() {
        val notice = UIMessage.user("result").copy(isSubAgentNotice = true)
        val conversation = conversationOf(notice.toMessageNode())

        val node = conversation.editMessage(notice.id, listOf(UIMessagePart.Text("edited"))).messageNodes.single()

        // 通知没有分支选择器，改写必须原地生效，否则界面上既看不到新分支也删不掉旧正文
        assertEquals(listOf(notice.id), node.messages.map { it.id })
        assertTrue(node.currentMessage.isSubAgentNotice)
        assertEquals("edited", node.currentMessage.toText())
    }

    @Test
    fun `translation is set on the matching message without switching branches`() {
        val first = UIMessage.assistant("first")
        val second = UIMessage.assistant("second")
        val conversation = conversationOf(MessageNode(messages = listOf(first, second), selectIndex = 1))

        val node = conversation.withTranslation(first.id, "翻译").messageNodes.single()

        assertEquals(1, node.selectIndex)
        assertEquals("翻译", node.messages[0].translation)
        assertNull(node.messages[1].translation)
    }

    @Test
    fun `approval is recorded on the pending tool`() {
        val reply = toolReply(ToolApprovalState.Pending)
        val toolCallId = reply.getTools().single().toolCallId
        val conversation = conversationOf(reply.toMessageNode())

        val updated = conversation.withToolApproval(toolCallId, ToolApprovalState.Approved)!!

        assertEquals(ToolApprovalState.Approved, updated.currentMessages.single().getTools().single().approvalState)
    }

    @Test
    fun `approval for a tool that is no longer pending is ignored`() {
        val reply = toolReply(ToolApprovalState.Approved)
        val toolCallId = reply.getTools().single().toolCallId
        val conversation = conversationOf(reply.toMessageNode())

        assertNull(conversation.withToolApproval(toolCallId, ToolApprovalState.Denied("no")))
    }

    @Test
    fun `approval for a tool on an unselected branch is ignored`() {
        val pending = toolReply(ToolApprovalState.Pending)
        val toolCallId = pending.getTools().single().toolCallId
        val conversation = conversationOf(
            MessageNode(messages = listOf(pending, UIMessage.assistant("other")), selectIndex = 1)
        )

        assertNull(conversation.withToolApproval(toolCallId, ToolApprovalState.Approved))
    }

    @Test
    fun `interrupted tools on the last message get a cancelled result`() {
        val conversation = conversationOf(
            UIMessage.user("run it").toMessageNode(),
            toolReply(ToolApprovalState.Approved).toMessageNode(),
        )

        val tool = conversation.cancelInterruptedTools()!!.currentMessages.last().getTools().single()

        assertTrue(tool.isExecuted)
        assertTrue((tool.output.single() as UIMessagePart.Text).text.contains("cancelled"))
    }

    @Test
    fun `nothing to cancel returns null`() {
        val conversation = conversationOf(UIMessage.user("hi").toMessageNode(), UIMessage.assistant("done").toMessageNode())

        assertNull(conversation.cancelInterruptedTools())
        assertNull(Conversation.ofId(Uuid.random()).cancelInterruptedTools())
    }

    @Test fun duplicateOrStaleCallsCannotFanOut() {
        val msg = toolReply(ToolApprovalState.Pending)
        val id = msg.getTools().single().toolCallId
        val duplicate = msg.copy(parts = msg.parts + msg.parts)
        assertNull(conversationOf(duplicate.toMessageNode()).withToolApproval(id, ToolApprovalState.Approved))
        assertNull(conversationOf(msg.toMessageNode(), UIMessage.user("later").toMessageNode())
            .withToolApproval(id, ToolApprovalState.Approved))
        val branches = conversationOf(MessageNode(messages = listOf(msg, msg.copy(id = Uuid.random())), selectIndex = 1))
        val next = branches.withToolApproval(id, ToolApprovalState.Approved)!!
        assertTrue(next.messageNodes.single().messages.first().getTools().single().isPending)
        assertNull(next.withToolApproval(id, ToolApprovalState.Approved))
    }

    @Test fun exactOperationAndMonotonicExpiry() {
        val t = toolReply(ToolApprovalState.Pending).getTools().single()
        assertTrue(t.sameOperation(t.copy(approvalState = ToolApprovalState.Approved)))
        assertTrue(!t.sameOperation(t.copy(input = "{ }")))
        assertTrue(!t.sameOperation(t.copy(toolName = "other")))
        assertTrue(!t.sameOperation(t.copy(toolCallId = "other")))
        assertTrue(!t.sameOperation(t.copy(output = listOf(UIMessagePart.Text("done")))))
        assertTrue(nativeApprovalLive(10, 600009))
        assertTrue(!nativeApprovalLive(10, 600010))
        assertTrue(!nativeApprovalLive(10, 9))
    }

    private fun conversationOf(vararg nodes: MessageNode) =
        Conversation.ofId(Uuid.random()).copy(messageNodes = nodes.toList())

    private fun toolReply(approvalState: ToolApprovalState) = UIMessage(
        role = MessageRole.ASSISTANT,
        parts = listOf(
            UIMessagePart.Tool(
                toolCallId = Uuid.random().toString(),
                toolName = "workspace_shell",
                input = "{}",
                approvalState = approvalState,
            )
        ),
    )
}
