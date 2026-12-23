package org.coepoe.app.cepu.engine

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkRequest
import androidx.work.WorkerParameters
import androidx.work.await
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.coepoe.app.cepu.CepuApp
import org.coepoe.app.cepu.data.DeliveryLogDao
import org.coepoe.app.cepu.data.DeliveryLogEntity
import org.coepoe.app.cepu.data.DeliveryStatus
import org.coepoe.app.cepu.data.RuleConfig
import org.coepoe.app.cepu.data.SecretLostException
import org.coepoe.app.cepu.data.toConfig
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Delivers one log row. Delivery is at-least-once: a server that commits and then times out sees a repeat. */
class WebhookWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val app = applicationContext as CepuApp
    private val logs: DeliveryLogDao get() = app.db.deliveryLogs()

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val logId = inputData.getLong(LOG_ID, 0)
        try {
            deliver(logId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Full storage or a Keystore fault, for example. Returning a failure would strand the row as QUEUED.
            val name = e.javaClass.simpleName
            Log.e(TAG, "Delivery $logId failed unexpectedly: $name")
            if (runAttemptCount < MAX_UNEXPECTED_RETRIES) return@withContext Result.retry()
            logs.recordAttempt(logId, DeliveryStatus.FAILED, runAttemptCount + 1, error = "Unexpected error: $name")
            logs.find(logId)?.let { activeRule(it) }?.let { app.alertOnFailureStreak(it) }
            Result.success()
        }
    }

    private suspend fun deliver(logId: Long): Result {
        // A finished row means the process died after recording the result, so do not send it again.
        val log = logs.find(logId)?.takeIf { it.status == DeliveryStatus.QUEUED } ?: return Result.success()

        val slotReserved = inputData.getBoolean(SLOT_RESERVED, false) && runAttemptCount == 0
        val throttleMs = if (slotReserved) 0 else activeRule(log)?.action?.throttleMs ?: 0
        val wait = throttle.reserve(log.ruleId, throttleMs, SystemClock.elapsedRealtime())
        if (wait > maxWaitMs) {
            // Replaces this job, so nothing may follow.
            enqueue(app, log.id, wait, ExistingWorkPolicy.REPLACE)
            return Result.success()
        }
        delay(wait)

        // Read after the wait: the user may have disabled or corrected the rule in the meantime.
        val rule = activeRule(log)
        if (rule == null) {
            logs.recordAttempt(log.id, DeliveryStatus.SKIPPED, log.attempt, error = "Rule was deleted or disabled")
            return Result.success()
        }
        val request = try {
            buildRequest(rule, log, app.secrets::get)
        } catch (e: UndeliverableException) {
            return fail(rule, log, e.message)
        } catch (_: SecretLostException) {
            return fail(rule, log, SECRET_LOST)
        }
        return send(rule, log, request)
    }

    private suspend fun activeRule(log: DeliveryLogEntity): RuleConfig? =
        app.db.rules().find(log.ruleId)?.takeIf { it.enabled }?.toConfig()

    private suspend fun send(rule: RuleConfig, log: DeliveryLogEntity, request: Request): Result {
        val reply = app.http.send(rule, request)
        // Counted in the row, not by runAttemptCount, which also grows when the system stops a worker.
        val attempt = log.attempt + 1
        val outcome = classify(reply.httpCode)
        val status = when {
            outcome == Outcome.DELIVERED -> DeliveryStatus.SUCCESS
            outcome == Outcome.RETRY && attempt <= rule.action.maxRetries -> DeliveryStatus.QUEUED
            else -> DeliveryStatus.FAILED
        }
        // The server has answered, so a stopped worker must still record it or the webhook is sent twice.
        withContext(NonCancellable) {
            logs.recordAttempt(
                log.id, status, attempt, reply.httpCode, reply.latencyMs, reply.snippet, reply.error, app.keepContent,
            )
            if (status == DeliveryStatus.FAILED) app.alertOnFailureStreak(rule)
            if (status == DeliveryStatus.SUCCESS) app.clearFailureAlert(rule)
        }
        return if (status == DeliveryStatus.QUEUED) Result.retry() else Result.success()
    }

    private suspend fun fail(rule: RuleConfig, log: DeliveryLogEntity, error: String?): Result {
        logs.recordAttempt(log.id, DeliveryStatus.FAILED, log.attempt + 1, error = error)
        app.alertOnFailureStreak(rule)
        return Result.success()
    }

    companion object {
        private const val TAG = "WebhookWorker"
        private const val LOG_ID = "logId"
        private const val SLOT_RESERVED = "slotReserved"
        private const val MAX_UNEXPECTED_RETRIES = 10
        private val throttle = Throttle()

        /** Longer waits become a delayed job, because WorkManager stops a worker after 10 minutes. */
        @VisibleForTesting
        var maxWaitMs = 60_000L

        fun workName(logId: Long) = "delivery-$logId"

        /**
         * Returns once the job is stored. A [slotDelayMs] above 0 means its throttle slot is already taken.
         * shortcut: Doze can release several delayed jobs at once, unspaced; store slot times if servers mind.
         */
        suspend fun enqueue(
            context: Context,
            logId: Long,
            slotDelayMs: Long = 0,
            policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP,
        ) {
            // Unique per row, so two workers can never deliver the same one.
            WorkManager.getInstance(context).enqueueUniqueWork(
                workName(logId),
                policy,
                OneTimeWorkRequestBuilder<WebhookWorker>()
                    .setInputData(workDataOf(LOG_ID to logId, SLOT_RESERVED to (slotDelayMs > 0)))
                    .setInitialDelay(slotDelayMs, TimeUnit.MILLISECONDS)
                    .setConstraints(Constraints(requiredNetworkType = NetworkType.CONNECTED))
                    .setBackoffCriteria(
                        BackoffPolicy.EXPONENTIAL,
                        WorkRequest.MIN_BACKOFF_MILLIS,
                        TimeUnit.MILLISECONDS,
                    ).build(),
            ).await()
        }

        /** Sends a finished delivery again. Throws when it cannot be queued; the row is then FAILED again. */
        suspend fun retry(app: CepuApp, logId: Long) {
            if (app.db.deliveryLogs().requeue(logId) == 0) return
            try {
                // The finished job may not be stored as finished yet, and KEEP would then drop this one.
                enqueue(app, logId, policy = ExistingWorkPolicy.REPLACE)
            } catch (e: Exception) {
                app.db.deliveryLogs().recordAttempt(logId, DeliveryStatus.FAILED, 0, error = "Could not queue the retry")
                throw e
            }
        }

        /** Covers a process that died after storing a row and before storing its job. */
        suspend fun resumeQueued(app: CepuApp) {
            try {
                app.db.deliveryLogs().queuedIds().forEach { enqueue(app, it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Could not resume queued deliveries: ${e.javaClass.simpleName}")
            }
        }
    }
}

const val SECRET_LOST = "A secret could not be decrypted; enter it again"

/** [httpCode] is null and [error] is set when no response arrived. */
class Reply(val httpCode: Int?, val latencyMs: Long, val snippet: String?, val error: String?)

/** Once the server has answered, this returns the reply even if the caller was cancelled. */
suspend fun OkHttpClient.send(rule: RuleConfig, request: Request): Reply {
    val timeout = rule.action.timeoutSec.toLong()
    val client = newBuilder()
        .callTimeout(timeout, TimeUnit.SECONDS)
        .readTimeout(timeout, TimeUnit.SECONDS)
        .writeTimeout(timeout, TimeUnit.SECONDS)
        .build()
    val start = SystemClock.elapsedRealtime()
    var error: String? = null
    val response = try {
        client.newCall(request).await()
    } catch (e: IOException) {
        // Not e.message or the rendered host: both may hold a secret. The host in the template cannot.
        error = listOfNotNull(rule.action.url.toHttpUrlOrNull()?.host, e.javaClass.simpleName).joinToString(": ")
        null
    }
    val snippet = withContext(NonCancellable) { response?.use { it.snippet() } }
    return Reply(response?.code, SystemClock.elapsedRealtime() - start, snippet, error)
}

enum class Outcome { DELIVERED, RETRY, REJECTED }

/** [httpCode] is null when no response arrived. */
fun classify(httpCode: Int?): Outcome =
    when (httpCode) {
        in 200..299 -> Outcome.DELIVERED
        null, 408, 429, in 500..599 -> Outcome.RETRY
        else -> Outcome.REJECTED
    }

private const val SNIPPET_BYTES = 2048L

private fun Response.snippet(): String? =
    try {
        peekBody(SNIPPET_BYTES).string()
    } catch (_: IOException) {
        // The status line already decided the outcome; a broken body must not cause a resend.
        null
    }

private suspend fun Call.await(): Response =
    suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)

                override fun onResponse(call: Call, response: Response) =
                    continuation.resume(response) { _, unused, _ -> unused.close() }
            },
        )
    }
