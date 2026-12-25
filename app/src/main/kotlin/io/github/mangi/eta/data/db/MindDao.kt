package io.github.mangi.eta.data.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
internal interface MindDao {
    // ── 主动来信与桌角留笺（mind_proactive_dispatches） ────────────────────────

    @Query(
        "SELECT * FROM mind_proactive_dispatches " +
            "WHERE status = 'unread' AND delivery_tier != 'silent' " +
            "ORDER BY created_at DESC LIMIT :limit"
    )
    fun observeUnreadDispatches(limit: Int = 20): Flow<List<MindProactiveDispatchEntity>>

    @Query("SELECT * FROM mind_proactive_dispatches ORDER BY created_at DESC LIMIT :limit")
    fun observeRecentDispatches(limit: Int = 50): Flow<List<MindProactiveDispatchEntity>>

    @Query("SELECT COUNT(*) FROM mind_proactive_dispatches WHERE status = 'unread' AND delivery_tier != 'silent'")
    fun observeUnreadDispatchCount(): Flow<Int>

    @Query(
        "SELECT * FROM mind_proactive_dispatches " +
            "WHERE status = 'unread' " +
            "ORDER BY created_at DESC LIMIT :limit"
    )
    suspend fun listUnreadDispatches(limit: Int = 50): List<MindProactiveDispatchEntity>

    @Query("SELECT * FROM mind_proactive_dispatches WHERE id = :id LIMIT 1")
    suspend fun getDispatch(id: String): MindProactiveDispatchEntity?

    @Query(
        "SELECT * FROM mind_proactive_dispatches " +
            "WHERE archive_conversation_key = :archiveConversationKey " +
            "ORDER BY created_at DESC LIMIT 1"
    )
    suspend fun findByArchiveConversationKey(archiveConversationKey: String): MindProactiveDispatchEntity?

    @Query(
        "SELECT * FROM mind_proactive_dispatches " +
            "WHERE conversation_id = :conversationId " +
            "ORDER BY created_at DESC LIMIT 1"
    )
    suspend fun findByConversationId(conversationId: String): MindProactiveDispatchEntity?

    @Upsert
    suspend fun upsertDispatch(entity: MindProactiveDispatchEntity)

    @Query(
        "UPDATE mind_proactive_dispatches " +
            "SET status = :status, updated_at = :updatedAt, resolved_at = :resolvedAt " +
            "WHERE id = :id"
    )
    suspend fun updateDispatchStatus(
        id: String,
        status: String,
        updatedAt: Long,
        resolvedAt: Long? = updatedAt,
    )

    @Query(
        "UPDATE mind_proactive_dispatches " +
            "SET status = 'opened', " +
            "conversation_id = COALESCE(:conversationId, conversation_id), " +
            "updated_at = :updatedAt, " +
            "resolved_at = COALESCE(resolved_at, :updatedAt) " +
            "WHERE id = :id"
    )
    suspend fun markDispatchOpened(
        id: String,
        conversationId: String? = null,
        updatedAt: Long = System.currentTimeMillis(),
    )

    @Query(
        "UPDATE mind_proactive_dispatches " +
            "SET pending_action_json = :pendingActionJson, updated_at = :updatedAt " +
            "WHERE id = :id"
    )
    suspend fun updatePendingActionJson(
        id: String,
        pendingActionJson: String?,
        updatedAt: Long = System.currentTimeMillis(),
    )

    @Query("DELETE FROM mind_proactive_dispatches WHERE id = :id")
    suspend fun deleteDispatch(id: String)

    @Query(
        "DELETE FROM mind_proactive_dispatches " +
            "WHERE status != 'unread' AND updated_at < :cutoffMs " +
            "AND (conversation_id IS NULL OR conversation_id NOT IN (SELECT id FROM conversations))"
    )
    suspend fun pruneResolvedDispatchesBefore(cutoffMs: Long): Int

    // ── 按主题统计打开/忽略反馈计数 ──────────────────────────────────────────

    @Query(
        "SELECT topic_key, " +
            "COUNT(*) AS total_count, " +
            "SUM(CASE WHEN status = 'opened' THEN 1 ELSE 0 END) AS opened_count, " +
            "SUM(CASE WHEN status = 'dismissed' THEN 1 ELSE 0 END) AS dismissed_count, " +
            "SUM(CASE WHEN status = 'unread' THEN 1 ELSE 0 END) AS unread_count, " +
            "SUM(CASE WHEN status = 'auto_resolved' THEN 1 ELSE 0 END) AS auto_resolved_count, " +
            "MAX(created_at) AS last_dispatched_at " +
            "FROM mind_proactive_dispatches " +
            "WHERE created_at >= :sinceMs AND delivery_tier != 'silent' " +
            "GROUP BY topic_key " +
            "ORDER BY last_dispatched_at DESC"
    )
    suspend fun topicFeedbackStats(sinceMs: Long = 0L): List<MindTopicFeedbackRow>

    @Query(
        "SELECT topic_key, " +
            "COUNT(*) AS total_count, " +
            "SUM(CASE WHEN status = 'opened' THEN 1 ELSE 0 END) AS opened_count, " +
            "SUM(CASE WHEN status = 'dismissed' THEN 1 ELSE 0 END) AS dismissed_count, " +
            "SUM(CASE WHEN status = 'unread' THEN 1 ELSE 0 END) AS unread_count, " +
            "SUM(CASE WHEN status = 'auto_resolved' THEN 1 ELSE 0 END) AS auto_resolved_count, " +
            "MAX(created_at) AS last_dispatched_at " +
            "FROM mind_proactive_dispatches " +
            "WHERE topic_key = :topicKey AND created_at >= :sinceMs AND delivery_tier != 'silent' " +
            "GROUP BY topic_key " +
            "LIMIT 1"
    )
    suspend fun topicFeedbackForKey(topicKey: String, sinceMs: Long = 0L): MindTopicFeedbackRow?

    @Query(
        "SELECT status FROM mind_proactive_dispatches " +
            "WHERE topic_key = :topicKey AND delivery_tier != 'silent' " +
            "ORDER BY created_at DESC LIMIT :limit"
    )
    suspend fun recentStatusesForTopic(topicKey: String, limit: Int = 10): List<String>

    // ── 无明文级联遗忘抑制墓碑（mind_suppression_tombstones） ─────────────────

    @Upsert
    suspend fun upsertTombstone(entity: MindSuppressionTombstoneEntity)

    @Upsert
    suspend fun upsertTombstones(entities: List<MindSuppressionTombstoneEntity>)

    @Query("SELECT fingerprint_sha256 FROM mind_suppression_tombstones WHERE expires_at > :nowMs")
    suspend fun activeTombstoneHashes(nowMs: Long): List<String>

    @Query(
        "SELECT EXISTS(" +
            "SELECT 1 FROM mind_suppression_tombstones " +
            "WHERE fingerprint_sha256 = :fingerprintSha256 AND expires_at > :nowMs" +
            ")"
    )
    suspend fun isSuppressed(fingerprintSha256: String, nowMs: Long): Boolean

    @Query("DELETE FROM mind_suppression_tombstones WHERE expires_at <= :nowMs")
    suspend fun pruneExpiredTombstones(nowMs: Long): Int

    @Query("DELETE FROM mind_suppression_tombstones")
    suspend fun clearAllTombstones()

    // ── 本机多源增量水位线与备份恢复快进（mind_ingest_watermarks） ────────────

    @Query("SELECT * FROM mind_ingest_watermarks WHERE source_key = :sourceKey LIMIT 1")
    suspend fun getWatermark(sourceKey: String): MindIngestWatermarkEntity?

    @Query("SELECT * FROM mind_ingest_watermarks WHERE source_kind = :sourceKind ORDER BY updated_at DESC")
    suspend fun listWatermarksByKind(sourceKind: String): List<MindIngestWatermarkEntity>

    @Query("SELECT * FROM mind_ingest_watermarks")
    suspend fun allWatermarks(): List<MindIngestWatermarkEntity>

    @Upsert
    suspend fun upsertWatermark(entity: MindIngestWatermarkEntity)

    @Upsert
    suspend fun upsertWatermarks(entities: List<MindIngestWatermarkEntity>)

    @Query("DELETE FROM mind_ingest_watermarks WHERE source_key = :sourceKey")
    suspend fun deleteWatermark(sourceKey: String)

    @Query(
        "DELETE FROM mind_ingest_watermarks " +
            "WHERE source_kind = 'conversation' OR conversation_id IS NOT NULL"
    )
    suspend fun deleteConversationWatermarks()

    @Query(
        "INSERT OR REPLACE INTO mind_ingest_watermarks (" +
            "source_key, source_kind, conversation_id, last_timestamp_ms, last_sort_index, " +
            "last_record_id, digest_sha256, updated_at" +
            ") " +
            "SELECT " +
            "'conv:' || c.id, " +
            "'conversation', " +
            "c.id, " +
            "c.updated_at, " +
            "COALESCE((SELECT MAX(m.sort_index) FROM conversation_messages m WHERE m.conversation_id = c.id), -1), " +
            "COALESCE((SELECT m2.id FROM conversation_messages m2 WHERE m2.conversation_id = c.id ORDER BY m2.sort_index DESC LIMIT 1), ''), " +
            "'backup_fast_forward', " +
            ":nowMs " +
            "FROM conversations c"
    )
    suspend fun insertFastForwardedConversationWatermarks(nowMs: Long)

    /**
     * 恢复备份后将全部已导入会话的增量水位线一次性快进锚定至库尾，防止对历史旧会话触发重扫风暴。
     */
    @Transaction
    suspend fun fastForwardRestoredConversations(nowMs: Long = System.currentTimeMillis()) {
        deleteConversationWatermarks()
        insertFastForwardedConversationWatermarks(nowMs)
    }

    /**
     * 统一清理过期的抑制墓碑与超龄已读/已忽略来信。
     */
    @Transaction
    suspend fun pruneExpiredRecords(
        nowMs: Long = System.currentTimeMillis(),
        resolvedDispatchRetentionMs: Long = 30L * 24 * 60 * 60 * 1_000L,
    ) {
        pruneExpiredTombstones(nowMs)
        pruneResolvedDispatchesBefore(nowMs - resolvedDispatchRetentionMs)
    }
}
