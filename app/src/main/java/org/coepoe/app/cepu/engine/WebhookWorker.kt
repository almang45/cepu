package org.coepoe.app.cepu.engine

import android.content.Context
import android.os.SystemClock
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkRequest
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import org.coepoe.app.cepu.CepuApp
import org.coepoe.app.cepu.data.DeliveryLogDao
import org.coepoe.app.cepu.data.DeliveryLogEntity
import org.coepoe.app.cepu.data.DeliveryStatus
import org.coepoe.app.cepu.data.RuleConfig
import org.coepoe.app.cepu.data.toConfig
import java.io.IOException
import java.security.GeneralSecurityException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Delivers one log row. Delivery is at-least-once: a server that commits and then times out sees a repeat. */
class WebhookWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val app = applicationContext as CepuApp
    private val logs: DeliveryLogDao get() = app.db.deliveryLogs()

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        // A finished row means the process died after recording the result, so do not send it again.
        val log = logs.find(inputData.getLong(LOG_ID, 0))?.takeIf { it.status == DeliveryStatus.QUEUED }
            ?: return@withContext Result.success()
        val rule = app.db.rules().find(log.ruleId)?.takeIf { it.enabled }?.toConfig()
        if (rule == null) {
            logs.recordAttempt(log.id, DeliveryStatus.SKIPPED, log.attempt, error = "Rule was deleted or disabled")
            return@withContext Result.success()
        }
        val request = try {
            buildRequest(rule, log, app.secrets::get)
        } catch (e: UndeliverableException) {
            return@withContext fail(log, e.message)
        } catch (_: GeneralSecurityException) {
            return@withContext fail(log, "A secret could not be decrypted; enter it again")
        }

        val wait = throttle.reserve(rule.id, rule.action.throttleMs, SystemClock.elapsedRealtime(), MAX_WAIT_MS)
        if (wait > MAX_WAIT_MS) {
            // Waiting here could pass WorkManager's 10-minute limit when many deliveries are queued.
            enqueue(app, log.id, wait)
            return@withContext Result.success()
        }
        delay(wait)
        send(rule, log, request)
    }

    private suspend fun send(rule: RuleConfig, log: DeliveryLogEntity, request: Request): Result {
        val timeout = rule.action.timeoutSec.toLong()
        val client = app.http.newBuilder()
            .callTimeout(timeout, TimeUnit.SECONDS)
            .readTimeout(timeout, TimeUnit.SECONDS)
            .writeTimeout(timeout, TimeUnit.SECONDS)
            .build()
        val start = SystemClock.elapsedRealtime()
        var httpCode: Int? = null
        var snippet: String? = null
        var error: String? = null
        try {
            client.newCall(request).await().use {
                httpCode = it.code
                snippet = it.snippet()
            }
        } catch (e: IOException) {
            // Not e.message: it may quote the URL, and the URL may hold a token.
            error = "${request.url.host}: ${e.javaClass.simpleName}"
        }
        // Counted in the row, not by runAttemptCount, which also grows when the system stops a worker.
        val attempt = log.attempt + 1
        val outcome = classify(httpCode)
        val status = when {
            outcome == Outcome.DELIVERED -> DeliveryStatus.SUCCESS
            outcome == Outcome.RETRY && attempt <= rule.action.maxRetries -> DeliveryStatus.QUEUED
            else -> DeliveryStatus.FAILED
        }
        val latencyMs = SystemClock.elapsedRealtime() - start
        logs.recordAttempt(log.id, status, attempt, httpCode, latencyMs, snippet, error)
        return if (status == DeliveryStatus.QUEUED) Result.retry() else Result.success()
    }

    private suspend fun fail(log: DeliveryLogEntity, error: String?): Result {
        logs.recordAttempt(log.id, DeliveryStatus.FAILED, log.attempt + 1, error = error)
        return Result.success()
    }

    companion object {
        private const val LOG_ID = "logId"

        // At least the largest throttleMs a rule may have, so one delivery always fits.
        private const val MAX_WAIT_MS = 60_000L
        private val throttle = Throttle()

        fun enqueue(context: Context, logId: Long, delayMs: Long = 0) {
            WorkManager.getInstance(context).enqueue(
                OneTimeWorkRequestBuilder<WebhookWorker>()
                    .setInputData(workDataOf(LOG_ID to logId))
                    .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                    .setConstraints(Constraints(requiredNetworkType = NetworkType.CONNECTED))
                    .setBackoffCriteria(
                        BackoffPolicy.EXPONENTIAL,
                        WorkRequest.MIN_BACKOFF_MILLIS,
                        TimeUnit.MILLISECONDS,
                    ).build(),
            )
        }
    }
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
