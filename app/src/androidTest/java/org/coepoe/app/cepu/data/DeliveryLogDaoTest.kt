package org.coepoe.app.cepu.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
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

    @Test
    fun onlyFinishedFailuresCanBeRequeued() = runBlocking {
        val failed = insert()
        dao.recordAttempt(failed, DeliveryStatus.FAILED, attempt = 6, httpCode = 500, responseSnippet = "x", error = "e")
        val delivered = insert(DeliveryStatus.SUCCESS)

        assertEquals(listOf(1, 1, 0, 0), listOf(failed, insert(DeliveryStatus.SKIPPED), delivered, insert()).map { dao.requeue(it) })
        val row = checkNotNull(dao.find(failed))
        assertEquals(DeliveryStatus.QUEUED to 0, row.status to row.attempt)
        assertEquals(listOf(null, null, null), listOf(row.httpCode, row.responseSnippet, row.error))
        assertEquals("text", row.text)
    }

    @Test
    fun countsFailuresSinceTheLastSuccess() = runBlocking {
        assertEquals(0, dao.failureStreak("r"))
        listOf(DeliveryStatus.FAILED, DeliveryStatus.SUCCESS, DeliveryStatus.FAILED, DeliveryStatus.SKIPPED, DeliveryStatus.FAILED)
            .forEach { insert(it) }
        assertEquals(2, dao.failureStreak("r"))
        assertEquals(0, dao.failureStreak("other"))
        assertEquals(3, dao.observeRecent(failedOnly = true).first().size)
        assertEquals(1, dao.observeCount(DeliveryStatus.SUCCESS, since = 0).first())
    }

    @Test
    fun clearingDeliveredContentLeavesFailuresAlone() = runBlocking {
        val delivered = insert()
        dao.recordAttempt(delivered, DeliveryStatus.SUCCESS, attempt = 1, responseSnippet = "echo", keepPayload = true)
        val failed = insert(DeliveryStatus.FAILED)

        dao.clearDeliveredContent()

        val row = checkNotNull(dao.find(delivered))
        assertEquals(listOf(null, null, null), listOf(row.title, row.text, row.responseSnippet))
        assertEquals("text", dao.find(failed)?.text)
    }
}
