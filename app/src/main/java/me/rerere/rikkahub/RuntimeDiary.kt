package me.rerere.rikkahub

import me.rerere.ai.agent.ToolPhase
import me.rerere.ai.agent.ToolTrace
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
    RECOVERED("MCP 仅连接与同步恢复 · 不代表原调用完成"), LIMIT("MCP 重连次数已达上限"),
    USER_DENIED("用户拒绝"), PERMIT("许可缺失或失效"), EXPIRED("许可过期"), SCOPE("授权范围变化"),
    IDENTITY("身份或会话变化"), CALL("调用或参数无效"), MISSING("工具不可用或不唯一"),
    MCP("MCP 配置、权限或连接变化"), REVIEW("核验未通过或同批停止，需核对"),
    CHILD_EMPTY("子任务失败 · 无文本"), CHILD_GATE("子任务中断 · 需核对，原因未确定"),
    CHILD_TIMEOUT("子任务失败 · 超时"), CHILD_IO("子任务失败 · 读写或通信"),
    CHILD_FAILED("子任务失败 · 其他"), CHILD_DONE("子任务完成"),
    HIT("任务树 · 命中缓存，刷新"), COLD("任务树 · 未命中，读取"), READ_ERROR("任务树 · 读取失败"),
    ENTER("工具执行入口 · 结果未知"), RETURNED("执行器正常返回 · 业务结果未知"),
    MCP_OK("MCP 协议返回成功"), MCP_ERROR("MCP 返回错误"),
    UNKNOWN("执行异常 · 结果未知"), CANCELLED("调用中取消 · 结果未知"),
    MCP_BEFORE("MCP 未调用 SDK"), MCP_UNCONFIRMED("MCP 可能已发送 · 结果未知"),
    MCP_RESPONSE("MCP 协议已返回 · 无明确成功标志"), MCP_OUTPUT_LOST("MCP 已返回 · 本地处理未完成"),
    MCP_CANCELLED("MCP 传输中取消 · 结果未知")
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
    val stage: EntryPoint = EntryPoint.NONE, val ms: Int = -1, val tool: Int = 0, val attempt: Int = 0) {
    fun summary(): String = buildString {
        append(android.text.format.DateFormat.format("MM-dd HH:mm:ss", time))
        if (group != 0) append("  #" + group.toUInt().toString(16))
        if (tool != 0) append(" 工具·" + tool.toUInt().toString(16))
        if (attempt != 0) append(" 次·" + attempt.toUInt().toString(16))
        append("  " + signal.label)
        if (stage != EntryPoint.NONE) append(" · " + stage.label)
        if (ms >= 0) append(" · $ms ms")
    }
}

private const val LIMIT = 256
private const val AGE = 86400000L
internal fun retained(rows: List<Observation>, now: Long) =
    rows.filter { it.time in (now - AGE + 1)..now }.takeLast(LIMIT)

// Preserve v1 for legacy rows. Linked rows use v2 (26 bytes), still no string codec.
internal fun encodeDiary(out: DataOutputStream, rows: List<Observation>) {
    require(rows.size <= LIMIT)
    val linked = rows.any { it.tool != 0 || it.attempt != 0 }
    out.writeInt(if (linked) 2 else 1)
    out.writeInt(rows.size)
    for (row in rows) {
        out.writeLong(row.time)
        out.writeByte(row.signal.ordinal)
        out.writeInt(row.group)
        out.writeByte(row.stage.ordinal)
        out.writeInt(row.ms)
        if (linked) {
            out.writeInt(row.tool)
            out.writeInt(row.attempt)
        }
    }
    out.flush()
}

internal fun decodeDiary(input: DataInputStream): List<Observation> {
    val version = input.readInt().also { require(it in 1..2) }
    val count = input.readInt()
    require(count in 0..LIMIT)
    return List(count) {
        Observation(input.readLong(), Signal.entries[input.readUnsignedByte()], input.readInt(),
            EntryPoint.entries[input.readUnsignedByte()], input.readInt().also { require(it in -1..3600000) },
            if (version == 2) input.readInt() else 0, if (version == 2) input.readInt() else 0)
    }.also { require(input.read() == -1) }
}

internal fun toolRow(time: Long, phase: ToolPhase, reason: String?, group: Int, tool: Int, attempt: Int): Observation {
    val signal = when (phase) {
        ToolPhase.BLOCKED, ToolPhase.BLOCKED_INSIDE -> rejection(reason.orEmpty())
        ToolPhase.MCP_BEFORE -> Signal.MCP_BEFORE
        ToolPhase.MCP_UNCONFIRMED -> Signal.MCP_UNCONFIRMED
        ToolPhase.MCP_RESPONSE -> Signal.MCP_RESPONSE
        ToolPhase.MCP_OUTPUT_LOST -> Signal.MCP_OUTPUT_LOST
        ToolPhase.MCP_CANCELLED -> Signal.MCP_CANCELLED
        ToolPhase.ENTER -> Signal.ENTER
        ToolPhase.RETURNED -> Signal.RETURNED
        ToolPhase.MCP_OK -> Signal.MCP_OK
        ToolPhase.MCP_ERROR -> Signal.MCP_ERROR
        ToolPhase.UNKNOWN -> Signal.UNKNOWN
        ToolPhase.CANCELLED -> Signal.CANCELLED
    }
    return Observation(time, signal, group,
        when (phase) {
            ToolPhase.BLOCKED -> EntryPoint.BEFORE
            ToolPhase.MCP_BEFORE -> EntryPoint.NONE
            else -> EntryPoint.INSIDE
        },
        tool = tool, attempt = attempt)
}

internal val Observation.incident: Boolean get() = signal in Signal.USER_DENIED..Signal.CHILD_FAILED ||
    signal in Signal.MCP_ERROR..Signal.CANCELLED || signal == Signal.DOWN || signal == Signal.OFFLINE ||
    signal == Signal.LIMIT || signal == Signal.READ_ERROR || signal == Signal.MCP_BEFORE ||
    signal == Signal.MCP_UNCONFIRMED || signal == Signal.MCP_OUTPUT_LOST || signal == Signal.MCP_CANCELLED

internal data class IncidentView(val rows: List<Observation>, val focus: Observation, val success: Observation?) {
    val finding: String get() = when {
        focus.signal == Signal.CHILD_GATE -> "中断原因未确定，不代表用户拒绝或原操作成功，请核对"
        focus.signal == Signal.MCP_BEFORE -> "本次未调用 SDK，重连不代表执行"
        focus.signal == Signal.MCP_UNCONFIRMED || focus.signal == Signal.MCP_CANCELLED ->
            "原操作结果未知；重连或同工具后续成功不能确认原操作，请先核对"
        focus.signal == Signal.MCP_OUTPUT_LOST -> "原调用已有协议返回，本地结果不完整，请核对"
        focus.tool == 0 || focus.group == 0 -> "无工具关联证据"
        success != null -> "同会话同工具后续有 MCP 协议成功记录，不证明原操作完成"
        else -> "未见可配对的后续成功，结果未知"
    }

    fun preview(): String = buildString {
        appendLine("Studio · 相对时间，节选；先后非因果，入口非成功")
        append(finding)
        rows.forEach { row ->
            append(if (row === focus) "\n▶ " else "\n  ")
            append("${row.time - focus.time}ms ")
            if (row.group != 0) append("#${row.group.toUInt().toString(16)} ")
            if (row.tool != 0) append("T${row.tool.toUInt().toString(16)} ")
            if (row.attempt != 0) append("A${row.attempt.toUInt().toString(16)} ")
            append(row.signal.label)
            if (row.stage != EntryPoint.NONE) append(" · ${row.stage.label}")
        }
    }
}

// Preserve capture order even when timestamps tie. Never pair a late finish from an earlier start.
internal fun incidentView(rows: List<Observation>, focus: Observation): IncidentView? {
    val at = rows.indexOfFirst { it === focus }
    if (at < 0 || !focus.incident) return null
    val entered = mutableMapOf<Int, Int>()
    var success: Int? = null
    var successfulStart: Int? = null
    val context = mutableListOf<Int>()
    val related = mutableListOf<Int>()
    val children = mutableListOf<Int>()
    rows.forEachIndexed { index, row ->
        if (row.signal in Signal.FOREGROUND..Signal.LIMIT || row.incident || row.signal == Signal.CHILD_DONE) {
            context.add(index)
        }
        if (focus.group == 0 || focus.group != row.group) return@forEachIndexed
        if (row.signal in Signal.CHILD_EMPTY..Signal.CHILD_DONE) children.add(index)
        if (focus.tool == 0 || focus.tool != row.tool || row.attempt == 0) return@forEachIndexed
        related.add(index)
        if (focus.signal == Signal.MCP_UNCONFIRMED || focus.signal == Signal.MCP_CANCELLED ||
            focus.signal == Signal.MCP_OUTPUT_LOST || focus.signal == Signal.MCP_BEFORE) return@forEachIndexed
        if (index <= at || row.attempt == focus.attempt || row.time < focus.time) return@forEachIndexed
        if (row.signal == Signal.ENTER) entered[row.attempt] = index
        else {
            val start = entered.remove(row.attempt)
            if (start != null && row.signal == Signal.MCP_OK && row.time >= rows[start].time && success == null) {
                success = index
                successfulStart = start
            }
        }
    }
    fun near(indices: List<Int>, count: Int) = indices.filter { it < at }.takeLast(count) +
        indices.filter { it > at }.take(count)
    val selected = (near(context, 4) + near(related, 3) + near(children, 1) + at).toMutableSet()
    success?.let { selected.add(it) }
    successfulStart?.let { selected.add(it) }
    return IncidentView(selected.sorted().map { rows[it] }, focus, success?.let { rows[it] })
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

    private var names: javax.crypto.Mac? = null
    private var until = 0L

    // Ephemeral keyed aliases: no name table, key never written. Rotate even in long-lived sessions.
    fun toolAlias(name: String, now: Long): Int {
        if (name.isBlank() || name.length > 1024) return 0
        if (names == null || now >= until || now < until - AGE) {
            val rotateExisting = names != null
            names = javax.crypto.Mac.getInstance("HmacSHA256").apply {
                val key = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
                init(javax.crypto.spec.SecretKeySpec(key, "HmacSHA256"))
            }
            until = now + AGE
            if (aliases.isNotEmpty() && rotateExisting) aliases.clear()
        }
        return java.nio.ByteBuffer.wrap(checkNotNull(names).doFinal(name.toByteArray())).int
    }

    fun request(change: Boolean? = null) {
        names = null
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
    private val childLinks = ChildLinks()

    @Synchronized
    fun childHistory(owner: ChildOwner): ChildHistory =
        childLinks.history(state.value, owner, System.currentTimeMillis())
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val queue = ArrayDeque<Observation>()
    @Volatile private var files: DiaryFiles? = null
    private var started = false

    @Synchronized
    fun record(signal: Signal, group: Int = 0, stage: EntryPoint = EntryPoint.NONE, ms: Int = -1) {
        recordChild(signal, group, null, stage, ms)
    }

    @Synchronized
    fun recordChild(signal: Signal, group: Int, owner: ChildOwner?,
                    stage: EntryPoint = EntryPoint.NONE, ms: Int = -1) {
        if (!gate.accepts(gate.epoch) || queue.size >= 64) return
        val row = Observation(System.currentTimeMillis(), signal, gate.alias(group), stage,
            ms.coerceIn(-1, 3600000))
        queue.addLast(row)
        childLinks.bind(row, owner)
        wake.trySend(Unit)
    }

    @Synchronized
    fun trace(tag: Int, name: String, owner: ChildOwner? = null): ToolTrace? {
        val ticket = gate.epoch
        if (!gate.accepts(ticket)) return null
        val tool = gate.toolAlias(name, System.currentTimeMillis())
        val group = gate.alias(tag)
        val attempt = kotlin.random.Random.nextInt(1, Int.MAX_VALUE)
        return ToolTrace { phase, reason ->
            synchronized(this@RuntimeDiary) {
                if (gate.accepts(ticket) && queue.size < 64) {
                    val row = toolRow(System.currentTimeMillis(), phase, reason, group, tool, attempt)
                    queue.addLast(row)
                    childLinks.bind(row, owner)
                    wake.trySend(Unit)
                }
            }
        }
    }

    fun tree(signal: Signal, start: Long) = record(signal,
        ms = ((System.nanoTime() - start) / 1000000).coerceIn(0L, 3600000L).toInt())

    fun current(snapshot: IncidentView): Boolean {
        val value = state.value
        val now = System.currentTimeMillis()
        return value.enabled && snapshot.rows.all { row ->
            row.time in (now - AGE + 1)..now && value.rows.any { it === row }
        }
    }

    fun clear() = request(null)
    fun setEnabled(enabled: Boolean) = request(enabled)

    @Synchronized
    private fun request(change: Boolean?) {
        if (!state.value.ready) return
        gate.request(change)
        childLinks.clear()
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
                    // StateFlow retains the previous instances on structural equality.
                    if (!dirty && queue.isNotEmpty()) childLinks.keep(old)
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
                                val visible = retained(rows, System.currentTimeMillis())
                                state.value = DiaryView(enabled, visible, ready = true)
                                childLinks.keep(state.value.rows + queue)
                            }
                        }
                    } catch (_: Exception) {
                        synchronized(this@RuntimeDiary) {
                            if (gate.finish(ticket, false)) {
                                childLinks.clear()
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
