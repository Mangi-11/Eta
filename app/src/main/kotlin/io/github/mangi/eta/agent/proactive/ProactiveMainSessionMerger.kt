package io.github.mangi.eta.agent.proactive

import android.content.Context
import io.github.mangi.eta.data.repository.PersonalAssistantUnreadStore
import io.github.mangi.eta.ui.MainActivity
import androidx.room.withTransaction
import io.github.mangi.eta.agent.model.AgentConversationCodec
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.data.db.ConversationMessageEntity
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.db.ProactiveRunEntity
import io.github.mangi.eta.data.model.ProactiveMessageMeta
import io.github.mangi.eta.data.model.ProactiveRunStatus
import io.github.mangi.eta.data.repository.PersonalAssistantSessionRepository
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow

internal data class ProactiveMergeEvent(val conversationId: String, val messageId: String, val updatedAt: Long)

/** 单个事务写入消息、模型上下文、日志与交付状态。 */
internal object ProactiveMainSessionMerger {
    private val events = MutableSharedFlow<ProactiveMergeEvent>(extraBufferCapacity = 32)
    val updates = events.asSharedFlow()

    internal fun markerId(runId: String) = "proactive-origin-$runId"
    internal fun messageId(runId: String) = "proactive-assistant-$runId"
    internal fun isDeliveryMessage(id: String) = id.startsWith("proactive-origin-") || id.startsWith("proactive-assistant-")

    internal suspend fun append(
        database: EtaDatabase, run: ProactiveRunEntity, text: String, meta: ProactiveMessageMeta, now: Long,
        status: ProactiveRunStatus = ProactiveRunStatus.DELIVERED,
    ): ProactiveMergeEvent? = database.withTransaction {
        val dao = database.conversationDao()
        val id = PersonalAssistantSessionRepository.ensure(dao, now)
        val messageId = messageId(run.id)
        if (dao.hasMessage(id, messageId)) return@withTransaction null
        val index = dao.nextMessageIndex(id)
        val marker = "[主动消息 · ${run.label.take(120)}]"
        val summary = summary(text, meta)
        val markerId = markerId(run.id)
        dao.insertMessages(listOf(
            ConversationMessageEntity(markerId, id, index, "job_notice", marker,
                origin = run.origin, originLabel = run.label),
            ConversationMessageEntity(messageId, id, index + 1, "assistant", text,
                renderMarkdown = true, origin = run.origin, originLabel = run.label,
                proactiveMetaJson = ProactiveTurnPostProcessor.encode(meta)),
        ))
        val previous = dao.contextCheckpoint(id)
        val turn = listOf(
            AgentModelClient.ConversationMessage(AgentConversationCodec.JOB_NOTICE_ROLE, marker, messageId = markerId),
            AgentModelClient.ConversationMessage("assistant", summary, messageId = messageId),
        )
        val history = AgentConversationCodec.decodeTranscript(previous?.historyJson)
        val journal = AgentConversationCodec.decodeTranscript(previous?.journalJson).ifEmpty { history }
        dao.updateContextCheckpoint(id,
            AgentConversationCodec.encodeConversationCheckpoint(history + turn),
            AgentConversationCodec.encodeTranscriptForStorage(journal + turn))
        dao.touchConversation(id, now)
        database.proactiveDao().saveRun(run.copy(status = status.wireValue,
            summary = summary.take(300), mergedMessageId = messageId, finishedAt = now))
        ProactiveMergeEvent(id, messageId, now)
    }

    suspend fun publish(context: Context, event: ProactiveMergeEvent) {
        PersonalAssistantUnreadStore.get(context).recordDelivery(event.messageId, event.updatedAt, MainActivity.isInForeground)
        events.emit(event)
    }

    fun summary(text: String, meta: ProactiveMessageMeta): String = buildList {
        if (text.isNotBlank()) add(text.take(2200))
        meta.goalUpdates.forEach { add("目标 ${it.goalId} · ${it.progress}% · ${it.note.take(400)}") }
        meta.goalsCreated.forEach { add("新目标 ${it.title}") }
        meta.feed.forEach { add("${it.title}：${it.body.take(570)}") }
    }.joinToString("\n").take(3000)
}
