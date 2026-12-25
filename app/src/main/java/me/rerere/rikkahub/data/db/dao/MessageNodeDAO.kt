package me.rerere.rikkahub.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow
import me.rerere.rikkahub.data.db.entity.MessageNodeEntity

data class AnswerCandidate(val id: String, val selectedIndex: Int)

@Dao
interface MessageNodeDAO {
    // 只投影候选节点，命中的文本可能来自未选分支或普通聊天，不能直接当作待回答。
    @Query(
        "SELECT id, select_index AS selectedIndex FROM message_node " +
            "WHERE conversation_id = :conversationId AND instr(messages, :toolName) > 0 " +
            "AND instr(messages, 'pending') > 0"
    )
    fun observeAnswerCandidates(conversationId: String, toolName: String): Flow<List<AnswerCandidate>>

    // SQLite substr 按字符切分，避免长节点超过 Android CursorWindow。
    @Query(
        "SELECT substr(messages, :start, :chunkSize) FROM message_node " +
            "WHERE id = :nodeId AND conversation_id = :conversationId AND select_index = :selectedIndex"
    )
    suspend fun answerChunk(
        conversationId: String, nodeId: String, selectedIndex: Int, start: Int, chunkSize: Int
    ): String?

    // 使用与 messages 相同的 JSON 编码，保守保留所有分支中出现的 URL。
    @Query("SELECT EXISTS(SELECT 1 FROM message_node WHERE instr(messages, :encodedFileUrl) > 0)")
    suspend fun hasFileReference(encodedFileUrl: String): Boolean

    @Query("SELECT * FROM message_node WHERE conversation_id = :conversationId ORDER BY node_index ASC")
    suspend fun getNodesOfConversation(conversationId: String): List<MessageNodeEntity>

    @Query(
        "SELECT * FROM message_node WHERE conversation_id = :conversationId " +
            "ORDER BY node_index ASC LIMIT :limit OFFSET :offset"
    )
    suspend fun getNodesOfConversationPaged(
        conversationId: String,
        limit: Int,
        offset: Int
    ): List<MessageNodeEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(nodes: List<MessageNodeEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(node: MessageNodeEntity)

    @Update
    suspend fun update(node: MessageNodeEntity)

    @Query("DELETE FROM message_node WHERE conversation_id = :conversationId")
    suspend fun deleteByConversation(conversationId: String)

    @Query("DELETE FROM message_node WHERE id = :nodeId")
    suspend fun deleteById(nodeId: String)

    // 消息节点数（重新生成的分支不另算）
    @Query("SELECT COUNT(*) FROM message_node")
    suspend fun countAll(): Int
}
