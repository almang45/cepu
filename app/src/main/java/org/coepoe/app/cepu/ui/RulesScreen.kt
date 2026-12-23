package org.coepoe.app.cepu.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.coepoe.app.cepu.CepuApp
import org.coepoe.app.cepu.data.secretNames
import org.coepoe.app.cepu.data.toConfig
import org.coepoe.app.cepu.engine.TemplateRenderer
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.ProviderException

@Composable
fun RulesScreen(app: CepuApp, onEdit: (RuleDraft) -> Unit) {
    val scope = rememberCoroutineScope()
    val rules by remember { app.db.rules().observeAll() }.collectAsState(null)
    var secretNames by remember { mutableStateOf(app.secrets.names()) }
    var error by remember { mutableStateOf<String?>(null) }
    var showSecrets by remember { mutableStateOf(false) }

    Column {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { onEdit(RuleDraft()) }) { Text("New rule") }
            OutlinedButton(onClick = { showSecrets = true }) { Text("Secrets") }
        }
        error?.let { Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) }
        if (rules?.isEmpty() == true) Text("No rules yet.", Modifier.padding(16.dp))
        LazyColumn {
            items(rules.orEmpty(), key = { it.id }) { entity ->
                val rule = remember(entity) { entity.toConfig() }
                val missing = rule.secretNames() - secretNames
                ListItem(
                    headlineContent = { Text(rule.name) },
                    supportingContent = {
                        Text(
                            if (missing.isEmpty()) {
                                rule.match.packages.joinToString().ifEmpty { "All apps" }
                            } else {
                                "Missing secrets: ${missing.joinToString()}"
                            },
                            color = if (missing.isEmpty()) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                MaterialTheme.colorScheme.error
                            },
                        )
                    },
                    trailingContent = {
                        Switch(
                            checked = rule.enabled,
                            onCheckedChange = {
                                scope.launch {
                                    error = storageError {
                                        app.db.rules().setEnabled(rule.id, it, System.currentTimeMillis())
                                    }
                                }
                            },
                            modifier = Modifier.semantics { contentDescription = "${rule.name} enabled" },
                        )
                    },
                    modifier = Modifier.clickable(onClickLabel = "Edit rule") { onEdit(RuleDraft(rule)) },
                )
                HorizontalDivider()
            }
        }
    }
    if (showSecrets) {
        SecretsDialog(app, scope, secretNames, onChange = { secretNames = app.secrets.names() }) { showSecrets = false }
    }
}

/** Values can be set or replaced but never shown again. */
@Composable
private fun SecretsDialog(
    app: CepuApp,
    // The screen's scope: closing the dialog must not stop a save or the refresh after it.
    scope: CoroutineScope,
    names: Set<String>,
    onChange: () -> Unit,
    onClose: () -> Unit,
) {
    var name by remember { mutableStateOf("") }
    // Not rememberSaveable: that would hand the plain value to the system.
    var value by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<String?>(null) }

    fun change(failure: String, block: () -> Unit) {
        scope.launch {
            error = try {
                withContext(Dispatchers.IO) { block() }
                name = ""
                value = ""
                null
            } catch (_: IOException) {
                failure
            } catch (_: GeneralSecurityException) {
                failure
            } catch (_: ProviderException) {
                failure
            }
            onChange()
        }
    }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Secrets") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Use a secret in a rule as {{secret.NAME}}. Saved values cannot be viewed.")
                names.sorted().forEach { saved ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(saved, Modifier.weight(1f))
                        TextButton(
                            onClick = { deleting = saved },
                            modifier = Modifier.semantics { contentDescription = "Delete secret $saved" },
                        ) { Text("Delete") }
                    }
                }
                OutlinedTextField(
                    name,
                    { name = it.trim() },
                    Modifier.fillMaxWidth(),
                    label = { Text("Name") },
                    supportingText = { Text("Letters, digits and _. An existing name is replaced.") },
                    singleLine = true,
                )
                OutlinedTextField(
                    value,
                    { value = it },
                    Modifier.fillMaxWidth(),
                    label = { Text("Value") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    singleLine = true,
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val (newName, newValue) = name to value
                    change("The secret was not saved") { app.secrets.put(newName, newValue) }
                },
                enabled = TemplateRenderer.isSecretName(name) && value.isNotEmpty(),
            ) { Text("Save secret") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
    deleting?.let {
        ConfirmDialog("Delete secret $it? Rules that use it will fail.", "Delete", onDismiss = { deleting = null }) {
            change("The secret was not deleted") { app.secrets.delete(it) }
        }
    }
}
