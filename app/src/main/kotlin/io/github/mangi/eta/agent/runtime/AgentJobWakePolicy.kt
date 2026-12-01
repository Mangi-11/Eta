package io.github.mangi.eta.agent.runtime

import android.content.Context
import androidx.room.withTransaction
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeWire
import io.github.mangi.eta.agent.runtime.ipc.AgentUiHandoffPayload
import io.github.mangi.eta.data.db.ConversationMetadata
import io.github.mangi.eta.data.db.EtaDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.data.db.ConversationMessageEntity
import java.security.MessageDigest

/** 无 Android 服务依赖的续跑预检，拒绝时由宿主发送系统通知。 */
internal object AgentJobWakePolicy {
    data class HistoryStamp(val userMessageId: String, val userDigest: String, val appliedRunIds: List<String>)

    fun historyStamp(user: ConversationMessageEntity?, appliedRunIdsJson: String): HistoryStamp {
        val ids = org.json.JSONArray(appliedRunIdsJson)
        // 内容与附件一起校验，同编号编辑也能使旧基座失效；仅存摘要，不额外保存用户正文。
        val digest = user?.let { message ->
            MessageDigest.getInstance("SHA-256").digest(
                "${message.content.length}:${message.content}${message.imagesJson}".toByteArray(Charsets.UTF_8),
            ).joinToString("") { "%02x".format(it) }
        }.orEmpty()
        return HistoryStamp(user?.id.orEmpty(), digest, (0 until ids.length()).map { ids.getString(it) })
    }

    suspend fun loadHistory(context: Context, conversationId: String): Pair<ConversationMetadata, HistoryStamp>? {
        val database = EtaDatabase.get(context)
        return database.withTransaction {
            val dao = database.conversationDao()
            val conversation = dao.conversation(conversationId) ?: return@withTransaction null
            conversation to historyStamp(dao.latestHumanMessage(conversationId), conversation.appliedRuntimeRunIdsJson)
        }
    }

    fun saveCompletedTurn(context: Context, request: AgentRuntimeWire.RunRequest, result: AgentRuntimeWire.RunResult) {
        if (!result.ok) return skipSave("run_failed")
        if (request.operation != AgentRuntimeWire.OP_CHAT) return skipSave("unsupported_operation")
        if (request.images.isNotEmpty() && result.contextSnapshot == null) return skipSave("missing_image_snapshot")
        val handoff = request.handoff?.takeIf { it.source == AgentRuntimeWire.AGENT_UI_HANDOFF_SOURCE }
            ?: return skipSave("missing_ui_handoff")
        val payload = AgentUiHandoffPayload.from(handoff.payload)
        val stamp = runBlocking(Dispatchers.IO) { loadHistory(context, payload.conversationId) }?.second
            ?: return skipSave("conversation_not_found")

        val humanHistory = request.history.filter { it.role == "user" }
        val knownUserIds = buildSet {
            humanHistory.forEach { add(it.messageId) }
            result.contextSnapshot?.messages?.forEach { if (it.role == "user") add(it.messageId) }
            if (payload.promptSupplement?.source != AgentRuntimeWire.SUPPLEMENT_SOURCE_BACKGROUND_JOB) {
                add(payload.promptMessageId(request.runId))
            }
            payload.supplements.filter { it.source == AgentRuntimeWire.SUPPLEMENT_SOURCE_USER }
                .forEach { add("user-${request.runId}-supplement-${it.index}") }
        }
        // A completed older run cannot publish a continuation for a newer human turn.
        if (stamp.userMessageId.isBlank() || stamp.userMessageId !in knownUserIds) return skipSave("stamp_mismatch")
        val includedRunIds = humanHistory.mapNotNull {
            it.messageId.takeIf { id -> id.startsWith("user-") }
                ?.removePrefix("user-")?.substringBefore("-supplement-")
        }
        AgentContinuationBaseStore.default(context).save(
            AgentContinuationBaseStore.Base(
                conversationId = payload.conversationId,
                runId = request.runId,
                request = request.copy(images = emptyList(), assistantScreenContext = ""),
                snapshot = result.contextSnapshot,
                transcript = result.transcript,
                savedAt = System.currentTimeMillis(),
                originModelId = request.config.model,
                originModelDisplayName = request.config.modelDisplayName,
                historyUserMessageId = stamp.userMessageId,
                historyUserDigest = stamp.userDigest,
                appliedRuntimeRunIds = (stamp.appliedRunIds + request.effectiveModelSessionId + includedRunIds).distinct(),
            ),
        )
    }

    private fun skipSave(reason: String) {
        AndroidAgentLogger.warn("Continuation base save skipped: reason=$reason")
    }

    fun isFresh(base: AgentContinuationBaseStore.Base, current: HistoryStamp): Boolean =
        base.historyUserMessageId.isNotBlank() && base.historyUserDigest.isNotBlank() &&
            base.historyUserMessageId == current.userMessageId && base.historyUserDigest == current.userDigest &&
            current.appliedRunIds.all { it == base.runId || it in base.appliedRuntimeRunIds }

    fun canWake(base: AgentContinuationBaseStore.Base, resolved: ConversationRuntimeConfigResolver.Resolved,
        current: HistoryStamp): Boolean = resolved.canWakeForTerminalJob && isFresh(base, current)

    fun notice(base: AgentContinuationBaseStore.Base, resolved: ConversationRuntimeConfigResolver.Resolved, text: String): String {
        if (base.originModelId.isBlank() ||
            (base.originModelId == resolved.config.model && !resolved.fellBackToDefault)) return text
        // 环境事实提示，不向模型注入新的执行指令。
        val update = AppStrings.get(R.string.job_notice_model_changed,
            "[运行配置已按当前会话设置更新：模型 %1\$s → %2\$s，思考深度 %3\$s]",
            base.originModelId, resolved.config.model, resolved.config.effectiveReasoningEffort.wireValue)
        return "$text\n$update"
    }
}
