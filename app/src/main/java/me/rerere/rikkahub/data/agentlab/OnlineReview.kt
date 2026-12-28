package me.rerere.rikkahub.data.agentlab

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.*
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

// Single main-process slot. Only a settings gesture can allocate an attempt.
internal object ReadOwner {
    class View(val active: Boolean, val label: String)
    private val mutable = MutableStateFlow(View(false, "仅手动开启 · 离开设置后保持，每约 10 秒核对活性，不自动重连"))
    val state = mutable.asStateFlow()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    @Volatile private var slot: Attempt? = null
    fun current() = slot?.current()

    @Synchronized fun toggle(context: Context, displayed: View) {
        if (displayed !== mutable.value) return
        slot?.let { it.stop(); return }
        val attempt = Attempt()
        slot = attempt
        mutable.value = View(true, "正在验证双方身份，可点按断开")
        scope.launch {
            val binding = launch {
                try { AlbpProbe.hold(context.applicationContext, attempt) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { /* closed below */ }
                finally { attempt.stop() }
            }
            try {
                while (attempt.open()) { delay(250); attempt.watch() }
            } finally {
                // Authority was already retired. Give the worker a short chance to send close;
                // a stuck synchronous transaction must not keep either binding alive.
                withTimeoutOrNull(750L) { binding.join() }
                binding.cancelAndJoin()
                finish(attempt)
            }
        }
    }
    @Synchronized private fun finish(a: Attempt) {
        if (slot !== a) return
        slot = null
        mutable.value = View(false, "未连接 · 请确认配对及双方支持 E2.1；点按重新验证，不自动重连")
    }
    @Synchronized private fun publish(a: Attempt) {
        if (a.open()) mutable.value = View(true, "默认只读 · 约 10 秒检查活性，失联即关闭；恢复绑定需另行确认")
    }
    class Attempt {
        private val started = SystemClock.elapsedRealtime()
        private val stopped = AtomicBoolean()
        @Volatile private var reader: OnlineReview? = null
        fun open() = !stopped.get() && slot === this
        fun stop() { stopped.set(true) }
        fun current() = reader?.takeIf { open() && it.instant() }
        fun watch() {
            val live = reader
            if (live == null) {
                if (SystemClock.elapsedRealtime() - started >= 75000L) stop()
            } else if (!live.instant()) stop()
        }
        fun serve(session: OnlineReview) {
            check(open() && session.health() && open() && SystemClock.elapsedRealtime() - started < 75000L)
            reader = session
            publish(this)
            var next = SystemClock.elapsedRealtime() + 10000L
            while (open()) {
                Thread.sleep(250)
                if (!open() || !session.instant()) break
                if (SystemClock.elapsedRealtime() >= next) {
                    if (!session.health()) break
                    next = SystemClock.elapsedRealtime() + 10000L
                }
            }
        }
    }
}

// Serialized transport. Selection remains read-only; only a confirmed native action creates a private recovery lease.
internal class OnlineReview(
    transcript: String, private val connection: String, private val methods: Set<String>,
    private val clock: () -> Long, private val alive: () -> Boolean, private val attest: () -> Unit,
    private val pulse: (Long) -> Unit, private val send: (ByteArray) -> ByteArray?,
    private val pin: (PairRoute, String, () -> Boolean) -> Boolean = { _, _, _ -> false },
) {
    private val parts = transcript.lines()
    private val digest = PairProof.digest(transcript)
    private val route = PairRoute(Peer(parts[4], parts[2].toLong()), parts[3], parts[1])
    private val closed = AtomicBoolean()
    @Volatile private var evidence = clock()
    @Volatile private var ready = false
    private fun validNow(): Boolean {
        if (closed.get()) return false
        if (!alive() || clock() - evidence !in 0L until 30000L) closed.set(true)
        return !closed.get()
    }
    fun instant() = ready && validNow()

    // No health RPC or lease. A different registration connection is not evidence for this one.
    fun requestLink(expected: PairRoute, hash: String, registeredOn: String?): String = when {
        expected != route || hash != digest || !instant() -> "连接与当前配对不符或已失效"
        registeredOn != null && registeredOn != connection -> "在线，但登记来自其他连接"
        else -> "当前配对在线"
    }
    private inline fun guarded(block: () -> Unit): Boolean = try {
        check(validNow()); attest(); check(validNow())
        block()
        check(validNow()); true
    } catch (_: Exception) { closed.set(true); false }

    private fun rpc(method: String, params: JsonObject, operation: String? = null,
                    fence: (() -> Boolean)? = null): JsonObject {
        check(method in methods)
        val q = buildJsonObject {
            put("protocol_version", "ALBP/1"); put("profile", AlbpSchema.PROFILE)
            put("rpc_id", UUID.randomUUID().toString()); put("source", "STUDIO")
            put("source_instance_id", route.studio); put("target_instance_id", route.peer.instance)
            put("pairing_id", route.pairing); put("pairing_generation", route.peer.generation)
            operation?.let { put("operation_id", it) }
            put("connection_id", connection); put("method", method); put("params", params)
        }
        val bytes = AlbpWire.encodeRequest(q)
        check(fence?.invoke() != false && validNow())
        val sent = clock()
        val r = AlbpWire.response(q, checkNotNull(send(bytes)))
        check((fence != null || r["ok"] == JsonPrimitive(true)) && validNow())
        attest()
        check(clock() - sent in 0L until 5000L && validNow())
        return r
    }

    @Synchronized fun health(): Boolean = guarded {
        val sent = clock()
        val response = if ("bridge.health_page" in methods)
            rpc("bridge.health_page", buildJsonObject { put("limit", 32) })
        else rpc("bridge.health", buildJsonObject {})
        // Only the first page is needed for liveness; never infer completeness or advance ACK.
        check(response.obj("result").text("state") == "READY" && validNow())
        pulse(sent)
        check(validNow() && clock() - sent in 0L until 5000L)
        evidence = sent
        ready = true
    }

    // No generic write handle escapes. Only a newly committed intent may make the one mutation.
    suspend fun initial(ledger: AlbpInbox, scope: StudioScope, expected: PairRoute, transcriptHash: String,
                        current: () -> Boolean, refresh: suspend () -> Boolean): StudioRun? {
        fun active() = current() && instant()
        if (expected != route || digest != transcriptHash || scope.owner.peer != route.peer || !active() ||
            !methods.containsAll(setOf("context.register", "operation.status", "receipt.get", "context.status",
                "context.binding_status")) || !health() || !refresh()) return null
        var saved: AlbpInbox.Initial? = null
        if (!pin(route, digest) {
                saved = ledger.beginInitial(scope, connection, ::active)
                saved != null
            }) return null
        val intent = saved ?: return null
        fun valid() = active() && ledger.initialLive(intent)
        if (!refresh() || !valid()) return null
        val proof = synchronized(this) {
            InitialProof.verify(intent, ::valid) { method, params, op, fence ->
                var result: JsonObject? = null
                if (guarded {
                        val response = rpc(method, params, op, fence)
                        if (response["ok"] == JsonPrimitive(true)) result = response.obj("result")
                    }) result else null
            }
        } ?: return null
        if (!refresh() || !valid()) return null
        var confirmed: StudioRun? = null
        return synchronized(this) {
            if (guarded {} && pin(route, digest) {
                    confirmed = ledger.confirmInitial(intent, proof, ::active)
                    confirmed != null
                } && active()) confirmed else null
        }
    }

    @Synchronized fun inspectBinding(target: LocalReview.Target, current: () -> Boolean): String? {
        val run = target.row.run ?: return null
        if (target.row.kind != "RECOVERY" || target.row.key != run.attempt.task || target.row.stale || target.row.stopped ||
            target.live != run.scope || target.route != route || route.peer != run.scope.owner.peer ||
            target.transcriptDigest != digest) return null
        fun live() = instant() && current()
        if (!live()) return null
        var summary: String? = null
        val ok = guarded {
            summary = BindingInspection.read(run, target.row.request) { method, params ->
                check(method in BindingInspection.allowed && live())
                val reply = rpc(method, params, fence = ::live)
                check(live() && reply["ok"] == JsonPrimitive(true))
                reply.obj("result")
            }
        }
        return summary.takeIf { ok && live() }
    }

    fun manual(ledger: AlbpInbox, consent: LocalReview.Consent, current: () -> Boolean,
               refreshScope: () -> Boolean): StudioRun? {
        val target = consent.target
        val run = target.row.run ?: return null
        if (!consent.take(this) || !current() || target.row.kind != "RECOVERY" || target.row.stopped ||
            target.row.stale || target.route != route || target.transcriptDigest != digest || run.scope != target.live ||
            !instant() || !refreshScope() || !health()) return null
        return AlbpClient.recover(ledger, run, RecoverySource.MANUAL, route, Manual(run, current, refreshScope), current)
    }

    // Never returned to callers; parameters come only from the CAS winner's journal.
    private inner class Manual(val expected: StudioRun, val current: () -> Boolean,
                               val refreshScope: () -> Boolean) : AlbpClient.RecoveryLease {
        override val profile = AlbpSchema.PROFILE
        override val studio = route.studio
        override val lab = route.peer.instance
        override val pairing = route.pairing
        override val generation = route.peer.generation
        override val connection = this@OnlineReview.connection
        override val methods = this@OnlineReview.methods
        override fun authorizedBridge(method: String, params: JsonObject, operation: String?) = null
        override fun online() = instant() && current()
        override fun authorized(run: StudioRun, source: RecoverySource) =
            source == RecoverySource.MANUAL && run == expected && online()
        // Eligibility to ask Lab, never a synthetic connection_close receipt.
        private var bindingSeen = false
        override fun labFenceReady() = bindingSeen && online() && methods.containsAll(AlbpSchema.recoveryMethods)
        override fun publish(write: () -> Boolean) = synchronized(this@OnlineReview) {
            online() && refreshScope() && guarded {} && pin(route, digest) { online() && write() }
        }
        override fun exchangeRecovery(method: String, params: JsonObject, operation: String?, guard: () -> Boolean): JsonObject? =
            synchronized(this@OnlineReview) {
                val write = method in setOf("context.register", "context.rebind", "context.resume_binding", "context.resolve_rebind")
                if (write != (operation != null) || method !in methods || !online() || !guard()) return@synchronized null
                if (!write && method !in setOf("context.binding_status", "context.status", "grant.status", "request.status",
                        "operation.status", "receipt.get")) return@synchronized null
                if (write && (!labFenceReady() || !refreshScope())) return@synchronized null
                var reply: JsonObject? = null
                val ok = guarded {
                    reply = rpc(method, params, operation) { online() && guard() }
                }
                if (!ok || !online() || !guard() || (write && !refreshScope())) return@synchronized null
                if (method == "context.binding_status" && reply?.get("ok") == JsonPrimitive(true)) bindingSeen = true
                reply
            }
    }

    fun select(target: LocalReview.Target, checking: () -> Boolean): Selection? {
        val run = target.row.run ?: return null
        if (!instant() || target.route != route || run.scope != target.live || run.scope.owner.peer != route.peer ||
            target.transcriptDigest != digest || target.row.stale || target.row.stopped) return null
        val row = target.row
        if (run.phase !in setOf(LocalPhase.CREATED, LocalPhase.INTERRUPTED, LocalPhase.WAITING_WORKSPACE)) return null
        when (row.kind) {
            "WORKSPACE_REQUESTED" -> if (row.target != route.studio || row.pairing != route.pairing || row.request == null ||
                row.state !in setOf("PENDING", "FAILED", "UNKNOWN")) return null
            "OP" -> if (row.state != "UNKNOWN") return null
            else -> return null
        }
        return Selection(target, checking).takeIf { it.instant() }
    }

    inner class Selection internal constructor(private val target: LocalReview.Target, private val checking: () -> Boolean) : AlbpClient.VerifiedLease {
        override val profile = AlbpSchema.PROFILE
        override val studio = route.studio
        override val lab = route.peer.instance
        override val pairing = route.pairing
        override val generation = route.peer.generation
        override fun authorizedBridge(method: String, params: JsonObject, operation: String?) = null
        private val row = target.row
        private var next = when (row.kind) {
            "WORKSPACE_REQUESTED" -> "request.status" to row.request
            "OP" -> if (row.receipt == null) "operation.status" to row.key else "receipt.get" to row.receipt
            else -> null
        }
        fun matches(other: LocalReview.Target) = other == target && target.route == route &&
            target.transcriptDigest == digest && target.live == row.run?.scope && !row.stale && !row.stopped
        fun instant() = checking() && this@OnlineReview.instant() && (row.expires ?: Long.MAX_VALUE) > System.currentTimeMillis()
        fun online() = synchronized(this@OnlineReview) { instant() && guarded {} && instant() }
        fun withPair(write: () -> Boolean): Boolean {
            if (!online()) return false
            return pin(route, digest) { instant() && write() }
        }
        fun read(method: String, params: JsonObject): AlbpClient.Outcome = synchronized(this@OnlineReview) {
            val denied = AlbpClient.Outcome.Rejected("SCOPE_DENIED")
            val key = when (method) {
                "request.status" -> "request_id"
                "operation.status" -> "operation_id"
                "context.status" -> "context_id"
                "receipt.get" -> "receipt_id"
                else -> return@synchronized denied
            }
            val expected = next ?: return@synchronized denied
            val id = expected.second ?: return@synchronized denied
            if (method != expected.first || method !in methods || params != buildJsonObject { put(key, id) } ||
                !matches(target) || !instant()) return@synchronized denied
            next = null
            var outcome: AlbpClient.Outcome = AlbpClient.Outcome.Unknown
            val ok = guarded {
                if (!instant()) return@guarded
                val response = rpc(method, params)
                val body = response.obj("result")
                if (method == "request.status" && body["request_id"] == JsonPrimitive(id))
                    next = "context.status" to body.obj("requester").text("context_id")
                if (method == "operation.status" && body.text("state") == "COMMITTED" && "error_code" !in body)
                    next = "receipt.get" to body.text("receipt_id")
                outcome = AlbpClient.Outcome.Reply(response)
            }
            if (ok && instant()) outcome else AlbpClient.Outcome.Unknown
        }
    }
}

internal fun requestExplanation(scope: StudioScope, phase: LocalPhase?, link: String): String {
    val role = if (scope.principalType == "WORKER") "WORKER 仅限本人新建源码工程"
        else "CONTROLLER 可管理任务，不能代替 WORKER 新建源码工程"
    val state = when (phase) {
        null -> "未找到有效本机登记"
        LocalPhase.REGISTERING -> "登记未决，只能核对原操作"
        LocalPhase.REGISTERED -> "本机已登记，不等于获准申请"
        LocalPhase.CREATED -> "本机已创建，不作为登记凭证"
        LocalPhase.INTERRUPTED, LocalPhase.READY_TO_RESUME, LocalPhase.RECOVERING,
        LocalPhase.CHECKING, LocalPhase.BLOCKED -> "中断或恢复候选，禁止申请"
        LocalPhase.WAITING_WORKSPACE -> "等待工作区，不重复申请"
        LocalPhase.PAUSED, LocalPhase.CANCELLED -> "任务已暂停或取消，禁止申请"
    }
    return "$role。$link。$state${phase?.let { "（$it）" }.orEmpty()}。"
}

internal fun initialIdentity(run: StudioRun) = buildJsonObject {
    put("assistant_id", run.scope.owner.agent.toString())
    put("conversation_id", run.scope.owner.conversation.toString())
    run.scope.parent?.let { put("parent_conversation_id", it.toString()) }
    put("principal_type", run.scope.principalType)
    put("task_id", run.attempt.task); put("run_id", run.attempt.run)
    put("task_generation", 1); put("policy_generation", run.policyGeneration)
}

internal class InitialProof private constructor(val intent: AlbpInbox.Initial, val binding: JsonObject, val receipt: JsonObject) {
    companion object {
        fun verify(i: AlbpInbox.Initial, live: () -> Boolean, rpc: RecoveryRpc): InitialProof? {
            fun read(method: String, key: String, value: String): JsonObject? =
                if (live()) rpc(method, buildJsonObject { put(key, value) }, null, live) else null
            if (!live() || i.identity != initialIdentity(i.run)) return null
            val direct = if (i.sendOnce) rpc("context.register", i.identity, i.operation, live) ?: return null else null
            val status = read("operation.status", "operation_id", i.operation) ?: return null
            if (status.text("state") != "COMMITTED" || "error_code" in status) return null
            val rid = status.text("receipt_id")
            val receipt = read("receipt.get", "receipt_id", rid) ?: return null
            if (receipt.text("receipt_id") != rid || receipt.text("operation_id") != i.operation) return null
            val task = i.run.attempt.task
            val b = read("context.binding_status", "task_id", task) ?: return null
            val ctx = b.obj("latest")
            if (b.text("task_id") != task || b.number("latest_task_generation") != 1L ||
                b.text("state") != "EMPTY" || b.number("binding_generation") != 0L || "owner" in b ||
                "unresolved_operation_id" in b || (direct != null && direct != ctx) || receipt["context_id"] != ctx["context_id"] ||
                b.getValue("grants").jsonArray.isNotEmpty() || b.getValue("pending").jsonArray.isNotEmpty() ||
                b.getValue("unbound_attempts").jsonArray.let { it.isNotEmpty() && it != listOf(ctx) }) return null
            val detail = read("context.status", "context_id", ctx.text("context_id")) ?: return null
            if (detail["ctx"] != ctx || detail["identity"] != i.identity || detail.text("state") != "REGISTERED" ||
                detail.getValue("grant_ids").jsonArray.isNotEmpty() || detail.getValue("request_ids").jsonArray.isNotEmpty() ||
                read("context.binding_status", "task_id", task) != b || !live()) return null
            return InitialProof(i, b, receipt)
        }
    }
}
