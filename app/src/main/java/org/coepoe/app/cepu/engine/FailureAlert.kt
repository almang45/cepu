package org.coepoe.app.cepu.engine

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import org.coepoe.app.cepu.CepuApp
import org.coepoe.app.cepu.MainActivity
import org.coepoe.app.cepu.R
import org.coepoe.app.cepu.data.RuleConfig

private const val CHANNEL = "failures"
private const val MIN_STREAK = 3

fun CepuApp.clearFailureAlert(rule: RuleConfig) =
    getSystemService(NotificationManager::class.java).cancel(rule.id, 0)

/** One notification per rule; it needs the user's permission and does nothing without it. */
suspend fun CepuApp.alertOnFailureStreak(rule: RuleConfig) {
    val manager = getSystemService(NotificationManager::class.java)
    if (!manager.areNotificationsEnabled()) return
    val streak = db.deliveryLogs().failureStreak(rule.id)
    if (streak < MIN_STREAK) return
    manager.createNotificationChannel(
        NotificationChannel(CHANNEL, "Failed deliveries", NotificationManager.IMPORTANCE_DEFAULT),
    )
    val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
    val notification = Notification.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_mark)
        .setContentTitle("${rule.name} is failing")
        .setContentText("$streak deliveries in a row failed. See Logs.")
        .setContentIntent(open)
        .setAutoCancel(true)
        .setOnlyAlertOnce(true)
        .build()
    manager.notify(rule.id, 0, notification)
}
