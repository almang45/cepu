package org.coepoe.app.cepu.data

import androidx.room.withTransaction
import kotlinx.serialization.SerializationException

sealed interface ImportResult {
    data class Imported(val ruleCount: Int, val missingSecrets: Set<String>) : ImportResult

    data class Rejected(val errors: List<String>) : ImportResult
}

class ConfigBackupManager(
    private val db: AppDatabase,
    private val knownSecrets: () -> Set<String>,
) {
    suspend fun export(): String = encodeConfig(db.rules().getAll().map { it.toConfig() })

    /** Upserts every rule in [text], or changes nothing if any of them is invalid. */
    suspend fun import(text: String): ImportResult {
        val rules = try {
            decodeConfig(text)
        } catch (e: SerializationException) {
            // The parser appends an excerpt of the file, which may hold a token typed directly into a rule.
            return ImportResult.Rejected(listOf(e.message?.substringBefore("\nJSON input:") ?: "Malformed config"))
        }
        val errors = rules.flatMap { rule -> rule.validate().map { "${rule.id}: $it" } } +
            rules.groupBy { it.id }.filterValues { it.size > 1 }.keys.map { "$it: duplicate id" }
        if (errors.isNotEmpty()) return ImportResult.Rejected(errors)

        db.withTransaction {
            val before = db.rules().getAll().map { it.toConfig() }
            // Re-importing the same file must not replace the snapshot of the original rules.
            if (!before.containsAll(rules)) {
                db.configSnapshot().put(ConfigSnapshotEntity(encodeConfig(before)))
                upsert(rules)
            }
        }
        return ImportResult.Imported(rules.size, rules.flatMap { it.secretNames() }.toSet() - knownSecrets())
    }

    /** Restores the exact rule set from before the last import; false when there is none to revert. */
    suspend fun revertLastImport(): Boolean =
        db.withTransaction {
            val config = db.configSnapshot().get() ?: return@withTransaction false
            db.rules().deleteAll()
            upsert(decodeConfig(config))
            db.configSnapshot().clear()
            true
        }

    private suspend fun upsert(rules: List<RuleConfig>) {
        val now = System.currentTimeMillis()
        db.rules().upsert(rules.map { it.toEntity(now) })
    }
}
