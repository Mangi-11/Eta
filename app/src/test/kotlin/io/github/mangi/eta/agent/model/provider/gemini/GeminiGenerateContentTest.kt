package io.github.mangi.eta.agent.model.provider.gemini

import com.sun.net.httpserver.HttpServer
import io.github.mangi.eta.agent.model.AgentMessage
import io.github.mangi.eta.agent.model.AgentToolDefinition
import io.github.mangi.eta.agent.model.AgentUserTurnOrigin
import io.github.mangi.eta.agent.model.ProviderReplayOrigin
import io.github.mangi.eta.agent.model.ProviderReplayState
import io.github.mangi.eta.agent.model.SignedToolContext
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.EndpointKind
import io.github.mangi.eta.agent.model.provider.ProviderClientFactory
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import io.github.mangi.eta.agent.model.provider.ProviderUrls
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.data.model.ApiProtocol
import io.github.mangi.eta.data.model.CustomBody
import io.github.mangi.eta.data.model.GeminiEndpointMode
import io.github.mangi.eta.data.model.GeminiProviderSetting
import io.github.mangi.eta.data.model.Model
import io.github.mangi.eta.data.model.ProviderTypes
import io.github.mangi.eta.data.model.ReasoningEffort
import io.github.mangi.eta.data.provider.GeminiModelCapabilities
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicReference
import kotlinx.serialization.json.JsonPrimitive
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiGenerateContentTest {
    @Test
    fun urlsNormalizeOfficialHostAndGatewayPathsForStreamGenerateContent() {
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-pro:streamGenerateContent?alt=sse",
            ProviderUrls.geminiStreamGenerateContentUrl(
                GeminiProviderSetting.DEFAULT_BASE_URL,
                "models/gemini-2.5-pro",
            ),
        )
        assertEquals(
            "https://gateway.example.com/inference/go/google/v1beta/models/gemini-4-argon:streamGenerateContent?alt=sse",
            ProviderUrls.geminiStreamGenerateContentUrl(
                "https://gateway.example.com/inference/go/google/v1beta/",
                "gemini-4-argon",
            ),
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-pro:streamGenerateContent?alt=sse",
            ProviderUrls.geminiStreamGenerateContentUrl(
                "https://generativelanguage.googleapis.com",
                "models/gemini-2.5-pro",
            ),
        )
        assertEquals(
            "https://gateway.example.com/v1beta/models/gemma-4-31b:streamGenerateContent?alt=sse",
            ProviderUrls.previewInferenceUrl(
                protocol = ApiProtocol.GEMINI_GENERATE_CONTENT,
                baseUrl = "https://gateway.example.com",
                model = "gemma-4-31b",
            ),
        )
    }

    @Test
    fun requestEncodesDiscreteThinkingLevelBudgetZeroDisableAndSanitizesTemperature() {
        val messages = listOf(
            AgentMessage.system("系统提示"),
            AgentMessage.userText("开始分析", isRunStart = true),
        )
        val tools = listOf(
            AgentToolDefinition.of(
                name = "lookup",
                description = "查询",
                parameters = JSONObject().put("type", "object"),
            ),
        )

        // Gemini 3/4 使用离散 thinkingLevel。
        val gemini4Caps = GeminiModelCapabilities.resolveGenerateContentReasoning(catalogModel("gemini-4-argon"))
        val gemini4Body = GeminiGenerateContentRequest.build(
            config = baseConfig("gemini-4-argon").copy(
                reasoningCapabilities = gemini4Caps,
                reasoningEffort = ReasoningEffort.HIGH,
                maxOutputTokens = 65_536,
            ),
            messages = messages,
            tools = tools,
        )
        val gemini4Gen = gemini4Body.getJSONObject("generationConfig")
        assertEquals(65_536, gemini4Gen.getInt("maxOutputTokens"))
        val gemini4Thinking = gemini4Gen.getJSONObject("thinkingConfig")
        assertTrue(gemini4Thinking.getBoolean("includeThoughts"))
        assertEquals("HIGH", gemini4Thinking.getString("thinkingLevel"))
        assertFalse(gemini4Thinking.has("thinkingBudget"))

        // 不带 4 的 Gemini Helium 以及未来任意新命名模型默认走离散 thinkingLevel（仅旧代 1.x/2.x 走 thinkingBudget）。
        val heliumCaps = GeminiModelCapabilities.resolveGenerateContentReasoning(catalogModel("gemini-helium"))
        val heliumBody = GeminiGenerateContentRequest.build(
            config = baseConfig("gemini-helium").copy(
                reasoningCapabilities = heliumCaps,
                reasoningEffort = ReasoningEffort.MINIMAL,
            ),
            messages = messages,
            tools = tools,
        )
        val heliumThinking = heliumBody.getJSONObject("generationConfig").getJSONObject("thinkingConfig")
        assertTrue(heliumThinking.getBoolean("includeThoughts"))
        assertEquals("MINIMAL", heliumThinking.getString("thinkingLevel"))
        assertFalse(heliumThinking.has("thinkingBudget"))

        val futureBody = GeminiGenerateContentRequest.build(
            config = baseConfig("gemini-lithium").copy(
                thinkingEnabled = true,
                reasoningEffort = ReasoningEffort.HIGH,
            ),
            messages = messages,
            tools = tools,
        )
        val futureThinking = futureBody.getJSONObject("generationConfig").getJSONObject("thinkingConfig")
        assertTrue(futureThinking.getBoolean("includeThoughts"))
        assertEquals("HIGH", futureThinking.getString("thinkingLevel"))
        assertFalse(futureThinking.has("thinkingBudget"))

        // Gemini 2.5 Flash 支持通过 thinkingBudget 编码推理强度，并在关闭时发送 thinkingBudget = 0。
        val flashCaps = GeminiModelCapabilities.resolveGenerateContentReasoning(catalogModel("gemini-2.5-flash"))
        val flashActive = GeminiGenerateContentRequest.build(
            config = baseConfig("gemini-2.5-flash").copy(
                reasoningCapabilities = flashCaps,
                reasoningEffort = ReasoningEffort.MEDIUM,
            ),
            messages = messages,
            tools = tools,
        )
        val flashThinking = flashActive.getJSONObject("generationConfig").getJSONObject("thinkingConfig")
        assertTrue(flashThinking.getBoolean("includeThoughts"))
        assertEquals(8_192, flashThinking.getInt("thinkingBudget"))
        assertFalse(flashThinking.has("thinkingLevel"))

        val flashDisabled = GeminiGenerateContentRequest.build(
            config = baseConfig("gemini-2.5-flash").copy(
                reasoningCapabilities = flashCaps,
                thinkingEnabled = false,
                reasoningEffort = ReasoningEffort.OFF,
            ),
            messages = messages,
            tools = tools,
        )
        val disabledThinking = flashDisabled.getJSONObject("generationConfig").getJSONObject("thinkingConfig")
        assertEquals(0, disabledThinking.getInt("thinkingBudget"))
        assertFalse(disabledThinking.has("includeThoughts"))

        // 非推理模型与 supportsTemperature=false：不注入 thinkingConfig，并清理自定义 temperature。
        val plainBody = GeminiGenerateContentRequest.build(
            config = baseConfig("gemini-2.0-flash").copy(
                thinkingEnabled = false,
                reasoningEffort = ReasoningEffort.OFF,
                reasoningCapabilities = null,
                supportsTemperature = false,
                customBody = listOf(CustomBody("temperature", JsonPrimitive(0.7))),
            ),
            messages = messages,
            tools = tools,
        )
        assertFalse(plainBody.has("temperature"))
        val plainGen = plainBody.optJSONObject("generationConfig")
        assertTrue(plainGen == null || !plainGen.has("thinkingConfig") && !plainGen.has("temperature"))
    }

    @Test
    fun providerStreamsSignedAndUnsignedToolTurnsAndReplaysNativeParts() {
        val origin = ProviderReplayOrigin(
            endpoint = EndpointKind.GEMINI_GENERATE_CONTENT,
            model = "gemini-2.5-flash",
        )
        // 无签名工具调用在 Gemini 2.5 / 网关 GenerateContent 路径上正常放行，且不锁定上下文压缩。
        val unsignedSse = sseChunk(
            """{"candidates":[{"content":{"role":"model","parts":[{"thought":true,"text":"先查一下"},{"functionCall":{"id":"call-u1","name":"lookup","args":{"q":"eta"}}}]},"finishReason":"STOP"}]}""",
        )
        val unsignedAssistant = VertexGenerateContentStream(onEvent = {}, origin = origin)
            .read(unsignedSse.byteInputStream(), AgentRunController())
        assertEquals("先查一下", unsignedAssistant.reasoningContent)
        assertEquals("lookup", unsignedAssistant.toolCalls.single().name)
        assertTrue(unsignedAssistant.replayState is ProviderReplayState.GeminiGenerateContent)
        assertFalse(SignedToolContext.hasPendingResponse(listOf(AgentMessage.userText("查"), unsignedAssistant)))

        // 带 thoughtSignature 的工具调用会锁定签名工具链并在下一轮原样回放 parts。
        val signedSse = sseChunk(
            """{"candidates":[{"content":{"role":"model","parts":[{"thought":true,"text":"严谨验证"},{"functionCall":{"id":"call-s1","name":"lookup","args":{"q":"eta"}},"thoughtSignature":"sig-g4"}]},"finishReason":"STOP"}]}""",
        )
        val requestPath = AtomicReference<String>()
        val requestHeaderKey = AtomicReference<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            requestPath.set(exchange.requestURI.toString())
            requestHeaderKey.set(exchange.requestHeaders.getFirst("x-goog-api-key"))
            val bytes = signedSse.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        val signedAssistant: AgentMessage.Assistant
        val serverBaseUrl = "http://127.0.0.1:${server.address.port}/google/v1beta"
        try {
            val cfg = baseConfig("gemini-4-argon").copy(
                baseUrl = serverBaseUrl,
                reasoningCapabilities = GeminiModelCapabilities.resolveGenerateContentReasoning(catalogModel("gemini-4-argon")),
                reasoningEffort = ReasoningEffort.HIGH,
            )
            assertSame(GeminiGenerateContentProvider, ProviderClientFactory.getClient(cfg))
            signedAssistant = GeminiGenerateContentProvider.complete(
                ProviderRequest(
                    config = cfg,
                    messages = listOf(AgentMessage.userText("查询", isRunStart = true)),
                ),
                AgentRunController(),
            ).assistantMessage
        } finally {
            server.stop(0)
        }

        assertEquals(
            "/google/v1beta/models/gemini-4-argon:streamGenerateContent?alt=sse",
            requestPath.get(),
        )
        assertEquals("AIza-fixture", requestHeaderKey.get())
        assertTrue(SignedToolContext.hasPendingResponse(listOf(AgentMessage.userText("查询"), signedAssistant)))

        val followUp = GeminiGenerateContentRequest.build(
            config = baseConfig("gemini-4-argon").copy(
                baseUrl = serverBaseUrl,
                reasoningCapabilities = GeminiModelCapabilities.resolveGenerateContentReasoning(catalogModel("gemini-4-argon")),
                reasoningEffort = ReasoningEffort.HIGH,
            ),
            messages = listOf(
                AgentMessage.userText("查询", isRunStart = true),
                signedAssistant,
                AgentMessage.ToolResult(toolCallId = "call-s1", content = """{"result":"ok"}"""),
            ),
            tools = emptyList(),
        )
        val contents = followUp.getJSONArray("contents")
        assertEquals(3, contents.length())
        val modelParts = contents.getJSONObject(1).getJSONArray("parts")
        val fnPart = (0 until modelParts.length()).map(modelParts::getJSONObject).first { it.has("functionCall") }
        assertEquals("sig-g4", fnPart.getString("thoughtSignature"))
    }

    @Test
    fun steeringAfterToolResultStaysSeparateFromFunctionResponseTurn() {
        val origin = ProviderReplayOrigin(
            endpoint = EndpointKind.GEMINI_GENERATE_CONTENT,
            model = "gemini-4-argon",
        )
        val sse = sseChunk(
            """{"candidates":[{"content":{"role":"model","parts":[{"functionCall":{"id":"call-s1","name":"lookup","args":{"q":"eta"}},"thoughtSignature":"sig-g4"}]},"finishReason":"STOP"}]}""",
        )
        val assistant = VertexGenerateContentStream(onEvent = {}, origin = origin)
            .read(sse.byteInputStream(), AgentRunController())
        val callId = assistant.toolCalls.single().id

        val followUp = GeminiGenerateContentRequest.build(
            config = baseConfig("gemini-4-argon").copy(
                reasoningCapabilities = GeminiModelCapabilities.resolveGenerateContentReasoning(catalogModel("gemini-4-argon")),
                reasoningEffort = ReasoningEffort.HIGH,
            ),
            messages = listOf(
                AgentMessage.userText("查询", isRunStart = true),
                assistant,
                AgentMessage.ToolResult(toolCallId = callId, content = """{"result":"ok"}"""),
                AgentMessage.userText("用户补充指令：改成输出英文", origin = AgentUserTurnOrigin.STEERING),
            ),
            tools = emptyList(),
        )
        val contents = followUp.getJSONArray("contents")
        assertEquals(4, contents.length())
        assertEquals(
            listOf("user", "model", "user", "user"),
            (0 until contents.length()).map { contents.getJSONObject(it).getString("role") },
        )
        val toolTurnParts = contents.getJSONObject(2).getJSONArray("parts")
        assertEquals(1, toolTurnParts.length())
        assertEquals("call-s1", toolTurnParts.getJSONObject(0).getJSONObject("functionResponse").getString("id"))
        assertEquals("ok", toolTurnParts.getJSONObject(0).getJSONObject("functionResponse").getJSONObject("response").getString("result"))

        val steerTurnParts = contents.getJSONObject(3).getJSONArray("parts")
        assertEquals(1, steerTurnParts.length())
        assertEquals("用户补充指令：改成输出英文", steerTurnParts.getJSONObject(0).getString("text"))
    }

    @Test
    fun allGeminiProtocolsClampAndForwardMaxOutputTokensWithoutOverridingCustomBody() {
        val longPrompt = "x".repeat(24_000)
        val genContent = GeminiGenerateContentRequest.build(
            config = baseConfig("gemini-4-argon").copy(
                contextWindow = 10_000,
                maxOutputTokens = 10_000,
            ),
            messages = listOf(AgentMessage.userText(longPrompt)),
        )
        assertTrue(genContent.getJSONObject("generationConfig").getInt("maxOutputTokens") in 1_024 until 5_000)

        val vertex = VertexGenerateContentRequest.build(
            config = baseConfig("gemini-4-argon").copy(
                maxOutputTokens = 16_384,
            ),
            messages = listOf(AgentMessage.userText("你好")),
        )
        assertEquals(16_384, vertex.getJSONObject("generationConfig").getInt("maxOutputTokens"))

        val interactions = GeminiInteractionsRequest.build(
            config = baseConfig("gemini-4-argon").copy(
                maxOutputTokens = 8_192,
            ),
            messages = listOf(AgentMessage.userText("你好")),
        )
        assertEquals(8_192, interactions.getJSONObject("generation_config").getInt("max_output_tokens"))
    }

    private fun sseChunk(json: String): String = "data: $json\n\n"

    private fun catalogModel(modelId: String): Model = Model(
        id = modelId,
        modelId = modelId,
        displayName = modelId,
    )

    private fun baseConfig(model: String) = AgentModelClient.ModelConfig(
        providerId = "gemini-gen-test",
        providerName = "Gemini GenerateContent",
        providerType = ProviderTypes.GEMINI,
        geminiEndpointMode = GeminiEndpointMode.GENERATE_CONTENT,
        baseUrl = GeminiProviderSetting.DEFAULT_BASE_URL,
        apiKey = "AIza-fixture",
        model = model,
        systemPrompt = "",
        thinkingEnabled = true,
        reasoningEffort = ReasoningEffort.DEFAULT,
    )
}
