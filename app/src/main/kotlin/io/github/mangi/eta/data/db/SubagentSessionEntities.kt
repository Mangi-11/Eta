package io.github.mangi.eta.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

/**
 * 持久化的子智能体会话记录。
 *
 * 运行结束后不在内存中驻留历史消息；续接（resume）与检视面板按需从本表及 [AgentTextChunkEntity]
 * 分块恢复完整对话上下文、完整步骤时间线与汇报正文。
 */
@Serializable
@Entity(
    tableName = "subagent_sessions",
    indices = [
        Index(value = ["session_scope_key", "subagent_id"], unique = true),
        Index(value = ["conversation_id"]),
        Index(value = ["updated_at"]),
    ],
)
internal data class SubagentSessionEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "session_scope_key") val sessionScopeKey: String,
    @ColumnInfo(name = "subagent_id") val subagentId: String,
    @ColumnInfo(name = "conversation_id") val conversationId: String? = null,
    @ColumnInfo(name = "parent_tool_call_id") val parentToolCallId: String = "",
    val description: String = "",
    val prompt: String = "",
    @ColumnInfo(name = "readonly_mode") val readonlyMode: Boolean = false,
    @ColumnInfo(name = "forked_context") val forkedContext: Boolean = false,
    @ColumnInfo(name = "model_id") val modelId: String = "",
    @ColumnInfo(name = "model_display_name") val modelDisplayName: String = "",
    val status: String = "",
    @ColumnInfo(name = "stop_reason") val stopReason: String = "",
    @ColumnInfo(name = "transcript_json") val transcriptJson: String = "[]",
    @ColumnInfo(name = "steps_json") val stepsJson: String = "[]",
    @ColumnInfo(name = "output_text") val outputText: String = "",
    @ColumnInfo(name = "error_text") val errorText: String? = null,
    @ColumnInfo(name = "usage_json") val usageJson: String = "",
    @ColumnInfo(name = "total_tool_steps") val totalToolSteps: Int = 0,
    @ColumnInfo(name = "has_sensitive_reads") val hasSensitiveReads: Boolean = false,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
) {
    companion object {
        const val TABLE_NAME = "subagent_sessions"
        const val FIELD_TRANSCRIPT = "transcript_json"
        const val FIELD_STEPS = "steps_json"
        const val FIELD_OUTPUT = "output_text"

        fun composeId(sessionScopeKey: String, subagentId: String): String =
            "$sessionScopeKey:$subagentId"
    }
}

/** 主会话上下文压缩时读取的轻量子分身索引摘要，不加载分块历史与步骤正文。 */
internal data class SubagentSessionDigestRow(
    @ColumnInfo(name = "subagent_id") val subagentId: String,
    val description: String,
    @ColumnInfo(name = "readonly_mode") val readonlyMode: Boolean,
    @ColumnInfo(name = "forked_context") val forkedContext: Boolean,
    val status: String,
    @ColumnInfo(name = "stop_reason") val stopReason: String,
    @ColumnInfo(name = "total_tool_steps") val totalToolSteps: Int,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)
