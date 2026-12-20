package me.rerere.rikkahub.data.sync

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.utils.JsonInstant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.uuid.Uuid

@RunWith(AndroidJUnit4::class)
class RecoveryProofSnapshotTest {
    @Test fun distinguishStaleBodyBranchChangeAndMissingNode() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("proof-", ".db", context.cacheDir)
        val chat = Uuid.random().toString()
        val reply = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(UIMessagePart.Text("完成")))
        val other = reply.copy(id = Uuid.random())
        val node = MessageNode(messages = listOf(other, reply), selectIndex = 1)
        val proof = RecoveryProof(chat, reply.id.toString(), node)
        fun write(row: MessageNode) {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
                db.execSQL("CREATE TABLE IF NOT EXISTS message_node(id TEXT PRIMARY KEY, conversation_id TEXT, select_index INTEGER, messages TEXT)")
                db.execSQL("INSERT OR REPLACE INTO message_node VALUES(?,?,?,?)", arrayOf(
                    row.id.toString(), chat, row.selectIndex, JsonInstant.encodeToString(row.messages)))
            }
        }
        fun reject(expectedStage: String) {
            val error = runCatching { proof.validate(context, file) }.exceptionOrNull()
            assertTrue(error is IllegalStateException)
            assertEquals(expectedStage, proof.stage)
        }
        try {
            write(node.copy(id = Uuid.random()))
            reject("定位回复节点")
            write(node.copy(selectIndex = 0))
            reject("核对回复分支")
            val stale = reply.copy(parts = listOf(UIMessagePart.Text("尚未完成")))
            write(node.copy(messages = listOf(other, stale)))
            reject("核对回复节点内容")
            write(node)
            proof.validate(context, file)
        } finally {
            SQLiteDatabase.deleteDatabase(file)
        }
    }
}
