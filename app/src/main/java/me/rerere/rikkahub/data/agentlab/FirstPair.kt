package me.rerere.rikkahub.data.agentlab

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.util.AtomicFile
import kotlinx.serialization.json.*
import java.io.File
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

// Sole writer: AlbpProbe's serialized worker. A record is evidence, never a lease.
internal class FirstPair(private val app: Context, private val approval: String?) {
    class View(val label: String, val digest: String? = null)
    var view = View("结果未知，请核对状态；不会自动重发")
        private set
    private val file by lazy { AtomicFile(File(app.noBackupFilesDir, "albp.first.draft2")) }
    private var record = JsonObject(emptyMap())
    private val studio by lazy { AlbpInstallation.instance(app) }
    private fun boot() = Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT).toLong()
    private fun nonce() = Base64.getUrlEncoder().withoutPadding().encodeToString(
        ByteArray(32).also { SecureRandom().nextBytes(it) })

    private fun save(vararg values: Pair<String, JsonElement>) {
        val next = JsonObject(record + values.toMap())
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

    fun run(send: (ByteArray) -> ByteArray?) {
        view = try { advance(send) } catch (_: Exception) {
            View("身份、存储、证明或通信未核实。请核对状态，不会自动重发")
        }
    }

    private fun advance(send: (ByteArray) -> ByteArray?): View {
        if (file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()) {
            record = AlbpJson.read(file.readFully())
            check("begin" in record)
        }
        if ("stop" in record) return View("配对已停用：${record.text("stop")}。不恢复旧信任")
        fun call(q: JsonObject): JsonObject {
            val bytes = AlbpWire.encodeRequest(q)
            check(AlbpInstallation.instance(app) == studio)
            return AlbpWire.response(q, checkNotNull(send(bytes)))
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
                return View("已核对配对记录。双向认证未完成，业务关闭，无工程权限")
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
        record = JsonObject(record - "waiting")
        save("confirm" to confirm)
        check(live())
        val reply = call(confirm)
        if ("error" in reply) {
            if (reply.obj("error").text("code") == "PAIRING_PENDING") save("waiting" to JsonPrimitive(true))
            return rejected(reply)
        }
        save("paired" to JsonPrimitive(true))
        return View("已配对。双向认证未完成，业务关闭，未授予工程权限")
    }
}
