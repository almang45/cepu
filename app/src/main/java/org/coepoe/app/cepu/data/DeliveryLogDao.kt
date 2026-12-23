package org.coepoe.app.cepu.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query

@Dao
interface DeliveryLogDao {
    @Insert
    suspend fun insert(log: DeliveryLogEntity): Long

    @Query("SELECT * FROM delivery_logs WHERE id = :id")
    suspend fun find(id: Long): DeliveryLogEntity?

    /** On success, clears the content and the response that may echo it, unless [keepPayload] (debugging) is set. */
    @Query(
        """
        UPDATE delivery_logs SET
            status = :status,
            attempt = :attempt,
            httpCode = :httpCode,
            latencyMs = :latencyMs,
            responseSnippet = CASE WHEN :status = 'SUCCESS' AND NOT :keepPayload THEN NULL
                ELSE substr(:responseSnippet, 1, 512) END,
            error = :error,
            title = CASE WHEN :status = 'SUCCESS' AND NOT :keepPayload THEN NULL ELSE title END,
            text = CASE WHEN :status = 'SUCCESS' AND NOT :keepPayload THEN NULL ELSE text END
        WHERE id = :id
        """,
    )
    suspend fun recordAttempt(
        id: Long,
        status: DeliveryStatus,
        attempt: Int,
        httpCode: Int? = null,
        latencyMs: Long? = null,
        responseSnippet: String? = null,
        error: String? = null,
        keepPayload: Boolean = false,
    )

    /** QUEUED rows get their own, longer limit: a pending worker still needs their content. */
    @Query(
        """
        DELETE FROM delivery_logs
        WHERE (status = 'QUEUED' AND createdAt < :queuedOlderThan) OR status != 'QUEUED' AND (
            createdAt < :olderThan
            OR id NOT IN (
                SELECT id FROM delivery_logs WHERE status != 'QUEUED'
                ORDER BY createdAt DESC, id DESC LIMIT :keepNewest
            )
        )
        """,
    )
    suspend fun prune(olderThan: Long, queuedOlderThan: Long, keepNewest: Int)
}
