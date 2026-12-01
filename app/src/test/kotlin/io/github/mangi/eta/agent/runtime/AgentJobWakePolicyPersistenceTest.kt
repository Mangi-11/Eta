package io.github.mangi.eta.agent.runtime

import android.app.Application
import android.content.Context
import io.github.mangi.eta.agent.model.AgentContextSnapshot
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeWire
import io.github.mangi.eta.agent.runtime.ipc.AgentUiHandoffPayload
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.data.db.ConversationEntity
import io.github.mangi.eta.data.db.ConversationMessageEntity
import io.github.mangi.eta.data.db.EtaDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class AgentJobWakePolicyPersistenceTest {
    private val config = AgentModelClient.ModelConfig(baseUrl = "https://example.invalid", apiKey = "fixture",
        model = "model-a", systemPrompt = "", terminalTools = true,
        reasoningEffort = io.github.mangi.eta.data.model.ReasoningEffort.LOW)
    private val resolved = ConversationRuntimeConfigResolver.Resolved(config, "local-a", false, true)
    private val user = ConversationMessageEntity("user-origin", "c", 0, "user", "原任务")

    @Test fun regeneratedTurnSavesAWakeableBaseUsingTheOriginalUserMessageId() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val originalUser = user.copy(id = "user-run-original", conversationId = "regenerated")
        saveHumanTurns(context, originalUser)
        val request = requestFor(originalUser, "run-regenerated")
        AgentJobWakePolicy.saveCompletedTurn(context, request, AgentRuntimeWire.RunResult(request.runId, true, "done"))

        val saved = requireNotNull(AgentContinuationBaseStore.default(context).load(originalUser.conversationId))
        val current = requireNotNull(AgentJobWakePolicy.loadHistory(context, originalUser.conversationId)).second
        assertEquals(request.runId, saved.runId)
        assertEquals(originalUser.id, saved.historyUserMessageId)
        assertTrue(AgentJobWakePolicy.isFresh(saved, current))
        assertTrue(AgentJobWakePolicy.canWake(saved, resolved, current))
        val wake = AgentContinuationBuilder.buildJobNotice(saved, "Job completed", "job-1")
        assertEquals(originalUser.id, wake.history.last { it.role == "user" }.messageId)
    }

    @Test fun olderRunCannotPublishABaseForANewerHumanTurn() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val originalUser = user.copy(id = "user-run-original", conversationId = "stale")
        val newerUser = originalUser.copy(id = "user-run-newer", sortIndex = 1, content = "New prompt")
        saveHumanTurns(context, originalUser, newerUser)
        val request = requestFor(originalUser, "run-regenerated").copy(history = listOf(
            AgentModelClient.ConversationMessage("user", "Previous turn", messageId = "user-run-earlier"),
        ))
        val store = AgentContinuationBaseStore.default(context)
        AgentJobWakePolicy.saveCompletedTurn(context, request, AgentRuntimeWire.RunResult(request.runId, true, "old"))
        assertNull(store.load(originalUser.conversationId))

        val newer = requestFor(newerUser, "run-newer")
        AgentJobWakePolicy.saveCompletedTurn(context, newer, AgentRuntimeWire.RunResult(newer.runId, true, "new"))
        AgentJobWakePolicy.saveCompletedTurn(context, request, AgentRuntimeWire.RunResult(request.runId, true, "old"))
        assertEquals(newer.runId, store.load(originalUser.conversationId)?.runId)
    }

    @Test fun completedSnapshotCanCarryTheCanonicalUserIdAfterCompaction() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val originalUser = user.copy(id = "user-run-original", conversationId = "compacted")
        saveHumanTurns(context, originalUser)
        val request = requestFor(originalUser, "run-compacted").let {
            it.copy(handoff = it.handoff?.copy(payload = originalUser.conversationId))
        }
        val snapshot = AgentContextSnapshot(operationId = request.runId, messages = listOf(
            AgentModelClient.ConversationMessage("user", originalUser.content, messageId = originalUser.id),
        ))
        AgentJobWakePolicy.saveCompletedTurn(context, request,
            AgentRuntimeWire.RunResult(request.runId, true, "done", contextSnapshot = snapshot))

        val saved = requireNotNull(AgentContinuationBaseStore.default(context).load(originalUser.conversationId))
        assertEquals(originalUser.id, saved.historyUserMessageId)
        assertEquals(snapshot, saved.snapshot)
    }

    private fun requestFor(message: ConversationMessageEntity, runId: String) =
        AgentRuntimeWire.RunRequest(runId, message.content, config, emptyList(), handoff = AgentRuntimeWire.EntryHandoff(
            runId, AgentRuntimeWire.AGENT_UI_HANDOFF_SOURCE,
            AgentUiHandoffPayload(message.conversationId, promptMessageId = message.id).toJson(),
        ))

    private suspend fun saveHumanTurns(context: Context, vararg messages: ConversationMessageEntity) {
        val dao = EtaDatabase.get(context).conversationDao()
        dao.ensureConversationRow(ConversationEntity(messages.first().conversationId, "Fixture", false,
            createdAt = 1, updatedAt = 1))
        dao.insertMessages(messages.toList())
    }
}
