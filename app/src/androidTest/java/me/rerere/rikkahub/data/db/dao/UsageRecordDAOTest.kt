package me.rerere.rikkahub.data.db.dao

import androidx.room.Room
import androidx.room.withTransaction
import kotlin.uuid.Uuid
import me.rerere.rikkahub.data.db.entity.ConversationEntity
import me.rerere.rikkahub.data.repository.writeFolderRows
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.requery.android.database.sqlite.RequerySQLiteOpenHelperFactory
import kotlinx.coroutines.runBlocking
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.data.db.entity.UsageRecordEntity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDateTime
import java.time.ZoneId

@RunWith(AndroidJUnit4::class)
class UsageRecordDAOTest {
    private lateinit var database: AppDatabase
    private lateinit var dao: UsageRecordDAO

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            InstrumentationRegistry.getInstrumentation().targetContext,
            AppDatabase::class.java,
        ).openHelperFactory(RequerySQLiteOpenHelperFactory()).build()
        dao = database.usageRecordDao()
    }

    @Test
    fun folderBatchRollsBackCreationAndEarlierRowsOnSecondOwnerMismatch() = runBlocking {
        val owner = Uuid.random()
        val first = Uuid.random()
        val second = Uuid.random()
        val dao = database.conversationDao()
        val folders = me.rerere.rikkahub.data.repository.FolderRepository(database.folderDao(), dao)
        val row = ConversationEntity(first.toString(), owner.toString(), "draft", "[]", 1L, 2L, "[]", true,
            todos = "preserve", workspaceCwd = "preserve")
        dao.insert(row)
        dao.insert(row.copy(id = second.toString(), assistantId = Uuid.random().toString()))
        val failure = runCatching {
            database.withTransaction {
                val target = folders.createFolder(owner, "New")
                database.writeFolderRows(linkedMapOf(first to null, second to null), owner, target.id)
            }
        }
        assertEquals(true, failure.exceptionOrNull() is IllegalStateException)
        assertEquals(emptyList<Any>(), database.folderDao().getAll())
        assertEquals(row, dao.getConversationById(row.id))
        val target = folders.createFolder(owner, "New")
        database.withTransaction { database.writeFolderRows(mapOf(first to null), owner, target.id) }
        assertEquals(row.copy(folderId = target.id.toString()), dao.getConversationById(row.id))
        database.withTransaction { database.writeFolderRows(mapOf(first to target.id), owner, null) }
        assertEquals(row, dao.getConversationById(row.id))
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun requestsAreCountedPerLocalDayForTheSourceSinceTheStart() = runBlocking {
        insert("2026-08-11T23:00:00", "CHAT")
        insert("2026-08-12T00:30:00", "CHAT")
        insert("2026-08-12T23:59:00", "CHAT")
        insert("2026-08-12T12:00:00", "TITLE")
        insert("2026-08-13T08:00:00", "CHAT")

        val counts = dao.getRequestCountPerDay("CHAT", epochMillis("2026-08-12T00:00:00"))

        assertEquals(mapOf("2026-08-12" to 2, "2026-08-13" to 1), counts.associate { it.day to it.count })
    }

    private suspend fun insert(localDateTime: String, source: String) {
        dao.insert(
            UsageRecordEntity(
                createdAt = epochMillis(localDateTime),
                source = source,
                providerId = null,
                modelId = null,
                modelName = null,
                assistantId = null,
                conversationId = null,
                promptTokens = 10,
                completionTokens = 1,
                cachedTokens = 0,
            )
        )
    }

    private fun epochMillis(localDateTime: String): Long =
        LocalDateTime.parse(localDateTime).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
}
