package me.rerere.rikkahub.data.ai.subagent

import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import me.rerere.rikkahub.utils.JsonInstant
import java.io.File
import kotlin.uuid.Uuid

private const val TAG = "SubAgentResultStore"

internal enum class ReceiptEvidence { UNKNOWN, QUEUED, WRITTEN, OUTPUT }

private const val RESULT_SUFFIX = ".json"
private const val RESULT_TEMP_SUFFIX = ".json.tmp"

/** 一段还没回传给父会话的子代理正文：哪条子会话产出的、正文是什么 */
internal data class PendingSubAgentResult(
    val id: String,
    val conversationId: String,
    val text: String,
)

/**
 * 仍需真正触达父模型的通知意图。id 同时是 Notice.id 和可见 UIMessage.id。
 * recoveryAttempts 只记录进程启动时的恢复，不记录普通失败/取消，也不表示原任务已失败。
 */
@Serializable
internal enum class SubAgentWakeState {
    PENDING,
    ACKNOWLEDGED,
    CLOSED,
}

@Serializable
internal data class SubAgentWakeIntent(
    val id: String,
    val state: SubAgentWakeState = SubAgentWakeState.PENDING,
    val recoveryAttempts: Int = 0,
    // Pre-372 queues have no owner. A missing owner must never grant early continuation.
    val childConversationId: String? = null,
    val success: Boolean = false,
    val attempted: Boolean = false,
    val writtenAt: Long? = null,
    val outputAt: Long? = null,
)

/** 一条无人接走的已知失败回执：不进欠账，恢复后照样要投给父会话 */
@Serializable
internal data class PendingSubAgentFailureNotice(
    val conversationId: String,
    val text: String,
    /** 同时作为持久 UIMessage.id；落库成功、队列确认前崩溃也不会重复追加 */
    val id: String = Uuid.random().toString(),
)

/** 读出来的队列：条目按到达顺序，欠账按子会话，失败回执单独排队 */
private class QueuedResults(
    val entries: MutableList<PendingSubAgentResult>,
    val holds: MutableMap<String, Int>,
    val failureNotices: MutableList<PendingSubAgentFailureNotice>,
    val wakeIntents: MutableList<SubAgentWakeIntent>,
)

/**
 * 一次投递的快照。
 *
 * [texts] 是这次要当通知送给父会话的正文；[settledChildren] 是这批里结清了账的子会话（送完就清掉
 * 它们的排队结果和欠账）；[snapshotSize] 是快照覆盖了几条，投递期间新到的在队尾、不会被带上。
 */
class SubAgentResultBatch internal constructor(
    val texts: List<String>,
    internal val snapshotSize: Int,
    internal val settledChildren: Set<String>,
    internal val ids: List<String> = emptyList(),
    internal val debts: Map<String, Int> = emptyMap(),
) {
    val isEmpty: Boolean get() = texts.isEmpty()
}

/** 失败/非终态提示的独立快照；不与普通结果的欠账、受理式确认混在一起 */
internal class SubAgentFailureNoticeBatch(
    val notices: List<PendingSubAgentFailureNotice>,
) {
    val isEmpty: Boolean get() = notices.isEmpty()
}

/** 一次实际 StepRequest 纳入的唤醒快照；只有该快照的首个有效 provider 输出能确认它。 */
internal class SubAgentWakeBatch(
    val intents: List<SubAgentWakeIntent>,
) {
    val isEmpty: Boolean get() = intents.isEmpty()
    val ids: List<Uuid> get() = intents.map { Uuid.parse(it.id) }
}

/**
 * 磁盘上的格式。
 *
 * [results] 与 [conversationIds] 按位置对齐；分开存是为了兼容只有 `results` 的老文件——
 * 老文件读出来 conversationId 为空串，只能按普通通知投递。
 *
 * [holds] 是每个子会话的欠账：子代理异常中止一次记一笔，抵掉它下一次正常结尾的自动回传。
 * 没有这个 key 的老文件按 0 补齐。
 */
@Serializable
internal data class PendingSubAgentResults(
    val results: List<String> = emptyList(),
    val resultIds: List<String> = emptyList(),
    val conversationIds: List<String> = emptyList(),
    val holds: Map<String, Int> = emptyMap(),
    /** 无回执的已知失败：始终可投递，投完就清，不改变正常结果的欠账 */
    val failureNotices: List<PendingSubAgentFailureNotice> = emptyList(),
    /** 可见落库与模型触达分开确认；旧文件没有此字段，不会凭空补造唤醒。 */
    val wakeIntents: List<SubAgentWakeIntent> = emptyList(),
)

/**
 * 子代理跑完、父会话还没接收的那批结果。
 *
 * 这些结果原来只放在内存里：父会话正忙、停在工具审批上、或者根本没打开时，进程一被杀
 * 整批就没了，子代理会话里的正文还在库中，但再也不会回投。这里照 [me.rerere.rikkahub.data.chat.DraftStore]
 * 的做法落到独立文件：不进数据库，也不改变 [me.rerere.rikkahub.data.model.Conversation] 的落库语义。
 *
 * 写入先写 `<name>.tmp` 再 rename，任何时候被 kill 都不会留下半个 JSON。读失败的文件直接删掉，
 * 当作没有待投递结果——坏掉的一份结果不值得让整个会话再也开不了。写盘失败会记 error 并返回
 * false：这一条只在本进程内能投出去，进程重启后就没有了，除此之外没有补偿手段。
 *
 * 投递用 [peekDeliverable] + [commit] 两步：先取出一批，父会话收下之后再丢掉这批。投递被拒（上下文已满）
 * 或者进程在两步之间被杀，结果都还在文件里，下一轮会重新投递。
 *
 * 每个子会话的账：`还在排队的结果数 - 欠账数`。
 * - 正常跑完一轮（不管自动跑的还是用户手动拉起的）→ +1，多一段排队的结果
 * - 被 await_sub_agent 当场接走 → +1 之后立刻 -1，不进队列
 * - 异常中止（中断、被掐断、待审批、空回复）→ -1，记一笔欠账
 * - 回传被父会话收下 → 清掉这一段（也就是 -1），这批涉及的子会话欠账一起归零
 * - 用户手动把停下来的任务重新拉起 → 不动账；正常结尾、取走、异常中止、回传这四件事才会改它
 *
 * 所以「账 > 0」才回传：刚中止过一次的子代理，下一次正常结尾只排队、不打扰父会话，
 * 留到再下一次正常结尾一起送。
 */
class SubAgentResultStore(
    private val root: File,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val fileMutex = Mutex()
    private val changes = kotlinx.coroutines.flow.MutableStateFlow(0L)
    internal val revisions: kotlinx.coroutines.flow.StateFlow<Long> get() = changes

    internal suspend fun successDetail(parent: Uuid, child: Uuid, receipt: Uuid): SubAgentWakeIntent? =
        withContext(dispatcher) {
            fileMutex.withLock {
                val q = read(parent, strict = true)
                val id = receipt.toString()
                q.wakeIntents.singleOrNull { it.id == id }?.takeIf { wake ->
                    wake.success && wake.childConversationId == child.toString() && q.entries.none { it.id == id }
                }
            }
        }

    // Exact parent + child + reply. Never infer the newest round from file order.
    internal suspend fun evidence(parent: Uuid, child: Uuid, receipt: Uuid): ReceiptEvidence =
        withContext(dispatcher) {
            fileMutex.withLock {
                val q = read(parent, strict = true)
                val id = receipt.toString()
                val owner = child.toString()
                val entries = q.entries.filter { it.id == id }
                val wakes = q.wakeIntents.filter { it.id == id }
                val wake = wakes.singleOrNull()
                when {
                    entries.size + wakes.size != 1 -> ReceiptEvidence.UNKNOWN
                    entries.singleOrNull()?.conversationId == owner -> ReceiptEvidence.QUEUED
                    wake == null || !wake.success || wake.childConversationId != owner -> ReceiptEvidence.UNKNOWN
                    wake.state == SubAgentWakeState.ACKNOWLEDGED -> ReceiptEvidence.OUTPUT
                    else -> ReceiptEvidence.WRITTEN
                }
            }
        }

    // Tool output was flushed. CLOSED is a deduplication tombstone, never a provider ACK.
    internal suspend fun finishAwait(parent: Uuid, claim: SubAgentClaim) = withContext(dispatcher) {
        fileMutex.withLock {
            val q = read(parent, strict = true)
            val owner = claim.conversationId.toString()
            val id = (claim.noticeId ?: claim.resultId).toString()
            if (claim.noticeId != null) {
                q.failureNotices.removeAll { it.id == id && it.conversationId == owner }
                q.wakeIntents.replaceAll {
                    if (it.id == id && it.childConversationId == owner && !it.success &&
                        it.state == SubAgentWakeState.PENDING) it.copy(state = SubAgentWakeState.CLOSED) else it
                }
            } else {
                q.entries.removeAll { it.id == id && it.conversationId == owner }
                if (q.wakeIntents.none { it.id == id }) q.wakeIntents += SubAgentWakeIntent(
                    id, SubAgentWakeState.CLOSED, childConversationId = owner, success = true)
            }
            check(write(parent, q)) { "Await settlement failed" }
        }
    }

    /**
     * 记下一段正常结尾；父会话的多条结果按到达顺序排队，投递时合并成一条消息。
     *
     * 要不要现在回传由 [peekDeliverable] 按每个子会话的账决定，不由调用方判断。
     *
     * @return 是否落盘成功。false 表示这一条只在本进程里排队，进程被杀就没了
     */
    suspend fun append(
        parentConversationId: Uuid,
        childConversationId: Uuid,
        result: String,
        receipt: Uuid = Uuid.random(),
    ): Boolean = withContext(dispatcher) {
        fileMutex.withLock {
            val queue = read(parentConversationId, strict = true)
            val id = receipt.toString()
            if (queue.entries.any { it.id == id } || queue.wakeIntents.any { it.id == id }) return@withLock true
            queue.entries += PendingSubAgentResult(id, childConversationId.toString(), result)
            write(parentConversationId, queue)
        }
    }

    /**
     * 记一条无人接走的已知失败回执。
     *
     * 失败回执不走欠账：就算这条子会话正欠着下一次正常回传，回执也要先送到父会话。
     * 落盘后由 [peekDeliverable]/[commit] 和正常结果走同一套两步投递。
     */
    internal suspend fun appendFailureNotice(
        parentConversationId: Uuid,
        notice: PendingSubAgentFailureNotice,
    ): Boolean = withContext(dispatcher) {
        fileMutex.withLock {
            val queue = read(parentConversationId)
            // 重试同一个稳定 ID 是幂等的；不同轮次即使正文相同也不能被合并。
            // 可见通知与触达意图在同一次原子文件替换中落盘，不能先清意图再写 Notice。
            if (queue.failureNotices.none { it.id == notice.id }) queue.failureNotices += notice
            if (queue.wakeIntents.none { it.id == notice.id }) {
                queue.wakeIntents += SubAgentWakeIntent(notice.id, childConversationId = notice.conversationId)
            }
            write(parentConversationId, queue)
        }
    }

    internal suspend fun appendFailureNotice(
        parentConversationId: Uuid,
        childConversationId: Uuid,
        text: String,
    ): Boolean = appendFailureNotice(
        parentConversationId,
        PendingSubAgentFailureNotice(childConversationId.toString(), text),
    )

    /** 子代理异常中止：记一笔欠账，抵掉它下一次正常结尾的自动回传 */
    suspend fun recordAbort(
        parentConversationId: Uuid,
        childConversationId: Uuid,
    ) = withContext(dispatcher) {
        fileMutex.withLock {
            val queue = read(parentConversationId)
            val child = childConversationId.toString()
            queue.holds[child] = (queue.holds[child] ?: 0) + 1
            write(parentConversationId, queue)
            Unit
        }
    }

    /**
     * 取走某条子会话最早一段还没回传的正文（await_sub_agent 用）。
     *
     * 取走就算回传：这一段不再当通知投递，对应的账同时 -1。
     *
     * @return 取到的正文；这条子会话没有待投递结果时返回 null
     */
    internal suspend fun hasUnsettledContinuationReceipt(parentId: Uuid, childId: Uuid): Boolean =
        withContext(dispatcher) {
            fileMutex.withLock {
                val queue = read(parentId, strict = true)
                val child = childId.toString()
                queue.entries.any { it.conversationId == child } ||
                    queue.failureNotices.any { it.conversationId == child } ||
                    queue.wakeIntents.any { wake ->
                        wake.state == SubAgentWakeState.PENDING &&
                            (wake.childConversationId.isNullOrBlank() || wake.childConversationId == child)
                    }
            }
        }

    suspend fun take(
        parentConversationId: Uuid,
        childConversationId: Uuid,
        excluded: Set<String> = emptySet(),
    ): String? = takeReceipt(parentConversationId, childConversationId, excluded)?.text

    internal suspend fun takeReceipt(parentConversationId: Uuid, childConversationId: Uuid,
        excluded: Set<String>): PendingSubAgentResult? = withContext(dispatcher) {
        fileMutex.withLock {
            val queue = read(parentConversationId, strict = true)
            val child = childConversationId.toString()
            val index = queue.entries.indexOfFirst { it.conversationId == child && it.id !in excluded }
            if (index < 0) return@withLock null
            val taken = queue.entries.removeAt(index)
            Uuid.parse(taken.id) // reject malformed IDs before removing anything on disk
            if (write(parentConversationId, queue)) taken else null
        }
    }

    /** 取出这一批要当通知送出去的正文，但不删除；父会话收下后由 [commit] 丢掉 */
    suspend fun peekDeliverable(parentConversationId: Uuid): SubAgentResultBatch =
        withContext(dispatcher) {
            fileMutex.withLock {
                val queue = read(parentConversationId, strict = true)
                val counts = queue.entries.groupingBy { it.conversationId }.eachCount()
                // 账 > 0 的子会话才回传：排队的结果比欠账多，说明至少有一段是欠父会话的
                val settled = counts.filter { (child, count) -> count - (queue.holds[child] ?: 0) > 0 }.keys
                val ready = queue.entries.filter { it.conversationId in settled }
                SubAgentResultBatch(
                    ids = ready.map { it.id },
                    debts = queue.holds.toMap(),
                    texts = ready.map { it.text },
                    snapshotSize = queue.entries.size,
                    settledChildren = settled,
                )
            }
        }

    suspend fun commit(parentConversationId: Uuid, batch: SubAgentResultBatch) {
        acknowledge(parentConversationId, batch, batch.ids.toSet(), emptySet())
    }

    // Match immutable receipt IDs, never positions after an await or a concurrent append.
    internal suspend fun acknowledge(parent: Uuid, batch: SubAgentResultBatch, durable: Set<String>,
        wake: Set<String>, recordWritten: Boolean = false) = withContext(dispatcher) {
        fileMutex.withLock {
            val queue = read(parent, strict = true)
            val selected = batch.ids.toSet().intersect(durable)
            val delivered = if (batch.ids.isEmpty()) {
                queue.entries.take(batch.snapshotSize).filter { it.conversationId in batch.settledChildren }
            } else queue.entries.filter { it.id in selected }
            if (delivered.isEmpty()) return@withLock
            queue.entries.removeAll(delivered.toSet())
            delivered.groupingBy { it.conversationId }.eachCount().forEach { (child, count) ->
                val left = (queue.holds[child] ?: 0) - minOf(count, batch.debts[child] ?: 0)
                if (left > 0) queue.holds[child] = left else queue.holds.remove(child)
            }
            for (entry in delivered) {
                if ((recordWritten || entry.id in wake) && queue.wakeIntents.none { it.id == entry.id }) {
                    queue.wakeIntents += SubAgentWakeIntent(entry.id, success = true,
                        state = if (entry.id in wake) SubAgentWakeState.PENDING else SubAgentWakeState.CLOSED,
                        childConversationId = entry.conversationId, writtenAt = System.currentTimeMillis())
                }
            }
            check(write(parent, queue)) { "Receipt acknowledgement failed" }
        }
    }

    // Consume only the permission to auto-start, never the provider acknowledgement.
    internal suspend fun beginSuccessTurn(parent: Uuid, ids: Set<String>): Boolean = withContext(dispatcher) {
        fileMutex.withLock {
            val queue = read(parent, strict = true)
            val ready = queue.wakeIntents.filter { it.success && !it.attempted &&
                it.state == SubAgentWakeState.PENDING && it.id in ids }
            if (ready.isEmpty() || ready.size != ids.size) return@withLock false
            queue.wakeIntents.replaceAll { if (it in ready) it.copy(attempted = true) else it }
            write(parent, queue)
        }
    }

    /** 取出异常/待审批提示；普通结果的可投递性完全不受影响 */
    internal suspend fun peekFailureNotices(parentConversationId: Uuid): SubAgentFailureNoticeBatch =
        withContext(dispatcher) {
            fileMutex.withLock {
                SubAgentFailureNoticeBatch(read(parentConversationId).failureNotices.toList())
            }
        }

    /** 可见节点落库只确认 failureNotices；绝不清除 wakeIntents。 */
    internal suspend fun commitFailureNotices(parentConversationId: Uuid, batch: SubAgentFailureNoticeBatch) =
        commitFailureNoticeIds(parentConversationId, batch.notices.map { Uuid.parse(it.id) }.toSet())

    internal suspend fun commitFailureNoticeIds(parentConversationId: Uuid, ids: Set<Uuid>) = withContext(dispatcher) {
        if (ids.isEmpty()) return@withContext
        fileMutex.withLock {
            val queue = read(parentConversationId)
            val stableIds = ids.mapTo(HashSet()) { it.toString() }
            queue.failureNotices.removeAll { it.id in stableIds }
            write(parentConversationId, queue)
            Unit
        }
    }

    internal suspend fun peekWakeIntents(parentConversationId: Uuid): SubAgentWakeBatch =
        withContext(dispatcher) {
            fileMutex.withLock {
                SubAgentWakeBatch(read(parentConversationId).wakeIntents.filter { it.state == SubAgentWakeState.PENDING })
            }
        }

    /** 首个有效 provider 输出后的按批确认；不包含在这批里的新到意图保持待触达。 */
    internal suspend fun commitWakeIntentIds(parentConversationId: Uuid, ids: Set<Uuid>) =
        settleWakeIntentIds(parentConversationId, ids, acknowledge = true)

    /**
     * 已纳入实际请求、但本回合以正常结束/失败/取消且没有有效输出时，关闭这次自动唤起。
     * 这不是把失联子任务判失败；只是禁止同一通知在普通回合结局后循环启动。
     */
    internal suspend fun discardWakeIntentIds(parentConversationId: Uuid, ids: Set<Uuid>) =
        settleWakeIntentIds(parentConversationId, ids, acknowledge = false)

    private suspend fun settleWakeIntentIds(parentConversationId: Uuid, ids: Set<Uuid>, acknowledge: Boolean) =
        withContext(dispatcher) {
            if (ids.isEmpty()) return@withContext
            fileMutex.withLock {
                val queue = read(parentConversationId)
                val stableIds = ids.mapTo(HashSet()) { it.toString() }
                val targetState = if (acknowledge) SubAgentWakeState.ACKNOWLEDGED else SubAgentWakeState.CLOSED
                val updated = queue.wakeIntents.map { intent ->
                    if (intent.id in stableIds && intent.state == SubAgentWakeState.PENDING) {
                        intent.copy(state = targetState,
                            outputAt = if (acknowledge && intent.success) System.currentTimeMillis() else null)
                    } else {
                        intent
                    }
                }
                if (updated != queue.wakeIntents) {
                    queue.wakeIntents.clear()
                    queue.wakeIntents += updated
                    write(parentConversationId, queue)
                }
                Unit
            }
        }

    /**
     * 每次进程启动最多给现存意图记一次恢复。计数先于启动落盘；再次被杀不会无限恢复。
     * 返回的批次仅用于观察/测试，调用方仍须在门卫与真实请求处重新取快照。
     */
    internal suspend fun markWakeRecovery(parentConversationId: Uuid): SubAgentWakeBatch =
        withContext(dispatcher) {
            fileMutex.withLock {
                val queue = read(parentConversationId)
                val recoverableIds = queue.wakeIntents.filter {
                    !it.success && it.state == SubAgentWakeState.PENDING && it.recoveryAttempts == 0
                }.mapTo(HashSet()) { it.id }
                val recovered = queue.wakeIntents.map { intent ->
                    if (intent.id in recoverableIds) {
                        intent.copy(recoveryAttempts = 1)
                    } else {
                        intent
                    }
                }
                if (recovered != queue.wakeIntents) {
                    queue.wakeIntents.clear()
                    queue.wakeIntents += recovered
                    write(parentConversationId, queue)
                }
                SubAgentWakeBatch(queue.wakeIntents.filter {
                    it.id in recoverableIds && it.state == SubAgentWakeState.PENDING
                })
            }
        }

    /** 会话被删除：这批结果已经没有接收方了 */
    suspend fun clear(conversationId: Uuid) = withContext(dispatcher) {
        fileMutex.withLock {
            file(conversationId).delete()
            changes.value++
            tempFile(conversationId).delete()
            Unit
        }
    }

    /** 还有待投递结果的会话 id；进程重启后按这个补投一次 */
    suspend fun listAll(): List<Uuid> = withContext(dispatcher) {
        root.listFiles().orEmpty()
            .asSequence()
            .filter { it.isFile && it.name.endsWith(RESULT_SUFFIX) }
            .mapNotNull { runCatching { Uuid.parse(it.name.removeSuffix(RESULT_SUFFIX)) }.getOrNull() }
            .toList()
    }

    private fun read(conversationId: Uuid, strict: Boolean = false): QueuedResults {
        val file = file(conversationId)
        if (strict && file.exists() && !file.isFile) error("Invalid receipt store")
        if (!file.isFile) return QueuedResults(mutableListOf(), mutableMapOf(), mutableListOf(), mutableListOf())
        val stored = runCatching {
            JsonInstant.decodeFromString(PendingSubAgentResults.serializer(), file.readText())
        }.onFailure {
            if (strict) throw IllegalStateException("Cannot verify previous child receipts; continuation refused.", it)
            // 解析失败意味着这一队结果一起没了，至少把丢掉的规模记下来
            Log.e(TAG, "read: dropping unreadable results of $conversationId (${file.length()} bytes)", it)
            file.delete()
        }.getOrNull() ?: return QueuedResults(mutableListOf(), mutableMapOf(), mutableListOf(), mutableListOf())

        val entries = stored.results.mapIndexed { index, text ->
            PendingSubAgentResult(
                id = stored.resultIds.getOrNull(index) ?: java.util.UUID.nameUUIDFromBytes(
                    "legacy:$conversationId:$index:$text".toByteArray()).toString(),
                conversationId = stored.conversationIds.getOrNull(index).orEmpty(),
                text = text,
            )
        }.toMutableList()
        // 只保留正的欠账；老文件没有这一列，等于全是 0
        val holds = stored.holds.filterValues { it > 0 }.toMutableMap()
        return QueuedResults(
            entries,
            holds,
            stored.failureNotices.toMutableList(),
            stored.wakeIntents.toMutableList(),
        )
    }

    private fun write(conversationId: Uuid, queue: QueuedResults): Boolean {
        if (queue.entries.isEmpty() && queue.holds.isEmpty() && queue.failureNotices.isEmpty() && queue.wakeIntents.isEmpty()) {
            val target = file(conversationId)
            tempFile(conversationId).delete()
            return (!target.exists() || target.delete()).also { if (it) changes.value++ }
        }
        val target = file(conversationId)
        return runCatching {
            val parent = target.parentFile
            if (parent != null && !parent.isDirectory) parent.mkdirs()
            val temp = tempFile(conversationId)
            temp.writeText(
                JsonInstant.encodeToString(
                    PendingSubAgentResults.serializer(),
                    PendingSubAgentResults(
                        resultIds = queue.entries.map { it.id },
                        results = queue.entries.map { it.text },
                        conversationIds = queue.entries.map { it.conversationId },
                        holds = queue.holds.toMap(),
                        failureNotices = queue.failureNotices.toList(),
                        wakeIntents = queue.wakeIntents.toList(),
                    ),
                )
            )
            // rename 是原子的：要么还是旧的一份完整结果，要么已经是新的
            check(temp.renameTo(target)) { "Receipt rename failed" }
            changes.value++
        }.onFailure {
            Log.e(TAG, "write: failed for $conversationId, ${queue.entries.size} result(s) not persisted", it)
        }.isSuccess
    }

    private fun file(conversationId: Uuid): File = File(root, "$conversationId$RESULT_SUFFIX")

    private fun tempFile(conversationId: Uuid): File = File(root, "$conversationId$RESULT_TEMP_SUFFIX")
}
