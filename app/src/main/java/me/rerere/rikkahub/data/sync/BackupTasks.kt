package me.rerere.rikkahub.data.sync

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class BackupNotice(val serial: Long, val kind: String, val label: String,
    val running: Boolean = true, val success: Boolean = false,
    val percent: Int? = null, val volume: String = "",
    val started: Long = System.nanoTime(), val ended: Long? = null) {
    val summary: String get() = label + (percent?.let { " · $it%" } ?: "") +
        if (volume.isBlank()) "" else " · $volume"
}

// Process lifetime, never tied to a navigation entry or an Activity reference.
internal object BackupTasks {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val changes = MutableStateFlow<BackupNotice?>(null)
    val state = changes.asStateFlow()
    private var sequence = 0L
    private var restoring = false

    @Synchronized fun relayBlocked() = restoring || changes.value?.running == true
    @Synchronized fun reserveRestore(): Boolean {
        if (restoring || changes.value?.running == true) return false
        restoring = true
        return true
    }
    @Synchronized fun releaseRestore() { restoring = false }
    @Synchronized fun begin(kind: String, label: String): Boolean {
        if (restoring || changes.value?.running == true) return false
        changes.value = BackupNotice(++sequence, kind, label)
        return true
    }
    @Synchronized fun phase(label: String) {
        val old = changes.value ?: return
        if (old.running) changes.value = old.copy(label = label, percent = null, volume = "")
    }
    @Synchronized fun transfer(label: String, percent: Int, done: Long, total: Long) {
        val old = changes.value ?: return
        if (!old.running) return
        val volume = if (total < 1048576) "$done / $total B" else "${done / 1048576} / ${total / 1048576} MiB"
        changes.value = old.copy(label = label, percent = percent.coerceIn(0, 100), volume = volume)
    }
    @Synchronized fun finish(label: String, success: Boolean) {
        val old = changes.value ?: return
        if (old.running) changes.value = old.copy(label = label, running = false, success = success,
            percent = if (success) 100 else null, volume = "", ended = System.nanoTime())
    }
    @Synchronized fun dismiss(serial: Long) {
        val old = changes.value ?: return
        if (!old.running && old.serial == serial) changes.value = null
    }
    fun launchBackup(kind: String, work: suspend () -> String): Boolean {
        if (!begin(kind, "正在打包")) return false
        scope.launch {
            try {
                finish(work(), true)
            } catch (e: Exception) {
                finish("${state.value?.label}未确认 · ${recoveryErrorCode(e)}，请检查目标文件", false)
            }
        }
        return true
    }
}

internal fun copyWithProgress(input: java.io.InputStream, out: java.io.OutputStream?, total: Long,
    progress: (Int) -> Unit): Long = copyMeasured(input, out, total) { pct, _ -> progress(pct) }

internal fun copyMeasured(input: java.io.InputStream, out: java.io.OutputStream?, total: Long,
    progress: (Int, Long) -> Unit): Long {
    require(total > 0)
    var count = 0L
    var last = -1
    val buffer = ByteArray(65536)
    while (true) {
        val n = input.read(buffer)
        if (n < 0) break
        check(n > 0 && n <= total - count)
        out?.write(buffer, 0, n)
        count += n
        val percent = (100.0 * count / total).toInt()
        if (last != percent) { progress(percent, count); last = percent }
    }
    check(count == total)
    return count
}
