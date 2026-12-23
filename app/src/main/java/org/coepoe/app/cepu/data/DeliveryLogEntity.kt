package org.coepoe.app.cepu.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

enum class DeliveryStatus { QUEUED, SUCCESS, FAILED, SKIPPED }

/** Holds the notification fields only: a rendered request would contain resolved secrets. */
@Entity(tableName = "delivery_logs", indices = [Index("ruleId")])
data class DeliveryLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val eventId: String,
    val ruleId: String,
    val packageName: String,
    val appName: String,
    val title: String?,
    val text: String?,
    val postedAt: Long,
    val status: DeliveryStatus = DeliveryStatus.QUEUED,
    val attempt: Int = 0,
    val httpCode: Int? = null,
    val latencyMs: Long? = null,
    val responseSnippet: String? = null,
    val error: String? = null,
    val createdAt: Long,
)
