package org.coepoe.app.cepu.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.text.format.DateUtils
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.net.toUri
import org.coepoe.app.cepu.CepuApp
import org.coepoe.app.cepu.data.DeliveryStatus
import org.coepoe.app.cepu.engine.WatcherListenerService

@Composable
fun StatusScreen(app: CepuApp, resumes: Int) {
    val context = LocalContext.current
    val since = remember(resumes) { System.currentTimeMillis() - DateUtils.DAY_IN_MILLIS }
    val rules by app.activeRules.collectAsState()
    val delivered by remember(since) { app.db.deliveryLogs().observeCount(DeliveryStatus.SUCCESS, since) }
        .collectAsState(0)
    val failed by remember(since) { app.db.deliveryLogs().observeCount(DeliveryStatus.FAILED, since) }
        .collectAsState(0)
    val listenerOn = remember(resumes) {
        app.packageName in NotificationManagerCompat.getEnabledListenerPackages(app)
    }
    val batteryExempt = remember(resumes) {
        app.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(app.packageName)
    }

    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Heading("Notification access: " + if (listenerOn) "on" else "off")
        if (listenerOn) {
            Text("Last notification: " + remember(resumes) { app.lastEvent() })
        } else {
            Text("Cepu cannot read notifications until you allow it.")
            Button(onClick = { context.open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }) {
                Text("Allow notification access")
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Text(
                    "If the switch is greyed out: open App info, tap the three-dot menu, choose " +
                        "\"Allow restricted settings\", then try again.",
                )
                OutlinedButton(
                    onClick = {
                        context.open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app.packageUri()))
                    },
                ) { Text("Open App info") }
            }
        }

        Heading("Battery optimization: " + if (batteryExempt) "off for Cepu" else "still on")
        if (!batteryExempt) {
            Text("Required: with it on, Android delays deliveries and may stop Cepu.")
            Button(onClick = { context.open(batteryExemptionIntent(app)) }) { Text("Turn off for Cepu") }
        }

        FailureAlerts(app, resumes)

        Heading("Deliveries")
        Text("Active rules: ${rules?.size ?: "…"}")
        Text("Last 24 hours: $delivered OK, $failed failed")
    }
}

@Composable
private fun FailureAlerts(app: CepuApp, resumes: Int) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    var allowed by remember(resumes) {
        val state = app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
        mutableStateOf(state == PackageManager.PERMISSION_GRANTED)
    }
    val activity = LocalActivity.current
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = it
        // After a final refusal Android no longer asks, so only the settings screen is left.
        if (!it && activity?.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) == false) {
            activity.open(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, app.packageName),
            )
        }
    }
    Heading("Failure alerts: " + if (allowed) "on" else "off")
    if (!allowed) {
        Text("Optional: get a notification when a rule fails three times in a row.")
        OutlinedButton(onClick = { request.launch(Manifest.permission.POST_NOTIFICATIONS) }) { Text("Allow alerts") }
    }
}

@Composable
private fun Heading(text: String) =
    Text(
        text,
        Modifier.padding(top = 8.dp).semantics { heading() },
        style = MaterialTheme.typography.titleMedium,
    )

private fun Context.open(intent: Intent) = orToast { startActivity(intent) }

private fun Context.packageUri(): Uri = "package:$packageName".toUri()

// Play policy restricts this dialog; Cepu is sideloaded, and forwarding is its only job.
@SuppressLint("BatteryLife")
private fun batteryExemptionIntent(context: Context) =
    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, context.packageUri())

private fun Context.lastEvent(): CharSequence {
    val at = getSharedPreferences(WatcherListenerService.HEALTH_PREFS, Context.MODE_PRIVATE)
        .getLong(WatcherListenerService.LAST_EVENT_AT, 0)
    return if (at == 0L) "none yet" else DateUtils.getRelativeTimeSpanString(at)
}
