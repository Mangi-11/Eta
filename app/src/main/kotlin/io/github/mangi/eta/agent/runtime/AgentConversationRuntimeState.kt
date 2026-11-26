package io.github.mangi.eta.agent.runtime

import android.content.Context
import androidx.room.withTransaction
import io.github.mangi.eta.agent.model.AgentContextTokenBaseline
import io.github.mangi.eta.agent.model.AgentTokenEstimator
import io.github.mangi.eta.agent.model.provider.AgentModelClient.ConversationMessage
import io.github.mangi.eta.agent.tool.AgentToolCapabilities
import io.github.mangi.eta.agent.subagent.SubagentSessionStore
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import io.github.mangi.eta.data.db.EtaDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Independently updated metadata; UI history saves preserve this checkpoint field. */
@Serializable
internal data class AgentConversationRuntimeState(
    val version: Int = 1,
    val tokenBaseline: AgentContextTokenBaseline? = null,
    val subagents: List<SubagentSessionStore.StoredSession> = emptyList(),
    val frozenPrefix: FrozenPrefixState? = null,
    val consecutiveJobWakes: Int = 0,
) {
    fun encode(): String = codec.encodeToString(this)

    companion object {
        private val codec = Json { ignoreUnknownKeys = true }

        fun inheritBranchBaseline(
            raw: String,
            rawHistory: List<ConversationMessage>,
            history: List<ConversationMessage>,
            branchHistory: List<ConversationMessage>,
        ): String? {
            val runtime = runCatching { decode(raw) }.getOrNull() ?: return null
            val baseline = runtime.tokenBaseline
            val branchBaseline = baseline?.takeIf {
                it.messageCount in 1..rawHistory.size && history.size <= rawHistory.size &&
                    history.indices.all { index -> history[index] == rawHistory[index] } &&
                    AgentTokenEstimator.fingerprint(rawHistory.take(it.messageCount)) == it.fingerprint
            }?.let {
                val delta = AgentTokenEstimator.messages(history) -
                    AgentTokenEstimator.messages(rawHistory.take(it.messageCount))
                it.copy(
                    lastContextTokens = AgentTokenEstimator.bounded(it.lastContextTokens.toLong() + delta),
                    messageCount = branchHistory.size,
                    fingerprint = AgentTokenEstimator.fingerprint(branchHistory),
                )
            }
            return branchBaseline?.let { AgentConversationRuntimeState(tokenBaseline = it).encode() }
        }

        fun decode(raw: String?): AgentConversationRuntimeState = if (raw.isNullOrBlank()) {
            AgentConversationRuntimeState()
        } else codec.decodeFromString<AgentConversationRuntimeState>(raw).also { require(it.version == 1) }
    }
}

/** Prompt inputs and published declarations are scoped to a single epoch in the conversation row. */
@Serializable
internal data class FrozenPrefixState(
    val epoch: Epoch,
    val capabilities: AgentToolCapabilities,
    val prompt: Prompt,
    val publishedToolsJson: String,
    val nativeGroups: Set<String> = emptySet(),
    val toolLoadingMode: String? = null,
    val reselectNativeGroupsOnResume: Boolean = false,
) {
    @Serializable
    data class Epoch(
        val modelKey: String,
        val configurationRevision: String,
        val compactionEpoch: String,
    )

    @Serializable
    data class Prompt(
        val systemMessagesJson: String,
        val segmentMetadata: Map<Int, SegmentMetadata> = emptyMap(),
    )

    @Serializable
    data class SegmentMetadata(val id: String, val overridden: Boolean)

}

internal object AgentConversationRuntimeStore {
    fun tryConsumeJobWake(context: Context, conversationId: String, limit: Int): Boolean {
        var consumed = false
        update(context, conversationId) { state ->
            if (state.consecutiveJobWakes >= limit) state else {
                consumed = true
                state.copy(consecutiveJobWakes = state.consecutiveJobWakes + 1)
            }
        }
        return consumed
    }

    fun resetJobWakes(context: Context, conversationId: String) {
        update(context, conversationId) { it.copy(consecutiveJobWakes = 0) }
    }

    fun load(context: Context, conversationId: String): AgentConversationRuntimeState = runBlocking(Dispatchers.IO) {
        val database = EtaDatabase.get(context)
        database.withTransaction {
            val dao = database.conversationDao()
            val row = dao.contextCheckpointRow(conversationId)
            AgentConversationRuntimeState.decode(row?.let {
                dao.restoreText("conversation_context_checkpoints", conversationId, "runtime", it.runtimeStateJson)
            })
        }
    }

    fun update(context: Context, conversationId: String,
        transform: (AgentConversationRuntimeState) -> AgentConversationRuntimeState,
    ) = runBlocking(Dispatchers.IO) {
        val database = EtaDatabase.get(context)
        database.withTransaction {
            val dao = database.conversationDao()
            val row = dao.contextCheckpointRow(conversationId)
            val previous = AgentConversationRuntimeState.decode(row?.let {
                dao.restoreText("conversation_context_checkpoints", conversationId, "runtime", it.runtimeStateJson)
            })
            dao.updateRuntimeState(conversationId, transform(previous).encode())
        }
    }
}

/** Restores and checkpoints conversation-scoped state from the runtime worker. */
internal class AgentRunConversationState(
    private val context: Context,
    private val conversationId: String?,
    private val conversationKey: String,
) {
    val restored = conversationId?.let { id ->
        runCatching { AgentConversationRuntimeStore.load(context, id) }.getOrNull()
    }

    init {
        restored?.let { SubagentSessionStore.restore(conversationKey, it.subagents) }
    }

    fun saveSubagents() = save("agent_child_state_save_failed") {
        it.copy(subagents = SubagentSessionStore.export(conversationKey))
    }

    fun saveFrozenPrefix(prefix: FrozenPrefixState) = save("agent_frozen_prefix_save_failed") {
        it.copy(frozenPrefix = prefix)
    }

    fun saveTokenBaseline(baseline: AgentContextTokenBaseline?) = save("agent_token_baseline_save_failed") {
        it.copy(tokenBaseline = baseline)
    }

    private fun save(
        logKey: String,
        update: (AgentConversationRuntimeState) -> AgentConversationRuntimeState,
    ) {
        val id = conversationId ?: return
        runCatching { AgentConversationRuntimeStore.update(context, id, update) }
            .onFailure { error ->
                AndroidAgentLogger.warnThrottled(logKey) {
                    "Agent conversation runtime state persistence failed: type=${error.safeLogType()}"
                }
            }
    }
}
