package me.rerere.ai.agent

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.TokenUsage
import me.rerere.ai.core.Tool
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.Provider
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.provider.TextGenerationResult
import me.rerere.ai.ui.LiveMcpCall
import me.rerere.ai.ui.ToolStop
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class AgentLoopTest {
    @Test fun `native switch drains text without retry or subsequent tool`() = runTest {
        var calls = 0
        provider.stream { text("partial"); toolCall("late", "write"); finish() }
        val req = request(tools = listOf(tool("write") { calls++; ok() }), retry = RetryPolicy.NETWORK)
        val events = mutableListOf<AgentEvent>()
        val result = runCatching { runAgent(req.copy(pauseAfterText = { true }), hooks).toList(events) }
        assertTrue(result.exceptionOrNull() is ModelTextPaused)
        assertEquals(listOf("partial"), events.filterIsInstance<AgentEvent.MessageUpdated>().last().message.texts())
        assertEquals(1, provider.requests.size)
        assertEquals(0, calls)
    }

    @Test fun `fresh continuation keeps the stopped answer in history and never executes old tools`() = runTest {
        var executed = 0
        val prior = assistant(UIMessagePart.Text("partial"))
        provider.stream { text("suffix"); finish() }
        val req = request(messages = listOf(UIMessage.user("task"), prior, UIMessage.user("continue")),
            maxSteps = 1, tools = listOf(tool("write") { executed++; ok() }))
        val result = runToEnd(req.copy(tools = emptyList(), executorOnlyTools = emptyList())).finished()
        assertEquals(listOf("partial"), prior.texts())
        assertEquals(listOf("suffix"), result.message.texts())
        assertTrue(prior.id != result.message.id)
        assertEquals(1, provider.requests.size)
        assertEquals(0, executed)
    }

    @Test fun `stale route stops both provider paths`() = runTest {
        for (stream in listOf(true, false)) {
            assertTrue(runCatching { runToEnd(request(stream = stream).copy(beforeProvider = { error("changed") })) }.isFailure)
        }
        assertTrue(provider.requests.isEmpty())
    }

    @Test fun `MCP live channel stays empty until SDK and clears on failure`() = runTest {
        val name = "mcp__Spoof__private"
        var observed = emptyList<String?>()
        val local = tool(name) {
            val live = checkNotNull(kotlinx.coroutines.currentCoroutineContext()[me.rerere.ai.ui.LiveMcpCall])
            observed = observed + listOf(live.service.value)
            for (unsafe in listOf("", "a/b", "user@host", "bad\u202E", "a".repeat(65))) {
                runCatching {
                    live.duringSdkCall(unsafe) {
                        observed = observed + listOf(live.service.value)
                        error("offline")
                    }
                }
                observed = observed + listOf(live.service.value)
            }
            ok()
        }
        val message = assistant(UIMessagePart.Tool("call-1", name, "{}"))
        val req = request(messages = listOf(message), tools = listOf(local))
        val denied = runCatching { runToEnd(req.copy(admitCall = { _, _ -> "expired" })) }
        assertTrue(denied.exceptionOrNull() is ToolReviewRequired && observed.isEmpty())
        // Even a wrapper swallowing a transport failure cannot turn it into success.
        val stopped = stopSnapshot(req)
        assertEquals(listOf<String?>(null) + List(5) { listOf("MCP", null) }.flatten(), observed)
        assertNull(stopped.tool("call-1").liveMcp)
        assertEquals(ToolStop.UNCONFIRMED, stopped.tool("call-1").localStop)
    }

    @Test fun `fresh proposal parks at preview without executor or second model step`() = runTest {
        val raw = """{"intent":{}}"""
        var previews = 0
        val declaration = tool("workspace_request") { error("no generic execution") }
        provider.stream { toolCall("p", "workspace_request", raw); finish() }
        val done = runToEnd(request(tools = listOf(declaration)).copy(workspaceWaiting = { false },
            admitCall = { _, _ -> null }, previewWorkspace = { _, call -> previews++; call.input == raw })).finished()
        assertEquals(AgentFinishReason.WaitingForWorkspace, done.reason)
        assertTrue(done.message.tool("p").isExecuted)
        assertEquals(1, previews)
        assertEquals(1, provider.requests.size)
    }

    @Test fun `mixed proposal batch never previews or runs siblings`() = runTest {
        var calls = 0
        provider.stream { toolCall("a", "read"); toolCall("p", "workspace_request"); finish() }
        val guarded = request(tools = listOf(tool("read") { calls++; ok() }, tool("workspace_request") { calls++; ok() }))
            .copy(workspaceWaiting = { false }, admitCall = { _, _ -> null }, previewWorkspace = { _, _ -> calls++; true })
        assertTrue(runCatching { runToEnd(guarded) }.exceptionOrNull() is ToolReviewRequired)
        assertEquals(0, calls)
        assertEquals(1, provider.requests.size)
    }

    @Test fun `native wait before first request never calls either provider path`() = runTest {
        for (stream in listOf(true, false)) {
            val events = runToEnd(request(stream = stream).copy(workspaceWaiting = { true }))
            assertEquals(1, events.size)
            assertEquals(AgentFinishReason.WaitingForWorkspace, events.finished().reason)
        }
        assertTrue(provider.requests.isEmpty())
    }

    @Test fun `native wait preserves first result and fences remaining batch before compression`() = runTest {
        var waiting = false
        var calls = 0
        val read = tool("read") { calls++; waiting = true; ok() }.copy(isReadOnly = true)
        provider.stream { toolCall("a", "read"); toolCall("b", "read"); finish() }
        val gate = request(tools = listOf(read)).copy(workspaceWaiting = { waiting })
        val done = runToEnd(gate, object : AgentHooks by hooks {
            override suspend fun shouldPause(message: UIMessage): Boolean = error("no compression")
        }).finished()
        assertEquals(AgentFinishReason.WaitingForWorkspace, done.reason)
        assertTrue(done.message.tool("a").isExecuted)
        assertFalse(done.message.tool("b").isExecuted)
        assertEquals(AgentFinishReason.WaitingForWorkspace,
            runToEnd(gate.copy(messages = listOf(done.message))).finished().reason)
        assertEquals(1, calls)
        assertEquals(1, provider.requests.size)
    }

    @Test fun `wait on failed stream prevents retry`() = runTest {
        var waiting = false
        provider.stream { waiting = true; throw IOException("connection reset") }
        val done = runToEnd(request(retry = RetryPolicy.NETWORK).copy(workspaceWaiting = { waiting })).finished()
        assertEquals(AgentFinishReason.WaitingForWorkspace, done.reason)
        assertEquals(1, provider.requests.size)
    }

    @Test fun `in flight response is not replayed or reported completed when wait arrives`() = runTest {
        var waiting = false
        provider.stream { text("partial"); waiting = true; finish() }
        val done = runToEnd(request().copy(workspaceWaiting = { waiting })).finished()
        assertEquals(AgentFinishReason.WaitingForWorkspace, done.reason)
        assertEquals(listOf("partial"), done.message.texts())
        assertEquals(1, provider.requests.size)
    }

    @Test fun `model text cannot latch a workspace wait`() = runTest {
        provider.result(UIMessage.assistant("WORKSPACE_REQUESTED PENDING PROVISIONING"))
        val done = runToEnd(request(stream = false).copy(workspaceWaiting = { false })).finished()
        assertEquals(AgentFinishReason.Completed, done.reason)
        assertEquals(1, provider.requests.size)
    }

    @Test fun `user cancellation wins over native wait`() = runTest {
        val job = launch {
            runToEnd(request().copy(workspaceWaiting = {
                kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]!!.cancel()
                true
            }))
            error("must propagate cancellation")
        }
        job.join()
        assertTrue(job.isCancelled)
        assertTrue(provider.requests.isEmpty())
    }

    @Test
    fun `missing permit and revoked Auto never execute or ask provider to replay`() = runTest {
        var executions = 0
        var admissions = 0
        for (state in listOf(ToolApprovalState.Approved, ToolApprovalState.Auto)) {
            val message = assistant(UIMessagePart.Tool("call-1", "write", "{}"))
                .withApproval("call-1", state)
            val guarded = request(messages = listOf(message), tools = listOf(tool("write") {
                executions++
                ok()
            })).copy(admitCall = { _, _ -> admissions++; "许可失效" })
            val rejected = runCatching { runToEnd(guarded) }.exceptionOrNull() as ToolReviewRequired
            assertEquals("许可失效", rejected.reason)
            assertEquals("工具授权失效，本轮已停止", ToolReviewRequired("secret input").message)
        }
        assertEquals(2, admissions)
        assertEquals(0, executions)
        assertTrue(provider.requests.isEmpty())
    }

    private suspend fun stopSnapshot(req: AgentRequest): UIMessage {
        val events = mutableListOf<AgentEvent>()
        val failure = runCatching { runAgent(req, hooks).toList(events) }.exceptionOrNull()
        assertTrue(failure is ToolReviewRequired)
        assertTrue(provider.requests.isEmpty())
        return events.filterIsInstance<AgentEvent.MessageUpdated>().last().message
    }

    private fun reopen(message: UIMessage): UIMessage {
        val codec = me.rerere.ai.util.json
        return codec.decodeFromString(UIMessage.serializer(), codec.encodeToString(UIMessage.serializer(), message))
    }

    @Test fun rejectionSealsRemainingSerialCallsAndSurvivesRestore() = runTest {
        var calls = 0
        val admitted = mutableListOf<String>()
        val batch = assistant(*listOf("a", "b", "c").map { UIMessagePart.Tool(it, "write", "{}") }.toTypedArray())
        val req = request(listOf(batch), listOf(tool("write") { calls++; ok() })).copy(admitCall = { _, part ->
            admitted.add(part.toolCallId)
            if (part.toolCallId == "b") "许可过期" else null
        })
        val saved = reopen(stopSnapshot(req))
        assertEquals("ok", saved.tool("a").outputText())
        assertTrue(saved.tool("b").outputText().contains("许可过期"))
        assertTrue(saved.tool("c").outputText().contains("未执行"))
        assertNull(saved.tool("c").startedAt)
        assertTrue(runCatching { runToEnd(req.copy(messages = listOf(saved))) }.exceptionOrNull() is ToolReviewRequired)
        assertEquals(listOf("a", "b"), admitted)
        assertEquals(1, calls)
        assertTrue(provider.requests.isEmpty())
    }

    @Test fun parallelRejectionKeepsRunningPeerButFencesSuspendedAdmissionAndSerialTail() = runTest {
        val started = CompletableDeferred<Unit>()
        val checking = CompletableDeferred<Unit>()
        val closed = CompletableDeferred<Unit>()
        val ran = mutableListOf<String>()
        val names = listOf("running", "waiting", "reject", "tail")
        val defs = names.map { name -> tool(name) {
            ran.add(name)
            if (name == "running") { started.complete(Unit); closed.await() }
            ok()
        }.copy(isReadOnly = name != "tail") }
        val batch = assistant(*names.map { UIMessagePart.Tool(it, it, "{}") }.toTypedArray())
        val saved = stopSnapshot(request(listOf(batch), defs).copy(
            onReviewBlocked = { _, _ -> closed.complete(Unit) },
            admitCall = { _, part -> when (part.toolName) {
                "waiting" -> { checking.complete(Unit); closed.await(); null }
                "reject" -> { started.await(); checking.await(); "许可过期" }
                else -> null
            } },
        ))
        assertEquals(listOf("running"), ran)
        assertEquals("ok", saved.tool("running").outputText())
        assertTrue(saved.tool("reject").outputText().contains("许可过期"))
        for (name in listOf("waiting", "tail")) {
            assertTrue(saved.tool(name).outputText().contains("未执行"))
            assertNull(saved.tool(name).startedAt)
        }
    }

    @Test fun sdkGateIsNotASendAndReconnectCannotReplayUnknown() = runTest {
        val name = "mcp__Local__write"
        val phases = mutableListOf<ToolPhase>()
        var connected = false
        var sends = 0
        var entries = 0
        val def = tool(name) {
            entries++
            if (!connected) throw ToolReviewRequired("MCP 连接失效")
            val live = checkNotNull(kotlinx.coroutines.currentCoroutineContext()[LiveMcpCall])
            live.duringSdkCall("Local") {
                sends++
                connected = false
                throw IOException("private-token")
            }
        }
        fun attempt(id: String) = request(listOf(assistant(UIMessagePart.Tool(id, name, "{}"))), listOf(def))
            .copy(beginTrace = { ToolTrace { phase, _ -> phases.add(phase) } })
        val before = stopSnapshot(attempt("a"))
        assertEquals(0, sends)
        assertEquals(ToolPhase.MCP_BEFORE, phases.last())
        assertEquals(ToolStop.REVIEW, before.tool("a").localStop)
        connected = true
        val saved = reopen(stopSnapshot(attempt("b")))
        assertEquals(ToolPhase.MCP_UNCONFIRMED, phases.last())
        assertEquals(ToolStop.UNCONFIRMED, saved.tool("b").localStop)
        assertFalse(saved.tool("b").outputText().contains("private-token"))
        connected = true
        val resume = attempt("b").copy(messages = listOf(saved))
        val failure = runCatching { runToEnd(resume) }.exceptionOrNull() as ToolReviewRequired
        assertTrue(failure.reason.contains("核对"))
        assertEquals(2, entries)
        assertEquals(1, sends)
        assertTrue(provider.requests.isEmpty())
    }

    @Test fun cancellationPropagatesAndRecoveredMcpStartCannotBeResentByNotice() = runTest {
        val name = "mcp__Local__write"
        var sends = 0
        val entered = CompletableDeferred<Unit>()
        val req = request(listOf(assistant(UIMessagePart.Tool("a", name, "{}"))), listOf(tool(name) {
            val live = checkNotNull(kotlinx.coroutines.currentCoroutineContext()[LiveMcpCall])
            live.duringSdkCall("Local") {
                sends++
                entered.complete(Unit)
                awaitCancellation()
            }
        }))
        val events = mutableListOf<AgentEvent>()
        val job = launch { runAgent(req, hooks).toList(events) }
        entered.await()
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        val saved = reopen((events.last() as AgentEvent.MessageUpdated).message)
        assertFalse(saved.tool("a").isExecuted)
        assertNull(saved.tool("a").liveMcp)
        val notice = UIMessage.user("online").copy(isSubAgentNotice = true)
        val next = req.copy(messages = listOf(saved, notice))
        assertTrue(runCatching { runToEnd(next) }.exceptionOrNull() is ToolReviewRequired)
        assertEquals(1, sends)
        assertTrue(provider.requests.isEmpty())
    }

    @Test fun rejectionPreservesAnswersAndUserDenialsWithoutRunningEither() = runTest {
        var calls = 0
        val batch = assistant(UIMessagePart.Tool("a", "write", "{}"),
            UIMessagePart.Tool("b", "ask_user", "{}", approvalState = ToolApprovalState.Answered("blue")),
            UIMessagePart.Tool("c", "write", "{}", approvalState = ToolApprovalState.Denied("no")))
        val defs = listOf("write", "ask_user").map { name -> tool(name) { calls++; ok() } }
        val stopped = stopSnapshot(request(listOf(batch), defs).copy(admitCall = { _, _ -> "许可过期" }))
        assertEquals("blue", stopped.tool("b").outputText())
        assertTrue(stopped.tool("c").outputText().contains("denied"))
        assertEquals(0, calls)
    }

    @Test fun protocolReplyIncludesNullableFlagAndReadOnlyFailureDoesNotPark() = runTest {
        val name = "mcp__Local__read"
        val phases = mutableListOf<ToolPhase>()
        var calls = 0
        for (flag in listOf(false, true, null, null)) {
            val def = tool(name) {
                val live = checkNotNull(kotlinx.coroutines.currentCoroutineContext()[LiveMcpCall])
                live.duringSdkCall("Local") {
                    if (++calls == 4) throw IOException("disconnect")
                    live.reportSdkResult(flag)
                    ok()
                }
            }.copy(isReadOnly = true)
            provider.stream { text("done"); finish() }
            val req = request(listOf(assistant(UIMessagePart.Tool("r", name, "{}"))), listOf(def))
                .copy(beginTrace = { ToolTrace { phase, _ -> phases.add(phase) } })
            assertNull(runToEnd(req).finished().message.tool("r").localStop)
        }
        assertEquals(4, calls)
        assertEquals(4, provider.requests.size)
        assertEquals(listOf(ToolPhase.MCP_OK, ToolPhase.MCP_ERROR, ToolPhase.MCP_RESPONSE,
            ToolPhase.MCP_UNCONFIRMED), phases.filterNot { it == ToolPhase.ENTER })
    }

    @Test fun reviewedNewTurnDoesNotReenterOldTool() = runTest {
        val old = UIMessagePart.Tool("a", "write", "{}", output = ok())
        assertNull(reopen(assistant(old)).tool("a").localStop)
        val saved = reopen(assistant(old.copy(localStop = ToolStop.UNCONFIRMED)))
        assertNotNull(listOf(saved, UIMessage.user("go").copy(isSynthetic = true)).toolStopReason())
        var calls = 0
        provider.stream { text("new"); finish() }
        val req = request(listOf(saved, UIMessage.user("已核对，结束本轮"), UIMessage.user("new")),
            listOf(tool("write") { calls++; ok() }))
        assertEquals(AgentFinishReason.Completed, runToEnd(req).finished().reason)
        assertEquals(0, calls)
        assertEquals(1, provider.requests.size)
    }

    private val model = Model(modelId = "test-model")
    private val provider = FakeProvider()
    private val hooks = RecordingHooks(model)

    private fun request(
        messages: List<UIMessage> = listOf(UIMessage.user("hi")),
        tools: List<Tool> = emptyList(),
        stream: Boolean = true,
        maxSteps: Int = 256,
        retry: RetryPolicy = RetryPolicy.NONE,
    ) = AgentRequest(
        provider = provider,
        providerSetting = ProviderSetting.OpenAI(),
        messages = messages,
        tools = tools,
        stream = stream,
        maxSteps = maxSteps,
        retry = retry,
    )

    private suspend fun runToEnd(
        request: AgentRequest = request(),
        hooks: AgentHooks = this.hooks,
    ) = runAgent(request, hooks).toList()

    // 模拟会改内容的输出转换：给这一步新增的文本加后缀，之前步骤的文本不能被重复处理，也不能漏掉
    private val suffixHooks = object : AgentHooks by hooks {
        override suspend fun finishStep(message: UIMessage, newPartsFrom: Int) = message.copy(
            parts = message.parts.mapIndexed { index, part ->
                if (index >= newPartsFrom && part is UIMessagePart.Text) part.copy(text = part.text + "!") else part
            }
        )
    }

    @Test
    fun `reply without tool calls completes after one request`() = runTest {
        provider.stream {
            text("hello")
            finish()
        }

        val events = runToEnd()

        val finished = events.finished()
        assertEquals(AgentFinishReason.Completed, finished.reason)
        assertEquals(listOf("hello"), finished.message.texts())
        assertEquals(MessageRole.ASSISTANT, finished.message.role)
        assertEquals(model.id, finished.message.modelId)
        assertNotNull(finished.message.finishedAt)
        assertEquals(1, provider.requests.size)
        // 第一步还没有内容的助手消息不能发给模型
        assertEquals(listOf(MessageRole.USER), hooks.prepared.single().map { it.role })
        assertEquals(setOf(finished.message.id), events.messageIds())
    }

    @Test
    fun `tool results go back to the model inside the same assistant message`() = runTest {
        val received = mutableListOf<JsonElement>()
        val search = tool("search") { args ->
            received += args
            listOf(UIMessagePart.Text("result"))
        }
        provider.stream {
            toolCall("call-1", "search", """{"q":"kotlin"}""")
            finish()
        }
        provider.stream {
            text("answer")
            finish()
        }

        val finished = runToEnd(request(tools = listOf(search))).finished()

        assertEquals(AgentFinishReason.Completed, finished.reason)
        assertEquals("kotlin", received.single().jsonObject["q"]?.jsonPrimitive?.content)
        assertEquals("result", finished.message.tool("call-1").outputText())
        assertEquals(listOf("answer"), finished.message.texts())
        // 第二步发给模型的是带工具结果的同一条助手消息，工具声明来自 AgentRequest
        val second = provider.requests[1]
        assertEquals(finished.message.id, second.messages.last().id)
        assertTrue(second.messages.last().tool("call-1").isExecuted)
        assertEquals(listOf("search"), second.params.tools.map { it.name })
        // 第二步新生成的 part 从工具调用之后开始
        assertEquals(listOf(0, 1), hooks.newPartsFrom)
    }

    @Test
    fun `a tool needing approval holds back the whole batch`() = runTest {
        val executed = mutableListOf<String>()
        val tools = listOf(
            tool("write", needsApproval = true) {
                executed += "write"
                ok()
            },
            tool("read") {
                executed += "read"
                ok()
            },
        )
        provider.stream {
            toolCall("call-1", "write")
            toolCall("call-2", "read")
            finish()
        }

        val finished = runToEnd(request(tools = tools)).finished()

        assertEquals(AgentFinishReason.AwaitingApproval(setOf("call-1")), finished.reason)
        assertEquals(ToolApprovalState.Pending, finished.message.tool("call-1").approvalState)
        assertEquals(ToolApprovalState.Auto, finished.message.tool("call-2").approvalState)
        assertTrue(executed.isEmpty())
        assertEquals(1, provider.requests.size)
    }

    @Test
    fun `throwing approval callback waits for approval instead of aborting the run`() = runTest {
        var executed = false
        val broken = Tool(
            name = "broken",
            description = "broken",
            needsApproval = { error("approval callback failed") },
            execute = {
                executed = true
                ok()
            },
        )
        provider.stream {
            toolCall("call-1", "broken", "{}")
            finish()
        }

        val finished = runToEnd(request(tools = listOf(broken))).finished()

        assertEquals(AgentFinishReason.AwaitingApproval(setOf("call-1")), finished.reason)
        assertEquals(ToolApprovalState.Pending, finished.message.tool("call-1").approvalState)
        assertFalse(executed)
    }

    @Test
    fun `resuming after approval runs every remaining tool in call order`() = runTest {
        val executed = mutableListOf<String>()
        val tools = listOf(
            tool("write", needsApproval = true) {
                executed += "write"
                ok()
            },
            tool("read") {
                executed += "read"
                ok()
            },
        )
        val user = UIMessage.user("hi")
        provider.stream {
            toolCall("call-1", "write")
            toolCall("call-2", "read")
            finish()
        }
        val waiting = runToEnd(request(messages = listOf(user), tools = tools)).finished().message

        provider.stream {
            text("done")
            finish()
        }
        val approved = waiting.withApproval("call-1", ToolApprovalState.Approved)
        val finished = runToEnd(request(messages = listOf(user, approved), tools = tools)).finished()

        assertEquals(AgentFinishReason.Completed, finished.reason)
        assertEquals(listOf("write", "read"), executed)
        assertEquals(waiting.id, finished.message.id)
        assertTrue(provider.requests[1].messages.last().getTools().all { it.isExecuted })
    }

    @Test
    fun `resuming re-checks approval for tools that have not been decided`() = runTest {
        var executed = false
        val tools = listOf(tool("shell", needsApproval = true) {
            executed = true
            ok()
        })
        val message = assistant(UIMessagePart.Tool("call-1", "shell", "{}"))

        val finished = runToEnd(request(messages = listOf(UIMessage.user("hi"), message), tools = tools)).finished()

        assertEquals(AgentFinishReason.AwaitingApproval(setOf("call-1")), finished.reason)
        assertFalse(executed)
        assertTrue(provider.requests.isEmpty())
    }

    @Test
    fun `denied and answered tools get outputs without executing`() = runTest {
        val executed = mutableListOf<String>()
        val tools = listOf(
            tool("ask_user", needsApproval = true) {
                executed += "ask_user"
                ok()
            },
            tool("delete", needsApproval = true) {
                executed += "delete"
                ok()
            },
        )
        val message = assistant(
            UIMessagePart.Tool("call-1", "ask_user", "{}", approvalState = ToolApprovalState.Answered("blue")),
            UIMessagePart.Tool("call-2", "delete", "{}", approvalState = ToolApprovalState.Denied("too risky")),
        )
        provider.stream {
            text("ok")
            finish()
        }

        val finished = runToEnd(request(messages = listOf(UIMessage.user("hi"), message), tools = tools)).finished()

        assertEquals(AgentFinishReason.Completed, finished.reason)
        assertEquals("blue", finished.message.tool("call-1").outputText())
        assertTrue(finished.message.tool("call-2").outputText().contains("too risky"))
        assertTrue(executed.isEmpty())
        // 没有真正运行的工具不计时
        assertNull(finished.message.tool("call-1").startedAt)
        assertNull(finished.message.tool("call-2").startedAt)
    }

    @Test
    fun `stopping during tool execution keeps results of tools that already ran`() = runTest {
        val secondStarted = CompletableDeferred<Unit>()
        val tools = listOf(
            tool("first") { listOf(UIMessagePart.Text("first done")) },
            tool("second") {
                secondStarted.complete(Unit)
                awaitCancellation()
            },
        )
        provider.stream {
            toolCall("call-1", "first")
            toolCall("call-2", "second")
            finish()
        }

        val events = mutableListOf<AgentEvent>()
        val job = launch { runAgent(request(tools = tools), hooks).toList(events) }
        secondStarted.await()
        job.cancelAndJoin()

        val last = (events.last() as AgentEvent.MessageUpdated).message
        assertEquals("first done", last.tool("call-1").outputText())
        assertNotNull(last.tool("call-1").startedAt)
        assertNotNull(last.tool("call-1").finishedAt)
        assertFalse(last.tool("call-2").isExecuted)
        // 开始执行时就写入了 startedAt，界面能实时计时
        assertNotNull(last.tool("call-2").startedAt)
        assertNull(last.tool("call-2").finishedAt)
    }

    @Test
    fun `tool failures are reported to the model and the run continues`() = runTest {
        val tools = listOf(tool("broken") { throw IllegalStateException("disk full") })
        provider.stream {
            toolCall("call-1", "broken")
            finish()
        }
        provider.stream {
            text("sorry")
            finish()
        }

        val finished = runToEnd(request(tools = tools)).finished()

        val output = finished.message.tool("call-1").outputText()
        assertTrue(output.contains("IllegalStateException"))
        assertTrue(output.contains("disk full"))
        assertEquals(AgentFinishReason.Completed, finished.reason)
    }

    @Test
    fun `invalid arguments and unknown tools are reported instead of executed`() = runTest {
        var executed = false
        val tools = listOf(tool("search") {
            executed = true
            ok()
        })
        provider.stream {
            toolCall("call-1", "search", "{bad")
            toolCall("call-2", "missing")
            finish()
        }
        provider.stream {
            text("ok")
            finish()
        }

        val message = runToEnd(request(tools = tools)).finished().message

        assertTrue(message.tool("call-1").outputText().contains("Invalid tool arguments JSON for search"))
        assertTrue(message.tool("call-2").outputText().contains("Tool missing not found"))
        assertFalse(executed)
    }

    @Test
    fun `a tool returning nothing still counts as executed and does not run again`() = runTest {
        var runs = 0
        val tools = listOf(tool("silent") {
            runs++
            emptyList()
        })
        provider.stream {
            toolCall("call-1", "silent")
            finish()
        }
        provider.stream {
            toolCall("call-2", "silent")
            finish()
        }
        provider.stream {
            text("done")
            finish()
        }

        val message = runToEnd(request(tools = tools)).finished().message

        assertEquals(2, runs)
        assertTrue(message.getTools().all { it.isExecuted })
    }

    @Test
    fun `pausing after tools ends the run before the next request and a rerun continues`() = runTest {
        val pausing = object : AgentHooks by hooks {
            val asked = mutableListOf<UIMessage>()

            override suspend fun shouldPause(message: UIMessage): Boolean {
                asked += message
                return true
            }
        }
        provider.stream {
            toolCall("call-1", "search")
            finish()
        }

        val paused = runToEnd(request(tools = listOf(tool("search"))), pausing).finished()

        assertEquals(AgentFinishReason.Paused, paused.reason)
        assertTrue(paused.message.tool("call-1").isExecuted)
        assertEquals(1, provider.requests.size)
        assertTrue(pausing.asked.single().tool("call-1").isExecuted)

        // 接着这条消息再运行：工具已经执行完，不会还没请求模型就再次暂停
        provider.stream {
            text("done")
            finish()
        }
        val finished = runToEnd(
            request(messages = listOf(UIMessage.user("hi"), paused.message), tools = listOf(tool("search"))),
            pausing,
        ).finished()

        assertEquals(AgentFinishReason.Completed, finished.reason)
        assertEquals(listOf("done"), finished.message.texts())
        assertEquals(1, pausing.asked.size)
    }

    @Test
    fun `step limit ends the run after the last request's tools are executed`() = runTest {
        provider.stream {
            toolCall("call-1", "search")
            finish()
        }

        val finished = runToEnd(request(tools = listOf(tool("search")), maxSteps = 1)).finished()

        assertEquals(AgentFinishReason.StepLimitReached, finished.reason)
        assertTrue(finished.message.tool("call-1").isExecuted)
        assertEquals(1, provider.requests.size)
    }

    @Test
    fun `finishStep only has to process the parts produced by the current step`() = runTest {
        provider.stream {
            text("checking")
            toolCall("call-1", "search")
            finish()
        }
        provider.stream {
            text("done")
            finish()
        }

        val message = runToEnd(request(tools = listOf(tool("search"))), suffixHooks).finished().message

        assertEquals(listOf("checking!", "done!"), message.texts())
        // 下一步发给模型的是处理后的内容
        assertEquals(listOf("checking!"), provider.requests[1].messages.last().texts())
    }

    @Test
    fun `preview output is only emitted and never merged back into the step`() = runTest {
        val previewHooks = object : AgentHooks by hooks {
            override suspend fun previewStep(message: UIMessage, newPartsFrom: Int) = message.copy(
                parts = message.parts.map { part ->
                    if (part is UIMessagePart.Text) part.copy(text = part.text.uppercase()) else part
                }
            )
        }
        provider.stream {
            emit(StreamChunk.TextStart("text"))
            emit(StreamChunk.TextDelta("text", "hel"))
            emit(StreamChunk.TextDelta("text", "lo"))
            emit(StreamChunk.TextEnd("text"))
            finish()
        }

        val events = runToEnd(hooks = previewHooks)

        val previews = events.filterIsInstance<AgentEvent.MessageUpdated>().dropLast(1).map { it.message.texts() }
        assertTrue(listOf("HEL") in previews)
        assertTrue(listOf("HELLO") in previews)
        // 这一步结束时拿到的是原始内容，预览时的改动不会混进去
        assertEquals(listOf("hello"), events.finished().message.texts())
    }

    @Test
    fun `usage accumulates across steps while context tokens follow the last request`() = runTest {
        provider.stream {
            toolCall("call-1", "search")
            usage(100, 10)
            finish()
        }
        provider.stream {
            text("answer")
            usage(150, 20)
            finish()
        }

        val message = runToEnd(request(tools = listOf(tool("search")))).finished().message

        assertEquals(250, message.usage?.promptTokens)
        assertEquals(30, message.usage?.completionTokens)
        assertEquals(TokenUsage(promptTokens = 150, completionTokens = 20, totalTokens = 170), message.lastUsage)
        assertEquals(2, message.stepCount)
        assertNotNull(message.generationTimeMs)
    }

    @Test
    fun `stream retry starts the step over and keeps the message id`() = runTest {
        provider.stream {
            text("partial")
            throw IOException("connection reset")
        }
        provider.stream {
            text("full")
            finish()
        }

        val events = runToEnd(request(retry = RetryPolicy.NETWORK))

        val retrying = events.filterIsInstance<AgentEvent.Retrying>().single()
        assertEquals(1, retrying.attempt.retry)
        assertEquals(3, retrying.attempt.maxRetries)
        val finished = events.finished()
        assertEquals(listOf("full"), finished.message.texts())
        assertEquals(setOf(finished.message.id), events.messageIds())
        assertEquals(2, provider.requests.size)
    }

    @Test
    fun `failures in the collector are not retried as network errors`() = runTest {
        provider.stream {
            text("hello")
            finish()
        }

        val error = runCatching {
            runAgent(request(retry = RetryPolicy.NETWORK), hooks).collect { event ->
                if (event is AgentEvent.MessageUpdated) throw IOException("ui failed")
            }
        }.exceptionOrNull()

        assertTrue(error is IOException)
        assertEquals("ui failed", error?.message)
        assertEquals(1, provider.requests.size)
    }

    @Test
    fun `errors other than network failures are not retried`() = runTest {
        provider.stream { throw IllegalArgumentException("bad request") }

        val error = runCatching { runToEnd(request(retry = RetryPolicy.NETWORK)) }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
        assertEquals(1, provider.requests.size)
    }

    @Test
    fun `non-streaming steps merge into the same message`() = runTest {
        provider.result(
            assistant(UIMessagePart.Text("let me search"), UIMessagePart.Tool("call-1", "search", "{}")),
            usage = TokenUsage(promptTokens = 10, completionTokens = 2),
        )
        provider.result(
            UIMessage.assistant("answer"),
            usage = TokenUsage(promptTokens = 20, completionTokens = 3),
        )

        val events = runToEnd(request(tools = listOf(tool("search")), stream = false))

        val finished = events.finished()
        val message = finished.message
        assertEquals(AgentFinishReason.Completed, finished.reason)
        assertTrue(message.tool("call-1").isExecuted)
        assertEquals(listOf("let me search", "answer"), message.texts())
        assertEquals(30, message.usage?.promptTokens)
        assertEquals(TokenUsage(promptTokens = 20, completionTokens = 3), message.lastUsage)
        assertEquals(setOf(message.id), events.messageIds())
    }

    @Test
    fun `non-streaming text after a step that ended with text is still transformed`() = runTest {
        provider.result(assistant(UIMessagePart.Tool("call-1", "search", "{}"), UIMessagePart.Text("before")))
        provider.result(UIMessage.assistant("after"))

        val message = runToEnd(request(tools = listOf(tool("search")), stream = false), suffixHooks)
            .finished().message

        assertEquals(listOf("before!", "after!"), message.texts())
    }

    @Test
    fun `pending parts start a new turn and go out with the first request`() = runTest {
        val noticeHooks = PendingHooks(hooks, listOf(notice("a")))
        provider.stream {
            text("seen")
            finish()
        }

        val events = runToEnd(hooks = noticeHooks)

        val message = events.finished().message
        assertEquals(notice("a"), message.parts.first())
        assertEquals(listOf("seen"), message.texts())
        assertEquals(model.id, message.modelId)
        assertEquals(notice("a"), provider.requests.single().messages.last().parts.single())
        // 追加的 part 不算这一步生成的
        assertEquals(listOf(1), hooks.newPartsFrom)
        assertEquals(setOf(message.id), events.messageIds())
    }

    @Test
    fun `pending parts are appended after executed tools`() = runTest {
        val noticeHooks = PendingHooks(hooks, emptyList(), listOf(notice("a")))
        provider.stream {
            toolCall("call-1", "search")
            finish()
        }
        provider.stream {
            text("done")
            finish()
        }

        val message = runToEnd(request(tools = listOf(tool("search"))), noticeHooks).finished().message

        assertEquals(
            listOf(UIMessagePart.Tool::class, UIMessagePart.Notice::class, UIMessagePart.Text::class),
            message.parts.map { it::class },
        )
        assertEquals(notice("a"), provider.requests[1].messages.last().parts.last())
    }

    @Test
    fun `a message ending with a notice is answered as a new turn`() = runTest {
        val noticeHooks = PendingHooks(hooks, listOf(notice("b")))
        provider.stream {
            text("handled")
            finish()
        }

        val message = runToEnd(
            request(messages = listOf(UIMessage.user("hi"), assistant(notice("a")))),
            noticeHooks,
        ).finished().message

        assertEquals(listOf(notice("a"), notice("b")), message.parts.take(2))
        assertEquals(listOf("handled"), message.texts())
        assertEquals(model.id, message.modelId)
    }

    @Test
    fun `continuing a reply does not ask for pending parts`() = runTest {
        val noticeHooks = PendingHooks(hooks, listOf(notice("a")))
        provider.stream {
            text(" more", id = "more")
            finish()
        }

        val message = runToEnd(
            request(messages = listOf(UIMessage.user("hi"), assistant(UIMessagePart.Text("partial")))),
            noticeHooks,
        ).finished().message

        assertEquals(0, noticeHooks.calls)
        assertTrue(message.parts.none { it is UIMessagePart.Notice })
    }

    @Test
    fun `pending parts are told which message they extend`() = runTest {
        val currents = mutableListOf<UIMessage?>()
        val recording = object : AgentHooks by PendingHooks(hooks) {
            override suspend fun pendingParts(current: UIMessage?): List<UIMessagePart> {
                currents += current
                return emptyList()
            }
        }
        provider.stream {
            toolCall("call-1", "search")
            finish()
        }
        provider.stream {
            text("done")
            finish()
        }

        runToEnd(request(tools = listOf(tool("search"))), recording)

        // 第一步还没有助手消息；工具执行完之后，钩子才拿得到带工具结果的那条
        assertEquals(2, currents.size)
        assertNull(currents[0])
        assertEquals(listOf("search"), currents[1]?.getTools()?.map { it.toolName })
    }

    @Test
    fun `synthetic pending parts and empty stream chunks do not acknowledge a failed request`() = runTest {
        var acknowledgements = 0
        val synthetic = UIMessagePart.Tool("synthetic", "reminder", "{}", output = ok())
        val outputHooks = object : AgentHooks by PendingHooks(hooks, listOf(synthetic)) {
            override suspend fun prepareStep(messages: List<UIMessage>) =
                hooks.prepareStep(messages).copy(onProviderOutput = { acknowledgements++ })
        }
        val failure = IOException("lost connection before output")
        provider.stream {
            emit(StreamChunk.TextStart("empty"))
            emit(StreamChunk.TextDelta("empty", ""))
            emit(StreamChunk.ReasoningStart("placeholder"))
            emit(StreamChunk.ImageStart("placeholder"))
            usage(5, 0)
            throw failure
        }

        assertEquals(failure, runCatching { runToEnd(hooks = outputHooks) }.exceptionOrNull())
        assertEquals(0, acknowledgements)
        assertEquals(listOf(synthetic), provider.requests.single().messages.last().parts)
    }

    @Test
    fun `cancelling before provider output does not acknowledge delivery`() = runTest {
        var acknowledgements = 0
        val waitingForOutput = CompletableDeferred<Unit>()
        val outputHooks = object : AgentHooks by hooks {
            override suspend fun prepareStep(messages: List<UIMessage>) =
                hooks.prepareStep(messages).copy(onProviderOutput = { acknowledgements++ })
        }
        provider.stream {
            emit(StreamChunk.TextStart("empty"))
            waitingForOutput.complete(Unit)
            awaitCancellation()
        }

        val job = launch { runToEnd(hooks = outputHooks) }
        waitingForOutput.await()
        job.cancelAndJoin()

        assertEquals(0, acknowledgements)
    }

    @Test
    fun `metadata-only completion does not acknowledge existing output`() = runTest {
        var acknowledgements = 0
        val outputHooks = object : AgentHooks by hooks {
            override suspend fun prepareStep(messages: List<UIMessage>) =
                hooks.prepareStep(messages).copy(onProviderOutput = { acknowledgements++ })
        }
        provider.stream {
            usage(5, 0)
            finish()
        }
        val history = listOf(UIMessage.user("hi"), UIMessage.assistant("earlier output"))

        val finished = runToEnd(request(messages = history), outputHooks).finished()

        assertEquals(listOf("earlier output"), finished.message.texts())
        assertEquals(0, acknowledgements)
    }

    @Test
    fun `acknowledgement occurs at first provider output only across attempts`() = runTest {
        var acknowledgements = 0
        val outputHooks = object : AgentHooks by hooks {
            override suspend fun prepareStep(messages: List<UIMessage>) =
                hooks.prepareStep(messages).copy(onProviderOutput = { acknowledgements++ })
        }
        provider.stream {
            usage(5, 0)
            throw IOException("failed before output")
        }
        provider.stream {
            assertEquals(0, acknowledgements) // neither metadata nor Retrying signalled delivery
            text("partial")
            assertEquals(1, acknowledgements)
            throw IOException("failed after output")
        }
        provider.stream {
            text("complete")
            finish()
        }

        val finished = runToEnd(request(retry = RetryPolicy.NETWORK), outputHooks).finished()

        assertEquals(listOf("complete"), finished.message.texts())
        assertEquals(1, acknowledgements)
    }

    @Test
    fun `non-streaming output acknowledges a new tool call but not an empty result`() = runTest {
        var acknowledgements = 0
        val outputHooks = object : AgentHooks by hooks {
            override suspend fun prepareStep(messages: List<UIMessage>) =
                hooks.prepareStep(messages).copy(onProviderOutput = { acknowledgements++ })
        }
        provider.result(assistant(), usage = TokenUsage(promptTokens = 5, completionTokens = 0))
        provider.result(assistant(UIMessagePart.Tool("call-1", "search", "{}")))

        runToEnd(request(stream = false), outputHooks)
        assertEquals(0, acknowledgements)
        runToEnd(request(stream = false, tools = listOf(tool("search")), maxSteps = 1), outputHooks)
        assertEquals(1, acknowledgements)
    }

    @Test
    fun `request-only guidance appears once without an extra model call`() = runTest {
        val guidance = UIMessage.user("live steering").copy(isSynthetic = true)
        var claims = 0
        val steeringHooks = object : AgentHooks by hooks {
            override suspend fun pendingParts(current: UIMessage?): List<UIMessagePart> {
                claims++
                return emptyList()
            }

            override suspend fun prepareStep(messages: List<UIMessage>): StepRequest {
                val step = hooks.prepareStep(messages)
                return step.copy(messages = step.messages.withRequestInjectionsForTest(guidance))
            }
        }
        provider.stream {
            text("done")
            finish()
        }

        val finished = runToEnd(hooks = steeringHooks).finished()

        assertEquals(AgentFinishReason.Completed, finished.reason)
        assertEquals(1, claims)
        assertEquals(1, provider.requests.size)
        assertEquals(1, provider.requests.single().messages.count { it.id == guidance.id })
        assertTrue(guidance.getTools().isEmpty())
        assertTrue(finished.message.parts.none { it is UIMessagePart.Tool })
    }

    @Test
    fun `guidance arriving after the last checkpoint stays waiting on ordinary completion`() = runTest {
        var waiting = false
        var claims = 0
        val steeringHooks = object : AgentHooks by hooks {
            override suspend fun pendingParts(current: UIMessage?): List<UIMessagePart> {
                if (waiting) claims++
                return emptyList()
            }

            override suspend fun finishStep(message: UIMessage, newPartsFrom: Int): UIMessage {
                waiting = true
                return hooks.finishStep(message, newPartsFrom)
            }
        }
        provider.stream {
            text("ordinary answer")
            finish()
        }

        val finished = runToEnd(hooks = steeringHooks).finished()

        assertEquals(AgentFinishReason.Completed, finished.reason)
        assertTrue(waiting)
        assertEquals(0, claims)
        assertEquals(1, provider.requests.size)
    }

}

/** 按调用顺序依次返回预设的响应，并记录每次请求 */
private class FakeProvider : Provider<ProviderSetting> {
    data class Request(val messages: List<UIMessage>, val params: TextGenerationParams)

    val requests = mutableListOf<Request>()
    private val streams = ArrayDeque<suspend FlowCollector<StreamChunk>.() -> Unit>()
    private val results = ArrayDeque<TextGenerationResult>()

    fun stream(block: suspend FlowCollector<StreamChunk>.() -> Unit) {
        streams += block
    }

    fun result(message: UIMessage, usage: TokenUsage? = null) {
        results += TextGenerationResult(id = "result", model = "test-model", message = message, usage = usage)
    }

    override suspend fun listModels(providerSetting: ProviderSetting): List<Model> = emptyList()

    override suspend fun generateText(
        providerSetting: ProviderSetting,
        messages: List<UIMessage>,
        params: TextGenerationParams,
    ): TextGenerationResult {
        requests += Request(messages, params)
        return results.removeFirst()
    }

    override suspend fun streamText(
        providerSetting: ProviderSetting,
        messages: List<UIMessage>,
        params: TextGenerationParams,
    ): Flow<StreamChunk> {
        requests += Request(messages, params)
        val block = streams.removeFirst()
        return flow { block() }
    }
}

private class RecordingHooks(private val model: Model) : AgentHooks {
    val prepared = mutableListOf<List<UIMessage>>()
    val newPartsFrom = mutableListOf<Int>()

    override suspend fun prepareStep(messages: List<UIMessage>): StepRequest {
        prepared += messages
        return StepRequest(messages, TextGenerationParams(model = model))
    }

    override suspend fun finishStep(message: UIMessage, newPartsFrom: Int): UIMessage {
        this.newPartsFrom += newPartsFrom
        return message
    }
}

/** 依次返回预设的 pending parts，用完后返回空 */
private class PendingHooks(
    delegate: AgentHooks,
    vararg batches: List<UIMessagePart>,
) : AgentHooks by delegate {
    private val batches = ArrayDeque(batches.toList())
    var calls = 0

    override suspend fun pendingParts(current: UIMessage?): List<UIMessagePart> {
        calls++
        return batches.removeFirstOrNull().orEmpty()
    }
}

private fun notice(name: String) = UIMessagePart.Notice(title = name, text = "<notice>$name</notice>")

private suspend fun FlowCollector<StreamChunk>.text(text: String, id: String = "text") {
    emit(StreamChunk.TextStart(id))
    emit(StreamChunk.TextDelta(id, text))
    emit(StreamChunk.TextEnd(id))
}

private suspend fun FlowCollector<StreamChunk>.toolCall(id: String, name: String, input: String = "{}") {
    emit(StreamChunk.ToolCallStart(id, name))
    emit(StreamChunk.ToolCallDelta(id, inputDelta = input))
    emit(StreamChunk.ToolCallEnd(id))
}

private suspend fun FlowCollector<StreamChunk>.usage(prompt: Int, completion: Int) {
    emit(StreamChunk.Usage(TokenUsage(promptTokens = prompt, completionTokens = completion)))
}

private suspend fun FlowCollector<StreamChunk>.finish() {
    emit(StreamChunk.Finish(finishReason = "stop"))
}

private fun tool(
    name: String,
    needsApproval: Boolean = false,
    execute: suspend (JsonElement) -> List<UIMessagePart> = { ok() },
) = Tool(name = name, description = name, needsApproval = { needsApproval }, execute = execute)

private fun ok() = listOf(UIMessagePart.Text("ok"))

private fun assistant(vararg parts: UIMessagePart) = UIMessage(role = MessageRole.ASSISTANT, parts = parts.toList())

private fun UIMessage.tool(id: String) = getTools().single { it.toolCallId == id }

private fun UIMessage.texts() = parts.filterIsInstance<UIMessagePart.Text>().map { it.text }

private fun UIMessage.withApproval(id: String, state: ToolApprovalState) = copy(
    parts = parts.map { part ->
        if (part is UIMessagePart.Tool && part.toolCallId == id) part.copy(approvalState = state) else part
    }
)

private fun UIMessagePart.Tool.outputText() =
    output.filterIsInstance<UIMessagePart.Text>().joinToString("") { it.text }

private fun List<AgentEvent>.finished() = last() as AgentEvent.Finished

private fun List<AgentEvent>.messageIds() =
    filterIsInstance<AgentEvent.MessageUpdated>().map { it.message.id }.toSet()

private fun List<UIMessage>.withRequestInjectionsForTest(message: UIMessage): List<UIMessage> =
    (this + message).distinctBy { it.id }
