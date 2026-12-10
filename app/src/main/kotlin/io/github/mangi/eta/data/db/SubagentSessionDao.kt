package io.github.mangi.eta.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction

@Dao
internal interface SubagentSessionDao : ChunkedTextDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRow(entity: SubagentSessionEntity)

    @Query("SELECT * FROM subagent_sessions WHERE session_scope_key = :sessionScopeKey AND subagent_id = :subagentId LIMIT 1")
    suspend fun findRow(sessionScopeKey: String, subagentId: String): SubagentSessionEntity?

    @Query("SELECT subagent_id FROM subagent_sessions WHERE session_scope_key = :sessionScopeKey")
    suspend fun listSubagentIds(sessionScopeKey: String): List<String>

    @Query(
        "SELECT subagent_id, description, readonly_mode, forked_context, status, stop_reason, total_tool_steps, updated_at " +
            "FROM subagent_sessions " +
            "WHERE session_scope_key = :sessionScopeKey " +
            "ORDER BY CASE WHEN status IN ('running', 'queued') THEN 0 ELSE 1 END ASC, updated_at DESC " +
            "LIMIT :limit"
    )
    suspend fun listDigests(sessionScopeKey: String, limit: Int = 12): List<SubagentSessionDigestRow>

    @Query("DELETE FROM subagent_sessions WHERE session_scope_key = :sessionScopeKey OR conversation_id = :sessionScopeKey")
    suspend fun deleteByScope(sessionScopeKey: String)

    @Query("DELETE FROM subagent_sessions WHERE conversation_id IS NULL AND updated_at < :cutoffMs")
    suspend fun pruneExpiredEphemeral(cutoffMs: Long)

    @Transaction
    suspend fun upsert(entity: SubagentSessionEntity) {
        val storedTranscript = storeText(
            SubagentSessionEntity.TABLE_NAME,
            entity.id,
            SubagentSessionEntity.FIELD_TRANSCRIPT,
            entity.transcriptJson,
        )
        val storedSteps = storeText(
            SubagentSessionEntity.TABLE_NAME,
            entity.id,
            SubagentSessionEntity.FIELD_STEPS,
            entity.stepsJson,
        )
        val storedOutput = storeText(
            SubagentSessionEntity.TABLE_NAME,
            entity.id,
            SubagentSessionEntity.FIELD_OUTPUT,
            entity.outputText,
        )
        insertRow(
            entity.copy(
                transcriptJson = storedTranscript,
                stepsJson = storedSteps,
                outputText = storedOutput,
            ),
        )
    }

    @Transaction
    suspend fun findSession(sessionScopeKey: String, subagentId: String): SubagentSessionEntity? =
        findRow(sessionScopeKey, subagentId)?.let { restoreSession(it) }

    suspend fun restoreSession(row: SubagentSessionEntity): SubagentSessionEntity = row.copy(
        transcriptJson = restoreText(
            SubagentSessionEntity.TABLE_NAME,
            row.id,
            SubagentSessionEntity.FIELD_TRANSCRIPT,
            row.transcriptJson,
        ),
        stepsJson = restoreText(
            SubagentSessionEntity.TABLE_NAME,
            row.id,
            SubagentSessionEntity.FIELD_STEPS,
            row.stepsJson,
        ),
        outputText = restoreText(
            SubagentSessionEntity.TABLE_NAME,
            row.id,
            SubagentSessionEntity.FIELD_OUTPUT,
            row.outputText,
        ),
    )
}
