package org.coepoe.app.cepu.engine

import android.app.NotificationManager
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import org.coepoe.app.cepu.CepuApp
import org.coepoe.app.cepu.LocalHttpsServer
import org.coepoe.app.cepu.data.ActionConfig
import org.coepoe.app.cepu.data.DeliveryLogEntity
import org.coepoe.app.cepu.data.DeliveryStatus
import org.coepoe.app.cepu.data.MatchConfig
import org.coepoe.app.cepu.data.RuleConfig
import org.coepoe.app.cepu.data.toEntity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/** Runs the real listener, database and WorkManager against a local HTTPS server. */
@RunWith(AndroidJUnit4::class)
class DeliveryTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as CepuApp
    private val listener = "${app.packageName}/${WatcherListenerService::class.java.name}"
    private val originalMaxWait = WebhookWorker.maxWaitMs

    @get:Rule
    val local = LocalHttpsServer(app)
    private val server get() = local.server

    private fun shell(command: String) =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .use { String(it.readBytes()) }

    // Posted by com.android.shell. The command is split on spaces without a shell, so quotes arrive as typed.
    private fun post(tag: String, text: String) = shell("cmd notification post -t Transfer $tag $text")

    private fun rule(id: String = "test", action: ActionConfig.() -> ActionConfig = { this }) =
        RuleConfig(
            id = id,
            name = id,
            match = MatchConfig(listOf("com.android.shell"), textRegex = "Rp"),
            action = ActionConfig(
                url = server.url("/hook").toString(),
                headers = mapOf("Content-Type" to "application/json", "X-Key" to "{{secret.TEST_KEY}}"),
                bodyTemplate = """{"title":"{{title}}","text":"{{text}}","id":"{{eventId}}"}""",
            ).action(),
        )

    private fun save(rule: RuleConfig) = runBlocking { app.db.rules().upsert(listOf(rule.toEntity(0))) }

    /** Queues a delivery without going through the listener. */
    private fun enqueue(ruleId: String = "test"): Long = runBlocking {
        val log = DeliveryLogEntity(
            eventId = "e", ruleId = ruleId, packageName = "p", appName = "App",
            title = "t", text = "x", postedAt = 0, createdAt = System.currentTimeMillis(),
        )
        app.db.deliveryLogs().insert(log).also { WebhookWorker.enqueue(app, it) }
    }

    private fun awaitStatus(id: Long, status: DeliveryStatus): DeliveryLogEntity {
        val deadline = SystemClock.elapsedRealtime() + 30_000
        while (true) {
            val log = checkNotNull(runBlocking { app.db.deliveryLogs().find(id) })
            if (log.status == status) return log
            check(SystemClock.elapsedRealtime() < deadline) { "Expected $status but was $log" }
            SystemClock.sleep(100)
        }
    }

    private fun takeRequest(seconds: Long = 30) = local.takeRequest(seconds)

    private fun RecordedRequest.json(key: String) =
        Json.parseToJsonElement(checkNotNull(body).utf8()).jsonObject.getValue(key).jsonPrimitive.content

    private fun ok() = local.ok()

    @Before
    fun start() {
        app.secrets.put("TEST_KEY", "s3cret")
        shell("cmd notification allow_listener $listener")
    }

    @After
    fun stop() {
        shell("cmd connectivity airplane-mode disable")
        shell("cmd notification disallow_listener $listener")
        WebhookWorker.maxWaitMs = originalMaxWait
        app.secrets.delete("TEST_KEY")
        runBlocking { listOf("test", "other").forEach { app.db.rules().delete(it) } }
        // Logs outlive their rule, and old rows would count towards a failure streak.
        app.db.openHelper.writableDatabase.execSQL("DELETE FROM delivery_logs")
    }

    @Test
    fun notificationReachesTheServerOnce() {
        save(rule())
        ok()
        val tag = "t${System.nanoTime()}"
        SystemClock.sleep(2_000) // The system binds the listener asynchronously.
        post(tag, "ignored")
        post(tag, "Rp10\"000\"\\n")

        val request = checkNotNull(takeRequest())
        assertEquals("Transfer", request.json("title"))
        assertEquals("Rp10\"000\"\\n", request.json("text"))
        assertEquals("s3cret", request.headers["X-Key"])
        assertNull(takeRequest(seconds = 3))
    }

    @Test
    fun repostOfTheSameNotificationIsNotForwarded() {
        save(rule())
        repeat(2) { ok() }
        val tag = "t${System.nanoTime()}"
        SystemClock.sleep(2_000)
        post(tag, "Rp1")
        checkNotNull(takeRequest())
        // A snoozed notification comes back with the same key, time and content.
        val key = shell("cmd notification list").lines().single { tag in it }.trim()
        shell("cmd notification snooze --for 3000 $key")
        awaitListed(tag, listed = false)
        awaitListed(tag, listed = true)
        assertNull(takeRequest(seconds = 3))
    }

    private fun awaitListed(tag: String, listed: Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (tag in shell("cmd notification list") != listed) {
            check(SystemClock.elapsedRealtime() < deadline) { "Expected listed=$listed for $tag" }
            SystemClock.sleep(200)
        }
    }

    @Test
    fun deliveryWaitsForTheNetwork() {
        save(rule())
        ok()
        shell("cmd connectivity airplane-mode enable")
        SystemClock.sleep(3_000)
        val id = enqueue()
        assertNull(takeRequest(seconds = 5))
        awaitStatus(id, DeliveryStatus.QUEUED)

        shell("cmd connectivity airplane-mode disable")
        assertNotNull(takeRequest(seconds = 60))
        assertNull(awaitStatus(id, DeliveryStatus.SUCCESS).text)
    }

    @Test
    fun serverErrorIsRetriedThenSucceeds() {
        save(rule())
        server.enqueue(MockResponse(code = 503))
        ok()
        val log = awaitStatus(enqueue(), DeliveryStatus.SUCCESS)
        assertEquals(2, log.attempt)
        assertNull(log.responseSnippet)
    }

    @Test
    fun permanentFailuresAreNotRetried() {
        save(rule())
        server.enqueue(MockResponse(code = 400, body = "bad"))
        val rejected = awaitStatus(enqueue(), DeliveryStatus.FAILED)
        assertEquals(400 to "bad", rejected.httpCode to rejected.responseSnippet)
        assertEquals("x", rejected.text)

        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", server.url("/other")).build())
        assertEquals(302, awaitStatus(enqueue(), DeliveryStatus.FAILED).httpCode)

        save(rule("other") { copy(headers = mapOf("X" to "{{secret.NOT_SET}}"), bodyTemplate = null) })
        assertEquals("Secret NOT_SET is not set", awaitStatus(enqueue("other"), DeliveryStatus.FAILED).error)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun connectionErrorNamesOnlyTheHost() {
        save(rule { copy(url = "https://localhost:1/{{secret.TEST_KEY}}", maxRetries = 0) })
        val log = awaitStatus(enqueue(), DeliveryStatus.FAILED)
        assertEquals("localhost: ConnectException", log.error)
    }

    @Test
    fun disabledOrDeletedRuleIsSkipped() {
        save(rule().copy(enabled = false))
        awaitStatus(enqueue(), DeliveryStatus.SKIPPED)
        awaitStatus(enqueue("never-existed"), DeliveryStatus.SKIPPED)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun throttledDeliveriesAreSpacedNotDropped() {
        save(rule { copy(throttleMs = 1_500) })
        repeat(3) { ok() }
        val ids = List(3) { enqueue() }
        checkNotNull(takeRequest())
        val first = SystemClock.elapsedRealtime()
        repeat(2) { checkNotNull(takeRequest()) }
        val elapsed = SystemClock.elapsedRealtime() - first
        check(elapsed >= 2_500) { "Three deliveries took only $elapsed ms" }
        ids.forEach { awaitStatus(it, DeliveryStatus.SUCCESS) }
    }

    @Test
    fun longWaitsBecomeDelayedJobsThatDeliverOnce() {
        WebhookWorker.maxWaitMs = 0
        save(rule { copy(throttleMs = 1_500) })
        repeat(4) { ok() }
        val ids = List(3) { enqueue() }
        ids.forEach { assertEquals(1, awaitStatus(it, DeliveryStatus.SUCCESS).attempt) }
        SystemClock.sleep(3_000)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun disablingARuleStopsADeliveryThatWaitsForItsSlot() {
        save(rule { copy(throttleMs = 5_000) })
        repeat(2) { ok() }
        awaitStatus(enqueue(), DeliveryStatus.SUCCESS)
        val waiting = enqueue()
        SystemClock.sleep(1_000)
        save(rule().copy(enabled = false))
        awaitStatus(waiting, DeliveryStatus.SKIPPED)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun answerIsRecordedWhenTheWorkerIsStopped() {
        save(rule())
        server.enqueue(MockResponse.Builder().body("ok").bodyDelay(3, TimeUnit.SECONDS).build())
        val id = enqueue()
        checkNotNull(takeRequest())
        SystemClock.sleep(1_000)
        WorkManager.getInstance(app).cancelUniqueWork(WebhookWorker.workName(id))
        SystemClock.sleep(500)
        assertEquals(DeliveryStatus.QUEUED, runBlocking { app.db.deliveryLogs().find(id) }?.status)
        awaitStatus(id, DeliveryStatus.SUCCESS)
    }

    @Test
    fun unexpectedErrorIsRetried() {
        save(rule())
        ok()
        val log = DeliveryLogEntity(
            eventId = "e", ruleId = "test", packageName = "p", appName = "App",
            title = "t", text = "x", postedAt = 0, createdAt = System.currentTimeMillis(),
        )
        val id = runBlocking { app.db.deliveryLogs().insert(log) }
        fun setStatus(value: String) =
            app.db.openHelper.writableDatabase.execSQL("UPDATE delivery_logs SET status = '$value' WHERE id = $id")
        setStatus("BROKEN") // Reading the row now throws.
        runBlocking { WebhookWorker.enqueue(app, id) }
        assertNull(takeRequest(seconds = 3))
        setStatus("QUEUED")
        awaitStatus(id, DeliveryStatus.SUCCESS)
    }

    @Test
    fun threeFailuresInARowRaiseAnAlertUntilTheNextSuccess() {
        shell("pm grant ${app.packageName} android.permission.POST_NOTIFICATIONS")
        val manager = app.getSystemService(NotificationManager::class.java)
        save(rule())
        fun fail() {
            server.enqueue(MockResponse(code = 400))
            awaitStatus(enqueue(), DeliveryStatus.FAILED)
        }
        repeat(2) { fail() }
        SystemClock.sleep(500)
        assertEquals(0, manager.activeNotifications.size)
        repeat(2) { fail() }
        SystemClock.sleep(500)
        assertEquals(listOf("test"), manager.activeNotifications.map { it.tag })
        ok()
        awaitStatus(enqueue(), DeliveryStatus.SUCCESS)
        SystemClock.sleep(500)
        assertEquals(0, manager.activeNotifications.size)
    }

    @Test
    fun deliveredContentIsKeptOnlyWithTheSwitchOn() {
        save(rule())
        repeat(2) { ok() }
        app.keepContent = true
        val kept = awaitStatus(enqueue(), DeliveryStatus.SUCCESS)
        app.keepContent = false
        assertEquals("x" to "ok", kept.text to kept.responseSnippet)
        val erased = awaitStatus(enqueue(), DeliveryStatus.SUCCESS)
        assertEquals(null to null, erased.text to erased.responseSnippet)
    }

    @Test
    fun aRowWithoutAJobIsResumed() {
        save(rule())
        ok()
        val id = runBlocking {
            app.db.deliveryLogs().insert(
                DeliveryLogEntity(
                    eventId = "e", ruleId = "test", packageName = "p", appName = "App",
                    title = "t", text = "x", postedAt = 0, createdAt = System.currentTimeMillis(),
                ),
            )
        }
        runBlocking { WebhookWorker.resumeQueued(app) }
        awaitStatus(id, DeliveryStatus.SUCCESS)
    }
}
