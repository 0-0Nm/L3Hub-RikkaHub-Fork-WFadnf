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
    val ready: Boolean = false, val error: Boolean = false)

internal object RuntimeDiary {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val state = MutableStateFlow(DiaryView())
    val view = state.asStateFlow()
    private sealed interface Command
    private data class Add(val row: Observation, val generation: Long) : Command
    private data class Reset(val enabled: Boolean) : Command
    private val queue = Channel<Command>(64)
    @Volatile private var generation = 0L

    fun record(signal: Signal, group: Int = 0, stage: EntryPoint = EntryPoint.NONE, ms: Int = -1) {
        val epoch = generation
        if (state.value.enabled) queue.trySend(Add(Observation(System.currentTimeMillis(), signal,
            group, stage, ms.coerceIn(-1, 3600000)), epoch))
    }

    fun tree(signal: Signal, start: Long) = record(signal,
        ms = ((System.nanoTime() - start) / 1000000).coerceIn(0L, 3600000L).toInt())

    fun reset(enabled: Boolean) {
        scope.launch { queue.send(Reset(enabled)) }
    }

    fun start(context: Context) {
        scope.launch {
            var rows = emptyList<Observation>()
            var enabled = false
            var dirty = false
            var error = false
            fun file() = AtomicFile(File(checkNotNull(context.noBackupFilesDir), "studio-runtime-v1"))
            // Absence means disabled. Clear while enabled replaces the file with an empty header.
            try {
                val store = file()
                if (store.baseFile.exists()) {
                    val saved = DataInputStream(store.openRead().buffered()).use(::decodeDiary)
                    rows = retained(saved, System.currentTimeMillis())
                    dirty = rows.size != saved.size
                    enabled = true
                }
            } catch (_: Exception) {
                error = true
            }
            while (true) {
                val kept = retained(rows, System.currentTimeMillis())
                if (kept.size != rows.size) dirty = true
                rows = kept
                if (dirty) {
                    try {
                        val store = file()
                        if (!enabled) {
                            store.delete()
                            check(!store.baseFile.exists())
                        } else {
                            val output = store.startWrite()
                            try {
                                encodeDiary(DataOutputStream(output.buffered()), rows)
                                store.finishWrite(output)
                            } catch (e: Exception) {
                                store.failWrite(output)
                                throw e
                            }
                            check(DataInputStream(store.openRead().buffered()).use(::decodeDiary) == rows)
                        }
                        error = false
                    } catch (_: Exception) {
                        error = true
                    }
                    dirty = false
                }
                state.value = DiaryView(enabled, rows, ready = true, error = error)
                val first = withTimeoutOrNull(60000L) { queue.receive() } ?: continue
                var command: Command = first
                for (n in 1..64) {
                    when (val next = command) {
                        is Reset -> {
                            generation++
                            enabled = next.enabled
                            rows = emptyList()
                            dirty = true
                            break
                        }
                        is Add -> if (enabled && next.generation == generation) {
                            rows = rows + next.row
                            dirty = true
                        }
                    }
                    if (n == 64) break
                    command = queue.tryReceive().getOrNull() ?: break
                }
            }
        }
    }
}
