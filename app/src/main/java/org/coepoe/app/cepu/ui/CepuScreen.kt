package org.coepoe.app.cepu.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.database.sqlite.SQLiteException
import android.widget.Toast
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import org.coepoe.app.cepu.CepuApp

private val TABS = listOf("Status", "Rules", "Logs")

@Composable
fun CepuScreen(app: CepuApp, resumes: Int) {
    MaterialTheme(if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
        Surface(Modifier.fillMaxSize()) {
            var tab by rememberSaveable { mutableIntStateOf(0) }
            var editing by rememberSaveable(stateSaver = RuleDraft.Saver) { mutableStateOf<RuleDraft?>(null) }
            Column(Modifier.safeDrawingPadding()) {
                val draft = editing
                if (draft != null) {
                    RuleEditor(app, draft, onClose = { editing = null })
                } else {
                    PrimaryTabRow(tab) {
                        TABS.forEachIndexed { index, title ->
                            Tab(selected = tab == index, onClick = { tab = index }, text = { Text(title) })
                        }
                    }
                    when (tab) {
                        0 -> StatusScreen(app, resumes)
                        1 -> RulesScreen(app, onEdit = { editing = it })
                        else -> LogsScreen(app)
                    }
                }
            }
        }
    }
}

/** Runs a database write and returns the problem to show, or null. */
suspend fun storageError(write: suspend () -> Unit): String? =
    try {
        write()
        null
    } catch (e: SQLiteException) {
        "Not saved: ${e.javaClass.simpleName}. Is the storage full?"
    }

/** Some devices lack a settings screen or a file picker. */
fun Context.orToast(open: () -> Unit) =
    try {
        open()
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(this, "This device has no app for that", Toast.LENGTH_LONG).show()
    }

@Composable
fun ConfirmDialog(text: String, action: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        text = { Text(text) },
        confirmButton = {
            TextButton(
                onClick = {
                    onDismiss()
                    onConfirm()
                },
            ) { Text(action) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
