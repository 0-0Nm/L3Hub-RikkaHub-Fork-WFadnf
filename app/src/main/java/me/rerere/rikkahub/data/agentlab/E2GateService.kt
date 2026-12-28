package me.rerere.rikkahub.data.agentlab

import android.app.Application
import android.app.Service
import android.content.*
import android.os.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

// Lives only in :albp. No lock is held across outbound peer calls.
internal object E2Gate {
    private class Entry(val owner: IBinder, val peer: IBinder, val session: E2) : IBinder.DeathRecipient {
        var reverse: JsonObject? = null
        var prepared: JsonObject? = null
        var online = false
        override fun binderDied() { drop(this) }
    }
    private val notifications = Executors.newSingleThreadExecutor()
    private var entry: Entry? = null
    private var next = 0L
    @Synchronized private fun drop(e: Entry, notifyOwner: Boolean = true) {
        if (entry !== e) return
        entry = null
        // Private, one-way invalidation to this exact owner's token. Never wait in a Binder callback.
        if (notifyOwner) notifications.execute {
            val data = Parcel.obtain()
            try { runCatching { e.owner.transact(IBinder.FIRST_CALL_TRANSACTION, data, null, IBinder.FLAG_ONEWAY) } }
            finally { data.recycle() }
        }
        runCatching { e.owner.unlinkToDeath(e, 0) }
        runCatching { e.peer.unlinkToDeath(e, 0) }
    }
    @Synchronized fun clear() { entry?.let { drop(it) } }
    @Synchronized fun reverseLost() { clear() }

    @Synchronized fun step(app: Context, owner: IBinder, peer: IBinder, phase: String, data: JsonObject): JsonObject {
        val empty = buildJsonObject {}
        if (phase == "register") {
            val now = SystemClock.elapsedRealtime()
            valid(now >= next && entry == null, "BUSY")
            next = now + 1000L
            val t = FirstPair(app, null).activeTranscript()
            val s = E2(t, data, SystemClock::elapsedRealtime, System::currentTimeMillis) {
                owner.isBinderAlive && peer.isBinderAlive && FirstPair(app, null).activeTranscript() == t
            }
            val e = Entry(owner, peer, s)
            entry = e
            try {
                owner.linkToDeath(e, 0); peer.linkToDeath(e, 0); s.checkLive()
            } catch (ex: Exception) { drop(e); throw ex }
            return empty
        }
        val e = checkNotNull(entry)
        valid(e.owner === owner && e.peer === peer, "AUTH_CHANGED")
        if (phase == "drop") { drop(e, notifyOwner = false); return empty }
        val s = e.session
        s.checkLive()
        val response = when (phase) {
            "prepare" -> {
                val reverse = checkNotNull(e.reverse)
                s.forward(data.obj("first"))
                valid(s.status(data.obj("status")))
                e.prepared ?: buildJsonObject {
                    put("reverse", reverse)
                    put("accept", AlbpInstallation.signE2(app, s.t, s.acceptInput()))
                }.also { e.prepared = it }
            }
            "online" -> {
                checkNotNull(e.prepared)
                s.confirmed(data); e.online = true; empty
            }
            "check" -> { check(e.online); empty }
            "heartbeat" -> {
                check(e.online && data["ids"] == s.ids)
                s.heartbeat(data.number("sent")); empty
            }
            else -> throw AlbpFault("INVALID_ARGUMENT")
        }
        s.checkLive()
        return response
    }

    @Synchronized fun receive(app: Context, bytes: ByteArray): ByteArray? {
        val q = try { AlbpJson.read(bytes) } catch (_: Exception) { return null }
        val method = (q["method"] as? JsonPrimitive)?.content
        if (method == null || method !in setOf(E2.REVERSE, E2.CLOSE, E2.CAPS)) return null
        var rpc = "invalid"
        return try {
            AlbpSchema.id(q.getValue("rpc_id")); rpc = q.text("rpc_id")
            if (method == E2.CLOSE) {
                val t = FirstPair(app, null).activeTranscript()
                val ids = E2.closeIds(t, q)
                if (entry?.session?.ids == ids && entry?.session?.t == t) clear()
                return E2.envelope(rpc, buildJsonObject { put("closed", true) })
            }
            val e = entry ?: throw AlbpFault("AUTH_CHANGED")
            val s = e.session
            val params = s.incoming(q)
            s.checkLive()
            val result = if (method == E2.REVERSE) {
                val reply = s.reverse(params) { input ->
                    e.reverse?.text("proof") ?: AlbpInstallation.signE2(app, s.t, input)
                }
                e.reverse = reply
                reply
            } else {
                valid(params.isEmpty())
                valid(e.online, "TEMPORARILY_UNAVAILABLE")
                buildJsonObject {
                    putJsonArray("methods") {
                        for (name in listOf("bridge.hello", "pairing.status", "pairing.revoke", E2.CAPS, E2.REVERSE, E2.CLOSE)) add(JsonPrimitive(name))
                    }
                    putJsonArray("tools") {}; putJsonArray("capabilities") {}; putJsonArray("event_types") {}
                }
            }
            s.checkLive()
            E2.envelope(rpc, result)
        } catch (ex: Exception) {
            E2.envelope(rpc, null, (ex as? AlbpFault)?.code ?: "PROOF_INVALID")
        }
    }
}

class E2GateService : Service() {
    private val endpoint = object : IE2Gate.Stub() {
        override fun step(owner: IBinder, peer: IBinder, phase: String, payload: ByteArray): ByteArray {
            check(Binder.getCallingUid() == android.os.Process.myUid())
            return AlbpJson.write(E2Gate.step(application, owner, peer, phase, AlbpJson.read(payload)))
        }
    }
    override fun onBind(intent: Intent): IBinder? = if (Build.VERSION.SDK_INT >= 28 &&
        packageName == AlbpClient.STUDIO_APPLICATION_ID && Application.getProcessName() == "$packageName:albp") endpoint else null
    override fun onUnbind(intent: Intent?): Boolean { E2Gate.clear(); return false }
    override fun onDestroy() { E2Gate.clear(); super.onDestroy() }
}

internal class E2Probe(private val app: Context, val hold: ReadOwner.Attempt? = null) : ServiceConnection {
    private companion object { val timer = Executors.newSingleThreadScheduledExecutor() }
    private val ready = CompletableDeferred<Boolean>()
    private val owner = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != IBinder.FIRST_CALL_TRANSACTION || flags and IBinder.FLAG_ONEWAY == 0 ||
                Binder.getCallingUid() != android.os.Process.myUid() || data.dataAvail() != 0) return false
            disconnect()
            return true
        }
    }
    private val active = AtomicBoolean(true)
    @Volatile private var gate: IE2Gate? = null
    @Volatile var lost: () -> Unit = {}
    var summary: String? = null
        private set
    suspend fun bind(): Boolean = app.bindService(Intent(app, E2GateService::class.java), this, Context.BIND_AUTO_CREATE) &&
        withTimeoutOrNull(5000L) { ready.await() } == true
    private val death = IBinder.DeathRecipient { disconnect() }
    fun unbind() {
        runCatching { gate?.asBinder()?.unlinkToDeath(death, 0) }
        active.set(false)
        runCatching { app.unbindService(this) }
    }
    private fun disconnect() { active.set(false); ready.complete(false); lost() }
    override fun onNullBinding(name: ComponentName) = disconnect()
    override fun onBindingDied(name: ComponentName) = disconnect()
    override fun onServiceDisconnected(name: ComponentName) = disconnect()
    override fun onServiceConnected(name: ComponentName, service: IBinder) {
        if (!active.get() || gate != null || name != ComponentName(app, E2GateService::class.java)) return disconnect()
        gate = IE2Gate.Stub.asInterface(service)
        try { service.linkToDeath(death, 0) } catch (_: Exception) { return disconnect() }
        ready.complete(true)
    }
    fun run(peer: IBinder, online: OnlineCheck, send: (ByteArray) -> ByteArray?, timeout: () -> Unit) {
        val control = checkNotNull(gate)
        val t = FirstPair(app, null).activeTranscript()
        val s = E2(t, E2.fresh(), SystemClock::elapsedRealtime, System::currentTimeMillis) {
            hold?.open() != false && active.get() && control.asBinder().isBinderAlive && online.live() &&
                FirstPair(app, null).activeTranscript() == t && active.get() && online.live()
        }
        fun bounded(teardown: Boolean = false, block: () -> ByteArray?): ByteArray? {
            val budget = if (teardown) 5000L else minOf(5000L, s.remaining())
            valid(budget > 0L, "CHALLENGE_EXPIRED")
            val start = SystemClock.elapsedRealtime()
            val pending = AtomicBoolean(true)
            val alarm = timer.schedule({ if (pending.compareAndSet(true, false)) { active.set(false); timeout() } },
                budget, TimeUnit.MILLISECONDS)
            try {
                check(teardown || (active.get() && hold?.open() != false))
                val result = block()
                check(pending.compareAndSet(true, false) && SystemClock.elapsedRealtime() - start < budget)
                return result
            } finally { alarm.cancel(false) }
        }
        fun local(phase: String, data: JsonObject): JsonObject {
            s.checkLive()
            val bytes = bounded { control.step(owner, peer, phase, AlbpJson.write(data)) }
            s.checkLive()
            return AlbpJson.read(checkNotNull(bytes))
        }
        val died = IBinder.DeathRecipient { disconnect() }
        peer.linkToDeath(died, 0)
        try {
            summary = s.discover(::local, { bytes -> bounded { send(bytes) } }) { delay ->
                val end = SystemClock.elapsedRealtime() + delay
                while (true) {
                    check(hold?.open() != false && active.get() && peer.isBinderAlive && control.asBinder().isBinderAlive)
                    val left = end - SystemClock.elapsedRealtime()
                    if (left <= 0L) break
                    Thread.sleep(minOf(left, 250L))
                }
            }
            hold?.let { attempt ->
                val reader = OnlineReview(t, s.ids.text("connection_id"), s.methods, SystemClock::elapsedRealtime,
                    alive = { active.get() && peer.isBinderAlive && control.asBinder().isBinderAlive && attempt.open() },
                    attest = { local("check", buildJsonObject {}) },
                    pulse = { sent ->
                        local("heartbeat", buildJsonObject { put("ids", s.ids); put("sent", sent) })
                        s.heartbeat(sent)
                    }, send = { bytes -> bounded { send(bytes) } },
                    pin = { route, digest, write ->
                        FirstPair(app, null, pairedOnly = true).withTaskPair { _, hash, current ->
                            route == current && hash == digest && write()
                        }
                    })
                attempt.serve(reader)
            }
        } finally {
            hold?.stop()
            runCatching { peer.unlinkToDeath(died, 0) }
            active.set(false)
            runCatching { bounded(teardown = true) { control.step(owner, peer, "drop", AlbpJson.write(s.ids)) } }
            runCatching {
                if (online.live() && FirstPair(app, null).activeTranscript() == t) {
                    val close = s.request(E2.CLOSE, s.ids)
                    val raw = bounded(teardown = true) { send(AlbpJson.write(close)) }
                    if (hold != null && raw != null && s.result(close, raw) == buildJsonObject { put("closed", true) } &&
                        online.live() && FirstPair(app, null).activeTranscript() == t &&
                        java.io.File(app.noBackupFilesDir, "albp-studio.db").isFile) {
                        AlbpInbox.shared(app).rememberClose(PairProof.digest(t), s.ids)
                    }
                }
            }
        }
    }
}
