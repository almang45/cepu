package org.coepoe.app.cepu.engine

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.BadParcelableException
import android.os.Bundle
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.content.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.coepoe.app.cepu.CepuApp
import org.coepoe.app.cepu.data.DeliveryLogEntity
import java.util.UUID

class WatcherListenerService : NotificationListenerService() {
    private val app get() = application as CepuApp
    private val deduper = NotificationDeduper()

    override fun onListenerConnected() = recordHealth(LISTENER_CONNECTED_AT)

    override fun onListenerDisconnected() = requestRebind(ComponentName(this, WatcherListenerService::class.java))

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val notification = sbn.notification
        // Own notifications would loop: a failure alert could trigger another delivery.
        if (sbn.packageName == packageName || notification.flags and IGNORED_FLAGS != 0) return
        val (title, text) = try {
            notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty() to
                notification.extras.longestText()
        } catch (_: BadParcelableException) {
            // The extras hold a class that only the posting app has.
            Log.w(TAG, "Skipped an unreadable notification from ${sbn.packageName}")
            return
        }
        if (deduper.seen(sbn.key, notification.`when`, title, text, SystemClock.elapsedRealtime())) return
        recordHealth(LAST_EVENT_AT)
        app.scope.launch { queue(sbn.packageName, title, text, sbn.postTime) }
    }

    private suspend fun queue(source: String, title: String, text: String, postedAt: Long) {
        val matching = app.activeRules.filterNotNull().first().filter { it.matches(source, title, text) }
        if (matching.isEmpty()) return
        val eventId = UUID.randomUUID().toString()
        val appName = appLabel(source)
        matching.forEach {
            val log = DeliveryLogEntity(
                eventId = eventId,
                ruleId = it.rule.id,
                packageName = source,
                appName = appName,
                title = title,
                text = text,
                postedAt = postedAt,
                createdAt = System.currentTimeMillis(),
            )
            try {
                WebhookWorker.enqueue(app, app.db.deliveryLogs().insert(log))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Full storage, for example. One rule's failure must not stop the others or the app.
                Log.e(TAG, "Could not queue a delivery for rule ${it.rule.id}: ${e.javaClass.simpleName}")
            }
        }
    }

    private fun appLabel(source: String): String =
        try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(source, 0)).toString()
        } catch (_: PackageManager.NameNotFoundException) {
            // Apps without a launcher icon are not visible to us.
            source
        }

    private fun recordHealth(key: String) =
        getSharedPreferences(HEALTH_PREFS, Context.MODE_PRIVATE).edit { putLong(key, System.currentTimeMillis()) }

    companion object {
        const val HEALTH_PREFS = "listener_health"
        const val LAST_EVENT_AT = "lastEventAt"
        const val LISTENER_CONNECTED_AT = "listenerConnectedAt"
        private const val TAG = "WatcherListener"
        private const val IGNORED_FLAGS = Notification.FLAG_ONGOING_EVENT or Notification.FLAG_GROUP_SUMMARY
    }
}

/** Expanded text if there is any, else the short text, else the newest chat message. */
@Suppress("DEPRECATION") // The typed getParcelableArray needs API 33.
private fun Bundle.longestText(): String =
    sequenceOf(
        getCharSequence(Notification.EXTRA_BIG_TEXT),
        getCharSequence(Notification.EXTRA_TEXT),
        (getParcelableArray(Notification.EXTRA_MESSAGES)?.lastOrNull() as? Bundle)?.getCharSequence("text"),
    ).firstOrNull { !it.isNullOrBlank() }?.toString().orEmpty()
