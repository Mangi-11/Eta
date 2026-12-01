package io.github.mangi.eta.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

/** 持久化目标及下一次应检查的时间。 */
@Serializable
@Entity(tableName = "proactive_goals")
internal data class ProactiveGoalEntity(
    @PrimaryKey val id: String,
    val title: String,
    val why: String = "",
    val category: String = "",
    val status: String = "active",
    val progress: Int = 0,
    @ColumnInfo(name = "steps_json") val stepsJson: String = "[]",
    @ColumnInfo(name = "check_every_hours") val checkEveryHours: Int = 0,
    @ColumnInfo(name = "check_hour") val checkHour: Int = 9,
    @ColumnInfo(name = "check_minute") val checkMinute: Int = 0,
    @ColumnInfo(name = "due_date") val dueDate: String? = null,
    @ColumnInfo(name = "last_note") val lastNote: String? = null,
    @ColumnInfo(name = "last_checked_at") val lastCheckedAt: Long? = null,
    @ColumnInfo(name = "next_check_at") val nextCheckAt: Long? = null,
    @ColumnInfo(name = "model_id") val modelId: String? = null,
    @ColumnInfo(name = "reasoning_effort") val reasoningEffort: String? = null,
    val enabled: Boolean = true,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

/** 持久化触发来源、实际选用的模型与交付状态。 */
@Entity(tableName = "proactive_runs")
internal data class ProactiveRunEntity(
    @PrimaryKey val id: String,
    val origin: String,
    @ColumnInfo(name = "source_id") val sourceId: String?,
    val label: String,
    @ColumnInfo(name = "model_label") val modelLabel: String = "",
    val status: String,
    val summary: String = "",
    @ColumnInfo(name = "merged_message_id") val mergedMessageId: String? = null,
    @ColumnInfo(name = "started_at") val startedAt: Long,
    @ColumnInfo(name = "finished_at") val finishedAt: Long? = null,
)
