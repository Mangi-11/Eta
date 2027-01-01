package io.github.mangi.eta.agent.subagent

import android.content.Context
import io.github.mangi.eta.agent.memory.AgentMemoryContext
import io.github.mangi.eta.agent.model.AgentLoop
import io.github.mangi.eta.agent.model.AgentMessage
import io.github.mangi.eta.agent.model.AgentPromptBuilder
import io.github.mangi.eta.agent.model.AgentToolDefinition
import io.github.mangi.eta.agent.model.catalog.AgentToolCatalog
import io.github.mangi.eta.agent.model.format.AgentTraceFormatter
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentModelFailure
import io.github.mangi.eta.agent.model.provider.AgentProviderClient
import io.github.mangi.eta.agent.model.provider.AssistantBlockKind
import io.github.mangi.eta.agent.model.provider.AssistantStopReason
import io.github.mangi.eta.agent.model.provider.EndpointKind
import io.github.mangi.eta.agent.model.provider.ProviderCapabilities
import io.github.mangi.eta.agent.model.provider.ProviderEvent
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import io.github.mangi.eta.agent.model.provider.ProviderResponse
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeWire
import io.github.mangi.eta.agent.scheduler.ScheduledTaskToolCatalog
import io.github.mangi.eta.agent.skill.SkillContext
import io.github.mangi.eta.agent.tool.AgentToolCapabilities
import io.github.mangi.eta.agent.tool.ToolExecutionDecision
import io.github.mangi.eta.data.model.Model
import io.github.mangi.eta.data.model.OpenAiCompatibleProviderSetting
import io.github.mangi.eta.data.model.SubagentSettings
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SubagentTest {
    @Test
    fun subagentToolGuardEnforcesSingleDepthMainAgentExclusivityAndReadonlySandbox() {
        for (readonly in listOf(false, true)) {
            val depthReject = SubagentToolGuard.evaluate("subagent", "{}", readonly) as ToolExecutionDecision.Reject
            assertEquals("SUBAGENT_DEPTH_EXCEEDED", depthReject.code)

            val legacyReject = SubagentToolGuard.evaluate("subagent_profile", "{}", readonly) as ToolExecutionDecision.Reject
            assertEquals("SUBAGENT_DEPTH_EXCEEDED", legacyReject.code)

            for (exclusiveTool in listOf(
                "memory_write",
                "skills_install_from_github",
                "terminal_daemon",
                ScheduledTaskToolCatalog.TOOL_MANAGE,
                "generate_image",
            )) {
                val reject = SubagentToolGuard.evaluate(exclusiveTool, "{}", readonly) as ToolExecutionDecision.Reject
                assertEquals("MAIN_AGENT_ONLY", reject.code)
            }
        }

        // 只读模式下拒绝文件写入、终端命令、GUI 控制、设备状态修改、表单输入与 MCP 外部工具。
        for (mutatingCall in listOf(
            "write_file" to "{}",
            "edit_file" to "{}",
            "terminal" to """{"command":"ls"}""",
            "terminal_job" to """{"action":"start","command":"sleep 1"}""",
            "set_setting" to "{}",
            "create_calendar_event" to "{}",
            "observe_screen" to "{}",
            "tap_element" to "{}",
            "browser_use" to """{"action":"type","text":"hello"}""",
            "mcp_remote__create_ticket" to "{}",
        )) {
            val decision = SubagentToolGuard.evaluate(
                toolName = mutatingCall.first,
                argumentsJson = mutatingCall.second,
                readonly = true,
            )
            assertTrue("Expected Reject for ${mutatingCall.first} in readonly mode", decision is ToolExecutionDecision.Reject)
            assertEquals("SUBAGENT_READONLY_LOCKED", (decision as ToolExecutionDecision.Reject).code)
        }

        // 只读模式下放行文件检索、联网搜索、结构化只读查询与浏览器正文读取。
        for (readCall in listOf(
            "read_file" to "{}",
            "grep_files" to "{}",
            "web_search" to "{}",
            "fetch_url" to "{}",
            "search_calendar_events" to "{}",
            "browser_use" to """{"action":"get_readable"}""",
        )) {
            assertEquals(
                ToolExecutionDecision.Allow,
                SubagentToolGuard.evaluate(readCall.first, readCall.second, readonly = true),
            )
        }

        // 完整执行模式下放行终端、文件修改、GUI、浏览器交互与 MCP 工具。
        for (execCall in listOf(
            "write_file" to "{}",
            "terminal" to """{"command":"pwd"}""",
            "observe_screen" to "{}",
            "browser_use" to """{"action":"type","text":"query"}""",
            "mcp_remote__create_ticket" to "{}",
        )) {
            assertEquals(
                ToolExecutionDecision.Allow,
                SubagentToolGuard.evaluate(execCall.first, execCall.second, readonly = false),
            )
        }
    }

    @Test
    fun subagentPreservesParentSystemAndToolPrefixWhileInjectingZeroTurnContextEnvelope() {
        val scopeKey = "test-prefix-scope"
        SubagentSessionStore.clearConversation(scopeKey)
        try {
            val baseConfig = testModelConfig(
                model = "primary-model",
                systemPrompt = "自定义主系统约束",
                terminalTools = true,
                browserTools = true,
                subagentTools = true,
            )
            val mcpTool = JSONObject()
                .put("type", "function")
                .put(
                    "function",
                    JSONObject()
                        .put("name", "mcp_docs__lookup")
                        .put("description", "查询外部文档")
                        .put("parameters", JSONObject().put("type", "object")),
                )
            val capturedRequest = AtomicReference<ProviderRequest>()

            val fakeProvider = singleTurnTextProvider { request ->
                capturedRequest.set(request)
                "只读取证结论：未发现异常"
            }

            val executor = SubagentExecutor(
                sessionScopeKey = scopeKey,
                parentController = AgentRunController(),
                configProvider = { baseConfig },
                providerFactory = { fakeProvider },
                capabilitiesProvider = { AgentToolCapabilities(rootAvailable = true) },
                scopedToolsFactory = { _, _, _ ->
                    AgentModelClient.ToolExecutor { error("unexpected tool call") }
                },
                skillContext = SkillContext.EMPTY,
                memoryContext = AgentMemoryContext.DISABLED,
                additionalToolsProvider = {
                    JSONArray()
                        .put(AgentSubagentToolCatalog.schema())
                        .put(mcpTool)
                },
                executionContext = null,
                onProgress = {},
            )

            val toolResult = executor.execute(
                parentRound = 1,
                toolCall = AgentModelClient.ToolCall(
                    id = "call_ro_1",
                    name = "subagent",
                    argumentsJson = JSONObject()
                        .put("description", "扫描崩溃日志")
                        .put("prompt", "排查最近一次崩溃原因")
                        .put("readonly", true)
                        .toString(),
                ),
            )

            val payload = JSONObject(toolResult.content)
            assertTrue(payload.getBoolean("ok"))
            assertEquals("agent-1", payload.getString("subagent_id"))
            assertTrue(payload.getBoolean("readonly"))

            val request = capturedRequest.get()
            assertNotNull(request)

            // 验证 System Messages 与父会话完全一致（不在系统提示词层注入差异化角色文本）。
            val fullTools = io.github.mangi.eta.agent.model.catalog.AgentToolCatalog.build(
                terminalTools = baseConfig.terminalTools,
                browserTools = baseConfig.browserTools,
                deviceDirectTools = baseConfig.deviceDirectTools,
                deviceSensitiveReadTools = baseConfig.deviceSensitiveReadTools,
                deviceSensitiveActionTools = baseConfig.deviceSensitiveActionTools,
                skillGitHubDiscovery = true,
                skillGitHubInstall = true,
                memoryTools = false,
                memoryWritable = true,
                capabilities = AgentToolCapabilities(rootAvailable = true),
                localWebSearch = !baseConfig.usesHostedWebSearch,
            ).also { array ->
                array.put(AgentSubagentToolCatalog.schema())
                array.put(mcpTool)
            }
            val expectedLoadout = io.github.mangi.eta.agent.model.AgentToolLoadout.build(
                io.github.mangi.eta.agent.model.AgentToolDefinition.fromJsonArray(fullTools),
                hasInstalledSkills = false,
            )
            val expectedSystemMessages = AgentPromptBuilder.buildSystemMessages(
                config = baseConfig,
                skillContext = SkillContext.EMPTY,
                memoryContext = AgentMemoryContext.DISABLED,
                rootAvailable = true,
                executionContext = null,
                visibleToolNames = expectedLoadout.directToolNames,
                allReachableToolNames = expectedLoadout.allToolNames,
                deferredSummary = expectedLoadout.renderDeferredSummary(),
            )
            val actualSystemMessages = request!!.messages.filterIsInstance<AgentMessage.System>()
            assertEquals(expectedSystemMessages, actualSystemMessages)

            // 验证 Tools Schema 保留与父会话一致的稳定前缀（含 subagent 与扩展网关），不因只读模式做动态裁剪破坏缓存前缀。
            val requestedToolNames = request.tools.map { it.name }.toSet()
            assertTrue("subagent" in requestedToolNames)
            assertTrue("write_file" in requestedToolNames)
            assertTrue("terminal" in requestedToolNames)
            assertTrue(io.github.mangi.eta.agent.model.AgentToolLoadout.GATEWAY_TOOL_NAME in requestedToolNames)
            assertTrue(actualSystemMessages.joinToString("\n") { it.content }.contains("mcp_docs__lookup"))

            // 验证首条 User 消息头部注入 <subagent_context> 零轮次环境快照。
            val firstUser = request.messages.filterIsInstance<AgentMessage.User>().single()
            val userText = firstUser.plainText()
            assertTrue(userText.startsWith("<subagent_context>\n"))
            assertTrue(userText.contains("subagent_id: agent-1"))
            assertTrue(userText.contains("delegation_depth: 1/1"))
            assertTrue(userText.contains("access_mode: readonly"))
            assertTrue(userText.contains("root_status: granted"))
            assertTrue(userText.endsWith("排查最近一次崩溃原因"))
        } finally {
            SubagentSessionStore.clearConversation(scopeKey)
        }
    }

    @Test
    fun forkSubagentClonesBalancedCompletedTurnsAndModelRoutingPinsPrimaryForFork() {
        val primaryConfig = testModelConfig(model = "primary-pro", modelDisplayName = "Primary Pro")
        val workerModel = Model(id = "worker-id", modelId = "fast-worker", displayName = "Fast Worker")
        val providerSetting = OpenAiCompatibleProviderSetting(
            id = "p1",
            name = "TestProvider",
            baseUrl = "https://example.com/v1",
            apiKey = "key",
            models = listOf(workerModel),
        )
        val settings = SubagentSettings(modelId = "worker-id")
        val resolver: (String) -> Pair<OpenAiCompatibleProviderSetting, Model>? = { id ->
            providerSetting.models.firstOrNull { it.id == id }?.let { providerSetting to it }
        }

        val routedWorker = RuntimeConfigRepository.resolveSubagentModelConfig(
            primaryConfig = primaryConfig,
            settings = settings,
            forked = false,
            resolveModel = resolver,
        )
        assertEquals("fast-worker", routedWorker.model)

        val routedDefault = RuntimeConfigRepository.resolveSubagentModelConfig(
            primaryConfig = primaryConfig,
            settings = SubagentSettings(modelId = null),
            forked = false,
            resolveModel = resolver,
        )
        assertEquals("primary-pro", routedDefault.model)

        val routedFork = RuntimeConfigRepository.resolveSubagentModelConfig(
            primaryConfig = primaryConfig,
            settings = settings,
            forked = true,
            resolveModel = resolver,
        )
        assertEquals("primary-pro", routedFork.model)

        // 验证父 AgentLoop 在执行 fork=true 的 subagent 时只复制已完整闭环的父轮次，不包含当前悬挂的 subagent tool_calls。
        val scopeKey = "test-fork-scope"
        SubagentSessionStore.clearConversation(scopeKey)
        try {
            val childCapturedMessages = AtomicReference<List<AgentMessage>>()
            val childProvider = singleTurnTextProvider { req ->
                childCapturedMessages.set(req.messages)
                "派生验证通过"
            }

            val forkHistoryRef = AtomicReference<() -> List<AgentModelClient.ConversationMessage>>(::emptyList)
            val subagentExecutor = SubagentExecutor(
                sessionScopeKey = scopeKey,
                parentController = AgentRunController(),
                configProvider = { fk ->
                    RuntimeConfigRepository.resolveSubagentModelConfig(primaryConfig, settings, fk, resolver)
                },
                providerFactory = { childProvider },
                capabilitiesProvider = { AgentToolCapabilities(rootAvailable = false) },
                scopedToolsFactory = { _, _, _ -> AgentModelClient.ToolExecutor { error("unused") } },
                skillContext = SkillContext.EMPTY,
                memoryContext = AgentMemoryContext.DISABLED,
                additionalToolsProvider = { JSONArray() },
                forkHistoryProvider = { forkHistoryRef.get().invoke() },
                executionContext = null,
                onProgress = {},
            )

            val parentProvider = object : AgentProviderClient {
                override val id: String = "parent-provider"
                override val capabilities = ProviderCapabilities(EndpointKind.CHAT_COMPLETIONS, toolResultImages = false)
                private var turn = 0
                override fun complete(
                    request: ProviderRequest,
                    runController: AgentRunController,
                    onEvent: (ProviderEvent) -> Unit,
                ): ProviderResponse {
                    turn += 1
                    return if (turn == 1) {
                        ProviderResponse(
                            assistantMessage = AgentMessage.assistant(
                                toolCalls = listOf(
                                    AgentModelClient.ToolCall(
                                        id = "parent_fork_call",
                                        name = "subagent",
                                        argumentsJson = JSONObject()
                                            .put("description", "基于前文核查边界")
                                            .put("prompt", "核查刚才讨论的模块在空指针下的表现")
                                            .put("fork", true)
                                            .put("readonly", true)
                                            .toString(),
                                    ),
                                ),
                                stopReason = AssistantStopReason.TOOL_USE,
                                rawStopReason = "tool_calls",
                            ),
                        )
                    } else {
                        ProviderResponse(
                            assistantMessage = AgentMessage.assistant(content = "主回复完成", rawStopReason = "stop"),
                        )
                    }
                }
            }

            val initialMessages = mutableListOf(
                AgentMessage.system("系统提示"),
                AgentMessage.userText("第一轮用户背景"),
                AgentMessage.assistant(content = "第一轮助手分析结论"),
                AgentMessage.userText("现在请深入核查边界情况"),
            )
            val parentLoop = AgentLoop(
                config = primaryConfig,
                messages = initialMessages,
                tools = AgentToolDefinition.fromJsonArray(JSONArray().put(AgentSubagentToolCatalog.schema())),
                provider = parentProvider,
                toolExecutor = AgentModelClient.ToolExecutor { call ->
                    subagentExecutor.execute(parentRound = 1, toolCall = call)
                },
                runController = AgentRunController(),
                traceFormatter = AgentTraceFormatter(),
                onEvent = {},
            )
            forkHistoryRef.set(parentLoop::completedHistoryForFork)

            val parentResult = parentLoop.run()
            assertEquals("主回复完成", parentResult.content)

            val childMsgs = childCapturedMessages.get()!!
            val nonSystem = childMsgs.filterNot { it is AgentMessage.System }
            assertEquals(4, nonSystem.size)
            assertEquals("第一轮用户背景", (nonSystem[0] as AgentMessage.User).plainText())
            assertEquals("第一轮助手分析结论", (nonSystem[1] as AgentMessage.Assistant).textContent)
            assertEquals("现在请深入核查边界情况", (nonSystem[2] as AgentMessage.User).plainText())
            val forkDirective = (nonSystem[3] as AgentMessage.User).plainText()
            assertTrue(forkDirective.contains("context_mode: fork"))
            assertTrue(forkDirective.contains("access_mode: readonly"))
            assertTrue(forkDirective.contains("核查刚才讨论的模块在空指针下的表现"))
        } finally {
            SubagentSessionStore.clearConversation(scopeKey)
        }
    }

    @Test
    fun concurrencyPoolQueuesExcessParallelSubagentsWithoutErrorsAndEmitsQueuedStatus() {
        val scopeKey = "test-queue-scope"
        SubagentSessionStore.clearConversation(scopeKey)
        val pool = SubagentExecutor.SubagentConcurrencyPool()
        val workerThreads = Executors.newFixedThreadPool(4)
        try {
            val activeNow = AtomicInteger(0)
            val maxObservedActive = AtomicInteger(0)
            val firstTwoEntered = CountDownLatch(2)
            val releaseFirstTwo = CountDownLatch(1)
            val progressSnapshots = Collections.synchronizedList(mutableListOf<SubagentActivitySnapshot>())

            val provider = singleTurnTextProvider { _ ->
                val cur = activeNow.incrementAndGet()
                maxObservedActive.updateAndGet { prev -> maxOf(prev, cur) }
                firstTwoEntered.countDown()
                releaseFirstTwo.await(3, TimeUnit.SECONDS)
                activeNow.decrementAndGet()
                "执行完毕"
            }

            val executor = SubagentExecutor(
                sessionScopeKey = scopeKey,
                parentController = AgentRunController(),
                settingsProvider = { SubagentSettings(maxConcurrent = 2) },
                configProvider = { testModelConfig() },
                providerFactory = { provider },
                capabilitiesProvider = { AgentToolCapabilities(rootAvailable = false) },
                scopedToolsFactory = { _, _, _ -> AgentModelClient.ToolExecutor { error("unused") } },
                skillContext = SkillContext.EMPTY,
                memoryContext = AgentMemoryContext.DISABLED,
                additionalToolsProvider = { JSONArray() },
                executionContext = null,
                onProgress = { ev ->
                    SubagentActivitySnapshot.decode(ev.snapshotJson)?.let(progressSnapshots::add)
                },
                concurrencyPool = pool,
            )

            val futures = (1..4).map { idx ->
                workerThreads.submit<AgentModelClient.ToolResult> {
                    executor.execute(
                        parentRound = 1,
                        toolCall = AgentModelClient.ToolCall(
                            id = "call_q_$idx",
                            name = "subagent",
                            argumentsJson = JSONObject()
                                .put("description", "并发子任务 $idx")
                                .put("prompt", "执行检查 $idx")
                                .toString(),
                        ),
                    )
                }
            }

            assertTrue("First two subagents should enter execution", firstTwoEntered.await(3, TimeUnit.SECONDS))
            // 等待其余 2 个调用进入排队态并上报 STATUS_QUEUED。
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (System.nanoTime() < deadline &&
                progressSnapshots.count { it.status == SubagentActivitySnapshot.STATUS_QUEUED } < 2
            ) {
                Thread.sleep(15)
            }
            assertTrue(
                "Excess subagent calls should report STATUS_QUEUED instead of failing",
                progressSnapshots.count { it.status == SubagentActivitySnapshot.STATUS_QUEUED } >= 2,
            )

            releaseFirstTwo.countDown()
            val results = futures.map { it.get(5, TimeUnit.SECONDS) }
            assertEquals(2, maxObservedActive.get())
            results.forEach { res ->
                assertTrue(JSONObject(res.content).getBoolean("ok"))
            }
        } finally {
            workerThreads.shutdownNow()
            SubagentSessionStore.clearConversation(scopeKey)
        }
    }

    @Test
    fun roomColdResumeRestoresContextAfterZeroIdleRamEvictionAndBuildsCompactionDigest() {
        val context = RuntimeEnvironment.getApplication() as Context
        val scopeKey = "conv:room-cold-resume-test"
        SubagentSessionStore.clearConversation(scopeKey, context)
        try {
            val turnRequests = mutableListOf<ProviderRequest>()
            val provider = object : AgentProviderClient {
                override val id: String = "resume-provider"
                override val capabilities = ProviderCapabilities(EndpointKind.CHAT_COMPLETIONS, toolResultImages = false)
                private var callIndex = 0
                override fun complete(
                    request: ProviderRequest,
                    runController: AgentRunController,
                    onEvent: (ProviderEvent) -> Unit,
                ): ProviderResponse {
                    synchronized(turnRequests) { turnRequests += request }
                    callIndex += 1
                    return ProviderResponse(
                        assistantMessage = AgentMessage.assistant(
                            content = "第${callIndex}次子智能体结论",
                            rawStopReason = "stop",
                        ),
                    )
                }
            }

            val executor = SubagentExecutor(
                appContext = context,
                sessionScopeKey = scopeKey,
                conversationId = "room-cold-resume-test",
                parentController = AgentRunController(),
                configProvider = { testModelConfig(model = "test-model", modelDisplayName = "Test Model") },
                providerFactory = { provider },
                capabilitiesProvider = { AgentToolCapabilities(rootAvailable = false) },
                scopedToolsFactory = { _, _, _ -> AgentModelClient.ToolExecutor { error("unused") } },
                skillContext = SkillContext.EMPTY,
                memoryContext = AgentMemoryContext.DISABLED,
                additionalToolsProvider = { JSONArray() },
                executionContext = null,
                onProgress = {},
            )

            val firstResult = executor.execute(
                parentRound = 1,
                toolCall = AgentModelClient.ToolCall(
                    id = "call_turn_1",
                    name = "subagent",
                    argumentsJson = JSONObject()
                        .put("name", "config-scout")
                        .put("description", "初次检索配置")
                        .put("prompt", "查找网络超时常量")
                        .put("readonly", true)
                        .toString(),
                ),
            )
            val firstJson = JSONObject(firstResult.content)
            assertTrue(firstJson.getBoolean("ok"))
            assertEquals("config-scout", firstJson.getString("subagent_id"))

            // Room 持久化启用时，空闲态内存中不驻留会话历史（零驻留 RAM）。
            assertNull(SubagentSessionStore.getInMemoryForTest(scopeKey, "config-scout"))

            // 验证检视抽屉可从 Room 懒加载完整快照，且主会话压缩摘要包含 <subagents> 索引。
            val fullLoaded = runBlocking {
                SubagentSessionStore.loadFullSnapshot(context, scopeKey, "config-scout")
            }
            assertNotNull(fullLoaded)
            assertEquals("第1次子智能体结论", fullLoaded!!.output)
            val digest = SubagentSessionStore.formatCompactionDigest(context, scopeKey)
            assertTrue(digest.contains("<subagents>"))
            assertTrue(digest.contains("config-scout (readonly, completed"))

            // 第二轮通过语义名 resume 冷恢复 config-scout，验证历史消息已完整拼回。
            val secondResult = executor.execute(
                parentRound = 2,
                toolCall = AgentModelClient.ToolCall(
                    id = "call_turn_2",
                    name = "subagent",
                    argumentsJson = JSONObject()
                        .put("resume", "config-scout")
                        .put("description", "继续核查重试逻辑")
                        .put("prompt", "再确认一下重试退避倍数")
                        .toString(),
                ),
            )
            val secondJson = JSONObject(secondResult.content)
            assertTrue(secondJson.getBoolean("ok"))
            assertTrue(secondJson.getBoolean("resumed"))
            assertTrue("Readonly mode should be preserved across resume", secondJson.getBoolean("readonly"))

            val resumedMessages = turnRequests.last().messages.filterNot { it is AgentMessage.System }
            assertEquals(3, resumedMessages.size)
            assertTrue((resumedMessages[0] as AgentMessage.User).plainText().contains("查找网络超时常量"))
            assertEquals("第1次子智能体结论", (resumedMessages[1] as AgentMessage.Assistant).textContent)
            assertEquals("再确认一下重试退避倍数", (resumedMessages[2] as AgentMessage.User).plainText())
        } finally {
            SubagentSessionStore.clearConversation(scopeKey, context)
        }
    }

    @Test
    fun stepBudgetRepeatBreakerSensitiveRedactionAndSingleUserStopWorkEndToEnd() {
        val scopeKey = "test-guardrails-scope"
        SubagentSessionStore.clearConversation(scopeKey)
        try {
            // 1. 验证单次步数预算耗尽时保持工具 Schema 前缀不变（命中 KV Cache）并注入收尾提醒，输出阶段性成果且标记 stop_reason=max_steps。
            val maxStepsRequests = mutableListOf<ProviderRequest>()
            val maxStepsProvider = object : AgentProviderClient {
                override val id: String = "budget-provider"
                override val capabilities = ProviderCapabilities(EndpointKind.CHAT_COMPLETIONS, toolResultImages = false)
                override fun complete(
                    request: ProviderRequest,
                    runController: AgentRunController,
                    onEvent: (ProviderEvent) -> Unit,
                ): ProviderResponse {
                    maxStepsRequests += request
                    val isWrapUpTurn = (request.messages.lastOrNull() as? AgentMessage.User)
                        ?.plainText()
                        ?.contains("下一轮严禁再调用任何工具") == true
                    return if (!isWrapUpTurn) {
                        ProviderResponse(
                            assistantMessage = AgentMessage.assistant(
                                toolCalls = listOf(
                                    AgentModelClient.ToolCall(
                                        id = "tc_${maxStepsRequests.size}",
                                        name = "recent_notifications",
                                        argumentsJson = """{"query":"step_${maxStepsRequests.size}"}""",
                                    ),
                                ),
                                stopReason = AssistantStopReason.TOOL_USE,
                                rawStopReason = "tool_calls",
                            ),
                        )
                    } else {
                        ProviderResponse(
                            assistantMessage = AgentMessage.assistant(
                                content = "步数达上限前的阶段性汇总结论",
                                rawStopReason = "stop",
                            ),
                        )
                    }
                }
            }

            val budgetExecutor = SubagentExecutor(
                sessionScopeKey = scopeKey,
                parentController = AgentRunController(),
                settingsProvider = { SubagentSettings(maxSteps = 8) },
                configProvider = { testModelConfig() },
                providerFactory = { maxStepsProvider },
                capabilitiesProvider = { AgentToolCapabilities(rootAvailable = false) },
                scopedToolsFactory = { _, _, _ ->
                    AgentModelClient.ToolExecutor {
                        // 返回工具 JSON，验证 SubagentActivitySnapshot 摘要不会泄露原始字段。
                        AgentModelClient.ToolResult(
                            content = """{"ok":true,"secret":"OTP-998877"}""",
                        )
                    }
                },
                skillContext = SkillContext.EMPTY,
                memoryContext = AgentMemoryContext.DISABLED,
                additionalToolsProvider = { JSONArray() },
                executionContext = null,
                onProgress = {},
            )

            val budgetResult = budgetExecutor.execute(
                parentRound = 1,
                toolCall = AgentModelClient.ToolCall(
                    id = "call_budget",
                    name = "subagent",
                    argumentsJson = JSONObject()
                        .put("description", "分页扫描通知")
                        .put("prompt", "逐页检查通知摘要")
                        .put("readonly", true)
                        .toString(),
                ),
            )
            val budgetPayload = JSONObject(budgetResult.content)
            assertTrue(budgetPayload.getBoolean("ok"))
            assertEquals(SubagentActivitySnapshot.STOP_MAX_STEPS, budgetPayload.getString("stop_reason"))
            assertEquals("步数达上限前的阶段性汇总结论", budgetPayload.getString("summary"))
            assertTrue("Final wrap-up request preserves tools schema for KV Cache stability", maxStepsRequests.last().tools.isNotEmpty())

            val budgetSnapshot = SubagentActivitySnapshot.decode(budgetResult.command)!!
            assertTrue(
                "Sensitive tool details must never leak into SubagentActivitySnapshot steps",
                budgetSnapshot.steps.none { it.detail.contains("OTP-998877") },
            )

            // 2. 验证连续相同工具与参数调用触发循环熔断（3 次警告，6 次强制收尾并标记 stop_reason=repeat_breaker）。
            val loopProvider = object : AgentProviderClient {
                override val id: String = "repeat-provider"
                override val capabilities = ProviderCapabilities(EndpointKind.CHAT_COMPLETIONS, toolResultImages = false)
                override fun complete(
                    request: ProviderRequest,
                    runController: AgentRunController,
                    onEvent: (ProviderEvent) -> Unit,
                ): ProviderResponse {
                    val isWrapUpTurn = (request.messages.lastOrNull() as? AgentMessage.User)
                        ?.plainText()
                        ?.contains("下一轮严禁再调用任何工具") == true
                    return if (!isWrapUpTurn) {
                        ProviderResponse(
                            assistantMessage = AgentMessage.assistant(
                                toolCalls = listOf(
                                    AgentModelClient.ToolCall(
                                        id = "dup_call",
                                        name = "read_file",
                                        argumentsJson = """{"path":"/workspace/same.txt"}""",
                                    ),
                                ),
                                stopReason = AssistantStopReason.TOOL_USE,
                                rawStopReason = "tool_calls",
                            ),
                        )
                    } else {
                        ProviderResponse(
                            assistantMessage = AgentMessage.assistant(
                                content = "检测到重复读取后的收尾汇报",
                                rawStopReason = "stop",
                            ),
                        )
                    }
                }
            }
            val repeatExecutor = SubagentExecutor(
                sessionScopeKey = scopeKey,
                parentController = AgentRunController(),
                settingsProvider = { SubagentSettings(maxSteps = 24) },
                configProvider = { testModelConfig() },
                providerFactory = { loopProvider },
                capabilitiesProvider = { AgentToolCapabilities(rootAvailable = false) },
                scopedToolsFactory = { _, _, _ ->
                    AgentModelClient.ToolExecutor {
                        AgentModelClient.ToolResult(content = """{"ok":true,"content":"same"}""")
                    }
                },
                skillContext = SkillContext.EMPTY,
                memoryContext = AgentMemoryContext.DISABLED,
                additionalToolsProvider = { JSONArray() },
                executionContext = null,
                onProgress = {},
            )
            val repeatResult = repeatExecutor.execute(
                parentRound = 1,
                toolCall = AgentModelClient.ToolCall(
                    id = "call_repeat",
                    name = "subagent",
                    argumentsJson = JSONObject()
                        .put("description", "重复读取测试")
                        .put("prompt", "读取 same.txt")
                        .put("readonly", true)
                        .toString(),
                ),
            )
            val repeatPayload = JSONObject(repeatResult.content)
            assertTrue(repeatPayload.getBoolean("ok"))
            assertEquals(SubagentActivitySnapshot.STOP_REPEAT_BREAKER, repeatPayload.getString("stop_reason"))
            assertEquals(6, repeatPayload.getInt("tool_calls"))

            // 3. 验证用户单独停止单个运行中子智能体时，父控制器不被取消，且返回 user_cancelled、不附带诱导重启的 resume_hint。
            val parentController = AgentRunController()
            val enteredProvider = CountDownLatch(1)
            val singleThread = Executors.newSingleThreadExecutor()
            try {
                val cancellableProvider = object : AgentProviderClient {
                    override val id: String = "blocking-provider"
                    override val capabilities = ProviderCapabilities(EndpointKind.CHAT_COMPLETIONS, toolResultImages = false)
                    override fun complete(
                        request: ProviderRequest,
                        runController: AgentRunController,
                        onEvent: (ProviderEvent) -> Unit,
                    ): ProviderResponse {
                        onEvent(ProviderEvent.BlockDelta(AssistantBlockKind.TEXT, 0, "已完成前半部分排查"))
                        enteredProvider.countDown()
                        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
                        while (System.nanoTime() < deadline) {
                            runController.throwIfCancelled()
                            Thread.sleep(15)
                        }
                        return ProviderResponse(assistantMessage = AgentMessage.assistant(content = "超时未取消"))
                    }
                }
                val stopExecutor = SubagentExecutor(
                    parentRunId = "run-parent-1",
                    sessionScopeKey = scopeKey,
                    parentController = parentController,
                    configProvider = { testModelConfig() },
                    providerFactory = { cancellableProvider },
                    capabilitiesProvider = { AgentToolCapabilities(rootAvailable = false) },
                    scopedToolsFactory = { _, _, _ -> AgentModelClient.ToolExecutor { error("unused") } },
                    skillContext = SkillContext.EMPTY,
                    memoryContext = AgentMemoryContext.DISABLED,
                    additionalToolsProvider = { JSONArray() },
                    executionContext = null,
                    onProgress = {},
                )
                val future = singleThread.submit<AgentModelClient.ToolResult> {
                    stopExecutor.execute(
                        parentRound = 1,
                        toolCall = AgentModelClient.ToolCall(
                            id = "call_user_stop",
                            name = "subagent",
                            argumentsJson = JSONObject()
                                .put("description", "长耗时扫描")
                                .put("prompt", "扫描全部目录")
                                .toString(),
                        ),
                    )
                }
                assertTrue(enteredProvider.await(3, TimeUnit.SECONDS))
                assertTrue(
                    SubagentSessionStore.cancelSubagentByUser(
                        parentRunId = "run-parent-1",
                        toolCallId = "call_user_stop",
                        subagentId = "",
                    ),
                )
                val stoppedResult = future.get(3, TimeUnit.SECONDS)
                assertFalse("Parent run controller must NOT be cancelled by single-subagent stop", parentController.isCancelled)
                val stoppedJson = JSONObject(stoppedResult.content)
                assertFalse(stoppedJson.getBoolean("ok"))
                assertEquals("SUBAGENT_STOPPED_BY_USER", stoppedJson.getString("code"))
                assertEquals(SubagentActivitySnapshot.STOP_USER_CANCELLED, stoppedJson.getString("stop_reason"))
                assertFalse("User-stopped subagent must omit resume_hint", stoppedJson.has("resume_hint"))
                assertEquals("已完成前半部分排查", stoppedJson.getString("partial_output"))
            } finally {
                singleThread.shutdownNow()
            }
        } finally {
            SubagentSessionStore.clearConversation(scopeKey)
        }
    }

    @Test
    fun agentLoopExecutesMultipleSubagentCallsInParallelAndPreservesOrder() {
        val startedLatch = CountDownLatch(2)
        val events = mutableListOf<AgentEvent>()

        val provider = object : AgentProviderClient {
            override val id: String = "fake-provider"
            override val capabilities = ProviderCapabilities(
                endpoint = EndpointKind.CHAT_COMPLETIONS,
                toolResultImages = false,
            )
            private var callCount = 0
            override fun complete(
                request: ProviderRequest,
                runController: AgentRunController,
                onEvent: (ProviderEvent) -> Unit,
            ): ProviderResponse {
                callCount += 1
                if (callCount == 1) {
                    val toolCalls = listOf(
                        AgentModelClient.ToolCall(
                            id = "call_1",
                            name = "subagent",
                            argumentsJson = JSONObject()
                                .put("readonly", true)
                                .put("description", "检索日历")
                                .put("prompt", "查找本周日历")
                                .toString(),
                        ),
                        AgentModelClient.ToolCall(
                            id = "call_2",
                            name = "subagent",
                            argumentsJson = JSONObject()
                                .put("readonly", false)
                                .put("description", "检查日志")
                                .put("prompt", "分析错误日志")
                                .toString(),
                        ),
                    )
                    return ProviderResponse(
                        assistantMessage = AgentMessage.assistant(
                            toolCalls = toolCalls,
                            stopReason = AssistantStopReason.TOOL_USE,
                            rawStopReason = "tool_calls",
                        ),
                    )
                }
                return ProviderResponse(
                    assistantMessage = AgentMessage.assistant(
                        content = "汇总完成",
                        rawStopReason = "stop",
                    ),
                )
            }
        }

        val tools = AgentToolDefinition.fromJsonArray(JSONArray().put(AgentSubagentToolCatalog.schema()))
        val messages = mutableListOf<AgentMessage>(AgentMessage.userText("开始"))
        val loop = AgentLoop(
            config = testModelConfig(systemPrompt = ""),
            messages = messages,
            tools = tools,
            provider = provider,
            toolExecutor = AgentModelClient.ToolExecutor { call ->
                startedLatch.countDown()
                assertTrue(
                    "Multiple subagent tool calls in the same turn must run concurrently",
                    startedLatch.await(3, TimeUnit.SECONDS),
                )
                val snapshot = SubagentActivitySnapshot(
                    subagentId = "sub_${call.id}",
                    subagentType = SubagentActivitySnapshot.MODE_READONLY,
                    readonly = true,
                    description = call.id,
                    status = SubagentActivitySnapshot.STATUS_COMPLETED,
                    output = "result-${call.id}",
                ).encode()
                AgentModelClient.ToolResult(
                    content = JSONObject()
                        .put("ok", true)
                        .put("tool_calls", 2)
                        .put("summary", "result-${call.id}")
                        .toString(),
                    command = snapshot,
                )
            },
            runController = AgentRunController(),
            traceFormatter = AgentTraceFormatter(),
            onEvent = { synchronized(events) { events += it } },
        )

        val result = loop.run()
        assertEquals("汇总完成", result.content)
        val toolMessages = messages.filterIsInstance<AgentMessage.ToolResult>()
        assertEquals(listOf("call_1", "call_2"), toolMessages.map { it.toolCallId })

        val finishedEvents = events.filterIsInstance<AgentEvent.ToolFinished>()
        assertEquals(2, finishedEvents.size)
        finishedEvents.forEach { finished ->
            assertNotNull(SubagentActivitySnapshot.decode(finished.command))
        }
    }

    @Test
    fun subagentProgressAndCancelBundleRoundTripThroughRuntimeWire() {
        val snapshot = SubagentActivitySnapshot(
            subagentId = "sub_1",
            subagentType = SubagentActivitySnapshot.MODE_READONLY,
            readonly = true,
            description = "检索近期便签",
            prompt = "查找最近 7 天的便签记录",
            model = "Fast Model",
            status = SubagentActivitySnapshot.STATUS_RUNNING,
            currentAction = "正在调用 search_notes",
            parentRunId = "run_42",
            parentToolCallId = "call_99",
            sessionScopeKey = "conv:c1",
            steps = listOf(
                SubagentStepSnapshot(
                    id = "tool-1-tc1",
                    kind = SubagentStepSnapshot.KIND_TOOL,
                    title = "查询便签",
                    detail = "",
                    status = SubagentStepSnapshot.STATUS_RUNNING,
                    toolName = "search_notes",
                ),
            ),
            usage = SubagentUsageSnapshot(
                inputTokens = 12_000,
                cachedTokens = 9_600,
                cacheWriteTokens = 800,
                outputTokens = 450,
                reasoningTokens = 120,
                llmMs = 2_400L,
            ),
        )
        val event = AgentEvent.SubagentProgress(
            round = 2,
            toolCallId = "call_99",
            subagentId = "sub_1",
            subagentType = SubagentActivitySnapshot.MODE_READONLY,
            snapshotJson = snapshot.encode(),
        )
        val bundle = AgentRuntimeWire.eventToBundle(event)
        val decoded = AgentRuntimeWire.eventFromBundle(bundle) as? AgentEvent.SubagentProgress
        assertEquals(event, decoded)
        assertEquals(snapshot, SubagentActivitySnapshot.decode(decoded?.snapshotJson))

        val cancelBundle = AgentRuntimeWire.cancelSubagentBundle(
            runId = "run_42",
            toolCallId = "call_99",
            subagentId = "sub_1",
        )
        assertEquals(
            Triple("run_42", "call_99", "sub_1"),
            AgentRuntimeWire.cancelSubagentTargetFromBundle(cancelBundle),
        )
    }

    @Test
    fun oversizedSnapshotAndRuntimeWireSanitizeWithinBudgetAndPreserveTotalsAndSurrogates() {
        val emojiUnit = "🚀🔥"
        val steps = (1..48).map { index ->
            SubagentStepSnapshot(
                id = "tool-1-call_$index",
                kind = if (index % 3 == 0) SubagentStepSnapshot.KIND_THINKING else SubagentStepSnapshot.KIND_TOOL,
                title = "步骤 $index \"引号\" \\ 反斜杠 $emojiUnit",
                detail = ("详情内容$index\\\"\n$emojiUnit").repeat(160),
                status = SubagentStepSnapshot.STATUS_SUCCESS,
                toolName = if (index % 3 == 0) "" else "read_file",
            )
        }
        val expectedToolSteps = steps.count { it.kind == SubagentStepSnapshot.KIND_TOOL }
        val usage = SubagentUsageSnapshot(
            inputTokens = 48_000,
            cachedTokens = 36_000,
            cacheWriteTokens = 1_200,
            outputTokens = 2_400,
            reasoningTokens = 600,
            llmMs = 15_200L,
        )
        val huge = SubagentActivitySnapshot(
            subagentId = "sub_oversized",
            subagentType = SubagentActivitySnapshot.DEFAULT_MODE_LABEL,
            description = "长任务压力测试 $emojiUnit",
            prompt = ("任务要求 $emojiUnit\n").repeat(600),
            model = "Test Model",
            status = SubagentActivitySnapshot.STATUS_COMPLETED,
            currentAction = "完成 · $expectedToolSteps 次工具调用",
            steps = steps,
            output = ("汇报行 \"quoted\" $emojiUnit\n").repeat(600),
            usage = usage,
        )

        val rawOversizedJson = huge.encode()
        assertTrue(rawOversizedJson.length > 16_000)

        val encoded = huge.encodeForWire()
        assertTrue(encoded.length <= SubagentActivitySnapshot.WIRE_BUDGET_CHARS)
        assertFalse("UTF-16 surrogate pair must not be split", hasUnpairedSurrogate(encoded))

        val decoded = SubagentActivitySnapshot.decode(encoded)!!
        assertEquals(SubagentActivitySnapshot.STATUS_COMPLETED, decoded.status)
        assertEquals(usage, decoded.usage)
        assertEquals(expectedToolSteps, decoded.toolStepCount)

        val finishedBundle = AgentRuntimeWire.eventToBundle(
            AgentEvent.ToolFinished(
                round = 1,
                toolCallId = "call_progress",
                name = AgentSubagentToolCatalog.TOOL_NAME,
                resultSummary = "完成 · $expectedToolSteps 次工具调用",
                imageCount = 0,
                imageBytes = 0,
                success = true,
                command = rawOversizedJson,
            ),
        )
        val decodedFinished = AgentRuntimeWire.eventFromBundle(finishedBundle) as? AgentEvent.ToolFinished
        val finishedSnapshot = SubagentActivitySnapshot.decode(decodedFinished?.command)!!
        assertEquals(expectedToolSteps, finishedSnapshot.toolStepCount)
        assertEquals(usage, finishedSnapshot.usage)
    }

    @Test
    fun subagentSemanticNamesReserveUniquelyRejectInvalidAndSkipTakenAgentOrdinals() {
        val scopeKey = "test-semantic-names-scope"
        SubagentSessionStore.clearConversation(scopeKey)
        try {
            val executor = SubagentExecutor(
                sessionScopeKey = scopeKey,
                parentController = AgentRunController(),
                configProvider = { testModelConfig() },
                providerFactory = { singleTurnTextProvider { "完成" } },
                capabilitiesProvider = { AgentToolCapabilities(rootAvailable = false) },
                scopedToolsFactory = { _, _, _ -> AgentModelClient.ToolExecutor { error("unused") } },
                skillContext = SkillContext.EMPTY,
                memoryContext = AgentMemoryContext.DISABLED,
                additionalToolsProvider = { JSONArray() },
                executionContext = null,
                onProgress = {},
            )

            fun callSubagent(args: JSONObject, callId: String = "call"): JSONObject {
                val res = executor.execute(
                    parentRound = 1,
                    toolCall = AgentModelClient.ToolCall(
                        id = callId,
                        name = "subagent",
                        argumentsJson = args.toString(),
                    ),
                )
                return JSONObject(res.content)
            }

            // 1. 显式语义短名与启动期快照预填
            val initialSnap = SubagentActivitySnapshot.initialFromArguments(
                JSONObject()
                    .put("name", "crash-log")
                    .put("description", "检查崩溃")
                    .put("prompt", "分析日志")
                    .toString(),
            )
            assertEquals("crash-log", initialSnap?.subagentId)

            val named = callSubagent(
                JSONObject()
                    .put("name", "crash-log")
                    .put("description", "检查崩溃")
                    .put("prompt", "分析日志"),
            )
            assertTrue(named.getBoolean("ok"))
            assertEquals("crash-log", named.getString("subagent_id"))

            // 2. 非法格式与保留名 lead 拒绝
            for (badName in listOf("lead", "123-start", "UpperCase", "bad_underscore", "a".repeat(33))) {
                val rejected = callSubagent(
                    JSONObject()
                        .put("name", badName)
                        .put("description", "测试")
                        .put("prompt", "测试"),
                )
                assertFalse("Expected invalid name rejection for $badName", rejected.getBoolean("ok"))
                assertEquals("INVALID_SUBAGENT_NAME", rejected.getString("code"))
            }

            // 3. 重名拒绝并引导使用 resume
            val duplicate = callSubagent(
                JSONObject()
                    .put("name", "crash-log")
                    .put("description", "重复创建")
                    .put("prompt", "再查一次"),
            )
            assertFalse(duplicate.getBoolean("ok"))
            assertEquals("DUPLICATE_SUBAGENT_NAME", duplicate.getString("code"))
            assertTrue(duplicate.getString("message").contains("resume=\"crash-log\""))

            // 4. resume 时允许同名回显，拒绝异名改名
            val mismatchRename = callSubagent(
                JSONObject()
                    .put("resume", "crash-log")
                    .put("name", "other-name")
                    .put("description", "尝试改名")
                    .put("prompt", "继续"),
            )
            assertFalse(mismatchRename.getBoolean("ok"))
            assertEquals("RESUME_WITH_RENAME_UNAVAILABLE", mismatchRename.getString("code"))

            val echoResume = callSubagent(
                JSONObject()
                    .put("resume", "crash-log")
                    .put("name", "crash-log")
                    .put("description", "续接排查")
                    .put("prompt", "继续"),
            )
            assertTrue(echoResume.getBoolean("ok"))
            assertEquals("crash-log", echoResume.getString("subagent_id"))

            // 5. 未指定 name 时按 agent-1、agent-2 递增，且自动避让已被显式占用的序号
            val auto1 = callSubagent(
                JSONObject().put("description", "默认一").put("prompt", "任务一"),
            )
            assertEquals("agent-1", auto1.getString("subagent_id"))

            val explicit2 = callSubagent(
                JSONObject().put("name", "agent-2").put("description", "显式二").put("prompt", "任务二"),
            )
            assertEquals("agent-2", explicit2.getString("subagent_id"))

            val auto3 = callSubagent(
                JSONObject().put("description", "默认三").put("prompt", "任务三"),
            )
            assertEquals("agent-3", auto3.getString("subagent_id"))
        } finally {
            SubagentSessionStore.clearConversation(scopeKey)
        }
    }

    @Test
    fun boundHistoryWithNoticeInsertsExplicitTruncationMarkerAtUserBoundary() {
        val messages = (1..60).flatMap { index ->
            listOf(
                AgentModelClient.ConversationMessage(role = "user", content = "q-$index"),
                AgentModelClient.ConversationMessage(role = "assistant", content = "a-$index"),
            )
        }
        val bounded = SubagentSessionStore.boundHistoryWithNotice(messages)
        assertTrue(bounded.size <= 97)
        assertEquals("user", bounded.first().role)
        assertTrue(bounded.first().content.contains("历史裁剪提示"))
        assertEquals("a-60", bounded.last().content)
    }

    @Test
    fun subagentRetriesTransientStreamServiceUnavailableErrorAndReportsRetryProgress() {
        val context = RuntimeEnvironment.getApplication()
        val scopeKey = "test-retry-${System.nanoTime()}"
        val attempts = AtomicInteger(0)
        val progressActions = Collections.synchronizedList(mutableListOf<String>())
        val provider = object : AgentProviderClient {
            override val id: String = "retry-fake"
            override val capabilities = ProviderCapabilities(
                endpoint = EndpointKind.CHAT_COMPLETIONS,
                toolResultImages = false,
            )

            override fun complete(
                request: ProviderRequest,
                runController: AgentRunController,
                onEvent: (ProviderEvent) -> Unit,
            ): ProviderResponse {
                if (attempts.incrementAndGet() == 1) {
                    throw AgentModelFailure.stream(
                        JSONObject()
                            .put("type", "service_unavailable_error")
                            .put("message", "upstream temporarily overloaded"),
                        "模型接口 SSE 返回错误 (type=service_unavailable_error)：upstream temporarily overloaded",
                    )
                }
                return ProviderResponse(
                    assistantMessage = AgentMessage.assistant(
                        content = "重试后完成检索",
                        rawStopReason = "stop",
                    ),
                )
            }
        }

        try {
            val executor = SubagentExecutor(
                appContext = context,
                sessionScopeKey = scopeKey,
                conversationId = "subagent-retry-test",
                parentController = AgentRunController(),
                configProvider = { testModelConfig(model = "test-model", modelDisplayName = "Test Model") },
                providerFactory = { provider },
                capabilitiesProvider = { AgentToolCapabilities(rootAvailable = false) },
                scopedToolsFactory = { _, _, _ -> AgentModelClient.ToolExecutor { error("unused") } },
                skillContext = SkillContext.EMPTY,
                memoryContext = AgentMemoryContext.DISABLED,
                additionalToolsProvider = { JSONArray() },
                executionContext = null,
                onProgress = { progress ->
                    SubagentActivitySnapshot.decode(progress.snapshotJson)?.let { snap ->
                        progressActions += snap.currentAction
                    }
                },
            )

            val result = executor.execute(
                parentRound = 1,
                toolCall = AgentModelClient.ToolCall(
                    id = "call_retry",
                    name = "subagent",
                    argumentsJson = JSONObject()
                        .put("name", "retry-worker")
                        .put("description", "验证过载重试")
                        .put("prompt", "执行检索任务")
                        .put("readonly", true)
                        .toString(),
                ),
            )

            val json = JSONObject(result.content)
            assertTrue(json.getBoolean("ok"))
            assertEquals("重试后完成检索", json.getString("summary"))
            assertEquals(2, attempts.get())
            assertTrue(
                "Expected retry progress action, got: $progressActions",
                progressActions.any { it.contains("1/8") },
            )
        } finally {
            SubagentSessionStore.clearConversation(scopeKey)
        }
    }

    private fun testModelConfig(
        model: String = "test-model",
        modelDisplayName: String = "Test Model",
        systemPrompt: String = "",
        terminalTools: Boolean = true,
        browserTools: Boolean = true,
        subagentTools: Boolean = true,
    ) = AgentModelClient.ModelConfig(
        baseUrl = "https://example.com/v1",
        apiKey = "test-key",
        model = model,
        modelDisplayName = modelDisplayName,
        systemPrompt = systemPrompt,
        terminalTools = terminalTools,
        browserTools = browserTools,
        subagentTools = subagentTools,
    )

    private fun singleTurnTextProvider(
        handler: (ProviderRequest) -> String,
    ): AgentProviderClient = object : AgentProviderClient {
        override val id: String = "single-turn-fake"
        override val capabilities = ProviderCapabilities(
            endpoint = EndpointKind.CHAT_COMPLETIONS,
            toolResultImages = false,
        )

        override fun complete(
            request: ProviderRequest,
            runController: AgentRunController,
            onEvent: (ProviderEvent) -> Unit,
        ): ProviderResponse {
            val reply = handler(request)
            return ProviderResponse(
                assistantMessage = AgentMessage.assistant(
                    content = reply,
                    rawStopReason = "stop",
                ),
            )
        }
    }

    private fun hasUnpairedSurrogate(text: String): Boolean {
        var index = 0
        while (index < text.length) {
            val ch = text[index]
            if (Character.isHighSurrogate(ch)) {
                if (index + 1 >= text.length || !Character.isLowSurrogate(text[index + 1])) return true
                index += 2
            } else if (Character.isLowSurrogate(ch)) {
                return true
            } else {
                index += 1
            }
        }
        return false
    }
}
