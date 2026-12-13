package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentSensitiveTranscriptTest {
    @Test
    fun durableTranscriptPreservesToolArgumentsAndResultsWhileOmittingInlineImages() {
        val callId = "call_personal"
        val messages = listOf(
            AgentMessage.assistant(
                toolCalls = listOf(
                    AgentModelClient.ToolCall(
                        id = callId,
                        name = "search_notification_history",
                        argumentsJson = """{"query":"快递","max_age_hours":24}""",
                    ),
                ),
            ),
            AgentMessage.ToolResult(
                toolCallId = callId,
                content = """{"ok":true,"items":[{"title":"顺丰速运","text":"快件已签收"}]}""",
                images = listOf(
                    AgentModelClient.ModelImage(
                        reference = "data:image/png;base64,INLINE_IMAGE_BYTES",
                        mimeType = "image/png",
                        bytes = 128,
                    ),
                ),
            ),
        )

        val encoded = AgentConversationCodec.transcript(messages, startIndex = 0)
            .joinToString { it.content + it.toolCallsJson }

        assertTrue(encoded.contains("快递"))
        assertTrue(encoded.contains("快件已签收"))
        assertFalse(encoded.contains("redacted"))
        assertFalse(encoded.contains("INLINE_IMAGE_BYTES"))
    }
}
