package io.github.mangi.eta.agent.subagent

import android.app.Application
import io.github.mangi.eta.agent.mcp.McpRunSnapshot
import io.github.mangi.eta.agent.mcp.McpRunTool
import io.github.mangi.eta.agent.memory.AgentMemoryContext
import io.github.mangi.eta.agent.model.provider.AgentModelFailure
import io.github.mangi.eta.agent.model.provider.ProviderRequestPurpose
import io.github.mangi.eta.agent.runtime.AgentTokenUsage
import io.github.mangi.eta.agent.model.AgentLoop
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentProviderClient
import io.github.mangi.eta.agent.model.catalog.AgentToolCatalog
import io.github.mangi.eta.agent.model.format.AgentTraceFormatter
import io.github.mangi.eta.agent.model.provider.EndpointKind
import io.github.mangi.eta.agent.model.provider.ProviderCapabilities
import io.github.mangi.eta.agent.model.provider.ProviderEvent
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import io.github.mangi.eta.agent.model.provider.ProviderResponse
import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.agent.runtime.AgentRunCancelledException
import io.github.mangi.eta.agent.runtime.AgentConversationRuntimeState
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeWire
import io.github.mangi.eta.agent.skill.SkillContext
import io.github.mangi.eta.agent.tool.AgentToolCapabilities
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.data.model.McpServerSetting
import io.github.mangi.eta.data.model.McpToolDefinition
import io.github.mangi.eta.data.model.ModelReasoningCapabilities
import io.github.mangi.eta.data.model.ReasoningEffort
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class SubagentTest {
    @Test
    fun parentCancellationPreservesEarlierAndPartialChildSessionsAcrossProcessRestore() {
        val key = UUID.randomUUID().toString()
        val completed = executeSubagent(subagentExecutor(key, provider { response() }))
            .getString("subagent_id")
        val controller = AgentRunController()
        val progress = mutableListOf<AgentEvent.SubagentProgress>()
        var persisted = AgentConversationRuntimeState()
        val interrupted = subagentExecutor(key,
            provider { response(toolCall("read_file", id = "partial-read")) },
            AgentModelClient.ToolExecutor {
                controller.cancel()
                controller.throwIfCancelled()
                error("cancelled")
            }, terminalTools = true, parentController = controller,
            onProgress = progress::add, onSessionChanged = {
                persisted = AgentConversationRuntimeState(subagents = SubagentSessionStore.export(key))
            })
        assertThrows(AgentRunCancelledException::class.java) {
            executeSubagent(interrupted, SubagentProfile.TYPE_EXPLORE)
        }
        assertEquals(SubagentActivitySnapshot.STATUS_CANCELLED,
            SubagentActivitySnapshot.decode(progress.last().snapshotJson)!!.status)
        val snapshot = AgentConversationRuntimeState.decode(persisted.encode())
        val partial = snapshot.subagents.single { it.subagentId != completed }
        assertTrue(partial.history.any { it.toolCallId == "partial-read" && it.content.contains("TOOL_INTERRUPTED") })
        assertEquals(1, partial.history.count { it.toolCallId == "partial-read" })
        SubagentSessionStore.clearForTests()
        SubagentSessionStore.restore(key, snapshot.subagents)
        for (id in listOf(completed, partial.subagentId)) {
            assertFalse(session(key, id).running.get())
            val resumed = executeSubagent(subagentExecutor(key, provider { request ->
                if (id == partial.subagentId) assertTrue(request.toolContents().any { it.contains("TOOL_INTERRUPTED") })
                response()
            }), type = null, resume = id)
            assertEquals(id, resumed.getString("subagent_id"))
        }
    }

    private val first = mcpTool("one", "Calendar", "findEvents")
    private val sibling = mcpTool("one", "Calendar", "deleteEvent")
    private val second = mcpTool("two", "Documents", "readDocument")
    private val mcpSnapshot = McpRunSnapshot(listOf(first, sibling, second))

    @Before
    fun setUp() {
        Prefs.initLocal(RuntimeEnvironment.getApplication())
        Prefs.localAgentPreferences()!!.edit().clear().commit()
    }

    @After
    fun tearDown() {
        Prefs.localAgentPreferences()!!.edit().clear().commit()
    }

    @Test
    fun unsupportedEffortIsNormalizedBeforeCallingTheProvider() {
        val ranked = ModelReasoningCapabilities(supportedEfforts = listOf(ReasoningEffort.LOW, ReasoningEffort.HIGH), canDisable = true)
        val cases = listOf(
            Triple(null, ReasoningEffort.HIGH, ReasoningEffort.DEFAULT),
            Triple(ModelReasoningCapabilities(), ReasoningEffort.MAX, ReasoningEffort.DEFAULT),
            Triple(ranked, ReasoningEffort.MAX, ReasoningEffort.HIGH),
            Triple(ranked, ReasoningEffort.MEDIUM, ReasoningEffort.LOW),
            Triple(ranked, ReasoningEffort.LOW, ReasoningEffort.LOW),
            Triple(ranked, ReasoningEffort.OFF, ReasoningEffort.OFF),
            Triple(ranked.copy(mandatory = true), ReasoningEffort.OFF, ReasoningEffort.DEFAULT),
            Triple(ModelReasoningCapabilities(canDisable = true), ReasoningEffort.HIGH, ReasoningEffort.DEFAULT),
        )
        for ((capabilities, requested, expected) in cases) {
            for (explicit in listOf(false, true)) {
                var calls = 0
                val executor = subagentExecutor(UUID.randomUUID().toString(),
                    provider { request ->
                        calls++
                        assertEquals(expected, request.config.reasoningEffort)
                        assertEquals(expected.enablesReasoning, request.config.thinkingEnabled)
                        response()
                    }, configTransform = { it.copy(reasoningCapabilities = capabilities,
                        reasoningEffort = if (explicit) ReasoningEffort.DEFAULT else requested) })
                executeSubagent(executor, effort = if (explicit) requested.wireValue else null)
                assertEquals(1, calls)
            }
        }
    }

    @Test
    fun unknownEffortFailsBeforeCreatingASessionOrLoadingConfig() {
        val key = UUID.randomUUID().toString()
        val executor = subagentExecutor(key, provider { error("must not launch") },
            configTransform = { error("must not load config") })
        for (effort in listOf("turbo", "", JSONObject.NULL, 3)) {
            val args = JSONObject().put("prompt", "task").put("description", "invalid effort").put("reasoning_effort", effort)
            val result = JSONObject(executor.execute(1, toolCall("subagent", args.toString())).content)
            assertEquals("INVALID_ARGUMENTS", result.getString("code"))
        }
        assertTrue(SubagentSessionStore.export(key).isEmpty())
    }

    @Test
    fun nonBlankResumeIgnoresTheTypeAndRetainsTheOriginalToolPermissions() {
        val key = UUID.randomUUID().toString()
        val original = executeSubagent(subagentExecutor(key, provider { response() }),
            type = SubagentProfile.TYPE_EXPLORE).getString("subagent_id")
        val executor = subagentExecutor(key, provider { request ->
            assertFalse("terminal" in request.tools.toolNames())
            response()
        }, terminalTools = true)
        val resumed = executeSubagent(executor, type = SubagentProfile.TYPE_CODER, tools = listOf("*"), resume = " $original ")
        assertEquals(original, resumed.getString("subagent_id"))
        assertEquals(SubagentProfile.TYPE_EXPLORE, resumed.getString("subagent_type"))
        assertFalse(session(key, original).profile.isToolAllowed("terminal"))
        assertEquals(1, SubagentSessionStore.export(key).size)
        val missing = JSONObject(executor.execute(1, toolCall("subagent", JSONObject().put("prompt", "task")
            .put("description", "missing").put("resume", "missing").put("subagent_type", "coder").toString())).content)
        assertEquals("SUBAGENT_NOT_FOUND", missing.getString("code"))
        assertEquals(1, SubagentSessionStore.export(key).size)
        val fresh = executeSubagent(subagentExecutor(key, provider { response() }),
            type = "coder", resume = "  ")
        assertFalse(original == fresh.getString("subagent_id"))
        assertEquals("coder", fresh.getString("subagent_type"))
    }

    @Test
    fun builtinProfilesEnforceReadOnlyAndForbidRecursiveOrGuiTools() {
        val fullCatalog = AgentToolCatalog.build(
            terminalTools = true,
            browserTools = true,
            deviceDirectTools = true,
            deviceSensitiveReadTools = true,
            deviceSensitiveActionTools = true,
            memoryTools = true,
            capabilities = AgentToolCapabilities(rootAvailable = true),
        ).also { it.put(AgentSubagentToolCatalog.schema()) }

        SubagentProfile.BUILTIN_PROFILES.forEach { profile ->
            val allowed = profile.filterTools(fullCatalog).toolNames()
            assertFalse("subagent" in allowed)
            assertFalse("observe_screen" in allowed)
            assertFalse("tap_element" in allowed)
            assertFalse("type_text" in allowed)
            assertFalse("browser_use" in allowed)
            assertFalse("memory_write" in allowed)
            assertTrue("read_file" in allowed)
            assertTrue("glob_files" in allowed)
            assertTrue("grep_files" in allowed)
            assertTrue("web_search" in allowed)
        }

        val exploreTools = SubagentProfile.EXPLORE.filterTools(fullCatalog).toolNames()
        assertFalse("write_file" in exploreTools)
        assertFalse("edit_file" in exploreTools)
        assertFalse("terminal" in exploreTools)

        val planTools = SubagentProfile.PLAN.filterTools(fullCatalog).toolNames()
        assertFalse("write_file" in planTools)
        assertFalse("edit_file" in planTools)
        assertFalse("terminal" in planTools)

        val coderTools = SubagentProfile.CODER.filterTools(fullCatalog).toolNames()
        assertTrue("write_file" in coderTools)
        assertTrue("edit_file" in coderTools)
        assertTrue("terminal" in coderTools)
    }

    @Test
    fun exploreIncludesInspectionSkillsMemoryAndDeviceReadsWithoutSideEffects() {
        val allowed = setOf("read_file", "stat_file", "list_directory", "glob_files", "grep_files",
            "skills_list", "skills_read", "skills_read_resource", "memory_get", "character_memory_get",
            "get_current_context", "device_status", "inspect_app")
        val denied = setOf("write_file", "edit_file", "terminal", "terminal_job", "terminal_daemon",
            "subagent", "subagent_profile", "observe_screen", "tap", "browser_use", "memory_write",
            "character_memory_write", "skills_install_from_github", "scheduled_tasks", "mcp_server_read")
        val profiles = listOf(SubagentProfile.EXPLORE, SubagentProfile.PLAN,
            SubagentProfile.resolve("explore", catalog = SubagentProfile.BUILTIN_PROFILES, customTools = listOf("*")))
        for (profile in profiles) {
            allowed.forEach { assertTrue("${profile.name}: $it", profile.isToolAllowed(it)) }
            denied.forEach { assertFalse("${profile.name}: $it", profile.isToolAllowed(it)) }
        }
        val narrowed = SubagentProfile.resolve("explore", catalog = SubagentProfile.BUILTIN_PROFILES,
            customTools = listOf("read_file", "terminal", "write_file"))
        assertTrue(narrowed.isToolAllowed("read_file"))
        assertFalse(narrowed.isToolAllowed("grep_files"))
        assertFalse(narrowed.isToolAllowed("terminal"))
        assertFalse(narrowed.isToolAllowed("write_file"))
        val prompt = SubagentProfile.EXPLORE.buildSystemPrompt()
        for (guidance in listOf("grep_files / glob_files", "同一轮", "max_lines=2000", "max_bytes=51200",
            "environment=linux", "partial=true", "cursor", "GUI")) assertTrue(guidance, prompt.contains(guidance))
        assertTrue(AgentSubagentToolCatalog.schema().toString().contains("no shell or GUI"))
    }

    @Test
    fun exploreCatalogFilteringCopiesSchemasAndNeverMutatesTheParentCatalog() {
        val catalog = AgentToolCatalog.build(terminalTools = true, browserTools = true, memoryTools = true,
            deviceDirectTools = true, capabilities = AgentToolCapabilities(rootAvailable = true))
        val before = catalog.toString()
        val child = SubagentProfile.EXPLORE.filterTools(catalog)
        assertTrue(child.length() > 0)
        child.getJSONObject(0).getJSONObject("function").put("description", "child only")
        assertEquals(before, catalog.toString())
        val wildcard = SubagentProfile.resolve("custom-worker", catalog = emptyList(), customTools = listOf("*"))
        assertTrue(wildcard.isToolAllowed("terminal"))
        assertTrue(wildcard.isToolAllowed("write_file"))
        SubagentProfile.FORBIDDEN_TOOLS.forEach { assertFalse(it, wildcard.isToolAllowed(it)) }
    }

    @Test
    fun customSubagentProfileCanBeSavedDiscoveredAndFilteredSafely() {
        val tempDir = java.nio.file.Files.createTempDirectory("eta-subagent-test").toFile()
        try {
            val saved = SubagentProfileCatalog.saveCustomProfile(
                name = "bill-analyzer",
                description = "专门检索与汇总个人账单与订单",
                whenToUse = "当用户需要统计账单或查询订单时使用",
                tools = listOf("summarize_bills", "search_personal_orders", "observe_screen", "subagent"),
                prompt = "你是专门负责账单分析的 Subagent。",
                agentsDir = tempDir,
            )
            assertFalse(saved.builtin)
            assertEquals("bill-analyzer", saved.name)
            assertTrue(saved.isToolAllowed("summarize_bills"))
            assertTrue(saved.isToolAllowed("search_personal_orders"))
            assertFalse(saved.isToolAllowed("observe_screen"))
            assertFalse(saved.isToolAllowed("subagent"))
            assertFalse(saved.isToolAllowed("subagent_profile"))
            assertFalse(saved.isToolAllowed("write_file"))

            val all = SubagentProfileCatalog.listAll(tempDir)
            assertTrue(all.any { it.name == "bill-analyzer" && !it.builtin })
            val schemaText = AgentSubagentToolCatalog.schema(all).toString()
            assertTrue(schemaText.contains("bill-analyzer"))

            assertTrue(SubagentProfileCatalog.deleteCustomProfile("bill-analyzer", tempDir))
            assertFalse(SubagentProfileCatalog.listAll(tempDir).any { it.name == "bill-analyzer" })

            // 未保存在磁盘的任意 subagent_type 可直接当场生成临时专职 Subagent 运行，不落盘
            val ephemeral = SubagentProfile.resolve(
                name = "ad-hoc-auditor",
                catalog = SubagentProfileCatalog.listAll(tempDir),
                customRole = "专门核对近三天通知与日程冲突",
                customTools = listOf("search_calendar_events", "recent_notifications", "observe_screen"),
            )
            assertEquals("ad-hoc-auditor", ephemeral.name)
            assertTrue(ephemeral.isToolAllowed("search_calendar_events"))
            assertTrue(ephemeral.isToolAllowed("recent_notifications"))
            assertFalse(ephemeral.isToolAllowed("observe_screen"))
            assertFalse(ephemeral.isToolAllowed("write_file"))
            assertFalse(SubagentProfileCatalog.listAll(tempDir).any { it.name == "ad-hoc-auditor" })
        } finally {
            tempDir.deleteRecursively()
        }
    }


    @Test
    fun agentLoopExecutesMultipleSubagentCallsInParallelAndPreservesOrder() {
        val startedLatch = CountDownLatch(2)
        val releaseLatch = CountDownLatch(1)
        val events = mutableListOf<AgentEvent>()

        val provider = object : AgentProviderClient {
            override val id: String = "fake-provider"
            override val capabilities = ProviderCapabilities(
                endpoint = EndpointKind.CHAT_COMPLETIONS,
                streamingText = true,
                streamingToolCalls = true,
                imageInput = false,
                toolResultImages = false,
                strictTools = false,
                parallelToolCalls = true,
            )
            private var callCount = 0
            override fun complete(
                request: ProviderRequest,
                runController: AgentRunController,
                onEvent: (ProviderEvent) -> Unit,
            ): ProviderResponse {
                callCount += 1
                if (callCount == 1) {
                    val toolCalls = JSONArray()
                        .put(
                            JSONObject()
                                .put("id", "call_1")
                                .put("type", "function")
                                .put(
                                    "function",
                                    JSONObject()
                                        .put("name", "subagent")
                                        .put(
                                            "arguments",
                                            JSONObject()
                                                .put("subagent_type", "explore")
                                                .put("description", "检索日历")
                                                .put("prompt", "查找本周日历")
                                                .toString(),
                                        ),
                                ),
                        )
                        .put(
                            JSONObject()
                                .put("id", "call_2")
                                .put("type", "function")
                                .put(
                                    "function",
                                    JSONObject()
                                        .put("name", "subagent")
                                        .put(
                                            "arguments",
                                            JSONObject()
                                                .put("subagent_type", "coder")
                                                .put("description", "检查日志")
                                                .put("prompt", "分析错误日志")
                                                .toString(),
                                        ),
                                ),
                        )
                    return ProviderResponse(
                        assistantMessage = JSONObject()
                            .put("role", "assistant")
                            .put("content", "")
                            .put("finish_reason", "tool_calls")
                            .put("tool_calls", toolCalls),
                    )
                }
                return ProviderResponse(
                    assistantMessage = JSONObject()
                        .put("role", "assistant")
                        .put("content", "汇总完成")
                        .put("finish_reason", "stop"),
                )
            }
        }

        val tools = JSONArray().put(AgentSubagentToolCatalog.schema())
        val messages = JSONArray().put(JSONObject().put("role", "user").put("content", "开始"))
        val loop = AgentLoop(
            config = AgentModelClient.ModelConfig(
                baseUrl = "https://example.com/v1",
                apiKey = "test-key",
                model = "test-model",
                systemPrompt = "",
            ),
            messages = messages,
            tools = tools,
            provider = provider,
            toolExecutor = AgentModelClient.ToolExecutor { call ->
                startedLatch.countDown()
                // 只有两个调用真正并发进入时，startedLatch 才能归零。
                assertTrue(
                    "Multiple subagent tool calls in the same turn must run concurrently",
                    startedLatch.await(3, TimeUnit.SECONDS),
                )
                releaseLatch.countDown()
                val snapshot = SubagentActivitySnapshot(
                    subagentId = "sub_${call.id}",
                    subagentType = "explore",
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
        val toolMessages = (0 until messages.length())
            .map { messages.getJSONObject(it) }
            .filter { it.optString("role") == "tool" }
        assertEquals(listOf("call_1", "call_2"), toolMessages.map { it.optString("tool_call_id") })

        val finishedEvents = events.filterIsInstance<AgentEvent.ToolFinished>()
        assertEquals(2, finishedEvents.size)
        finishedEvents.forEach { finished ->
            assertNotNull(SubagentActivitySnapshot.decode(finished.command))
        }
    }

    @Test
    fun toolRoundLimitReturnsDeterministicEvidenceAndResumeRetainsFindings() {
        val key = UUID.randomUUID().toString()
        var rounds = 0
        var executed = 0
        val executor = subagentExecutor(key, provider { request ->
            assertEquals(ProviderRequestPurpose.CHAT, request.purpose)
            assertTrue("read_file" in request.tools.toolNames())
            rounds++
            response(toolCall("read_file", """{"path":"file-$rounds.kt"}"""))
        }, AgentModelClient.ToolExecutor {
            AgentModelClient.ToolResult("file-${++executed}.kt:42 expected_revision=hash-$executed")
        }, maxToolRounds = 3, terminalTools = true)
        val result = executeSubagent(executor, SubagentProfile.TYPE_EXPLORE)
        assertEquals(3, rounds)
        assertEquals(3, executed)
        assertTrue(result.getBoolean("incomplete"))
        assertEquals("SUBAGENT_ROUND_LIMIT", result.getString("wrap_up_reason"))
        for (index in 1..3) assertTrue(result.getString("summary").contains("file-$index.kt:42"))
        assertFalse(session(key).running.get())
        for (index in 1..3) assertTrue(session(key).history.any { it.content.contains("file-$index.kt:42") })
        val resumed = subagentExecutor(key, provider { request ->
            assertTrue(request.messages.toString().contains("expected_revision=hash-3"))
            response()
        })
        executeSubagent(resumed, type = null, resume = result.getString("subagent_id"))
    }

    @Test
    fun longChildRunsPreserveFullReadsOnSuccessAndRoundLimitResumeForEveryProfile() {
        for (type in listOf(SubagentProfile.TYPE_EXPLORE, SubagentProfile.TYPE_CODER, SubagentProfile.TYPE_PLAN, "custom-worker")) {
            for (limit in listOf(20, 21)) {
                val key = UUID.randomUUID().toString()
                var rounds = 0
                val outputs = linkedMapOf<String, String>()
                var prefix = emptyList<String>()
                val childProvider = provider { request ->
                    assertEquals(ProviderRequestPurpose.CHAT, request.purpose)
                    assertFalse("conversation_history" in request.tools.toolNames())
                    val current = (0 until request.messages.length()).map { request.messages.getJSONObject(it).toString() }
                    assertEquals(prefix, current.take(prefix.size))
                    prefix = current
                    assertFalse(request.messages.toString().contains("older_tool_output_folded"))
                    rounds++
                    if (rounds <= 20) response(toolCall("read_file", JSONObject().put("path", "file-$rounds.kt").toString()))
                    else response()
                }
                val executor = subagentExecutor(key, childProvider,
                    AgentModelClient.ToolExecutor { call ->
                        val path = JSONObject(call.argumentsJson).getString("path")
                        val content = "HEAD-$path\n" + "code".repeat(5_000) + "\nTAIL-$path"
                        outputs[path] = content
                        AgentModelClient.ToolResult(JSONObject().put("ok", true).put("tool", "read_file")
                            .put("path", path).put("revision", "r-$path").put("content", content).toString())
                    }, maxToolRounds = limit, terminalTools = true,
                    configTransform = { it.copy(contextWindow = 575_000) })
                val result = executeSubagent(executor, type)
                assertEquals(limit == 20, result.optBoolean("incomplete"))
                assertEquals(20, outputs.size)
                val stored = session(key).history.filter { it.role == "tool" }
                assertEquals(20, stored.size)
                stored.forEach { message ->
                    val body = JSONObject(message.content)
                    assertEquals(outputs[body.getString("path")], body.getString("content"))
                }
                val resumed = subagentExecutor(key, provider { request ->
                    assertEquals(20, request.toolContents().size)
                    request.toolContents().forEach { raw ->
                        val body = JSONObject(raw)
                        assertEquals(outputs[body.getString("path")], body.getString("content"))
                    }
                    response()
                }, terminalTools = true, configTransform = { it.copy(contextWindow = 575_000) })
                executeSubagent(resumed, type = null, resume = result.getString("subagent_id"))
            }
        }
    }

    @Test
    fun subagentCompactionFailureWrapsUpWithoutAnotherModelCallAndKeepsFallbackOnResume() {
        val key = UUID.randomUUID().toString()
        var chats = 0
        var summaries = 0
        val compactionToolCounts = mutableListOf<Int>()
        val failingProvider = object : AgentProviderClient {
            override val id = "failing-summary"
            override val capabilities = ProviderCapabilities(EndpointKind.CHAT_COMPLETIONS, true, true, true, true, false, false)
            override fun complete(request: ProviderRequest, runController: AgentRunController,
                onEvent: (ProviderEvent) -> Unit): ProviderResponse {
                if (request.purpose == ProviderRequestPurpose.COMPACTION) {
                    summaries++
                    compactionToolCounts += request.tools.length()
                    return ProviderResponse(JSONObject().put("role", "assistant").put("content", "partial").put("finish_reason", "length"))
                }
                assertTrue("read_file" in request.tools.toolNames())
                chats++
                onEvent(ProviderEvent.Usage(AgentTokenUsage(inputTokens = 120_000)))
                return response(toolCall("read_file", """{"path":"evidence.kt"}"""))
            }
        }
        val executor = subagentExecutor(key, failingProvider, AgentModelClient.ToolExecutor {
            AgentModelClient.ToolResult("evidence.kt:10\n" + "code\n".repeat(20_000) + "expected_revision=retained-hash")
        }, terminalTools = true)
        val result = executeSubagent(executor, SubagentProfile.TYPE_EXPLORE)
        assertTrue(result.getBoolean("incomplete"))
        assertEquals("CONTEXT_SUMMARY_INVALID", result.getString("wrap_up_reason"))
        assertEquals(1, chats)
        // 缓存复用路径收到 CONTEXT_SUMMARY_INVALID 后退回一次无工具的隔离摘要重试，失败后不再发起新的对话模型请求。
        assertEquals(2, summaries)
        assertTrue(compactionToolCounts.first() > 0)
        assertEquals(0, compactionToolCounts.last())
        assertTrue(result.getString("summary").contains("evidence.kt:10"))
        assertTrue(result.getString("summary").contains("expected_revision=retained-hash"))
        assertTrue(session(key).history.any { it.contextSummary })
        assertFalse(session(key).running.get())
        assertTrue(session(key).history.sumOf { it.content.length } < 30_000)
        executeSubagent(subagentExecutor(key, provider { request ->
            assertTrue(request.messages.toString().contains("retained-hash"))
            assertTrue(request.messages.toString().contains("本地应急整理"))
            assertFalse(request.messages.toString().contains("可调用 conversation_history"))
            response()
        }), type = null, resume = result.getString("subagent_id"))
    }

    @Test
    fun successfulCheckpointPlusOnlyNewTranscriptIsStoredOnSuccessAndLaterFailure() {
        for (failLater in listOf(false, true)) {
            val key = UUID.randomUUID().toString()
            val entry = SubagentSessionStore.create(key, SubagentProfile.EXPLORE)
            SubagentSessionStore.complete(key, entry.subagentId, listOf(
                AgentModelClient.ConversationMessage("user", "old task"),
                AgentModelClient.ConversationMessage("assistant", "OLD_UNCOMPRESSED_BODY".repeat(5_000)),
            ))
            var rounds = 0
            val checkpointProvider = object : AgentProviderClient {
                override val id = "checkpoint-test"
                override val capabilities = ProviderCapabilities(EndpointKind.CHAT_COMPLETIONS, true, true, true, true, false, false)
                override fun complete(request: ProviderRequest, runController: AgentRunController,
                    onEvent: (ProviderEvent) -> Unit): ProviderResponse {
                    if (request.purpose == ProviderRequestPurpose.COMPACTION) {
                        return ProviderResponse(JSONObject().put("role", "assistant").put("content", "OLD_SUMMARY").put("finish_reason", "stop"))
                    }
                    assertTrue("read_file" in request.tools.toolNames())
                    rounds++
                    if (rounds == 1) onEvent(ProviderEvent.Usage(AgentTokenUsage(inputTokens = 120_000)))
                    if (rounds <= 2) return response(toolCall("read_file", id = "read-$rounds"))
                    if (failLater) throw AgentModelFailure("MODEL_TIMEOUT", false, "fixture")
                    return response()
                }
            }
            val executor = subagentExecutor(key, checkpointProvider,
                AgentModelClient.ToolExecutor { call -> AgentModelClient.ToolResult("evidence-${call.id}") }, terminalTools = true)
            val args = JSONObject().put("prompt", "continue").put("description", "checkpoint regression").put("resume", entry.subagentId)
            val result = JSONObject(executor.execute(1, toolCall("subagent", args.toString())).content)
            assertEquals(!failLater, result.getBoolean("ok"))
            assertTrue(entry.history.any { it.contextSummary && it.content.contains("OLD_SUMMARY") })
            assertFalse(entry.history.any { it.content.contains("OLD_UNCOMPRESSED_BODY") })
            assertEquals(listOf("evidence-read-1", "evidence-read-2"), entry.history.filter { it.role == "tool" }.map { it.content })
            assertFalse(entry.running.get())
            executeSubagent(subagentExecutor(key, provider { request ->
                assertFalse(request.messages.toString().contains("OLD_UNCOMPRESSED_BODY"))
                assertTrue(request.messages.toString().contains("OLD_SUMMARY"))
                response()
            }), type = null, resume = entry.subagentId)
        }
    }

    @Test
    fun subagentProgressEventRoundTripsThroughRuntimeWire() {
        val snapshot = SubagentActivitySnapshot(
            subagentId = "sub_1",
            subagentType = "explore",
            description = "检索近期便签",
            prompt = "查找最近 7 天的便签记录",
            model = "GPT-5.4 Mini",
            status = SubagentActivitySnapshot.STATUS_RUNNING,
            currentAction = "正在调用 search_notes",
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
        )
        val event = AgentEvent.SubagentProgress(
            round = 2,
            toolCallId = "call_99",
            subagentId = "sub_1",
            subagentType = "explore",
            snapshotJson = snapshot.encode(),
        )
        val bundle = AgentRuntimeWire.eventToBundle(event)
        val decoded = AgentRuntimeWire.eventFromBundle(bundle) as? AgentEvent.SubagentProgress
        assertEquals(event, decoded)
        assertEquals(snapshot, SubagentActivitySnapshot.decode(decoded?.snapshotJson))
    }

    @Test
    fun progressiveChildMcpKeepsTheProfileAuthorizationBoundary() {
        val requests = mutableListOf<ProviderRequest>()
        val key = "progressive-mcp-readonly"
        val result = executeSubagent(subagentExecutor(
            key,
            provider { request ->
                requests += request
                response()
            },
            toolLoadingMode = "search",
        ), type = SubagentProfile.TYPE_EXPLORE)
        assertTrue(result.getBoolean("ok"))
        val tools = requests.single().tools.toolNames()
        assertFalse(first.modelName in tools)
        assertFalse("eta_author_tool" in tools)
        assertFalse(requests.single().messages.toString().contains(first.modelName))
    }

    private fun subagentExecutor(
        conversationKey: String,
        provider: AgentProviderClient,
        baseToolExecutor: AgentModelClient.ToolExecutor = AgentModelClient.ToolExecutor { call ->
            error("Unexpected base tool call: ${call.name}")
        },
        maxToolRounds: Int = 48,
        terminalTools: Boolean = false,
        parentController: AgentRunController = AgentRunController(),
        onProgress: (AgentEvent.SubagentProgress) -> Unit = {},
        onSessionChanged: () -> Unit = {},
        configTransform: (AgentModelClient.ModelConfig) -> AgentModelClient.ModelConfig = { it },
        toolLoadingMode: String = "off",
    ) = SubagentExecutor(
        conversationKey = conversationKey,
        parentController = parentController,
        configProvider = {
            AgentModelClient.ModelConfig(
                baseUrl = "https://example.invalid/v1",
                apiKey = "fixture",
                model = "fixture",
                systemPrompt = "fixed",
                contextWindow = 128_000,
                terminalTools = terminalTools,
                browserTools = false,
            ).let(configTransform)
        },
        capabilitiesProvider = { AgentToolCapabilities(rootAvailable = false) },
        baseToolExecutor = baseToolExecutor,
        skillContext = SkillContext.EMPTY,
        memoryContext = AgentMemoryContext.DISABLED,
        toolLoadingMode = toolLoadingMode,
        mcpSnapshot = mcpSnapshot,
        executionContext = null,
        onProgress = onProgress,
        providerFor = { provider },
        maxToolRounds = maxToolRounds,
        onSessionChanged = onSessionChanged,
    )

    private fun executeSubagent(
        executor: SubagentExecutor,
        type: String? = "custom-worker",
        tools: List<String>? = null,
        resume: String? = null,
        effort: String? = null,
    ): JSONObject {
        val args = JSONObject().put("prompt", "use MCP").put("description", "MCP regression")
        if (type != null) args.put("subagent_type", type)
        if (tools != null) args.put("tools", JSONArray(tools))
        if (resume != null) args.put("resume", resume)
        if (effort != null) args.put("reasoning_effort", effort)
        val result = JSONObject(executor.execute(1, toolCall("subagent", args.toString())).content)
        assertTrue(result.toString(), result.optBoolean("ok"))
        return result
    }

    private fun session(key: String, id: String = "sub_1"): SubagentSessionStore.Entry =
        checkNotNull(SubagentSessionStore.get(key, id))

    private fun mcpTool(server: String, label: String, name: String) = McpRunTool(
        "mcp_${server}_${name}_12345678",
        McpServerSetting(server, label, "https://example.invalid/mcp"),
        McpToolDefinition(name, description = "Tool $name", inputSchemaJson = """{"type":"object"}"""),
        null,
    )

    private fun toolCall(name: String, args: String = "{}", id: String = UUID.randomUUID().toString()) =
        AgentModelClient.ToolCall(id, name, args)

    private fun response(vararg calls: AgentModelClient.ToolCall) = ProviderResponse(JSONObject()
        .put("role", "assistant").put("content", if (calls.isEmpty()) "done" else "")
        .put("finish_reason", if (calls.isEmpty()) "stop" else "tool_calls")
        .also { message ->
            if (calls.isNotEmpty()) message.put("tool_calls", JSONArray(calls.map { call ->
                JSONObject().put("id", call.id).put("type", "function")
                    .put("function", JSONObject().put("name", call.name).put("arguments", call.argumentsJson))
            }))
        })

    private fun provider(block: (ProviderRequest) -> ProviderResponse) = object : AgentProviderClient {
        override val id = "subagent-mcp-fixture"
        override val capabilities = ProviderCapabilities(EndpointKind.CHAT_COMPLETIONS, true, true, true, true, false, false)
        override fun complete(
            request: ProviderRequest,
            runController: AgentRunController,
            onEvent: (ProviderEvent) -> Unit,
        ) = block(request)
    }


    private fun ProviderRequest.toolContents() = (0 until messages.length()).map(messages::getJSONObject)
        .filter { it.optString("role") == "tool" }.map { it.getString("content") }

    @Test
    fun subagentUsageSnapshotRoundTripsInsideActivitySnapshot() {
        val snapshot = SubagentActivitySnapshot(
            subagentId = "sub_2",
            subagentType = "explore",
            description = "统计",
            status = SubagentActivitySnapshot.STATUS_COMPLETED,
            usage = SubagentUsageSnapshot(
                inputTokens = 12_000,
                cachedTokens = 9_600,
                cacheWriteTokens = 800,
                outputTokens = 450,
                reasoningTokens = 120,
                llmMs = 2_400L,
            ),
        )
        val decoded = SubagentActivitySnapshot.decode(snapshot.encode())
        assertEquals(snapshot, decoded)
    }

    @Test
    fun oversizedSnapshotEncodesWithinWireBudgetAndPreservesTotalsAndSurrogates() {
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
            subagentType = "coder",
            description = "长任务压力测试 $emojiUnit",
            prompt = ("任务要求 $emojiUnit\n").repeat(600),
            model = "Test Model",
            status = SubagentActivitySnapshot.STATUS_COMPLETED,
            currentAction = "完成 · $expectedToolSteps 次工具调用",
            steps = steps,
            output = ("汇报行 \"quoted\" $emojiUnit\n").repeat(600),
            usage = usage,
        )

        val encoded = huge.encodeForWire()
        assertTrue(
            "encodeForWire length=${encoded.length} must stay within WIRE_BUDGET_CHARS",
            encoded.length <= SubagentActivitySnapshot.WIRE_BUDGET_CHARS,
        )
        assertFalse("UTF-16 surrogate pair must not be split", hasUnpairedSurrogate(encoded))

        val decoded = SubagentActivitySnapshot.decode(encoded)
        assertNotNull(decoded)
        assertEquals(SubagentActivitySnapshot.STATUS_COMPLETED, decoded!!.status)
        assertEquals(usage, decoded.usage)
        assertEquals(expectedToolSteps, decoded.toolStepCount)
        assertTrue("Earlier steps should be recorded as omitted when trimmed", decoded.omittedSteps > 0 || decoded.steps.size == steps.size)
        if (decoded.steps.isNotEmpty()) {
            assertEquals(steps.last().id, decoded.steps.last().id)
        }
    }

    @Test
    fun runtimeWireSanitizesOversizedSubagentSnapshotsWithoutCorruptingJson() {
        val steps = (1..24).map { index ->
            SubagentStepSnapshot(
                id = "tool-$index",
                kind = SubagentStepSnapshot.KIND_TOOL,
                title = "读取文件 $index",
                detail = "x".repeat(1_800),
                status = SubagentStepSnapshot.STATUS_SUCCESS,
                toolName = "read_file",
            )
        }
        val usage = SubagentUsageSnapshot(inputTokens = 20_000, cachedTokens = 15_000, outputTokens = 800, llmMs = 4_200L)
        val rawOversizedJson = SubagentActivitySnapshot(
            subagentId = "sub_wire",
            subagentType = "explore",
            description = "跨进程超限兜底",
            status = SubagentActivitySnapshot.STATUS_COMPLETED,
            steps = steps,
            output = "总结内容".repeat(2_000),
            usage = usage,
        ).encode()
        assertTrue("Raw snapshot must exceed 16_000 chars to exercise wire guard", rawOversizedJson.length > 16_000)

        val progressBundle = AgentRuntimeWire.eventToBundle(
            AgentEvent.SubagentProgress(
                round = 1,
                toolCallId = "call_progress",
                subagentId = "sub_wire",
                subagentType = "explore",
                snapshotJson = rawOversizedJson,
            ),
        )
        val decodedProgress = AgentRuntimeWire.eventFromBundle(progressBundle) as? AgentEvent.SubagentProgress
        val progressSnapshot = SubagentActivitySnapshot.decode(decodedProgress?.snapshotJson)
        assertNotNull(progressSnapshot)
        assertEquals(24, progressSnapshot!!.toolStepCount)
        assertEquals(usage, progressSnapshot.usage)

        val finishedBundle = AgentRuntimeWire.eventToBundle(
            AgentEvent.ToolFinished(
                round = 1,
                toolCallId = "call_progress",
                name = AgentSubagentToolCatalog.TOOL_NAME,
                resultSummary = "完成 · 24 次工具调用",
                imageCount = 0,
                imageBytes = 0,
                success = true,
                command = rawOversizedJson,
            ),
        )
        val decodedFinished = AgentRuntimeWire.eventFromBundle(finishedBundle) as? AgentEvent.ToolFinished
        val finishedSnapshot = SubagentActivitySnapshot.decode(decodedFinished?.command)
        assertNotNull(finishedSnapshot)
        assertEquals(24, finishedSnapshot!!.toolStepCount)
        assertEquals(usage, finishedSnapshot.usage)
    }

    @Test
    fun readOnlyPresetsCannotBeEscalatedAndDefaultWildcardExcludesDeviceWriteTools() {
        val escalatedExplore = SubagentProfile.resolve(
            name = "explore",
            customTools = listOf("terminal", "write_file", "*"),
        )
        assertFalse(escalatedExplore.isToolAllowed("terminal"))
        assertFalse(escalatedExplore.isToolAllowed("write_file"))
        assertTrue(escalatedExplore.isToolAllowed("read_file"))

        val narrowedExplore = SubagentProfile.resolve(
            name = "explore",
            customTools = listOf("read_file", "terminal"),
        )
        assertTrue(narrowedExplore.isToolAllowed("read_file"))
        assertFalse(narrowedExplore.isToolAllowed("glob_files"))
        assertFalse(narrowedExplore.isToolAllowed("terminal"))

        val defaultEphemeral = SubagentProfile.resolve(name = "log-auditor")
        assertTrue(defaultEphemeral.isToolAllowed("read_file"))
        assertTrue(defaultEphemeral.isToolAllowed("terminal"))
        assertFalse(defaultEphemeral.isToolAllowed("set_setting"))
        assertFalse(defaultEphemeral.isToolAllowed("set_volume"))
        assertFalse(defaultEphemeral.isToolAllowed("app_state_control"))
        assertFalse(defaultEphemeral.isToolAllowed("observe_screen"))

        val explicitAlarm = SubagentProfile.resolve(
            name = "alarm-helper",
            customTools = listOf("set_alarm", "observe_screen"),
        )
        assertTrue(explicitAlarm.isToolAllowed("set_alarm"))
        assertFalse(explicitAlarm.isToolAllowed("observe_screen"))
    }

    @Test
    fun customProfileYamlQuotesAndBackslashesRoundTripWithoutDuplication() {
        val tempDir = java.nio.file.Files.createTempDirectory("eta-subagent-yaml-test").toFile()
        try {
            val description = "专门解析 \"JSON\" 与路径 C:\\work\\logs: 快速定位"
            val whenToUse = "当需要分析 \"错误\" 或 C:\\temp 下的日志时"
            val first = SubagentProfileCatalog.saveCustomProfile(
                name = "quote-tester",
                description = description,
                whenToUse = whenToUse,
                prompt = "请直接返回结论。",
                agentsDir = tempDir,
            )
            assertEquals(description, first.summary)
            assertEquals(whenToUse, first.whenToUse)

            // 模拟设置页二次编辑保存，确认反斜杠不会翻倍。
            val second = SubagentProfileCatalog.saveCustomProfile(
                name = first.name,
                description = first.summary,
                whenToUse = first.whenToUse,
                prompt = first.roleInstruction,
                agentsDir = tempDir,
            )
            assertEquals(description, second.summary)
            assertEquals(whenToUse, second.whenToUse)
            assertTrue(SubagentProfileCatalog.existsCustomProfile("quote-tester", tempDir))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun sessionStoreBoundsHistoryAtUserBoundaryAndClearsByConversation() {
        val key = "conv-subagent-bound-test"
        SubagentSessionStore.clearConversation(key)
        try {
            val entry = SubagentSessionStore.create(key, SubagentProfile.EXPLORE)
            val messages = (1..40).flatMap { index ->
                listOf(
                    AgentModelClient.ConversationMessage(role = "user", content = "q-$index"),
                    AgentModelClient.ConversationMessage(role = "assistant", content = "a-$index"),
                )
            }
            SubagentSessionStore.complete(key, entry.subagentId, messages)
            val stored = SubagentSessionStore.get(key, entry.subagentId)
            assertNotNull(stored)
            assertTrue(stored!!.history.size <= 64)
            assertEquals("user", stored.history.first().role)
            assertEquals("a-40", stored.history.last().content)

            SubagentSessionStore.clearConversation(key)
            assertEquals(null, SubagentSessionStore.get(key, entry.subagentId))
        } finally {
            SubagentSessionStore.clearConversation(key)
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

    private fun JSONArray.toolNames(): Set<String> =
        (0 until length()).mapTo(linkedSetOf()) { index ->
            getJSONObject(index).getJSONObject("function").getString("name")
        }
}
