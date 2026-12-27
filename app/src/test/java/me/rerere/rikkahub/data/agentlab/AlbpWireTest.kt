package me.rerere.rikkahub.data.agentlab

import kotlinx.serialization.json.*
import lab.agent.bridge.v1.IAlbpBridge
import org.junit.Assert.*
import org.junit.Test

class AlbpWireTest {
    // Nine minimal wire vectors, independent of the production schema.
    private val vectors = listOf(
        """{"request":{"protocol_version":"ALBP/1","profile":"1-draft2","rpc_id":"rpc-1","pairing_id":"pair-1","pairing_generation":1,"source":"STUDIO","source_instance_id":"s1","target_instance_id":"l1","method":"context.register","params":{"assistant_id":"a1","conversation_id":"c2","parent_conversation_id":"c1","task_id":"task-1","run_id":"run-1","principal_type":"WORKER","task_generation":1,"policy_generation":1},"operation_id":"op-reg"},"response":{"protocol_version":"ALBP/1","profile":"1-draft2","rpc_id":"rpc-1","ok":true,"result":{"context_id":"ctx-1","context_generation":1}}}""",
        """{"request":{"protocol_version":"ALBP/1","profile":"1-draft2","rpc_id":"rpc-2","pairing_id":"pair-1","pairing_generation":1,"source":"STUDIO","source_instance_id":"s1","target_instance_id":"l1","method":"events.pull","params":{"stream_id":"lab-1","after_sequence":0,"limit":10}},"response":{"protocol_version":"ALBP/1","profile":"1-draft2","rpc_id":"rpc-2","ok":true,"result":{"events":[{"pairing_id":"pair-1","pairing_generation":1,"protocol_version":"ALBP/1","event_id":"evt-1","event_type":"workspace.requested","source":"LAB","source_instance_id":"l1","target_instance_id":"s1","stream_id":"lab-1","sequence":1,"created_at":1798416000000,"correlation_id":"flow-1","task_id":"task-1","run_id":"run-1","operation_id":"op-req","request_id":"req-1","payload":{}}],"high_water":1,"has_more":false}}}""",
        """{"request":{"protocol_version":"ALBP/1","profile":"1-draft2","rpc_id":"rpc-3","pairing_id":"pair-1","pairing_generation":1,"source":"STUDIO","source_instance_id":"s1","target_instance_id":"l1","method":"events.ack","params":{"stream_id":"lab-1","through_sequence":1}},"response":{"protocol_version":"ALBP/1","profile":"1-draft2","rpc_id":"rpc-3","ok":true,"result":{"acked_through":1}}}""",
        """{"request":{"protocol_version":"ALBP/1","profile":"1-draft2","rpc_id":"rpc-4","pairing_id":"pair-1","pairing_generation":1,"source":"STUDIO","source_instance_id":"s1","target_instance_id":"l1","method":"operation.status","params":{"operation_id":"op-req"}},"response":{"protocol_version":"ALBP/1","profile":"1-draft2","rpc_id":"rpc-4","ok":true,"result":{"state":"COMMITTED","receipt_id":"rc-1"}}}""",
        """{"request":{"protocol_version":"ALBP/1","profile":"1-draft2","rpc_id":"rpc-5","pairing_id":"pair-1","pairing_generation":1,"source":"STUDIO","source_instance_id":"s1","target_instance_id":"l1","method":"receipt.get","params":{"receipt_id":"rc-1"}},"response":{"protocol_version":"ALBP/1","profile":"1-draft2","rpc_id":"rpc-5","ok":true,"result":{"receipt_id":"rc-1","operation_id":"op-req","request_id":"req-1","committed_at":1798416000000}}}""",
        """{"request":{"protocol_version":"ALBP/1","profile":"1-draft2","rpc_id":"rpc-6","pairing_id":"pair-1","pairing_generation":1,"source":"STUDIO","source_instance_id":"s1","target_instance_id":"l1","method":"context.rebind","params":{"previous":{"context_id":"ctx-1","context_generation":1},"next":{"context_id":"ctx-2","context_generation":1},"grants":[{"grant_id":"grant-1","expected_grant_generation":1,"expected_revision":4}],"pending":[]},"operation_id":"op-bind"},"response":{"protocol_version":"ALBP/1","profile":"1-draft2","rpc_id":"rpc-6","ok":false,"error":{"code":"STALE_GENERATION","action":"REFRESH","current_generation":2}}}""",
        """{"request":{"protocol_version":"ALBP/1","profile":"1-draft2","rpc_id":"rpc-7","pairing_id":"pair-1","pairing_generation":1,"source":"STUDIO","source_instance_id":"s1","target_instance_id":"l1","method":"context.rebind","params":{"previous":{"context_id":"ctx-1","context_generation":1},"next":{"context_id":"ctx-2","context_generation":1},"grants":[{"grant_id":"grant-1","expected_grant_generation":1,"expected_revision":4},{"grant_id":"grant-2","expected_grant_generation":3,"expected_revision":9}],"pending":[]},"operation_id":"bind-7"},"response":{"protocol_version":"ALBP/1","profile":"1-draft2","rpc_id":"rpc-7","ok":true,"result":{"previous":{"context_id":"ctx-1","context_generation":2},"next":{"context_id":"ctx-2","context_generation":2},"grants":[{"grant_id":"grant-1","grant_generation":2},{"grant_id":"grant-2","grant_generation":4}],"request_ids":[]}}}""",
        """{"request":{"protocol_version":"ALBP/1","profile":"1-draft2","rpc_id":"rpc-8","pairing_id":"pair-1","pairing_generation":1,"source":"STUDIO","source_instance_id":"s1","target_instance_id":"l1","method":"context.rebind","params":{"previous":{"context_id":"ctx-1","context_generation":1},"next":{"context_id":"ctx-2","context_generation":1},"grants":[],"pending":[{"request_id":"req-1","request_version":1}]},"operation_id":"bind-8"},"response":{"protocol_version":"ALBP/1","profile":"1-draft2","rpc_id":"rpc-8","ok":true,"result":{"previous":{"context_id":"ctx-1","context_generation":2},"next":{"context_id":"ctx-2","context_generation":2},"grants":[],"request_ids":["req-1"]}}}""",
        """{"request":{"protocol_version":"ALBP/1","profile":"1-draft2","rpc_id":"rpc-9","pairing_id":"pair-1","pairing_generation":1,"source":"STUDIO","source_instance_id":"s1","target_instance_id":"l1","method":"context.rebind","params":{"previous":{"context_id":"ctx-1","context_generation":1},"next":{"context_id":"ctx-2","context_generation":1},"grants":[{"grant_id":"grant-1","expected_grant_generation":1,"expected_revision":4},{"grant_id":"grant-2","expected_grant_generation":3,"expected_revision":9}],"pending":[]},"operation_id":"bind-9"},"response":{"protocol_version":"ALBP/1","profile":"1-draft2","rpc_id":"rpc-9","ok":false,"error":{"code":"REBIND_SET_CHANGED","action":"REFRESH"}}}""",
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
        for ((from, code) in listOf("ALBP/1" to "UNSUPPORTED_VERSION", "1-draft2" to "UNSUPPORTED_PROFILE")) {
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
                if (calls >= 4) return AlbpWire.encodeResponse(q, buildJsonObject {
                    put("protocol_version", "ALBP/1"); put("profile", AlbpSchema.PROFILE)
                    put("rpc_id", q.text("rpc_id")); put("ok", calls != 4)
                    if (calls == 4) putJsonObject("error") { put("code", "NOT_FOUND"); put("action", "STOP") }
                    else putJsonObject("result") { put("state", when (calls) {
                        5 -> "PENDING"
                        6 -> "UNKNOWN"
                        else -> "FAILED"
                    }) }
                })
                return AlbpWire.encodeResponse(q, JsonObject(sample(3).obj("response") + ("rpc_id" to q.getValue("rpc_id"))))
            }
        }
        val lease = object : AlbpClient.VerifiedLease {
            override val profile = "1-draft2"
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
        assertTrue(AlbpClient.exchange(lease, "pairing.revoke", buildJsonObject {}, "op") is AlbpClient.Outcome.Rejected)
        assertEquals(3, calls)
        val ref = AlbpInbox.Revision(java.util.UUID.randomUUID(), AlbpInbox.Change.WRITE, "a".repeat(64))
        val op = AlbpInbox.Operation("op", ref, null, null, AlbpInbox.Phase.UNKNOWN, null)
        repeat(3) { assertNull(AlbpClient.inspect(lease, op)) }
        assertEquals(AlbpInbox.Phase.FAILED, AlbpClient.inspect(lease, op)?.phase)
    }
    private fun uid() = java.util.UUID.randomUUID().toString()
    private val peer = Peer(uid(), 3)
    private val op = uid()
    private val other = uid()
    private val receipt = uid()
    private val owner = Owner(java.util.UUID.randomUUID(), java.util.UUID.randomUUID(), peer)
    private val attempt = Attempt(uid(), uid())
    private val route = AlbpRoute("1-draft2", uid(), uid(), uid(), peer,
        mapOf(attempt to LocalTask(owner, setOf(op, other))))
    private val requestBytes = """{"protocol_version":"ALBP/1","profile":"1-draft2","rpc_id":"rpc-1",
        "source":"STUDIO","source_instance_id":"${route.studio}","target_instance_id":"${peer.instance}",
        "pairing_id":"${route.pairing}","pairing_generation":3,"method":"events.pull",
        "params":{"stream_id":"${route.stream}","after_sequence":0,"limit":10}}""".toByteArray()
    private fun event(n: Int) = """{"protocol_version":"ALBP/1","event_id":"${uid()}","source":"LAB",
        "source_instance_id":"${peer.instance}","target_instance_id":"${route.studio}","pairing_id":"${route.pairing}",
        "pairing_generation":3,"stream_id":"${route.stream}","sequence":$n,"created_at":10,"correlation_id":"${uid()}",
        "task_id":"${attempt.task}","run_id":"${attempt.run}","payload":{},""" +
        if (n == 1) """"operation_id":"$op","event_type":"operation.committed","receipt_id":"$receipt"}"""
        else """"operation_id":"$other","event_type":"operation.failed"}"""
    private fun pageBytes(vararg rows: String) = """{"protocol_version":"ALBP/1","profile":"1-draft2",
        "rpc_id":"rpc-1","ok":true,"result":{"events":[${rows.joinToString(",")}],"high_water":${rows.size},"has_more":false}}""".toByteArray()
    @Test fun draftTwoWorkspaceRequestNeedsNoReceipt() {
        val vector = sample(1)
        val p = Peer("l1", 1)
        val local = AlbpRoute("1-draft2", "s1", "pair-1", "lab-1", p,
            mapOf(Attempt("task-1", "run-1") to LocalTask(owner.copy(peer = p), emptySet())))
        val q = vector.obj("request").toString().toByteArray()
        val reply = vector.obj("response").toString()
        fun parse(body: String) = OperationPage.decode(local, q, body.toByteArray()).entries().single()
        val event = parse(reply)
        assertEquals(Signal.WORKSPACE_REQUESTED, event.signal)
        assertEquals("evt-1", event.eventId)
        assertEquals(OperationHint("s1", "pair-1", "flow-1", 1798416000000L, null, "op-req", null, "req-1"), event.hint)
        assertEquals("Req_A", parse(reply.replace("req-1", "Req_A")).hint?.request)
        bad { parse(reply.replace("req-1", "req.1")) }
        bad { parse(reply.replace("request_id", "workspace_id")) }
        bad { parse(reply.replace("{}", """{"request_id":"req-1"}""")) }
        bad("SCOPE_DENIED") { parse(reply.replace("task-1", "Task-1")) }
    }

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
        bad("SCOPE_DENIED") { read(bytes, route.copy(tasks = mapOf(attempt to LocalTask(owner, emptySet())))) }
        for (id in listOf(peer.instance, route.studio, route.pairing, route.stream)) {
            bad { read(pageBytes(row.replace(id.toString(), uid().toString()))) }
        }
        for (id in listOf(attempt.task, attempt.run, op)) {
            bad("SCOPE_DENIED") { read(pageBytes(row.replace(id.toString(), uid().toString()))) }
        }
        bad { read(pageBytes(row.replace("generation\":3", "generation\":4"))) }
        bad { read(pageBytes(row.replace("operation.committed", "operation.failed"))) }
        bad("UNSUPPORTED_CAPABILITY") { read(pageBytes(row.replace("operation.committed", "operation.future"))) }
        assertEquals("1-1-1-1-1", read(pageBytes(row.replace(receipt, "1-1-1-1-1"))).hint?.receipt)
    }

    @Test fun streamAndSnapshot() {
        val health = query("bridge.health", "{}")
        val streams = """{"state":"READY","streams":[{"stream_id":"s","state":"SEALED","high_water":4,
            "oldest_available":5,"acked_through":4,"event_types":["task.completed"]}]}"""
        answer(health, streams)
        bad { answer(health, streams.replace("SEALED", "closed")) }
        val reconcile = query("state.reconcile", """{"stream_id":"s","limit":2}""")
        val last = """{"watermark":4,"items":[{"kind":"TASK","id":"t","generation":3,"state":"REMOVED"}],
            "reconcile_token":"proof"}"""
        answer(reconcile, last)
        bad { answer(reconcile, last.replace("REMOVED", "RUNNING")) }
        bad { answer(reconcile, last.replace("{\"watermark", "{\"next_cursor\":\"c\",\"watermark")) }
        val ack = query("events.ack", """{"stream_id":"s","through_sequence":4,"reconcile_token":"proof"}""")
        answer(ack, """{"acked_through":5}""")
        bad { answer(ack, """{"acked_through":3}""") }
    }

    @Test fun cumulativeAck() {
        val p = AlbpAck.Prefix(3, 4, 9)
        val none = AlbpAck.Proof.Absent
        val stale = AlbpAck.Proof.Invalid
        assertSame(p, AlbpAck.decide(p, 2, none, true))
        assertSame(p, AlbpAck.decide(p, 3, stale, true))
        assertEquals(p.copy(ack = 4), AlbpAck.decide(p, 4, none, true))
        bad("ACK_OUT_OF_RANGE") { AlbpAck.decide(p, 5, none, true) }
        assertEquals(AlbpAck.Prefix(8, 8, 9), AlbpAck.decide(p, 8, AlbpAck.Proof.Verified(8), true))
        bad("CURSOR_EXPIRED") { AlbpAck.decide(p, 8, AlbpAck.Proof.Verified(7), true) }
        bad("ACK_OUT_OF_RANGE") { AlbpAck.decide(p, 10, AlbpAck.Proof.Verified(10), true) }
        bad("NOT_FOUND") { AlbpAck.decide(p, 2, none, false) }
        bad { AlbpAck.decide(p, -1, none, false) }
    }

    @Test fun groupedMoves() {
        val pair = sample(6)
        val q = pair.obj("request")
        val p = q.obj("params")
        val moves = p.getValue("grants").jsonArray
        for (items in listOf(emptyList<JsonElement>(), moves.reversed(), listOf(moves[0], moves[0]))) {
            val changed = JsonObject(p + ("grants" to JsonArray(items)))
            bad { AlbpWire.encodeRequest(JsonObject(q + ("params" to changed))) }
        }
        bad { AlbpWire.response(q, pair.obj("response").toString().replace("grant-2", "wrong").toByteArray()) }
        val pending = sample(7)
        bad { AlbpWire.response(pending.obj("request"), pending.obj("response").toString()
            .replace("req-1", "wrong").toByteArray()) }
        bad("UNSUPPORTED_PROFILE") { AlbpWire.request(q.toString().replace("1-draft2", "1-draft1").toByteArray()) }
    }

    private fun query(name: String, params: String, source: String = "STUDIO") =
        JsonObject(sample(3).obj("request") + mapOf("method" to JsonPrimitive(name),
            "source" to JsonPrimitive(source), "params" to AlbpJson.read(params.toByteArray())))
    private fun answer(q: JsonObject, body: String) {
        val r = JsonObject(sample(3).obj("response") + mapOf(
            "rpc_id" to q.getValue("rpc_id"), "result" to AlbpJson.read(body.toByteArray())))
        AlbpWire.encodeResponse(q, r)
    }
    @Test fun newDirectionsAndTickets() {
        val task = query("task.status", """{"task_id":"t"}""", "LAB")
        answer(JsonObject(task + ("if_ref_generation" to JsonPrimitive(3))),
            """{"task_id":"t","run_id":"r","stopped":true,"task_generation":2,"state":"CANCELLED"}""")
        bad { AlbpWire.encodeRequest(JsonObject(task + ("source" to JsonPrimitive("STUDIO")))) }
        val opField = "operation_id" to JsonPrimitive("new-op")
        val begin = JsonObject(query("pairing.begin", """{"studio_key":"YQ","studio_nonce":"Yg"}""") + opField)
        bad { AlbpWire.encodeRequest(begin) }
        val unpaired = JsonObject(begin - "pairing_id" - "pairing_generation")
        answer(unpaired, """{"pairing_id":"p","pairing_generation":1,"lab_key":"YQ","lab_nonce":"Yg","proof":"Yw","expires_at":1}""")
        bad { AlbpWire.encodeRequest(JsonObject(unpaired - "operation_id")) }
        answer(JsonObject(query("pairing.confirm", """{"proof":"YQ"}""") + opField), """{"state":"PAIRED"}""")
        answer(query("pairing.status", "{}"), """{"state":"EXPIRED","generation":1}""")
        val params = """{"ctx":{"context_id":"ctx-1","context_generation":1},"tool":"workspace_request","body_sha256":"824c5854833d3d386b483931aadb829f68b1cd45b74a68021ea2fd1ebf5a5dc4","business_operation_id":"op-req"}"""
        val issue = query("call.issue", params)
        val ticket = """{"ticket":"${"A".repeat(43)}","ttl_ms":30000}"""
        answer(issue, ticket)
        bad { answer(issue, ticket.replace("30000", "30001")) }
        bad { AlbpWire.encodeRequest(JsonObject(issue + opField)) }
        bad { AlbpWire.encodeRequest(query("call.issue", params.replace("workspace_request", "lab_write"))) }
        bad { AlbpWire.encodeRequest(query("call.issue", params.replace("workspace_request", "initialize"))) }
        val setup = JsonObject(issue.obj("params") - "business_operation_id" + ("tool" to JsonPrimitive("initialize")))
        answer(query("call.issue", setup.toString()), ticket)
    }

    @Test fun eventConditions() {
        val q = sample(1).obj("request")
        val e = sample(1).obj("response").obj("result").getValue("events").jsonArray.single().jsonObject
        fun page(row: JsonObject, request: JsonObject = q) = answer(request,
            """{"events":[$row],"high_water":1,"has_more":false}""")
        bad { page(JsonObject(e + ("sequence" to JsonPrimitive(0)))) }
        bad { page(JsonObject(e - "run_id")) }
        bad { page(JsonObject(e + ("source" to JsonPrimitive("L")))) }
        val project = JsonObject(e - "task_id" - "run_id" - "request_id" - "operation_id" + mapOf(
            "event_type" to JsonPrimitive("project.changed"), "project_id" to JsonPrimitive("p"),
            "revision_id" to JsonPrimitive("rev")))
        bad { page(project) }
        page(JsonObject(project + ("payload" to buildJsonObject { put("local", true) })))
        val task = JsonObject(e - "request_id" + mapOf("event_type" to JsonPrimitive("task.completed"),
            "payload" to buildJsonObject { put("task_generation", 1) }))
        bad { page(task) }
        page(JsonObject(task + ("source" to JsonPrimitive("STUDIO"))), JsonObject(q + ("source" to JsonPrimitive("LAB"))))
        bad("STREAM_GAP") { OperationPage.decode(route, requestBytes, pageBytes(event(2), event(1))) }
        bad("UNSUPPORTED_PROFILE") { OperationPage.decode(route.copy(profile = "1-draft1"), requestBytes, pageBytes(event(1))) }
    }

    @Test fun e1PullWindow() {
        fun first(h: Long, d: Long, o: Long, x: Long) = AlbpClient.Window(h, d, o).first(x)
        assertNull(first(0, 0, 1, 0))
        bad("STREAM_GAP") { first(10, 10, 5, 3) }
        assertEquals(5L, first(10, 10, 5, 4)!!)
        bad("STREAM_GAP") { first(10, 3, 5, 4) }
        assertNull(first(10, 10, 11, 10))
        bad("STREAM_GAP") { first(10, 10, 11, 9) }
        bad("STREAM_GAP") { first(10, 9, 11, 10) }
        bad { first(0, 0, 1, -1) }
    }

    private fun healthRows(start: Int, count: Int, next: String? = null) = buildJsonObject {
        put("state", "READY")
        putJsonArray("streams") {
            repeat(count) { offset -> add(buildJsonObject {
                put("stream_id", (start + offset).toString().padStart(3, '0'))
                put("state", "OPEN"); put("high_water", 0); put("oldest_available", 1)
                put("acked_through", 0); putJsonArray("event_types") {}
            }) }
        }
        if (next != null) put("next_cursor", next)
    }

    private fun envelope(q: JsonObject, result: JsonObject, errorCode: String? = null) = buildJsonObject {
        put("protocol_version", "ALBP/1"); put("profile", "1-draft2"); put("rpc_id", q.getValue("rpc_id"))
        put("ok", errorCode == null)
        if (errorCode == null) put("result", result) else putJsonObject("error") {
            put("code", errorCode); put("action", AlbpWire.action(errorCode))
        }
    }

    @Test fun e1LegacyEnvelope() {
        val q = query("bridge.health", "{}")
        val full = envelope(q, healthRows(0, 64)).toString().padEnd(65536).toByteArray()
        assertEquals(64, AlbpWire.response(q, full).obj("result").getValue("streams").jsonArray.size)
        bad("PAYLOAD_TOO_LARGE") { AlbpWire.encodeResponse(q, envelope(q, healthRows(0, 65))) }
        bad("PAYLOAD_TOO_LARGE") { AlbpWire.response(q, full + 32.toByte()) }
        bad { AlbpWire.encodeRequest(query("bridge.health", """{"limit":1}""")) }
        bad { answer(query("bridge.health_page", """{"limit":1}"""), healthRows(0, 0, "loop").toString()) }
    }

    private class Lease(val handler: (JsonObject) -> ByteArray) : AlbpClient.VerifiedLease, IAlbpBridge {
        override val profile = "1-draft2"
        override val studio = "s1"
        override val lab = "l1"
        override val pairing = "pair-1"
        override val generation = 1L
        override fun authorizedBridge(method: String, params: JsonObject, operation: String?) = this
        override fun asBinder(): android.os.IBinder = error("No Binder")
        override fun exchange(request: ByteArray) = handler(AlbpWire.request(request))
    }

    private fun caps(pages: Boolean) = buildJsonObject {
        putJsonArray("methods") { if (pages) add(JsonPrimitive("bridge.health_page")) }
        putJsonArray("tools") {}; putJsonArray("capabilities") {}; putJsonArray("event_types") {}
    }

    @Test fun e1Discovery() {
        var calls = 0
        val ids = mutableSetOf<String>()
        val scan = AlbpClient.Discovery(Lease { q ->
            assertTrue(ids.add(q.text("rpc_id")))
            val i = calls++
            assertEquals(if (i == 0) "bridge.capabilities" else "bridge.health_page", q.text("method"))
            assertFalse("operation_id" in q)
            if (i > 0) {
                assertEquals(32L, q.obj("params").number("limit"))
                assertEquals(when (i) { 3, 4 -> "a"; 6 -> "b"; 7 -> "c"; else -> null },
                    q.obj("params")["cursor"]?.jsonPrimitive?.content)
            }
            val result = when (i) {
                0 -> caps(true)
                1 -> healthRows(999, 1)
                2 -> healthRows(800, 1, "a")
                3 -> return@Lease byteArrayOf(0)
                4 -> return@Lease envelope(q, buildJsonObject {}, "CURSOR_EXPIRED").toString().toByteArray()
                5 -> healthRows(0, 32, "b")
                6 -> healthRows(32, 32, "c")
                7 -> healthRows(64, 1)
                8 -> healthRows(0, 0)
                else -> error("unexpected RPC")
            }
            envelope(q, result).toString().toByteArray()
        })
        scan.step(); scan.step(); scan.step()
        assertSame(AlbpClient.Outcome.Unknown, scan.step())
        assertEquals(4, calls)
        scan.step(); scan.step(); scan.remind(); scan.step()
        assertNull(scan.complete)
        assertEquals(setOf("999"), scan.known.keys)
        scan.step()
        assertTrue(scan.rescan)
        assertEquals(65, scan.complete!!.size)
        assertFalse("800" in scan.known)
        scan.step()
        assertEquals(0, scan.complete!!.size)
        assertEquals(66, scan.known.size)
    }

    @Test fun e1NoPaging() {
        var calls = 0
        val scan = AlbpClient.Discovery(Lease { q ->
            val i = calls++
            assertEquals(if (i == 0) "bridge.capabilities" else "bridge.health", q.text("method"))
            envelope(q, if (i == 0) caps(false) else healthRows(0, 1),
                if (i == 2) "PAYLOAD_TOO_LARGE" else null).toString().toByteArray()
        })
        scan.step(); scan.step()
        assertEquals("HEALTH_PAGING_REQUIRED", (scan.step() as AlbpClient.Outcome.Rejected).code)
        assertEquals(1, scan.known.size)
        assertEquals(3, calls)
    }

    @Test fun e1Pairing() {
        val q = JsonObject(query("pairing.confirm", """{"proof":"YQ"}""") + mapOf(
            "operation_id" to JsonPrimitive("op-C"), "rpc_id" to JsonPrimitive("rpc-1")))
        val bytes = AlbpWire.encodeRequest(q)
        val retry = AlbpClient.PairingRetry(bytes)
        val again = AlbpWire.request(retry.prepare("rpc-2", "PAIRED", false))
        assertEquals(q - "rpc_id", again - "rpc_id")
        assertEquals("rpc-2", again.text("rpc_id"))
        val paired = buildJsonObject { put("state", "PAIRED") }
        answer(again, paired.toString())
        bad { AlbpWire.response(again, envelope(q, paired).toString().toByteArray()) }
        bad("IDEMPOTENCY_CONFLICT") {
            retry.prepare("rpc-3", "PAIRED", false, q.toString().replace("YQ", "Yg").toByteArray())
        }
        val terminal = envelope(again, paired, "PAIRING_REVOKED").toString().toByteArray()
        assertEquals("PAIRING_REVOKED", retry.receive(terminal).obj("error").text("code"))
        bad("PAIRING_REVOKED") { retry.prepare("rpc-4", "PAIRED", true) }
        bad("PAIRING_REVOKED") { AlbpClient.PairingRetry(bytes).prepare("rpc-2", "REVOKED", true) }
        bad("CHALLENGE_EXPIRED") { AlbpClient.PairingRetry(bytes).prepare("rpc-2", "PENDING", false) }
    }
}
