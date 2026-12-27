package me.rerere.rikkahub.data.agentlab

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.util.AtomicFile
import kotlinx.serialization.json.*
import java.io.File
import java.io.RandomAccessFile
import java.security.*
import java.security.interfaces.ECPublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.UUID

internal object PairProof {
    private fun key(encoded: String): ECPublicKey {
        val bytes = Base64.getUrlDecoder().decode(encoded)
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(bytes)) as ECPublicKey
        require(key.encoded.contentEquals(bytes))
        return key
    }

    // Strict wire fields; compare the domain to the installation's Keystore P-256 key.
    fun verify(begin: JsonObject, answer: JsonObject): String {
        val params = begin.obj("params")
        val s = params.text("studio_key")
        val l = answer.text("lab_key")
        val sn = params.text("studio_nonce")
        val ln = answer.text("lab_nonce")
        require(sn.length == 43 && ln.length == 43 && sn != ln)
        val own = key(s)
        val peer = key(l)
        val a = own.params
        val b = peer.params
        require(a.curve.field.fieldSize == 256 && a.curve == b.curve && a.generator == b.generator &&
            a.order == b.order && a.cofactor == b.cofactor && own.w != peer.w)
        val t = listOf("ALBP/1", answer.text("pairing_id"), answer.number("pairing_generation").toString(),
            begin.text("source_instance_id"), begin.text("target_instance_id"), s, l, sn, ln).joinToString("\n")
        require(Signature.getInstance("SHA256withECDSA").run {
            initVerify(peer)
            update("L\n$t".toByteArray())
            verify(Base64.getUrlDecoder().decode(answer.text("proof")))
        })
        return t
    }

    private fun verifySignature(encoded: String, message: String, proof: String) {
        valid(Signature.getInstance("SHA256withECDSA").run {
            initVerify(key(encoded))
            update(message.toByteArray())
            verify(Base64.getUrlDecoder().decode(proof))
        }, "PROOF_INVALID")
    }

    // Reconstruct both signed halves from the 431 record, never from a hello.
    fun pinned(record: JsonObject, studio: String, own: String, allowPending: Boolean = false): String {
        val begin = AlbpWire.request(AlbpJson.write(record.obj("begin")))
        valid(begin.text("method") == "pairing.begin" && begin.text("source") == "STUDIO")
        valid(begin.text("source_instance_id") == studio && begin.obj("params").text("studio_key") == own &&
            begin.text("target_instance_id") != studio, "INSTANCE_CHANGED")
        val pair = AlbpWire.response(begin, AlbpJson.write(record.obj("answer"))).obj("result")
        val t = verify(begin, pair)
        if (allowPending && "confirm" !in record && "paired" !in record) return t
        valid("confirm" in record, "PAIRING_REQUIRED")
        val confirm = AlbpWire.request(AlbpJson.write(record.obj("confirm")))
        valid(confirm.text("method") == "pairing.confirm" && confirm["operation_id"] != begin["operation_id"] &&
            listOf("source", "source_instance_id", "target_instance_id").all { confirm[it] == begin[it] } &&
            listOf("pairing_id", "pairing_generation").all { confirm[it] == pair[it] }, "PAIRING_STALE")
        verifySignature(own, "S\n$t", confirm.obj("params").text("proof"))
        return t
    }

    fun match(t: String, q: JsonObject, incoming: Boolean) {
        val fields = t.split('\n')
        valid(q.text("source") == (if (incoming) "LAB" else "STUDIO") &&
            q.text("source_instance_id") == fields[if (incoming) 4 else 3] &&
            q.text("target_instance_id") == fields[if (incoming) 3 else 4], "INSTANCE_CHANGED")
        valid(q.text("pairing_id") == fields[1] && q.text("pairing_generation") == fields[2], "PAIRING_STALE")
    }

    fun labHello(t: String, q: JsonObject, result: JsonObject) {
        match(t, q, false)
        val fields = t.split('\n')
        valid(q.text("method") == "bridge.hello" && result.text("role") == "LAB" &&
            result.text("instance_id") == fields[4], "INSTANCE_CHANGED")
        val challenge = q.obj("params").text("challenge")
        valid(challenge != fields[7] && challenge != fields[8], "PROOF_INVALID")
        verifySignature(fields[6], "L\n$t\n$challenge", result.text("proof"))
    }

    fun active(record: JsonObject) {
        if ("stop" in record) throw AlbpFault(if (record.text("stop") in setOf("PAIRING_REVOKED", "REVOKED"))
            "PAIRING_REVOKED" else "PAIRING_STALE")
        valid(record["paired"] == JsonPrimitive(true) && "waiting" !in record, "PAIRING_REQUIRED")
    }

    fun digest(t: String) = MessageDigest.getInstance("SHA-256").digest(t.toByteArray())
        .joinToString("") { "%02x".format(it) }

    enum class Next { STOP, RECORDED, STATUS_ONLY, ASK, CONFIRM }

    fun next(state: String, paired: Boolean, submitted: Boolean, refusedPending: Boolean,
             live: Boolean, digest: String, approval: String?): Next = when {
        state == "PAIRED" && submitted -> Next.RECORDED
        state != "PENDING" || paired -> Next.STOP
        !live || (submitted && !refusedPending) -> Next.STATUS_ONLY
        approval == null -> Next.ASK
        approval == digest -> Next.CONFIRM
        else -> Next.STATUS_ONLY
    }

    fun live(start: Long, now: Long, boot: Long, current: Long, expires: Long, wall: Long) =
        boot >= 0 && boot == current && now >= start && now - start < 120_000L && expires - wall in 1L..120_000L
}

// Single outbound binding, single worker. Never publish to :albp or persist.
// Only the locked pairing record (including its tombstone) crosses processes.
internal class OnlineCheck(private val connected: () -> Boolean) {
    private val open = java.util.concurrent.atomic.AtomicBoolean(true)
    private var started = false
    fun close() { open.set(false) }

    // Draft2/E1 define no authenticated acknowledgement of the reverse proof.
    // Signing a reverse hello in :albp does NOT establish peer verification.
    private class Receipt(val owner: OnlineCheck, val transcript: String, val challenge: String)
    private fun verifiedReceipt(): Receipt? = null

    fun discover(t: String, hello: JsonObject, proof: JsonObject, status: JsonObject,
                 current: () -> Boolean, query: () -> JsonObject): String {
        check(!started)
        started = true
        fun live() {
            check(open.get() && current() && connected() && open.get())
        }
        try {
            live()
            PairProof.labHello(t, hello, proof)
            check(status.text("state") == "PAIRED" && status["generation"] == hello["pairing_generation"])
            live()
            val receipt = verifiedReceipt()
                ?: return "本次已验 ALB 签名和配对代次。需 ALB 补充绑定本连接、双方实例、配对代次及双挑战的反向验签回执；未查询能力，业务关闭"
            check(receipt.owner === this && receipt.transcript == t &&
                receipt.challenge == hello.obj("params").text("challenge"))
            live()
            val summary = summarize(query())
            live()
            return summary
        } finally {
            close()
        }
    }

    companion object {
        fun summarize(body: JsonObject): String {
            AlbpSchema.method("bridge.capabilities").result(body)
            val port = body.number("mcp_port")
            require(port in 1L..65535L && body.text("mcp_path") == "/albp/v1/mcp")
            fun names(field: String): Set<String> {
                val entries = body.getValue(field).jsonArray.map { it.jsonPrimitive.content }
                require(entries.none { it.isBlank() } && entries.distinct().size == entries.size)
                return entries.toSet()
            }
            val methods = names("methods")
            val common = listOf("bridge.hello", "pairing.status", "bridge.capabilities").filter { it in methods }
            return "本次快照 · B06-C 声明 127.0.0.1:$port/albp/v1/mcp（未连接）" +
                "；共同检查方法：${common.joinToString().ifEmpty { "无" }}" +
                "；对端声明 ${names("tools").size} 工具、${names("capabilities").size} 能力、${names("event_types").size} 事件类型。业务协商范围为空，未授权"
        }
    }
}

// AtomicFile has no cross-process exclusion. Never hold this lock across peer IPC.
internal class FirstPair(private val app: Context, private val approval: String?, private val pairedOnly: Boolean = false,
                         private val discovery: Boolean = false) {
    init { require(!discovery || (pairedOnly && approval == null)) }
    private companion object {
        @Synchronized
        fun <T> locked(dir: File, block: () -> T): T =
            RandomAccessFile(File(dir, "albp.first.draft2.lock"), "rw").use { handle ->
                handle.channel.lock().use { block() }
            }
    }

    private fun readLocked(): JsonObject {
        val path = file.baseFile.path
        if (!file.baseFile.exists() && !File("$path.bak").exists()) {
            check(!File("$path.new").exists())
            return JsonObject(emptyMap())
        }
        return AlbpJson.read(file.readFully()).also { check("begin" in it) }
    }

    private fun pinned(allowPending: Boolean = false) =
        PairProof.pinned(record, studio, AlbpInstallation.pairingKey(app, studio), allowPending)

    // Local identity only. Retain revocation exclusion through the ledger transaction.
    fun <T> withTaskPair(block: (Peer, String, PairRoute) -> T): T = locked(app.noBackupFilesDir) {
        record = readLocked()
        PairProof.active(record)
        val (instance, key) = AlbpInstallation.existing(app)
        val transcript = PairProof.pinned(record, instance, key)
        val parts = transcript.split('\n')
        val peer = Peer(parts[4], parts[2].toLong())
        block(peer, PairProof.digest(transcript), PairRoute(peer, parts[3], parts[1]))
    }

    fun initialInstance(): String = locked(app.noBackupFilesDir) {
        val saved = readLocked()
        if ("stop" in saved) PairProof.active(saved)
        valid(saved.isEmpty(), "PAIRING_REQUIRED")
        studio
    }

    fun incoming(q: JsonObject): JsonObject = locked(app.noBackupFilesDir) {
        record = readLocked()
        valid("answer" in record, "PAIRING_REQUIRED")
        val method = q.text("method")
        val t = pinned(allowPending = method == "pairing.revoke" || method == "pairing.status" || "stop" in record)
        PairProof.match(t, q, true)
        if (method == "pairing.revoke") {
            valid(q["operation_id"] != record.obj("begin")["operation_id"] &&
                q["operation_id"] != record["confirm"]?.jsonObject?.get("operation_id"), "IDEMPOTENCY_CONFLICT")
            if ("stop" !in record) writeLocked("stop" to JsonPrimitive("REVOKED"), "revoke" to q)
            valid(record.text("stop") in setOf("REVOKED", "PAIRING_REVOKED"), "PAIRING_STALE")
            return@locked buildJsonObject { put("state", "REVOKED") }
        }
        if (method == "pairing.status") {
            // A pairing generation is not a synchronization Ref version.
            valid("if_ref_generation" !in q, "STALE_GENERATION")
            val revoked = record["stop"]?.jsonPrimitive?.content in setOf("REVOKED", "PAIRING_REVOKED")
            if (!revoked) PairProof.active(record)
            return@locked buildJsonObject {
                put("state", if (revoked) "REVOKED" else "PAIRED")
                put("generation", q.number("pairing_generation"))
            }
        }
        valid(method == "bridge.hello", "PAIRING_REQUIRED")
        PairProof.active(record)
        val challenge = q.obj("params").text("challenge")
        valid(challenge !in t.lines().takeLast(2), "PROOF_INVALID")
        val signature = AlbpInstallation.hello(app, t, challenge)
        buildJsonObject {
            put("instance_id", studio)
            put("role", "STUDIO")
            put("proof", signature)
        }
    }

    class View(val label: String, val digest: String? = null)
    var view = View("结果未知，请核对状态；不会自动重发")
        private set
    private val file by lazy { AtomicFile(File(app.noBackupFilesDir, "albp.first.draft2")) }
    private var record = JsonObject(emptyMap())
    private val studio by lazy { AlbpInstallation.instance(app) }
    private fun boot() = Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT).toLong()
    private fun nonce() = Base64.getUrlEncoder().withoutPadding().encodeToString(
        ByteArray(32).also { SecureRandom().nextBytes(it) })

    private fun save(vararg values: Pair<String, JsonElement>) = locked(app.noBackupFilesDir) {
        check(readLocked() == record && "stop" !in record)
        writeLocked(*values)
    }

    private fun writeLocked(vararg values: Pair<String, JsonElement>) {
        val next = JsonObject((record - "waiting") + values.toMap())
        val bytes = AlbpJson.write(next)
        val out = file.startWrite()
        try {
            out.write(bytes)
            out.fd.sync()
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
        check(file.readFully().contentEquals(bytes))
        record = next
    }

    private fun request(method: String, params: JsonObject, lab: String? = null, pair: JsonObject? = null) = buildJsonObject {
        put("protocol_version", "ALBP/1")
        put("profile", AlbpSchema.PROFILE)
        put("source", "STUDIO")
        put("source_instance_id", studio)
        put("method", method)
        put("rpc_id", UUID.randomUUID().toString())
        put("params", params)
        if (lab != null) put("target_instance_id", lab)
        if (pair != null) {
            put("pairing_id", pair.text("pairing_id"))
            put("pairing_generation", pair.number("pairing_generation"))
        }
        if (method == "pairing.begin" || method == "pairing.confirm") put("operation_id", UUID.randomUUID().toString())
    }

    private fun terminal(state: String): View {
        save("stop" to JsonPrimitive(state))
        return View("配对已停用：$state。不会恢复信任")
    }

    fun run(send: (ByteArray) -> ByteArray?, online: OnlineCheck) {
        view = try { advance(send, online) } catch (_: Exception) {
            if (discovery) View("未确认有效配对、双向身份或能力响应，检查关闭；未授权") else
            View("身份、存储、证明或通信未核实。业务关闭，请核对状态，不会自动重发")
        }
    }

    private fun advance(send: (ByteArray) -> ByteArray?, online: OnlineCheck): View {
        record = locked(app.noBackupFilesDir) { readLocked() }
        if (pairedOnly) PairProof.active(record)
        if ("stop" in record) return View("配对已停用：${record.text("stop")}。不恢复旧信任")
        fun call(q: JsonObject): JsonObject {
            val bytes = AlbpWire.encodeRequest(q)
            check(AlbpInstallation.instance(app) == studio)
            fun current() = locked(app.noBackupFilesDir) {
                check(readLocked() == record && AlbpInstallation.instance(app) == studio)
            }
            current()
            val reply = checkNotNull(send(bytes))
            current()
            return AlbpWire.response(q, reply)
        }
        fun rejected(r: JsonObject): View {
            return when (val code = r.obj("error").text("code")) {
                "PAIRING_REVOKED", "CHALLENGE_EXPIRED", "INSTANCE_CHANGED", "PAIRING_STALE" -> terminal(code)
                "PAIRING_PENDING" -> View("请先在 AgentLab 确认，再核对状态")
                else -> View("对端未确认，请核对状态；不重放操作")
            }
        }
        if (record.isEmpty()) {
            check(approval == null)
            val hello = call(request("bridge.hello", buildJsonObject { put("challenge", nonce()) }))
            if ("error" in hello) return View("初始握手被拒绝，未发起配对")
            val peer = hello.obj("result")
            val lab = peer.text("instance_id")
            check(lab != studio && "proof" !in peer)
            val begin = request("pairing.begin", buildJsonObject {
                put("studio_nonce", nonce())
                put("studio_key", AlbpInstallation.pairingKey(app, studio))
            }, lab)
            AlbpWire.encodeRequest(begin)
            save("begin" to begin, "boot" to JsonPrimitive(boot()), "start" to JsonPrimitive(SystemClock.elapsedRealtime()))
            val answer = call(begin)
            if ("error" in answer) return rejected(answer)
            save("answer" to answer)
        }
        val begin = AlbpWire.request(AlbpJson.write(record.obj("begin")))
        check(begin.text("method") == "pairing.begin" && begin.text("source_instance_id") == studio)
        check(begin.obj("params").text("studio_key") == AlbpInstallation.pairingKey(app, studio))
        if ("answer" !in record) return View("首次请求结果未知，缺少配对号。请在 AgentLab 核对，不重发")
        val pair = AlbpWire.response(begin, AlbpJson.write(record.obj("answer"))).obj("result")
        val t = PairProof.verify(begin, pair)
        val digest = PairProof.digest(t)
        val lab = begin.text("target_instance_id")
        check(lab != studio)
        fun inspectPair(): View {
            PairProof.active(record)
            check(pinned() == t)
            val q = request("bridge.hello", buildJsonObject { put("challenge", nonce()) }, lab, pair)
            val answer = call(q)
            if ("error" in answer) return rejected(answer)
            PairProof.labHello(t, q, answer.obj("result"))
            val latest = call(request("pairing.status", buildJsonObject {}, lab, pair))
            if ("error" in latest) return rejected(latest)
            val state = latest.obj("result").text("state")
            if (state != "PAIRED") return terminal(state)
            if (discovery) {
                val summary = online.discover(t, q, answer.obj("result"), latest.obj("result"), current = {
                    locked(app.noBackupFilesDir) {
                        val now = readLocked()
                        PairProof.active(now)
                        now == record && pinned() == t
                    }
                }) {
                    val reply = call(request("bridge.capabilities", buildJsonObject {}, lab, pair))
                    if ("error" in reply) rejected(reply)
                    reply.obj("result")
                }
                return View(summary)
            }
            return locked(app.noBackupFilesDir) {
                check(readLocked() == record && pinned() == t)
                View("本次已验 AgentLab 签名及配对代次。对端验签无回执，双向未确认；业务关闭，无工程权限")
            }
        }
        if ("paired" in record) return inspectPair()
        if ("confirm" in record) check(pinned() == t)
        val status = call(request("pairing.status", buildJsonObject {}, lab, pair))
        if ("error" in status) return rejected(status)
        val state = status.obj("result").text("state")
        fun live() = PairProof.live(record.number("start"), SystemClock.elapsedRealtime(), record.number("boot"),
            boot(), pair.number("expires_at"), System.currentTimeMillis())
        val previous = record["confirm"] as? JsonObject
        when (PairProof.next(state, "paired" in record, previous != null, "waiting" in record,
            state == "PENDING" && live(), digest, approval)) {
            PairProof.Next.STOP -> return terminal(if (state == "PAIRED" || state == "PENDING") "状态冲突" else state)
            PairProof.Next.RECORDED -> {
                save("paired" to JsonPrimitive(true))
                return inspectPair()
            }
            PairProof.Next.STATUS_ONLY -> return View("结果未决或挑战不可用，仅核对状态，不重发")
            PairProof.Next.ASK -> return View("待双端确认 · 120 秒内有效", digest)
            PairProof.Next.CONFIRM -> check(live())
        }
        // Only explicit PAIRING_PENDING permits another user-approved attempt.
        val confirm = if (previous == null) request("pairing.confirm", buildJsonObject {
            put("proof", AlbpInstallation.confirm(app, t))
        }, lab, pair) else {
            val retry = AlbpClient.PairingRetry(AlbpJson.write(previous))
            AlbpWire.request(retry.prepare(UUID.randomUUID().toString(), "PENDING", live()))
        }
        check(confirm.text("method") == "pairing.confirm" && confirm["operation_id"] != begin["operation_id"])
        AlbpWire.encodeRequest(confirm)
        save("confirm" to confirm)
        check(live())
        val reply = call(confirm)
        if ("error" in reply) {
            if (reply.obj("error").text("code") == "PAIRING_PENDING") save("waiting" to JsonPrimitive(true))
            return rejected(reply)
        }
        save("paired" to JsonPrimitive(true))
        return inspectPair()
    }
}

internal data class PairRoute(val peer: Peer, val studio: String, val pairing: String) {
    fun accepts(lease: AlbpClient.VerifiedLease) = lease.profile == AlbpSchema.PROFILE &&
        lease.lab == peer.instance && lease.generation == peer.generation &&
        lease.studio == studio && lease.pairing == pairing
}
