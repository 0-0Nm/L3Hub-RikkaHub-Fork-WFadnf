package me.rerere.rikkahub.data.model

import org.junit.Assert.*
import org.junit.Test

class HandoverNoteTest {
    @Test fun receiptComparesPersistedReferencesAndKeepsDraftSeparate() {
        val id = kotlin.uuid.Uuid.random()
        val rows = listOf(TodoItem("sensitive"))
        val config = ConversationConfig(relayIsolated = true, mcpServers = setOf(id), enabledSkills = setOf("private"))
        val selection = RelaySelection(config, setOf(id), 0, 1, 2)
        val target = Conversation(assistantId = id, messageNodes = emptyList(), config = config, todos = rows, lorebookIds = setOf(id))
        val summary = selection.receipt(rows, true, target)
        assertEquals("清单1项 · 配置：MCP 1（不可用2） · 技能 1（不可用1） · 世界书 1", summary)
        assertEquals("携带未核验", selection.receipt(rows, true, null))
        assertTrue(selection.receipt(rows, true, target.copy(config = null)).contains("配置缺失"))
        val empty = target.copy(todos = emptyList(), lorebookIds = emptySet())
        assertTrue(selection.receipt(rows, false, empty).startsWith("清单未选"))
        assertTrue(selection.receipt(emptyList(), false, empty).startsWith("清单无内容"))
        assertTrue(selection.receipt(rows, true, empty).contains("清单缺失"))
        assertTrue(selection.receipt(rows, true, empty).contains("世界书 0（缺失1）"))
        val changed = target.copy(config = config.copy(enabledSkills = setOf("other")))
        assertTrue(selection.receipt(rows, true, changed).contains("技能 不符"))
    }

    @Test fun onlyMatchingPageConsumesOnceIncludingNoJump() {
        val source = kotlin.uuid.Uuid.random()
        val target = kotlin.uuid.Uuid.random()
        val box = RelayMailbox()
        val item = RelayNotice(source, target, "清单未选", false)
        assertNull(box.take(item, target))
        box.post(item)
        assertNull(box.take(item, kotlin.uuid.Uuid.random()))
        assertEquals("已接力 · 清单未选", box.take(item, target))
        assertNull(box.take(item, source))
        box.post(item)
        assertEquals("已创建 · 未跳转 · 清单未选", box.take(item, source))
        assertNull(box.take(item, target))
    }

    @Test fun relayPlanDefaultsOverridesAndOldReservations() {
        val rows = listOf(TodoItem("task"))
        val old = RelayPolicy()
        val changed = RelayPolicy(quick = false, automatic = true)
        assertTrue(RelayPlan(rows, RelayEntry.Quick, old).carry)
        assertFalse(RelayPlan(rows, RelayEntry.Quick, changed).carry)
        val auto = RelayPlan(rows, RelayEntry.Countdown, old, ticket = "old")
        assertFalse(auto.carry)
        assertTrue(auto.valid(rows, old, 2, "old"))
        assertFalse(auto.valid(rows, changed, 2, "old"))
        assertFalse(auto.valid(rows, old, 2, "new"))
        assertFalse(auto.valid(rows, old, 1, "old"))
        assertTrue(RelayPlan(rows, RelayEntry.Countdown, changed, ticket = "new").carry)
        assertFalse(RelayPlan(rows, RelayEntry.Preview, old, false).carry)
        assertTrue(RelayPlan(rows, RelayEntry.Preview, changed, true).carry)
        for (entry in RelayEntry.values()) {
            val empty = RelayPlan(emptyList(), entry, RelayPolicy(true, true), true, "t")
            assertFalse(empty.carry)
            assertFalse(empty.valid(rows, RelayPolicy(true, true), 2, "t"))
        }
    }

    @Test fun nestedCopyKeepsCancelledAndRefusesChangedSnapshot() {
        val rows = mutableListOf(TodoItem("root", id = "r"),
            TodoItem("branch", TodoStatus.IN_PROGRESS, "b", "r"),
            TodoItem("skip", TodoStatus.CANCELLED, "s", "b"),
            TodoItem("done", TodoStatus.COMPLETED, "d", "b"))
        val source = Conversation(assistantId = kotlin.uuid.Uuid.random(), messageNodes = emptyList(), todos = rows)
        val plan = RelayPlan(rows, RelayEntry.Quick, RelayPolicy())
        val target = source.relayTarget(plan.carry)
        assertEquals(rows, target.todos)
        assertNotSame(rows[2], target.todos[2])
        rows[2] = rows[2].copy(content = "new")
        assertFalse(plan.valid(rows, RelayPolicy(), 1, null))
        assertEquals("skip", target.todos[2].content)
        assertTrue(runCatching { source.copy(todos = rows.drop(1)).relayTarget(true) }.isFailure)
    }

    @Test fun draftLabelNeedsBothRelayLinkAndUnsentHandover() {
        val body = handoverText(handoverFields)
        assertNull(relayReviewLabel(null, true, body))
        assertNull(relayReviewLabel("prior", false, body))
        assertNull(relayReviewLabel("prior", true, "普通输入"))
        assertTrue(relayReviewLabel("prior", true, body)!!.contains("待审阅，未发送"))
        for (prefix in listOf("含 AI 候选，需独立核对。", "含 AI 候选内容，需独立核对，不代表授权。")) {
            assertTrue(relayReviewLabel("prior", true, prefix + "\n" + body)!!.contains("含 AI 候选"))
        }
        assertFalse(body.contains("待审阅，未发送"))
    }

    @Test fun budgetReminderRequiresRealUsageAndExplicitThreshold() {
        assertFalse(relayThreshold(null, 100, 80))
        assertFalse(relayThreshold(100, 0, 80))
        assertFalse(relayThreshold(100, 100, 0))
        assertFalse(relayThreshold(799, 1000, 80))
        assertTrue(relayThreshold(800, 1000, 80))
        assertTrue(relayThreshold(Int.MAX_VALUE, Int.MAX_VALUE, 90))
    }
    @Test fun oldDraftAndEditedTitleRoundTrip() {
        val json = me.rerere.rikkahub.utils.JsonInstant
        val old = json.decodeFromString<SavedHandover>(
            """{"values":["a","","","","","",""],"ai":true,"captured":"2026-12-21T22:00:00+08:00"}"""
        ).checked()
        assertEquals("", old.title)
        val edited = old.copy(title = "用户手改")
        assertEquals(edited, json.decodeFromString<SavedHandover>(json.encodeToString(edited)).checked())
        assertTrue(runCatching { old.copy(title = "a\nb").checked() }.isFailure)
    }

    @Test fun titleIsOptionalMetadataNotAnEighthSection() {
        fun input(raw: String) = kotlinx.serialization.json.Json.parseToJsonElement(raw) as kotlinx.serialization.json.JsonObject
        val body = input("""{"next":"go"}""")
        val titled = input("""{"next":"go","title":"  建议  "}""")
        assertEquals("", me.rerere.rikkahub.data.ai.tools.draftTitle(body))
        assertEquals("建议", me.rerere.rikkahub.data.ai.tools.draftTitle(titled))
        assertEquals(me.rerere.rikkahub.data.ai.tools.draftFields(body),
            me.rerere.rikkahub.data.ai.tools.draftFields(titled))
        listOf("""{"title":"only"}""", """{"title":1,"next":"go"}""",
            """{"title":null,"next":"go"}""", """{"next":"go","folderId":"bad"}""",
            """{"title":"${"x".repeat(121)}","next":"go"}""").forEach { raw ->
            assertTrue(runCatching { me.rerere.rikkahub.data.ai.tools.draftFields(input(raw)) }.isFailure)
        }
    }

    @Test fun blankContinuesForkSequenceButExplicitTitleWins() {
        val taken = setOf("项目(3)", "手改")
        assertEquals("项目(4)", relayTitle("项目(2)", "  ", taken))
        assertEquals("未命名会话(1)", relayTitle("", "", taken))
        assertEquals("手改", relayTitle("项目(2)", " 手改 ", taken))
    }

    @Test fun inheritOnlyCurrentSameAssistantFolderWithoutCopyingWorkspaceState() {
        val id = kotlin.uuid.Uuid.random()
        val source = Conversation(assistantId = kotlin.uuid.Uuid.random(), messageNodes = emptyList(),
            folderId = id, workspaceCwds = mapOf("private" to "/secret"))
        val row = me.rerere.rikkahub.data.db.entity.FolderEntity(id.toString(), source.assistantId.toString(),
            "folder", createAt = 0L, workspaceId = kotlin.uuid.Uuid.random().toString())
        assertEquals(id, source.relayFolderId(source, row))
        assertNull(source.relayFolderId(source, null))
        assertNull(source.relayFolderId(source.copy(folderId = null), row))
        assertNull(source.relayFolderId(source, row.copy(assistantId = "foreign")))
        assertNull(source.relayFolderId(source, row.copy(id = "other")))
        assertTrue(runCatching { source.relayFolderId(source.copy(assistantId = kotlin.uuid.Uuid.random()), row) }.isFailure)
        val target = source.relayTarget(false, "手改")
        assertEquals("手改", target.title)
        assertNull(target.config)
        assertTrue(target.workspaceCwds.isEmpty())
    }

    @Test fun draftRestoresOnlySevenFieldsAndOriginFlag() {
        val draft = SavedHandover(listOf("one", "", "", "two", "", "", ""), true, "2026-12-21T22:00:00+08:00")
        val json = me.rerere.rikkahub.utils.JsonInstant
        assertEquals(draft, json.decodeFromString<SavedHandover>(json.encodeToString(draft)).checked())
        assertTrue(runCatching { draft.copy(values = emptyList()).checked() }.isFailure)
        assertTrue(runCatching { draft.copy(values = List(7) { "x".repeat(16000) }).checked() }.isFailure)
    }

    @Test fun projectSnapshotsAreExplicitAndRejectConflictingSources() {
        val root = java.nio.file.Files.createTempDirectory("fact-test").toFile()
        try {
            val shelf = ProjectFactShelf(root)
            val source = kotlin.uuid.Uuid.random().toString()
            val values = listOf("name", "goal", "rev", "manual", "today")
            val row = shelf.save(source, values)
            assertEquals(values, ProjectFactShelf(root).list().single().fill(List(5) { "" }))
            assertTrue(runCatching { row.fill(listOf("different", "", "", "", "")) }.isFailure)
            shelf.remove(row)
            assertTrue(shelf.list().isEmpty())
        } finally { root.deleteRecursively() }
    }

    @Test fun quotesExcludeSyntheticAndPrivateToolBodies() {
        val tool = me.rerere.ai.ui.UIMessagePart.Tool("id", "sample", "private-input", listOf(me.rerere.ai.ui.UIMessagePart.Text("private-output")))
        val sample = me.rerere.ai.ui.UIMessage.assistant("ordinary").copy(parts = listOf(tool))
        val chat = Conversation(assistantId = kotlin.uuid.Uuid.random(), messageNodes = listOf(
            me.rerere.ai.ui.UIMessage.user("visible").toMessageNode(), sample.toMessageNode(),
            me.rerere.ai.ui.UIMessage.user("private-notice").copy(isSubAgentNotice = true).toMessageNode()))
        val text = quoteExcerpts(chat.excerpts(1, 3, true, false, true))
        assertTrue(text.contains("visible") && text.contains("sample"))
        assertFalse(text.contains("private"))
        assertTrue(runCatching { chat.excerpts(1, 30, true, true, true) }.isFailure)
    }

    @Test fun validateCandidateWithoutAdopting() {
        val fields = me.rerere.rikkahub.data.ai.tools.draftFields(kotlinx.serialization.json.JsonObject(mapOf(
            "next" to kotlinx.serialization.json.JsonPrimitive("next task"))))
        assertEquals(7, fields.size)
        assertEquals("next task", fields[3])
        assertTrue(runCatching { me.rerere.rikkahub.data.ai.tools.draftFields(kotlinx.serialization.json.JsonObject(mapOf(
            "verified" to kotlinx.serialization.json.JsonPrimitive("x".repeat(4001))))) }.isFailure)
    }

    @Test fun localDraftDoesNotClaimTaskCompletionAsEvidenceOrReplaceEdits() {
        val local = localHandover("case", "bot", listOf(TodoItem("unverified", TodoStatus.COMPLETED),
            TodoItem("pending"), TodoItem("cancelled", TodoStatus.CANCELLED)), false)
        assertFalse(local[0].contains("unverified"))
        assertTrue(local[1].contains("unverified"))
        assertTrue(local[3].contains("pending"))
        assertFalse(local.joinToString().contains("cancelled"))
        assertEquals("manual", mergeEmpty(List(7) { "manual" }, local)[3])
    }

    @Test fun successorIsAnIndependentBlankConversation() {
        val source = Conversation(assistantId = kotlin.uuid.Uuid.random(), messageNodes = emptyList(),
            customSystemPrompt = "private", workspaceCwd = "/private", todos = listOf(TodoItem("test", id = "x")))
        val target = source.relayTarget(true)
        assertNotEquals(source.id, target.id)
        assertEquals(source.todos, target.todos)
        assertTrue(target.todos !== source.todos)
        assertNull(target.todosOwnerNodeId)
        assertNull(target.config)
        assertNull(target.customSystemPrompt)
        assertNull(target.workspaceCwd)
        assertTrue(target.messageNodes.isEmpty())
        assertTrue(source.relayTarget(false).todos.isEmpty())
        assertTrue(relayReady(source, source, false, false))
        assertFalse(relayReady(source, source, true, false))
        assertFalse(relayReady(source, source, false, true))
        assertFalse(relayReady(source.copy(title = "changed"), source, false, false))
    }

    @Test fun unknownRemoteCannotBorrowBuildNumber() {
        val note = projectEvidence(listOf("project", "new", "", "", ""), "origin", "host", "installed", "now")
        assertTrue(note.contains("远端分支与提交：未知"))
        assertTrue(note.contains("本机在装（系统查询）：installed"))
        assertTrue(note.contains("开发目标版本：new"))
        assertTrue(note.contains("未联网核验"))
    }

    @Test fun distinguishEvidenceFromSuggestions() {
        val note = handoverText(listOf("checked", "not tested", "unknown", "next", "no", "maybe", "pending"))
        assertTrue(note.contains("用户决定与否决\nno"))
        assertTrue(note.contains("AI 建议（未确认）\nmaybe"))
        assertTrue(note.contains("不代表新授权"))
    }
    @Test fun neverSuggestCancelledOrCompletedRows() {
        val rows = List(12) { TodoItem("item $it") } + listOf(TodoItem("skip", TodoStatus.CANCELLED),
            TodoItem("done", TodoStatus.COMPLETED), TodoItem("active", TodoStatus.IN_PROGRESS))
        val result = pendingForHandover(rows)
        assertTrue(result.startsWith("- 进行中 active"))
        assertFalse(result.contains("skip"))
        assertFalse(result.contains("done"))
        assertTrue(result.contains("另有 5 项"))
    }
}
