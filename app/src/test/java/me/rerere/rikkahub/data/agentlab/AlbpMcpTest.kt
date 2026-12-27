package me.rerere.rikkahub.data.agentlab

import kotlinx.serialization.json.*
import lab.agent.bridge.v1.IAlbpBridge
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class AlbpMcpTest {
    private val peer = Peer("lab", 1)
    private val owner = Owner(UUID.randomUUID(), UUID.randomUUID(), peer)
    private val run = StudioRun(StudioScope(owner, emptyList(), "p", "s"), Attempt("t", "r"), 1, 1, LocalPhase.CREATED)
    private val route = PairRoute(peer, "studio", "pair")
    private fun json(s: String) = AlbpJson.read(s.toByteArray())
    private val ctx = json("""{"context_id":"c","context_generation":1}""")
    private val files = AlbpMcp.Action.Files("p", "g", 2)
    private val edit = AlbpMcp.Action.Edit(UUID.randomUUID(), "p", "g", 2, "a", 1, "旧", "新")

    private inner class Fake : AlbpMcp.Lease, AlbpMcp.Journal, IAlbpBridge {
        override val profile = "1-draft2"
        override val studio = "studio"
        override val lab = "lab"
        override val pairing = "pair"
        override val generation = 1L
        var online = true
        var allow = true
        var path = "/albp/v1/mcp"
        var clock = 0L
        var fault = ""
        var taken: AlbpInbox.Operation? = null
        val bindings = mutableListOf<JsonObject>()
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
                "bridge.capabilities" -> """{"methods":["call.issue","context.status","grant.status"],"tools":["lab_list","lab_edit","workspace_request"],"capabilities":["source.read","source.edit"],"event_types":[],"mcp_port":51823,"mcp_path":"$path"}"""
                "context.status" -> """{"ctx":$ctx,"identity":{"assistant_id":"${owner.agent}","conversation_id":"${owner.conversation}","task_id":"t","run_id":"r","principal_type":"CONTROLLER","task_generation":1,"policy_generation":1},"state":"BOUND","grant_ids":["g"],"request_ids":[]}"""
                "grant.status" -> """{"grant_id":"g","grant_generation":2,"request_id":"a","decision_id":"b","resource_type":"PROJECT","resource_id":"p","allowed_operations":["lab_list","lab_edit"],"state":"ACTIVE","valid_until":9007199254740991,"allow_rebind":false,"binding":$ctx}"""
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
        val client = AlbpMcp.fixture(run, route, this, this, AlbpMcp.Post { request, fresh ->
            assertTrue(fresh()); assertEquals("http://127.0.0.1:51823/albp/v1/mcp", request.url.toString())
            assertEquals("POST", request.method)
            assertTrue(request.header("Authorization") == null)
            val body = requireNotNull(request.body)
            assertTrue(body.isOneShot())
            val buffer = okio.Buffer()
            body.writeTo(buffer)
            assertThrows(AlbpFault::class.java) { body.writeTo(buffer) }
            val bytes = buffer.readByteArray()
            val msg = AlbpJson.mcp(bytes)
            messages.add(msg)
            val binding = bindings.last()
            assertEquals(PairProof.digest(bytes.decodeToString()), binding.text("body_sha256"))
            assertEquals(ctx, binding["ctx"])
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
                        "initialize" -> """{"protocolVersion":"2025-03-26","capabilities":{"tools":{}},"serverInfo":{"name":"lab","version":"1"}}"""
                        "tools/list" -> """{"tools":[{"name":"lab_list","inputSchema":{"type":"object"}},{"name":"lab_edit","inputSchema":{"type":"object"}},{"name":"workspace_request","inputSchema":{"type":"object"}}]}"""
                        else -> {
                            if (fault == "lost") error("lost")
                            val args = msg.obj("params").obj("arguments")
                            val data = when (binding.text("tool")) {
                                "lab_edit" -> """{"operation_id":"op","receipt_id":"rc","committed_at":1}"""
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
        }) { clock }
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
        assertEquals(listOf("initialize", "notifications/initialized", "tools/list", "lab_list", "lab_edit"), f.bindings.map { it.text("tool") })
        assertEquals("op", f.bindings.last().text("business_operation_id"))
        assertEquals(2L, f.bindings.last().number("grant_generation"))
        assertEquals(AlbpInbox.Phase.UNKNOWN, f.taken?.phase)
        assertTrue(AlbpClient.exchange(f, "call.issue", f.bindings.last()) is AlbpClient.Outcome.Rejected)
        assertEquals(5, f.bindings.size)
        val own = Fake()
        assertEquals(AlbpMcp.Status.ACCEPTED, own.client.execute(ctx, AlbpMcp.Action.Request(UUID.randomUUID(), "申请", 1000)).status)
        assertFalse("grant_id" in own.bindings.last())
        val args = own.messages.last().obj("params").obj("arguments")
        assertEquals(ctx, args["beneficiary"]); assertEquals("req", args.text("request_id"))
    }

    @Test fun noReplay() {
        for ((fault, count) in mapOf("reuse" to 1, "redirect" to 1, "id" to 1, "401" to 1, "notice" to 2,
            "expired" to 0, "offline" to 0, "lost" to 4, "journal" to 3)) {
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
}
