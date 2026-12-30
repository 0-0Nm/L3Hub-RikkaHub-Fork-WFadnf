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
        if (a.open()) mutable.value = View(true, "默认只读 · 约 10 秒检查活性，失联即关闭；恢复与用户审批各需单独确认")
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
        val options = AlbpMcp.requestScope(input.policy, caps).filterTo(mutableSetOf()) {
            it !in setOf("lab_checkpoint", "lab_submit") ||
                "snapshot.status" in methods && (it != "lab_submit" || "delivery.status" in methods)
        }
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

    // Session-local handshake evidence only. Never cache a directory or grants.
    private val listedContexts = mutableSetOf<JsonObject>()
    private val listing = AtomicBoolean()

    // No generic write lease: the only write is assembled here from a user-confirmed snapshot.
    fun reviewWorkspace(db: AlbpInbox, target: LocalReview.Target, choice: LocalReview.UserChoice?,
                        live: () -> Boolean, refresh: () -> Boolean,
                        catalogOnly: Boolean = false, source: SourceGesture? = null,
                        editReceipt: JsonObject? = null, publish: (CatalogSnapshot) -> Unit): Pair<String, ApprovalOffer?> {
        if (editReceipt != null) check(catalogOnly && source == null)
        val stamp = if (source == null) AlbpInbox.catalogEpoch.incrementAndGet() else {
            check(catalogOnly && source.snapshot.session === this && source.snapshot.valid())
            source.snapshot.consumeStamp()
        }
        val run = requireNotNull(target.row.run)
        val policy = requireNotNull(target.policy)
        val proof = db.approval(run, route)
        val epoch = AlbpInbox.stopEpoch.get()
        fun current() = instant() && live() && epoch == AlbpInbox.stopEpoch.get() && AlbpInbox.stopping.get() == 0
        check(target.row.kind == "RECOVERY" && !target.row.stopped && !target.row.stale && target.row.key == run.attempt.task &&
            target.route == route && target.transcriptDigest == digest && target.live == run.scope &&
            run.scope.pairingDigest == digest && policy.epoch == run.policyGeneration && (proof.decision != null || proof.chain.last().connection == connection) &&
            current() && refresh() && health())
        fun read(method: String, key: String, id: String) = firstRpc(method, buildJsonObject { put(key, id) }, ::current)
        fun binding() = read("context.binding_status", "task_id", run.attempt.task)
        fun receipt(op: AlbpInbox.Operation): String {
            val status = read("operation.status", "operation_id", op.id)
            check(status.text("state") == "COMMITTED" && "error_code" !in status)
            val id = status.text("receipt_id")
            check(op.receipt == null || op.receipt == id)
            val rc = read("receipt.get", "receipt_id", id)
            check(rc.text("operation_id") == op.id && rc.text("receipt_id") == id)
            if (op.request != null) check(rc.text("request_id") == op.request)
            if (op.decision != null) check(rc.text("decision_id") == op.decision)
            if (op == proof.source && "context_id" in rc) check(rc["context_id"] == proof.chain.first().ctx["context_id"])
            return id
        }
        val prior = proof.decision
        if (catalogOnly) check(prior != null && choice == null)
        val rid = prior?.let {
            check(choice == null)
            val verified = receipt(it)
            check(current() && refresh())
            db.acknowledgeApproval(proof, verified)
            verified
        }
        receipt(proof.source)
        proof.moves.forEach { receipt(it.op) }
        val id = requireNotNull(proof.source.request)
        fun request() = read("request.status", "request_id", id)
        val record = request()
        proof.verifyRequest(record)
        val b = binding()
        val ctx = proof.chain.last().ctx
        fun context(c: JsonObject) = read("context.status", "context_id", c.text("context_id"))
        val detail = context(ctx)
        check(detail["ctx"] == ctx && detail["identity"] == registeredIdentity(run))
        proof.chain.dropLast(1).forEachIndexed { index, old ->
            val stale = context(old.ctx)
            check(stale["ctx"] == advanced(old.ctx) && stale["identity"] == registeredIdentity(run.copy(
                attempt = Attempt(run.attempt.task, old.id), taskGeneration = index + 1L)) &&
                stale.text("state") == "INVALIDATED" && stale.emptyIds("grant_ids", "request_ids"))
        }
        val caps = firstRpc("bridge.capabilities", buildJsonObject {}, ::current)
        val intent = record.obj("intent")
        val ops = intent.getValue("requested_operations").jsonArray
        val resources = intent.getValue("requested_capabilities").jsonArray
        val options = AlbpMcp.requestScope(policy, caps)
        if (prior == null) check(ops.isNotEmpty() && ops.distinct().size == ops.size && resources.distinct().size == resources.size &&
            ops.all { it.jsonPrimitive.content in options } && resources.all { it.jsonPrimitive.content in policy.capabilities } &&
            caps.getValue("tools").jsonArray.containsAll(ops) && caps.getValue("capabilities").jsonArray.containsAll(resources))
        if (prior != null) {
            val args = requireNotNull(proof.params)
            check(record["decision_id"] == args["decision_id"])
            val state = record.text("state")
            val message = if (state == "READY") {
                val grant = read("grant.status", "grant_id", record.text("grant_id"))
                val generation = verifiedProject(record, args, ctx, b, grant, System.currentTimeMillis())
                val committed = proof.copy(decision = prior.copy(phase = AlbpInbox.Phase.COMMITTED, receipt = rid))
                val until = grant.number("valid_until")
                val projectId = record.text("project_id")
                val rows = b.getValue("grants").jsonArray.map { it.jsonObject }
                val ids = rows.map { it.getValue("grant_id") }
                val activeIds = detail.getValue("grant_ids").jsonArray
                check(proof.chain.last().connection == connection && b.text("task_id") == run.attempt.task &&
                    b.number("latest_task_generation") == run.taskGeneration &&
                    b.number("binding_generation") > proof.binding.number("binding_generation") &&
                    detail.text("state") == "BOUND" && detail.emptyIds("request_ids") && ids.distinct() == ids &&
                    activeIds.size == ids.size && activeIds.toSet() == ids.toSet() &&
                    listOf("project.status", "grant.status", "context.status", "call.issue").all {
                        it in methods && JsonPrimitive(it) in caps.getValue("methods").jsonArray })
                fun projectStatus() = read("project.status", "project_id", projectId)
                val project = projectStatus()
                check(project["workspace_id"] == record["workspace_id"] && project.text("project_id") == projectId &&
                    rows.single { it["grant_id"] == grant["grant_id"] }["expected_revision"] == project["revision"])
                fun active() = current() && stamp == AlbpInbox.catalogEpoch.get() && System.currentTimeMillis() < until
                fun confirmed() = active() && refresh() && db.approval(run, route) == committed &&
                    binding() == b && request() == record && context(ctx) == detail && projectStatus() == project &&
                    read("grant.status", "grant_id", grant.text("grant_id")) == grant && active()
                val version = project.number("revision")
                val blocked = AlbpMcp.manual.mapNotNull { name ->
                    val cap = AlbpMcp.proposalCapabilities(setOf(name)).getValue(name)
                    val reason = when {
                        !AlbpMcp.negotiated(name, caps) || name in setOf("lab_checkpoint", "lab_submit") && "snapshot.status" !in methods ||
                            name == "lab_submit" && "delivery.status" !in methods -> "工具或核验能力未协商"
                        !policy.allows(name) || cap !in policy.capabilities -> "本机策略限制"
                        JsonPrimitive(name) !in ops || JsonPrimitive(cap) !in resources -> "原申请未包含，不扩权"
                        JsonPrimitive(name) !in grant.getValue("allowed_operations").jsonArray -> "当前工程未授权"
                        project.text("state") != "ACTIVE" || "pause_fence" in project -> "工程非活动或已暂停"
                        else -> return@mapNotNull null
                    }
                    name to reason
                }.toMap()
                val pin = SourcePin(run, policy, ctx, grant, project, b,
                    JsonPrimitive("source.read") in resources && JsonPrimitive("lab_list") in ops,
                    JsonPrimitive("source.read") in resources && JsonPrimitive("lab_read") in ops)
                if (source != null) check(source.snapshot.pin == pin && source.tool in source.snapshot.scope)
                fun settle(op: AlbpInbox.Operation, direct: JsonObject? = null): JsonObject {
                    val checkpoint = op.revision.change == AlbpInbox.Change.CHECKPOINT
                    val submit = op.revision.change == AlbpInbox.Change.SUBMIT
                    if (checkpoint || submit) {
                        val tool = if (submit) "lab_submit" else "lab_checkpoint"
                        check(tool !in blocked)
                        val semantic = buildJsonArray {
                            add(route.studio); add(route.peer.instance); add(route.pairing); add(route.peer.generation)
                            add(registeredIdentity(run)); add(ctx); add(tool); add(grant.text("grant_id"))
                            add(projectId); add(generation); add(if (submit) AlbpMcp.submitArgs(version) else AlbpMcp.checkpointArgs(version))
                        }
                        check(PairProof.digest(semantic.toString()) == op.revision.digest)
                    }
                    val status = read("operation.status", "operation_id", op.id)
                    check(status.text("state") == "COMMITTED" && "error_code" !in status && active())
                    val receiptId = status.text("receipt_id")
                    if (submit && direct != null) check(direct.text("receipt_id") == receiptId)
                    db.noteSource(committed, op, receiptId, false)
                    val rc = read("receipt.get", "receipt_id", receiptId)
                    check(rc.text("operation_id") == op.id && rc.text("receipt_id") == receiptId &&
                        rc.text("project_id") == projectId && rc.text("request_id") == id &&
                        rc.number("revision") == version && rc["revision_id"] == project["revision_id"] && confirmed())
                    if (checkpoint || submit) {
                        val delivery = if (submit) {
                            val d = read("delivery.status", "delivery_id", rc.text("delivery_id"))
                            check(AlbpMcp.deliveryMatches(d, projectId, version, project.text("revision_id")) &&
                                d["delivery_id"] == rc["delivery_id"] && d["receipt_id"] == rc["receipt_id"] &&
                                (direct == null || direct == d) && "review_id" !in rc &&
                                ("decision_id" !in rc || rc["decision_id"] == record["decision_id"]))
                            d
                        } else null
                        val snap = read("snapshot.status", "snapshot_id", rc.text("snapshot_id"))
                        check((if (delivery != null) snap == delivery.obj("snapshot") else direct == null || snap == direct) &&
                            listOf("snapshot_id", "revision", "revision_id", "project_id").all {
                            snap[it] == rc[it] } && ("grant_id" !in rc || rc["grant_id"] == grant["grant_id"]) &&
                            ("context_id" !in rc || rc["context_id"] == ctx["context_id"]) && (submit || "delivery_id" !in rc) && confirmed())
                    }
                    if (editReceipt != null) check(rc == editReceipt)
                    db.noteSource(committed, op.copy(receipt = receiptId), receiptId, true)
                    return rc
                }
                fun submitted(rc: JsonObject) = "交付 ${rc.text("delivery_id")} · v$version · 快照 ${rc.text("snapshot_id")}\n" +
                    "回执 ${rc.text("receipt_id")} 已核实。提交不等于验收，未永久冻结。"
                if (catalogOnly && source == null) {
                    val unknown = db.operations(run).filter { it.revision.change in setOf(AlbpInbox.Change.WRITE, AlbpInbox.Change.EDIT, AlbpInbox.Change.CHECKPOINT, AlbpInbox.Change.SUBMIT) && it.phase == AlbpInbox.Phase.UNKNOWN }
                    if (unknown.isNotEmpty()) {
                        check(confirmed())
                        val original = unknown.single()
                        if (editReceipt != null) check(original.id == editReceipt.text("operation_id") &&
                            original.revision.change == AlbpInbox.Change.EDIT && editReceipt.number("revision") == version)
                        val settled = settle(original)
                        if (original.revision.change == AlbpInbox.Change.SUBMIT) return submitted(settled) to null
                        if (original.revision.change == AlbpInbox.Change.CHECKPOINT)
                            return "原快照 ${settled.text("snapshot_id")} · v$version 回执已核实，未冻结。" to null
                        if (editReceipt == null) return "原操作回执与当前版本一致，未比对正文。请重新核对 READY 后读取，勿重发。" to null
                    } else check(editReceipt == null)
                }
                check(listing.compareAndSet(false, true))
                val names = try {
                    check(confirmed())
                    // The committed original MCP request proves its handshake, not that of a move target.
                    val initialized = proof.moves.isEmpty() || ctx in listedContexts
                    AlbpMcp.relist(run, route, ctx, policy, initialized, ::active, { method, params, valid ->
                        if (method == "call.issue") check(confirmed() && valid())
                        firstRpc(method, params, valid).also { value ->
                            if (method == "bridge.capabilities") check(value == caps)
                            if (method == "context.status") check(value == detail)
                        }
                    }).also { check(confirmed()); listedContexts.add(ctx) }
                } finally { listing.set(false) }
                val scope = AlbpMcp.projectScope(policy, caps, grant, project, ctx, names, System.currentTimeMillis())
                check(active() && refresh() && db.approval(run, route) == committed && active())
                val safe = scope - blocked.keys
                val reasons = (AlbpMcp.manual - safe).joinToString("\n") { "$it：${blocked[it] ?: "当前动态目录未开放"}" }
                if (source != null) {
                    if (source.tool == "lab_edit") check("lab_read" in safe &&
                        JsonPrimitive("source.edit") in resources && JsonPrimitive("source.read") in resources)
                    check(source.tool in safe && confirmed() && db.sourceCurrent(committed, null))
                    val action = source.action(projectId, grant.text("grant_id"), generation, version)
                    var claim: AlbpInbox.Operation? = null
                    val journal = object : AlbpMcp.Journal {
                        override fun request(run: StudioRun, ref: UUID): String? = null
                        override fun current(run: StudioRun, claim: AlbpInbox.Operation?) = active() && db.sourceCurrent(committed, claim)
                        override fun take(run: StudioRun, revision: AlbpInbox.Revision): AlbpInbox.Operation {
                            check((action is AlbpMcp.Action.Write || action is AlbpMcp.Action.Edit ||
                                action is AlbpMcp.Action.Checkpoint || action is AlbpMcp.Action.Submit) && confirmed())
                            return db.claimSource(committed, revision).also { claim = it }
                        }
                    }
                    var page: String? = null
                    check(listing.compareAndSet(false, true))
                    val reply = try {
                        AlbpMcp.sourceCall(run, route, ctx, policy, grant, project, action, journal, ::active,
                            { method, params, valid ->
                                if (method == "call.issue") check(confirmed() && valid())
                                firstRpc(method, params, valid).also { value ->
                                    when (method) {
                                        "bridge.capabilities" -> check(value == caps)
                                        "context.status" -> check(value == detail)
                                        "grant.status" -> check(value == grant)
                                        "call.issue" -> check(confirmed() && valid())
                                        else -> error("Unexpected source method")
                                    }
                                }
                            }, preview = source.preview) { page = it }
                    } finally { listing.set(false) }
                    if (claim != null && action is AlbpMcp.Action.Submit) {
                        if (reply.status != AlbpMcp.Status.ACCEPTED || !confirmed())
                            return "交付未知，仅核对 READY 查原回执，禁止重发。" to null
                        return submitted(settle(requireNotNull(claim), requireNotNull(reply.result))) to null
                    }
                    if (claim != null && action is AlbpMcp.Action.Checkpoint) {
                        if (reply.status != AlbpMcp.Status.ACCEPTED || !confirmed())
                            return "快照结果未知，仅核对 READY 查原回执，勿重发。" to null
                        val rc = settle(requireNotNull(claim), requireNotNull(reply.result))
                        return "快照 ${rc.text("snapshot_id")} · v$version 回执已核实，未永久冻结。" to null
                    }
                    if (claim != null && action is AlbpMcp.Action.Edit) {
                        if (reply.status != AlbpMcp.Status.ACCEPTED || !active())
                            return "编辑结果未核实；仅核对原操作，禁止重发。" to null
                        val op = requireNotNull(claim)
                        val rc = requireNotNull(reply.result)
                        val preview = requireNotNull(source.preview)
                        // Rebuild READY and independently settle the exact original operation before a fresh read ticket.
                        var refreshed: CatalogSnapshot? = null
                        reviewWorkspace(db, target, null, ::current, refresh, catalogOnly = true, editReceipt = rc) { refreshed = it }
                        val fresh = requireNotNull(refreshed)
                        check(fresh.valid() && fresh.version == version + 1 && fresh.projectId == projectId &&
                            fresh.pin.run == run && fresh.pin.policy == policy && fresh.pin.ctx == ctx && fresh.pin.grant == grant &&
                            fresh.pin.project["workspace_id"] == project["workspace_id"] &&
                            fresh.pin.project["revision_id"] != project["revision_id"] &&
                            fresh.pin.binding["binding_generation"] == b["binding_generation"] &&
                            fresh.scope.containsAll(setOf("lab_read", "lab_edit")) &&
                            rc.number("revision") == fresh.version && rc["revision_id"] == fresh.pin.project["revision_id"] &&
                            db.operations(run).contains(op.copy(phase = AlbpInbox.Phase.COMMITTED, receipt = rc.text("receipt_id"))))
                        var readback: CatalogSnapshot? = null
                        reviewWorkspace(db, target, null, ::current, refresh, catalogOnly = true,
                            source = SourceGesture(fresh, "lab_read", action.filename)) { readback = it }
                        val result = requireNotNull(readback)
                        check(result.valid() && result.pin == fresh.pin && "lab_edit" in result.scope)
                        return (if (preview.verified(result.version, requireNotNull(result.page)))
                            "编辑回执已核实，v${result.version} 读回与预览逐字一致"
                            else "编辑回执已核实，但读回不一致或不完整；请人工核对，勿重发。") to null
                    }
                    if (claim != null) {
                        // Version changed or response lost: never reuse the old authority or repeat the write.
                        return "新建已登记，点核对 READY 查原操作和回执；未核实前请勿重建。" to null
                    }
                    if (reply.status != AlbpMcp.Status.ACCEPTED) return "操作失败或授权已变，未取得可信结果。" to null
                    check(confirmed() && db.sourceCurrent(committed, null))
                    val value = requireNotNull(reply.result)
                    val files = value["files"]?.jsonArray?.map { it.jsonPrimitive.content }
                    if (files != null) check(files.distinct() == files && files.all { AlbpMcp.pathAllowed(it) })
                    val label = files?.joinToString("\n")?.ifEmpty { "（空目录）" } ?: requireNotNull(page)
                    val next = value["nextOffset"]?.jsonPrimitive?.long
                    if (source.localSlice) {
                        LocalSlice.verify(requireNotNull(source.snapshot.page), source.filename, label, next)
                        check(files == null && confirmed())
                    }
                    publish(CatalogSnapshot(this, stamp, epoch, until, "PROJECT $projectId · v$version", pin,
                        if (source.localSlice) setOf("lab_read") else safe,
                        RestrictedPage(label, source.filename, source.offset, next, files, source.localSlice, source.tool) {
                            confirmed() && db.sourceCurrent(committed, null)
                        }))
                    return "仅本页可见" to null
                }
                publish(CatalogSnapshot(this, stamp, epoch, until,
                    "PROJECT $projectId · ${project.text("state")} · v${project.number("revision")}\n" +
                    "授权第 $generation 代 · 工程范围：${safe.sorted().joinToString().ifEmpty { "无" }}\n$reasons\n" +
                    "仅本次核实快照，不是执行许可；未调用工程工具或模型。", pin, safe))
                return "已核对审批回执 · READY" to null
            } else {
                check(state in setOf("REJECTED", "CANCELLED", "PROVISIONING_FAILED", "APPROVED", "PROVISIONING", "EXPIRED"))
                "已核对审批回执 · $state · 未确认工程授权，不重发"
            }
            check(binding() == b && request() == record && current() && refresh() &&
                db.approval(run, route) == proof.copy(decision = prior.copy(phase = AlbpInbox.Phase.COMMITTED, receipt = rid)))
            return message to null
        }
        check(record.text("state") == "PENDING" && b == proof.binding && detail.text("state") == "REGISTERED" &&
            detail.emptyIds("grant_ids") && detail.getValue("request_ids").jsonArray.singleOrNull() == JsonPrimitive(id) &&
            listOf("grant_id", "decision_id", "workspace_id", "project_id").none { it in record } &&
            listOf("approval.decide", "grant.status").all { it in methods && JsonPrimitive(it) in caps.getValue("methods").jsonArray } &&
            binding() == b && request() == record && db.approvalCurrent(proof) && current() && refresh())
        if (choice == null) return "请核实原申请和当前归属，尚未提交" to ApprovalOffer(this, proof, record, epoch)
        val offer = choice.offer
        check(offer.session === this && offer.proof == proof && offer.record == record && offer.valid())
        val args = userDecision(record, choice.approve, choice.migrate, offer.until, System.currentTimeMillis())
        var claimed: AlbpInbox.Operation? = null
        check(pin(route, digest) {
            check(current() && offer.valid())
            claimed = db.claimApproval(proof, args)
            true
        })
        val op = requireNotNull(claimed)
        val sent = proof.copy(decision = op, params = args)
        fun fence() = current() && offer.valid() && db.approvalCurrent(sent) &&
            (!choice.approve || offer.until - System.currentTimeMillis() in 1..intent.number("duration_ms"))
        check(refresh() && binding() == b && request() == record && fence())
        val response = synchronized(this) {
            attest()
            rpc("approval.decide", args, op.id, ::fence)
        }
        check(response["ok"] == JsonPrimitive(true) && current())
        val result = response.obj("result")
        check(result["decision_id"] == args["decision_id"] && (record - "state").all { (k,v) -> result[k] == v })
        // A successful transport reply alone never establishes readiness.
        check(db.approval(run, route) == sent)
        return reviewWorkspace(db, target, null, live, refresh, publish = publish)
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


internal data class ApprovalContext(val id: String, val ctx: JsonObject, val connection: String)
internal data class ApprovalMove(val op: AlbpInbox.Operation, val params: JsonObject, val before: JsonObject,
                                 val after: JsonObject, val connection: String)
private fun JsonObject.emptyIds(vararg keys: String) = keys.all { getValue(it).jsonArray.isEmpty() }
private fun advanced(ctx: JsonObject) = JsonObject(ctx + ("context_generation" to JsonPrimitive(ctx.number("context_generation") + 1)))

internal data class ApprovalProof(val run: StudioRun, val route: PairRoute, val source: AlbpInbox.Operation,
                                  val chain: List<ApprovalContext>, val moves: List<ApprovalMove>, val expiry: Long,
                                  val binding: JsonObject, val decision: AlbpInbox.Operation?, val params: JsonObject?) {
    fun verifyPath() {
        val pending = buildJsonArray { addJsonObject { put("request_id", requireNotNull(source.request)); put("request_version", 1) } }
        var index = 0
        var generation = 1L
        fun bound(b: JsonObject) {
            check(b.text("task_id") == run.attempt.task && b.text("state") == "BOUND" && b["pending"] == pending &&
                b["owner"] == chain[index].ctx && b["latest"] == b["owner"] && b.number("latest_task_generation") == index + 1L &&
                b.number("binding_generation") == generation && b.emptyIds("grants", "unbound_attempts") && "unresolved_operation_id" !in b)
        }
        for (move in moves) {
            val p = move.params
            val before = move.before
            val gap = p["intermediate"]?.jsonArray.orEmpty()
            val next = p.obj("next")
            check(p["previous"] == chain[index].ctx && p["pending"] == pending && p.emptyIds("grants") &&
                before["owner"] == p["previous"] && before["latest"] == next && before["pending"] == pending &&
                before.text("task_id") == run.attempt.task && before.number("binding_generation") == generation &&
                before.emptyIds("grants") && before.getValue("unbound_attempts").jsonArray.toList() == gap + listOf(next) &&
                gap == chain.drop(index + 1).take(gap.size).map { it.ctx })
            if (gap.isEmpty()) check(move.op.revision.change == AlbpInbox.Change.REBIND && "intermediate" !in p)
            else check(move.op.revision.change == AlbpInbox.Change.RESUME_BINDING && p.text("task_id") == run.attempt.task &&
                p.number("expected_binding_generation") == generation && "claim_id" in p)
            index += gap.size + 1
            generation++
            check(before.number("latest_task_generation") == index + 1L && advanced(next) == chain[index].ctx &&
                chain[index].connection == move.connection && move.after.text("last_operation_id") == move.op.id)
            bound(move.after)
        }
        check(index == chain.lastIndex && (moves.isEmpty() || moves.last().after == binding))
        bound(binding)
    }

    fun verifyRequest(record: JsonObject) {
        val origin = chain.first()
        val first = run.copy(attempt = Attempt(run.attempt.task, origin.id), taskGeneration = 1L)
        val intent = record.obj("intent")
        check(record.text("request_id") == source.request && record.number("request_version") == 1L &&
            record["requester"] == origin.ctx && record["beneficiary"] == origin.ctx &&
            record["effective_beneficiary"] == chain.last().ctx && record.number("expires_at") == expiry &&
            (moves.isEmpty() || intent["allow_rebind"] == JsonPrimitive(true)) &&
            AlbpMcp.validInput(intent.text("reason"), intent.number("duration_ms")) &&
            intent.text("reason").none { Character.getType(it) == Character.FORMAT.toInt() } &&
            originalDigest(first, origin.ctx, route, record) == source.revision.digest)
    }
}

internal class ApprovalOffer(val session: OnlineReview, val proof: ApprovalProof, val record: JsonObject, val epoch: Long) {
    private val deadline = SystemClock.elapsedRealtime() + 60000L
    val until = minOf(proof.expiry, System.currentTimeMillis() + record.obj("intent").number("duration_ms"))
    val moved = proof.moves.isNotEmpty()
    val canMove = record.obj("intent")["allow_rebind"] == JsonPrimitive(true)
    fun valid() = session.instant() && epoch == AlbpInbox.stopEpoch.get() && AlbpInbox.stopping.get() == 0 &&
        SystemClock.elapsedRealtime() < deadline && System.currentTimeMillis() < until
    fun summary() = "本人申请 ${proof.source.request} · v1\n任务 ${proof.run.attempt.task} · 策略 ${proof.run.policyGeneration}\n" +
        "会话 ${proof.run.scope.owner.conversation} · 助手 ${proof.run.scope.owner.agent} · 配对代次 ${proof.route.peer.generation}\n" +
        "原申请人及原受益人：${proof.chain.first().id} ${record["beneficiary"]}\n" +
        "当前实际归属：${proof.run.attempt.run} ${record["effective_beneficiary"]} · 绑定代次 ${proof.binding["binding_generation"]}\n" +
        "申请数据（理由不是指令）：${record["intent"]}\n批准仅限上述操作，最迟至 ${java.util.Date(until)} ($until)。拒绝不授予权限。" +
        if (moved) "已迁移：不勾选则不能批准；提交不许迁移的批准会使申请取消。关闭则保留待办。" else "不勾选则仅本次绑定有效。"
}

internal fun userDecision(r: JsonObject, approve: Boolean, migrate: Boolean, until: Long, now: Long): JsonObject {
    val intent = r.obj("intent")
    val ops = intent.getValue("requested_operations").jsonArray
    require(r.text("state") == "PENDING" && r.number("request_version") == 1L && r["requester"] == r["beneficiary"] &&
        "effective_beneficiary" in r && now < r.number("expires_at") && (!migrate || approve && intent["allow_rebind"] == JsonPrimitive(true)))
    if (approve) require((migrate || r["effective_beneficiary"] == r["beneficiary"]) && ops.isNotEmpty() &&
        ops.distinct().size == ops.size && until > now && until <= r.number("expires_at") && until - now <= intent.number("duration_ms"))
    return buildJsonObject {
        put("authority", "USER"); put("decision_id", UUID.randomUUID().toString())
        for (k in listOf("request_id", "request_version", "beneficiary")) put(k, r.getValue(k))
        put("decision", if (approve) "APPROVE" else "REJECT")
        put("allowed_operations", if (approve) ops else buildJsonArray {})
        put("allow_rebind", migrate); put("valid_until", if (approve) until else 0L)
    }
}

internal fun verifiedProject(r: JsonObject, args: JsonObject, ctx: JsonObject, b: JsonObject, g: JsonObject, now: Long): Long {
    val row = b.getValue("grants").jsonArray.single { it.jsonObject["grant_id"] == g["grant_id"] }.jsonObject
    val generation = g.number("grant_generation")
    check(r.text("state") == "READY" && "workspace_id" in r && args.text("decision") == "APPROVE" &&
        r["effective_beneficiary"] == ctx && b["owner"] == ctx && b["latest"] == ctx && b.text("state") == "BOUND" &&
        b.emptyIds("pending", "unbound_attempts") && "unresolved_operation_id" !in b &&
        generation > 0 && row.number("expected_grant_generation") == generation && row["grant_id"] == g["grant_id"] &&
        g.text("state") == "ACTIVE" && g.text("resource_type") == "PROJECT" && g.text("resource_id") == r.text("project_id") &&
        g["binding"] == ctx && g["grant_id"] == r["grant_id"] && g.number("valid_until") > now &&
        g.number("valid_until") <= args.number("valid_until") && g["allow_rebind"] == args["allow_rebind"] &&
        listOf("decision_id", "request_id").all { g[it] == r[it] && r[it] == args[it] })
    val ops = g.getValue("allowed_operations").jsonArray
    check(ops.isNotEmpty() && ops.distinct().size == ops.size && args.getValue("allowed_operations").jsonArray.containsAll(ops))
    return generation
}

// Presentation only; reject superseded and late responses even across reconnects.
internal class RestrictedPage(val body: String, val filename: String, val offset: Long, val next: Long?,
                              val files: List<String>?, val localSlice: Boolean = false, val tool: String = "lab_read", val recheck: () -> Boolean)
internal data class SourcePin(val run: StudioRun, val policy: AlbpMcp.Local, val ctx: JsonObject,
                              val grant: JsonObject, val project: JsonObject, val binding: JsonObject,
                              val requestedList: Boolean = false, val requestedRead: Boolean = false)
internal class SourceGesture(val snapshot: CatalogSnapshot, val tool: String, val filename: String = "",
                             val offset: Long = 0, val draft: String? = null, val preview: EditPreview? = null,
                             val localSlice: Boolean = false, val confirmedCheckpoint: Boolean = false,
                             val confirmedSubmit: Boolean = false) {
    init {
        if (snapshot.page?.localSlice == true) require(localSlice)
        if (localSlice) require(tool == "lab_read" && offset == 0L && draft == null && preview == null)
    }
    fun action(project: String, grant: String, generation: Long, version: Long): AlbpMcp.Action = when (tool) {
        "lab_list" -> AlbpMcp.Action.Files(project, grant, generation)
        "lab_search" -> AlbpMcp.Action.Search(project, grant, generation, requireNotNull(draft), version)
        "lab_submit" -> {
            check(confirmedSubmit && snapshot.version == version && snapshot.projectId == project &&
                draft == null && preview == null && !localSlice)
            AlbpMcp.Action.Submit(UUID.randomUUID(), project, grant, generation, version, snapshot.revisionId)
        }
        "lab_checkpoint" -> {
            check(confirmedCheckpoint && snapshot.version == version && snapshot.projectId == project)
            AlbpMcp.Action.Checkpoint(UUID.randomUUID(), project, grant, generation, version, snapshot.pin.project.text("revision_id"))
        }
        "lab_read", "lab_diff" -> {
            if (offset != 0L) check(snapshot.page?.next == offset && snapshot.page.filename == filename && snapshot.page.tool == tool)
            if (localSlice) {
                check(snapshot.sliceEligible() && snapshot.projectId == project && snapshot.version == version)
                LocalSlice.read(requireNotNull(snapshot.page), project, grant, generation, filename, version)
            } else AlbpMcp.Action.Read(project, grant, generation, filename, offset, 4096, version, diff = tool == "lab_diff")
        }
        "lab_edit" -> {
            val edit = requireNotNull(preview)
            check(snapshot.scope.containsAll(setOf("lab_read", "lab_edit")) && offset == 0L &&
                snapshot.page === edit.page && edit.filename == filename && version == edit.version)
            AlbpMcp.Action.Edit(UUID.randomUUID(), project, grant, generation, filename, version, edit.anchor, edit.replacement)
        }
        "lab_write" -> {
            val files = requireNotNull(snapshot.page?.files)
            check("lab_read" in snapshot.scope && files.none { it == filename || it.startsWith("$filename/") || filename.startsWith("$it/") })
            AlbpMcp.Action.Write(UUID.randomUUID(), project, grant, generation, filename, version, requireNotNull(draft))
        }
        else -> error("Unsupported source action")
    }
}

internal class CatalogSnapshot(val session: OnlineReview, private val stamp: Long, private val epoch: Long,
                               private val until: Long, private val text: String, val pin: SourcePin,
                               val scope: Set<String>, val page: RestrictedPage? = null) {
    fun sliceEligible() = pin.requestedRead && pin.run.scope.principalType == "WORKER" &&
        pin.run.phase == LocalPhase.WAITING_WORKSPACE && pin.project.text("state") == "ACTIVE" &&
        "pause_fence" !in pin.project && "lab_read" in scope && pin.policy.allows("lab_read")
    fun canListForModel() = valid() && pin.requestedList && pin.run.scope.principalType == "WORKER" &&
        pin.run.phase == LocalPhase.WAITING_WORKSPACE && pin.project.text("state") == "ACTIVE" &&
        "pause_fence" !in pin.project && "lab_list" in scope && pin.policy.allows("lab_list")
    val projectId = pin.project.text("project_id")
    val revisionId get() = pin.project.text("revision_id")
    val version = pin.project.number("revision")
    fun consumeStamp(): Long {
        check(valid() && AlbpInbox.catalogEpoch.compareAndSet(stamp, stamp + 1))
        return stamp + 1
    }
    private val created = SystemClock.elapsedRealtime()
    fun valid() = stamp == AlbpInbox.catalogEpoch.get() && epoch == AlbpInbox.stopEpoch.get() && AlbpInbox.stopping.get() == 0 &&
            System.currentTimeMillis() < until && SystemClock.elapsedRealtime() - created in 0L until
                (if (page != null && page.files == null && "lab_edit" in scope) 120000L else 15000L) &&
            ReadOwner.current() === session
    fun display() = if (valid()) text else "目录快照已失效，请重新核对。"
}

// No model adapter: the configured destination cannot attest to non-retention.
internal object LocalSlice {
    const val LIMIT = 128

    fun read(from: RestrictedPage, project: String, grant: String, generation: Long,
             filename: String, version: Long): AlbpMcp.Action.Read {
        require(AlbpMcp.pathAllowed(filename))
        if (from.localSlice) require(from.filename == filename && from.offset == 0L && from.files == null)
        else require(filename in requireNotNull(from.files))
        return AlbpMcp.Action.Read(project, grant, generation, filename, 0L, LIMIT, version)
    }

    fun verify(from: RestrictedPage, filename: String, body: String, next: Long?) {
        require(AlbpMcp.validDraft(body) && body.codePointCount(0, body.length) in 1..LIMIT)
        if (from.localSlice) require(from.filename == filename && from.body == body && from.next == next)
    }
}
