package io.github.mangi.eta.agent.model.provider.gemini

import com.sun.net.httpserver.HttpServer
import io.github.mangi.eta.agent.model.AgentConversationCodec
import io.github.mangi.eta.agent.model.AgentMessage
import io.github.mangi.eta.agent.model.AgentToolDefinition
import io.github.mangi.eta.agent.model.AgentUserTurnOrigin
import io.github.mangi.eta.agent.model.SignedToolContext
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentModelFailure
import io.github.mangi.eta.agent.model.provider.AgentProviderClient
import io.github.mangi.eta.agent.model.provider.AssistantBlockKind
import io.github.mangi.eta.agent.model.provider.ProviderEvent
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import io.github.mangi.eta.agent.model.provider.ProviderRequestPurpose
import io.github.mangi.eta.agent.model.provider.ProviderResponse
import io.github.mangi.eta.agent.model.provider.ProviderUrls
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.agent.runtime.AgentTokenUsage
import io.github.mangi.eta.data.model.CustomBody
import io.github.mangi.eta.data.model.CustomHeader
import io.github.mangi.eta.data.model.GeminiEndpointMode
import io.github.mangi.eta.data.model.GeminiProviderSetting
import io.github.mangi.eta.data.model.ModelReasoningCapabilities
import io.github.mangi.eta.data.model.ProviderTypes
import io.github.mangi.eta.data.model.ReasoningEffort
import io.github.mangi.eta.data.provider.GeminiModelCapabilities
import io.github.mangi.eta.data.provider.OfficialModelCatalog
import java.io.ByteArrayInputStream
import java.net.InetSocketAddress
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VertexGenerateContentTest {
    @Test
    fun urlsResolveStandardGlobalRegionalMultiregionAndCustomProxyEndpoints() {
        for ((location, hostname) in listOf(
            "global" to "aiplatform.googleapis.com",
            "asia-southeast1" to "asia-southeast1-aiplatform.googleapis.com",
            "us" to "aiplatform.us.rep.googleapis.com",
            "eu" to "aiplatform.eu.rep.googleapis.com",
        )) {
            val base = "https://$hostname/v1beta1/projects/my-proj/locations/$location/publishers/google/models/gemini-4-argon"
            assertEquals(
                "$base:streamGenerateContent?alt=sse",
                ProviderUrls.vertexStreamGenerateContentUrl(
                    GeminiProviderSetting.DEFAULT_VERTEX_BASE_URL,
                    "models/gemini-4-argon",
                    "my-proj",
                    location,
                ),
            )
            assertEquals(
                "$base:countTokens",
                ProviderUrls.vertexCountTokensUrl(
                    GeminiProviderSetting.DEFAULT_VERTEX_BASE_URL,
                    "gemini-4-argon",
                    "my-proj",
                    location,
                ),
            )
        }
        val scoped = "https://aiplatform.googleapis.com/v1beta1/projects/my-proj/locations/eu"
        assertEquals(
            "https://aiplatform.eu.rep.googleapis.com/v1beta1/projects/my-proj/locations/eu/publishers/google/models/gemini-4-neon:countTokens",
            ProviderUrls.vertexCountTokensUrl(scoped, "gemini-4-neon"),
        )
        assertEquals(
            "https://aiplatform.googleapis.com/v1beta1/projects/my-proj/locations/global/publishers/google/models/gemini-helium:streamGenerateContent?alt=sse",
            ProviderUrls.vertexStreamGenerateContentUrl(
                GeminiProviderSetting.DEFAULT_VERTEX_BASE_URL,
                "models/gemini-helium",
                "my-proj",
                "global",
            ),
        )
        assertEquals(
            "https://aiplatform.eu.rep.googleapis.com/v1beta1/projects/my-proj/locations/eu/publishers/google/models/gemini-helium:countTokens",
            ProviderUrls.vertexCountTokensUrl(scoped, "gemini-helium"),
        )
        assertEquals(
            "https://aiplatform.eu.rep.googleapis.com/v1beta1/projects/my-proj/locations/eu/publishers/google/models/gemini-lithium:countTokens",
            ProviderUrls.vertexCountTokensUrl(scoped, "gemini-lithium"),
        )
        assertEquals(
            "https://proxy.example.com/vertex/v1beta1/projects/my-proj/locations/us-central1/publishers/google/models/gemini-4-neon:streamGenerateContent?alt=sse",
            ProviderUrls.vertexStreamGenerateContentUrl(
                baseUrl = "https://proxy.example.com/vertex/v1beta1/",
                model = "gemini-4-neon",
                project = "my-proj",
                location = "us-central1",
            ),
        )
        assertThrows(IllegalArgumentException::class.java) {
            ProviderUrls.vertexCountTokensUrl(GeminiProviderSetting.DEFAULT_VERTEX_BASE_URL, "gemini-4-neon")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProviderUrls.vertexCountTokensUrl(scoped, "gemini-4-neon", "different-project", "eu")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProviderUrls.vertexCountTokensUrl(scoped, "../other/model")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProviderUrls.vertexCountTokensUrl(scoped, "gemini/bad")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProviderUrls.vertexCountTokensUrl("http://proxy.example.com/v1beta1", "gemini-4-neon")
        }
    }

    @Test
    fun vertexPresetsOfferRecommendedModelsInTheConfiguredLocation() {
        val provider = GeminiProviderSetting(
            id = "vertex",
            name = "Vertex AI",
            baseUrl = GeminiProviderSetting.DEFAULT_VERTEX_BASE_URL,
            endpointMode = GeminiEndpointMode.VERTEX_AI,
            vertexProject = "my-proj",
        )
        assertEquals(
            setOf("gemini-helium", "gemini-4-neon", "gemini-4-hydrogen", "gemini-4-carbon"),
            OfficialModelCatalog.modelsForProvider(provider).map { it.modelId }.toSet(),
        )
        assertTrue(OfficialModelCatalog.modelsForProvider(provider.copy(vertexLocation = "europe-west2")).isEmpty())
        assertTrue(OfficialModelCatalog.modelsForProvider(provider.copy(vertexLocation = "us-central1")).isEmpty())
        assertEquals(
            setOf("gemini-helium", "gemini-4-neon", "gemini-4-hydrogen", "gemini-4-carbon"),
            OfficialModelCatalog.modelsForProvider(
                provider.copy(baseUrl = "https://proxy.example.com/v1beta1", vertexLocation = "us-central1"),
            ).map { it.modelId }.toSet(),
        )
    }

    @Test
    fun requestProjectsSystemToolsThinkingAndRejectsUnsupportedEfforts() {
        val capabilities = requireNotNull(GeminiModelCapabilities.reasoningCapabilities("gemini-4-neon"))
        val tools = listOf(
            AgentToolDefinition.of(
                name = "lookup",
                description = "查询",
                parameters = JSONObject()
                    .put("\$schema", "https://json-schema.org/draft/2020-12/schema")
                    .put("type", "object")
                    .put("properties", JSONObject().put("q", JSONObject().put("type", "string")))
                    .put("oneOf", JSONArray().put(JSONObject().put("required", JSONArray().put("q")))),
            ),
        )
        val messages = listOf(
            AgentMessage.system("系统提示"),
            AgentMessage.user(
                text = "看图",
                images = listOf(AgentModelClient.ModelImage("data:image/png;base64,AAAA", "image/png", 3)),
                isRunStart = true,
            ),
        )
        val cfg = config().copy(
            model = "gemini-4-neon",
            reasoningCapabilities = capabilities,
            reasoningEffort = ReasoningEffort.XHIGH,
            hostedWebSearchEnabled = true,
            customBody = listOf(
                CustomBody(
                    "generationConfig",
                    JsonObject(
                        mapOf(
                            "maxOutputTokens" to JsonPrimitive(8192),
                            "thinkingConfig" to JsonObject(mapOf("thinkingLevel" to JsonPrimitive("LOW"))),
                        ),
                    ),
                ),
            ),
        )
        val body = VertexGenerateContentRequest.build(cfg, messages, tools)
        assertEquals("系统提示", body.getJSONObject("systemInstruction").getJSONArray("parts").getJSONObject(0).getString("text"))
        val contents = body.getJSONArray("contents")
        assertEquals(1, contents.length())
        assertEquals("user", contents.getJSONObject(0).getString("role"))
        val userParts = contents.getJSONObject(0).getJSONArray("parts")
        assertEquals("看图", userParts.getJSONObject(0).getString("text"))
        assertEquals("image/png", userParts.getJSONObject(1).getJSONObject("inlineData").getString("mimeType"))

        val gen = body.getJSONObject("generationConfig")
        assertEquals(8192, gen.getInt("maxOutputTokens"))
        val thinking = gen.getJSONObject("thinkingConfig")
        assertTrue(thinking.getBoolean("includeThoughts"))
        assertEquals("XHIGH", thinking.getString("thinkingLevel"))

        val toolList = body.getJSONArray("tools")
        assertEquals(1, toolList.length())
        val decl = toolList.getJSONObject(0).getJSONArray("functionDeclarations").getJSONObject(0)
        assertFalse(decl.getJSONObject("parametersJsonSchema").has("\$schema"))
        assertTrue(decl.getJSONObject("parametersJsonSchema").getJSONArray("oneOf").getJSONObject(0).has("properties"))
        assertFalse(cfg.usesHostedWebSearch)

        val defaultBody = VertexGenerateContentRequest.build(cfg.copy(reasoningEffort = ReasoningEffort.DEFAULT), messages, tools)
        val defaultThinking = defaultBody.getJSONObject("generationConfig").getJSONObject("thinkingConfig")
        assertTrue(defaultThinking.getBoolean("includeThoughts"))
        assertFalse(defaultThinking.has("thinkingLevel"))

        val compactionBody = VertexGenerateContentRequest.build(cfg, messages, tools, ProviderRequestPurpose.COMPACTION)
        assertEquals("NONE", compactionBody.getJSONObject("toolConfig").getJSONObject("functionCallingConfig").getString("mode"))

        for (effort in listOf(ReasoningEffort.OFF, ReasoningEffort.MAX)) {
            assertThrows(IllegalArgumentException::class.java) {
                VertexGenerateContentRequest.build(cfg.copy(reasoningEffort = effort), messages, tools)
            }
        }

        val heliumCaps = requireNotNull(GeminiModelCapabilities.reasoningCapabilities("gemini-helium"))
        val heliumCfg = cfg.copy(model = "gemini-helium", reasoningCapabilities = heliumCaps)
        val heliumMinimal = VertexGenerateContentRequest.build(
            heliumCfg.copy(reasoningEffort = ReasoningEffort.MINIMAL),
            messages,
            tools,
        )
        assertEquals(
            "MINIMAL",
            heliumMinimal.getJSONObject("generationConfig").getJSONObject("thinkingConfig").getString("thinkingLevel"),
        )
        val heliumXHigh = VertexGenerateContentRequest.build(
            heliumCfg.copy(reasoningEffort = ReasoningEffort.XHIGH),
            messages,
            tools,
        )
        assertEquals(
            "XHIGH",
            heliumXHigh.getJSONObject("generationConfig").getJSONObject("thinkingConfig").getString("thinkingLevel"),
        )

        // 未知新模型按协议档位集合校验，不因未收录在本地白名单而被拦截。
        val futureBody = VertexGenerateContentRequest.build(
            cfg.copy(model = "gemini-lithium", reasoningCapabilities = null, reasoningEffort = ReasoningEffort.MEDIUM),
            messages,
            tools,
        )
        assertEquals(
            "MEDIUM",
            futureBody.getJSONObject("generationConfig").getJSONObject("thinkingConfig").getString("thinkingLevel"),
        )
        for (effort in listOf(ReasoningEffort.OFF, ReasoningEffort.MAX)) {
            assertThrows(IllegalArgumentException::class.java) {
                VertexGenerateContentRequest.build(heliumCfg.copy(reasoningEffort = effort), messages, tools)
            }
        }
    }

    @Test
    fun streamPreservesThoughtSignaturesAndReplaysToolLoopWithoutForgingOldHistory() {
        val events = mutableListOf<ProviderEvent>()
        val sse = sseChunk(
            """{"candidates":[{"content":{"role":"model","parts":[{"thought":true,"text":"先分析"},{"thought":true,"text":"再调用"}]}}]}""",
        ) + sseChunk(
            """{"candidates":[{"content":{"role":"model","parts":[{"functionCall":{"id":"call-1","name":"lookup","args":{"q":"甲"}},"thoughtSignature":"sig-call-1"}]}}]}""",
        ) + sseChunk(
            """{"candidates":[{"content":{"role":"model","parts":[{"text":""}]},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":100,"candidatesTokenCount":20,"thoughtsTokenCount":30,"cachedContentTokenCount":10,"totalTokenCount":150}}""",
        )
        val assistant = VertexGenerateContentStream(events::add)
            .read(ByteArrayInputStream(sse.toByteArray()), AgentRunController())

        assertEquals("tool_calls", assistant.rawStopReason)
        assertEquals("", assistant.textContent)
        assertEquals("先分析再调用", assistant.reasoningContent)
        assertEquals(0, events.filterIsInstance<ProviderEvent.BlockStart>().count { it.kind == AssistantBlockKind.TEXT })
        val usageEvent = events.filterIsInstance<ProviderEvent.Usage>().single()
        assertEquals(
            AgentTokenUsage(contextTokens = 150, inputTokens = 100, outputTokens = 50, reasoningTokens = 30, cachedTokens = 10),
            usageEvent.usage,
        )

        val calls = assistant.toolCalls
        assertEquals(1, calls.size)
        val callId = calls.single().id
        val nextResponse = VertexGenerateContentStream({}).read(sse.byteInputStream(), AgentRunController())
        assertNotEquals(callId, nextResponse.toolCalls.single().id)
        assertEquals("lookup", calls.single().name)

        // 构建多轮上下文：旧历史（无签名）+ 当前 run 起点 + 带签名 assistant + 工具结果
        val oldAssistant = AgentMessage.assistant(content = "旧回答")
        val currentUser = AgentMessage.userText("查一下", isRunStart = true)
        val toolResultMsg = AgentMessage.ToolResult(
            toolCallId = callId,
            content = """{"ok":true,"value":"结果"}""",
        )
        val messages = listOf(oldAssistant, currentUser, assistant, toolResultMsg)

        assertTrue(SignedToolContext.hasPendingResponse(listOf(currentUser, assistant)))

        val image = AgentModelClient.ModelImage("data:image/png;base64,AA==", "image/png", 1)
        val contents = VertexContentHistory.contents(messages, mapOf(callId to listOf(image)))
        // oldAssistant (降级为文本 user) 与 currentUser 合并为同一个 user turn，随后 model，随后 user(functionResponse)
        assertEquals(3, contents.length())
        assertEquals("user", contents.getJSONObject(0).getString("role"))
        assertTrue(contents.getJSONObject(0).getJSONArray("parts").getJSONObject(0).getString("text").contains("历史对话文本记录"))
        assertEquals("model", contents.getJSONObject(1).getString("role"))
        val modelParts = contents.getJSONObject(1).getJSONArray("parts")
        val callPart = (0 until modelParts.length()).map(modelParts::getJSONObject).first { it.has("functionCall") }
        assertEquals("sig-call-1", callPart.getString("thoughtSignature"))
        assertEquals("user", contents.getJSONObject(2).getString("role"))
        val fnResp = contents.getJSONObject(2).getJSONArray("parts").getJSONObject(0).getJSONObject("functionResponse")
        assertEquals("call-1", fnResp.getString("id"))
        assertEquals("lookup", fnResp.getString("name"))
        assertEquals("结果", fnResp.getJSONObject("response").getString("value"))
        assertEquals("AA==", fnResp.getJSONArray("parts").getJSONObject(0).getJSONObject("inlineData").getString("data"))
        assertFalse(AgentConversationCodec.encodeTranscriptForStorage(AgentConversationCodec.transcript(messages, 0)).contains("AA=="))
    }

    @Test
    fun agentLoopRetainsToolImagesAcrossRoundsEvenWhenProviderReusesCallId() {
        val sent = mutableListOf<JSONArray>()
        val cfg = config().copy(hostedWebSearchEnabled = true)
        val provider = object : AgentProviderClient by VertexGenerateContentProvider {
            override fun complete(
                request: ProviderRequest,
                runController: AgentRunController,
                onEvent: (ProviderEvent) -> Unit,
            ): ProviderResponse {
                assertTrue(request.tools.any { it.name == "web_search" })
                sent += VertexGenerateContentRequest.build(
                    request.effectiveConfig,
                    request.messages,
                    request.effectiveTools,
                    request.purpose,
                    request.toolResultImages,
                ).getJSONArray("contents")
                val chunk = when (sent.size) {
                    1 -> """{"candidates":[{"content":{"parts":[{"functionCall":{"id":"a","name":"capture_a"},"thoughtSignature":"sig1"},{"functionCall":{"id":"b","name":"capture_b"}}]},"finishReason":"STOP"}]}"""
                    2 -> """{"candidates":[{"content":{"parts":[{"functionCall":{"id":"a","name":"capture_b"},"thoughtSignature":"sig2"}]},"finishReason":"STOP"}]}"""
                    else -> """{"candidates":[{"content":{"parts":[{"text":"已完成"}]},"finishReason":"STOP"}]}"""
                }
                return ProviderResponse(VertexGenerateContentStream(onEvent).read(sseChunk(chunk).byteInputStream(), runController))
            }
        }
        val tools = JSONArray()
        for (name in listOf("capture_a", "capture_b")) {
            tools.put(JSONObject().put("type", "function").put("function", JSONObject().put("name", name)))
        }
        val result = AgentModelClient.complete(
            config = cfg,
            prompt = "测试工具截图",
            toolExecutor = AgentModelClient.ToolExecutor { call ->
                val data = if (call.name == "capture_a") "AA==" else "AQ=="
                AgentModelClient.ToolResult("{}", listOf(AgentModelClient.ModelImage("data:image/png;base64,$data", "image/png", 1)))
            },
            additionalTools = tools,
            provider = provider,
        )
        fun responseParts(request: JSONArray, turn: Int): List<JSONObject> {
            val parts = request.getJSONObject(turn).getJSONArray("parts")
            return (0 until parts.length()).map { parts.getJSONObject(it).getJSONObject("functionResponse") }
        }
        fun imageData(response: JSONObject): String = response.getJSONArray("parts").getJSONObject(0)
            .getJSONObject("inlineData").getString("data")

        val firstBatch = responseParts(sent[1], 2)
        assertEquals(listOf("a", "b"), firstBatch.map { it.getString("id") })
        assertEquals(listOf("AA==", "AQ=="), firstBatch.map(::imageData))
        // 前轮工具截图按 append-only 保留以维持前缀缓存，且后续轮复用 id="a" 时不覆盖首轮截图
        assertEquals(listOf("AA==", "AQ=="), responseParts(sent[2], 2).map(::imageData))
        assertEquals("AQ==", imageData(responseParts(sent[2], 4).single()))
        assertEquals("已完成", result.content)
        val transcript = AgentConversationCodec.encodeTranscriptForStorage(result.transcript)
        assertFalse(transcript.contains("data:image"))
        assertFalse(transcript.contains("AA==") || transcript.contains("AQ=="))
    }

    @Test
    fun steeringDuringSingleAndParallelToolCallsStaysInSeparateUserTurnWithIntactResponses() {
        val sent = mutableListOf<JSONArray>()
        val controller = AgentRunController()
        val provider = object : AgentProviderClient by VertexGenerateContentProvider {
            override fun complete(
                request: ProviderRequest,
                runController: AgentRunController,
                onEvent: (ProviderEvent) -> Unit,
            ): ProviderResponse {
                sent += VertexGenerateContentRequest.build(
                    request.effectiveConfig,
                    request.messages,
                    request.effectiveTools,
                    request.purpose,
                    request.toolResultImages,
                ).getJSONArray("contents")
                val chunk = when (sent.size) {
                    1 -> """{"candidates":[{"content":{"parts":[{"functionCall":{"id":"a","name":"capture_a"},"thoughtSignature":"sig1"},{"functionCall":{"id":"b","name":"capture_b"}}]},"finishReason":"STOP"}]}"""
                    2 -> """{"candidates":[{"content":{"parts":[{"functionCall":{"id":"c","name":"capture_b"},"thoughtSignature":"sig2"}]},"finishReason":"STOP"}]}"""
                    else -> """{"candidates":[{"content":{"parts":[{"text":"已按补充完成"}]},"finishReason":"STOP"}]}"""
                }
                return ProviderResponse(VertexGenerateContentStream(onEvent).read(sseChunk(chunk).byteInputStream(), runController))
            }
        }
        val tools = JSONArray()
        for (name in listOf("capture_a", "capture_b")) {
            tools.put(JSONObject().put("type", "function").put("function", JSONObject().put("name", name)))
        }
        var bCallCount = 0
        val result = AgentModelClient.complete(
            config = config(),
            prompt = "检查两项结果",
            toolExecutor = AgentModelClient.ToolExecutor { call ->
                when (call.name) {
                    "capture_a" -> {
                        controller.steer("改成只分析第二个结果")
                        AgentModelClient.ToolResult(
                            """{"ok":true,"source":"a"}""",
                            listOf(AgentModelClient.ModelImage("data:image/png;base64,AA==", "image/png", 1)),
                        )
                    }
                    else -> {
                        bCallCount += 1
                        if (bCallCount == 2) controller.steer("输出简短结论")
                        AgentModelClient.ToolResult(
                            """{"ok":true,"source":"b-$bCallCount"}""",
                            listOf(AgentModelClient.ModelImage("data:image/png;base64,AQ==", "image/png", 1)),
                        )
                    }
                }
            },
            additionalTools = tools,
            provider = provider,
            runController = controller,
        )

        assertEquals("已按补充完成", result.content)
        assertEquals(3, sent.size)

        // Round 2（并行工具调用 + 运行中 steering）：工具结果独占 user turn，steering 落在独立后续 user turn。
        val round2 = sent[1]
        assertEquals(4, round2.length())
        assertEquals(listOf("user", "model", "user", "user"), (0 until round2.length()).map { round2.getJSONObject(it).getString("role") })
        val round2ToolParts = round2.getJSONObject(2).getJSONArray("parts")
        assertEquals(2, round2ToolParts.length())
        val firstResp = round2ToolParts.getJSONObject(0).getJSONObject("functionResponse")
        val secondResp = round2ToolParts.getJSONObject(1).getJSONObject("functionResponse")
        assertEquals("a", firstResp.getString("id"))
        assertEquals("a", firstResp.getJSONObject("response").getString("source"))
        assertEquals("AA==", firstResp.getJSONArray("parts").getJSONObject(0).getJSONObject("inlineData").getString("data"))
        assertEquals("b", secondResp.getString("id"))
        assertEquals("b-1", secondResp.getJSONObject("response").getString("source"))
        assertEquals("AQ==", secondResp.getJSONArray("parts").getJSONObject(0).getJSONObject("inlineData").getString("data"))
        assertFalse(round2ToolParts.toString().contains("改成只分析第二个结果"))

        val round2SteerParts = round2.getJSONObject(3).getJSONArray("parts")
        assertEquals(1, round2SteerParts.length())
        assertFalse(round2SteerParts.getJSONObject(0).has("functionResponse"))
        assertTrue(round2SteerParts.getJSONObject(0).getString("text").contains("改成只分析第二个结果"))

        // Round 3（多轮续接 + 单工具调用 + 第二次 steering）：前轮图片按 append-only 保留，本轮工具与 steering 各自独立。
        val round3 = sent[2]
        assertEquals(7, round3.length())
        assertEquals(
            listOf("user", "model", "user", "user", "model", "user", "user"),
            (0 until round3.length()).map { round3.getJSONObject(it).getString("role") },
        )
        val round3FirstBatch = round3.getJSONObject(2).getJSONArray("parts")
        assertEquals(
            "AA==",
            round3FirstBatch.getJSONObject(0).getJSONObject("functionResponse").getJSONArray("parts").getJSONObject(0)
                .getJSONObject("inlineData").getString("data"),
        )
        assertEquals(
            "AQ==",
            round3FirstBatch.getJSONObject(1).getJSONObject("functionResponse").getJSONArray("parts").getJSONObject(0)
                .getJSONObject("inlineData").getString("data"),
        )
        assertTrue(round3.getJSONObject(3).getJSONArray("parts").getJSONObject(0).getString("text").contains("改成只分析第二个结果"))

        val round3SingleResp = round3.getJSONObject(5).getJSONArray("parts").getJSONObject(0).getJSONObject("functionResponse")
        assertEquals("c", round3SingleResp.getString("id"))
        assertEquals("b-2", round3SingleResp.getJSONObject("response").getString("source"))
        assertEquals("AQ==", round3SingleResp.getJSONArray("parts").getJSONObject(0).getJSONObject("inlineData").getString("data"))
        assertEquals(1, round3.getJSONObject(5).getJSONArray("parts").length())

        val round3SteerParts = round3.getJSONObject(6).getJSONArray("parts")
        assertEquals(1, round3SteerParts.length())
        assertTrue(round3SteerParts.getJSONObject(0).getString("text").contains("输出简短结论"))
    }

    @Test
    fun outOfOrderParallelResultsAndMultipleSteeringMessagesPreserveCallOrderAndCorrectionOrder() {
        val sse = sseChunk(
            """{"candidates":[{"content":{"role":"model","parts":[{"functionCall":{"id":"c1","name":"lookup","args":{"q":"1"}},"thoughtSignature":"sig-1"},{"functionCall":{"id":"c2","name":"lookup","args":{"q":"2"}}},{"functionCall":{"id":"c3","name":"lookup","args":{"q":"3"}}}]},"finishReason":"STOP"}]}""",
        )
        val assistant = VertexGenerateContentStream({}).read(sse.byteInputStream(), AgentRunController())
        val callIds = assistant.toolCalls.map { it.id }
        val img = AgentModelClient.ModelImage("data:image/png;base64,AA==", "image/png", 1)

        val messages = listOf(
            AgentMessage.userText("并行查三项", isRunStart = true),
            assistant,
            AgentMessage.ToolResult(toolCallId = callIds[1], content = """{"idx":2}"""),
            AgentMessage.userText("第一条纠正", origin = AgentUserTurnOrigin.STEERING),
            AgentMessage.ToolResult(toolCallId = callIds[2], content = """{"idx":3}"""),
            AgentMessage.ToolResult(toolCallId = callIds[0], content = """{"idx":1}"""),
            AgentMessage.userText("第二条纠正", origin = AgentUserTurnOrigin.STEERING),
        )
        val contents = VertexContentHistory.contents(messages, mapOf(callIds[0] to listOf(img)))

        assertEquals(4, contents.length())
        assertEquals(listOf("user", "model", "user", "user"), (0 until contents.length()).map { contents.getJSONObject(it).getString("role") })
        val fnParts = contents.getJSONObject(2).getJSONArray("parts")
        assertEquals(3, fnParts.length())
        assertEquals(
            listOf("c1", "c2", "c3"),
            (0 until fnParts.length()).map { fnParts.getJSONObject(it).getJSONObject("functionResponse").getString("id") },
        )
        assertEquals(
            listOf(1, 2, 3),
            (0 until fnParts.length()).map { fnParts.getJSONObject(it).getJSONObject("functionResponse").getJSONObject("response").getInt("idx") },
        )
        assertEquals(
            "AA==",
            fnParts.getJSONObject(0).getJSONObject("functionResponse")
                .getJSONArray("parts").getJSONObject(0).getJSONObject("inlineData").getString("data"),
        )

        val steerParts = contents.getJSONObject(3).getJSONArray("parts")
        assertEquals(2, steerParts.length())
        assertEquals("第一条纠正", steerParts.getJSONObject(0).getString("text"))
        assertEquals("第二条纠正", steerParts.getJSONObject(1).getString("text"))
    }

    @Test
    fun steeringAfterCompactedHistoryWithoutRunStartPreservesLiveSignedToolChain() {
        val sse = sseChunk(
            """{"candidates":[{"content":{"role":"model","parts":[{"functionCall":{"id":"call-post","name":"lookup","args":{"q":"x"}},"thoughtSignature":"sig-post"}]},"finishReason":"STOP"}]}""",
        )
        val assistant = VertexGenerateContentStream({}).read(sse.byteInputStream(), AgentRunController())
        val callId = assistant.toolCalls.single().id
        val img = AgentModelClient.ModelImage("data:image/png;base64,AA==", "image/png", 1)

        // 模拟上下文压缩后已无 isRunStart=true 的初始用户消息，仅剩摘要、继续指令与当轮工具链 + steering。
        val messages = listOf(
            AgentMessage.assistant(content = "[Eta 上下文摘要] 已完成前置步骤"),
            AgentMessage.userText("继续下一步", origin = AgentUserTurnOrigin.STEERING),
            assistant,
            AgentMessage.ToolResult(toolCallId = callId, content = """{"ok":true,"val":"ok"}"""),
            AgentMessage.userText("改成只核对最后一项", origin = AgentUserTurnOrigin.STEERING),
        )
        val contents = VertexContentHistory.contents(messages, mapOf(callId to listOf(img)))

        assertEquals(4, contents.length())
        assertEquals(listOf("user", "model", "user", "user"), (0 until contents.length()).map { contents.getJSONObject(it).getString("role") })
        val leadParts = contents.getJSONObject(0).getJSONArray("parts")
        assertTrue(leadParts.getJSONObject(0).getString("text").contains("历史对话文本记录"))
        assertEquals("继续下一步", leadParts.getJSONObject(1).getString("text"))
        val modelPart = contents.getJSONObject(1).getJSONArray("parts").getJSONObject(0)
        assertEquals("sig-post", modelPart.getString("thoughtSignature"))
        val fnResp = contents.getJSONObject(2).getJSONArray("parts").getJSONObject(0).getJSONObject("functionResponse")
        assertEquals("call-post", fnResp.getString("id"))
        assertEquals("ok", fnResp.getJSONObject("response").getString("val"))
        assertEquals("AA==", fnResp.getJSONArray("parts").getJSONObject(0).getJSONObject("inlineData").getString("data"))
        assertEquals("改成只核对最后一项", contents.getJSONObject(3).getJSONArray("parts").getJSONObject(0).getString("text"))
    }

    @Test
    fun streamRequiresNaturalStopBeforeReturningTextOrToolCalls() {
        val call = sseChunk(
            """{"candidates":[{"content":{"role":"model","parts":[{"functionCall":{"name":"lookup","args":{"q":"值"}},"thoughtSignature":"fixture"}]}}]}""",
        )
        val text = sseChunk("""{"candidates":[{"content":{"role":"model","parts":[{"text":"半截输出"}]}}]}""")
        for ((suffix, error) in listOf(
            "" to "STREAM_INCOMPLETE",
            "data: [DONE]\n\n" to "STREAM_INCOMPLETE",
            """data: {"candidates":[{"finishReason":"STOP"}]}""" to "STREAM_INCOMPLETE",
            sseChunk("""{"candidates":[{"finishReason":"MAX_TOKENS"}]}""") to "MODEL_OUTPUT_LIMIT",
            sseChunk("""{"candidates":[{"finishReason":"CONTINUATION","continuationToken":"fixture"}]}""") to "MODEL_OUTPUT_LIMIT",
            sseChunk("""{"candidates":[{"finishReason":"MALFORMED_FUNCTION_CALL"}]}""") to "GEMINI_INVALID_TOOL_CALL",
            sseChunk("""{"candidates":[{"finishReason":"SAFETY"}]}""") to "CONTENT_FILTER",
        )) {
            for (prefix in listOf(call, text)) {
                val failure = assertThrows(AgentModelFailure::class.java) {
                    VertexGenerateContentStream({}).read((prefix + suffix).byteInputStream(), AgentRunController())
                }
                assertEquals(error, failure.code)
            }
        }
        assertThrows(AgentModelFailure::class.java) {
            val partial = sseChunk(
                """{"candidates":[{"content":{"parts":[{"functionCall":{"name":"lookup","willContinue":true},"thoughtSignature":"fixture"}]},"finishReason":"STOP"}]}""",
            )
            VertexGenerateContentStream({}).read(partial.byteInputStream(), AgentRunController())
        }
        val finished = sseChunk("""{"candidates":[{"finishReason":"STOP"}]}""")
        val first = VertexGenerateContentStream({}).read((call + finished).byteInputStream(), AgentRunController())
        val second = VertexGenerateContentStream({}).read((call + finished).byteInputStream(), AgentRunController())
        assertNotEquals(first.toolCalls.single().id, second.toolCalls.single().id)
    }

    @Test
    fun providerUsesConfiguredEndpointAndDoesNotFollowRedirectsOrGuessProjects() {
        val requestedPaths = Collections.synchronizedList(mutableListOf<String>())
        val target = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        target.createContext("/") { exchange ->
            exchange.sendResponseHeaders(204, -1)
            exchange.close()
        }
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val nextStatus = AtomicInteger(404)
        server.createContext("/") { exchange ->
            val status = nextStatus.get()
            requestedPaths += exchange.requestURI.toString()
            assertEquals("AQ.fixture", exchange.requestHeaders.getFirst("x-goog-api-key"))
            if (status == 307) exchange.responseHeaders.add("Location", "http://127.0.0.1:${target.address.port}/other")
            val payload = if (status == 200) {
                sseChunk("""{"candidates":[{"content":{"parts":[{"text":"已完成"}]},"finishReason":"STOP"}]}""")
            } else {
                """{"error":{"message":"projects/987654321/locations/asia-southeast1/model missing"}}"""
            }
            val bytes = payload.toByteArray()
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        target.start()
        server.start()
        try {
            val request = ProviderRequest(
                config().copy(baseUrl = "http://127.0.0.1:${server.address.port}/v1beta1", vertexProject = ""),
                listOf(AgentMessage.userText("你好")),
            )
            for (httpStatus in listOf(404, 307)) {
                nextStatus.set(httpStatus)
                val failure = assertThrows(AgentModelFailure::class.java) {
                    VertexGenerateContentProvider.complete(request, AgentRunController()) {}
                }
                assertEquals("HTTP_$httpStatus", failure.code)
            }
            nextStatus.set(200)
            val response = VertexGenerateContentProvider.complete(request, AgentRunController()) {}
            assertEquals("已完成", response.assistantMessage.textContent)
            assertEquals(List(3) { "/v1beta1/publishers/google/models/gemini-4-hydrogen:streamGenerateContent?alt=sse" }, requestedPaths)
        } finally {
            server.stop(0)
            target.stop(0)
        }
    }

    private fun sseChunk(json: String): String = "data: $json\n\n"

    private fun config(): AgentModelClient.ModelConfig = AgentModelClient.ModelConfig(
        providerId = "vertex-test",
        providerName = "Vertex AI",
        providerType = ProviderTypes.GEMINI,
        geminiEndpointMode = GeminiEndpointMode.VERTEX_AI,
        baseUrl = GeminiProviderSetting.DEFAULT_VERTEX_BASE_URL,
        apiKey = "AQ.fixture",
        model = "gemini-4-hydrogen",
        systemPrompt = "",
        customHeaders = listOf(CustomHeader("x-test", "1")),
        thinkingEnabled = true,
        reasoningEffort = ReasoningEffort.DEFAULT,
        reasoningCapabilities = ModelReasoningCapabilities(
            supportedEfforts = listOf(ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH, ReasoningEffort.XHIGH),
            defaultEffort = ReasoningEffort.HIGH,
            defaultEnabled = true,
            mandatory = true,
        ),
    )
}
