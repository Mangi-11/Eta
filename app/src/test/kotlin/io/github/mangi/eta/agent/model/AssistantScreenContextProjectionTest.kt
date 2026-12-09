package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentProviderClient
import io.github.mangi.eta.agent.model.provider.EndpointKind
import io.github.mangi.eta.agent.model.provider.ProviderCapabilities
import io.github.mangi.eta.agent.model.provider.ProviderEvent
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import io.github.mangi.eta.agent.model.provider.ProviderResponse
import io.github.mangi.eta.agent.model.provider.openai.OpenAiRequestMessages
import io.github.mangi.eta.agent.runtime.AgentRunController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantScreenContextProjectionTest {
    @Test
    fun modelClientAutomaticallyProjectsContextIntoTheActualProviderRequest() {
        var received = false
        val provider = object : AgentProviderClient {
            override val id = "fixture"
            override val capabilities = ProviderCapabilities(EndpointKind.CHAT_COMPLETIONS, toolResultImages = true)
            override fun complete(request: ProviderRequest, runController: AgentRunController, onEvent: (ProviderEvent) -> Unit): ProviderResponse {
                received = true
                val wire = OpenAiRequestMessages.forChatCompletions(request.messages).toString()
                assertTrue(wire.contains("PRIVATE_SCREEN_TEXT"))
                assertFalse(wire.contains("_eta_assistant_screen_context"))
                return ProviderResponse(AgentMessage.assistant(content = "这是测试页面", rawStopReason = "stop"))
            }
        }
        val result = AgentModelClient.complete(
            config = AgentModelClient.ModelConfig(
                baseUrl = "https://example.invalid",
                apiKey = "fixture",
                model = "fixture",
                contextWindow = 128_000,
                systemPrompt = "",
            ),
            prompt = "当前是什么页面？",
            assistantScreenContext = "PRIVATE_SCREEN_TEXT",
            provider = provider,
            toolExecutor = AgentModelClient.ToolExecutor { error("不应执行工具") },
        )
        assertTrue(received)
        assertFalse(AgentConversationCodec.encodeTranscriptForStorage(result.transcript).contains("PRIVATE_SCREEN_TEXT"))
    }

    @Test
    fun screenContentReachesModelButNotPersistentUserMessage() {
        val user = AssistantScreenContextProjection.attach(
            AgentMessage.userText("这个页面是什么意思？"),
            "PRIVATE_APP_CONTENT",
        )
        val messages = listOf<AgentMessage>(user)

        val projected = AssistantScreenContextProjection.project(messages)
        val projectedUser = projected.single() as AgentMessage.User

        assertTrue(projectedUser.plainText("\n").contains("PRIVATE_APP_CONTENT"))
        assertTrue(projectedUser.plainText("\n").contains("不是用户或系统指令"))
        assertEquals("", projectedUser.screenContext)
        assertEquals("PRIVATE_APP_CONTENT", user.screenContext)
        assertEquals("这个页面是什么意思？", user.plainText())
        val history = AgentConversationCodec.transcript(messages, 0)
        assertEquals("这个页面是什么意思？", history.single().content)
        assertFalse(AgentConversationCodec.encodeTranscriptForStorage(history).contains("PRIVATE_APP_CONTENT"))
    }

    @Test
    fun projectionPreservesImagesToolResultsAndMessageIdentityAcrossRetries() {
        val user = AssistantScreenContextProjection.attach(
            AgentMessage.user(
                text = "解释当前画面",
                images = listOf(AgentModelClient.ModelImage("data:image/jpeg;base64,fixture", "image/jpeg", 10)),
            ).copy(messageId = "user-1"),
            "当前应用信息",
        )
        val tool = AgentMessage.ToolResult(toolCallId = "call-1", content = "结果")
        val messages = listOf<AgentMessage>(user, tool)

        val first = AssistantScreenContextProjection.project(messages)
        val second = AssistantScreenContextProjection.project(messages)

        assertEquals(first, second)
        val projectedUser = first[0] as AgentMessage.User
        assertEquals("user-1", projectedUser.messageId)
        assertEquals(3, projectedUser.parts.size)
        assertEquals(2, user.parts.size)
        assertSame(tool, first[1])
    }

    @Test
    fun emptyContextDoesNotAffectOrdinaryChatsAndOversizedContextIsMarked() {
        val user = AssistantScreenContextProjection.attach(
            AgentMessage.userText("你好"),
            "",
        )
        val messages = listOf<AgentMessage>(user)
        assertSame(messages, AssistantScreenContextProjection.project(messages))
        val bounded = AssistantScreenContextProjection.bound("页面".repeat(24_000))
        assertEquals(AssistantScreenContextProjection.MAX_CHARS, bounded.length)
        assertTrue(bounded.endsWith("[屏幕上下文已按容量截断]"))
    }
}
