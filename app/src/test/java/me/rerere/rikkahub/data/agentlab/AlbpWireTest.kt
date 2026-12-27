package me.rerere.rikkahub.data.agentlab

import kotlinx.serialization.json.*
import lab.agent.bridge.v1.IAlbpBridge
import org.junit.Assert.*
import org.junit.Test

class AlbpWireTest {
    // Six minimal wire vectors, independent of the production schema.
    private val vectors = listOf(
        """{"request":{"protocol_version":"ALBP/1","profile":"1-draft1","rpc_id":"rpc-1","pairing_id":"pair-1","pairing_generation":1,"source":"STUDIO","source_instance_id":"s1","target_instance_id":"l1","method":"context.register","params":{"assistant_id":"a1","conversation_id":"c2","parent_conversation_id":"c1","task_id":"task-1","run_id":"run-1","principal_type":"WORKER","task_generation":1,"policy_generation":1},"operation_id":"op-reg"},"response":{"protocol_version":"ALBP/1","profile":"1-draft1","rpc_id":"rpc-1","ok":true,"result":{"context_id":"ctx-1","context_generation":1}}}""",
        """{"request":{"protocol_version":"ALBP/1","profile":"1-draft1","rpc_id":"rpc-2","pairing_id":"pair-1","pairing_generation":1,"source":"STUDIO","source_instance_id":"s1","target_instance_id":"l1","method":"events.pull","params":{"stream_id":"lab-1","after_sequence":0,"limit":10}},"response":{"protocol_version":"ALBP/1","profile":"1-draft1","rpc_id":"rpc-2","ok":true,"result":{"events":[{"pairing_id":"pair-1","pairing_generation":1,"protocol_version":"ALBP/1","event_id":"evt-1","event_type":"workspace.requested","source":"LAB","source_instance_id":"l1","target_instance_id":"s1","stream_id":"lab-1","sequence":1,"created_at":1798416000000,"correlation_id":"flow-1","task_id":"task-1","run_id":"run-1","operation_id":"op-req","request_id":"req-1","payload":{}}],"high_water":1,"has_more":false}}}""",
        """{"request":{"protocol_version":"ALBP/1","profile":"1-draft1","rpc_id":"rpc-3","pairing_id":"pair-1","pairing_generation":1,"source":"STUDIO","source_instance_id":"s1","target_instance_id":"l1","method":"events.ack","params":{"stream_id":"lab-1","through_sequence":1}},"response":{"protocol_version":"ALBP/1","profile":"1-draft1","rpc_id":"rpc-3","ok":true,"result":{"acked_through":1}}}""",
        """{"request":{"protocol_version":"ALBP/1","profile":"1-draft1","rpc_id":"rpc-4","pairing_id":"pair-1","pairing_generation":1,"source":"STUDIO","source_instance_id":"s1","target_instance_id":"l1","method":"operation.status","params":{"operation_id":"op-req"}},"response":{"protocol_version":"ALBP/1","profile":"1-draft1","rpc_id":"rpc-4","ok":true,"result":{"state":"COMMITTED","receipt_id":"rc-1"}}}""",
        """{"request":{"protocol_version":"ALBP/1","profile":"1-draft1","rpc_id":"rpc-5","pairing_id":"pair-1","pairing_generation":1,"source":"STUDIO","source_instance_id":"s1","target_instance_id":"l1","method":"receipt.get","params":{"receipt_id":"rc-1"}},"response":{"protocol_version":"ALBP/1","profile":"1-draft1","rpc_id":"rpc-5","ok":true,"result":{"receipt_id":"rc-1","operation_id":"op-req","request_id":"req-1","committed_at":1798416000000}}}""",
        """{"request":{"protocol_version":"ALBP/1","profile":"1-draft1","rpc_id":"rpc-6","pairing_id":"pair-1","pairing_generation":1,"source":"STUDIO","source_instance_id":"s1","target_instance_id":"l1","method":"context.rebind","params":{"previous":{"context_id":"ctx-1","context_generation":1},"next":{"context_id":"ctx-2","context_generation":1},"grant_id":"grant-1","expected_grant_generation":1,"expected_revision":4},"operation_id":"op-bind"},"response":{"protocol_version":"ALBP/1","profile":"1-draft1","rpc_id":"rpc-6","ok":false,"error":{"code":"STALE_GENERATION","action":"REFRESH","current_generation":2}}}""",
    )
    private fun sample(i: Int) = AlbpJson.read(vectors[i].toByteArray())
    private fun bad(code: String = "INVALID_ARGUMENT", block: () -> Unit) {
        assertEquals(code, assertThrows(AlbpFault::class.java) { block() }.code)
    }

    @Test fun draftExamples() {
        for (i in vectors.indices) {
            val pair = sample(i)
            val q = pair.obj("request")
            val r = pair.obj("response")
            assertEquals(q, AlbpWire.request(AlbpWire.encodeRequest(q)))
            assertEquals(r, AlbpWire.response(q, AlbpWire.encodeResponse(q, r)))
        }
    }
    @Test fun syntax() {
        listOf("[]", "{}{}", "{\"a\":true,}", "{\"a\":{\"b\":1,\"\\u0062\":2}}",
            "{\"a\":null}", "{\"a\":[1,1]}", "{\"a\":1.0}", "{\"a\":1e0}", "{\"a\":01}",
            "{\"a\":9007199254740992}", "{\"a\":-1}", "{\"a\":\"\\x00\"}").forEach { s ->
            bad { AlbpJson.read(s.toByteArray()) }
        }
        bad("INVALID_ENCODING") { AlbpJson.read(byteArrayOf(0xc0.toByte(), 0x80.toByte())) }
        bad("INVALID_ENCODING") { AlbpJson.read("\uFEFF{}".toByteArray()) }
        bad("INVALID_ENCODING") { AlbpJson.read("{\"a\":\"\\ud800\"}".toByteArray()) }
        fun nested(depth: Int) = ("{\"a\":".repeat(depth) + "0" + "}".repeat(depth)).toByteArray()
        AlbpJson.read(nested(16))
        bad { AlbpJson.read(nested(17)) }
    }
    @Test fun bothDirections() {
        val q = sample(0).obj("request")
        val r = sample(0).obj("response")
        for (value in listOf(q, r)) {
            val atLimit = value.toString().padEnd(65536).toByteArray()
            fun checkPacket(bytes: ByteArray) {
                if (value == q) AlbpWire.request(bytes) else AlbpWire.response(q, bytes)
            }
            checkPacket(atLimit)
            bad("PAYLOAD_TOO_LARGE") { checkPacket(atLimit + 32.toByte()) }
            val big = JsonObject(value + ("extra" to JsonPrimitive("汉".repeat(22000))))
            bad("PAYLOAD_TOO_LARGE") {
                if (value == q) AlbpWire.encodeRequest(big) else AlbpWire.encodeResponse(q, big)
            }
        }
    }
    @Test fun contracts() {
        val q = sample(0).obj("request")
        val r = sample(0).obj("response")
        fun change(o: JsonObject, a: String, b: String) = o.toString().replace(a, b).toByteArray()
        for ((from, code) in listOf("ALBP/1" to "UNSUPPORTED_VERSION", "1-draft1" to "UNSUPPORTED_PROFILE")) {
            bad(code) { AlbpWire.request(change(q, from, "other")) }
            bad(code) { AlbpWire.response(q, change(r, from, "other")) }
        }
        bad { AlbpWire.request(change(q, "task_generation", "unknown")) }
        bad { AlbpWire.request(change(q, "WORKER", "worker")) }
        bad { AlbpWire.request(change(q, "task-1", "bad.id")) }
        bad { AlbpWire.request(change(q, "\"policy_generation\":1", "\"policy_generation\":0")) }
        bad { AlbpWire.encodeRequest(JsonObject(q - "operation_id")) }
        bad { AlbpWire.response(q, change(r, "rpc-1", "rpc-9")) }
        bad { AlbpWire.response(q, change(r, "true", "false")) }
        bad { AlbpWire.encodeResponse(q, JsonObject(r + ("error" to buildJsonObject {}))) }
        val page = sample(1)
        bad { AlbpWire.response(page.obj("request"), change(page.obj("response"), "lab-1", "other")) }
        bad { AlbpWire.request(change(page.obj("request"), ":10", ":33")) }
        val status = sample(3)
        bad { AlbpWire.response(status.obj("request"), change(status.obj("response"), ",\"receipt_id\":\"rc-1\"", "")) }
        val error = sample(5)
        val req = error.obj("request")
        val response = error.obj("response")
        bad { AlbpWire.response(req, change(response, "REFRESH", "WAIT")) }
        val unknown = AlbpWire.response(req, change(response, "STALE_GENERATION", "FUTURE"))
        assertEquals("STOP", unknown.obj("error").text("action"))
        assertEquals("RECONCILE", AlbpWire.action("TRANSPORT_UNKNOWN"))
    }
    @Test fun helloAndReconcile() {
        val base = sample(3).obj("request")
        val hello = JsonObject(base + mapOf("method" to JsonPrimitive("bridge.hello"),
            "params" to buildJsonObject { put("challenge", "A".repeat(43)) }))
        val initial = JsonObject(hello - "target_instance_id" - "pairing_id" - "pairing_generation")
        val reply = JsonObject(sample(3).obj("response") + ("result" to buildJsonObject {
            put("instance_id", "l1")
            put("role", "LAB")
        }))
        AlbpWire.encodeRequest(initial)
        AlbpWire.encodeResponse(initial, reply)
        AlbpWire.encodeRequest(hello)
        bad { AlbpWire.encodeResponse(hello, reply) }
        bad { AlbpWire.encodeRequest(JsonObject(hello - "pairing_generation")) }
        bad { AlbpWire.encodeRequest(JsonObject(base - "target_instance_id")) }
        val reconcile = JsonObject(base + mapOf("method" to JsonPrimitive("state.reconcile"),
            "params" to buildJsonObject { put("stream_id", "stream"); put("limit", 1) }))
        AlbpWire.encodeRequest(reconcile)
        val incomplete = buildJsonObject {
            put("watermark", 3)
            putJsonArray("items") {
                addJsonObject { put("kind", "TASK"); put("id", "t"); put("generation", 1); put("state", "RUNNING") }
            }
        }
        bad { AlbpWire.encodeResponse(reconcile, JsonObject(reply + ("result" to incomplete))) }
    }
    @Test fun actualAidlClient() {
        assertEquals(AlbpClient.DESCRIPTOR, IAlbpBridge::class.java.name)
        val ids = mutableSetOf<String>()
        var calls = 0
        var allow = false
        val fake = object : IAlbpBridge {
            override fun asBinder(): android.os.IBinder = error("No Binder in JVM contract test")
            override fun exchange(request: ByteArray): ByteArray {
                calls++
                val q = AlbpWire.request(request)
                assertTrue(ids.add(q.text("rpc_id")))
                if (calls == 2) return byteArrayOf(0)
                if (calls == 3) throw IllegalStateException()
                return AlbpWire.encodeResponse(q, JsonObject(sample(3).obj("response") + ("rpc_id" to q.getValue("rpc_id"))))
            }
        }
        val lease = object : AlbpClient.VerifiedLease {
            override val studio = "s1"
            override val lab = "l1"
            override val pairing = "pair-1"
            override val generation = 1L
            override fun authorizedBridge(method: String, params: JsonObject, operation: String?) = if (allow) fake else null
        }
        fun send() = AlbpClient.exchange(lease, "operation.status", sample(3).obj("request").obj("params"))
        assertTrue(send() is AlbpClient.Outcome.Rejected)
        assertEquals(0, calls)
        allow = true
        assertTrue(send() is AlbpClient.Outcome.Reply)
        assertSame(AlbpClient.Outcome.Unknown, send())
        assertSame(AlbpClient.Outcome.Unknown, send())
        assertEquals(3, calls)
    }
    private fun uid() = java.util.UUID.randomUUID()
    private val peer = Peer(uid(), 3)
    private val op = uid()
    private val other = uid()
    private val receipt = uid()
    private val route = AlbpRoute(uid(), uid(), uid(), Owner(uid(), uid(), peer), Attempt(uid(), uid()), setOf(op, other))
    private val requestBytes = """{"protocol_version":"ALBP/1","profile":"1-draft1","rpc_id":"rpc-1",
        "source":"STUDIO","source_instance_id":"${route.studio}","target_instance_id":"${peer.instance}",
        "pairing_id":"${route.pairing}","pairing_generation":3,"method":"events.pull",
        "params":{"stream_id":"${route.stream}","after_sequence":0,"limit":10}}""".toByteArray()
    private fun event(n: Int) = """{"protocol_version":"ALBP/1","event_id":"${uid()}","source":"LAB",
        "source_instance_id":"${peer.instance}","target_instance_id":"${route.studio}","pairing_id":"${route.pairing}",
        "pairing_generation":3,"stream_id":"${route.stream}","sequence":$n,"created_at":10,"correlation_id":"${uid()}",
        "task_id":"${route.attempt.task}","run_id":"${route.attempt.run}","payload":{},""" +
        if (n == 1) """"operation_id":"$op","event_type":"operation.committed","receipt_id":"$receipt"}"""
        else """"operation_id":"$other","event_type":"operation.failed"}"""
    private fun pageBytes(vararg rows: String) = """{"protocol_version":"ALBP/1","profile":"1-draft1",
        "rpc_id":"rpc-1","ok":true,"result":{"events":[${rows.joinToString(",")}],"high_water":2,"has_more":false}}""".toByteArray()
    @Test fun correlatedOperationBytesRequireNativeIdentity() {
        val row = event(1)
        fun read(bytes: ByteArray, local: AlbpRoute = route) =
            OperationPage.decode(local, requestBytes, bytes).entries().single()
        val bytes = pageBytes(row)
        val item = read(bytes)
        assertEquals(receipt, item.hint?.receipt)
        assertEquals(item, read(pageBytes(JsonObject(AlbpJson.read(row.toByteArray()).toSortedMap()).toString())))
        bad { read(String(bytes).replace("rpc-1", "rpc-2").toByteArray()) }
        bad("SCOPE_DENIED") { read(bytes, route.copy(pairing = uid())) }
        bad("SCOPE_DENIED") { read(bytes, route.copy(operations = emptySet())) }
        for (id in listOf(peer.instance, route.studio, route.pairing, route.stream)) {
            bad { read(pageBytes(row.replace(id.toString(), uid().toString()))) }
        }
        for (id in listOf(route.attempt.task, route.attempt.run, op)) {
            bad("SCOPE_DENIED") { read(pageBytes(row.replace(id.toString(), uid().toString()))) }
        }
        bad { read(pageBytes(row.replace("generation\":3", "generation\":4"))) }
        bad { read(pageBytes(row.replace("operation.committed", "operation.failed"))) }
        bad("UNSUPPORTED_CAPABILITY") { read(pageBytes(row.replace("operation.committed", "operation.future"))) }
        bad { read(pageBytes(row.replace(receipt.toString(), "1-1-1-1-1"))) }
    }
}
