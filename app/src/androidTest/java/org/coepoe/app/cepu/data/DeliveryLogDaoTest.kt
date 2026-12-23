package org.coepoe.app.cepu.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DeliveryLogDaoTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
    private val dao = db.deliveryLogs()

    private suspend fun insert(status: DeliveryStatus = DeliveryStatus.QUEUED, createdAt: Long = 0) =
        dao.insert(
            DeliveryLogEntity(
                eventId = "e", ruleId = "r", packageName = "p", appName = "App",
                title = "title", text = "text", postedAt = 0, status = status, createdAt = createdAt,
            ),
        )

    @After
    fun close() = db.close()

    @Test
    fun onlySuccessWithoutRetentionClearsTheContent() = runBlocking {
        val success = insert()
        val retained = insert()
        val failed = insert()
        dao.recordAttempt(success, DeliveryStatus.SUCCESS, attempt = 1, httpCode = 200, responseSnippet = "echo")
        dao.recordAttempt(retained, DeliveryStatus.SUCCESS, attempt = 1, responseSnippet = "x".repeat(600), keepPayload = true)
        dao.recordAttempt(failed, DeliveryStatus.FAILED, attempt = 1, error = "timeout")

        val cleared = checkNotNull(dao.find(success))
        assertNull(cleared.title)
        assertNull(cleared.text)
        assertNull(cleared.responseSnippet)
        assertEquals(512, dao.find(retained)?.responseSnippet?.length)
        assertEquals("title", dao.find(retained)?.title)
        assertEquals("text", dao.find(failed)?.text)
        assertEquals("timeout", dao.find(failed)?.error)
    }

    @Test
    fun pruneDropsOldAndExcessRowsAndKeepsQueuedLonger() = runBlocking {
        val orphaned = insert(createdAt = 0)
        val oldQueued = insert(createdAt = 1)
        val old = insert(DeliveryStatus.FAILED, createdAt = 2)
        val excess = insert(DeliveryStatus.SUCCESS, createdAt = 10)
        val newest = listOf(11L, 12L).map { insert(DeliveryStatus.SUCCESS, createdAt = it) }

        dao.prune(olderThan = 5, queuedOlderThan = 1, keepNewest = 2)

        val left = (listOf(orphaned, oldQueued, old, excess) + newest).filter { dao.find(it) != null }
        assertEquals(listOf(oldQueued) + newest, left)
    }
}
