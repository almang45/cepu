package org.coepoe.app.cepu.ui

import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.coepoe.app.cepu.CepuApp
import org.coepoe.app.cepu.data.mayLoopThroughTelegram
import org.coepoe.app.cepu.data.toEntity
import org.coepoe.app.cepu.engine.testFire

@Composable
fun RuleEditor(app: CepuApp, original: RuleDraft, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var draft by rememberSaveable(stateSaver = RuleDraft.Saver) { mutableStateOf<RuleDraft?>(original) }
    val current = draft ?: original
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var choosingApps by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }

    fun edit(change: RuleDraft.() -> RuleDraft) {
        draft = current.change()
    }

    fun leave() = if (current == original) onClose() else confirmDiscard = true

    BackHandler(onBack = ::leave)
    Column(
        Modifier.verticalScroll(rememberScrollState()).imePadding().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(if (original.isNew) "New rule" else "Edit rule", style = MaterialTheme.typography.titleLarge)
        Field("Name", current.name) { edit { copy(name = it) } }

        Text("Apps: " + current.packages.joinToString().ifEmpty { "all" })
        OutlinedButton(onClick = { choosingApps = true }) { Text("Choose apps") }
        Field("Title regex (optional)", current.titleRegex, mono = true) { edit { copy(titleRegex = it) } }
        Field("Text regex (optional)", current.textRegex, mono = true) { edit { copy(textRegex = it) } }

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("POST", "PUT", "PATCH", "GET").forEach { method ->
                FilterChip(current.method == method, { edit { copy(method = method) } }, { Text(method) })
            }
        }
        Field("URL", current.url, mono = true, keyboard = KeyboardType.Uri) { edit { copy(url = it) } }
        Field("Headers, one \"Name: value\" per line", current.headers, mono = true, lines = true) {
            edit { copy(headers = it) }
        }
        if (current.method != "GET") {
            Field("Body", current.body, mono = true, lines = true) { edit { copy(body = it) } }
        }
        Text(
            "Placeholders: {{package}} {{appName}} {{title}} {{text}} {{eventId}} {{timestamp}} {{isoTime}} " +
                "{{secret.NAME}}",
            style = MaterialTheme.typography.bodySmall,
        )
        Field("Retries", current.maxRetries, keyboard = KeyboardType.Number) { edit { copy(maxRetries = it) } }
        Field("Timeout (seconds)", current.timeoutSec, keyboard = KeyboardType.Number) {
            edit { copy(timeoutSec = it) }
        }
        Field("Minimum gap between sends (ms)", current.throttleMs, keyboard = KeyboardType.Number) {
            edit { copy(throttleMs = it) }
        }

        val (rule, errors) = remember(current) { current.check() }
        if (rule?.mayLoopThroughTelegram() == true) {
            Text(
                "Warning: this rule reads Telegram and sends to Telegram, so the bot's message can trigger it again. " +
                    "Choose other apps or mute the bot's chat.",
                color = MaterialTheme.colorScheme.error,
            )
        }
        Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = !busy,
                onClick = {
                    if (rule == null) {
                        message = errors.joinToString("\n", prefix = "Not saved:\n")
                    } else {
                        busy = true
                        scope.launch {
                            val error = storageError {
                                app.db.rules().upsert(listOf(rule.toEntity(System.currentTimeMillis())))
                            }
                            if (error == null) onClose() else message = error
                            busy = false
                        }
                    }
                },
            ) { Text("Save") }
            OutlinedButton(
                enabled = !busy,
                onClick = {
                    if (rule == null) {
                        message = errors.joinToString("\n", prefix = "Not sent:\n")
                    } else {
                        busy = true
                        message = "Sending…"
                        scope.launch {
                            message = app.testFire(rule)
                            busy = false
                        }
                    }
                },
            ) { Text("Test fire") }
            TextButton(onClick = ::leave) { Text("Cancel") }
            if (!original.isNew) TextButton(onClick = { confirmDelete = true }) { Text("Delete") }
        }
    }

    if (choosingApps) {
        AppPicker(app, current.packages, onDismiss = { choosingApps = false }) { edit { copy(packages = it) } }
    }
    if (confirmDiscard) {
        ConfirmDialog("Discard your changes?", "Discard", onDismiss = { confirmDiscard = false }, onConfirm = onClose)
    }
    if (confirmDelete) {
        ConfirmDialog("Delete this rule?", "Delete rule", onDismiss = { confirmDelete = false }) {
            scope.launch {
                val error = storageError { app.db.rules().delete(original.id) }
                if (error == null) onClose() else message = error
            }
        }
    }
}

@Composable
private fun Field(
    label: String,
    value: String,
    mono: Boolean = false,
    lines: Boolean = false,
    keyboard: KeyboardType = KeyboardType.Text,
    onChange: (String) -> Unit,
) = OutlinedTextField(
    value,
    onChange,
    Modifier.fillMaxWidth(),
    label = { Text(label) },
    textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = if (mono) FontFamily.Monospace else null),
    // Autocorrect would silently change regexes and templates.
    keyboardOptions = KeyboardOptions(keyboardType = keyboard, autoCorrectEnabled = !mono),
    singleLine = !lines,
)

@Composable
private fun AppPicker(app: CepuApp, selected: List<String>, onDismiss: () -> Unit, onPick: (List<String>) -> Unit) {
    val installed by produceState<List<Pair<String, String>>?>(null) {
        value = withContext(Dispatchers.IO) { app.packageManager.launchableApps() }
    }
    var picked by remember { mutableStateOf(selected.toSet()) }
    var search by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Choose apps") },
        text = {
            Column {
                Field("Search", search) { search = it }
                if (installed == null) Text("Loading…")
                // A rule may name an app that is not installed here; keep it visible so it can be removed.
                val known = installed.orEmpty()
                val missing = (selected.distinct() - known.map { it.first }.toSet()).map { it to it }
                LazyColumn {
                    val shown = (missing + known).filter { (id, label) ->
                        search.isBlank() || label.contains(search, true) || id.contains(search, true)
                    }
                    items(shown, key = { it.first }) { (id, label) ->
                        Row(
                            Modifier.fillMaxWidth().toggleable(id in picked, role = Role.Checkbox) {
                                picked = if (it) picked + id else picked - id
                            }.padding(vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = id in picked, onCheckedChange = null)
                            Column {
                                Text(label)
                                Text(id, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onPick(picked.sorted())
                    onDismiss()
                },
            ) { Text(if (picked.isEmpty()) "Use all apps" else "Use ${picked.size} selected") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Package name to label, sorted by label. */
private fun PackageManager.launchableApps(): List<Pair<String, String>> =
    queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        .distinctBy { it.activityInfo.packageName }
        .map { it.activityInfo.packageName to it.activityInfo.applicationInfo.loadLabel(this).toString() }
        .sortedBy { it.second.lowercase() }
