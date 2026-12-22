package org.coepoe.app.cepu.data

import androidx.room.Entity
import androidx.room.PrimaryKey

/** Storage form of a rule; use [toConfig] to work with its decoded packages and headers. */
@Entity(tableName = "rules")
data class RuleEntity(
    @PrimaryKey val id: String,
    val name: String,
    val enabled: Boolean,
    val packagesJson: String,
    val titleRegex: String?,
    val textRegex: String?,
    val method: String,
    val url: String,
    val headersJson: String,
    val bodyTemplate: String?,
    val maxRetries: Int,
    val timeoutSec: Int,
    val throttleMs: Long,
    val updatedAt: Long,
)
