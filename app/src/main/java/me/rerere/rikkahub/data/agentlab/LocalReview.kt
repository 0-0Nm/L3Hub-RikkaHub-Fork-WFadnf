package me.rerere.rikkahub.data.agentlab

import android.app.Application
import android.content.Context
import android.os.Build
import java.io.File
import kotlin.uuid.Uuid
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.repository.ConversationRepository

// No ChatService resolution: its initializer can resume model work.
internal object LocalReview {
    data class View(val summary: String, val lines: List<String> = emptyList())
    private val current = MutableStateFlow(View("等待主界面就绪"))
    val state = current.asStateFlow()
    private var launchScan: (() -> Job)? = null
    private var job: Job? = null

    @Synchronized fun start(app: Context, scope: AppScope, store: SettingsStore, chats: ConversationRepository) {
        if (launchScan != null || (Build.VERSION.SDK_INT >= 28 && Application.getProcessName() != app.packageName)) return
        launchScan = {
            scope.launch(Dispatchers.IO) {
                current.value = try {
                    withTimeoutOrNull(8000L) { scan(app, store, chats) } ?: View("读取超时，请刷新")
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    View("本机记录读取失败，请刷新")
                }
            }
        }
        refresh()
    }

    @Synchronized fun refresh() {
        val submit = launchScan ?: return
        if (job?.isActive == true) return
        current.value = View("正在核对本机记录…")
        job = submit()
    }

    private suspend fun scan(app: Context, store: SettingsStore, chats: ConversationRepository): View {
        val empty = View("暂无本机待办")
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
        fun project(peer: Peer?, digest: String?, route: PairRoute?): View {
            val now = System.currentTimeMillis()
            val lines = rows.map { row ->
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
                describe(row, live, route, now)
            }
            check(store.settingsFlow.value == settings && ledger.review() == batch)
            val count = if (more) "至少 ${lines.size + 1} 条（分组截取）" else "${lines.size} 条"
            return View("本机未决记录 · $count" + if (route == null) " · 配对不可用" else "", lines)
        }
        return try {
            FirstPair(app, null, pairedOnly = true).withTaskPair { peer, digest, route -> project(peer, digest, route) }
        } catch (e: AlbpFault) {
            if (e.code !in setOf("PAIRING_REQUIRED", "PAIRING_STALE", "PAIRING_REVOKED", "INSTANCE_CHANGED")) throw e
            project(null, null, null)
        }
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
