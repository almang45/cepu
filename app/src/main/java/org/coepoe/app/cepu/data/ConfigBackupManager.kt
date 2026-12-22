package org.coepoe.app.cepu.data

import android.util.AtomicFile
import androidx.room.withTransaction
import kotlinx.serialization.SerializationException
import java.io.File
import java.io.IOException

sealed interface ImportResult {
    data class Imported(val ruleCount: Int, val missingSecrets: Set<String>) : ImportResult

    data class Rejected(val errors: List<String>) : ImportResult
}

class ConfigBackupManager(
    private val db: AppDatabase,
    snapshotFile: File,
    private val knownSecrets: () -> Set<String>,
) {
    private val snapshot = AtomicFile(snapshotFile)

    suspend fun export(): String = encodeConfig(db.rules().getAll().map { it.toConfig() })

    /** Upserts every rule in [text], or changes nothing if any of them is invalid. */
    suspend fun import(text: String): ImportResult {
        val rules = try {
            decodeConfig(text)
        } catch (e: SerializationException) {
            return ImportResult.Rejected(listOf(e.message ?: "Malformed config"))
        }
        val errors = rules.flatMap { rule -> rule.validate().map { "${rule.id}: $it" } } +
            rules.groupBy { it.id }.filterValues { it.size > 1 }.keys.map { "$it: duplicate id" }
        if (errors.isNotEmpty()) return ImportResult.Rejected(errors)

        db.withTransaction {
            writeSnapshot(export())
            replaceOrAdd(rules)
        }
        return ImportResult.Imported(rules.size, rules.flatMap { it.secretNames() }.toSet() - knownSecrets())
    }

    /** Restores the exact rule set from before the last import; false when there is none to revert. */
    suspend fun revertLastImport(): Boolean {
        if (!snapshot.baseFile.exists()) return false
        val rules = decodeConfig(String(snapshot.readFully()))
        db.withTransaction {
            db.rules().deleteAll()
            replaceOrAdd(rules)
        }
        snapshot.delete()
        return true
    }

    private suspend fun replaceOrAdd(rules: List<RuleConfig>) {
        val now = System.currentTimeMillis()
        db.rules().upsert(rules.map { it.toEntity(now) })
    }

    private fun writeSnapshot(config: String) {
        val out = snapshot.startWrite()
        try {
            out.write(config.toByteArray())
            snapshot.finishWrite(out)
        } catch (e: IOException) {
            snapshot.failWrite(out)
            throw e
        }
    }
}
