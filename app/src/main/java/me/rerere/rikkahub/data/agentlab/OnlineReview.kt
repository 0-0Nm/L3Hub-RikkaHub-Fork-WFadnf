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

    // These messages never pass through generic bridge exchange. Each RPC binds the live E2 connection.
    private fun firstRpc(method: String, params: JsonObject, live: () -> Boolean): JsonObject = synchronized(this) {
        check(live() && instant())
        attest()
        val reply = rpc(method, params, fence = live)
        check(live() && instant() && reply["ok"] == JsonPrimitive(true))
        reply.obj("result")
    }

    private fun requestStream(live: () -> Boolean): Boolean {
        val paged = "bridge.health_page" in methods
        var cursor: String? = null
        val seen = mutableSetOf<String>()
        var last = ""
        var readyStream = false
        do {
            val page = if (paged) firstRpc("bridge.health_page", buildJsonObject {
                put("limit", 32); cursor?.let { put("cursor", it) }
            }, live) else firstRpc("bridge.health", buildJsonObject {}, live)
            if (page.text("state") != "READY") return false
            for (item in page.getValue("streams").jsonArray) {
                val row = item.jsonObject
                val id = row.text("stream_id")
                if (paged && id <= last) return false
                last = id
                if (row.text("state") == "OPEN" && JsonPrimitive("workspace.requested") in row.getValue("event_types").jsonArray &&
                    row.number("high_water") < AlbpSchema.LAST_SEQUENCE) readyStream = true
            }
            cursor = page["next_cursor"]?.jsonPrimitive?.content
            if (cursor != null && (!seen.add(cursor) || seen.size > 64)) return false
        } while (cursor != null)
        return readyStream
    }

    private fun emptyNow(slot: AlbpInbox.Slot, live: () -> Boolean): Boolean {
        val run = slot.run
        if (slot.connection != connection || run.phase != LocalPhase.REGISTERED || run.scope.principalType != "WORKER") return false
        val c = firstRpc("context.status", buildJsonObject { put("context_id", slot.ctx.text("context_id")) }, live)
        val b = firstRpc("context.binding_status", buildJsonObject { put("task_id", run.attempt.task) }, live)
        return c["identity"] == registeredIdentity(run) && c["ctx"] == slot.ctx && c.text("state") == "REGISTERED" &&
            c.getValue("request_ids").jsonArray.isEmpty() && c.getValue("grant_ids").jsonArray.isEmpty() &&
            emptyWorkspace(b, slot.ctx, run.attempt.task, run.taskGeneration)
    }

    fun offer(db: AlbpInbox, input: WorkspaceInput, current: () -> Boolean): WorkspaceOffer? {
        val run = input.run
        if (run.scope.principalType != "WORKER" || input.route != route || input.hash != digest ||
            !current() || !instant() || !health()) return null
        val slot = db.firstSlotFor(run) ?: return null
        fun live() = current() && instant() && db.firstSlotFor(run) == slot
        if (slot.operation != null) return WorkspaceOffer(this, input, slot, emptySet())
        if (!methods.containsAll(setOf("call.issue", "operation.status", "receipt.get", "request.status",
                "context.status", "context.binding_status", "bridge.capabilities")) || !emptyNow(slot, ::live)) return null
        val caps = firstRpc("bridge.capabilities", buildJsonObject {}, ::live)
        val options = AlbpMcp.requestScope(input.policy, caps)
        if (options.isEmpty() || !requestStream(::live) || !live()) return null
        return WorkspaceOffer(this, input, slot, options)
    }

    fun submitFirst(db: AlbpInbox, offer: WorkspaceOffer, request: AlbpMcp.Action.Request?,
                    current: () -> Boolean, refresh: () -> Boolean): Boolean {
        val input = offer.input
        val slot = offer.slot
        val expected = slot.run
        fun active() = current() && instant()
        if (offer.session !== this || input.route != route || input.hash != digest || expected != input.run ||
            !active() || !refresh() || !health() || db.firstSlotFor(expected) != slot) return false
        var pending = slot
        if (request != null) {
            if (slot.operation != null || !offer.options.containsAll(request.requested) || request.requested.isEmpty() ||
                !AlbpMcp.validInput(request.reason, request.duration)) return false
            val permit = object : AlbpMcp.FirstLease {
                override val profile = AlbpSchema.PROFILE
                override val studio = route.studio
                override val lab = route.peer.instance
                override val pairing = route.pairing
                override val generation = route.peer.generation
                override fun authorizedBridge(method: String, params: JsonObject, operation: String?) = null
                override fun local(run: StudioRun, ctx: JsonObject) = input.policy
                override fun online(run: StudioRun, route: PairRoute, ctx: JsonObject) =
                    active() && run == expected && route == input.route && ctx == slot.ctx
                override fun permits(run: StudioRun, ctx: JsonObject, action: AlbpMcp.Action, grant: JsonObject?) =
                    action === request && grant == null
                override fun request(run: StudioRun, ref: UUID): String? = null
                override fun current(run: StudioRun, claim: AlbpInbox.Operation?) =
                    active() && pending.operation == claim && db.firstSlotFor(run) == pending
                override fun take(run: StudioRun, revision: AlbpInbox.Revision): AlbpInbox.Operation? {
                    if (run != expected || revision.ref != request.ref || !active() || !refresh()) return null
                    var op: AlbpInbox.Operation? = null
                    if (!pin(input.route, input.hash) {
                            if (active()) op = db.claimFirst(slot, revision)
                            op != null
                        }) return null
                    pending = slot.copy(operation = op)
                    return op
                }
                override fun checked(method: String, params: JsonObject, live: () -> Boolean): JsonObject {
                    check(method in setOf("bridge.capabilities", "context.status", "call.issue"))
                    if (method == "call.issue") {
                        val tool = params.text("tool")
                        check(params["ctx"] == slot.ctx && tool in setOf("initialize", "notifications/initialized", "tools/list", "workspace_request"))
                        check(if (tool == "workspace_request") params.text("business_operation_id") == pending.operation?.id
                            else pending.operation == null)
                        check(refresh() && requestStream(live) && emptyNow(slot, live) && live())
                    }
                    return firstRpc(method, params, live)
                }
            }
            val response = AlbpMcp.first(expected, input.route, permit, slot.ctx, request)
            if (response.status == AlbpMcp.Status.ACCEPTED && response.result?.text("state") != "PENDING") return false
        }
        // Reopening an uncertain operation can reach only these Binder reads, never a ticket or POST.
        if (pending.operation == null || !active() || !refresh()) return false
        fun live() = active() && db.firstSlotFor(expected) == pending
        val proof = PendingWorkspace.verify(pending, input.route) { method, key, id ->
            firstRpc(method, buildJsonObject { put(key, id) }, ::live)
        } ?: return false
        return live() && refresh() && pin(input.route, input.hash) { db.parkFirst(pending, proof, ::active) }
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
        if (!consent.take(this) || !current() || target.row.kind != "RECOVERY" || target.row.key != run.attempt.task || target.row.stopped ||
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
                    next = "context.status" to (body["effective_beneficiary"] ?: body.getValue("requester")).jsonObject.text("context_id")
                if (method == "operation.status" && body.text("state") == "COMMITTED" && "error_code" !in body)
                    next = "receipt.get" to body.text("receipt_id")
                outcome = AlbpClient.Outcome.Reply(response)
            }
            if (ok && instant()) outcome else AlbpClient.Outcome.Unknown
        }
    }
}

internal data class WorkspaceInput(val run: StudioRun, val route: PairRoute, val hash: String, val policy: AlbpMcp.Local)
internal class WorkspaceOffer(val session: OnlineReview, val input: WorkspaceInput, val slot: AlbpInbox.Slot, val options: Set<String>)

internal fun emptyWorkspace(b: JsonObject, ctx: JsonObject, task: String, generation: Long) =
    generation > 0 && b.text("task_id") == task && b["latest"] == ctx && b.number("latest_task_generation") == generation &&
        b.text("state") == "EMPTY" && b.number("binding_generation") == 0L && "owner" !in b &&
        "unresolved_operation_id" !in b && listOf("grants", "pending", "unbound_attempts").all { b.getValue(it).jsonArray.isEmpty() }

internal fun registeredIdentity(run: StudioRun) = buildJsonObject {
    put("assistant_id", run.scope.owner.agent.toString()); put("conversation_id", run.scope.owner.conversation.toString())
    run.scope.parent?.let { put("parent_conversation_id", it.toString()) }
    put("task_id", run.attempt.task); put("run_id", run.attempt.run); put("principal_type", run.scope.principalType)
    put("task_generation", run.taskGeneration); put("policy_generation", run.policyGeneration)
}

internal fun originalDigest(run: StudioRun, ctx: JsonObject, route: PairRoute, r: JsonObject): String {
    val intent = r.obj("intent")
    val ordered = buildJsonObject {
        for (key in listOf("workspace_type", "reason", "duration_ms", "allow_rebind", "requested_operations", "requested_capabilities"))
            put(key, intent.getValue(key))
    }
    val semantic = buildJsonArray {
        add(route.studio); add(route.peer.instance); add(route.pairing); add(route.peer.generation)
        add(registeredIdentity(run)); add(ctx); add("workspace_request"); add(buildJsonObject { put("intent", ordered) })
    }
    require(intent == ordered)
    return PairProof.digest(semantic.toString())
}

internal class PendingWorkspace private constructor(val slot: AlbpInbox.Slot, val binding: JsonObject,
                                                    val receipt: String, val until: Long) {
    companion object {
        fun verify(slot: AlbpInbox.Slot, route: PairRoute, read: (String, String, String) -> JsonObject): PendingWorkspace? {
            val op = slot.operation ?: return null
            val id = op.request ?: return null
            val run = slot.run
            val ctx = slot.ctx
            val status = read("operation.status", "operation_id", op.id)
            if (status.text("state") != "COMMITTED" || "error_code" in status) return null
            val rid = status.text("receipt_id")
            val rc = read("receipt.get", "receipt_id", rid)
            if (rc.text("receipt_id") != rid || rc.text("operation_id") != op.id || rc["request_id"] != JsonPrimitive(id) ||
                ("context_id" in rc && rc["context_id"] != ctx["context_id"])) return null
            val r = read("request.status", "request_id", id)
            if (r.text("request_id") != id || r.number("request_version") != 1L || r.text("state") != "PENDING" ||
                r["requester"] != ctx || r["beneficiary"] != ctx || (r["effective_beneficiary"] ?: ctx) != ctx ||
                listOf("grant_id", "decision_id", "project_id", "workspace_id").any { it in r }) return null
            if (originalDigest(run, ctx, route, r) != op.revision.digest) return null
            fun binding() = read("context.binding_status", "task_id", run.attempt.task)
            val b = binding()
            val row = buildJsonObject { put("request_id", id); put("request_version", 1) }
            if (b.text("task_id") != run.attempt.task || b.number("latest_task_generation") != run.taskGeneration ||
                b["owner"] != ctx || b["latest"] != ctx || b.number("binding_generation") != 1L || b.text("state") != "BOUND" ||
                "unresolved_operation_id" in b || b.getValue("pending").jsonArray.singleOrNull() != row ||
                listOf("grants", "unbound_attempts").any { b.getValue(it).jsonArray.isNotEmpty() }) return null
            val c = read("context.status", "context_id", ctx.text("context_id"))
            if (c["ctx"] != ctx || c["identity"] != registeredIdentity(run) || c.text("state") != "REGISTERED" ||
                c.getValue("grant_ids").jsonArray.isNotEmpty() || c.getValue("request_ids").jsonArray.singleOrNull() != JsonPrimitive(id) ||
                r.number("expires_at") <= System.currentTimeMillis() || binding() != b) return null
            return PendingWorkspace(slot, b, rid, r.number("expires_at"))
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
