package org.coepoe.app.cepu.ui

import android.content.ContentResolver
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.text.format.DateUtils
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.buffer
import okio.source
import org.coepoe.app.cepu.CepuApp
import org.coepoe.app.cepu.data.DeliveryLogEntity
import org.coepoe.app.cepu.data.DeliveryStatus
import org.coepoe.app.cepu.data.ImportResult
import org.coepoe.app.cepu.data.RuleEntity
import org.coepoe.app.cepu.engine.WebhookWorker
import java.io.IOException

private const val MAX_IMPORT_BYTES = 1_000_000L

@Composable
fun LogsScreen(app: CepuApp) {
    var failedOnly by rememberSaveable { mutableStateOf(false) }
    val logs by remember(failedOnly) { app.db.deliveryLogs().observeRecent(failedOnly) }.collectAsState(null)
    val rules by remember { app.db.rules().observeAll() }.collectAsState(emptyList())
    var openId by rememberSaveable { mutableStateOf<Long?>(null) }

    LazyColumn {
        item { ConfigActions(app) }
        item {
            Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!failedOnly, { failedOnly = false }, { Text("All") })
                FilterChip(failedOnly, { failedOnly = true }, { Text("Failed") })
            }
        }
        if (logs?.isEmpty() == true) item { Text("Nothing here yet.", Modifier.padding(16.dp)) }
        items(logs.orEmpty(), key = { it.id }) { log ->
            ListItem(
                overlineContent = { Text(DateUtils.getRelativeTimeSpanString(log.createdAt).toString()) },
                headlineContent = { Text("${log.appName}: ${log.status}") },
                supportingContent = { Text(listOfNotNull(rules.nameOf(log), log.result()).joinToString(" · ")) },
                modifier = Modifier.clickable(onClickLabel = "Show details") { openId = log.id },
            )
            HorizontalDivider()
        }
    }

    logs?.find { it.id == openId }?.let { log ->
        val retryable = log.status == DeliveryStatus.FAILED || log.status == DeliveryStatus.SKIPPED
        AlertDialog(
            onDismissRequest = { openId = null },
            title = { Text("${log.status}") },
            text = {
                Text(
                    listOfNotNull(
                        "Rule: ${rules.nameOf(log) ?: "deleted"}",
                        "App: ${log.appName} (${log.packageName})",
                        "Attempts: ${log.attempt}",
                        log.result(),
                        log.latencyMs?.let { "Took: $it ms" },
                        log.responseSnippet?.let { "Response: $it" },
                        log.title?.let { "Title: $it" },
                        log.text?.let { "Text: $it" },
                    ).joinToString("\n"),
                    Modifier.verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = {
                if (retryable) {
                    TextButton(
                        onClick = {
                            openId = null
                            // The app scope: a retry must not stop between the two steps when the screen closes.
                            app.scope.launch {
                                try {
                                    WebhookWorker.retry(app, log.id)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    // The row stays FAILED, so the user can see it and try again.
                                    Log.e("LogsScreen", "Retry failed: ${e.javaClass.simpleName}")
                                }
                            }
                        },
                    ) { Text("Retry") }
                }
            },
            dismissButton = { TextButton(onClick = { openId = null }) { Text("Close") } },
        )
    }
}

@Composable
private fun ConfigActions(app: CepuApp) {
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf<String?>(null) }
    var confirmRevert by remember { mutableStateOf(false) }
    var keepContent by remember { mutableStateOf(app.keepContent) }

    fun run(block: suspend () -> String) {
        scope.launch {
            message = try {
                withContext(Dispatchers.IO) { block() }
            } catch (e: IOException) {
                "File error: ${e.message}"
            } catch (_: SecurityException) {
                "The file app refused access."
            } catch (e: SQLiteException) {
                "Storage error: ${e.javaClass.simpleName}"
            }
        }
    }

    val export = rememberLauncherForActivityResult(CreateDocument("application/json")) { uri ->
        if (uri != null) {
            run {
                app.contentResolver.write(uri, app.config.export())
                "Rules exported. Values from Secrets are not included; anything typed into a rule is."
            }
        }
    }
    val import = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if (uri != null) run { app.config.import(app.contentResolver.read(uri)).describe() }
    }

    Column(Modifier.padding(16.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { app.orToast { export.launch("cepu-rules.json") } }) { Text("Export rules") }
            // Not only application/json: file managers often report another type for .json files.
            OutlinedButton(onClick = { app.orToast { import.launch(arrayOf("*/*")) } }) { Text("Import rules") }
            OutlinedButton(onClick = { confirmRevert = true }) { Text("Revert last import") }
        }
        Row(
            Modifier.fillMaxWidth().toggleable(keepContent, role = Role.Switch) {
                keepContent = it
                app.keepContent = it
                if (!it) {
                    run {
                        app.db.deliveryLogs().clearDeliveredContent()
                        "Content of delivered notifications erased."
                    }
                }
            }.padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Keep content of delivered notifications")
                Text("For debugging. Off: title, text and response are erased.", style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked = keepContent, onCheckedChange = null)
        }
    }

    message?.let {
        AlertDialog(
            onDismissRequest = { message = null },
            text = { Text(it, Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = { message = null }) { Text("OK") } },
        )
    }
    if (confirmRevert) {
        ConfirmDialog(
            "Restore the rules from before the last import? Rules added or changed since then are lost.",
            "Revert",
            onDismiss = { confirmRevert = false },
        ) {
            run { if (app.config.revertLastImport()) "Rules restored." else "There is no import to revert." }
        }
    }
}

private fun List<RuleEntity>.nameOf(log: DeliveryLogEntity): String? =
    find { it.id == log.ruleId }?.name

private fun DeliveryLogEntity.result(): String? = error ?: httpCode?.let { "HTTP $it" }

private fun ImportResult.describe(): String =
    when (this) {
        is ImportResult.Rejected -> errors.joinToString("\n", prefix = "Nothing was imported:\n")
        is ImportResult.Imported ->
            "Imported $ruleCount rules." +
                if (missingSecrets.isEmpty()) "" else "\nAdd these secrets: ${missingSecrets.joinToString()}"
    }

internal fun ContentResolver.write(uri: Uri, text: String) {
    // "wt" truncates; plain "w" can leave the tail of a longer old file.
    val out = openOutputStream(uri, "wt") ?: throw IOException("cannot open the file")
    out.use { it.write(text.toByteArray()) }
}

internal fun ContentResolver.read(uri: Uri): String {
    val input = openInputStream(uri) ?: throw IOException("cannot open the file")
    return input.source().buffer().use {
        if (it.request(MAX_IMPORT_BYTES + 1)) throw IOException("the file is too large to be a rule export")
        it.readUtf8()
    }
}
