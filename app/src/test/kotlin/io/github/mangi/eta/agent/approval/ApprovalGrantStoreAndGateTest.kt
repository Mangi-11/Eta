package io.github.mangi.eta.agent.approval

import io.github.mangi.eta.data.model.PersonalAssistantSession
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import io.github.mangi.eta.agent.runtime.AgentRunController
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ApprovalGrantStoreAndGateTest {
    @get:Rule val temporary = TemporaryFolder()

    private val outbound = ToolRiskAssessment(ToolRiskClass.OUTBOUND, "发送", "recipient")

    @Test
    fun grantLevelsAndSafetyInvariantsSurviveReload() {
        val root = temporary.newFolder()
        val store = ApprovalGrantStore(root) { 21L }
        assertTrue(store.grant("send_sms", outbound, ApprovalGrantScope.CONVERSATION, "one"))
        assertTrue(store.allows("send_sms", outbound, "one"))
        assertFalse(store.allows("send_sms", outbound, "two"))
        assertFalse(store.allows("send_sms", outbound.copy(target = "another"), "one"))
        assertFalse(ApprovalGrantStore(root).allows("send_sms", outbound, "one"))
        store.clearConversation("one")
        assertFalse(store.allows("send_sms", outbound, "one"))

        val money = outbound.copy(riskClass = ToolRiskClass.MONEY)
        assertFalse(store.grant("send_sms", money, ApprovalGrantScope.CONVERSATION, "one"))
        assertTrue(store.grant("send_sms", money, ApprovalGrantScope.ALWAYS, null))
        val reloaded = ApprovalGrantStore(root)
        assertTrue(reloaded.allows("send_sms", money, null))
        assertFalse(reloaded.allows("make_call", money, null))
        assertEquals(21L, reloaded.alwaysGrants.value.single().grantedAt)

        val warning = money.copy(warnings = listOf("always ask"))
        val handoff = money.copy(requiresHumanHandoff = true)
        for (hazard in listOf(warning, handoff)) {
            assertFalse(reloaded.allows("send_sms", hazard, "one"))
            assertFalse(reloaded.grant("send_sms", hazard, ApprovalGrantScope.ALWAYS, null))
            assertFalse(reloaded.grant("send_sms", hazard, ApprovalGrantScope.CONVERSATION, "one"))
        }
        assertFalse(reloaded.grant("send_sms", outbound.copy(target = " "), ApprovalGrantScope.ALWAYS, null))
        reloaded.revoke(reloaded.alwaysGrants.value.single().key)
        assertTrue(ApprovalGrantStore(root).alwaysGrants.value.isEmpty())
        assertTrue(reloaded.grant("send_sms", outbound, ApprovalGrantScope.ALWAYS, null))
        reloaded.clearAll()
        assertFalse(reloaded.allows("send_sms", outbound, "one"))
    }

    @Test
    fun fifoAllowsOnlyActiveRequestAndCancellationImmediatelyPromotesNext() = runBlocking {
        val gate = ToolApprovalGate(ApprovalGrantStore(temporary.newFolder()), timeoutMs = 5_000)
        val firstController = AgentRunController()
        val secondController = AgentRunController()
        val first = async(start = CoroutineStart.UNDISPATCHED) {
            gate.evaluate("one", "chat", "send_sms", outbound, firstController)
        }
        val active = checkNotNull(gate.pending.value)
        val second = async(start = CoroutineStart.UNDISPATCHED) {
            gate.evaluate("two", "chat", "send_sms", outbound, secondController)
        }
        assertEquals(1, gate.queuedCount.value)
        firstController.cancel()
        assertEquals(ApprovalDecision.DENY, first.await())
        assertEquals("two", gate.pending.value?.runId)
        assertFalse(gate.resolve(active.id, ApprovalDecision.ALLOW_ONCE))
        assertTrue(gate.resolve(checkNotNull(gate.pending.value).id, ApprovalDecision.ALLOW_ONCE))
        assertEquals(ApprovalDecision.ALLOW_ONCE, second.await())
        assertFalse(gate.grants.allows("send_sms", outbound, "chat"))
        assertNull(gate.pending.value)
    }

    @Test
    fun proactiveRunsUseConversationLinkWithoutReusingOrOfferingItsGrant() = runBlocking {
        val store = ApprovalGrantStore(temporary.newFolder())
        val id = PersonalAssistantSession.CONVERSATION_ID
        assertTrue(store.grant("send_sms", outbound, ApprovalGrantScope.CONVERSATION, id))
        val gate = ToolApprovalGate(store)
        val decision = async(start = CoroutineStart.UNDISPATCHED) {
            gate.evaluate("feed", id, "send_sms", outbound, AgentRunController(), allowConversation = false)
        }
        val request = checkNotNull(gate.pending.value)
        assertEquals(id, request.conversationId)
        assertFalse(request.canGrantConversation)
        assertTrue(request.canGrantAlways)
        assertFalse(gate.resolve(request.id, ApprovalDecision.ALLOW_CONVERSATION))
        assertTrue(gate.resolve(request.id, ApprovalDecision.DENY))
        assertEquals(ApprovalDecision.DENY, decision.await())
        store.clearConversation(id)
        assertFalse(store.allows("send_sms", outbound, id))
    }

    @Test
    fun slowPendingCallbackDoesNotHoldResolveOrCancellationLock() = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val gate = ToolApprovalGate(ApprovalGrantStore(temporary.newFolder()), timeoutMs = 5_000,
            onPending = { entered.countDown(); release.await(5, TimeUnit.SECONDS) })
        val controller = AgentRunController()
        val decision = async(start = CoroutineStart.UNDISPATCHED) {
            gate.evaluate("routine", null, "send_sms", outbound, controller)
        }
        val executor = Executors.newSingleThreadExecutor()
        try {
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            val id = checkNotNull(gate.pending.value).id
            assertTrue(executor.submit<Boolean> { gate.resolve(id, ApprovalDecision.ALLOW_ONCE) }.get(2, TimeUnit.SECONDS))
            assertEquals(ApprovalDecision.ALLOW_ONCE, decision.await())
            assertNull(gate.pending.value)
        } finally {
            release.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun handoffRejectsGrantsAndTimeoutClearsPendingRequest() = runBlocking {
        val gate = ToolApprovalGate(ApprovalGrantStore(temporary.newFolder()), timeoutMs = 2_000)
        var surfaced = false
        val handoff = async(start = CoroutineStart.UNDISPATCHED) {
            gate.evaluate("one", "chat", "browser_use", outbound.copy(requiresHumanHandoff = true),
                AgentRunController(), onHandoff = { surfaced = true })
        }
        val request = checkNotNull(gate.pending.value)
        assertTrue(surfaced)
        assertFalse(request.canGrantAlways)
        assertFalse(request.canGrantConversation)
        assertFalse(gate.resolve(request.id, ApprovalDecision.ALLOW_ONCE))
        assertTrue(gate.resolve(request.id, ApprovalDecision.HANDOFF_COMPLETED))
        assertEquals(ApprovalDecision.HANDOFF_COMPLETED, handoff.await())

        val timeout = ToolApprovalGate(gate.grants, timeoutMs = 15)
        assertEquals(ApprovalDecision.TIMEOUT,
            timeout.evaluate("two", "chat", "send_sms", outbound, AgentRunController()))
        assertNull(timeout.pending.value)
        assertEquals(0, timeout.queuedCount.value)
    }
}
