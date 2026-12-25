package io.github.mangi.eta.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import io.github.mangi.eta.data.mind.MindTopicFeedbackStats
import io.github.mangi.eta.data.mind.PendingActionProposal
import io.github.mangi.eta.data.mind.ProactiveDeliveryTier
import io.github.mangi.eta.data.mind.ProactiveDispatchItem
import io.github.mangi.eta.data.mind.ProactiveDispatchStatus

/**
 * 本机多源感知与会话提炼的增量水位线（防重复扫描与备份恢复重扫风暴）。
 */
@Entity(
    tableName = "mind_ingest_watermarks",
    indices = [
        Index(value = ["conversation_id"]),
        Index(value = ["source_kind", "updated_at"]),
    ],
)
internal data class MindIngestWatermarkEntity(
    @PrimaryKey
    @ColumnInfo(name = "source_key") val sourceKey: String,
    @ColumnInfo(name = "source_kind") val sourceKind: String,
    @ColumnInfo(name = "conversation_id") val conversationId: String? = null,
    @ColumnInfo(name = "last_timestamp_ms") val lastTimestampMs: Long = 0L,
    @ColumnInfo(name = "last_sort_index") val lastSortIndex: Int = -1,
    @ColumnInfo(name = "last_record_id") val lastRecordId: String = "",
    @ColumnInfo(name = "digest_sha256") val digestSha256: String = "",
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
) {
    companion object {
        const val KIND_CONVERSATION = "conversation"
        const val KIND_VOICE_ARCHIVE = "voice_archive"
        const val KIND_NOTIFICATION_HISTORY = "notification_history"
        const val KIND_COLOROS_AIMEMORY = "coloros_aimemory"
        const val KIND_CALENDAR = "calendar"
        const val KIND_NOTES = "notes"
        const val KIND_USAGE_STATS = "usage_stats"
        const val FAST_FORWARD_DIGEST = "backup_fast_forward"

        fun conversationKey(conversationId: String): String = "conv:$conversationId"
    }
}

/**
 * 级联彻底遗忘的无明文 SHA-256 抑制墓碑（30 天 TTL，不落盘任何被删敏感原文）。
 */
@Entity(
    tableName = "mind_suppression_tombstones",
    indices = [
        Index(value = ["expires_at"]),
    ],
)
internal data class MindSuppressionTombstoneEntity(
    @PrimaryKey
    @ColumnInfo(name = "fingerprint_sha256") val fingerprintSha256: String,
    @ColumnInfo(name = "scope") val scope: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "expires_at") val expiresAt: Long,
) {
    companion object {
        const val SCOPE_TOPIC = "topic"
        const val SCOPE_ITEM_TEXT = "item_text"
        const val SCOPE_SOURCE_REF = "source_ref"
        const val SCOPE_BRIEF = "brief"
    }
}

/**
 * 主动来信、首页桌角留笺与待决动作提案持久化记录。
 */
@Entity(
    tableName = "mind_proactive_dispatches",
    indices = [
        Index(value = ["status", "created_at"]),
        Index(value = ["topic_key", "created_at"]),
        Index(value = ["archive_conversation_key"]),
        Index(value = ["conversation_id"]),
        Index(value = ["brief_slug"]),
    ],
)
internal data class MindProactiveDispatchEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "topic_key") val topicKey: String,
    val title: String,
    val preview: String,
    @ColumnInfo(name = "origin_summary") val originSummary: String = "",
    @ColumnInfo(name = "delivery_tier") val deliveryTier: String,
    val status: String,
    @ColumnInfo(name = "archive_conversation_key") val archiveConversationKey: String? = null,
    @ColumnInfo(name = "conversation_id") val conversationId: String? = null,
    @ColumnInfo(name = "brief_slug") val briefSlug: String? = null,
    @ColumnInfo(name = "pending_action_json") val pendingActionJson: String? = null,
    val notified: Boolean = false,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "resolved_at") val resolvedAt: Long? = null,
) {
    fun toDomain(): ProactiveDispatchItem = ProactiveDispatchItem(
        id = id,
        topicKey = topicKey,
        title = title,
        preview = preview,
        originSummary = originSummary,
        deliveryTier = ProactiveDeliveryTier.fromWireValue(deliveryTier),
        status = ProactiveDispatchStatus.fromWireValue(status),
        archiveConversationKey = archiveConversationKey,
        conversationId = conversationId,
        briefSlug = briefSlug,
        pendingAction = PendingActionProposal.decodeOrNull(pendingActionJson),
        notified = notified,
        createdAtMs = createdAt,
        updatedAtMs = updatedAt,
        resolvedAtMs = resolvedAt,
    )
}

internal fun ProactiveDispatchItem.toEntity(): MindProactiveDispatchEntity = MindProactiveDispatchEntity(
    id = id,
    topicKey = topicKey,
    title = title,
    preview = preview,
    originSummary = originSummary,
    deliveryTier = deliveryTier.wireValue,
    status = status.wireValue,
    archiveConversationKey = archiveConversationKey,
    conversationId = conversationId,
    briefSlug = briefSlug,
    pendingActionJson = pendingAction?.encode(),
    notified = notified,
    createdAt = createdAtMs,
    updatedAt = updatedAtMs,
    resolvedAt = resolvedAtMs,
)

/**
 * 按主题聚合主动触达打开/忽略计数的轻量 SQL 投影行。
 */
internal data class MindTopicFeedbackRow(
    @ColumnInfo(name = "topic_key") val topicKey: String,
    @ColumnInfo(name = "total_count") val totalCount: Int,
    @ColumnInfo(name = "opened_count") val openedCount: Int,
    @ColumnInfo(name = "dismissed_count") val dismissedCount: Int,
    @ColumnInfo(name = "unread_count") val unreadCount: Int,
    @ColumnInfo(name = "auto_resolved_count") val autoResolvedCount: Int,
    @ColumnInfo(name = "last_dispatched_at") val lastDispatchedAt: Long?,
) {
    fun toDomain(): MindTopicFeedbackStats = MindTopicFeedbackStats(
        topicKey = topicKey,
        totalCount = totalCount,
        openedCount = openedCount,
        dismissedCount = dismissedCount,
        unreadCount = unreadCount,
        autoResolvedCount = autoResolvedCount,
        lastDispatchedAtMs = lastDispatchedAt,
    )
}
