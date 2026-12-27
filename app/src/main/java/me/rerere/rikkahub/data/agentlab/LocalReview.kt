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
    class View(val summary: String, val lines: List<String> = emptyList(), val result: String? = null)
    private data class Snapshot(val summary: String, val lines: List<String> = emptyList(),
                                val targets: List<Target> = emptyList())
    data class Target(val row: AlbpInbox.Evidence, val live: StudioScope?, val route: PairRoute?)
    private val current = MutableStateFlow(View("等待主界面就绪"))
    val state = current.asStateFlow()
    private var launchScan: ((Target?, Int) -> Job)? = null
    private var targets = emptyList<Target>()
    private var job: Job? = null

    @Synchronized private fun show(snapshot: Snapshot, result: String? = null) {
        targets = snapshot.targets
        current.value = View(snapshot.summary, snapshot.lines, result)
    }

    @Synchronized fun start(app: Context, scope: AppScope, store: SettingsStore, chats: ConversationRepository) {
        if (launchScan != null || (Build.VERSION.SDK_INT >= 28 && Application.getProcessName() != app.packageName)) return
        launchScan = { selected, index ->
            scope.launch(Dispatchers.IO) {
                try {
                    withTimeout(8000L) {
                        suspend fun read() = scan(app, store, chats)
                        val snapshot = read()
                        if (selected == null) show(snapshot)
                        else if (snapshot.targets.getOrNull(index) != selected) show(snapshot, "记录有变，未发送，请重新选择")
                        else {
                            // No mutual-authentication owner yet. A saved pair or hello is NOT a lease.
                            val result = verify(AlbpInbox.shared(app), selected, lease = null) {
                                read().targets.getOrNull(index) == selected
                            }
                            val latest = read()
                            show(latest, if (latest.targets.getOrNull(index) == selected) "第 ${index + 1} 条 · $result"
                                else "记录有变，核对结果不可用")
                        }
                    }
                } catch (_: TimeoutCancellationException) {
                    show(Snapshot("读取超时，结果未知，请刷新"))
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    show(Snapshot("读取失败，结果未知，请刷新"))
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

    private fun submit(target: Target?, index: Int) {
        val start = launchScan ?: return
        if (job?.isActive == true) return
        current.value = View(if (target == null) "正在读取本机记录…" else "正在检查核对条件…")
        job = start(target, index)
    }

    private suspend fun scan(app: Context, store: SettingsStore, chats: ConversationRepository): Snapshot {
        val empty = Snapshot("暂无本机待办")
        val file = File(app.noBackupFilesDir, "albp-studio.db")
        if (java.nio.file.Files.notExists(file.toPath())) return empty
        check(file.isFile && file.canRead() && file.length() > 0)
        val ledger = AlbpInbox.shared(app)
        val batch = ledger.review()
        val (rows, more) = batch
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
                Target(row, live, route)
            }
            val lines = items.map { describe(it.row, it.live, route, now) }
            check(store.settingsFlow.value == settings && ledger.review() == batch)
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

    // Snapshot only: no claim, consume, journal transition or recovery. No lock spans IPC.
    suspend fun verify(ledger: AlbpInbox, target: Target, lease: AlbpClient.VerifiedLease?,
                       fresh: suspend () -> Boolean): String {
        val (row, live, route) = target
        val run = row.run ?: return "无原生所有者，未发送"
        if (row.stale || row.stopped || run.scope != live || route == null || route.peer != run.scope.owner.peer ||
            run.phase !in setOf(LocalPhase.CREATED, LocalPhase.INTERRUPTED)) return "配对或任务身份不可用，未发送"
        val request = row.kind == "WORKSPACE_REQUESTED"
        if (row.kind == "OP" && row.state == "PREPARED") return "尚未领取，未发送"
        if (request) {
            if (row.target != route.studio || row.pairing != route.pairing || row.request == null ||
                row.state !in setOf("PENDING", "FAILED", "UNKNOWN")) return "申请凭据不完整或不可用，未发送"
        } else if (row.kind != "OP" || row.state != "UNKNOWN") return "请依据原生操作记录核对，未发送"
        fun expired() = (row.expires ?: Long.MAX_VALUE) <= System.currentTimeMillis()
        if (expired()) return "本机通知已过期，未发送"
        if (lease == null || !route.accepts(lease)) return "缺少匹配的双向认证租约，未发送"
        suspend fun validNow(): Boolean {
            if (!fresh()) return false
            currentCoroutineContext().ensureActive()
            return row in ledger.review().first && route.accepts(lease) && !expired()
        }
        if (!validNow()) return "本机记录或租约已变，未发送"
        if (!request) {
            val op = ledger.operations(run).singleOrNull { it.id == row.key && it.receipt == row.receipt &&
                it.phase == AlbpInbox.Phase.UNKNOWN && it.request == row.request } ?: return UNKNOWN
            val first = AlbpClient.inspect(lease, op) ?: return UNKNOWN
            if (!validNow()) return UNKNOWN
            if (first.phase == AlbpInbox.Phase.FAILED) return "对端已核实 · 操作失败"
            if (first.phase == AlbpInbox.Phase.COMMITTED) return "对端已核实 · 操作回执匹配"
            if (first.receipt == null || AlbpClient.inspect(lease, first)?.phase != AlbpInbox.Phase.COMMITTED ||
                !validNow()) return UNKNOWN
            return "对端已核实 · 操作回执匹配"
        }
        suspend fun read(method: String, key: String, id: String): JsonObject? {
            val reply = AlbpClient.exchange(lease, method, buildJsonObject { put(key, id) }) as? AlbpClient.Outcome.Reply
                ?: return null
            return if (reply.body["ok"] == JsonPrimitive(true) && validNow()) reply.body.obj("result") else null
        }
        val id = row.request ?: return UNKNOWN
        val record = read("request.status", "request_id", id) ?: return UNKNOWN
        val ctx = record.obj("requester")
        // No native delegation or rebind proof: accept only the same exact self context.
        if (record.text("request_id") != id || record.obj("beneficiary") != ctx ||
            (record["effective_beneficiary"] ?: ctx) != ctx) return UNKNOWN
        fun elapsed() = record.number("expires_at") <= System.currentTimeMillis() || record.text("state") == "EXPIRED"
        if (elapsed()) return "对端未核实 · 申请已过期"
        val detail = read("context.status", "context_id", ctx.text("context_id")) ?: return UNKNOWN
        if (detail.obj("ctx") != ctx || detail.obj("identity") != identity(run) ||
            detail.text("state") == "INVALIDATED" || elapsed()) return UNKNOWN
        val state = record.text("state")
        if (state in setOf("PENDING", "APPROVED", "PROVISIONING", "PROVISIONING_FAILED") &&
            JsonPrimitive(id) !in detail.getValue("request_ids").jsonArray) return UNKNOWN
        return "对端已核实 · 本任务本人申请快照：$state（不代表授权）"
    }

    fun describe(row: AlbpInbox.Evidence, live: StudioScope?, route: PairRoute?, now: Long): String {
        val run = row.run
        if (row.stopped || run?.phase == LocalPhase.CANCELLED) return "已停止 · 仅留痕"
        if (row.stale || route == null) return "失效 · 任务或配对已变更"
        if (run == null) return "旧记录 · 无原生所有者，待核对"
        if (live == null || live != run.scope || route.peer != live.owner.peer) return "失效 · 所有者、配对或策略不匹配"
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
