package io.github.mangi.eta.agent.model.provider

import io.github.mangi.eta.agent.model.AgentAssistantBlock
import io.github.mangi.eta.agent.model.AgentMessage
import io.github.mangi.eta.agent.model.AgentToolDefinition
import io.github.mangi.eta.agent.model.provider.anthropic.AnthropicMessagesRequest
import io.github.mangi.eta.agent.model.provider.gemini.GeminiGenerateContentRequest
import io.github.mangi.eta.agent.model.provider.gemini.GeminiInteractionsRequest
import io.github.mangi.eta.agent.model.provider.gemini.VertexGenerateContentRequest
import io.github.mangi.eta.agent.model.provider.openai.OpenAiChatCompletionsProvider
import io.github.mangi.eta.agent.model.provider.openai.ResponsesRequestBuilder
import io.github.mangi.eta.data.model.ModelReasoningCapabilities
import io.github.mangi.eta.data.model.ProviderSourceTypes
import io.github.mangi.eta.data.model.ProviderTypes
import io.github.mangi.eta.data.model.ReasoningEffort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolCompatTest {
    private val largeBase64Image = AgentModelClient.ModelImage(
        reference = "data:image/jpeg;base64," + "A".repeat(300_000),
        mimeType = "image/jpeg",
        bytes = 225_000,
    )

    @Test
    fun estimateInputTokensSkipsImageBase64AndWeightsCjkText() {
        val asciiTokens = ProtocolCompat.estimateInputTokens(
            messages = listOf(AgentMessage.userText("a".repeat(400))),
        )
        assertEquals(100, asciiTokens)

        val cjkTokens = ProtocolCompat.estimateInputTokens(
            messages = listOf(AgentMessage.userText("中".repeat(400))),
        )
        assertEquals(300, cjkTokens)

        val mediaTokens = ProtocolCompat.estimateInputTokens(
            messages = listOf(
                AgentMessage.user(
                    text = "看看这几张图",
                    images = List(4) { largeBase64Image },
                ),
                AgentMessage.Assistant(
                    blocks = listOf(
                        AgentAssistantBlock.Thinking(thinking = "secret", redacted = true),
                        AgentAssistantBlock.ToolCall(
                            id = "call_1",
                            name = "screen_observe",
                            argumentsJson = """{"mode":"full"}""",
                        ),
                    ),
                ),
                AgentMessage.ToolResult(
                    toolCallId = "call_1",
                    toolName = "screen_observe",
                    content = """{"ok":true}""",
                    images = List(2) { largeBase64Image },
                ),
            ),
            tools = listOf(
                AgentToolDefinition(
                    name = "screen_observe",
                    description = "observe screen",
                ),
            ),
        )
        // 6 张 300KB base64 图应只按 6 * 1600 = 9600 tokens 估算，绝不能把 180 万字符按 /4 算成 45 万。
        assertTrue("expected ~9600..10000 tokens, got $mediaTokens", mediaTokens in 9_600..10_000)
    }

    @Test
    fun allSixProtocolsDoNotClampMaxTokensDueToBase64Images() {
        val messages = listOf(
            AgentMessage.system("你是 Eta。"),
            AgentMessage.user(
                text = "帮我对比这四张截图里的价格差异",
                images = List(4) { largeBase64Image },
            ),
            AgentMessage.assistant(
                toolCalls = listOf(
                    AgentModelClient.ToolCall(
                        id = "call_screen_1",
                        name = "screen_observe",
                        argumentsJson = "{}",
                    ),
                ),
            ),
            AgentMessage.ToolResult(
                toolCallId = "call_screen_1",
                toolName = "screen_observe",
                content = """{"ok":true}""",
                messageId = "tool_msg_1",
            ),
        )
        val toolImages = mapOf("tool_msg_1" to List(4) { largeBase64Image })

        // 1. OpenAI Chat Completions（兼容网关 / DeepSeek / OpenRouter 等）
        val chatRequest = OpenAiChatCompletionsProvider.buildRequestJson(
            config = AgentModelClient.ModelConfig(
                providerSourceType = ProviderSourceTypes.DEEPSEEK,
                baseUrl = "https://api.deepseek.com/v1",
                apiKey = "test-key",
                model = "deepseek-chat",
                systemPrompt = "",
                contextWindow = 128_000,
                maxOutputTokens = 64_000,
                supportsImageInput = true,
            ),
            messages = messages,
            toolResultImages = toolImages,
        )
        assertEquals(64_000, chatRequest.getInt("max_tokens"))

        // 1b. OpenAI Chat 依赖 max_tokens 的思考预算模型（Qwen 3.7）不被误拖低 thinking_budget
        val qwenBudgetRequest = OpenAiChatCompletionsProvider.buildRequestJson(
            config = AgentModelClient.ModelConfig(
                providerSourceType = ProviderSourceTypes.BAILIAN,
                baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
                apiKey = "test-key",
                model = "qwen3.7-max",
                systemPrompt = "",
                contextWindow = 128_000,
                maxOutputTokens = 64_000,
                supportsImageInput = true,
                reasoningEffort = ReasoningEffort.HIGH,
                reasoningCapabilities = ModelReasoningCapabilities(
                    supportedEfforts = listOf(
                        ReasoningEffort.LOW,
                        ReasoningEffort.MEDIUM,
                        ReasoningEffort.HIGH,
                    ),
                    canDisable = true,
                    supportsBudget = true,
                ),
            ),
            messages = messages,
            toolResultImages = toolImages,
        )
        assertEquals(64_000, qwenBudgetRequest.getInt("max_tokens"))
        assertEquals(32_768, qwenBudgetRequest.getInt("thinking_budget"))

        // 2. OpenAI Responses
        val responsesRequest = ResponsesRequestBuilder.build(
            config = AgentModelClient.ModelConfig(
                providerSourceType = ProviderSourceTypes.OPENAI,
                baseUrl = "https://api.openai.com/v1",
                apiKey = "test-key",
                model = "gpt-5.4",
                systemPrompt = "",
                contextWindow = 200_000,
                maxOutputTokens = 64_000,
                supportsImageInput = true,
            ),
            messages = messages,
            toolResultImages = toolImages,
        )
        assertEquals(64_000, responsesRequest.getInt("max_output_tokens"))

        // 3. Gemini GenerateContent
        val geminiGenRequest = GeminiGenerateContentRequest.build(
            config = AgentModelClient.ModelConfig(
                providerType = ProviderTypes.GEMINI,
                providerSourceType = ProviderSourceTypes.GEMINI,
                baseUrl = "https://generativelanguage.googleapis.com",
                apiKey = "test-key",
                model = "gemini-4-argon",
                systemPrompt = "",
                contextWindow = 200_000,
                maxOutputTokens = 65_536,
                supportsImageInput = true,
            ),
            messages = messages,
            toolResultImages = toolImages,
        )
        assertEquals(65_536, geminiGenRequest.getJSONObject("generationConfig").getInt("maxOutputTokens"))

        // 4. Vertex GenerateContent
        val vertexRequest = VertexGenerateContentRequest.build(
            config = AgentModelClient.ModelConfig(
                providerType = ProviderTypes.GEMINI,
                providerSourceType = ProviderSourceTypes.GEMINI,
                baseUrl = "https://us-central1-aiplatform.googleapis.com",
                apiKey = "test-key",
                model = "gemini-4-argon",
                systemPrompt = "",
                contextWindow = 200_000,
                maxOutputTokens = 65_536,
                supportsImageInput = true,
                reasoningEffort = ReasoningEffort.DEFAULT,
            ),
            messages = messages,
            toolResultImages = toolImages,
        )
        assertEquals(65_536, vertexRequest.getJSONObject("generationConfig").getInt("maxOutputTokens"))

        // 5. Gemini Interactions
        val interactionsRequest = GeminiInteractionsRequest.build(
            config = AgentModelClient.ModelConfig(
                providerType = ProviderTypes.GEMINI,
                providerSourceType = ProviderSourceTypes.GEMINI,
                baseUrl = "https://generativelanguage.googleapis.com",
                apiKey = "test-key",
                model = "gemini-4-argon",
                systemPrompt = "",
                contextWindow = 200_000,
                maxOutputTokens = 65_536,
                supportsImageInput = true,
                reasoningEffort = ReasoningEffort.DEFAULT,
            ),
            messages = messages,
            toolResultImages = toolImages,
        )
        assertEquals(65_536, interactionsRequest.getJSONObject("generation_config").getInt("max_output_tokens"))

        // 6. Anthropic Messages
        val anthropicRequest = AnthropicMessagesRequest.build(
            config = AgentModelClient.ModelConfig(
                providerType = ProviderTypes.ANTHROPIC,
                providerSourceType = ProviderSourceTypes.ANTHROPIC,
                baseUrl = "https://api.anthropic.com",
                apiKey = "test-key",
                model = "claude-sonnet-5",
                systemPrompt = "",
                contextWindow = 200_000,
                maxOutputTokens = 64_000,
                supportsImageInput = true,
            ),
            messages = messages,
            toolResultImages = toolImages,
        )
        assertEquals(64_000, anthropicRequest.getInt("max_tokens"))
    }
}
