package org.coepoe.app.cepu.data

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import org.coepoe.app.cepu.CepuApp
import java.util.concurrent.TimeUnit

class PruneLogsWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val now = System.currentTimeMillis()
        (applicationContext as CepuApp).db.deliveryLogs().prune(
            olderThan = now - TimeUnit.DAYS.toMillis(MAX_AGE_DAYS),
            queuedOlderThan = now - TimeUnit.DAYS.toMillis(MAX_QUEUED_AGE_DAYS),
            keepNewest = MAX_ROWS,
        )
        return Result.success()
    }

    companion object {
        private const val MAX_AGE_DAYS = 7L

        // Catches rows whose worker was lost, so bank text does not stay on the device forever.
        private const val MAX_QUEUED_AGE_DAYS = 30L
        private const val MAX_ROWS = 500

        fun schedule(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                "prune-delivery-logs",
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<PruneLogsWorker>(1, TimeUnit.DAYS).build(),
            )
        }
    }
}
