package io.github.mangi.eta.agent.model.provider

import com.sun.net.httpserver.HttpServer
import io.github.mangi.eta.agent.model.AgentAssistantBlock
import io.github.mangi.eta.agent.model.AgentConversationCodec
import io.github.mangi.eta.agent.model.AgentMessage
import io.github.mangi.eta.agent.model.AgentMessageTransforms
import io.github.mangi.eta.agent.model.AgentToolDefinition
import io.github.mangi.eta.agent.model.AgentUserTurnOrigin
import io.github.mangi.eta.agent.model.ProviderReplayState
import io.github.mangi.eta.agent.model.catalog.AgentToolSchema
import io.github.mangi.eta.agent.model.catalog.AgentWebToolCatalog
import io.github.mangi.eta.agent.model.provider.anthropic.AnthropicMessagesProvider
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.data.model.CustomBody
import io.github.mangi.eta.data.model.ModelReasoningCapabilities
import io.github.mangi.eta.data.model.ProviderSourceTypes
import io.github.mangi.eta.data.model.ProviderTypes
import io.github.mangi.eta.data.model.ReasoningEffort
import java.io.OutputStream
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.serialization.json.JsonPrimitive
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnthropicMessagesProviderTest {
    @Test
    fun newAdaptiveModelsHaveRoomForThinkingAndExplicitMaxTokensWins() {
        val body = event("message_stop", JSONObject())
        val cases = listOf(
            Triple("claude-fable-5-1", emptyList<CustomBody>(), 16_384),
            Triple("claude-opus-5-5", emptyList<CustomBody>(), 16_384),
            Triple("claude-sonnet-5", emptyList<CustomBody>(), 4096),
            Triple("claude-fable-5-1", listOf(CustomBody("max_tokens", JsonPrimitive(8192))), 8192),
        )
        cases.forEach { (model, customBody, expectedMaxTokens) ->
            val requestBody = AtomicReference<String>()
            withAnthropicServer(body, onRequest = requestBody::set) { baseUrl ->
                val fixture = providerRequest(baseUrl)
                AnthropicMessagesProvider.complete(
                    fixture.copy(
                        config = fixture.config.copy(
                            model = model,
                            customBody = customBody,
                            reasoningEffort = if (customBody.isEmpty()) ReasoningEffort.DEFAULT else ReasoningEffort.XHIGH,
                        ),
                    ),
                    AgentRunController(),
                )
            }
            assertEquals(expectedMaxTokens, JSONObject(requestBody.get()).getInt("max_tokens"))
        }
    }

    @Test
    fun reasoningCapableModelsDefaultTo16kFloorAndHonorKnownMaxOutputTokens() {
        val capabilities = ModelReasoningCapabilities(
            supportedEfforts = listOf(ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH),
            canDisable = true,
        )
        val defaultReasoning = AnthropicMessagesProvider.buildRequestJson(
            config = AgentModelClient.ModelConfig(
                providerType = ProviderTypes.ANTHROPIC,
                providerSourceType = ProviderSourceTypes.ANTHROPIC,
                baseUrl = "https://api.anthropic.com",
                apiKey = "key",
                model = "claude-sonnet-5",
                systemPrompt = "",
                thinkingEnabled = true,
                reasoningEffort = ReasoningEffort.DEFAULT,
                reasoningCapabilities = capabilities,
            ),
            messages = listOf(AgentMessage.userText("你好")),
            tools = emptyList(),
        )
        assertEquals(16_384, defaultReasoning.getInt("max_tokens"))

        val explicitCatalogLimit = AnthropicMessagesProvider.buildRequestJson(
            config = AgentModelClient.ModelConfig(
                providerType = ProviderTypes.ANTHROPIC,
                providerSourceType = ProviderSourceTypes.MINIMAX,
                baseUrl = "https://api.minimaxi.com/anthropic",
                apiKey = "key",
                model = "MiniMax-M2.7",
                systemPrompt = "",
                maxOutputTokens = 64_000,
                thinkingEnabled = true,
                reasoningEffort = ReasoningEffort.DEFAULT,
                reasoningCapabilities = capabilities,
            ),
            messages = listOf(AgentMessage.userText("你好")),
            tools = emptyList(),
        )
        assertEquals(64_000, explicitCatalogLimit.getInt("max_tokens"))

        val oversizedCatalogLimit = AnthropicMessagesProvider.buildRequestJson(
            config = AgentModelClient.ModelConfig(
                providerType = ProviderTypes.ANTHROPIC,
                providerSourceType = ProviderSourceTypes.CUSTOM,
                baseUrl = "https://gateway.example.com/anthropic/v1",
                apiKey = "key",
                model = "kimi-k3.1-pro",
                systemPrompt = "",
                contextWindow = 1_048_576,
                maxOutputTokens = 1_048_576,
                thinkingEnabled = true,
                reasoningEffort = ReasoningEffort.DEFAULT,
                reasoningCapabilities = capabilities,
            ),
            messages = listOf(AgentMessage.userText("你好")),
            tools = emptyList(),
        )
        assertEquals(65_536, oversizedCatalogLimit.getInt("max_tokens"))

        val maxCapabilities = capabilities.copy(
            supportedEfforts = capabilities.supportedEfforts + ReasoningEffort.MAX,
        )
        val deepSeekCapped = AnthropicMessagesProvider.buildRequestJson(
            config = AgentModelClient.ModelConfig(
                providerType = ProviderTypes.ANTHROPIC,
                providerSourceType = ProviderSourceTypes.DEEPSEEK,
                baseUrl = "https://api.deepseek.com/anthropic",
                apiKey = "key",
                model = "deepseek-flash",
                systemPrompt = "",
                contextWindow = 1_048_576,
                maxOutputTokens = 393_216,
                thinkingEnabled = true,
                reasoningEffort = ReasoningEffort.MAX,
                reasoningCapabilities = maxCapabilities,
            ),
            messages = listOf(AgentMessage.userText("你好")),
            tools = emptyList(),
        )
        assertEquals(64_000, deepSeekCapped.getInt("max_tokens"))

        val equalWindowSmallModel = AnthropicMessagesProvider.buildRequestJson(
            config = AgentModelClient.ModelConfig(
                providerType = ProviderTypes.ANTHROPIC,
                providerSourceType = ProviderSourceTypes.CUSTOM,
                baseUrl = "https://gateway.example.com/anthropic/v1",
                apiKey = "key",
                model = "compact-reasoner",
                systemPrompt = "",
                contextWindow = 32_768,
                maxOutputTokens = 32_768,
                thinkingEnabled = true,
                reasoningEffort = ReasoningEffort.MAX,
                reasoningCapabilities = maxCapabilities,
            ),
            messages = listOf(AgentMessage.userText("你好")),
            tools = emptyList(),
        )
        assertEquals(16_384, equalWindowSmallModel.getInt("max_tokens"))
    }

    @Test
    fun toolResultRequestReplaysOrderedThinkingAndRedactedBlocksWithoutPersistingThem() {
        val firstResponse = buildString {
            append(blockStart(0, JSONObject().put("type", "thinking").put("thinking", "先判断")))
            append(blockDelta(0, JSONObject().put("type", "thinking_delta").put("thinking", "所需信息")))
            append(blockDelta(0, JSONObject().put("type", "signature_delta").put("signature", "signature-")))
            append(blockDelta(0, JSONObject().put("type", "signature_delta").put("signature", "one")))
            append(blockStop(0))
            append(blockStart(1, JSONObject().put("type", "text").put("text", "开始查询")))
            append(blockStop(1))
            append(
                blockStart(
                    2,
                    JSONObject().put("type", "tool_use").put("id", "toolu_one")
                        .put("name", "device_info").put("input", JSONObject()),
                ),
            )
            append(blockDelta(2, JSONObject().put("type", "input_json_delta").put("partial_json", "{\"detail\":true}")))
            append(blockStop(2))
            append(blockStart(3, JSONObject().put("type", "redacted_thinking").put("data", "redacted-one")))
            append(blockStop(3))
            append(blockStart(4, JSONObject().put("type", "thinking").put("thinking", "")))
            append(blockDelta(4, JSONObject().put("type", "signature_delta").put("signature", "signature-two")))
            append(blockStop(4))
            append(
                blockStart(
                    5,
                    JSONObject().put("type", "tool_use").put("id", "toolu_two")
                        .put("name", "get_current_context").put("input", JSONObject()),
                ),
            )
            append(blockDelta(5, JSONObject().put("type", "input_json_delta").put("partial_json", "{}")))
            append(blockStop(5))
            append(event("message_delta", JSONObject().put("delta", JSONObject().put("stop_reason", "tool_use"))))
            append(event("message_stop", JSONObject()))
        }
        lateinit var assistant: AgentMessage.Assistant
        withAnthropicServer(firstResponse) { baseUrl ->
            assistant = AnthropicMessagesProvider.complete(providerRequest(baseUrl), AgentRunController())
                .assistantMessage
        }
        val calls = assistant.toolCalls
        val durable = AgentConversationCodec.encodeTranscriptForStorage(
            listOf(AgentConversationCodec.durableMessage(assistant)),
        )
        assertFalse(durable.contains("signature-one"))
        assertFalse(durable.contains("signature-two"))
        assertFalse(durable.contains("redacted-one"))

        val messages = listOf(
            AgentMessage.userText("读取设备信息和当前上下文"),
            assistant,
            AgentMessage.toolResult(calls[0], AgentModelClient.ToolResult("设备信息")),
            AgentMessage.toolResult(calls[1], AgentModelClient.ToolResult("当前上下文")),
        )
        val secondResponse = blockStart(0, JSONObject().put("type", "text").put("text", "已完成")) +
            blockStop(0) + event("message_stop", JSONObject())
        val requestBody = AtomicReference<String>()
        withAnthropicServer(secondResponse, onRequest = requestBody::set) { baseUrl ->
            AnthropicMessagesProvider.complete(
                providerRequest(baseUrl).copy(messages = messages),
                AgentRunController(),
            )
        }

        val requestMessages = JSONObject(requestBody.get()).getJSONArray("messages")
        val blocks = requestMessages.getJSONObject(1).getJSONArray("content")
        assertEquals(
            listOf("thinking", "text", "tool_use", "redacted_thinking", "thinking", "tool_use"),
            (0 until blocks.length()).map { blocks.getJSONObject(it).getString("type") },
        )
        assertEquals("先判断所需信息", blocks.getJSONObject(0).getString("thinking"))
        assertEquals("signature-one", blocks.getJSONObject(0).getString("signature"))
        assertEquals("开始查询", blocks.getJSONObject(1).getString("text"))
        assertTrue(blocks.getJSONObject(2).getJSONObject("input").getBoolean("detail"))
        assertEquals("redacted-one", blocks.getJSONObject(3).getString("data"))
        assertEquals("", blocks.getJSONObject(4).getString("thinking"))
        assertEquals("signature-two", blocks.getJSONObject(4).getString("signature"))
        assertEquals("toolu_two", blocks.getJSONObject(5).getString("id"))
        assertEquals(3, requestMessages.length())
        val toolResults = requestMessages.getJSONObject(2).getJSONArray("content")
        assertEquals("toolu_one", toolResults.getJSONObject(0).getString("tool_use_id"))
        assertEquals("toolu_two", toolResults.getJSONObject(1).getString("tool_use_id"))
        assertFalse(requestBody.get().contains("_eta_anthropic_content_blocks"))
    }

    @Test
    fun inputSchemaDropsTopLevelCombinatorsButKeepsNestedOnesAndLocalSchema() {
        val tools = JSONArray().also { array ->
            AgentWebToolCatalog.appendTo(array)
            array.put(
                AgentToolSchema.function(
                    name = "top_level_union",
                    description = "顶层组合子",
                    parameters = JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject()
                                .put("url", JSONObject().put("type", "string"))
                                .put("document_id", JSONObject().put("type", "string")),
                        )
                        .put(
                            "oneOf",
                            JSONArray()
                                .put(JSONObject().put("required", JSONArray().put("url")))
                                .put(JSONObject().put("required", JSONArray().put("document_id"))),
                        ),
                ),
            )
            array.put(
                AgentToolSchema.function(
                    name = "nested",
                    description = "嵌套组合子",
                    parameters = JSONObject().put("type", "object").put(
                        "properties",
                        JSONObject().put(
                            "value",
                            JSONObject().put(
                                "anyOf",
                                JSONArray()
                                    .put(JSONObject().put("type", "string"))
                                    .put(JSONObject().put("type", "integer")),
                            ),
                        ),
                    ),
                ),
            )
        }
        val original = tools.toString()
        val requestBody = AtomicReference<String>()
        withAnthropicServer(event("message_stop", JSONObject()), onRequest = requestBody::set) { baseUrl ->
            AnthropicMessagesProvider.complete(
                providerRequest(baseUrl).copy(tools = AgentToolDefinition.fromJsonArray(tools)),
                AgentRunController(),
            )
        }

        val sent = JSONObject(requestBody.get()).getJSONArray("tools")
        (0 until sent.length()).map { sent.getJSONObject(it).getJSONObject("input_schema") }.forEach { schema ->
            listOf("oneOf", "anyOf", "allOf").forEach { assertFalse(schema.has(it)) }
            assertEquals("object", schema.getString("type"))
        }
        val fetchUrl = (0 until sent.length()).map(sent::getJSONObject).single { it.getString("name") == "fetch_url" }
        assertTrue(fetchUrl.getJSONObject("input_schema").getJSONObject("properties").has("document_id"))
        val nested = (0 until sent.length()).map(sent::getJSONObject).single { it.getString("name") == "nested" }
        assertTrue(nested.getJSONObject("input_schema").getJSONObject("properties").getJSONObject("value").has("anyOf"))
        assertEquals(original, tools.toString())
    }

    @Test
    fun parallelToolResultsAndObservationShareOneUserTurnWithResultsFirst() {
        val assistant = AgentMessage.assistant(
            toolCalls = listOf(
                AgentModelClient.ToolCall("toolu_a", "device_info", "{}"),
                AgentModelClient.ToolCall("toolu_b", "get_current_context", "{}"),
            ),
        )
        val messages = listOf(
            AgentMessage.userText("开始"),
            assistant,
            AgentMessage.ToolResult(toolCallId = "toolu_a", content = "A"),
            AgentMessage.ToolResult(toolCallId = "toolu_b", content = "B"),
            AgentMessage.userText("用户补充"),
        )
        val requestBody = AtomicReference<String>()
        withAnthropicServer(event("message_stop", JSONObject()), onRequest = requestBody::set) { baseUrl ->
            AnthropicMessagesProvider.complete(providerRequest(baseUrl).copy(messages = messages), AgentRunController())
        }

        val sent = JSONObject(requestBody.get()).getJSONArray("messages")
        assertEquals(listOf("user", "assistant", "user"), (0 until sent.length()).map { sent.getJSONObject(it).getString("role") })
        val turn = sent.getJSONObject(2).getJSONArray("content")
        assertEquals(listOf("tool_result", "tool_result", "text"), (0 until turn.length()).map { turn.getJSONObject(it).getString("type") })
        assertEquals("toolu_b", turn.getJSONObject(1).getString("tool_use_id"))
        assertEquals("用户补充", turn.getJSONObject(2).getString("text"))
    }

    @Test
    fun multimodalToolResultsEmbedNormalImagesAndSplitErrorImagesAfterToolResults() {
        val screenshot = AgentModelClient.ModelImage(
            reference = "data:image/png;base64,iVBORw0KGgo=",
            mimeType = "image/png",
            bytes = 8,
        )
        val assistant = AgentMessage.assistant(
            toolCalls = listOf(
                AgentModelClient.ToolCall("toolu_ok", "observe_screen", "{}"),
                AgentModelClient.ToolCall("toolu_err", "browser_use", "{}"),
            ),
        )
        val messages = listOf(
            AgentMessage.userText("检查页面"),
            assistant,
            AgentMessage.ToolResult(toolCallId = "toolu_ok", content = """{"ok":true}""", toolName = "observe_screen"),
            AgentMessage.ToolResult(toolCallId = "toolu_err", content = """{"ok":false,"code":"FAILED"}""", toolName = "browser_use"),
        )
        val body = AnthropicMessagesProvider.buildRequestJson(
            config = providerRequest("https://api.anthropic.com").config,
            messages = messages,
            tools = emptyList(),
            toolResultImages = mapOf(
                "toolu_ok" to listOf(screenshot),
                "toolu_err" to listOf(screenshot),
            ),
        )

        val lastTurn = body.getJSONArray("messages").getJSONObject(2).getJSONArray("content")
        // 前两个块必须全是 tool_result，报错图片被拆到后面作为 text + image
        assertEquals(
            listOf("tool_result", "tool_result", "text", "image"),
            (0 until lastTurn.length()).map { lastTurn.getJSONObject(it).getString("type") },
        )
        val okResult = lastTurn.getJSONObject(0)
        assertEquals("image", okResult.getJSONArray("content").getJSONObject(1).getString("type"))
        assertFalse(okResult.has("cache_control"))

        val errResult = lastTurn.getJSONObject(1)
        assertTrue(errResult.getBoolean("is_error"))
        assertTrue(errResult.getString("content").contains(AgentMessageTransforms.ERROR_TOOL_IMAGE_PLACEHOLDER))
        // 工具结果图片在同会话内按 append-only 持久保留，缓存断点可直接落在尾部最新图片块上
        assertFalse(errResult.has("cache_control"))
        assertFalse(lastTurn.getJSONObject(2).has("cache_control"))
        assertTrue(lastTurn.getJSONObject(3).has("cache_control"))
    }

    @Test
    fun placesCacheControlBreakpointOnToolResultCarryingRetainedScreenshot() {
        val screenshot = AgentModelClient.ModelImage(
            reference = "data:image/jpeg;base64,iVBORw0KGgo=",
            mimeType = "image/jpeg",
            bytes = 8,
            source = "screen",
            preserveOriginal = true,
        )
        val assistant = AgentMessage.assistant(
            toolCalls = listOf(
                AgentModelClient.ToolCall("toolu_screen", "observe_screen", "{}"),
            ),
        )
        val messages = listOf(
            AgentMessage.userText("查看当前页面"),
            assistant,
            AgentMessage.ToolResult(toolCallId = "toolu_screen", content = """{"ok":true}""", toolName = "observe_screen"),
        )
        val body = AnthropicMessagesProvider.buildRequestJson(
            config = providerRequest("https://api.anthropic.com").config,
            messages = messages,
            tools = emptyList(),
            toolResultImages = mapOf("toolu_screen" to listOf(screenshot)),
        )

        val lastTurn = body.getJSONArray("messages").getJSONObject(2).getJSONArray("content")
        assertEquals(1, lastTurn.length())
        val toolResult = lastTurn.getJSONObject(0)
        assertEquals("tool_result", toolResult.getString("type"))
        assertEquals("image", toolResult.getJSONArray("content").getJSONObject(1).getString("type"))
        assertTrue(toolResult.has("cache_control"))
    }

    @Test
    fun deepSeekAnthropicEndpointSkipsExplicitCacheControlBreakpoints() {
        val tools = listOf(
            AgentToolDefinition.of(name = "device_info", parameters = JSONObject().put("type", "object")),
        )
        val body = AnthropicMessagesProvider.buildRequestJson(
            config = AgentModelClient.ModelConfig(
                providerType = ProviderTypes.ANTHROPIC,
                providerSourceType = ProviderSourceTypes.DEEPSEEK,
                baseUrl = "https://api.deepseek.com/anthropic",
                apiKey = "key",
                model = "deepseek-reasoner",
                systemPrompt = "",
            ),
            messages = listOf(
                AgentMessage.system("系统指令"),
                AgentMessage.userText("你好"),
            ),
            tools = tools,
        )
        assertFalse(body.toString().contains("cache_control"))
    }

    @Test
    fun usageReportsContextOccupancyAndKeepsInputWhenDeltaOnlyCarriesOutput() {
        val body = event(
            "message_start",
            JSONObject().put(
                "message",
                JSONObject().put(
                    "usage",
                    JSONObject()
                        .put("input_tokens", 100)
                        .put("cache_read_input_tokens", 900)
                        .put("cache_creation_input_tokens", 50)
                        .put("output_tokens", 1),
                ),
            ),
        ) +
            blockStart(0, JSONObject().put("type", "text").put("text", "好")) + blockStop(0) +
            event(
                "message_delta",
                JSONObject().put("delta", JSONObject().put("stop_reason", "end_turn"))
                    .put("usage", JSONObject().put("output_tokens", 42)),
            ) +
            event("message_stop", JSONObject())
        withAnthropicServer(body) { baseUrl ->
            val events = mutableListOf<ProviderEvent>()
            AnthropicMessagesProvider.complete(providerRequest(baseUrl), AgentRunController(), events::add)
            val last = events.filterIsInstance<ProviderEvent.Usage>().last()
            assertEquals(1_050, last.usage.contextTokens)
            assertEquals(1_050, last.contextInputTokens)
            assertEquals(100, last.usage.inputTokens)
            assertEquals(900, last.usage.cachedTokens)
            assertEquals(50, last.usage.cacheWriteTokens)
            assertEquals(42, last.usage.outputTokens)
        }
    }

    @Test
    fun compactionPromptPreservesCurrentTurnThinkingSignaturesForCacheHit() {
        val assistant = signedToolAssistant(id = "toolu_1", signature = "SIG_CURRENT")
        val messages = listOf(
            AgentMessage.system("系统"),
            AgentMessage.userText("问题"),
            assistant,
            AgentMessage.ToolResult(toolCallId = "toolu_1", content = "结果"),
            AgentMessage.userText("生成摘要", origin = AgentUserTurnOrigin.COMPACTION_PROMPT),
        )

        val requestBody = AtomicReference<String>()
        withAnthropicServer(event("message_stop", JSONObject()), onRequest = requestBody::set) { baseUrl ->
            AnthropicMessagesProvider.complete(
                providerRequest(baseUrl).copy(messages = messages, purpose = ProviderRequestPurpose.COMPACTION),
                AgentRunController(),
            )
        }
        assertTrue(requestBody.get().contains("SIG_CURRENT"))
    }

    @Test
    fun refusalStopDetailsReachAssistantMessage() {
        val body = blockStart(0, JSONObject().put("type", "text").put("text", "部分")) + blockStop(0) +
            event(
                "message_delta",
                JSONObject().put(
                    "delta",
                    JSONObject()
                        .put("stop_reason", "refusal")
                        .put(
                            "stop_details",
                            JSONObject().put("type", "refusal").put("category", JSONObject.NULL)
                                .put("explanation", "说明"),
                        ),
                ),
            ) +
            event("message_stop", JSONObject())
        withAnthropicServer(body) { baseUrl ->
            val response = AnthropicMessagesProvider.complete(providerRequest(baseUrl), AgentRunController())
            assertEquals(AssistantStopReason.CONTENT_FILTER, response.stopReason)
            assertEquals("说明", response.assistantMessage.refusalExplanation)
        }
    }

    @Test
    fun completedToolRoundsDoNotReplayOldThinkingSignatures() {
        val messages = listOf(
            AgentMessage.userText("旧问题"),
            signedToolAssistant("toolu_old", "OLD_SIGNATURE", text = "读取"),
            AgentMessage.ToolResult(toolCallId = "toolu_old", content = "旧结果"),
            AgentMessage.assistant(content = "旧回答"),
            AgentMessage.userText("新问题"),
            signedToolAssistant("toolu_current", "CURRENT_SIGNATURE", text = "读取"),
            AgentMessage.ToolResult(toolCallId = "toolu_current", content = "新结果"),
        )
        val requestBody = AtomicReference<String>()
        withAnthropicServer(event("message_stop", JSONObject()), onRequest = requestBody::set) { baseUrl ->
            AnthropicMessagesProvider.complete(
                providerRequest(baseUrl).copy(messages = messages),
                AgentRunController(),
            )
        }

        val body = requestBody.get()
        assertFalse(body.contains("OLD_SIGNATURE"))
        assertTrue(body.contains("CURRENT_SIGNATURE"))
        val sent = JSONObject(body).getJSONArray("messages")
        assertEquals("tool_use", sent.getJSONObject(1).getJSONArray("content").getJSONObject(1).getString("type"))
        assertEquals("thinking", sent.getJSONObject(5).getJSONArray("content").getJSONObject(0).getString("type"))
    }

    @Test
    fun currentTurnKeepsEveryToolRoundSignatureSoThePrefixStaysCacheable() {
        val messages = listOf(
            AgentMessage.system("系统"),
            AgentMessage.userText("问题"),
            signedToolAssistant("toolu_1", "FIRST_SIGNATURE"),
            AgentMessage.ToolResult(toolCallId = "toolu_1", content = "结果一"),
            signedToolAssistant("toolu_2", "SECOND_SIGNATURE"),
            AgentMessage.ToolResult(toolCallId = "toolu_2", content = "结果二"),
            AgentMessage.user(
                text = "观察",
                images = listOf(AgentModelClient.ModelImage(reference = "data:image/png;base64,AA==", mimeType = "image/png", bytes = 1)),
                origin = AgentUserTurnOrigin.OBSERVATION,
            ),
        )
        val tools = listOf(
            AgentToolDefinition.of(name = "a", parameters = JSONObject().put("type", "object")),
            AgentToolDefinition.of(name = "b", parameters = JSONObject().put("type", "object")),
        )
        val requestBody = AtomicReference<String>()
        withAnthropicServer(event("message_stop", JSONObject()), onRequest = requestBody::set) { baseUrl ->
            AnthropicMessagesProvider.complete(
                providerRequest(baseUrl).copy(messages = messages, tools = tools),
                AgentRunController(),
            )
        }

        val body = JSONObject(requestBody.get())
        assertTrue(requestBody.get().contains("FIRST_SIGNATURE"))
        assertTrue(requestBody.get().contains("SECOND_SIGNATURE"))
        assertFalse(requestBody.get().contains("_eta_transient"))
        val sentTools = body.getJSONArray("tools")
        assertFalse(sentTools.getJSONObject(0).has("cache_control"))
        assertTrue(sentTools.getJSONObject(1).has("cache_control"))
        assertTrue(body.getJSONArray("system").getJSONObject(0).has("cache_control"))
        // 观察截图下一轮就会移除，断点落在它前面的工具结果上。
        val lastTurn = body.getJSONArray("messages").let { it.getJSONObject(it.length() - 1) }.getJSONArray("content")
        val marked = (0 until lastTurn.length()).map(lastTurn::getJSONObject).filter { it.has("cache_control") }
        assertEquals(listOf("tool_result"), marked.map { it.getString("type") })
    }

    @Test
    fun inRunSteeringPreservesPreviousRoundSignaturesForCachePrefix() {
        val messages = listOf(
            AgentMessage.system("系统"),
            AgentMessage.userText("问题"),
            signedToolAssistant("toolu_1", "FIRST_SIGNATURE"),
            AgentMessage.ToolResult(toolCallId = "toolu_1", content = "结果一"),
            signedToolAssistant("toolu_2", "SECOND_SIGNATURE"),
            AgentMessage.ToolResult(toolCallId = "toolu_2", content = "结果二"),
            AgentMessage.userText("请改用第二种方案", origin = AgentUserTurnOrigin.STEERING),
        )
        val requestBody = AtomicReference<String>()
        withAnthropicServer(event("message_stop", JSONObject()), onRequest = requestBody::set) { baseUrl ->
            AnthropicMessagesProvider.complete(
                providerRequest(baseUrl).copy(messages = messages),
                AgentRunController(),
            )
        }

        val raw = requestBody.get()
        assertTrue(raw.contains("FIRST_SIGNATURE"))
        assertTrue(raw.contains("SECOND_SIGNATURE"))
        assertFalse(raw.contains("_eta_steering"))
        val sentMessages = JSONObject(raw).getJSONArray("messages")
        val lastContent = sentMessages.getJSONObject(sentMessages.length() - 1).getJSONArray("content")
        assertEquals("tool_result", lastContent.getJSONObject(0).getString("type"))
        assertEquals("text", lastContent.getJSONObject(1).getString("type"))
        assertTrue(lastContent.getJSONObject(1).has("cache_control"))
    }

    @Test
    fun cacheBreakpointLandsOnSteeringBeforeTrailingObservationImage() {
        val toolAssistant = AgentMessage.assistant(
            toolCalls = listOf(AgentModelClient.ToolCall("toolu_obs", "observe_screen", "{}")),
        )
        val messages = listOf(
            AgentMessage.system("系统"),
            AgentMessage.userText("操作"),
            toolAssistant,
            AgentMessage.ToolResult(toolCallId = "toolu_obs", content = """{"ok":true}"""),
            AgentMessage.userText("顺便点确认", origin = AgentUserTurnOrigin.STEERING),
            AgentMessage.user(
                text = "Latest observation image(s) returned by tool(s): observe_screen.",
                images = listOf(
                    AgentModelClient.ModelImage(
                        reference = "data:image/png;base64,iVBORw0KGgo=",
                        mimeType = "image/png",
                        bytes = 8,
                        source = "screen",
                        preserveOriginal = true,
                    ),
                ),
                origin = AgentUserTurnOrigin.OBSERVATION,
            ),
        )
        val requestBody = AtomicReference<String>()
        withAnthropicServer(event("message_stop", JSONObject()), onRequest = requestBody::set) { baseUrl ->
            AnthropicMessagesProvider.complete(
                providerRequest(baseUrl).copy(messages = messages),
                AgentRunController(),
            )
        }

        val sentMessages = JSONObject(requestBody.get()).getJSONArray("messages")
        val lastContent = sentMessages.getJSONObject(sentMessages.length() - 1).getJSONArray("content")
        // 顺序：[tool_result, steering(带 cache_control), obs_text, obs_image]
        assertEquals("tool_result", lastContent.getJSONObject(0).getString("type"))
        assertFalse(lastContent.getJSONObject(0).has("cache_control"))
        assertEquals("text", lastContent.getJSONObject(1).getString("type"))
        assertTrue(lastContent.getJSONObject(1).getString("text").contains("顺便点确认"))
        assertTrue(lastContent.getJSONObject(1).has("cache_control"))
        assertFalse(lastContent.getJSONObject(2).has("cache_control"))
        assertFalse(lastContent.getJSONObject(3).has("cache_control"))
    }

    @Test
    fun thinkingStreamsThroughToolBoundariesAndCompletesBeforeConnectionCloses() {
        val firstDelta = CountDownLatch(1)
        val completed = CountDownLatch(1)
        val serverObservedCompletion = CountDownLatch(1)
        val completedBeforeClose = AtomicBoolean(false)
        val firstChunk = blockStart(0, JSONObject().put("type", "thinking").put("thinking", "开始分析，"))
        val remaining = buildString {
            append(blockDelta(0, JSONObject().put("type", "thinking_delta").put("thinking", "需要工具。")))
            append(blockDelta(0, JSONObject().put("type", "signature_delta").put("signature", "opaque-signature")))
            append(blockStop(0))
            append(blockStop(0))
            append(event("ping", JSONObject()))
            append(
                blockStart(
                    1,
                    JSONObject().put("type", "tool_use").put("id", "tool_1")
                        .put("name", "device_info").put("input", JSONObject()),
                ),
            )
            append(blockDelta(1, JSONObject().put("type", "input_json_delta").put("partial_json", "{}")))
            append(blockStop(1))
            append(blockStart(2, JSONObject().put("type", "thinking").put("thinking", "")))
            append(blockDelta(2, JSONObject().put("type", "thinking_delta").put("thinking", "继续分析。")))
            append(blockDelta(2, JSONObject().put("type", "signature_delta").put("signature", "opaque-signature-two")))
            append(blockStop(2))
            append(blockStart(3, JSONObject().put("type", "text").put("text", "最终答案")))
            append(blockStop(3))
            append(event("message_delta", JSONObject().put("delta", JSONObject().put("stop_reason", "tool_use"))))
            append(event("message_stop", JSONObject()))
        }

        withAnthropicServer(
            body = "",
            writeBody = { output ->
                output.write(firstChunk.toByteArray())
                output.flush()
                check(firstDelta.await(5, TimeUnit.SECONDS))
                output.write(remaining.toByteArray())
                output.flush()
                completedBeforeClose.set(completed.await(5, TimeUnit.SECONDS))
                serverObservedCompletion.countDown()
            },
        ) { baseUrl ->
            val events = mutableListOf<ProviderEvent>()
            val response = AnthropicMessagesProvider.complete(providerRequest(baseUrl), AgentRunController()) { event ->
                events += event
                if (event is ProviderEvent.BlockDelta && event.kind == AssistantBlockKind.THINKING) {
                    firstDelta.countDown()
                }
                if (event is ProviderEvent.Completed) completed.countDown()
            }

            assertTrue(serverObservedCompletion.await(5, TimeUnit.SECONDS))
            assertTrue(completedBeforeClose.get())
            assertEquals("开始分析，需要工具。继续分析。", response.assistantMessage.reasoningContent)
            assertEquals("最终答案", response.assistantMessage.textContent)
            val ends = events.filterIsInstance<ProviderEvent.BlockEnd>()
            assertEquals(listOf(0, 1, 2, 3), ends.map { it.index })
            assertEquals(listOf("开始分析，需要工具。", "{}", "继续分析。", "最终答案"), ends.map { it.content })
            assertEquals("tool_1", response.assistantMessage.toolCalls.single().id)
            assertEquals(
                listOf("开始分析，", "需要工具。", "继续分析。"),
                events.filterIsInstance<ProviderEvent.BlockDelta>()
                    .filter { it.kind == AssistantBlockKind.THINKING }.map { it.delta },
            )
        }
    }

    @Test
    fun signatureOnlyAndRedactedThinkingDoNotBecomeVisibleText() {
        val body = buildString {
            append(blockStart(0, JSONObject().put("type", "thinking").put("thinking", "")))
            append(blockDelta(0, JSONObject().put("type", "signature_delta").put("signature", "opaque-signature")))
            append(blockStop(0))
            append(blockStart(1, JSONObject().put("type", "redacted_thinking").put("data", "opaque-data")))
            append(blockStop(1))
            append(blockStart(2, JSONObject().put("type", "text").put("text", "答案")))
            append(blockStop(2))
            append(event("message_stop", JSONObject()))
        }
        withAnthropicServer(body) { baseUrl ->
            val events = mutableListOf<ProviderEvent>()
            val response = AnthropicMessagesProvider.complete(providerRequest(baseUrl), AgentRunController(), events::add)
            assertEquals("", response.assistantMessage.reasoningContent)
            assertEquals("答案", response.assistantMessage.textContent)
            assertTrue(events.filterIsInstance<ProviderEvent.BlockDelta>().none { it.kind == AssistantBlockKind.THINKING })
        }
    }

    @Test
    fun rejectsUnclosedThinkingBlockEvenWhenMessageStopArrives() {
        val body = blockStart(0, JSONObject().put("type", "thinking").put("thinking", "部分内容")) +
            event("message_stop", JSONObject())
        withAnthropicServer(body) { baseUrl ->
            val events = mutableListOf<ProviderEvent>()
            val failure = runCatching {
                AnthropicMessagesProvider.complete(providerRequest(baseUrl), AgentRunController(), events::add)
            }.exceptionOrNull()
            assertTrue(failure?.message.orEmpty().contains("内容块未正常结束"))
            assertFalse(events.any { it is ProviderEvent.Completed })
        }
    }

    @Test
    fun rejectsToolRoundWhoseThinkingBlockHasNoSignature() {
        val body = buildString {
            append(blockStart(0, JSONObject().put("type", "thinking").put("thinking", "需要调用工具")))
            append(blockStop(0))
            append(
                blockStart(
                    1,
                    JSONObject().put("type", "tool_use").put("id", "toolu_1")
                        .put("name", "device_info").put("input", JSONObject()),
                ),
            )
            append(blockStop(1))
            append(event("message_stop", JSONObject()))
        }
        withAnthropicServer(body) { baseUrl ->
            val failure = runCatching {
                AnthropicMessagesProvider.complete(providerRequest(baseUrl), AgentRunController())
            }.exceptionOrNull()
            assertTrue(failure?.message.orEmpty().contains("缺少思考签名"))
        }
    }

    @Test
    fun allowsAndReplaysUnsignedThinkingToolTurnForCompatibleEndpoints() {
        val body = buildString {
            append(blockStart(0, JSONObject().put("type", "thinking").put("thinking", "先读取设备信息")))
            append(blockStop(0))
            append(
                blockStart(
                    1,
                    JSONObject().put("type", "tool_use").put("id", "toolu_1")
                        .put("name", "device_info").put("input", JSONObject()),
                ),
            )
            append(blockStop(1))
            append(event("message_delta", JSONObject().put("delta", JSONObject().put("stop_reason", "tool_use"))))
            append(event("message_stop", JSONObject()))
        }
        lateinit var assistant: AgentMessage.Assistant
        withAnthropicServer(body) { baseUrl ->
            val base = providerRequest(baseUrl)
            assistant = AnthropicMessagesProvider.complete(
                base.copy(
                    config = base.config.copy(
                        providerSourceType = ProviderSourceTypes.MIMO,
                        model = "mimo-v2.6-pro",
                    ),
                ),
                AgentRunController(),
            ).assistantMessage
        }
        assertEquals("先读取设备信息", assistant.reasoningContent)
        assertEquals("toolu_1", assistant.toolCalls.single().id)

        val followUp = AnthropicMessagesProvider.buildRequestJson(
            config = providerRequest("https://api.xiaomimimo.com/anthropic").config.copy(
                providerSourceType = ProviderSourceTypes.MIMO,
                model = "mimo-v2.6-pro",
            ),
            messages = listOf(
                AgentMessage.userText("查看设备"),
                assistant,
                AgentMessage.ToolResult(toolCallId = "toolu_1", content = "ok"),
            ),
        )
        val assistantBlocks = followUp.getJSONArray("messages").getJSONObject(1).getJSONArray("content")
        assertEquals("thinking", assistantBlocks.getJSONObject(0).getString("type"))
        assertEquals("先读取设备信息", assistantBlocks.getJSONObject(0).getString("thinking"))
        assertFalse(assistantBlocks.getJSONObject(0).has("signature"))
    }

    @Test
    fun thinkingStreamErrorsAndEarlyEofDoNotReportCompletion() {
        val prefix = blockStart(0, JSONObject().put("type", "thinking").put("thinking", "部分思考"))
        val endings = listOf(
            "" to "未正常结束",
            event("error", JSONObject().put("error", JSONObject().put("type", "overloaded_error"))) to "返回错误",
        )
        endings.forEach { (ending, expectedError) ->
            withAnthropicServer(prefix + ending) { baseUrl ->
                val events = mutableListOf<ProviderEvent>()
                val failure = runCatching {
                    AnthropicMessagesProvider.complete(providerRequest(baseUrl), AgentRunController(), events::add)
                }.exceptionOrNull()
                assertTrue(failure?.message.orEmpty().contains(expectedError))
                assertEquals("部分思考", events.filterIsInstance<ProviderEvent.BlockDelta>().single().delta)
                assertFalse(events.any { it is ProviderEvent.Completed })
            }
        }
    }

    @Test
    fun completeParsesTextAndToolUseStream() {
        val body = buildString {
            append(
                event(
                    "content_block_start",
                    JSONObject()
                        .put("type", "content_block_start")
                        .put("index", 0)
                        .put("content_block", JSONObject().put("type", "text")),
                ),
            )
            append(
                event(
                    "content_block_delta",
                    JSONObject()
                        .put("type", "content_block_delta")
                        .put("index", 0)
                        .put("delta", JSONObject().put("type", "text_delta").put("text", "Hello")),
                ),
            )
            append(
                event(
                    "content_block_stop",
                    JSONObject().put("type", "content_block_stop").put("index", 0),
                ),
            )
            append(
                event(
                    "content_block_start",
                    JSONObject()
                        .put("type", "content_block_start")
                        .put("index", 1)
                        .put(
                            "content_block",
                            JSONObject()
                                .put("type", "tool_use")
                                .put("id", "toolu_1")
                                .put("name", "observe_screen")
                                .put("input", JSONObject()),
                        ),
                ),
            )
            append(
                event(
                    "content_block_delta",
                    JSONObject()
                        .put("type", "content_block_delta")
                        .put("index", 1)
                        .put(
                            "delta",
                            JSONObject()
                                .put("type", "input_json_delta")
                                .put("partial_json", "{\"include_screenshot\":true}"),
                        ),
                ),
            )
            append(
                event(
                    "content_block_stop",
                    JSONObject().put("type", "content_block_stop").put("index", 1),
                ),
            )
            append(
                event(
                    "message_delta",
                    JSONObject()
                        .put("type", "message_delta")
                        .put("delta", JSONObject().put("stop_reason", "tool_use"))
                        .put("usage", JSONObject().put("input_tokens", 4).put("output_tokens", 2)),
                ),
            )
            append(event("message_stop", JSONObject().put("type", "message_stop")))
        }

        val requestBody = AtomicReference<String>()
        withAnthropicServer(body, onRequest = requestBody::set) { baseUrl ->
            val events = mutableListOf<ProviderEvent>()
            val response = AnthropicMessagesProvider.complete(
                request = ProviderRequest(
                    config = AgentModelClient.ModelConfig(
                        providerType = ProviderTypes.ANTHROPIC,
                        baseUrl = baseUrl,
                        apiKey = "key",
                        model = "claude-sonnet-5",
                        systemPrompt = "system",
                    ),
                    messages = listOf(AgentMessage.userText("hi")),
                    tools = listOf(
                        AgentToolDefinition.of(
                            name = "observe_screen",
                            description = "observe",
                            parameters = JSONObject().put("type", "object"),
                        ),
                    ),
                ),
                runController = AgentRunController(),
                onEvent = events::add,
            )

            assertEquals("Hello", response.assistantMessage.textContent)
            val toolCall = response.assistantMessage.toolCalls.single()
            assertEquals("toolu_1", toolCall.id)
            assertEquals("observe_screen", toolCall.name)
            assertEquals("{\"include_screenshot\":true}", toolCall.argumentsJson)
            assertTrue(requestBody.get().contains("\"tools\""))
            assertEquals(
                "Hello",
                events.filterIsInstance<ProviderEvent.BlockDelta>()
                    .filter { it.kind == AssistantBlockKind.TEXT }
                    .joinToString("") { it.delta },
            )
            assertEquals(
                listOf(
                    "start:TEXT:0",
                    "delta:TEXT:0:Hello",
                    "end:TEXT:0",
                    "start:TOOL_CALL:1",
                    "delta:TOOL_CALL:1:{\"include_screenshot\":true}",
                    "end:TOOL_CALL:1",
                ),
                events.mapNotNull { event ->
                    when (event) {
                        is ProviderEvent.BlockStart -> "start:${event.kind}:${event.index}"
                        is ProviderEvent.BlockDelta -> "delta:${event.kind}:${event.index}:${event.delta}"
                        is ProviderEvent.BlockEnd -> "end:${event.kind}:${event.index}"
                        else -> null
                    }
                },
            )
            assertEquals(1, events.filterIsInstance<ProviderEvent.Usage>().size)
        }
    }

    @Test
    fun completeBuildsAdaptiveThinkingRequestWhenEnabled() {
        val body = event("message_stop", JSONObject().put("type", "message_stop"))

        val requestBody = AtomicReference<String>()
        withAnthropicServer(body, onRequest = requestBody::set) { baseUrl ->
            AnthropicMessagesProvider.complete(
                request = ProviderRequest(
                    config = AgentModelClient.ModelConfig(
                        providerType = ProviderTypes.ANTHROPIC,
                        providerSourceType = "anthropic",
                        baseUrl = baseUrl,
                        apiKey = "key",
                        model = "claude-sonnet-5",
                        systemPrompt = "system",
                        thinkingEnabled = true,
                        reasoningEffort = ReasoningEffort.MEDIUM,
                    ),
                    messages = listOf(AgentMessage.userText("hi")),
                    tools = emptyList(),
                ),
                runController = AgentRunController(),
            )

            val request = JSONObject(requestBody.get())
            assertEquals("adaptive", request.getJSONObject("thinking").getString("type"))
            assertEquals("medium", request.getJSONObject("output_config").getString("effort"))
            assertEquals(16_384, request.getInt("max_tokens"))
        }
    }

    @Test
    fun clampsMaxTokensToRemainingContextAndHonorsFireworksCacheAndTemperatureRules() {
        val longPrompt = "上下文".repeat(6_000)
        val clamped = AnthropicMessagesProvider.buildRequestJson(
            config = AgentModelClient.ModelConfig(
                providerType = ProviderTypes.ANTHROPIC,
                baseUrl = "https://api.anthropic.com",
                apiKey = "key",
                model = "claude-sonnet-5",
                contextWindow = 10_000,
                maxOutputTokens = 32_768,
                systemPrompt = "system",
            ),
            messages = listOf(AgentMessage.userText(longPrompt)),
        )
        assertTrue(clamped.getInt("max_tokens") < 5_000)
        assertTrue(clamped.getInt("max_tokens") >= 1_024)

        val explicitOverride = AnthropicMessagesProvider.buildRequestJson(
            config = AgentModelClient.ModelConfig(
                providerType = ProviderTypes.ANTHROPIC,
                baseUrl = "https://api.anthropic.com",
                apiKey = "key",
                model = "claude-sonnet-5",
                contextWindow = 10_000,
                maxOutputTokens = 32_768,
                customBody = listOf(CustomBody("max_tokens", JsonPrimitive(8_192))),
                systemPrompt = "system",
            ),
            messages = listOf(AgentMessage.userText(longPrompt)),
        )
        assertEquals(8_192, explicitOverride.getInt("max_tokens"))

        val fireworks = AnthropicMessagesProvider.buildRequestJson(
            config = AgentModelClient.ModelConfig(
                providerType = ProviderTypes.ANTHROPIC,
                baseUrl = "https://api.fireworks.ai/inference",
                apiKey = "key",
                model = "accounts/fireworks/models/deepseek-v4",
                supportsTemperature = false,
                customBody = listOf(CustomBody("temperature", JsonPrimitive(0.6))),
                systemPrompt = "system",
            ),
            messages = listOf(AgentMessage.system("system"), AgentMessage.userText("hi")),
            tools = listOf(
                AgentToolDefinition.of(
                    name = "observe_screen",
                    description = "observe",
                    parameters = JSONObject().put("type", "object"),
                ),
            ),
        )
        assertFalse(fireworks.has("temperature"))
        val tool = fireworks.getJSONArray("tools").getJSONObject(0)
        assertFalse(tool.has("cache_control"))
        assertTrue(fireworks.getJSONArray("system").getJSONObject(0).has("cache_control"))
    }

    @Test
    fun customBodyCannotOverrideCoreProtocolFieldsOnChatRequests() {
        val built = AnthropicMessagesProvider.buildRequestJson(
            config = AgentModelClient.ModelConfig(
                providerType = ProviderTypes.ANTHROPIC,
                providerSourceType = ProviderSourceTypes.ANTHROPIC,
                baseUrl = "https://api.anthropic.com",
                apiKey = "test-key",
                model = "claude-sonnet-5",
                systemPrompt = "系统提示",
                customBody = listOf(
                    CustomBody("model", JsonPrimitive("hijacked")),
                    CustomBody("stream", JsonPrimitive(false)),
                    CustomBody("messages", JsonPrimitive("broken")),
                    CustomBody("system", JsonPrimitive("broken")),
                    CustomBody("tools", JsonPrimitive("broken")),
                    CustomBody("temperature", JsonPrimitive(0.5)),
                    CustomBody("top_p", JsonPrimitive(0.9)),
                ),
            ),
            messages = listOf(AgentMessage.system("系统提示"), AgentMessage.userText("你好")),
            tools = listOf(
                AgentToolDefinition.of(
                    name = "lookup",
                    description = "查询",
                    parameters = JSONObject().put("type", "object"),
                ),
            ),
        )

        assertEquals("claude-sonnet-5", built.getString("model"))
        assertTrue(built.getBoolean("stream"))
        assertEquals(1, built.getJSONArray("messages").length())
        assertEquals(1, built.getJSONArray("system").length())
        assertEquals(1, built.getJSONArray("tools").length())
        assertEquals(0.5, built.getDouble("temperature"), 0.0001)
        assertEquals(0.9, built.getDouble("top_p"), 0.0001)
    }

    @Test
    fun compactionCacheBreakpointLandsOnHistoryPrefixInsteadOfEphemeralCompactionPrompt() {
        val body = AnthropicMessagesProvider.buildRequestJson(
            config = AgentModelClient.ModelConfig(
                providerType = ProviderTypes.ANTHROPIC,
                providerSourceType = ProviderSourceTypes.ANTHROPIC,
                baseUrl = "https://api.anthropic.com",
                apiKey = "test-key",
                model = "claude-sonnet-5",
                systemPrompt = "系统提示",
            ),
            messages = listOf(
                AgentMessage.system("系统提示"),
                AgentMessage.userText("第一轮问题"),
                AgentMessage.assistant(content = "第一轮回答"),
                AgentMessage.userText("请生成摘要", origin = AgentUserTurnOrigin.COMPACTION_PROMPT),
            ),
            tools = listOf(
                AgentToolDefinition.of(
                    name = "lookup",
                    description = "查询",
                    parameters = JSONObject().put("type", "object"),
                ),
            ),
            purpose = ProviderRequestPurpose.COMPACTION,
        )

        val sentMessages = body.getJSONArray("messages")
        assertEquals(3, sentMessages.length())
        val assistantTurnBlock = sentMessages.getJSONObject(1).getJSONArray("content").getJSONObject(0)
        val compactionPromptBlock = sentMessages.getJSONObject(2).getJSONArray("content").getJSONObject(0)
        assertTrue(assistantTurnBlock.has("cache_control"))
        assertFalse(compactionPromptBlock.has("cache_control"))
    }

    private fun signedToolAssistant(
        id: String,
        signature: String,
        text: String = "",
    ): AgentMessage.Assistant = AgentMessage.Assistant(
        blocks = buildList {
            add(AgentAssistantBlock.Thinking(thinking = "", signature = signature))
            if (text.isNotEmpty()) add(AgentAssistantBlock.Text(text = text))
            add(AgentAssistantBlock.ToolCall(id = id, name = "device_info", argumentsJson = "{}"))
        },
        stopReason = AssistantStopReason.TOOL_USE,
        rawStopReason = "tool_use",
        replayState = ProviderReplayState.AnthropicSignedTurn(),
    )

    private fun providerRequest(baseUrl: String) = ProviderRequest(
        config = AgentModelClient.ModelConfig(
            providerType = ProviderTypes.ANTHROPIC,
            baseUrl = baseUrl,
            apiKey = "test-key",
            model = "test-model",
            systemPrompt = "",
        ),
        messages = listOf(AgentMessage.userText("测试推理")),
        tools = emptyList(),
    )

    private fun blockStart(index: Int, content: JSONObject) =
        event("content_block_start", JSONObject().put("index", index).put("content_block", content))

    private fun blockDelta(index: Int, delta: JSONObject) =
        event("content_block_delta", JSONObject().put("index", index).put("delta", delta))

    private fun blockStop(index: Int) = event("content_block_stop", JSONObject().put("index", index))

    private fun event(name: String, data: JSONObject): String =
        "event: $name\ndata: ${JSONObject(data.toString()).put("type", name)}\n\n"

    private fun withAnthropicServer(
        body: String,
        onRequest: (String) -> Unit = {},
        writeBody: ((OutputStream) -> Unit)? = null,
        block: (String) -> Unit,
    ) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val executor = Executors.newSingleThreadExecutor()
        server.executor = executor
        server.createContext("/v1/messages") { exchange ->
            onRequest(exchange.requestBody.use { it.readBytes().toString(Charsets.UTF_8) })
            val bytes = body.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, if (writeBody == null) bytes.size.toLong() else 0)
            exchange.responseBody.use { output ->
                if (writeBody == null) output.write(bytes) else writeBody(output)
            }
        }
        server.start()
        try {
            block("http://127.0.0.1:${server.address.port}")
        } finally {
            server.stop(0)
            executor.shutdownNow()
        }
    }
}
