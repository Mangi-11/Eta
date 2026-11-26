package io.github.mangi.eta.agent.subagent

import kotlinx.serialization.Serializable
import io.github.mangi.eta.agent.model.AgentToolBatchRecovery
import io.github.mangi.eta.agent.model.AgentConversationCodec
import io.github.mangi.eta.agent.model.AgentContextTokenBaseline
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.runtime.FrozenPrefixState
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 会话内 Subagent 实例上下文缓存，供主 Agent 通过 `resume` 续接已有的 Subagent。
 */
internal object SubagentSessionStore {
    private const val MAX_CONVERSATIONS = 16
    private const val MAX_AGENTS_PER_CONVERSATION = 16
    private const val MAX_HISTORY_MESSAGES_PER_AGENT = 64

    class Entry(
        val subagentId: String,
        val profile: SubagentProfile,
        @Volatile var history: List<AgentModelClient.ConversationMessage> = emptyList(),
        val running: AtomicBoolean = AtomicBoolean(false),
    ) {
        @Volatile var tokenBaseline: AgentContextTokenBaseline? = null
        @Volatile var frozenPrefix: FrozenPrefixState? = null
    }

    @Serializable
    data class StoredSession(
        val subagentId: String,
        val profile: SubagentProfile,
        val history: List<AgentModelClient.ConversationMessage>,
        val tokenBaseline: AgentContextTokenBaseline? = null,
        val frozenPrefix: FrozenPrefixState? = null,
    )

    private class ConversationBucket {
        val sequence = AtomicInteger(0)
        val entries = object : LinkedHashMap<String, Entry>(8, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?): Boolean =
                size > MAX_AGENTS_PER_CONVERSATION && eldest?.value?.running?.get() != true
        }
    }

    private val lock = Any()
    private val buckets = object : LinkedHashMap<String, ConversationBucket>(8, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, ConversationBucket>?,
        ): Boolean = size > MAX_CONVERSATIONS
    }

    fun create(conversationKey: String, profile: SubagentProfile): Entry = synchronized(lock) {
        val bucket = buckets.getOrPut(conversationKey) { ConversationBucket() }
        val id = "sub_${bucket.sequence.incrementAndGet()}"
        val entry = Entry(subagentId = id, profile = profile, running = AtomicBoolean(true))
        bucket.entries[id] = entry
        entry
    }

    fun get(conversationKey: String, subagentId: String): Entry? = synchronized(lock) {
        buckets[conversationKey]?.entries?.get(subagentId)
    }

    fun complete(
        conversationKey: String,
        subagentId: String,
        updatedHistory: List<AgentModelClient.ConversationMessage>,
    ) {
        synchronized(lock) {
            val entry = buckets[conversationKey]?.entries?.get(subagentId) ?: return
            val history = if (entry.tokenBaseline == null) boundHistory(updatedHistory) else updatedHistory
            entry.history = AgentToolBatchRecovery.completeInterrupted(history)
            entry.running.set(false)
        }
    }

    fun releaseRunning(conversationKey: String, subagentId: String) {
        synchronized(lock) {
            buckets[conversationKey]?.entries?.get(subagentId)?.running?.set(false)
        }
    }

    fun export(conversationKey: String): List<StoredSession> = synchronized(lock) {
        buckets[conversationKey]?.entries?.values.orEmpty().map { entry ->
            val safe = AgentConversationCodec.decodeTranscript(AgentConversationCodec.encodeTranscriptForStorage(entry.history))
            StoredSession(entry.subagentId, entry.profile, AgentToolBatchRecovery.completeInterrupted(safe),
                entry.tokenBaseline, entry.frozenPrefix)
        }
    }

    fun restore(conversationKey: String, sessions: List<StoredSession>) = synchronized(lock) {
        val bucket = buckets.getOrPut(conversationKey) { ConversationBucket() }
        sessions.forEach { stored ->
            if (stored.subagentId !in bucket.entries) {
                bucket.entries[stored.subagentId] = Entry(stored.subagentId, stored.profile,
                    AgentToolBatchRecovery.completeInterrupted(stored.history)).also {
                    it.tokenBaseline = stored.tokenBaseline
                    it.frozenPrefix = stored.frozenPrefix
                }
            }
            val sequence = stored.subagentId.removePrefix("sub_").toIntOrNull() ?: 0
            bucket.sequence.set(maxOf(bucket.sequence.get(), sequence))
        }
    }

    internal fun clearForTests() = synchronized(lock) { buckets.clear() }

    fun clearConversation(conversationKey: String) {
        if (conversationKey.isBlank()) return
        synchronized(lock) {
            buckets.remove(conversationKey)
        }
    }

    /** 保留最近窗口并从完整的 user 边界切齐，避免孤立 tool 消息破坏下次 resume 协议。 */
    private fun boundHistory(
        history: List<AgentModelClient.ConversationMessage>,
    ): List<AgentModelClient.ConversationMessage> {
        if (history.size <= MAX_HISTORY_MESSAGES_PER_AGENT) return history
        val dropTarget = history.size - MAX_HISTORY_MESSAGES_PER_AGENT
        val startIndex = (dropTarget until history.size)
            .firstOrNull { history[it].role == "user" }
            ?: dropTarget
        return history.subList(startIndex, history.size).toList()
    }
}
