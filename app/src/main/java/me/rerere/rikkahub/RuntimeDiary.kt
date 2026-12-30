package me.rerere.rikkahub

import android.content.Context
import android.util.AtomicFile
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal enum class Signal(val label: String) {
    FOREGROUND("进入前台"), BACKGROUND("进入后台"), DOWN("MCP 连接中断"),
    RECONNECT("MCP 安排重连"), OFFLINE("MCP 连接失败"), UP("MCP 连接并同步成功"),
    RECOVERED("MCP 中断后连接并同步成功"), LIMIT("MCP 重连次数已达上限"),
    USER_DENIED("用户拒绝"), PERMIT("许可缺失或失效"), EXPIRED("许可过期"), SCOPE("授权范围变化"),
    IDENTITY("身份或会话变化"), CALL("调用或参数无效"), MISSING("工具不可用或不唯一"),
    MCP("MCP 配置、权限或连接变化"), REVIEW("权限未通过核验"),
    CHILD_EMPTY("子任务失败 · 无文本"), CHILD_GATE("子任务失败 · 权限核验"),
    CHILD_TIMEOUT("子任务失败 · 超时"), CHILD_IO("子任务失败 · 读写或通信"),
    CHILD_FAILED("子任务失败 · 其他"), CHILD_DONE("子任务完成"),
    HIT("任务树 · 命中缓存，刷新"), COLD("任务树 · 未命中，读取"), READ_ERROR("任务树 · 读取失败")
}

internal fun rejection(value: String): Signal = when (value) {
    "用户拒绝" -> Signal.USER_DENIED
    "许可过期" -> Signal.EXPIRED
    "缺少一次性许可", "缺少用户许可", "许可失效" -> Signal.PERMIT
    "工具不可用", "工具不可用或不唯一" -> Signal.MISSING
    "参数无效", "调用标识不唯一", "任务或调用变化" -> Signal.CALL
    "MCP 配置失效", "MCP 权限变化", "MCP 会话失效", "MCP 连接失效", "MCP 连接变化" -> Signal.MCP
    "助手身份变化", "执行身份变化", "执行会话变化", "助手身份失效", "用户轮次或分支变化" -> Signal.IDENTITY
    "超出授权范围", "执行范围变化", "工作区权限变化", "派发权限变化", "会话权限变化", "助手权限变化" -> Signal.SCOPE
    else -> Signal.REVIEW
}

internal enum class EntryPoint(val label: String) { NONE(""), BEFORE("未进入执行"), INSIDE("已进入执行") }

internal data class Observation(val time: Long, val signal: Signal, val group: Int = 0,
    val stage: EntryPoint = EntryPoint.NONE, val ms: Int = -1) {
    fun summary(): String = buildString {
        append(android.text.format.DateFormat.format("MM-dd HH:mm:ss", time))
        if (group != 0) append("  #" + group.toUInt().toString(16))
        append("  " + signal.label)
        if (stage != EntryPoint.NONE) append(" · " + stage.label)
        if (ms >= 0) append(" · $ms ms")
    }
}

private const val LIMIT = 256
private const val AGE = 86400000L
internal fun retained(rows: List<Observation>, now: Long) =
    rows.filter { it.time in (now - AGE + 1)..now }.takeLast(LIMIT)

// Fixed-width v1: 8 header bytes + at most 256 x 18 bytes. No free-form string codec.
internal fun encodeDiary(out: DataOutputStream, rows: List<Observation>) {
    require(rows.size <= LIMIT)
    out.writeInt(1)
    out.writeInt(rows.size)
    for (row in rows) {
        out.writeLong(row.time)
        out.writeByte(row.signal.ordinal)
        out.writeInt(row.group)
        out.writeByte(row.stage.ordinal)
        out.writeInt(row.ms)
    }
    out.flush()
}

internal fun decodeDiary(input: DataInputStream): List<Observation> {
    require(input.readInt() == 1)
    val count = input.readInt()
    require(count in 0..LIMIT)
    return List(count) {
        Observation(input.readLong(), Signal.entries[input.readUnsignedByte()], input.readInt(),
            EntryPoint.entries[input.readUnsignedByte()], input.readInt().also { require(it in -1..3600000) })
    }.also { require(input.read() == -1) }
}

internal data class DiaryView(val enabled: Boolean = false, val rows: List<Observation> = emptyList(),
    val ready: Boolean = false, val error: Boolean = false, val pending: Boolean = false)

// All transitions, including publication after IO, are serialized by RuntimeDiary's monitor.
internal class DiaryGate {
    var epoch = 0L
        private set
    var target = false
        private set
    var pending = false
        private set
    private val aliases = linkedMapOf<Int, Int>()

    fun request(change: Boolean? = null) {
        epoch++
        pending = true
        if (change != null) target = change
        aliases.clear()
    }

    fun finish(ticket: Long, enabled: Boolean): Boolean {
        if (epoch != ticket) return false
        pending = false
        target = enabled
        return true
    }

    fun accepts(ticket: Long) = target && !pending && ticket == epoch

    // Never persist the caller's tag. Both upstream sources already use temporary random tags.
    fun alias(tag: Int): Int {
        if (tag == 0) return 0
        aliases[tag]?.let { return it }
        if (aliases.size >= LIMIT) aliases.remove(aliases.keys.first())
        var value: Int
        do { value = kotlin.random.Random.nextInt(1, Int.MAX_VALUE) }
        while (value == tag || aliases.containsValue(value))
        aliases[tag] = value
        return value
    }
}

// A pending fence wins over every AtomicFile variant, even if removal failed or was interrupted.
internal class DiaryFiles(dir: File) {
    val base = File(dir, "studio-runtime-v1")
    private val fence = File(dir, "studio-runtime-v1.revoked")
    private val parts = listOf(base, File(base.path + ".bak"), File(base.path + ".new"))
    fun revoke() {
        if (fence.isFile) return
        // A full volume may deny a new inode but still permit renaming the previous file.
        if (!runCatching { fence.createNewFile() }.getOrDefault(false)) {
            check(fence.isFile || (base.isFile && base.renameTo(fence)))
        }
    }
    fun restore(now: Long, read: () -> List<Observation>): DiaryView {
        val names = checkNotNull(base.parentFile?.list())
        if (fence.name in names) return DiaryView(ready = true, error = true)
        if (base.name !in names) return DiaryView(ready = true, error = parts.any { it.name in names })
        return DiaryView(true, retained(read(), now), ready = true)
    }
    fun purge() {
        revoke()
        for (part in parts) if (part.exists()) check(part.isFile && part.delete())
        val names = checkNotNull(base.parentFile?.list())
        check(parts.none { it.name in names })
    }
    fun release() { check(fence.delete() && !fence.exists()) }
}

internal object RuntimeDiary {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val state = MutableStateFlow(DiaryView())
    val view = state.asStateFlow()
    private val gate = DiaryGate()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val queue = ArrayDeque<Observation>()
    @Volatile private var files: DiaryFiles? = null
    private var started = false

    @Synchronized
    fun record(signal: Signal, group: Int = 0, stage: EntryPoint = EntryPoint.NONE, ms: Int = -1) {
        if (!gate.accepts(gate.epoch) || queue.size >= 64) return
        queue.addLast(Observation(System.currentTimeMillis(), signal, gate.alias(group), stage,
            ms.coerceIn(-1, 3600000)))
        wake.trySend(Unit)
    }

    fun tree(signal: Signal, start: Long) = record(signal,
        ms = ((System.nanoTime() - start) / 1000000).coerceIn(0L, 3600000L).toInt())

    fun clear() = request(null)
    fun setEnabled(enabled: Boolean) = request(enabled)

    @Synchronized
    private fun request(change: Boolean?) {
        if (!state.value.ready) return
        gate.request(change)
        queue.clear()
        state.value = DiaryView(ready = true, pending = true)
        // One synchronous metadata barrier; no queued write can remove it after a new request.
        if (runCatching { checkNotNull(files).revoke() }.isFailure) {
            state.value = state.value.copy(error = true)
        }
        wake.trySend(Unit)
    }

    private fun read(store: AtomicFile) = DataInputStream(store.openRead().buffered()).use(::decodeDiary)
    private fun write(store: AtomicFile, rows: List<Observation>) {
        val output = store.startWrite()
        try {
            encodeDiary(DataOutputStream(output.buffered()), rows)
            store.finishWrite(output)
        } catch (e: Exception) {
            store.failWrite(output)
            throw e
        }
        check(read(store) == rows)
    }

    @Synchronized
    fun start(context: Context) {
        if (started) return
        started = true
        scope.launch {
            var dirty = false
            val initial = try {
                val disk = DiaryFiles(checkNotNull(context.noBackupFilesDir))
                files = disk
                val now = System.currentTimeMillis()
                disk.restore(now) {
                    read(AtomicFile(disk.base)).also { dirty = retained(it, now).size != it.size }
                }
            } catch (_: Exception) { DiaryView(ready = true, error = true) }
            synchronized(this@RuntimeDiary) {
                gate.finish(0L, initial.enabled)
                val visible = retained(initial.rows, System.currentTimeMillis())
                dirty = dirty || visible.size != initial.rows.size
                state.value = initial.copy(rows = visible)
            }
            while (true) {
                val ticket: Long
                val reset: Boolean
                val enabled: Boolean
                val rows: List<Observation>
                synchronized(this@RuntimeDiary) {
                    ticket = gate.epoch
                    reset = gate.pending
                    enabled = gate.target
                    val old = state.value.rows
                    rows = retained(old + queue, System.currentTimeMillis())
                    dirty = reset || (enabled && (dirty || rows != old))
                    queue.clear()
                }
                if (dirty) {
                    try {
                        val disk = files ?: DiaryFiles(checkNotNull(context.noBackupFilesDir)).also { files = it }
                        if (reset) disk.purge()
                        if (enabled) write(AtomicFile(disk.base), rows)
                        synchronized(this@RuntimeDiary) {
                            if (ticket == gate.epoch) {
                                if (reset) disk.release()
                                gate.finish(ticket, enabled)
                                state.value = DiaryView(enabled, retained(rows, System.currentTimeMillis()), ready = true)
                            }
                        }
                    } catch (_: Exception) {
                        synchronized(this@RuntimeDiary) {
                            if (gate.finish(ticket, false)) {
                                queue.clear()
                                runCatching { files?.revoke() }
                                state.value = DiaryView(ready = true, error = true)
                            }
                        }
                    }
                    dirty = false
                }
                withTimeoutOrNull(60000L) { wake.receive() }
            }
        }
    }
}
