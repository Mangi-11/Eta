package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.device.RootAccessState
import io.github.mangi.eta.agent.device.RootAccessStatus
import io.github.mangi.eta.agent.model.catalog.AgentToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentToolSchema
import io.github.mangi.eta.agent.model.format.AgentTraceFormatter
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentModelExecutionException
import io.github.mangi.eta.agent.model.provider.AgentModelFailure
import io.github.mangi.eta.agent.model.provider.AgentModelRetry
import io.github.mangi.eta.agent.model.provider.AgentProviderClient
import io.github.mangi.eta.agent.model.provider.AssistantBlockKind
import io.github.mangi.eta.agent.model.provider.AssistantStopReason
import io.github.mangi.eta.agent.model.provider.EndpointKind
import io.github.mangi.eta.agent.model.provider.ProviderCapabilities
import io.github.mangi.eta.agent.model.provider.ProviderEvent
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import io.github.mangi.eta.agent.model.provider.ProviderResponse
import io.github.mangi.eta.agent.model.provider.openai.OpenAiRequestMessages
import io.github.mangi.eta.agent.model.provider.openai.ResponsesRequestBuilder
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import io.github.mangi.eta.agent.tool.AgentToolCapabilities
import io.github.mangi.eta.data.model.OpenAiEndpointMode
import io.github.mangi.eta.data.model.ProviderTypes
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentModelClientLoopTest {
    @Test
    fun localWebToolsAttachDeduplicatedSourcesToFinalAnswer() {
        val events = mutableListOf<AgentEvent>()
        var step = 0
        val provider = object : AgentProviderClient {
            override val id: String = "scripted-web"
            override val capabilities: ProviderCapabilities = ProviderCapabilities(
                endpoint = EndpointKind.CHAT_COMPLETIONS,
                toolResultImages = false,
            )

            override fun complete(
                request: ProviderRequest,
                runController: AgentRunController,
                onEvent: (ProviderEvent) -> Unit,
            ): ProviderResponse {
                step += 1
                return when (step) {
                    1 -> ProviderResponse(
                        assistant(
                            finishReason = "tool_calls",
                            toolCalls = listOf(toolCall("search-1", "web_search", """{"query":"test"}""")),
                        ),
                    )
                    2 -> ProviderResponse(
                        assistant(
                            finishReason = "tool_calls",
                            toolCalls = listOf(toolCall("fetch-1", "fetch_url", """{"url":"https://example.com/b"}""")),
                        ),
                    )
                    else -> {
                        onEvent(ProviderEvent.BlockStart(AssistantBlockKind.TEXT, 0))
                        onEvent(ProviderEvent.BlockDelta(AssistantBlockKind.TEXT, 0, "整理完毕"))
                        onEvent(ProviderEvent.BlockEnd(AssistantBlockKind.TEXT, 0, content = "整理完毕"))
                        ProviderResponse(assistant(content = "整理完毕", finishReason = "stop"))
                    }
                }
            }
        }
        AgentModelClient.complete(
            modelConfig().copy(browserTools = true),
            "帮我查一下",
            AgentModelClient.ToolExecutor { call ->
                when (call.name) {
                    "web_search" -> AgentModelClient.ToolResult(
                        JSONObject()
                            .put("ok", true)
                            .put(
                                "results",
                                JSONArray()
                                    .put(JSONObject().put("title", "搜索结果 A").put("url", "https://example.com/a"))
                                    .put(JSONObject().put("title", "搜索结果 B").put("url", "https://example.com/b")),
                            )
                            .toString(),
                    )
                    "fetch_url" -> AgentModelClient.ToolResult(
                        JSONObject()
                            .put("ok", true)
                            .put("final_url", "https://example.com/b")
                            .put("title", "正文 B")
                            .toString(),
                    )
                    else -> error("unexpected tool ${call.name}")
                }
            },
            onEvent = events::add,
            provider = provider,
        )
        val attachedSources = events
            .filterIsInstance<AgentEvent.AssistantBlockEnd>()
            .filter { it.kind == AgentEvent.AssistantBlockKind.TEXT }
            .flatMap { it.sources }
        assertEquals(listOf("https://example.com/b", "https://example.com/a"), attachedSources.map { it.url })
        assertEquals(listOf("正文 B", "搜索结果 A"), attachedSources.map { it.title })
    }

    @Test
    fun rootProbeStatesKeepThePrefixStableUntilGrantActuallyChanges() {
        var root = RootAccessState(isChecking = true)
        val calls = mutableListOf<String>()
        val systems = mutableListOf<String>()
        val toolLists = mutableListOf<String>()
        fun record(request: ProviderRequest) {
            systems += request.messages.filterIsInstance<AgentMessage.System>().joinToString { it.toString() }
            toolLists += request.tools.toString()
        }
        val provider = ScriptedProvider(
            listOf(
                { request, _ ->
                    record(request)
                    assistant(finishReason = "tool_calls", toolCalls = listOf(toolCall("context", "get_current_context", "{}")))
                },
                { request, _ ->
                    record(request)
                    assertFalse(request.tools.any { it.name == "note" })
                    assertFalse(toolEnum(request.tools, "device_control", "action").contains("setting"))
                    assistant(finishReason = "tool_calls", toolCalls = listOf(toolCall("probe", "terminal", """{"action":"check_root"}""")))
                },
                { request, _ ->
                    record(request)
                    assertTrue(request.messages.toString().contains("Root is granted"))
                    assertTrue(request.tools.any { it.name == "note" })
                    assertTrue(toolEnum(request.tools, "device_control", "action").contains("setting"))
                    assistant(finishReason = "tool_calls", toolCalls = listOf(toolCall("root-command", "terminal", """{"command":"id -u","identity":"root"}""")))
                },
                { _, _ -> assistant(content = "已验证 Root", finishReason = "stop") },
            ),
        )
        AgentModelClient.complete(
            modelConfig().copy(terminalTools = true, deviceSensitiveActionTools = true),
            "检查 Root",
            AgentModelClient.ToolExecutor { call ->
                calls += call.id
                root = if (call.id == "context") {
                    RootAccessState(RootAccessStatus.TIMED_OUT, suPresent = true)
                } else {
                    RootAccessState(RootAccessStatus.GRANTED, suPresent = true)
                }
                AgentModelClient.ToolResult("""{"ok":true}""")
            },
            provider = provider,
            capabilitiesProvider = { AgentToolCapabilities(rootAvailable = root.isGranted, rootState = root) },
        )
        assertEquals(listOf("context", "probe", "root-command"), calls)
        // 检测中 → 超时都未授权：系统提示与工具目录逐字节不变；授权确认后才整体更新。
        assertEquals(systems[0], systems[1])
        assertEquals(toolLists[0], toolLists[1])
        assertNotEquals(systems[1], systems[2])
    }

    @Test
    fun transientCapabilityLossDoesNotShrinkTheToolCatalogMidRun() {
        var accessibility = true
        val toolLists = mutableListOf<String>()
        val provider = ScriptedProvider(
            listOf(
                { request, _ ->
                    toolLists += request.tools.toString()
                    assistant(finishReason = "tool_calls", toolCalls = listOf(toolCall("context", "get_current_context", "{}")))
                },
                { request, _ ->
                    toolLists += request.tools.toString()
                    assistant(content = "完成", finishReason = "stop")
                },
            ),
        )
        AgentModelClient.complete(
            modelConfig(),
            "看一下屏幕",
            AgentModelClient.ToolExecutor {
                accessibility = false
                AgentModelClient.ToolResult("""{"ok":true}""")
            },
            provider = provider,
            capabilitiesProvider = { AgentToolCapabilities(rootAvailable = false, accessibilityAvailable = accessibility) },
        )
        assertTrue(toolLists[0].contains("observe_screen"))
        assertEquals(toolLists[0], toolLists[1])
    }

    @Test
    fun capabilityLostMidRunStaysListedButExecutionReportsTheCatalogCode() {
        var notifications = true
        val executed = mutableListOf<String>()
        val results = mutableListOf<String>()
        val provider = ScriptedProvider(
            listOf(
                { request, _ ->
                    assertTrue(toolEnum(request.tools, "personal_search", "source").contains("active_notifications"))
                    assistant(finishReason = "tool_calls", toolCalls = listOf(toolCall("ctx", "get_current_context", "{}")))
                },
                { request, _ ->
                    assertTrue(toolEnum(request.tools, "personal_search", "source").contains("active_notifications"))
                    assistant(
                        finishReason = "tool_calls",
                        toolCalls = listOf(toolCall("notes", "personal_search", """{"source":"active_notifications"}""")),
                    )
                },
                { request, _ ->
                    results += request.messages.toString()
                    assistant(content = "完成", finishReason = "stop")
                },
            ),
        )
        AgentModelClient.complete(
            modelConfig().copy(deviceSensitiveReadTools = true),
            "看看通知",
            AgentModelClient.ToolExecutor { call ->
                executed += call.id
                notifications = false
                AgentModelClient.ToolResult("""{"ok":true}""")
            },
            provider = provider,
            capabilitiesProvider = { AgentToolCapabilities(rootAvailable = false, notificationsAllowed = notifications) },
        )
        assertEquals(listOf("ctx"), executed)
        assertTrue(results.single().contains("NOTIFICATION_ACCESS_REQUIRED"))
    }

    @Test
    fun hostedSearchReplacesOnlyTheLocalSearchInSupportedConfigurations() {
        for (providerType in listOf(ProviderTypes.OPENAI_COMPATIBLE, ProviderTypes.ANTHROPIC)) {
            for (endpoint in listOf(OpenAiEndpointMode.RESPONSES, OpenAiEndpointMode.CHAT_COMPLETIONS)) {
                for (hosted in listOf(false, true)) for (browser in listOf(false, true)) {
                    val effectiveHosted = providerType == ProviderTypes.OPENAI_COMPATIBLE &&
                        endpoint == OpenAiEndpointMode.RESPONSES && hosted
                    val config = modelConfig().copy(
                        providerType = providerType,
                        openAiEndpointMode = endpoint,
                        hostedWebSearchEnabled = hosted,
                        browserTools = browser,
                    )
                    val provider = ScriptedProvider(
                        listOf { request, _ ->
                            val names = request.tools.map { it.name }
                            val systemText = request.messages.filterIsInstance<AgentMessage.System>()
                                .joinToString("\n") { it.content }
                            assertEquals(browser && !effectiveHosted, "web_search" in names)
                            assertEquals(browser, "fetch_url" in names)
                            assertFalse("browser_use 应通过扩展网关延迟加载，不占顶层 Schema", "browser_use" in names)
                            assertEquals(browser, systemText.contains("browser_use"))
                            assertEquals(effectiveHosted, systemText.contains("provider-hosted `web_search`"))
                            assertEquals(browser && !effectiveHosted, systemText.contains("local `web_search`"))
                            if (effectiveHosted) {
                                val outgoing = ResponsesRequestBuilder.build(config, request.messages, request.tools).getJSONArray("tools")
                                assertEquals(1, (0 until outgoing.length()).count { outgoing.getJSONObject(it).optString("type") == "web_search" })
                                assertFalse((0 until outgoing.length()).any { outgoing.getJSONObject(it).optString("name") == "web_search" })
                            }
                            assistant(content = "完成", finishReason = "stop")
                        },
                    )
                    AgentModelClient.complete(
                        config,
                        "查询公开信息",
                        AgentModelClient.ToolExecutor { error("不应执行本地请求") },
                        provider = provider,
                    )
                }
            }
        }
    }

    @Test
    fun hiddenLocalSearchCannotBeExecutedAsAFunctionDuringHostedSearch() {
        val provider = ScriptedProvider(
            listOf(
                { _, _ -> assistant(finishReason = "tool_calls", toolCalls = listOf(toolCall("local-search", "web_search", """{"query":"example"}"""))) },
                { request, _ ->
                    assertTrue(request.messages.toString().contains("TOOL_NOT_AVAILABLE"))
                    assistant(content = "已使用可用能力", finishReason = "stop")
                },
            ),
        )
        AgentModelClient.complete(
            config = modelConfig().copy(
                openAiEndpointMode = OpenAiEndpointMode.RESPONSES,
                hostedWebSearchEnabled = true,
                browserTools = true,
            ),
            prompt = "查询公开信息",
            provider = provider,
            toolExecutor = AgentModelClient.ToolExecutor { error("托管搜索不应误入本地执行器") },
        )
    }

    @Test
    fun eachRoundUsesOneCapabilitySnapshotForToolAvailabilityAndPrompt() {
        var root = true
        var captures = 0
        val executed = mutableListOf<String>()
        val provider = ScriptedProvider(
            listOf(
                { request, _ ->
                    assertTrue(request.tools.any { it.name == "note" })
                    assertTrue(toolEnum(request.tools, "device_control", "action").contains("setting"))
                    assertTrue(request.messages.toString().contains("app private files and databases"))
                    assistant(finishReason = "tool_calls", toolCalls = listOf(toolCall("first", "get_current_context", "{}")))
                },
                { request, _ ->
                    assertFalse(request.tools.any { it.name == "note" })
                    assertFalse(toolEnum(request.tools, "device_control", "action").contains("setting"))
                    assertFalse(request.messages.toString().contains("app private files and databases"))
                    assertTrue(request.messages.toString().contains("identity=user"))
                    assistant(finishReason = "tool_calls", toolCalls = listOf(toolCall("stale", "note", """{"action":"create","content":"x"}""")))
                },
                { request, _ ->
                    assertTrue(request.messages.toString().contains("TOOL_NOT_AVAILABLE"))
                    assistant(content = "完成", finishReason = "stop")
                },
            ),
        )
        AgentModelClient.complete(
            config = modelConfig().copy(terminalTools = true, deviceSensitiveActionTools = true),
            prompt = "开始",
            provider = provider,
            capabilitiesProvider = {
                captures++
                AgentToolCapabilities(rootAvailable = root)
            },
            toolExecutor = AgentModelClient.ToolExecutor {
                executed += it.id
                root = false
                AgentModelClient.ToolResult("{\"ok\":true}")
            },
        )
        assertEquals(listOf("first"), executed)
        // 每轮一次目录快照，外加每个实际执行的目录工具一次执行前复核。
        assertEquals(5, captures)
    }

    @Test
    fun signedAnthropicToolRoundKeepsTheOriginalToolAndSystemDeclarations() {
        var root = true
        var captures = 0
        val firstAssistant = AgentMessage.Assistant(
            blocks = listOf(
                AgentAssistantBlock.Thinking(thinking = "", signature = "signed-prefix"),
                AgentAssistantBlock.ToolCall(id = "signed-call", name = "get_current_context", argumentsJson = "{}"),
            ),
            stopReason = AssistantStopReason.TOOL_USE,
            rawStopReason = "tool_calls",
            replayState = ProviderReplayState.AnthropicSignedTurn(),
        )
        val provider = ScriptedProvider(
            listOf(
                { request, _ ->
                    assertTrue(request.tools.any { it.name == "note" })
                    assertTrue(toolEnum(request.tools, "device_control", "action").contains("setting"))
                    assertTrue(request.messages.toString().contains("app private files and databases"))
                    firstAssistant
                },
                { request, _ ->
                    assertTrue(request.tools.any { it.name == "note" })
                    assertTrue(toolEnum(request.tools, "device_control", "action").contains("setting"))
                    assertTrue(request.messages.toString().contains("app private files and databases"))
                    assistant(content = "完成", finishReason = "stop")
                },
            ),
        )

        AgentModelClient.complete(
            config = modelConfig().copy(terminalTools = true, deviceSensitiveActionTools = true),
            prompt = "开始",
            provider = provider,
            capabilitiesProvider = {
                captures++
                AgentToolCapabilities(rootAvailable = root)
            },
            toolExecutor = AgentModelClient.ToolExecutor {
                root = false
                AgentModelClient.ToolResult("工具结果")
            },
        )

        // 签名回合沿用上一轮的目录不再取快照；另一次来自工具执行前的可用性复核。
        assertEquals(3, captures)
    }

    @Test
    fun textOnlyRunReturnsIncrementalTranscript() {
        val provider = ScriptedProvider(
            assistant(content = "完成", finishReason = "stop"),
        )

        val result = AgentModelClient.complete(
            config = modelConfig(),
            prompt = "当前问题",
            history = listOf(
                AgentModelClient.ConversationMessage(role = "user", content = "旧问题"),
                AgentModelClient.ConversationMessage(role = "assistant", content = "旧回答"),
            ),
            toolExecutor = AgentModelClient.ToolExecutor { error("不应调用工具") },
            provider = provider,
        )

        assertEquals("完成", result.content)
        assertEquals(listOf("assistant"), result.transcript.map { it.role })
        assertEquals("完成", result.transcript.single().content)
        assertEquals(1, provider.requests.size)
    }

    @Test
    fun toolBatchFeedsResultsBackInSourceOrder() {
        val provider = ScriptedProvider(
            assistant(
                content = "先执行",
                finishReason = "tool_calls",
                toolCalls = listOf(
                    toolCall("call-1", "get_current_context", "{}"),
                    toolCall("call-2", "get_current_context", "{}"),
                ),
                reasoning = "需要两个结果",
            ),
            assistant(content = "已完成", finishReason = "stop"),
        )
        val executed = mutableListOf<String>()

        val result = AgentModelClient.complete(
            config = modelConfig(),
            prompt = "开始",
            toolExecutor = AgentModelClient.ToolExecutor { call ->
                executed += call.id
                AgentModelClient.ToolResult(
                    JSONObject()
                        .put("ok", true)
                        .put("call", call.id)
                        .toString(),
                )
            },
            provider = provider,
        )

        assertEquals(listOf("call-1", "call-2"), executed)
        assertEquals("需要两个结果", result.reasoningContent)
        assertEquals(
            listOf("assistant", "tool", "tool", "assistant"),
            result.transcript.map { it.role },
        )
        assertEquals(
            listOf("assistant", "tool", "tool"),
            provider.requests[1].roleSuffix(3),
        )
        assertEquals("call-1", (provider.requests[1].fromEnd(2) as AgentMessage.ToolResult).toolCallId)
        assertEquals("call-2", (provider.requests[1].fromEnd(1) as AgentMessage.ToolResult).toolCallId)
    }

    @Test
    fun steeringWaitsForWholeToolBatchWithoutCancellingResources() {
        val controller = AgentRunController()
        val cancelledResources = AtomicInteger(0)
        controller.register { cancelledResources.incrementAndGet() }
        val provider = ScriptedProvider(
            assistant(
                finishReason = "tool_calls",
                toolCalls = listOf(
                    toolCall("call-1", "get_current_context", "{}"),
                    toolCall("call-2", "get_current_context", "{}"),
                ),
            ),
            assistant(content = "已按补充完成", finishReason = "stop"),
        )
        val executed = mutableListOf<String>()

        val result = AgentModelClient.complete(
            config = modelConfig(),
            prompt = "开始",
            toolExecutor = AgentModelClient.ToolExecutor { call ->
                executed += call.id
                if (call.id == "call-1") controller.steer("改用第二种方案")
                AgentModelClient.ToolResult(JSONObject().put("ok", true).toString())
            },
            provider = provider,
            runController = controller,
        )

        assertEquals(listOf("call-1", "call-2"), executed)
        assertEquals(0, cancelledResources.get())
        assertFalse(controller.hasPendingSteering)
        assertEquals("已按补充完成", result.content)
        assertEquals(
            listOf("assistant", "tool", "tool", "user"),
            provider.requests[1].roleSuffix(4),
        )
        assertTrue(
            (provider.requests[1].fromEnd(1) as AgentMessage.User)
                .plainText()
                .contains("改用第二种方案"),
        )
    }

    @Test
    fun steeringAfterTextResponsePreservesThatAssistantTurn() {
        val controller = AgentRunController()
        val provider = ScriptedProvider(
            responses = listOf(
                { _, _ ->
                    controller.steer("再补充一项")
                    assistant(content = "第一段回答", finishReason = "stop")
                },
                { _, _ -> assistant(content = "最终回答", finishReason = "stop") },
            ),
        )

        val result = AgentModelClient.complete(
            config = modelConfig(),
            prompt = "开始",
            toolExecutor = AgentModelClient.ToolExecutor { error("不应调用工具") },
            provider = provider,
            runController = controller,
        )

        assertEquals("最终回答", result.content)
        assertEquals(
            listOf("assistant", "user", "assistant"),
            result.transcript.map { it.role },
        )
        assertEquals("第一段回答", result.transcript.first().content)
    }

    @Test
    fun truncatedToolCallIsReportedWithoutExecution() {
        listOf("length", "max_tokens").forEach { finishReason ->
            val provider = ScriptedProvider(
                assistant(
                    finishReason = finishReason,
                    toolCalls = listOf(toolCall("call-1", "terminal", "{\"command\":\"rm -")),
                ),
                assistant(content = "已重新规划", finishReason = "stop"),
            )
            var executed = false
            val events = mutableListOf<AgentEvent>()

            val result = AgentModelClient.complete(
                config = modelConfig(),
                prompt = "执行任务",
                toolExecutor = AgentModelClient.ToolExecutor {
                    executed = true
                    AgentModelClient.ToolResult("unexpected")
                },
                provider = provider,
                onEvent = events::add,
            )

            assertFalse(executed)
            assertEquals("已重新规划", result.content)
            val toolResult = provider.requests[1].fromEnd(1) as AgentMessage.ToolResult
            assertTrue(toolResult.content.contains("TRUNCATED_TOOL_CALL"))
            val toolStarted = events.filterIsInstance<AgentEvent.ToolStarted>().single()
            assertFalse(toolStarted.argsPreview.contains("rm -"))
        }
    }

    @Test
    fun malformedAndDuplicateToolCallsReceiveStableTerminalResults() {
        val firstResponse = AgentMessage.Assistant(
            blocks = listOf(
                AgentAssistantBlock.ToolCall("duplicate", "get_current_context", "{}"),
                AgentAssistantBlock.ToolCall("duplicate", "get_current_context", "{}"),
                AgentAssistantBlock.ToolCall("", "", ""),
            ),
            stopReason = AssistantStopReason.TOOL_USE,
            rawStopReason = "tool_calls",
        )
        val provider = ScriptedProvider(
            firstResponse,
            assistant(content = "recovered", finishReason = "stop"),
        )
        val executed = mutableListOf<Pair<String, String>>()

        AgentModelClient.complete(
            config = modelConfig(),
            prompt = "开始",
            toolExecutor = AgentModelClient.ToolExecutor { call ->
                executed += call.id to call.name
                AgentModelClient.ToolResult(JSONObject().put("ok", false).toString())
            },
            provider = provider,
        )

        assertEquals(
            listOf(
                "duplicate" to "get_current_context",
                "duplicate_1" to "get_current_context",
            ),
            executed,
        )
        val secondRequest = provider.requests[1]
        assertEquals(
            listOf("duplicate", "duplicate_1", "tool_call_2"),
            (secondRequest.fromEnd(4) as AgentMessage.Assistant).toolCalls.map { it.id },
        )
        assertEquals(
            listOf("duplicate", "duplicate_1", "tool_call_2"),
            (3 downTo 1).map { offset ->
                (secondRequest.fromEnd(offset) as AgentMessage.ToolResult).toolCallId
            },
        )
    }

    @Test
    fun imageObservationsFollowEveryToolResultInTheBatch() {
        val provider = ScriptedProvider(
            assistant(
                finishReason = "tool_calls",
                toolCalls = listOf(
                    toolCall("call-1", "observe_screen", "{}"),
                    toolCall("call-2", "get_current_context", "{}"),
                ),
            ),
            assistant(content = "看到了", finishReason = "stop"),
        )

        val result = AgentModelClient.complete(
            config = modelConfig(),
            prompt = "观察",
            toolExecutor = AgentModelClient.ToolExecutor { call ->
                AgentModelClient.ToolResult(
                    content = JSONObject().put("ok", true).toString(),
                    images = if (call.id == "call-1") {
                        listOf(
                            AgentModelClient.ModelImage(
                                reference = "data:image/png;base64,AA==",
                                mimeType = "image/png",
                                bytes = 1,
                            ),
                        )
                    } else {
                        emptyList()
                    },
                )
            },
            provider = provider,
        )

        assertEquals(
            listOf("assistant", "tool", "tool", "user"),
            provider.requests[1].roleSuffix(4),
        )
        assertFalse(result.transcript.any { it.contentJson.contains("base64") })
        assertFalse(result.transcript.any { it.contentJson.contains("未写入持久会话") })
    }

    @Test
    fun toolScreenshotIsConsumedByExactlyOneModelRequest() {
        val screenshot = "data:image/png;base64,c2NyZWVu"
        val provider = ScriptedProvider(
            assistant(
                finishReason = "tool_calls",
                toolCalls = listOf(toolCall("observe", "observe_screen", "{}")),
            ),
            assistant(
                finishReason = "tool_calls",
                toolCalls = listOf(toolCall("tap", "tap", "{\"x\":10,\"y\":20}")),
            ),
            assistant(content = "完成", finishReason = "stop"),
        )

        val result = AgentModelClient.complete(
            config = modelConfig(),
            prompt = "观察后点击",
            toolExecutor = AgentModelClient.ToolExecutor { call ->
                AgentModelClient.ToolResult(
                    content = JSONObject().put("ok", true).toString(),
                    images = if (call.name == "observe_screen") {
                        listOf(
                            AgentModelClient.ModelImage(
                                reference = screenshot,
                                mimeType = "image/png",
                                bytes = 6,
                                source = "screen",
                            ),
                        )
                    } else {
                        emptyList()
                    },
                )
            },
            provider = provider,
        )

        assertFalse(provider.requests[0].toString().contains(screenshot))
        assertTrue(provider.requests[1].toString().contains(screenshot))
        // 同一 Run 内保留工具截图，保护 Prompt Cache 前缀稳定并避免跨轮失忆；但绝不写入持久 transcript。
        assertTrue(provider.requests[2].toString().contains(screenshot))
        assertFalse(result.transcript.any { it.contentJson.contains(screenshot) })
    }

    @Test
    fun newerToolImageAppendsWithoutEvictingPreviousObservationInRun() {
        val firstImage = "data:image/png;base64,Zmlyc3Q="
        val secondImage = "data:image/png;base64,c2Vjb25k"
        val provider = ScriptedProvider(
            assistant(
                finishReason = "tool_calls",
                toolCalls = listOf(toolCall("observe-1", "observe_screen", "{}")),
            ),
            assistant(
                finishReason = "tool_calls",
                toolCalls = listOf(toolCall("observe-2", "observe_screen", "{}")),
            ),
            assistant(content = "完成", finishReason = "stop"),
        )
        var observationIndex = 0

        val result = AgentModelClient.complete(
            config = modelConfig(),
            prompt = "连续观察",
            toolExecutor = AgentModelClient.ToolExecutor {
                val reference = if (observationIndex++ == 0) firstImage else secondImage
                AgentModelClient.ToolResult(
                    content = JSONObject().put("ok", true).toString(),
                    images = listOf(
                        AgentModelClient.ModelImage(
                            reference = reference,
                            mimeType = "image/png",
                            bytes = 6,
                            source = "screen",
                        ),
                    ),
                )
            },
            provider = provider,
        )

        assertTrue(provider.requests[1].toString().contains(firstImage))
        assertTrue(provider.requests[2].toString().contains(firstImage))
        assertTrue(provider.requests[2].toString().contains(secondImage))
        assertFalse(result.transcript.any { it.contentJson.contains(firstImage) || it.contentJson.contains(secondImage) })
    }

    @Test
    fun toolArgumentsReachExecutorWithoutSchemaPreflight() {
        val calls = listOf(
            toolCall("write", "write_file", """{"path":"note.md","content":"内容","identity":"USER","extra":true}"""),
            toolCall("read", "read_file", """{"path":"note.md","start_line":1,"offset_bytes":0,"max_bytes":1000000}"""),
            toolCall("missing", "tap", "{}"),
        )
        val provider = ScriptedProvider(
            assistant(finishReason = "tool_calls", toolCalls = calls),
            assistant(content = "完成", finishReason = "stop"),
        )
        val executed = mutableListOf<AgentModelClient.ToolCall>()
        AgentModelClient.complete(
            config = modelConfig().copy(terminalTools = true),
            prompt = "执行工具",
            toolExecutor = AgentModelClient.ToolExecutor {
                executed += it
                AgentModelClient.ToolResult(
                    if (it.id == "missing") """{"ok":false,"code":"INVALID_ARGUMENT","message":"缺少坐标"}"""
                    else """{"ok":true}""",
                )
            },
            provider = provider,
        )
        assertEquals(calls, executed)
        val messages = provider.requests[1].toString()
        assertTrue(messages.contains("缺少坐标"))
        assertFalse(messages.contains("INVALID_TOOL_ARGUMENTS"))
    }

    @Test
    fun remoteToolSchemasAreNotInterpretedByTheLoop() {
        val call = toolCall(
            "remote",
            AgentToolLoadout.GATEWAY_TOOL_NAME,
            """{"action":"call","name":"mcp_test_write","arguments":{"content":"正文","extra":true}}""",
        )
        val provider = ScriptedProvider(
            assistant(finishReason = "tool_calls", toolCalls = listOf(call)),
            assistant(content = "完成", finishReason = "stop"),
        )
        val executed = mutableListOf<AgentModelClient.ToolCall>()
        AgentModelClient.complete(
            config = modelConfig(),
            prompt = "写文件",
            provider = provider,
            additionalTools = JSONArray().put(
                AgentToolSchema.function(
                    "mcp_test_write",
                    "远端文件工具",
                    JSONObject("""{"type":"object","required":["mode"],"additionalProperties":false}"""),
                ),
            ),
            toolExecutor = AgentModelClient.ToolExecutor {
                executed += it
                AgentModelClient.ToolResult("""{"ok":true}""")
            },
        )
        assertEquals(1, executed.size)
        assertEquals("remote", executed.single().id)
        assertEquals("mcp_test_write", executed.single().name)
        val parsedArgs = JSONObject(executed.single().argumentsJson)
        assertEquals("正文", parsedArgs.getString("content"))
        assertTrue(parsedArgs.getBoolean("extra"))
    }

    @Test
    fun contradictoryStopReasonNeverExecutesToolCalls() {
        listOf("stop").forEach { finishReason ->
            val provider = ScriptedProvider(
                assistant(
                    finishReason = finishReason,
                    toolCalls = listOf(toolCall("call-1", "tap", "{\"x\":1,\"y\":2}")),
                ),
                assistant(content = "已安全结束", finishReason = "stop"),
            )
            var executed = false

            AgentModelClient.complete(
                config = modelConfig(),
                prompt = "开始",
                toolExecutor = AgentModelClient.ToolExecutor {
                    executed = true
                    AgentModelClient.ToolResult("unexpected")
                },
                provider = provider,
            )

            assertFalse(executed)
            assertTrue(
                (provider.requests[1].fromEnd(1) as AgentMessage.ToolResult)
                    .content
                    .contains("UNEXPECTED_TOOL_CALL"),
            )
        }
    }

    @Test
    fun refusalEndsRunWithoutReplayingPartialAssistantOrExecutingTools() {
        listOf("content_filter", "refusal").forEach { finishReason ->
            val provider = ScriptedProvider(
                assistant(
                    content = "半截回复",
                    reasoning = "半截思考",
                    finishReason = finishReason,
                    toolCalls = listOf(toolCall("call-1", "tap", "{\"x\":1,\"y\":2}")),
                    refusalExplanation = "服务商说明文本",
                ),
                assistant(content = "不应再请求", finishReason = "stop"),
            )
            var executed = false

            val failure = assertThrows(AgentModelExecutionException::class.java) {
                AgentModelClient.complete(
                    config = modelConfig(),
                    prompt = "开始",
                    toolExecutor = AgentModelClient.ToolExecutor {
                        executed = true
                        AgentModelClient.ToolResult("unexpected")
                    },
                    provider = provider,
                )
            }

            assertFalse(executed)
            assertEquals(1, provider.requests.size)
            val cause = failure.cause as AgentModelFailure
            assertEquals("MODEL_CONTENT_FILTER", cause.code)
            assertFalse(cause.retryable)
            assertTrue(cause.message.orEmpty().contains("服务商说明文本"))
            assertTrue(failure.transcript.none { it.role == "assistant" })
        }
    }

    @Test
    fun normalToolStopAliasesExecuteValidatedCalls() {
        listOf("tool_calls", "tool_use").forEach { finishReason ->
            val provider = ScriptedProvider(
                assistant(
                    finishReason = finishReason,
                    toolCalls = listOf(toolCall("call-1", "get_current_context", "{}")),
                ),
                assistant(content = "完成", finishReason = "stop"),
            )
            var executions = 0

            AgentModelClient.complete(
                config = modelConfig(),
                prompt = "开始",
                toolExecutor = AgentModelClient.ToolExecutor {
                    executions += 1
                    AgentModelClient.ToolResult("{\"ok\":true}")
                },
                provider = provider,
            )

            assertEquals(1, executions)
        }
    }

    @Test
    fun providerFailureCarriesCompletedToolTranscriptForSafeRecovery() {
        val provider = ScriptedProvider(
            responses = listOf(
                { _, _ ->
                    assistant(
                        finishReason = "tool_calls",
                        reasoning = "先检查状态",
                        toolCalls = listOf(toolCall("call-1", "get_current_context", "{}")),
                    )
                },
                { _, _ -> error("provider disconnected") },
            ),
        )

        val failure = assertThrows(AgentModelExecutionException::class.java) {
            AgentModelClient.complete(
                config = modelConfig(),
                prompt = "开始",
                toolExecutor = AgentModelClient.ToolExecutor {
                    AgentModelClient.ToolResult("{\"ok\":true}")
                },
                provider = provider,
            )
        }

        assertEquals(listOf("assistant", "tool"), failure.transcript.map { it.role })
        assertEquals("先检查状态", failure.reasoningContent)
    }

    @Test
    fun loopContinuesPastFormerLocalLimitsUntilProviderFinishes() {
        val toolRounds = 257
        val responses = List<(ProviderRequest, AgentRunController) -> AgentMessage.Assistant>(toolRounds) { index ->
            { _, _ ->
                assistant(
                    finishReason = "tool_calls",
                    toolCalls = listOf(toolCall("call-$index", "get_current_context", "{}")),
                )
            }
        } + listOf<(ProviderRequest, AgentRunController) -> AgentMessage.Assistant>(
            { _, _ -> assistant(content = "完成", finishReason = "stop") },
        )
        val provider = ScriptedProvider(responses)
        var executions = 0
        val messages = mutableListOf<AgentMessage>(AgentMessage.userText("开始"))

        val result = AgentLoop(
            config = modelConfig(),
            messages = messages,
            tools = AgentToolDefinition.fromJsonArray(
                AgentToolCatalog.build(terminalTools = false, browserTools = false),
            ),
            provider = provider,
            toolExecutor = AgentModelClient.ToolExecutor {
                executions += 1
                AgentModelClient.ToolResult(JSONObject().put("ok", true).toString())
            },
            runController = AgentRunController(),
            traceFormatter = AgentTraceFormatter(),
            onEvent = {},
        ).run()

        assertEquals("完成", result.content)
        assertEquals(toolRounds, executions)
        assertEquals(toolRounds + 1, provider.requests.size)
    }

    @Test
    fun retryPreservesToolResultsAndImagesWithoutReplayingToolsOrFailedReasoning() {
        val requests = mutableListOf<List<AgentMessage>>()
        val sessions = mutableListOf<String>()
        val events = mutableListOf<AgentEvent>()
        var executions = 0
        val provider = object : AgentProviderClient by ScriptedProvider(emptyList()) {
            override fun complete(
                request: ProviderRequest,
                runController: AgentRunController,
                onEvent: (ProviderEvent) -> Unit,
            ): ProviderResponse {
                requests += request.messages.toList()
                sessions += request.sessionId
                onEvent(ProviderEvent.RequestStarted)
                return when (requests.size) {
                    1 -> ProviderResponse(
                        assistant(
                            finishReason = "tool_calls",
                            reasoning = "先观察",
                            toolCalls = listOf(toolCall("observe-1", "get_current_context", "{}")),
                        ),
                    )
                    2 -> {
                        onEvent(ProviderEvent.BlockDelta(AssistantBlockKind.THINKING, 0, "失败的思考"))
                        onEvent(ProviderEvent.BlockDelta(AssistantBlockKind.TEXT, 1, "半截回答"))
                        onEvent(ProviderEvent.BlockDelta(AssistantBlockKind.TOOL_CALL, 2, "半截参数"))
                        throw java.net.SocketTimeoutException("timeout")
                    }
                    else -> ProviderResponse(assistant(content = "完成", finishReason = "stop", reasoning = "观察成功"))
                }
            }
        }
        val messages = mutableListOf<AgentMessage>(AgentMessage.userText("开始"))
        val loop = AgentLoop(
            config = modelConfig(),
            messages = messages,
            tools = AgentToolDefinition.fromJsonArray(
                AgentToolCatalog.build(terminalTools = false, browserTools = false),
            ),
            provider = provider,
            toolExecutor = AgentModelClient.ToolExecutor {
                executions++
                AgentModelClient.ToolResult(
                    content = "观察结果",
                    images = listOf(AgentModelClient.ModelImage("data:image/png;base64,dGVzdA==", "image/png", 4)),
                )
            },
            runController = AgentRunController(),
            traceFormatter = AgentTraceFormatter(),
            onEvent = events::add,
            modelRetry = AgentModelRetry { _, _ -> },
            sessionId = "conversation-retry",
        )
        val result = loop.run()
        assertEquals(1, executions)
        assertEquals(3, requests.size)
        assertEquals(List(3) { "conversation-retry" }, sessions)
        assertEquals(requests[1], requests[2])
        assertTrue(requests[2].toString().contains("data:image/png"))
        assertTrue(messages.toString().contains("data:image/png"))
        assertFalse(messages.toString().contains("半截"))
        assertEquals("先观察观察成功", result.reasoningContent)
        assertEquals(listOf(1, 2, 3), events.filterIsInstance<AgentEvent.RoundStarted>().map { it.round })
        assertEquals(2, events.filterIsInstance<AgentEvent.ModelRetryScheduled>().single().round)
        assertEquals(1, events.filterIsInstance<AgentEvent.ToolStarted>().size)
    }

    private class ScriptedProvider(
        private val responses: List<(ProviderRequest, AgentRunController) -> AgentMessage.Assistant>,
    ) : AgentProviderClient {
        constructor(vararg responses: AgentMessage.Assistant) : this(
            responses.map { response -> { _, _ -> response } },
        )

        override val id: String = "scripted"
        override val capabilities: ProviderCapabilities = ProviderCapabilities(
            endpoint = EndpointKind.CHAT_COMPLETIONS,
            toolResultImages = false,
        )

        val requests = mutableListOf<List<AgentMessage>>()
        private var index = 0

        override fun complete(
            request: ProviderRequest,
            runController: AgentRunController,
            onEvent: (ProviderEvent) -> Unit,
        ): ProviderResponse {
            requests += request.messages.toList()
            val response = responses.getOrNull(index)
                ?: error("缺少第 ${index + 1} 个 scripted response")
            index += 1
            return ProviderResponse(response(request, runController))
        }
    }

    private fun modelConfig(): AgentModelClient.ModelConfig =
        AgentModelClient.ModelConfig(
            baseUrl = "https://example.invalid/v1",
            apiKey = "test-key",
            model = "test-model",
            contextWindow = 128_000,
            systemPrompt = "",
            browserTools = false,
        )

    private fun assistant(
        content: String = "",
        finishReason: String,
        toolCalls: List<AgentModelClient.ToolCall> = emptyList(),
        reasoning: String = "",
        refusalExplanation: String? = null,
    ): AgentMessage.Assistant = AgentMessage.assistant(
        content = content,
        reasoningContent = reasoning,
        toolCalls = toolCalls,
        stopReason = AssistantStopReason.fromWireValue(finishReason),
        rawStopReason = finishReason,
        refusalExplanation = refusalExplanation,
    )

    private fun toolCall(
        id: String,
        name: String,
        arguments: String,
    ): AgentModelClient.ToolCall = AgentModelClient.ToolCall(
        id = id,
        name = name,
        argumentsJson = arguments,
    )

    private fun List<AgentMessage>.roleSuffix(count: Int): List<String> =
        takeLast(count).map { message ->
            when (message) {
                is AgentMessage.System -> "system"
                is AgentMessage.User -> "user"
                is AgentMessage.Assistant -> "assistant"
                is AgentMessage.ToolResult -> "tool"
            }
        }

    private fun List<AgentMessage>.fromEnd(offset: Int): AgentMessage =
        this[size - offset]

    @Test
    fun steeringMarksInternalFlagAndOpenAiProjectionStripsIt() {
        val controller = AgentRunController()
        val provider = ScriptedProvider(
            responses = listOf(
                { _, _ ->
                    controller.steer("继续核对日志")
                    assistant(content = "第一阶段", finishReason = "stop")
                },
                { _, _ -> assistant(content = "已完成", finishReason = "stop") },
            ),
        )

        AgentModelClient.complete(
            config = modelConfig(),
            prompt = "开始",
            toolExecutor = AgentModelClient.ToolExecutor { error("不应调用工具") },
            provider = provider,
            runController = controller,
        )

        val steered = provider.requests[1].fromEnd(1) as AgentMessage.User
        assertEquals(AgentUserTurnOrigin.STEERING, steered.origin)
        val projected = OpenAiRequestMessages.forChatCompletions(provider.requests[1])
        assertFalse(projected.toString().contains("STEERING"))
        assertFalse(projected.toString().contains("_eta_steering"))
    }

    @Test
    fun steeringDuringScreenshotObservationStaysBeforeTransientImageForPrefixCache() {
        val controller = AgentRunController()
        val screenshot = AgentModelClient.ModelImage(
            reference = "data:image/png;base64,iVBORw0KGgo=",
            mimeType = "image/png",
            bytes = 8,
            width = 1,
            height = 1,
            source = "screen",
            preserveOriginal = true,
        )
        val provider = ScriptedProvider(
            responses = listOf(
                { _, _ ->
                    assistant(
                        finishReason = "tool_calls",
                        toolCalls = listOf(toolCall("obs_1", "observe_screen", """{"include_screenshot":true}""")),
                    )
                },
                { _, _ ->
                    assistant(
                        finishReason = "tool_calls",
                        toolCalls = listOf(toolCall("tap_1", "tap", """{"x":100,"y":200,"coordinate_space":"normalized"}""")),
                    )
                },
                { _, _ -> assistant(content = "操作完成", finishReason = "stop") },
            ),
        )

        AgentModelClient.complete(
            config = modelConfig(),
            prompt = "帮我看屏幕",
            toolExecutor = AgentModelClient.ToolExecutor { call ->
                if (call.name == "observe_screen") {
                    controller.steer("顺便点一下确认按钮")
                    AgentModelClient.ToolResult(
                        content = """{"ok":true,"observation_id":"o1"}""",
                        images = listOf(screenshot),
                    )
                } else {
                    AgentModelClient.ToolResult(content = """{"ok":true}""")
                }
            },
            provider = provider,
            runController = controller,
        )

        val round2 = provider.requests[1]
        val round3 = provider.requests[2]
        // Round 2 尾部顺序为 [ToolResult, User(OBSERVATION), User(STEERING)]，截图与插话均按 append-only 追加。
        assertTrue(round2.fromEnd(3) is AgentMessage.ToolResult)
        assertEquals(AgentUserTurnOrigin.OBSERVATION, (round2.fromEnd(2) as AgentMessage.User).origin)
        assertEquals(AgentUserTurnOrigin.STEERING, (round2.fromEnd(1) as AgentMessage.User).origin)
        // Round 3 完整保留 Round 2 的整个前缀（包含观察截图与 STEERING），确保跨轮 100% 命中 Prompt Cache。
        assertTrue(round3.size > round2.size)
        for (index in round2.indices) {
            assertEquals(
                "第 $index 条消息前缀应保持稳定以命中缓存",
                round2[index],
                round3[index],
            )
        }
    }

    @Test
    fun toolResultImagesStayRetainedAcrossRoundsForPromptCacheAndMultiPageRecall() {
        val shot1 = AgentModelClient.ModelImage(
            reference = "data:image/jpeg;base64,AA==",
            mimeType = "image/jpeg",
            bytes = 2,
            width = 576,
            height = 1_280,
            source = "screen",
        )
        val shot2 = AgentModelClient.ModelImage(
            reference = "data:image/jpeg;base64,BB==",
            mimeType = "image/jpeg",
            bytes = 2,
            width = 576,
            height = 1_280,
            source = "screen",
        )
        val seenToolImages = mutableListOf<Map<String, List<AgentModelClient.ModelImage>>>()
        var round = 0
        val provider = object : AgentProviderClient {
            override val id: String = "retained-tool-images"
            override val capabilities: ProviderCapabilities = ProviderCapabilities(
                endpoint = EndpointKind.GEMINI_GENERATE_CONTENT,
                toolResultImages = true,
            )

            override fun complete(
                request: ProviderRequest,
                runController: AgentRunController,
                onEvent: (ProviderEvent) -> Unit,
            ): ProviderResponse {
                seenToolImages += request.toolResultImages
                round += 1
                return when (round) {
                    1 -> ProviderResponse(
                        assistant(
                            finishReason = "tool_calls",
                            toolCalls = listOf(toolCall("obs_1", "observe_screen", """{"include_screenshot":true}""")),
                        ),
                    )
                    2 -> ProviderResponse(
                        assistant(
                            finishReason = "tool_calls",
                            toolCalls = listOf(toolCall("obs_2", "observe_screen", """{"include_screenshot":true}""")),
                        ),
                    )
                    else -> ProviderResponse(assistant(content = "对比完成", finishReason = "stop"))
                }
            }
        }

        val result = AgentModelClient.complete(
            config = modelConfig(),
            prompt = "对比两页截图",
            toolExecutor = AgentModelClient.ToolExecutor { call ->
                when (call.id) {
                    "obs_1" -> AgentModelClient.ToolResult("""{"ok":true,"observation_id":"o1"}""", images = listOf(shot1))
                    "obs_2" -> AgentModelClient.ToolResult("""{"ok":true,"observation_id":"o2"}""", images = listOf(shot2))
                    else -> AgentModelClient.ToolResult("""{"ok":true}""")
                }
            },
            provider = provider,
        )

        assertEquals("对比完成", result.content)
        assertEquals(3, seenToolImages.size)
        assertTrue(seenToolImages[0].isEmpty())
        assertEquals(mapOf("obs_1" to listOf(shot1)), seenToolImages[1])
        assertEquals(mapOf("obs_1" to listOf(shot1), "obs_2" to listOf(shot2)), seenToolImages[2])
    }

    @Test
    fun toolCompletionEmitsUpdatedUsageAndToolOnlySteeringPreservesAccumulatedMetrics() {
        val controller = AgentRunController()
        val events = mutableListOf<AgentEvent>()
        var round = 0
        val provider = object : AgentProviderClient {
            override val id: String = "usage-scripted"
            override val capabilities: ProviderCapabilities = ProviderCapabilities(
                endpoint = EndpointKind.CHAT_COMPLETIONS,
                toolResultImages = false,
            )

            override fun complete(
                request: ProviderRequest,
                runController: AgentRunController,
                onEvent: (ProviderEvent) -> Unit,
            ): ProviderResponse {
                round += 1
                return if (round == 1) {
                    onEvent(
                        ProviderEvent.Usage(
                            usage = io.github.mangi.eta.agent.runtime.AgentTokenUsage(
                                contextTokens = 2_000,
                                inputTokens = 1_800,
                                outputTokens = 200,
                            ),
                            contextInputTokens = 1_800,
                        ),
                    )
                    ProviderResponse(
                        assistant(
                            finishReason = "tool_calls",
                            toolCalls = listOf(toolCall("call_1", "observe_screen", """{"include_screenshot":false}""")),
                        ),
                    )
                } else {
                    onEvent(
                        ProviderEvent.Usage(
                            usage = io.github.mangi.eta.agent.runtime.AgentTokenUsage(
                                contextTokens = 3_000,
                                inputTokens = 2_700,
                                outputTokens = 300,
                            ),
                            contextInputTokens = 2_700,
                        ),
                    )
                    ProviderResponse(assistant(content = "已完成", finishReason = "stop"))
                }
            }
        }

        AgentModelClient.complete(
            config = modelConfig(),
            prompt = "先查屏幕",
            toolExecutor = AgentModelClient.ToolExecutor {
                Thread.sleep(5L)
                controller.steer("继续收尾")
                AgentModelClient.ToolResult(content = """{"ok":true}""")
            },
            provider = provider,
            runController = controller,
            onEvent = { events += it },
        )

        val round1Usages = events.filterIsInstance<AgentEvent.UsageReceived>().filter { it.round == 1 }
        // 第 1 步先在模型返回后发一次，工具结束后再补发一次带 toolMs 的 UsageReceived。
        assertEquals(2, round1Usages.size)
        assertTrue((round1Usages.last().usage.toolMs ?: 0L) > 0L)

        // 第 1 步无正文气泡，Steering 不应清零累计；第 2 步累计 2 步、输入 4500、输出 500。
        val finalUsage = events.filterIsInstance<AgentEvent.UsageReceived>().last().usage
        assertEquals(2, finalUsage.stepCount)
        assertEquals(4_500, finalUsage.inputTokens)
        assertEquals(500, finalUsage.outputTokens)
        assertEquals(3_000, finalUsage.contextTokens)
        assertTrue((finalUsage.toolMs ?: 0L) > 0L)
    }

    private fun toolEnum(
        tools: List<AgentToolDefinition>,
        toolName: String,
        property: String,
    ): Set<String> {
        val tool = tools.firstOrNull { it.name == toolName } ?: return emptySet()
        val array = tool.parametersObject()
            .optJSONObject("properties")
            ?.optJSONObject(property)
            ?.optJSONArray("enum")
            ?: return emptySet()
        return (0 until array.length()).mapTo(linkedSetOf()) { array.getString(it) }
    }
}
