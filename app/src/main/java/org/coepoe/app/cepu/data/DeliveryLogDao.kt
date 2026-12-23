package org.coepoe.app.cepu.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface DeliveryLogDao {
    @Insert
    suspend fun insert(log: DeliveryLogEntity): Long

    @Query("SELECT * FROM delivery_logs WHERE id = :id")
    suspend fun find(id: Long): DeliveryLogEntity?

    @Query(
        """
        SELECT * FROM delivery_logs WHERE NOT :failedOnly OR status = 'FAILED'
        ORDER BY createdAt DESC, id DESC LIMIT 500
        """,
    )
    fun observeRecent(failedOnly: Boolean): Flow<List<DeliveryLogEntity>>

    @Query("SELECT COUNT(*) FROM delivery_logs WHERE status = :status AND createdAt >= :since")
    fun observeCount(status: DeliveryStatus, since: Long): Flow<Int>

    /** Makes a finished delivery sendable again with a fresh retry budget; returns 0 if it was not retryable. */
    @Query(
        """
        UPDATE delivery_logs SET status = 'QUEUED', attempt = 0, httpCode = NULL, latencyMs = NULL,
            responseSnippet = NULL, error = NULL
        WHERE id = :id AND status IN ('FAILED', 'SKIPPED')
        """,
    )
    suspend fun requeue(id: Long): Int

    @Query("SELECT id FROM delivery_logs WHERE status = 'QUEUED'")
    suspend fun queuedIds(): List<Long>

    @Query("UPDATE delivery_logs SET title = NULL, text = NULL, responseSnippet = NULL WHERE status = 'SUCCESS'")
    suspend fun clearDeliveredContent()

    /** Failed deliveries of a rule since its last success. */
    @Query(
        """
        SELECT COUNT(*) FROM delivery_logs WHERE ruleId = :ruleId AND status = 'FAILED' AND id > (
            SELECT COALESCE(MAX(id), 0) FROM delivery_logs WHERE ruleId = :ruleId AND status = 'SUCCESS'
        )
        """,
    )
    suspend fun failureStreak(ruleId: String): Int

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
