package me.rerere.rikkahub.data.agentlab

import kotlinx.serialization.json.*
import lab.agent.bridge.v1.IAlbpBridge
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class AlbpMcpTest {
    @Test fun strictPreviewRequiresExactSelfIntent() {
        val data = """{"intent":{"workspace_type":"TEXT","reason":"inspect","duration_ms":123,"allow_rebind":false,"requested_operations":["lab_list"],"requested_capabilities":["source.read"]}}"""
        fun parse(s: String) = AlbpMcp.proposal(s, setOf("lab_list"))
        val i = parse(data)
        assertEquals(listOf("lab_list"), AlbpMcp.confirmedProposal(i).requested)
        for (bad in listOf(data.replace("123", "0"), data.replace("123", "\"123\""),
            data.replace("source.read", "source.edit"), data.replace("lab_list", "lab_read"),
            data.replace("\"reason\"", "\"reason\":\"other\",\"reason\""),
            data.replace("false", "false,\"grant_id\":\"g\""), data.replace("false", "false,\"beneficiary\":{}"),
            data.dropLast(1) + ",\"request_id\":\"r\"}")) assertTrue(runCatching { parse(bad) }.isFailure)
    }

    private val peer = Peer("lab", 1)
    private val owner = Owner(UUID.randomUUID(), UUID.randomUUID(), peer)
    private val run = StudioRun(StudioScope(owner, listOf(UUID.randomUUID()), "p", "s"), Attempt("t", "r"), 1, 1, LocalPhase.CREATED)
    private val route = PairRoute(peer, "studio", "pair")
    private fun json(s: String) = AlbpJson.read(s.toByteArray())
    private val ctx = json("""{"context_id":"c","context_generation":1}""")
    private val files = AlbpMcp.Action.Files("p", "g", 2)
    private val edit = AlbpMcp.Action.Edit(UUID.randomUUID(), "p", "g", 2, "a", 1, "旧", "新")

    private inner class Fake(private val subject: StudioRun = run) : AlbpMcp.Lease, AlbpMcp.Journal, IAlbpBridge {
        override val profile = "1-draft2"
        override val studio = "studio"
        override val lab = "lab"
        override val pairing = "pair"
        override val generation = 1L
        var local = AlbpMcp.Local(1, UUID.randomUUID(), AlbpMcp.Target("p", "g", 2),
            setOf("source.read", "source.edit", "source.create"), false, null)
        var own: String? = "a"
        var state = "ACTIVE"
        var gen = 2L
        var allowed = "[\"lab_list\",\"lab_edit\",\"lab_read\",\"lab_write\"]"
        var tools = listOf("lab_list", "lab_edit", "workspace_request", "workspace_request_status", "lab_read", "lab_write")
        var advertised = tools
        var online = true
        override fun local(run: StudioRun, ctx: JsonObject) = local.takeIf { allow }
        override fun request(run: StudioRun, ref: UUID) = own.takeIf { ref == local.requestRef }
        var allow = true
        var path = "/albp/v1/mcp"
        var clock = 0L
        var fault = ""
        var manualReply = "{}"
        var taken: AlbpInbox.Operation? = null
        val bindings = mutableListOf<JsonObject>()
        val bodies = mutableListOf<ByteArray>()
        val messages = mutableListOf<JsonObject>()
        override fun asBinder(): android.os.IBinder = error("no Binder")
        override fun authorizedBridge(method: String, params: JsonObject, operation: String?) = this
        override fun online(run: StudioRun, route: PairRoute, ctx: JsonObject) = online
        override fun permits(run: StudioRun, ctx: JsonObject, action: AlbpMcp.Action, grant: JsonObject?) = allow
        override fun current(run: StudioRun, claim: AlbpInbox.Operation?) = claim == taken
        override fun take(run: StudioRun, revision: AlbpInbox.Revision): AlbpInbox.Operation? {
            if (taken != null || fault == "journal") return null
            return AlbpInbox.Operation("op", revision, if (revision.change == AlbpInbox.Change.REQUEST) "req" else null,
                null, AlbpInbox.Phase.UNKNOWN, null).also { taken = it }
        }
        override fun exchange(request: ByteArray): ByteArray {
            val q = AlbpWire.request(request)
            assertFalse("operation_id" in q)
            val value = when (q.text("method")) {
                "bridge.capabilities" -> """{"methods":["call.issue","context.status","grant.status"],"tools":${JsonArray(advertised.map { JsonPrimitive(it) })},"capabilities":["source.read","source.edit","source.create"],"event_types":[],"mcp_port":51823,"mcp_path":"$path"}"""
                "context.status" -> """{"ctx":$ctx,"identity":${initialIdentity(subject)},"state":"BOUND","grant_ids":["g"],"request_ids":["a"]}"""
                "grant.status" -> """{"grant_id":"g","grant_generation":$gen,"request_id":"a","decision_id":"b","resource_type":"PROJECT","resource_id":"p","allowed_operations":$allowed,"state":"$state","valid_until":9007199254740991,"allow_rebind":false,"binding":$ctx}"""
                "call.issue" -> {
                    bindings.add(q.obj("params"))
                    if (fault == "expired") clock += 30000000000L
                    if (fault == "offline") online = false
                    val ticket = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) {
                        if (fault == "reuse") 0.toByte() else bindings.size.toByte()
                    })
                    """{"ticket":"$ticket","ttl_ms":30000}"""
                }
                else -> throw AssertionError()
            }
            return """{"protocol_version":"ALBP/1","profile":"1-draft2","rpc_id":"${q.text("rpc_id")}","ok":true,"result":$value}""".toByteArray()
        }
        var effective = ctx
        val post = AlbpMcp.Post { request, fresh ->
            assertTrue(fresh()); assertEquals("http://127.0.0.1:51823/albp/v1/mcp", request.url.toString())
            assertEquals("POST", request.method)
            assertTrue(request.header("Authorization") == null)
            val body = requireNotNull(request.body)
            assertTrue(body.isOneShot())
            val buffer = okio.Buffer()
            body.writeTo(buffer)
            assertThrows(AlbpFault::class.java) { body.writeTo(buffer) }
            val bytes = buffer.readByteArray()
            bodies.add(bytes)
            val msg = AlbpJson.mcp(bytes)
            messages.add(msg)
            val binding = bindings.last()
            assertEquals(PairProof.digest(bytes.decodeToString()), binding.text("body_sha256"))
            assertEquals(effective, binding["ctx"])
            val method = msg.text("method")
            assertEquals(if (method == "initialize") null else "2025-03-26", request.header("MCP-Protocol-Version"))
            if (method != "tools/call") assertEquals(setOf("ctx", "tool", "body_sha256"), binding.keys)
            when {
                fault == "redirect" -> AlbpMcp.Http(307, byteArrayOf())
                fault == "401" -> AlbpMcp.Http(401, """{"ok":false,"error":{"code":"TICKET_USED","action":"REFRESH"}}""".toByteArray(), true)
                method == "notifications/initialized" -> {
                    assertFalse("id" in msg)
                    AlbpMcp.Http(202, if (fault == "notice") byteArrayOf(1) else byteArrayOf())
                }
                else -> {
                    val result = when (method) {
                        "initialize" -> """{"protocolVersion":"2025-03-26","capabilities":{"tools":{"listChanged":false}},"serverInfo":{"name":"lab","version":"1"}}"""
                        "tools/list" -> buildJsonObject {
                            putJsonArray("tools") {
                                for (name in tools) addJsonObject {
                                    put("name", name); putJsonObject("inputSchema") { put("type", "object") }
                                }
                            }
                        }.toString().also { if (fault == "revoke") state = "REVOKED" }
                        else -> {
                            if (fault == "lost") error("lost")
                            val args = msg.obj("params").obj("arguments")
                            val data = when (binding.text("tool")) {
                                "lab_search", "lab_diff", "lab_checkpoint", "lab_submit" -> manualReply
                                "lab_read" -> """{"version":1,"text":"🌱甲","nextOffset":${args.number("offset") + 2}}"""
                                "workspace_request_status" -> """{"request_id":"a","request_version":1,"intent":{"workspace_type":"TEXT","reason":"x","duration_ms":1,"allow_rebind":false,"requested_operations":["lab_read"],"requested_capabilities":["source.read"]},"requester":$ctx,"beneficiary":$ctx,"expires_at":1,"state":"PENDING"}"""
                                "lab_write", "lab_edit" -> """{"operation_id":"op","receipt_id":"rc","committed_at":1}"""
                                "workspace_request" -> """{"request_id":"req","request_version":1,"intent":${args["intent"]},"requester":$ctx,"beneficiary":$ctx,"expires_at":1,"state":"PENDING"}"""
                                else -> """{"version":1,"files":[]}"""
                            }
                            val text = JsonPrimitive("""{"ok":true,"result":$data}""")
                            """{"content":[{"type":"text","text":$text}]}"""
                        }
                    }
                    val id = if (fault == "id") "x" else msg.text("id")
                    AlbpMcp.Http(200, """{"jsonrpc":"2.0","id":"$id","result":$result}""".toByteArray())
                }
            }
        }
        val client = AlbpMcp.fixture(subject, route, this, this, post) { clock }
    }

    @Test fun editRequiresCompleteBoundedSourceAndOneExactOccurrence() {
        fun plan(body: String, old: String, new: String = "", offset: Long = 0, next: Long? = null) =
            EditPreview.prepare(RestrictedPage(body, "a.kt", offset, next, null) { true }, 1, old, new)
        assertEquals("", plan("甲", "甲")?.after)
        assertNull(plan("aaa", "aa"))
        assertNull(plan("a a", "a"))
        assertNull(plan("a", "b"))
        assertNull(plan("a", ""))
        assertNull(plan("a", "a", "a"))
        assertNull(plan("a", "a", offset = 2))
        assertNull(plan("a", "a", next = 1))
        assertNull(plan("a" + "b".repeat(4096), "a"))
        assertNull(plan("ab", "a", "🌱".repeat(4096)))
        assertNotNull(plan("a", "a", "🌱".repeat(4096)))
    }

    @Test fun readyProjectUsesDedicatedTicketsAndVersionedPages() {
        fun call(f: Fake, action: AlbpMcp.Action, preview: EditPreview? = null, receive: (String) -> Unit = {}): AlbpMcp.Response {
            val waiting = run.copy(phase = LocalPhase.WAITING_WORKSPACE)
            val grant = json("""{"grant_id":"g","grant_generation":2,"request_id":"a","resource_type":"PROJECT","resource_id":"p","allowed_operations":${f.allowed},"state":"ACTIVE","valid_until":9007199254740991,"binding":$ctx}""")
            return AlbpMcp.sourceCall(waiting, route, ctx, f.local, grant,
                json("""{"project_id":"p","revision":1,"revision_id":"rev","state":"ACTIVE"}"""), action, f,
                { f.online && f.state == "ACTIVE" }, { method, params, _ -> when (method) {
                    "bridge.capabilities" -> json("""{"methods":["call.issue","context.status","grant.status","snapshot.status","delivery.status","operation.status","receipt.get"],"tools":${JsonArray(f.advertised.map { JsonPrimitive(it) })},"capabilities":["source.read","source.create","source.edit","source.search","project.snapshot","delivery.submit"],"mcp_port":51823,"mcp_path":"/albp/v1/mcp"}""")
                    "context.status" -> json("""{"ctx":$ctx,"identity":${registeredIdentity(waiting)},"state":"BOUND","request_ids":[],"grant_ids":["g"]}""")
                    "grant.status" -> grant
                    "call.issue" -> {
                        f.bindings.add(params)
                        json("""{"ticket":"freshTicketNumber${f.bindings.size}","ttl_ms":30000}""")
                    }
                    else -> error(method)
                } }, f.post, preview, receive)
        }
        val file = "src/a.kt"
        fun manualFake(data: String) = Fake().apply {
            manualReply = data
            tools = tools + AlbpMcp.manual
            advertised = tools
            local = local.copy(capabilities = local.capabilities + setOf("source.search", "project.snapshot", "delivery.submit"))
            allowed = JsonArray(AlbpMcp.manual.map { JsonPrimitive(it) }).toString()
        }
        val searchAction = AlbpMcp.Action.Search("p", "g", 2, "甲", 1)
        val hitsJson = """{"version":1,"hits":[{"filename":"src/a.kt","line":3}]}"""
        val searchFake = manualFake(hitsJson)
        var visible = ""
        val found = call(searchFake, searchAction) { visible = it }
        assertEquals(AlbpMcp.Status.ACCEPTED, found.status)
        assertTrue(visible.contains("src/a.kt : 3") && "hits" !in requireNotNull(found.result))
        assertFalse("business_operation_id" in searchFake.bindings.last())
        assertEquals(AlbpMcp.Status.ACCEPTED, call(manualFake("""{"version":1,"hits":[]}"""), searchAction) { visible = it }.status)
        assertEquals("无匹配", visible)
        for (bad in listOf(manualFake(hitsJson.replace(":1,", ":2,")), manualFake(hitsJson.replace(":3", ":0")),
            manualFake(hitsJson).apply { tools = tools - "lab_search" }, manualFake(hitsJson).apply { allowed = "[]" })) {
            assertNotEquals(AlbpMcp.Status.ACCEPTED, call(bad, searchAction).status)
        }
        val diffAction = AlbpMcp.Action.Read("p", "g", 2, file, 5, 2, 1, diff = true)
        val diffJson = """{"version":1,"text":"🌱甲","nextOffset":7}"""
        val diffFake = manualFake(diffJson)
        assertEquals(AlbpMcp.Status.ACCEPTED, call(diffFake, diffAction) { visible = it }.status)
        assertEquals("🌱甲", visible)
        assertEquals("lab_diff", diffFake.bindings.last().text("tool"))
        assertFalse("business_operation_id" in diffFake.bindings.last())
        assertNotEquals(AlbpMcp.Status.ACCEPTED, call(manualFake(diffJson.replace(":7", ":8")), diffAction).status)
        val checkpoint = AlbpMcp.Action.Checkpoint(UUID.randomUUID(), "p", "g", 2, 1, "rev")
        val snapJson = """{"snapshot_id":"s","project_id":"p","revision_id":"rev","revision":1,"created_at":2}"""
        val submit = AlbpMcp.Action.Submit(UUID.randomUUID(), "p", "g", 2, 1, "rev")
        val delivery = """{"delivery_id":"d","snapshot":$snapJson,"receipt_id":"rc","state":"SUBMITTED"}"""
        for (broken in listOf("", "lost")) {
            val transfer = manualFake(delivery).apply { fault = broken }
            assertEquals(if (broken.isEmpty()) AlbpMcp.Status.ACCEPTED else AlbpMcp.Status.UNKNOWN, call(transfer, submit).status)
            assertEquals(AlbpInbox.Change.SUBMIT, transfer.taken?.revision?.change)
            assertEquals("op", transfer.bindings.last().text("business_operation_id"))
            assertEquals("g", transfer.bindings.last().text("grant_id"))
            assertEquals(AlbpMcp.submitArgs(1), transfer.messages.last().obj("params").obj("arguments"))
            val count = transfer.messages.size
            assertEquals(AlbpMcp.Status.DENIED, call(transfer, submit).status)
            assertEquals(count, transfer.messages.size)
        }
        for (invalid in listOf(delivery.replace("SUBMITTED", "WITHDRAWN"), delivery.replace("rev\"", "other\""), snapJson))
            assertNotEquals(AlbpMcp.Status.ACCEPTED, call(manualFake(invalid), submit).status)
        for (restricted in listOf(manualFake(delivery).apply { allowed = "[]" },
            manualFake(delivery).apply { local = local.copy(readOnly = true) },
            manualFake(delivery).apply { tools = tools - "lab_submit" })) {
            assertNotEquals(AlbpMcp.Status.ACCEPTED, call(restricted, submit).status)
            assertNull(restricted.taken)
        }
        for (lostReply in listOf(true, false)) {
            val snapFake = manualFake(snapJson).apply { if (lostReply) fault = "lost" }
            assertEquals(if (lostReply) AlbpMcp.Status.UNKNOWN else AlbpMcp.Status.ACCEPTED, call(snapFake, checkpoint).status)
            assertEquals(AlbpInbox.Change.CHECKPOINT, snapFake.taken?.revision?.change)
            assertEquals("op", snapFake.bindings.last().text("business_operation_id"))
            assertEquals(AlbpMcp.checkpointArgs(1), snapFake.messages.last().obj("params").obj("arguments"))
            assertEquals(AlbpMcp.Status.DENIED, call(snapFake, checkpoint).status)
        }
        assertNotEquals(AlbpMcp.Status.ACCEPTED, call(manualFake(snapJson.replace("rev\"", "wrong\"")), checkpoint).status)
        fun whole(text: String, next: Long? = null) = RestrictedPage(text, file, 0, next, null) { true }
        val edit = requireNotNull(EditPreview.prepare(whole("🌱甲乙"), 1, "甲", "丙"))
        val change = AlbpMcp.Action.Edit(UUID.randomUUID(), "p", "g", 2, file, 1, "甲", "丙")
        assertEquals(1, edit.position)
        assertTrue(edit.verified(2, whole("🌱丙乙")))
        assertFalse(edit.verified(2, whole("🌱丙乙 ")))
        assertFalse(edit.verified(3, whole(edit.after)))
        assertFalse(edit.verified(2, whole(edit.after, 3)))
        assertEquals(AlbpMcp.Status.DENIED, call(Fake(), change).status)
        assertEquals(AlbpMcp.Status.DENIED, call(Fake(), change, EditPreview.prepare(edit.page, 2, "甲", "丙")).status)
        for (blocked in listOf(Fake().apply { allowed = "[\"lab_write\",\"lab_read\"]" },
            Fake().apply { tools = tools - "lab_read" }, Fake().apply { tools = tools - "lab_edit" },
            Fake().apply { local = local.copy(capabilities = setOf("source.create", "source.read")) },
            Fake().apply { fault = "revoke" })) {
            assertNotEquals(AlbpMcp.Status.ACCEPTED, call(blocked, change, edit).status)
            assertNull(blocked.taken)
        }
        for (lost in listOf(false, true)) {
            val fake = Fake().apply { if (lost) fault = "lost" }
            assertEquals(if (lost) AlbpMcp.Status.UNKNOWN else AlbpMcp.Status.ACCEPTED, call(fake, change, edit).status)
            assertEquals(AlbpInbox.Change.EDIT, fake.taken?.revision?.change)
            assertEquals("op", fake.bindings.last().text("business_operation_id"))
            assertEquals("lab_edit", fake.bindings.last().text("tool"))
            assertEquals(AlbpMcp.Status.DENIED, call(fake, change, edit).status)
            assertEquals(2, fake.messages.size)
        }
        assertEquals(AlbpMcp.Status.ACCEPTED, call(Fake(), files).status)
        // Exercise the actual one-turn projection against both fake model and ticketed transport.
        fun round(arg: String, tool: String = "lab_list", revoke: Boolean = false, late: Boolean = false): String {
            val transport = Fake()
            var sends = 0
            return try {
                DirectoryTurn.run("fake", { check(transport.online) }, {
                    val reply = call(transport, files)
                    check(reply.status == AlbpMcp.Status.ACCEPTED && reply.result?.get("files") == JsonArray(emptyList()))
                    if (revoke) transport.online = false
                    listOf("src/a.kt")
                }) { request, guard ->
                    if (late && sends == 1) transport.online = false
                    guard()
                    assertFalse(request.toString().contains("grant_id"))
                    if (sends++ == 0) {
                        assertEquals("lab_list", request.getValue("tools").jsonArray.single().jsonObject.obj("function").text("name"))
                        assertFalse(request.toString().contains("src/a.kt"))
                        json("""{"choices":[{"finish_reason":"tool_calls","message":{"role":"assistant","tool_calls":[{"type":"function","function":{"name":"$tool","arguments":${JsonPrimitive(arg)}}}]}}]}""")
                    } else {
                        assertFalse("tools" in request)
                        assertTrue(request.toString().contains("src/a.kt"))
                        json("""{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":"done"}}]}""")
                    }
                }
            } finally {
                assertEquals(if (arg == "{}" && tool == "lab_list") 1 else 0,
                    transport.messages.count { it.text("method") == "tools/call" })
                assertEquals(if (transport.online && arg == "{}" && tool == "lab_list") 2 else 1, sends)
                assertNull(transport.taken)
            }
        }
        assertEquals("done", round("{}"))
        for (bad in listOf("lab_write", "lab_read", "workspace_request")) assertThrows(IllegalStateException::class.java) { round("{}", bad) }
        assertThrows(IllegalStateException::class.java) { round("""{"grant_id":"g"}""") }
        assertThrows(IllegalStateException::class.java) { round("{}", revoke = true) }
        assertThrows(IllegalStateException::class.java) { round("{}", late = true) }
        val listed = RestrictedPage(file, "", 0, null, listOf(file)) { true }
        fun slice(from: RestrictedPage, name: String = file) = LocalSlice.read(from, "p", "g", 2, name, 1)
        val limited = Fake()
        var shown = ""
        val first = call(limited, slice(listed)) { shown = it }
        assertEquals(AlbpMcp.Status.ACCEPTED, first.status)
        assertEquals("🌱甲", shown)
        assertFalse("text" in requireNotNull(first.result))
        val only = limited.messages.single { it.text("method") == "tools/call" }.obj("params")
        assertEquals("lab_read", only.text("name"))
        assertEquals(file, only.obj("arguments").text("filename"))
        assertEquals(0L, only.obj("arguments").number("offset"))
        assertEquals(128L, only.obj("arguments").number("limit"))
        assertFalse("business_operation_id" in limited.bindings.last())
        val pinned = RestrictedPage(shown, file, 0, 2, null, true) { true }
        LocalSlice.verify(pinned, file, shown, 2)
        for (from in listOf(listed, pinned, whole(shown))) {
            assertThrows(IllegalArgumentException::class.java) { slice(from, "other.kt") }
        }
        assertThrows(IllegalArgumentException::class.java) { LocalSlice.verify(pinned, file, "🌱乙", 2) }
        assertThrows(IllegalArgumentException::class.java) { LocalSlice.verify(pinned, file, shown, null) }
        assertThrows(IllegalArgumentException::class.java) { LocalSlice.verify(listed, file, "🌱".repeat(129), null) }
        assertNotEquals(AlbpMcp.Status.ACCEPTED, call(Fake().apply { fault = "revoke" }, slice(pinned)) { fail() }.status)
        val read = AlbpMcp.Action.Read("p", "g", 2, "src/a.kt", 4, 2, 1)
        var body = ""
        val page = call(Fake(), read) { body = it }
        assertEquals("🌱甲", body)
        assertEquals(6L, page.result?.number("nextOffset"))
        assertFalse("text" in requireNotNull(page.result))
        val stale = Fake()
        assertEquals(AlbpMcp.Status.DENIED, call(stale, AlbpMcp.Action.Read("p", "g", 2, "a.kt", version = 2)).status)
        assertTrue(stale.bindings.isEmpty())
        val revoked = Fake().apply { fault = "revoke" }
        assertNotEquals(AlbpMcp.Status.ACCEPTED, call(revoked, read) { fail() }.status)
        assertEquals(1, revoked.messages.size)
        for (lost in listOf(false, true)) {
            val f = Fake().apply { if (lost) fault = "lost" }
            val write = AlbpMcp.Action.Write(UUID.randomUUID(), "p", "g", 2, "src/a.kt", 1, "🌱甲")
            assertEquals(if (lost) AlbpMcp.Status.UNKNOWN else AlbpMcp.Status.ACCEPTED, call(f, write).status)
            assertEquals("op", f.bindings.last().text("business_operation_id"))
            assertEquals(AlbpInbox.Phase.UNKNOWN, f.taken?.phase)
            assertEquals(AlbpMcp.Status.DENIED, call(f, write).status)
            assertEquals(2, f.messages.size)
        }
    }

    @Test fun readyRelistsWithoutReinitializingAndIsolatesProjects() {
        val f = Fake()
        val base = listOf("workspace_request", "workspace_request_status")
        f.tools = base
        repeat(2) { assertEquals(base.toSet(), f.client.directory(ctx)) }
        f.tools = base + listOf("lab_list", "lab_read", "lab_write")
        val waiting = run.copy(phase = LocalPhase.WAITING_WORKSPACE)
        val caps = json("""{"methods":["call.issue","context.status"],"mcp_port":51823,"mcp_path":"/albp/v1/mcp","tools":${JsonArray(f.advertised.map { JsonPrimitive(it) })},"capabilities":["source.read","source.create","source.edit"]}""")
        fun refresh(initialized: Boolean) = AlbpMcp.relist(waiting, route, f.effective, f.local, initialized,
            { f.online && f.state == "ACTIVE" }, { method, params, _ ->
                when (method) {
                    "bridge.capabilities" -> caps
                    "context.status" -> json("""{"ctx":${f.effective},"identity":${registeredIdentity(waiting)},"state":"BOUND","request_ids":[],"grant_ids":["g"]}""")
                    "call.issue" -> {
                        f.bindings.add(params)
                        json("""{"ticket":"freshTicketNumber${f.bindings.size}","ttl_ms":30000}""")
                    }
                    else -> error(method)
                }
            }, f.post)
        val names = refresh(true)
        assertEquals(5, names.size)
        assertEquals(listOf("initialize", "notifications/initialized", "tools/list", "tools/list", "tools/list"),
            f.messages.map { it.text("method") })
        assertEquals(5, f.bindings.map { it.text("body_sha256") }.distinct().size)
        fun scope(resource: String, id: String, allowed: String, state: String = "ACTIVE") = AlbpMcp.projectScope(
            f.local, caps, json("""{"binding":$ctx,"resource_id":"$resource","resource_type":"PROJECT","grant_generation":7,"valid_until":100,"state":"ACTIVE","allowed_operations":["$allowed"]}"""),
            json("""{"project_id":"$id","state":"$state"}"""), f.effective, names + "lab_edit", 1L)
        assertEquals(setOf("lab_read"), scope("a", "a", "lab_read"))
        assertEquals(setOf("lab_write"), scope("b", "b", "lab_write"))
        assertTrue(scope("a", "b", "lab_read").isEmpty())
        assertTrue(scope("b", "b", "lab_write", "PAUSED").isEmpty())
        f.effective = json("""{"context_id":"next","context_generation":2}""")
        assertTrue(scope("a", "a", "lab_read").isEmpty())
        assertEquals(names, refresh(false))
        assertEquals(listOf("initialize", "notifications/initialized", "tools/list"), f.messages.takeLast(3).map { it.text("method") })
        f.fault = "revoke"
        assertTrue(runCatching { refresh(true) }.isFailure)
        val count = f.messages.size
        assertTrue(runCatching { refresh(true) }.isFailure)
        assertEquals(count, f.messages.size)
        assertNull(f.taken)
    }

    @Test fun recoveryCandidateCannotIssueTickets() {
        for (phase in LocalPhase.values().filterNot { it == LocalPhase.CREATED }) {
            val f = Fake()
            val candidate = AlbpMcp.fixture(run.copy(phase = phase), route, f, f,
                AlbpMcp.Post { _, _ -> error("candidate HTTP") })
            assertTrue(candidate.directory(ctx).isEmpty())
            assertEquals(AlbpMcp.Status.DENIED, candidate.execute(ctx, AlbpMcp.Action.Request(UUID.randomUUID(), "申请", 1000)).status)
            assertEquals(AlbpMcp.Status.DENIED, candidate.execute(ctx, files).status)
            assertEquals(AlbpMcp.Status.DENIED, candidate.execute(ctx, edit).status)
            assertTrue(f.bindings.isEmpty() && f.messages.isEmpty())
            assertNull(f.taken)
        }
    }

    @Test fun contractIds() {
        for ((method, id, ok) in listOf(Triple("notifications/initialized", "", true),
            Triple("notifications/initialized", ",\"id\":\"x\"", false), Triple("notifications/initialized", ",\"id\":null", false),
            Triple("tools/list", ",\"id\":\"x\"", true), Triple("tools/list", ",\"id\":1", false))) {
            assertEquals(ok, runCatching { AlbpMcp.checkId(json("""{"jsonrpc":"2.0","method":"$method"$id}""")) }.isSuccess)
        }
    }

    @Test fun independentTicketsAndNativeClaims() {
        val f = Fake()
        assertEquals(AlbpMcp.Status.ACCEPTED, f.client.execute(ctx, files).status)
        assertFalse("business_operation_id" in f.bindings.last())
        assertEquals(AlbpMcp.Status.ACCEPTED, f.client.execute(ctx, edit).status)
        assertEquals(listOf("initialize", "notifications/initialized", "tools/list", "lab_list", "tools/list", "lab_edit"), f.bindings.map { it.text("tool") })
        assertEquals("op", f.bindings.last().text("business_operation_id"))
        assertEquals(2L, f.bindings.last().number("grant_generation"))
        assertEquals(AlbpInbox.Phase.UNKNOWN, f.taken?.phase)
        assertTrue(AlbpClient.exchange(f, "call.issue", f.bindings.last()) is AlbpClient.Outcome.Rejected)
        assertEquals(6, f.bindings.size)
        val own = Fake()
        assertEquals(AlbpMcp.Status.ACCEPTED, own.client.execute(ctx, AlbpMcp.Action.Request(UUID.randomUUID(), "申请", 1000)).status)
        assertFalse("grant_id" in own.bindings.last())
        val args = own.messages.last().obj("params").obj("arguments")
        assertEquals(setOf("request_id", "intent"), args.keys)
        assertEquals("req", args.text("request_id"))
        assertEquals("op", own.bindings.last().text("business_operation_id"))
        val id = own.messages.last().text("id")
        val intent = """{"workspace_type":"TEXT","reason":"申请","duration_ms":1000,"allow_rebind":false,"requested_operations":["lab_list"],"requested_capabilities":["source.read"]}"""
        val expected = """{"jsonrpc":"2.0","method":"tools/call","id":"$id","params":{"name":"workspace_request","arguments":{"request_id":"req","intent":$intent}}}"""
        assertArrayEquals(expected.encodeToByteArray(), own.bodies.last())
        assertEquals(PairProof.digest(expected), own.bindings.last().text("body_sha256"))
    }

    @Test fun controllerKeepsOwnStatusButCannotActAsWorker() {
        val controller = run.copy(scope = run.scope.copy(ancestors = emptyList()))
        val f = Fake(controller)
        assertEquals(AlbpMcp.Status.DENIED, f.client.execute(ctx, AlbpMcp.Action.Request(UUID.randomUUID(), "申请", 1000)).status)
        assertEquals(AlbpMcp.Status.DENIED, f.client.execute(ctx, edit).status)
        assertTrue(f.bindings.isEmpty() && f.messages.isEmpty())
        assertNull(f.taken)
        assertEquals(setOf("workspace_request_status"), f.client.directory(ctx))
        assertTrue(requestExplanation(controller.scope, null, "未连接").contains("不能代替"))
        assertTrue(requestExplanation(run.scope, LocalPhase.REGISTERED, "在线").contains("不等于"))
        for (phase in listOf(LocalPhase.READY_TO_RESUME, LocalPhase.RECOVERING, LocalPhase.CHECKING, LocalPhase.BLOCKED)) {
            assertTrue(requestExplanation(run.scope, phase, "在线").contains("禁止申请"))
        }
    }

    @Test fun noReplay() {
        for ((fault, count) in mapOf("reuse" to 1, "redirect" to 1, "id" to 1, "401" to 1, "notice" to 2,
            "expired" to 0, "offline" to 0, "lost" to 4, "journal" to 4)) {
            val f = Fake().apply { this.fault = fault }
            val status = f.client.execute(ctx, edit).status
            assertEquals(fault, when (fault) {
                "401" -> AlbpMcp.Status.AUTH_REJECTED
                "journal" -> AlbpMcp.Status.DENIED
                else -> AlbpMcp.Status.UNKNOWN
            }, status)
            f.client.execute(ctx, edit)
            assertEquals(fault, count, f.messages.size)
            if (fault == "lost") assertEquals(AlbpInbox.Phase.UNKNOWN, f.taken?.phase)
        }
    }

    @Test fun independentMcpLimitAndOverlongEdit() {
        val packet = ("{\"a\":\"" + "a".repeat(65536) + "\"}").toByteArray()
        assertThrows(AlbpFault::class.java) { AlbpJson.read(packet) }
        assertEquals(65536, AlbpJson.mcp(packet).text("a").length)
        assertThrows(AlbpFault::class.java) { AlbpJson.mcp(ByteArray(512 * 1024 + 1)) }
        val f = Fake()
        val large = AlbpMcp.Action.Edit(UUID.randomUUID(), "p", "g", 2, "a", 1, "a", "新".repeat(22000))
        assertNotEquals(AlbpMcp.Status.ACCEPTED, f.client.execute(ctx, large).status)
        assertTrue(f.bindings.isEmpty())
    }

    @Test fun fencesBeforeIssue() {
        for (f in listOf(Fake().apply { online = false }, Fake().apply { allow = false }, Fake().apply { path += "/" })) {
            assertEquals(AlbpMcp.Status.DENIED, f.client.execute(ctx, files).status)
            assertTrue(f.bindings.isEmpty())
        }
        assertEquals(AlbpMcp.Status.DENIED, Fake().client.execute(ctx, AlbpMcp.Action.Files("other", "g", 2)).status)
    }

    @Test fun nativeSelectionAndPrivatePages() {
        val f = Fake()
        val status = AlbpMcp.Action.RequestStatus()
        assertEquals(AlbpMcp.Status.ACCEPTED, f.client.execute(ctx, status).status)
        assertEquals(json("""{"request_id":"a"}"""), f.messages.last().obj("params").obj("arguments"))
        assertEquals(setOf("ctx", "tool", "body_sha256"), f.bindings.last().keys)
        var source = ""
        val page = f.client.read(ctx, AlbpMcp.Action.Read("p", "g", 2, "a", 4, 2, 1)) { source = it }
        assertEquals("🌱甲", source)
        assertEquals(json("""{"version":1,"nextOffset":6}"""), page.result)
        assertFalse("business_operation_id" in f.bindings.last())
        assertEquals("g", f.bindings.last().text("grant_id"))
        for (bad in listOf(AlbpMcp.Action.Read("p", "g", 2, "a", 1), AlbpMcp.Action.Read("p", "g", 2, "../a"),
            AlbpMcp.Action.Read("p", "g", 2, "a", limit = 1), AlbpMcp.Action.Read("p", "g", 2, "a", version = 2))) {
            assertNotEquals(AlbpMcp.Status.ACCEPTED, Fake().client.read(ctx, bad) { fail() }.status)
        }
        f.own = "foreign"
        assertEquals(setOf("workspace_request"), f.client.directory(ctx))
        assertEquals(AlbpMcp.Status.DENIED, f.client.execute(ctx, status).status)
    }

    @Test fun directoryIntersectsEveryTime() {
        val f = Fake()
        val before = f.client.directory(ctx)
        assertEquals(f.tools.toSet(), before)
        assertThrows(UnsupportedOperationException::class.java) { (before as MutableSet<String>).clear() }
        f.allowed = "[\"lab_read\",\"lab_edit\",\"lab_write\"]"
        f.tools = f.tools - "lab_edit"
        f.advertised = f.advertised - "lab_write"
        assertEquals(setOf("workspace_request", "workspace_request_status", "lab_read"), f.client.directory(ctx))
        f.local = f.local.copy(readOnly = true, limit = setOf("lab_read", "lab_write"))
        assertEquals(setOf("lab_read"), f.client.directory(ctx))
        f.local = f.local.copy(capabilities = emptySet())
        assertTrue(f.client.directory(ctx).isEmpty())
        assertEquals(6, before.size)
        val base = setOf("workspace_request", "workspace_request_status")
        for (other in listOf(Fake().apply { state = "REVOKED" }, Fake().apply { gen++ },
            Fake().apply { local = local.copy(target = null) })) {
            assertEquals(base, other.client.directory(ctx))
            assertEquals(AlbpMcp.Status.DENIED, other.client.execute(ctx, edit).status)
        }
        val live = Fake()
        assertEquals(6, live.client.directory(ctx).size)
        live.online = false
        assertTrue(live.client.directory(ctx).isEmpty())
        live.online = true; live.local = live.local.copy(epoch = 2)
        assertTrue(live.client.directory(ctx).isEmpty())
        assertTrue(Fake().apply { fault = "revoke" }.client.directory(ctx).isEmpty())
    }

    @Test fun explicitIntentCannotOutrunNegotiation() {
        val ops = mutableSetOf("lab_read", "lab_write")
        val request = AlbpMcp.Action.Request(UUID.randomUUID(), "申请", 1000, ops)
        ops.clear()
        val f = Fake().apply { own = null; local = local.copy(target = null) }
        assertEquals(setOf("workspace_request"), f.client.directory(ctx))
        assertEquals(AlbpMcp.Status.ACCEPTED, f.client.execute(ctx, request).status)
        val intent = f.messages.last().obj("params").obj("arguments").obj("intent")
        assertEquals(buildJsonArray { add("source.create"); add("source.read") }, intent["requested_capabilities"])
        for (limited in listOf(Fake().apply { local = local.copy(capabilities = setOf("source.read")) },
            Fake().apply { local = local.copy(limit = setOf("workspace_request", "lab_read")) })) {
            assertEquals(AlbpMcp.Status.DENIED, limited.client.execute(ctx, request).status)
            assertNull(limited.taken)
        }
    }

    @Test fun firstDirectoryIsNotAResourceGrant() {
        val f = Fake().apply {
            own = null
            local = local.copy(target = null, requestRef = null)
            tools = listOf("workspace_request", "workspace_request_status")
            advertised = tools
        }
        assertEquals(setOf("workspace_request"), f.client.directory(ctx))
        val action = AlbpMcp.Action.Request(UUID.randomUUID(), "界".repeat(341), 28800000, setOf("lab_read"), true)
        assertEquals(AlbpMcp.Status.ACCEPTED, f.client.execute(ctx, action).status)
        assertEquals(JsonPrimitive(true), f.messages.last().obj("params").obj("arguments").obj("intent")["allow_rebind"])
        assertTrue(f.bindings.none { "grant_id" in it })
        assertTrue(AlbpMcp.validInput("a".repeat(1024), 1))
        for (bad in listOf(" ", "\u0000x", "界".repeat(342), "\ud800")) assertFalse(AlbpMcp.validInput(bad, 1))
        for (bad in listOf(0L, 28800001L)) assertFalse(AlbpMcp.validInput("x", bad))
    }

    @Test fun writeConsumesOneClaim() {
        val write = AlbpMcp.Action.Write(UUID.randomUUID(), "p", "g", 2, "a", 1, "正文")
        for (lost in listOf(false, true)) {
            val f = Fake().apply { if (lost) fault = "lost" }
            assertEquals(if (lost) AlbpMcp.Status.UNKNOWN else AlbpMcp.Status.ACCEPTED, f.client.execute(ctx, write).status)
            assertEquals(AlbpInbox.Change.WRITE, f.taken?.revision?.change)
            assertEquals(AlbpInbox.Phase.UNKNOWN, f.taken?.phase)
            assertEquals("op", f.bindings.last().text("business_operation_id"))
            assertEquals(json("""{"filename":"a","version":1,"text":"正文"}"""), f.messages.last().obj("params").obj("arguments"))
            f.client.execute(ctx, write)
            assertEquals(4, f.messages.size)
        }
        val f = Fake().apply { local = local.copy(readOnly = true) }
        assertEquals(setOf("workspace_request_status", "lab_list", "lab_read"), f.client.directory(ctx))
        assertEquals(AlbpMcp.Status.DENIED, f.client.execute(ctx, write).status)
        assertNull(f.taken)
    }
}
