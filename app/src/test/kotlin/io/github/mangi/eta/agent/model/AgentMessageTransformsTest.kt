package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AssistantStopReason
import io.github.mangi.eta.agent.model.provider.EndpointKind
import io.github.mangi.eta.agent.model.provider.OpenAiChatToolCallIdFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentMessageTransformsTest {
    @Test
    fun longPipeSeparatedToolCallIdsNormalizeDeterministicallyWithoutCollisionForAnthropic() {
        val idA = "call_shared_prefix|fc_" + "a".repeat(440)
        val idB = "call_shared_prefix|fc_" + "b".repeat(440)
        val messages = listOf(
            AgentMessage.userText("切换协议继续"),
            AgentMessage.assistant(
                toolCalls = listOf(
                    AgentModelClient.ToolCall(idA, "read_file", "{}"),
                    AgentModelClient.ToolCall(idB, "read_file", "{}"),
                ),
            ),
            AgentMessage.ToolResult(toolCallId = idA, content = "A"),
            AgentMessage.ToolResult(toolCallId = idB, content = "B"),
        )

        val normalized = AgentMessageTransforms.prepareForProvider(
            messages = messages,
            targetEndpoint = EndpointKind.ANTHROPIC_MESSAGES,
        )
        val calls = (normalized[1] as AgentMessage.Assistant).toolCalls
        val resultA = normalized[2] as AgentMessage.ToolResult
        val resultB = normalized[3] as AgentMessage.ToolResult

        val anthropicRegex = Regex("^[a-zA-Z0-9_-]{1,64}$")
        assertTrue(anthropicRegex.matches(calls[0].id))
        assertTrue(anthropicRegex.matches(calls[1].id))
        assertNotEquals(calls[0].id, calls[1].id)
        assertEquals(calls[0].id, resultA.toolCallId)
        assertEquals(calls[1].id, resultB.toolCallId)
    }

    @Test
    fun switchingProtocolStripsForeignReplayStateAndThinkingBlocks() {
        val anthropicTurn = AgentMessage.Assistant(
            blocks = listOf(
                AgentAssistantBlock.Thinking(thinking = "保留思考文本", signature = "anthropic-sig"),
                AgentAssistantBlock.Thinking(thinking = "", signature = "redacted-payload", redacted = true),
                AgentAssistantBlock.Text(text = "回答"),
            ),
            stopReason = AssistantStopReason.END_TURN,
            replayState = ProviderReplayState.AnthropicSignedTurn(),
        )
        val responsesTurn = AgentMessage.assistant(
            content = "后续",
            replayState = ProviderReplayState.OpenAiResponses(
                outputItemsJson = listOf("""{"type":"reasoning","encrypted_content":"secret"}"""),
            ),
        )

        val forResponses = AgentMessageTransforms.prepareForProvider(
            messages = listOf(anthropicTurn, responsesTurn),
            targetEndpoint = EndpointKind.RESPONSES,
        )
        val convertedAnthropic = forResponses[0] as AgentMessage.Assistant
        val keptResponses = forResponses[1] as AgentMessage.Assistant
        assertNull(convertedAnthropic.replayState)
        assertEquals("", convertedAnthropic.reasoningContent)
        assertEquals("回答", convertedAnthropic.textContent)
        assertTrue(convertedAnthropic.blocks.none { it is AgentAssistantBlock.Thinking })
        assertTrue(keptResponses.replayState is ProviderReplayState.OpenAiResponses)
    }

    @Test
    fun nonVisionEndpointsDowngradeUserAndToolImagesToPlaceholders() {
        val image = AgentModelClient.ModelImage("data:image/png;base64,AA==", "image/png", 1)
        val messages = listOf(
            AgentMessage.user("帮我看这两张图", listOf(image, image)),
            AgentMessage.ToolResult(toolCallId = "c1", content = """{"ok":true}"""),
        )

        val downgraded = AgentMessageTransforms.prepareForProvider(
            messages = messages,
            targetEndpoint = EndpointKind.CHAT_COMPLETIONS,
            supportsImages = false,
            toolResultImages = mapOf("c1" to listOf(image)),
        )
        val user = downgraded[0] as AgentMessage.User
        val tool = downgraded[1] as AgentMessage.ToolResult
        assertTrue(user.parts.none { it is AgentUserContentPart.Image })
        assertEquals(2, user.parts.size)
        assertTrue(user.plainText("\n").contains("图片已省略"))
        assertTrue(tool.images.isEmpty())
        assertTrue(tool.content.contains("工具图片已省略"))
        assertFalse(downgraded.toString().contains("base64"))
    }

    @Test
    fun chatCompletionsPipeToolCallIdCollisionsStayWithin40CharLimit() {
        val candidateCollision = "call_12345678901234567890123456_a1b2c3d4"
        val pipeIdA = "call_12345678901234567890123456|fc_" + "x".repeat(80)
        val pipeIdB = "call_12345678901234567890123456|fc_" + "y".repeat(80)
        val precomputedA = AgentMessageTransforms.normalizeChatCompletionsToolCallId(pipeIdA)
        val messages = listOf(
            AgentMessage.userText("第一轮"),
            AgentMessage.assistant(
                toolCalls = listOf(
                    AgentModelClient.ToolCall(precomputedA, "read_file", "{}"),
                ),
            ),
            AgentMessage.ToolResult(toolCallId = precomputedA, content = "existing"),
            AgentMessage.userText("第二轮"),
            AgentMessage.assistant(
                toolCalls = listOf(
                    AgentModelClient.ToolCall(pipeIdA, "read_file", "{}"),
                    AgentModelClient.ToolCall(pipeIdB, "read_file", "{}"),
                    AgentModelClient.ToolCall(candidateCollision, "read_file", "{}"),
                ),
            ),
            AgentMessage.ToolResult(toolCallId = pipeIdA, content = "A"),
            AgentMessage.ToolResult(toolCallId = pipeIdB, content = "B"),
            AgentMessage.ToolResult(toolCallId = candidateCollision, content = "C"),
        )

        val normalized = AgentMessageTransforms.prepareForProvider(
            messages = messages,
            targetEndpoint = EndpointKind.CHAT_COMPLETIONS,
        )
        val secondCalls = (normalized[4] as AgentMessage.Assistant).toolCalls
        assertEquals(3, secondCalls.size)
        assertEquals(3, secondCalls.map { it.id }.toSet().size)
        assertTrue(secondCalls.all { it.id.length <= 40 && !it.id.contains('|') })
        assertNotEquals(precomputedA, secondCalls[0].id)
        assertEquals(secondCalls[0].id, (normalized[5] as AgentMessage.ToolResult).toolCallId)
        assertEquals(secondCalls[1].id, (normalized[6] as AgentMessage.ToolResult).toolCallId)
        assertEquals(secondCalls[2].id, (normalized[7] as AgentMessage.ToolResult).toolCallId)
    }

    @Test
    fun sameProtocolVendorOrModelSwitchStripsForeignSignaturesAndOpaqueReplay() {
        val claudeOrigin = ProviderReplayOrigin(
            endpoint = EndpointKind.ANTHROPIC_MESSAGES,
            sourceType = "anthropic",
            model = "claude-sonnet-5",
        )
        val minimaxOrigin = ProviderReplayOrigin(
            endpoint = EndpointKind.ANTHROPIC_MESSAGES,
            sourceType = "minimax",
            model = "MiniMax-M2.7",
        )
        val opusOrigin = ProviderReplayOrigin(
            endpoint = EndpointKind.ANTHROPIC_MESSAGES,
            sourceType = "anthropic",
            model = "claude-opus-5-5",
        )
        val signedClaudeTurn = AgentMessage.Assistant(
            blocks = listOf(
                AgentAssistantBlock.Thinking(thinking = "可见推理", signature = "sig-claude-sonnet"),
                AgentAssistantBlock.Thinking(thinking = "", signature = "redacted-claude", redacted = true),
                AgentAssistantBlock.Text(text = "先查一下"),
                AgentAssistantBlock.ToolCall(id = "toolu_1", name = "device_info", argumentsJson = "{}"),
            ),
            stopReason = AssistantStopReason.TOOL_USE,
            replayState = ProviderReplayState.AnthropicSignedTurn(origin = claudeOrigin, hasToolCalls = true),
        )
        val toolReply = AgentMessage.ToolResult(toolCallId = "toolu_1", content = "ok")

        val sameOrigin = AgentMessageTransforms.prepareForProvider(
            messages = listOf(signedClaudeTurn, toolReply),
            targetOrigin = claudeOrigin,
        )
        val keptAssistant = sameOrigin[0] as AgentMessage.Assistant
        assertTrue(keptAssistant.replayState is ProviderReplayState.AnthropicSignedTurn)
        assertEquals(2, keptAssistant.blocks.filterIsInstance<AgentAssistantBlock.Thinking>().size)

        for (foreignTarget in listOf(minimaxOrigin, opusOrigin)) {
            val crossTarget = AgentMessageTransforms.prepareForProvider(
                messages = listOf(signedClaudeTurn, toolReply),
                targetOrigin = foreignTarget,
            )
            val stripped = crossTarget[0] as AgentMessage.Assistant
            assertNull(stripped.replayState)
            assertTrue(stripped.blocks.none { it is AgentAssistantBlock.Thinking })
            assertEquals("先查一下", stripped.textContent)
            assertEquals(1, stripped.toolCalls.size)
        }
    }

    @Test
    fun alnum9ChatToolCallIdsNormalizeCrossProviderAndDuplicateBatchesDeterministically() {
        val validExisting = "AbC123xYz"
        val messages = listOf(
            AgentMessage.userText("执行"),
            AgentMessage.assistant(
                toolCalls = listOf(
                    AgentModelClient.ToolCall(validExisting, "lookup", "{}"),
                    AgentModelClient.ToolCall("call_openai_long_id", "lookup", "{}"),
                ),
            ),
            AgentMessage.ToolResult(toolCallId = validExisting, content = "ok-1"),
            AgentMessage.ToolResult(toolCallId = "call_openai_long_id", content = "ok-2"),
            AgentMessage.assistant(
                toolCalls = listOf(
                    AgentModelClient.ToolCall("call_openai_long_id", "lookup", "{}"),
                    AgentModelClient.ToolCall("toolu_01AnthropicId", "lookup", "{}"),
                ),
            ),
            AgentMessage.ToolResult(toolCallId = "call_openai_long_id", content = "ok-3"),
            AgentMessage.ToolResult(toolCallId = "toolu_01AnthropicId", content = "ok-4"),
        )

        val normalized = AgentMessageTransforms.prepareForProvider(
            messages = messages,
            targetOrigin = ProviderReplayOrigin(
                endpoint = EndpointKind.CHAT_COMPLETIONS,
                sourceType = "mistral",
                model = "mistral-large-latest",
            ),
            chatToolCallIdFormat = OpenAiChatToolCallIdFormat.ALNUM_9,
        )
        val alnum9 = Regex("^[a-zA-Z0-9]{9}$")
        val firstCalls = (normalized[1] as AgentMessage.Assistant).toolCalls
        val secondCalls = (normalized[4] as AgentMessage.Assistant).toolCalls
        val allIds = (firstCalls + secondCalls).map { it.id }

        assertEquals(validExisting, firstCalls[0].id)
        assertTrue(allIds.all { alnum9.matches(it) })
        assertEquals(4, allIds.toSet().size)
        assertEquals(firstCalls[0].id, (normalized[2] as AgentMessage.ToolResult).toolCallId)
        assertEquals(firstCalls[1].id, (normalized[3] as AgentMessage.ToolResult).toolCallId)
        assertEquals(secondCalls[0].id, (normalized[5] as AgentMessage.ToolResult).toolCallId)
        assertEquals(secondCalls[1].id, (normalized[6] as AgentMessage.ToolResult).toolCallId)
    }
}
