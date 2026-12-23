package org.coepoe.app.cepu

import android.app.Application
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import org.coepoe.app.cepu.data.AppDatabase
import org.coepoe.app.cepu.data.ConfigBackupManager
import org.coepoe.app.cepu.data.PruneLogsWorker
import org.coepoe.app.cepu.data.SecretStore
import org.coepoe.app.cepu.data.toConfig
import org.coepoe.app.cepu.engine.RuleMatcher
import org.coepoe.app.cepu.engine.WebhookWorker

class CepuApp : Application() {
    val db: AppDatabase by lazy { AppDatabase.open(this) }
    val secrets: SecretStore by lazy { SecretStore(this) }

    val config: ConfigBackupManager by lazy { ConfigBackupManager(db, secrets::names) }

    private val settings by lazy { getSharedPreferences("settings", MODE_PRIVATE) }

    /** Debugging aid: keeps title, text and response of delivered notifications in the log. */
    var keepContent: Boolean
        get() = settings.getBoolean("keepContent", false)
        set(value) = settings.edit { putBoolean("keepContent", value) }

    /** Outlives the listener service, so an unbind cannot cancel a notification that is being queued. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Null until the first load; wait for a value instead of treating it as "no rules". */
    val activeRules: StateFlow<List<RuleMatcher>?> by lazy {
        db.rules().observeAll()
            .map { rules -> rules.filter { it.enabled }.map { RuleMatcher(it.toConfig()) } }
            .stateIn(scope, SharingStarted.Eagerly, null)
    }

    /**
     * Redirects are off because following one would send the rule's secret headers to another host.
     * Settable so tests can trust a local server's certificate.
     */
    var http: OkHttpClient = OkHttpClient.Builder().followRedirects(false).build()

    override fun onCreate() {
        super.onCreate()
        PruneLogsWorker.schedule(this)
        scope.launch { WebhookWorker.resumeQueued(this@CepuApp) }
    }
}
