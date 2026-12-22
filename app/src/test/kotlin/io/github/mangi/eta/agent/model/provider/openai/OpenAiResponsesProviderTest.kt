package io.github.mangi.eta.agent.model.provider.openai

import com.sun.net.httpserver.HttpServer
import io.github.mangi.eta.agent.model.AgentMessage
import io.github.mangi.eta.agent.model.AgentToolDefinition
import io.github.mangi.eta.agent.model.ProviderReplayState
import io.github.mangi.eta.agent.model.catalog.AgentWebToolCatalog
import io.github.mangi.eta.agent.model.format.CitationFormatter
import io.github.mangi.eta.agent.model.format.CitationSource
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AssistantBlockKind
import io.github.mangi.eta.agent.model.provider.ProviderEvent
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.data.model.CustomBody
import io.github.mangi.eta.data.model.ModelReasoningCapabilities
import io.github.mangi.eta.data.model.OpenAiEndpointMode
import io.github.mangi.eta.data.model.ProviderAuthModes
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenAiResponsesProviderTest {
    @Test
    fun hostedSearchDeclarationExcludesSameNamedFunctionAndPreservesOtherTools() {
        val functions = JSONArray().also { AgentWebToolCatalog.appendTo(it) }
        for (enabled in listOf(false, true)) {
            val request = OpenAiResponsesProvider.buildRequestJson(
                config("https://example.com/v1").copy(hostedWebSearchEnabled = enabled),
                emptyList(),
                AgentToolDefinition.fromJsonArray(functions),
            )
            val tools = request.getJSONArray("tools")
            val all = (0 until tools.length()).map { tools.getJSONObject(it) }
            assertEquals(if (enabled) 1 else 0, all.count { it.optString("type") == "web_search" })
            assertEquals(if (enabled) 0 else 1, all.count { it.optString("type") == "function" && it.optString("name") == "web_search" })
            assertEquals(1, all.count { it.optString("name") == "fetch_url" })
        }
        assertEquals("原始目录不得被 Provider 投影修改", 2, functions.length())
    }

    @Test
    fun nativeReasoningDeltasArriveBeforeDoneAndTypedFinalContentIsNotDuplicated() {
        val firstDeltaDelivered = CountDownLatch(1)
        val completed = CountDownLatch(1)
        val serverObservedCompletion = CountDownLatch(1)
        val completedBeforeClose = AtomicBoolean(false)
        val reasoningText = "先分析输入，再整理答案。"
        val nativeItem = JSONObject()
            .put("id", "rs_native")
            .put("type", "reasoning")
            .put("summary", JSONArray())
            .put(
                "content",
                JSONArray().put(JSONObject().put("type", "reasoning_text").put("text", reasoningText)),
            )
        fun reasoningEvent(type: String, key: String, text: String) = event(
            type,
            JSONObject().put("item_id", "rs_native")
                .put("output_index", 0).put("content_index", 0).put(key, text),
        )
        val firstChunk = reasoningEvent("response.reasoning_text.delta", "delta", "先分析输入，")
        val remainingChunks = buildString {
            append(reasoningEvent("response.reasoning_text.delta", "delta", "再整理答案。"))
            append(reasoningEvent("response.reasoning_text.done", "text", reasoningText))
            append(event("response.output_item.done", JSONObject().put("output_index", 0).put("item", nativeItem)))
            append(responseTextEvent("response.output_text.delta", "msg_1", 1, "delta", "答案"))
            append(
                event(
                    "response.completed",
                    JSONObject().put(
                        "response",
                        JSONObject().put("status", "completed")
                            .put("output", JSONArray().put(nativeItem).put(messageItem("msg_1", "答案"))),
                    ),
                ),
            )
        }

        withSseServer(
            body = "",
            writeBody = { output ->
                output.write(firstChunk.toByteArray(Charsets.UTF_8))
                output.flush()
                // 服务端只有确认首个增量已经交付，才发送 done 和终态，排除读到 EOF 才输出。
                check(firstDeltaDelivered.await(5, TimeUnit.SECONDS))
                output.write(remainingChunks.toByteArray(Charsets.UTF_8))
                output.flush()
                completedBeforeClose.set(completed.await(5, TimeUnit.SECONDS))
                serverObservedCompletion.countDown()
            },
        ) { baseUrl ->
            val events = mutableListOf<ProviderEvent>()
            val result = OpenAiResponsesProvider.complete(
                ProviderRequest(
                    config(baseUrl),
                    listOf(AgentMessage.userText("测试推理")),
                ),
                AgentRunController(),
            ) { event ->
                events += event
                if (event is ProviderEvent.BlockDelta && event.kind == AssistantBlockKind.THINKING) {
                    firstDeltaDelivered.countDown()
                }
                if (event is ProviderEvent.Completed) completed.countDown()
            }

            assertTrue(serverObservedCompletion.await(5, TimeUnit.SECONDS))
            assertTrue(completedBeforeClose.get())
            assertEquals(
                listOf("先分析输入，", "再整理答案。"),
                events.filterIsInstance<ProviderEvent.BlockDelta>()
                    .filter { it.kind == AssistantBlockKind.THINKING }.map { it.delta },
            )
            val end = events.filterIsInstance<ProviderEvent.BlockEnd>()
                .filter { it.kind == AssistantBlockKind.THINKING }.single()
            assertEquals(reasoningText, end.content)
            assertFalse(end.replaceContent)
            assertEquals(reasoningText, result.assistantMessage.reasoningContent)
            assertEquals("答案", result.assistantMessage.textContent)
            val replay = result.assistantMessage.replayState as? ProviderReplayState.OpenAiResponses
            assertEquals(nativeItem.toString(), replay?.outputItemsJson?.firstOrNull())
        }
    }

    @Test
    fun typedReasoningPartsKeepTheirIdentityAndOverrideLegacyAlias() {
        val item = JSONObject().put("id", "rs_parts").put("type", "reasoning")
            .put("reasoning_text", "旧字段不应重复追加")
            .put(
                "content",
                JSONArray()
                    .put(JSONObject().put("type", "reasoning_text").put("text", "第一段"))
                    .put(JSONObject().put("type", "reasoning_text").put("text", "第二段补全")),
            )
        val body = buildString {
            append(
                event(
                    "response.reasoning_text.delta",
                    JSONObject().put("item_id", "rs_parts").put("output_index", 0)
                        .put("content_index", 1).put("delta", "第二段"),
                ),
            )
            append(
                event(
                    "response.completed",
                    JSONObject().put(
                        "response",
                        JSONObject().put("status", "completed").put("output", JSONArray().put(item)),
                    ),
                ),
            )
        }

        withSseServer(body) { baseUrl ->
            val events = mutableListOf<ProviderEvent>()
            val result = OpenAiResponsesProvider.complete(
                ProviderRequest(
                    config(baseUrl),
                    listOf(AgentMessage.userText("测试推理")),
                ),
                AgentRunController(),
                events::add,
            )

            assertEquals("第一段\n第二段补全", result.assistantMessage.reasoningContent)
            val corrections = events.filterIsInstance<ProviderEvent.BlockEnd>().filter { it.replaceContent }
            assertEquals(1, corrections.size)
            assertEquals(0, corrections.single().index)
            assertEquals("第二段补全", corrections.single().content)
        }
    }

    @Test
    fun requestUsesTypedInputProtectedFieldsAndOptionalHostedSearch() {
        val assistant = AgentMessage.assistant(
            content = "先检查",
            replayState = ProviderReplayState.OpenAiResponses(
                outputItemsJson = listOf(
                    JSONObject()
                        .put("id", "rs_1")
                        .put("type", "reasoning")
                        .put("encrypted_content", "opaque")
                        .toString(),
                ),
            ),
        )
        val messages = listOf(
            AgentMessage.user(
                text = "看图",
                images = listOf(AgentModelClient.ModelImage("data:image/png;base64,AA==", "image/png", 1)),
            ),
            assistant,
            AgentMessage.ToolResult(toolCallId = "call_1", content = "{\"ok\":true}"),
        )
        val tools = listOf(
            AgentToolDefinition.of(
                name = "device_info",
                description = "读取设备",
                parameters = JSONObject().put("type", "object"),
            ),
        )

        val longSessionId = "session-" + "a".repeat(80)
        val screenshot = AgentModelClient.ModelImage("data:image/png;base64,BB==", "image/png", 2)
        val request = OpenAiResponsesProvider.buildRequestJson(
            config = config("https://example.com/v1").copy(
                hostedWebSearchEnabled = true,
                reasoningCapabilities = ModelReasoningCapabilities(
                    supportedEfforts = listOf(ReasoningEffort.HIGH),
                    canDisable = true,
                ),
                reasoningEffort = ReasoningEffort.HIGH,
                extraBodyJson = """{"model":"wrong","store":true,"metadata":{"source":"eta"}}""",
                customBody = listOf(CustomBody("stream", JsonPrimitive(false))),
            ),
            messages = messages,
            tools = tools,
            sessionId = longSessionId,
            toolResultImages = mapOf("call_1" to listOf(screenshot)),
        )

        assertEquals("test-model", request.getString("model"))
        assertEquals("系统提示", request.getString("instructions"))
        assertTrue(request.getBoolean("stream"))
        assertFalse(request.getBoolean("store"))
        assertFalse(request.has("previous_response_id"))
        assertEquals("eta", request.getJSONObject("metadata").getString("source"))
        assertEquals("high", request.getJSONObject("reasoning").getString("effort"))
        assertEquals("auto", request.getJSONObject("reasoning").getString("summary"))
        assertEquals("reasoning.encrypted_content", request.getJSONArray("include").getString(0))
        assertEquals(64, request.getString("prompt_cache_key").length)
        assertEquals(longSessionId.take(64), request.getString("prompt_cache_key"))
        assertEquals(
            "input_image",
            request.getJSONArray("input").getJSONObject(0)
                .getJSONArray("content").getJSONObject(1).getString("type"),
        )
        assertEquals("reasoning", request.getJSONArray("input").getJSONObject(1).getString("type"))
        val fnOutput = request.getJSONArray("input").getJSONObject(2)
        assertEquals("function_call_output", fnOutput.getString("type"))
        assertEquals("input_image", fnOutput.getJSONArray("output").getJSONObject(1).getString("type"))
        assertFalse(request.getJSONArray("tools").getJSONObject(0).getBoolean("strict"))
        assertEquals("web_search", request.getJSONArray("tools").getJSONObject(1).getString("type"))

        val codexRequest = OpenAiResponsesProvider.buildRequestJson(
            config = config("https://chatgpt.com/backend-api/codex").copy(authMode = ProviderAuthModes.OPENAI_CHATGPT),
            messages = listOf(AgentMessage.userText("hi")),
            tools = emptyList(),
            sessionId = "conv-123",
        )
        assertFalse(codexRequest.has("prompt_cache_key"))
    }

    @Test
    fun requestUsesMergedInstructionsAndTypedDurableHistoryMessages() {
        val messages = listOf(
            AgentMessage.system("基础约束"),
            AgentMessage.userText("旧问题"),
            AgentMessage.system("压缩上下文"),
            AgentMessage.assistant(content = "旧回答"),
            AgentMessage.userText("当前问题"),
        )

        val request = OpenAiResponsesProvider.buildRequestJson(
            config = config("https://example.com/v1"),
            messages = messages,
        )

        assertEquals("基础约束\n\n压缩上下文", request.getString("instructions"))
        val input = request.getJSONArray("input")
        assertEquals(listOf("user", "assistant", "user"), input.roles())
        assertEquals(listOf("message", "message", "message"), input.types())
        assertEquals("旧回答", input.getJSONObject(1).getString("content"))
    }

    @Test
    fun completeUsesTerminalOutputAsAuthorityAndEmitsSemanticEvents() {
        val terminalOutput = JSONArray()
            .put(
                JSONObject()
                    .put("id", "rs_1")
                    .put("type", "reasoning")
                    .put("encrypted_content", "opaque")
                    .put("summary", JSONArray().put(JSONObject().put("type", "summary_text").put("text", "完整摘要"))),
            )
            .put(JSONObject().put("id", "ws_1").put("type", "web_search_call").put("status", "completed"))
            .put(
                JSONObject()
                    .put("id", "msg_1")
                    .put("type", "message")
                    .put(
                        "content",
                        JSONArray().put(
                            JSONObject()
                                .put("type", "output_text")
                                .put("text", "你好世界")
                                .put(
                                    "annotations",
                                    JSONArray().put(
                                        JSONObject()
                                            .put("type", "url_citation")
                                            .put("start_index", 2)
                                            .put("end_index", 4)
                                            .put("url", "https://example.com/source")
                                            .put("title", "来源"),
                                    ),
                                ),
                        ),
                    ),
            )
            .put(
                JSONObject()
                    .put("id", "fc_1")
                    .put("type", "function_call")
                    .put("call_id", "call_1")
                    .put("name", "device_info")
                    .put("arguments", "{\"detail\":true}"),
            )
        val response = JSONObject()
            .put("status", "completed")
            .put("output", terminalOutput)
            .put(
                "usage",
                JSONObject()
                    .put("input_tokens", 10)
                    .put("output_tokens", 8)
                    .put("total_tokens", 18)
                    .put(
                        "input_tokens_details",
                        JSONObject().put("cached_tokens", 3).put("cache_write_tokens", 4),
                    )
                    .put("output_tokens_details", JSONObject().put("reasoning_tokens", 5)),
            )
        val body = buildString {
            append(event("response.reasoning_summary_text.delta", JSONObject().put("delta", "完整")))
            append(
                event(
                    "response.output_item.added",
                    JSONObject().put("item", JSONObject().put("id", "ws_1").put("type", "web_search_call")),
                ),
            )
            append(
                event(
                    "response.output_item.done",
                    JSONObject().put(
                        "item",
                        JSONObject().put("id", "ws_1").put("type", "web_search_call").put("status", "completed"),
                    ),
                ),
            )
            append(event("response.output_text.delta", JSONObject().put("delta", "你好")))
            append(event("response.completed", JSONObject().put("response", response)))
        }
        val requestBody = AtomicReference<String>()

        withSseServer(body, onRequest = requestBody::set) { baseUrl ->
            val events = mutableListOf<ProviderEvent>()
            val result = OpenAiResponsesProvider.complete(
                request = ProviderRequest(
                    config = config(baseUrl),
                    messages = listOf(AgentMessage.userText("你好")),
                ),
                runController = AgentRunController(),
                onEvent = events::add,
            )

            assertTrue(requestBody.get().contains("\"store\":false"))
            assertEquals("完整摘要", result.assistantMessage.reasoningContent)
            assertFalse(result.assistantMessage.textContent.contains("[[1]]"))
            val textSources = events.filterIsInstance<ProviderEvent.BlockEnd>()
                .filter { it.kind == AssistantBlockKind.TEXT }
                .flatMap { it.sources }
            assertEquals(1, textSources.size)
            assertEquals("https://example.com/source", textSources.single().url)
            assertEquals("call_1", result.assistantMessage.toolCalls.single().id)
            assertNotNull(result.assistantMessage.replayState as? ProviderReplayState.OpenAiResponses)
            assertEquals(1, events.filterIsInstance<ProviderEvent.HostedToolStarted>().size)
            assertEquals(1, events.filterIsInstance<ProviderEvent.HostedToolFinished>().size)
            val usage = events.filterIsInstance<ProviderEvent.Usage>().single().usage
            assertEquals(18, usage.contextTokens)
            assertEquals(3, usage.cachedTokens)
            assertEquals(4, usage.cacheWriteTokens)
            assertEquals(5, usage.reasoningTokens)
        }
    }

    @Test
    fun completeUsesStreamedTextWhenCompletedOutputIsEmpty() {
        val body = buildString {
            append(event("response.reasoning_summary_text.delta", JSONObject().put("delta", "简要分析")))
            append(event("response.output_text.delta", JSONObject().put("delta", "你好")))
            append(event("response.output_text.delta", JSONObject().put("delta", "世界")))
            append(
                event(
                    "response.completed",
                    JSONObject().put("response", JSONObject().put("status", "completed")),
                ),
            )
        }

        withSseServer(body) { baseUrl ->
            val result = OpenAiResponsesProvider.complete(
                ProviderRequest(
                    config(baseUrl),
                    listOf(AgentMessage.userText("你好")),
                ),
                AgentRunController(),
            )

            assertEquals("你好世界", result.assistantMessage.textContent)
            assertEquals("简要分析", result.assistantMessage.reasoningContent)
            assertEquals("stop", result.assistantMessage.rawStopReason)
            assertNull(result.assistantMessage.replayState)
        }
    }

    @Test
    fun completePreservesInterleavedResponseItemOrderAndBlockIdentity() {
        val terminalOutput = JSONArray()
            .put(reasoningItem("rs_1", "先判断"))
            .put(messageItem("msg_1", "我先查一下。"))
            .put(JSONObject().put("id", "ws_1").put("type", "web_search_call").put("status", "completed"))
            .put(reasoningItem("rs_2", "整理结果"))
            .put(messageItem("msg_2", "这是最终答案。"))
        val body = buildString {
            append(responseTextEvent("response.reasoning_summary_text.delta", "rs_1", 0, "delta", "先判断"))
            append(responseTextEvent("response.reasoning_summary_text.done", "rs_1", 0, "text", "先判断"))
            append(responseTextEvent("response.output_text.delta", "msg_1", 1, "delta", "我先查一下。"))
            append(responseTextEvent("response.output_text.done", "msg_1", 1, "text", "我先查一下。"))
            append(
                event(
                    "response.output_item.added",
                    JSONObject()
                        .put("output_index", 2)
                        .put("item", JSONObject().put("id", "ws_1").put("type", "web_search_call")),
                ),
            )
            append(
                event(
                    "response.output_item.done",
                    JSONObject()
                        .put("output_index", 2)
                        .put(
                            "item",
                            JSONObject()
                                .put("id", "ws_1")
                                .put("type", "web_search_call")
                                .put("status", "completed"),
                        ),
                ),
            )
            append(responseTextEvent("response.reasoning_summary_text.delta", "rs_2", 3, "delta", "整理结果"))
            append(responseTextEvent("response.reasoning_summary_text.done", "rs_2", 3, "text", "整理结果"))
            append(responseTextEvent("response.output_text.delta", "msg_2", 4, "delta", "这是最终答案。"))
            append(responseTextEvent("response.output_text.done", "msg_2", 4, "text", "这是最终答案。"))
            append(
                event(
                    "response.completed",
                    JSONObject().put(
                        "response",
                        JSONObject().put("status", "completed").put("output", terminalOutput),
                    ),
                ),
            )
        }

        withSseServer(body) { baseUrl ->
            val events = mutableListOf<ProviderEvent>()
            val result = OpenAiResponsesProvider.complete(
                ProviderRequest(
                    config(baseUrl),
                    listOf(AgentMessage.userText("搜索")),
                ),
                AgentRunController(),
                events::add,
            )

            assertEquals("我先查一下。这是最终答案。", result.assistantMessage.textContent)
            assertEquals(
                listOf(
                    "start:THINKING:0",
                    "delta:THINKING:0:先判断",
                    "end:THINKING:0",
                    "start:TEXT:1",
                    "delta:TEXT:1:我先查一下。",
                    "end:TEXT:1",
                    "hosted-start:ws_1",
                    "hosted-end:ws_1",
                    "start:THINKING:2",
                    "delta:THINKING:2:整理结果",
                    "end:THINKING:2",
                    "start:TEXT:3",
                    "delta:TEXT:3:这是最终答案。",
                    "end:TEXT:3",
                ),
                events.mapNotNull(::timelineLabel),
            )
        }
    }

    @Test
    fun completeUsesStreamedToolCallWhenCompletedOutputIsEmpty() {
        val body = buildString {
            append(
                event(
                    "response.output_item.added",
                    JSONObject()
                        .put("output_index", 0)
                        .put(
                            "item",
                            JSONObject()
                                .put("id", "fc_1")
                                .put("type", "function_call")
                                .put("call_id", "call_1")
                                .put("name", "device_info"),
                        ),
                ),
            )
            append(
                event(
                    "response.function_call_arguments.delta",
                    JSONObject().put("item_id", "fc_1").put("delta", "{\"detail\":true}"),
                ),
            )
            append(
                event(
                    "response.completed",
                    JSONObject().put(
                        "response",
                        JSONObject().put("status", "completed").put("output", JSONArray()),
                    ),
                ),
            )
        }

        withSseServer(body) { baseUrl ->
            val result = OpenAiResponsesProvider.complete(
                ProviderRequest(
                    config(baseUrl),
                    listOf(AgentMessage.userText("读取设备")),
                ),
                AgentRunController(),
            )

            val call = result.assistantMessage.toolCalls.single()
            assertEquals("call_1", call.id)
            assertEquals("device_info", call.name)
            assertEquals("{\"detail\":true}", call.argumentsJson)
            assertEquals("tool_calls", result.assistantMessage.rawStopReason)
            assertNull(result.assistantMessage.replayState)
        }
    }

    @Test
    fun completeRejectsEofWithoutTerminalEvent() {
        withSseServer(event("response.output_text.delta", JSONObject().put("delta", "partial"))) { baseUrl ->
            val thrown = runCatching {
                OpenAiResponsesProvider.complete(
                    ProviderRequest(
                        config(baseUrl),
                        listOf(AgentMessage.userText("hi")),
                    ),
                    AgentRunController(),
                )
            }.exceptionOrNull()
            assertTrue(thrown?.message.orEmpty().contains("缺少合法终止事件"))
        }
    }

    @Test
    fun citationsExtractDeduplicatedHttpSourcesInOrder() {
        val sources = CitationFormatter.normalize(
            listOf(
                CitationSource("https://example.com/a", ""),
                CitationSource("https://example.com/a", "A 标题"),
                CitationSource("https://example.com/b", "B 标题"),
                CitationSource("file:///etc/passwd", "非法协议"),
            ),
        )
        assertEquals(2, sources.size)
        assertEquals("https://example.com/a", sources[0].url)
        assertEquals("A 标题", sources[0].title)
        assertEquals("https://example.com/b", sources[1].url)
        assertEquals("B 标题", sources[1].title)
    }

    private fun config(baseUrl: String) = AgentModelClient.ModelConfig(
        providerSourceType = "custom",
        baseUrl = baseUrl,
        apiKey = "test-key",
        model = "test-model",
        systemPrompt = "系统提示",
        openAiEndpointMode = OpenAiEndpointMode.RESPONSES,
    )

    @Test
    fun reconcilesCompletedReasoningByProtocolSlotWhenGatewayRewritesItemId() {
        val reasoningText = "先分析用户意图，再决定调用工具。"
        val terminalOutput = JSONArray()
            .put(reasoningItem("item_d355a956", reasoningText))
            .put(
                JSONObject()
                    .put("id", "fc_1")
                    .put("type", "function_call")
                    .put("call_id", "call_1")
                    .put("name", "device_info")
                    .put("arguments", "{}"),
            )
        val body = buildString {
            append(
                event(
                    "response.output_item.added",
                    JSONObject()
                        .put("output_index", 0)
                        .put("item", JSONObject().put("id", "item_492d2568").put("type", "reasoning")),
                ),
            )
            // 故意省略 delta 上的 output_index，验证会沿用 output_item.added 绑定的槽位。
            append(
                event(
                    "response.reasoning_summary_text.delta",
                    JSONObject()
                        .put("item_id", "item_492d2568")
                        .put("summary_index", 0)
                        .put("delta", reasoningText),
                ),
            )
            append(
                event(
                    "response.output_item.done",
                    JSONObject()
                        .put("output_index", 0)
                        .put("item", reasoningItem("item_492d2568", reasoningText)),
                ),
            )
            append(
                event(
                    "response.output_item.added",
                    JSONObject()
                        .put("output_index", 1)
                        .put(
                            "item",
                            JSONObject()
                                .put("id", "fc_1")
                                .put("type", "function_call")
                                .put("call_id", "call_1")
                                .put("name", "device_info")
                                .put("arguments", "{}"),
                        ),
                ),
            )
            append(
                event(
                    "response.output_item.done",
                    JSONObject()
                        .put("output_index", 1)
                        .put(
                            "item",
                            JSONObject()
                                .put("id", "fc_1")
                                .put("type", "function_call")
                                .put("call_id", "call_1")
                                .put("name", "device_info")
                                .put("arguments", "{}"),
                        ),
                ),
            )
            append(
                event(
                    "response.completed",
                    JSONObject().put(
                        "response",
                        JSONObject().put("status", "completed").put("output", terminalOutput),
                    ),
                ),
            )
        }

        withSseServer(body) { baseUrl ->
            val events = mutableListOf<ProviderEvent>()
            val result = OpenAiResponsesProvider.complete(
                ProviderRequest(config(baseUrl), listOf(AgentMessage.userText("查询"))),
                AgentRunController(),
                events::add,
            )

            assertEquals(
                listOf(
                    "start:THINKING:0",
                    "delta:THINKING:0:$reasoningText",
                    "end:THINKING:0",
                    "start:TOOL_CALL:1",
                    "end:TOOL_CALL:1",
                ),
                events.mapNotNull(::timelineLabel),
            )
            assertEquals(reasoningText, result.assistantMessage.reasoningContent)
            assertEquals("call_1", result.assistantMessage.toolCalls.single().id)
        }
    }

    @Test
    fun outputItemDoneSettlesAnnotationsOnceAndCompletedDoesNotDuplicateBlockEnd() {
        val annotatedMessage = JSONObject()
            .put("id", "msg_cite")
            .put("type", "message")
            .put(
                "content",
                JSONArray().put(
                    JSONObject()
                        .put("type", "output_text")
                        .put("text", "带引用回答")
                        .put(
                            "annotations",
                            JSONArray().put(
                                JSONObject()
                                    .put("type", "url_citation")
                                    .put("url", "https://example.com/ref")
                                    .put("title", "参考"),
                            ),
                        ),
                ),
            )
        val body = buildString {
            append(
                event(
                    "response.output_item.added",
                    JSONObject().put("output_index", 0).put("item", JSONObject().put("id", "msg_cite").put("type", "message")),
                ),
            )
            append(responseTextEvent("response.output_text.delta", "msg_cite", 0, "delta", "带引用回答"))
            append(
                event(
                    "response.output_item.done",
                    JSONObject().put("output_index", 0).put("item", annotatedMessage),
                ),
            )
            append(
                event(
                    "response.completed",
                    JSONObject().put(
                        "response",
                        JSONObject().put("status", "completed").put("output", JSONArray().put(annotatedMessage)),
                    ),
                ),
            )
        }

        withSseServer(body) { baseUrl ->
            val events = mutableListOf<ProviderEvent>()
            OpenAiResponsesProvider.complete(
                ProviderRequest(config(baseUrl), listOf(AgentMessage.userText("查询"))),
                AgentRunController(),
                events::add,
            )
            val ends = events.filterIsInstance<ProviderEvent.BlockEnd>().filter { it.kind == AssistantBlockKind.TEXT }
            assertEquals(1, ends.size)
            assertEquals(listOf("https://example.com/ref"), ends.single().sources.map { it.url })
            assertFalse(ends.single().replaceContent)
        }
    }

    @Test
    fun skipsBlankCompletedThinkingAndPreservesWireLeadingWhitespaceWithoutSpuriousReplacement() {
        val blankCompletedBody = buildString {
            append(responseTextEvent("response.output_text.delta", "msg_1", 1, "delta", "回答"))
            append(
                event(
                    "response.completed",
                    JSONObject().put(
                        "response",
                        JSONObject().put("status", "completed").put(
                            "output",
                            JSONArray()
                                .put(reasoningItem("rs_blank_completed", " "))
                                .put(messageItem("msg_1", "回答")),
                        ),
                    ),
                ),
            )
        }
        withSseServer(blankCompletedBody) { baseUrl ->
            val events = mutableListOf<ProviderEvent>()
            val result = OpenAiResponsesProvider.complete(
                ProviderRequest(config(baseUrl), listOf(AgentMessage.userText("你好"))),
                AgentRunController(),
                events::add,
            )
            assertTrue(events.filterIsInstance<ProviderEvent.BlockStart>().none { it.kind == AssistantBlockKind.THINKING })
            assertTrue(result.assistantMessage.reasoningContent.isEmpty())
            assertEquals("回答", result.assistantMessage.textContent)
        }

        val multilineBody = buildString {
            append(responseTextEvent("response.reasoning_summary_text.delta", "rs_ml", 0, "delta", "\n"))
            append(responseTextEvent("response.reasoning_summary_text.delta", "rs_ml", 0, "delta", "第一行"))
            append(responseTextEvent("response.reasoning_summary_text.delta", "rs_ml", 0, "delta", "\n"))
            append(responseTextEvent("response.reasoning_summary_text.delta", "rs_ml", 0, "delta", "第二行"))
            append(responseTextEvent("response.reasoning_summary_text.done", "rs_ml", 0, "text", "\n第一行\n第二行"))
            append(
                event(
                    "response.completed",
                    JSONObject().put(
                        "response",
                        JSONObject().put("status", "completed")
                            .put("output", JSONArray().put(reasoningItem("rs_ml", "\n第一行\n第二行"))),
                    ),
                ),
            )
        }
        withSseServer(multilineBody) { baseUrl ->
            val events = mutableListOf<ProviderEvent>()
            val result = OpenAiResponsesProvider.complete(
                ProviderRequest(config(baseUrl), listOf(AgentMessage.userText("你好"))),
                AgentRunController(),
                events::add,
            )
            val ends = events.filterIsInstance<ProviderEvent.BlockEnd>().filter { it.kind == AssistantBlockKind.THINKING }
            assertEquals(1, ends.size)
            assertFalse(ends.single().replaceContent)
            assertEquals(
                listOf("\n", "第一行", "\n", "第二行"),
                events.filterIsInstance<ProviderEvent.BlockDelta>()
                    .filter { it.kind == AssistantBlockKind.THINKING }
                    .map { it.delta },
            )
            assertEquals("\n第一行\n第二行", result.assistantMessage.reasoningContent)
        }
    }

    private fun event(type: String, fields: JSONObject): String {
        val event = JSONObject(fields.toString()).put("type", type)
        return "event: $type\ndata: $event\n\n"
    }

    private fun responseTextEvent(
        type: String,
        itemId: String,
        outputIndex: Int,
        valueKey: String,
        value: String,
    ): String = event(
        type,
        JSONObject()
            .put("item_id", itemId)
            .put("output_index", outputIndex)
            .put("summary_index", 0)
            .put("content_index", 0)
            .put(valueKey, value),
    )

    private fun reasoningItem(id: String, text: String): JSONObject = JSONObject()
        .put("id", id)
        .put("type", "reasoning")
        .put("summary", JSONArray().put(JSONObject().put("text", text)))

    private fun messageItem(id: String, text: String): JSONObject = JSONObject()
        .put("id", id)
        .put("type", "message")
        .put("content", JSONArray().put(JSONObject().put("type", "output_text").put("text", text)))

    private fun timelineLabel(event: ProviderEvent): String? = when (event) {
        is ProviderEvent.BlockStart -> "start:${event.kind}:${event.index}"
        is ProviderEvent.BlockDelta -> "delta:${event.kind}:${event.index}:${event.delta}"
        is ProviderEvent.BlockEnd -> "end:${event.kind}:${event.index}"
        is ProviderEvent.HostedToolStarted -> "hosted-start:${event.id}"
        is ProviderEvent.HostedToolFinished -> "hosted-end:${event.id}"
        else -> null
    }

    private fun withSseServer(
        body: String,
        onRequest: (String) -> Unit = {},
        writeBody: ((OutputStream) -> Unit)? = null,
        block: (String) -> Unit,
    ) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val executor = Executors.newSingleThreadExecutor()
        server.executor = executor
        server.createContext("/responses") { exchange ->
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

    private fun JSONArray.roles(): List<String> =
        (0 until length()).map { index -> getJSONObject(index).getString("role") }

    private fun JSONArray.types(): List<String> =
        (0 until length()).map { index -> getJSONObject(index).getString("type") }
}
