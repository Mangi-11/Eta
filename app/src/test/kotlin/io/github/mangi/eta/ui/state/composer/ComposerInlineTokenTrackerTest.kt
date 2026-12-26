package io.github.mangi.eta.ui.state.composer

import io.github.mangi.eta.ui.model.ComposerInlineToken
import io.github.mangi.eta.ui.model.ComposerItemPayload
import io.github.mangi.eta.ui.model.ComposerTokenDeletePolicy
import io.github.mangi.eta.ui.model.ComposerTriggerKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposerInlineTokenTrackerTest {

    private fun lightToken(start: Int, text: String = "@长期记忆") = ComposerInlineToken(
        id = "tok-light",
        start = start,
        end = start + text.length,
        displayText = text,
        triggerKind = ComposerTriggerKind.AT,
        deletePolicy = ComposerTokenDeletePolicy.ATOMIC_ONE_STEP,
        payload = ComposerItemPayload.MindVaultRef("memory", null, "长期记忆"),
    )

    private fun heavyToken(start: Int, text: String = "@AgentAppState.kt") = ComposerInlineToken(
        id = "tok-heavy",
        start = start,
        end = start + text.length,
        displayText = text,
        triggerKind = ComposerTriggerKind.AT,
        useMonospace = true,
        deletePolicy = ComposerTokenDeletePolicy.ARMED_TWO_STEP,
        payload = ComposerItemPayload.FileRef("AgentAppState.kt", "/workspace/AgentAppState.kt", false),
    )

    @Test
    fun oneStepAtomicDeleteRemovesEntireLightToken() {
        val token = lightToken(start = 3) // "看看 @长期记忆"
        val decision = ComposerInlineTokenTracker.evaluateInputChange(
            tokens = listOf(token),
            armedTokenId = null,
            origStart = 7,
            origEnd = 8,
            newStart = 7,
            newEnd = 7,
            newText = "看看 @长期记",
            isComposing = false,
        )
        assertFalse(decision.revertBufferChange)
        assertEquals(3..7, decision.expandDeleteRange)
        assertTrue(decision.tokens.isEmpty())
        assertNull(decision.armedTokenId)

        val remaining = ComposerInlineTokenTracker.remainingBufferDeleteBounds(
            expandOriginalRange = decision.expandDeleteRange!!,
            origStart = 7,
            origEnd = 8,
            currentBufferLength = 7,
        )
        assertEquals(3 to 7, remaining)
    }

    @Test
    fun twoStepArmedDeleteArmsFirstThenDeletesOnSecondBackspace() {
        val token = heavyToken(start = 0) // "@AgentAppState.kt" (len 17)

        // 首次退格：回滚缓冲变化并点亮预删高亮态。
        val step1 = ComposerInlineTokenTracker.evaluateInputChange(
            tokens = listOf(token),
            armedTokenId = null,
            origStart = 16,
            origEnd = 17,
            newStart = 16,
            newEnd = 16,
            newText = "@AgentAppState.k",
            isComposing = false,
        )
        assertTrue(step1.revertBufferChange)
        assertEquals("tok-heavy", step1.armedTokenId)
        assertEquals(listOf(token), step1.tokens)
        assertNull(step1.expandDeleteRange)

        // 第二次退格：整块删除。
        val step2 = ComposerInlineTokenTracker.evaluateInputChange(
            tokens = step1.tokens,
            armedTokenId = step1.armedTokenId,
            origStart = 16,
            origEnd = 17,
            newStart = 16,
            newEnd = 16,
            newText = "@AgentAppState.k",
            isComposing = false,
        )
        assertFalse(step2.revertBufferChange)
        assertNull(step2.armedTokenId)
        assertTrue(step2.tokens.isEmpty())
        assertEquals(0..16, step2.expandDeleteRange)
    }

    @Test
    fun shiftsSubsequentTokensOnInsertAndSkipsAtomicDeleteWhileComposing() {
        val token = lightToken(start = 2) // "a @长期记忆"
        val insertDecision = ComposerInlineTokenTracker.evaluateInputChange(
            tokens = listOf(token),
            armedTokenId = "tok-light",
            origStart = 0,
            origEnd = 0,
            newStart = 0,
            newEnd = 3,
            newText = "xyz" + "a @长期记忆",
            isComposing = false,
        )
        assertNull(insertDecision.armedTokenId)
        assertEquals(5, insertDecision.tokens.single().start)
        assertEquals(10, insertDecision.tokens.single().end)

        // 组字期间不得回滚或扩删缓冲。
        val composingDecision = ComposerInlineTokenTracker.evaluateInputChange(
            tokens = listOf(heavyToken(start = 0)),
            armedTokenId = null,
            origStart = 16,
            origEnd = 17,
            newStart = 16,
            newEnd = 16,
            newText = "@AgentAppState.k",
            isComposing = true,
        )
        assertFalse(composingDecision.revertBufferChange)
        assertNull(composingDecision.expandDeleteRange)
    }

    @Test
    fun resolvesGhostHintOnlyWhenCommandClaimedAndArgsEmpty() {
        val skillToken = ComposerInlineToken(
            id = "tok-skill",
            start = 0,
            end = 14,
            displayText = "/skill-creator",
            triggerKind = ComposerTriggerKind.SLASH,
            payload = ComposerItemPayload.Skill("skill-creator", "skill-creator"),
            argumentHint = "输入任务说明",
        )
        assertEquals(
            "输入任务说明",
            ComposerInlineTokenTracker.resolveGhostArgumentHint("/skill-creator ", listOf(skillToken), isComposing = false),
        )
        assertNull(
            ComposerInlineTokenTracker.resolveGhostArgumentHint("/skill-creator ", listOf(skillToken), isComposing = true),
        )
        assertNull(
            ComposerInlineTokenTracker.resolveGhostArgumentHint("/skill-creator 帮我", listOf(skillToken), isComposing = false),
        )
        assertNotNull(
            ComposerInlineTokenTracker.reconcile(listOf(skillToken), "/skill-creator 帮我").singleOrNull(),
        )
    }
}
