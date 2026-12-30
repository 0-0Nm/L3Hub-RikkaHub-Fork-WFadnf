package me.rerere.rikkahub.data.agentlab

import android.app.Application
import android.content.Context
import android.os.Build
import java.io.File
import kotlin.uuid.Uuid
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.repository.ConversationRepository

// No ChatService resolution: its initializer can resume model work.
internal object LocalReview {
    // Reference identity makes an old click unusable even if two labels are identical.
    class View(val summary: String, val lines: List<String> = emptyList(), val result: String? = null, val details: String? = null, val recovery: Set<Int> = emptySet(),
               val workspace: ApprovalOffer? = null, val waiting: Set<Int> = emptySet(), val catalog: CatalogSnapshot? = null)
    private data class Snapshot(val summary: String, val lines: List<String> = emptyList(),
                                val targets: List<Target> = emptyList())
    data class Target(val row: AlbpInbox.Evidence, val live: StudioScope?, val route: PairRoute?,
                      val transcriptDigest: String? = live?.pairingDigest, val policy: AlbpMcp.Local? = null)
    private val current = MutableStateFlow(View("等待主界面就绪"))
    val state = current.asStateFlow()
    private var launchScan: ((Target?, Int, Choice?) -> Job)? = null
    private class Choice(val consent: Consent? = null, val approval: UserChoice? = null)
    class UserChoice private constructor(val offer: ApprovalOffer, val approve: Boolean, val migrate: Boolean) {
        companion object {
            fun from(view: View, approve: Boolean, migrate: Boolean): UserChoice? {
                val offer = view.workspace ?: return null
                if (view !== current.value || !offer.valid() || offer.session !== ReadOwner.current()) return null
                return UserChoice(offer, approve, migrate)
            }
        }
    }
    @Synchronized fun workspace(view: View, index: Int, answer: UserChoice? = null) {
        if (view !== current.value || index !in view.waiting || answer != null && answer.offer !== view.workspace) return
        submit(targets[index], index, Choice(approval = answer))
    }
    class Consent private constructor(val target: Target, private val session: OnlineReview, val epoch: Long,
                                      private val deadline: Long) {
        private val spent = java.util.concurrent.atomic.AtomicBoolean()
        fun valid(owner: OnlineReview?) = owner === session && session.instant() &&
            android.os.SystemClock.elapsedRealtime() < deadline && epoch == AlbpInbox.stopEpoch.get() && AlbpInbox.stopping.get() == 0
        private val confirmed = java.util.concurrent.atomic.AtomicBoolean()
        fun approve() = confirmed.compareAndSet(false, true)
        fun take(owner: OnlineReview) = confirmed.get() && valid(owner) && spent.compareAndSet(false, true)
        companion object {
            fun issue(view: View, index: Int): Consent? {
                if (view !== current.value || index !in view.recovery) return null
                val target = targets.getOrNull(index) ?: return null
                val session = ReadOwner.current() ?: return null
                return Consent(target, session, AlbpInbox.stopEpoch.get(), android.os.SystemClock.elapsedRealtime() + 30000L)
            }
        }
    }
    @Synchronized fun confirm(view: View, index: Int, consent: Consent) {
        if (view !== current.value || targets.getOrNull(index) != consent.target || !consent.valid(ReadOwner.current())) {
            refresh(); return
        }
        if (consent.approve()) submit(consent.target, index, Choice(consent))
    }
    private var pendingOffer: Offer? = null
    private var offerIndex = -1
    private var targets = emptyList<Target>()
    private var job: Job? = null

    @Synchronized private fun show(snapshot: Snapshot, result: String? = null, offer: Offer? = null, index: Int = -1, workspace: ApprovalOffer? = null, catalog: CatalogSnapshot? = null) {
        pendingOffer = offer?.takeIf { it.live() }
        offerIndex = index
        targets = snapshot.targets
        current.value = View(snapshot.summary, snapshot.lines, result, pendingOffer?.details(),
            targets.indices.filter { i ->
                val t = targets[i]
                t.row.kind == "RECOVERY" && t.row.state != "BLOCKED" && !t.row.stale && !t.row.stopped &&
                    t.live != null && t.live == t.row.run?.scope && t.route != null
            }.toSet(), workspace, targets.indices.filter { i ->
                val t = targets[i]
                t.row.kind == "RECOVERY" && t.row.run?.phase == LocalPhase.WAITING_WORKSPACE &&
                    !t.row.stale && !t.row.stopped && t.live != null && t.live == t.row.run?.scope && t.policy != null
            }.toSet(), catalog)
    }

    @Synchronized fun start(app: Context, scope: AppScope, store: SettingsStore, chats: ConversationRepository,
                            onlineLease: () -> OnlineReview?) {
        if (launchScan != null || (Build.VERSION.SDK_INT >= 28 && Application.getProcessName() != app.packageName)) return
        launchScan = { selected, index, choice ->
            // Capture on click. Never migrate queued work onto a replacement connection.
            val owner = onlineLease()
            scope.launch(Dispatchers.IO) {
                try {
                    withTimeout(if (choice == null) 8000L else 30000L) {
                        suspend fun read() = scan(app, store, chats)
                        val snapshot = read()
                        if (selected == null) show(snapshot)
                        else if (snapshot.targets.getOrNull(index) != selected) show(snapshot, "记录有变，未发送，请重新选择")
                        else if (choice != null && choice.consent == null) {
                            val worker = currentCoroutineContext()[Job]
                            val settings = store.settingsFlow.value
                            fun live() = worker?.isActive == true && onlineLease() === owner && store.settingsFlow.value == settings
                            fun refreshTarget() = live() && runBlocking { read().targets.count { it == selected } == 1 } && live()
                            var catalog: CatalogSnapshot? = null
                            val (message, offer) = requireNotNull(owner).reviewWorkspace(AlbpInbox.shared(app), selected,
                                choice.approval, ::live, ::refreshTarget) { catalog = it }
                            val after = read()
                            if (live() && after.targets.count { it == selected } == 1 &&
                                (offer == null || after.targets.getOrNull(index) == selected)) show(after, message, workspace = offer, catalog = catalog)
                            else show(after, UNKNOWN)
                        } else if (choice != null) {
                            val consent = requireNotNull(choice.consent)
                            val run = checkNotNull(selected.row.run)
                            val policy = store.settingsFlow.value
                            val worker = currentCoroutineContext()[Job]
                            fun currentAttempt() = worker?.isActive == true && consent.valid(onlineLease()) &&
                                store.settingsFlow.value == policy
                            val ledger = AlbpInbox.shared(app)
                            val done = owner?.manual(ledger, consent, ::currentAttempt) {
                                currentAttempt() && runBlocking {
                                    val fresh = scan(app, store, chats, run)
                                    fresh.targets.any { it.row.kind == "RECOVERY" && it.row.key == run.attempt.task &&
                                        it.live == run.scope && it.route == selected.route && it.transcriptDigest == selected.transcriptDigest &&
                                        !it.row.stale && !it.row.stopped }
                                } && currentAttempt()
                            }
                            val after = read()
                            val phase = ledger.lookup(run.attempt.task)?.phase
                            show(after, when {
                                done != null && currentAttempt() && ledger.boundTask(run.scope.owner.conversation) == done ->
                                    if (done.phase == LocalPhase.WAITING_WORKSPACE) "原申请已接续，仍等待审批；未授工程权或启动模型"
                                    else "绑定已核实并接续；未启动模型或工具"
                                phase == LocalPhase.BLOCKED -> "已封锁，不重试；请人工核对并重新授权"
                                else -> "未确认接续 · 请检查连接、授权和未决事务，不自动重发"
                            })
                        } else if (selected.row.kind == "RECOVERY") {
                            val run = checkNotNull(selected.row.run)
                            val worker = currentCoroutineContext()[Job]
                            val epoch = AlbpInbox.stopEpoch.get()
                            val policy = store.settingsFlow.value
                            val ledger = AlbpInbox.shared(app)
                            fun live() = worker?.isActive == true && epoch == AlbpInbox.stopEpoch.get() &&
                                AlbpInbox.stopping.get() == 0 && onlineLease() === owner && store.settingsFlow.value == policy &&
                                ledger.boundTask(run.scope.owner.conversation) == run
                            val result = owner?.inspectBinding(selected, ::live)
                            val after = read()
                            show(after, if (after.targets.getOrNull(index) == selected && live()) result ?: UNKNOWN else UNKNOWN)
                        } else {
                            val checking = currentCoroutineContext()[Job]
                            val lease = owner?.takeIf { onlineLease() === it }?.select(selected) { checking?.isActive == true }
                            val ledger = AlbpInbox.shared(app)
                            suspend fun fresh() = read().targets.getOrNull(index) == selected &&
                                onlineLease() === owner && lease?.online() == true
                            val result = verify(ledger, selected, lease, park = true, fresh = ::fresh)
                            currentCoroutineContext().ensureActive()
                            val latest = read()
                            val updated = latest.targets.getOrNull(index)
                            if (lease != null && !lease.online()) show(latest, UNKNOWN)
                            else if (selected.row.run?.phase == LocalPhase.CREATED &&
                                updated == selected.copy(row = selected.row.copy(
                                    run = selected.row.run.copy(phase = LocalPhase.WAITING_WORKSPACE))) &&
                                onlineLease() === owner) show(latest, "等待工作区 · 已停止续写，请重新核对")
                            else if (updated == selected && onlineLease() === owner)
                                show(latest, "第 ${index + 1} 条 · $result")
                            else show(latest, "记录有变，结果未知，仅核对，不重发")
                        }
                    }
                } catch (_: TimeoutCancellationException) {
                    show(Snapshot("核对超时，结果未知，请刷新，不重发"))
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    show(Snapshot("核对失败，结果未知，请刷新，不重发"))
                }
            }
        }
        refresh()
    }

    @Synchronized fun refresh() = submit(null, -1)

    @Synchronized fun checkPeer(view: View, index: Int) {
        if (view !== current.value) return
        submit(targets.getOrNull(index) ?: return, index)
    }

    @Synchronized fun visible(view: View) = view === current.value && pendingOffer?.live() == true

    private fun submit(target: Target?, index: Int, choice: Choice? = null) {
        val start = launchScan ?: return
        if (job?.isActive == true) return
        pendingOffer = null
        current.value = View(if (target == null) "正在读取本机记录…" else "正在检查核对条件…")
        job = start(target, index, choice)
    }

    private suspend fun scan(app: Context, store: SettingsStore, chats: ConversationRepository, checking: StudioRun? = null): Snapshot {
        val empty = Snapshot("暂无本机待办")
        val file = File(app.noBackupFilesDir, "albp-studio.db")
        if (java.nio.file.Files.notExists(file.toPath())) return empty
        check(file.isFile && file.canRead() && file.length() > 0)
        val ledger = AlbpInbox.shared(app)
        val batch = ledger.review(includeRecovery = true)
        val (rows, more) = if (checking == null) batch else {
            val liveRun = ledger.boundTask(checking.scope.owner.conversation) ?: return empty
            if (liveRun.scope != checking.scope || liveRun.attempt.task != checking.attempt.task) return empty
            listOf(AlbpInbox.Evidence(liveRun, false, false, "RECOVERY", liveRun.phase.name, null, null, null,
                liveRun.attempt.task, null, null)) to false
        }
        if (rows.isEmpty()) return empty
        val settings = store.awaitLoaded()
        val chains = mutableMapOf<java.util.UUID, List<Pair<Conversation, Assistant>>>()
        for (run in rows.mapNotNull { it.run }.distinct()) {
            val id = run.scope.owner.conversation
            if (id in chains) continue
            val chain = mutableListOf<Pair<Conversation, Assistant>>()
            var next = Uuid.parse(id.toString())
            while (chain.size < 3) {
                currentCoroutineContext().ensureActive()
                val row = chats.getConversationSummary(next) ?: break
                if (row.id != next) break
                val agent = settings.assistants.singleOrNull { it.id == row.assistantId } ?: break
                chain.add(row to agent)
                next = row.parentConversationId ?: break
            }
            chains[id] = chain
        }
        fun project(peer: Peer?, digest: String?, route: PairRoute?): Snapshot {
            val now = System.currentTimeMillis()
            val items = rows.map { row ->
                val chain = row.run?.let { chains[it.scope.owner.conversation] }.orEmpty()
                val live = if (peer == null || digest == null || chain.isEmpty()) null else try {
                    studioScope(chain, peer, digest) { key ->
                        val server = settings.mcpServers.singleOrNull { it.id.toString() == key }?.commonOptions
                            ?: throw IllegalArgumentException()
                        server.enable.toString() + server.tools.map {
                            "${it.name.length}:${it.name}:${it.enable}:${it.needsApproval}"
                        }.sorted().joinToString()
                    }
                } catch (_: IllegalArgumentException) { null }
                val policy = if (live == null) null else row.run?.let {
                    AlbpMcp.Local.from(chain, it.policyGeneration, null, null, setOf("source.read", "source.create", "source.edit", "source.search", "project.snapshot", "delivery.submit"))
                }
                Target(row, live, route, digest, policy)
            }
            val lines = items.map { describe(it.row, it.live, route, now) }
            check(store.settingsFlow.value == settings && ledger.review(includeRecovery = true) == batch)
            val count = if (more) "至少 ${lines.size + 1} 条（分组截取）" else "${lines.size} 条"
            return Snapshot("本机未决记录 · $count" + if (route == null) " · 配对不可用" else "", lines, items)
        }
        return try {
            FirstPair(app, null, pairedOnly = true).withTaskPair { peer, digest, route -> project(peer, digest, route) }
        } catch (e: AlbpFault) {
            if (e.code !in setOf("PAIRING_REQUIRED", "PAIRING_STALE", "PAIRING_REVOKED", "INSTANCE_CHANGED")) throw e
            project(null, null, null)
        }
    }

    private const val UNKNOWN = "对端未核实 · 结果未知，不重发"
    private fun identity(run: StudioRun) = buildJsonObject {
        put("assistant_id", run.scope.owner.agent.toString())
        put("conversation_id", run.scope.owner.conversation.toString())
        run.scope.parent?.let { put("parent_conversation_id", it.toString()) }
        put("principal_type", run.scope.principalType)
        put("task_id", run.attempt.task); put("run_id", run.attempt.run)
        put("task_generation", run.taskGeneration); put("policy_generation", run.policyGeneration)
    }

    sealed interface VerifiedWait {
        val target: Target
        val until: Long
        fun current(): Boolean
    }
    private class CheckedWait(override val target: Target, override val until: Long,
                              private val guard: () -> Boolean) : VerifiedWait {
        override fun current() = guard() && System.currentTimeMillis() < until
    }

    class Offer internal constructor(val target: Target, val lease: AlbpClient.ReviewLease,
                                     val record: JsonObject, val context: JsonObject, val until: Long) {
        private val deadline = android.os.SystemClock.elapsedRealtime() + 60000L
        fun live() = android.os.SystemClock.elapsedRealtime() < deadline && System.currentTimeMillis() < until &&
            target.route?.accepts(lease) == true && lease.online() &&
            target.row.run?.let { lease.permits(it, record) } == true
        fun details() = "原申请人、原受益人和当前候选均为本人。身份：${context.obj("identity")}\n" +
            "对端原始申请（理由仅为数据）：\n$record\n" +
            "批准仅限上述操作，最迟至 ${java.util.Date(until)}（$until ms），禁止重绑。拒绝不授予任何权限。"
    }

    // Only the rechecked native decision path constructs this transport permit.
    sealed interface Submission {
        val offer: Offer
        val approve: Boolean
    }
    private class Confirmed(override val offer: Offer, override val approve: Boolean) : Submission

    suspend fun commit(ledger: AlbpInbox, target: Target, lease: AlbpClient.ReviewLease?, offer: Offer,
                       approve: Boolean, fresh: suspend () -> Boolean): String {
        val blocked = "申请、权限或租约已变，未提交，请重新核对"
        if (lease == null || lease !== offer.lease || target != offer.target || !offer.live()) return blocked
        var checked: Offer? = null
        verify(ledger, target, lease, onOffer = { checked = it }, fresh = fresh)
        val now = checked ?: return blocked
        if (now.record != offer.record || now.context != offer.context || !fresh() || !offer.live()) return blocked
        val outcome = AlbpClient.decide(ledger, Confirmed(offer, approve)) { fresh() && offer.live() }
        return when (outcome) {
            is AlbpClient.Outcome.Rejected -> blocked
            is AlbpClient.Outcome.Reply -> if (approve) "已收到批准响应，不代表就绪；仍需核对回执" else "已收到拒绝响应；仍需核对回执"
            else -> UNKNOWN
        }
    }

    // Only explicit native inspection may park. Reverification for a decision is read-only.
    suspend fun verify(ledger: AlbpInbox, target: Target, lease: AlbpClient.VerifiedLease?,
                       park: Boolean = false, onOffer: ((Offer) -> Unit)? = null, fresh: suspend () -> Boolean): String {
        val (row, live, route) = target
        val run = row.run ?: return "无原生所有者，未发送"
        if (row.stale || row.stopped || run.scope != live || route == null || route.peer != run.scope.owner.peer ||
            run.phase !in setOf(LocalPhase.CREATED, LocalPhase.INTERRUPTED, LocalPhase.WAITING_WORKSPACE)) return "配对或任务身份不可用，未发送"
        val request = row.kind == "WORKSPACE_REQUESTED"
        if (row.kind == "OP" && row.state == "PREPARED") return "尚未领取，未发送"
        if (request) {
            if (row.target != route.studio || row.pairing != route.pairing || row.request == null ||
                row.state !in setOf("PENDING", "FAILED", "UNKNOWN")) return "申请凭据不完整或不可用，未发送"
        } else if (row.kind != "OP" || row.state != "UNKNOWN") return "请依据原生操作记录核对，未发送"
        fun expired() = (row.expires ?: Long.MAX_VALUE) <= System.currentTimeMillis()
        if (expired()) return "本机通知已过期，未发送"
        val selection = lease as? OnlineReview.Selection
        if (selection != null && !selection.matches(target)) return UNKNOWN
        if (lease == null || !route.accepts(lease) || (lease is AlbpClient.ReviewLease && !lease.online())) return "缺少匹配的双向认证租约，未发送"
        suspend fun validNow(): Boolean {
            if (!fresh() || selection?.online() == false) return false
            currentCoroutineContext().ensureActive()
            return row in ledger.review(includeRecovery = true).first && route.accepts(lease) && !expired() &&
                (lease !is AlbpClient.ReviewLease || lease.online())
        }
        if (!validNow()) return "本机记录或租约已变，未发送"
        if (!request) {
            val op = ledger.operations(run).singleOrNull { it.id == row.key && it.receipt == row.receipt &&
                it.phase == AlbpInbox.Phase.UNKNOWN && it.request == row.request } ?: return UNKNOWN
            if (!validNow()) return UNKNOWN
            val first = AlbpClient.inspect(lease, op) ?: return UNKNOWN
            if (!validNow()) return UNKNOWN
            if (first.phase == AlbpInbox.Phase.FAILED) return "对端已核实 · 操作失败"
            if (first.phase == AlbpInbox.Phase.COMMITTED) return "对端已核实 · 操作回执匹配"
            if (first.receipt == null || AlbpClient.inspect(lease, first)?.phase != AlbpInbox.Phase.COMMITTED ||
                !validNow()) return UNKNOWN
            return "对端已核实 · 操作回执匹配"
        }
        suspend fun read(method: String, key: String, id: String): JsonObject? {
            if (!validNow()) return null
            val reply = AlbpClient.exchange(lease, method, buildJsonObject { put(key, id) }) as? AlbpClient.Outcome.Reply
                ?: return null
            return if (reply.body["ok"] == JsonPrimitive(true) && validNow()) reply.body.obj("result") else null
        }
        val id = row.request ?: return UNKNOWN
        val record = read("request.status", "request_id", id) ?: return UNKNOWN
        val original = record.obj("requester")
        val ctx = (record["effective_beneficiary"] ?: original).jsonObject
        if (record.text("request_id") != id || record.obj("beneficiary") != original ||
            (ctx != original && !ledger.effectiveRequest(run, id, original, ctx))) return UNKNOWN
        fun elapsed() = record.number("expires_at") <= System.currentTimeMillis() || record.text("state") == "EXPIRED"
        if (elapsed()) return "对端未核实 · 申请已过期"
        val detail = read("context.status", "context_id", ctx.text("context_id")) ?: return UNKNOWN
        if (detail.obj("ctx") != ctx || detail.obj("identity") != identity(run) ||
            detail.text("state") == "INVALIDATED" || elapsed()) return UNKNOWN
        val state = record.text("state")
        if (state in setOf("PENDING", "APPROVED", "PROVISIONING", "PROVISIONING_FAILED") &&
            JsonPrimitive(id) !in detail.getValue("request_ids").jsonArray) return UNKNOWN
        // A phase change invalidates the target and any old offer. A fresh click is
        // required for a decision. Neither approval nor a later status clears the latch.
        if (park && run.phase == LocalPhase.CREATED && (selection != null || lease is AlbpClient.ReviewLease) &&
            state in setOf("PENDING", "PROVISIONING") && row.state == "PENDING" &&
            detail.getValue("request_ids").jsonArray.count { it == JsonPrimitive(id) } == 1 &&
            (state != "PENDING" || ("decision_id" !in record && "grant_id" !in record)) &&
            (selection != null || (lease is AlbpClient.ReviewLease && lease.permits(run, record))) &&
            validNow() && !elapsed()) {
            val job = currentCoroutineContext()[Job]
            fun parkNow(): Boolean = ledger.parkWorkspace(CheckedWait(target, record.number("expires_at")) {
                job?.isActive != false && (selection?.instant() ?: (lease as AlbpClient.ReviewLease).online())
            })
            if (!(selection?.withPair(::parkNow) ?: parkNow())) return UNKNOWN
            return "对端已核实 · 等待工作区，请重新核对后操作"
        }
        if (ctx == original && onOffer != null && lease is AlbpClient.ReviewLease && state == "PENDING" &&
            run.phase in setOf(LocalPhase.CREATED, LocalPhase.WAITING_WORKSPACE) && row.state == "PENDING" &&
            detail.getValue("request_ids").jsonArray.count { it == JsonPrimitive(id) } == 1 &&
            "decision_id" !in record && "grant_id" !in record && ledger.canDecide(run, row, route)) {
            val intent = record.obj("intent")
            val ops = intent.getValue("requested_operations").jsonArray
            val caps = intent.getValue("requested_capabilities").jsonArray
            val duration = intent.number("duration_ms")
            val tools = setOf("workspace_status", "lab_list", "lab_read", "lab_search", "lab_diff", "lab_edit",
                "lab_write", "lab_checkpoint", "lab_submit", "control_pause", "control_resume", "control_freeze",
                "control_review", "review_read", "review_diff", "review_status", "review_submit")
            if (duration <= 0 || ops.isEmpty() || caps.isEmpty() || ops.distinct().size != ops.size ||
                caps.distinct().size != caps.size || ops.any { it.jsonPrimitive.content !in tools } ||
                listOf("workspace_id", "project_id").any { it in record && record[it] != intent[it] } ||
                intent.text("reason").any { Character.getType(it) == Character.FORMAT.toInt() } ||
                !lease.permits(run, record) || !validNow()) return UNKNOWN
            val reply = AlbpClient.exchange(lease, "bridge.capabilities", buildJsonObject {}) as? AlbpClient.Outcome.Reply
                ?: return UNKNOWN
            val supported = reply.body["result"] as? JsonObject ?: return UNKNOWN
            if (JsonPrimitive("approval.decide") !in supported.getValue("methods").jsonArray ||
                !supported.getValue("tools").jsonArray.containsAll(ops) ||
                !supported.getValue("capabilities").jsonArray.containsAll(caps) || !validNow() ||
                !ledger.canDecide(run, row, route) || !lease.permits(run, record)) return UNKNOWN
            val until = minOf(record.number("expires_at"), row.expires ?: Long.MAX_VALUE,
                System.currentTimeMillis() + duration.coerceAtMost(86400000L))
            val offer = Offer(target, lease, record, detail, until)
            if (offer.live()) onOffer(offer)
        }
        return "对端已核实 · 本任务本人申请快照：$state（不代表授权）"
    }

    fun describe(row: AlbpInbox.Evidence, live: StudioScope?, route: PairRoute?, now: Long): String {
        val run = row.run
        if (row.stopped || run?.phase == LocalPhase.CANCELLED) return "已停止 · 仅留痕"
        if (row.stale || route == null) return "失效 · 任务或配对已变更"
        if (run == null) return "旧记录 · 无原生所有者，待核对"
        if (live == null || live != run.scope || route.peer != live.owner.peer) return "失效 · 所有者、配对或策略不匹配"
        if (row.kind == "RECOVERY") return "绑定 · 任务 ${row.key.take(12)} · 第 ${run.taskGeneration} 代 · " +
            when {
                run.phase == LocalPhase.BLOCKED -> "已封锁，不重试，需人工重新授权"
                run.phase == LocalPhase.WAITING_WORKSPACE -> "等待工作区 · 仅断线后手动接续原申请"
                row.request != null -> "原事务待核对"
                else -> "未执行 · 待手动核对"
            }
        val kind = when (row.kind) {
            "OP" -> "本机操作"
            "OLD" -> "旧操作"
            else -> {
                if (row.target != route.studio || row.pairing != route.pairing) return "失效 · 无有效配对凭据"
                if (row.kind == "WORKSPACE_REQUESTED") "工作区申请" else "操作通知"
            }
        }
        val status = when {
            row.expires != null && row.expires <= now -> "已过期"
            run.phase == LocalPhase.WAITING_WORKSPACE -> "等待工作区 · 不自动续写"
            run.phase == LocalPhase.PAUSED -> "已暂停 · 待核对"
            row.state == "PREPARED" -> "已准备，尚未领取"
            row.state == "CLAIMED" -> "已领取 · 待核对"
            row.state == "HELD" -> "序列有缺口 · 待核对"
            row.state == "FAILED" -> "处理失败 · 待核对"
            row.state == "PENDING" -> "待核对"
            else -> "结果未知 · 待核对"
        }
        return "$kind · $status" + if (run.phase == LocalPhase.INTERRUPTED) "（任务已中断）" else ""
    }
}
