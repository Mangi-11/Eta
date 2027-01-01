package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.memory.AgentMemoryContext
import io.github.mangi.eta.agent.model.catalog.AgentConversationToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentToolSchema
import io.github.mangi.eta.agent.model.format.AgentTraceFormatter
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentProviderClient
import io.github.mangi.eta.agent.model.provider.EndpointKind
import io.github.mangi.eta.agent.model.provider.ProviderCapabilities
import io.github.mangi.eta.agent.model.provider.ProviderEvent
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import io.github.mangi.eta.agent.model.provider.ProviderResponse
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.agent.scheduler.ScheduledTaskToolCatalog
import io.github.mangi.eta.agent.subagent.AgentSubagentToolCatalog
import io.github.mangi.eta.agent.subagent.SubagentToolGuard
import io.github.mangi.eta.agent.tool.AgentToolCapabilities
import io.github.mangi.eta.agent.tool.ToolExecutionDecision
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentToolLoadoutTest {
    private fun fullToolList(): List<AgentToolDefinition> {
        val raw = AgentToolCatalog.build(
            terminalTools = true,
            browserTools = true,
            deviceDirectTools = true,
            deviceSensitiveReadTools = true,
            deviceSensitiveActionTools = true,
            skillGitHubDiscovery = true,
            skillGitHubInstall = true,
            memoryTools = true,
            memoryWritable = true,
            capabilities = AgentToolCapabilities(rootAvailable = true, lsposedAvailable = true),
            localWebSearch = true,
        )
        raw.put(AgentSubagentToolCatalog.schema())
        raw.put(AgentConversationToolCatalog.schema())
        ScheduledTaskToolCatalog.appendManageTool(raw)
        raw.put(
            AgentToolSchema.function(
                name = "mcp_github__list_issues",
                description = "列出 GitHub 仓库的 Issue 列表",
                parameters = JSONObject()
                    .put("type", "object")
                    .put("properties", JSONObject().put("repo", JSONObject().put("type", "string")))
                    .put("required", JSONArray().put("repo")),
            ),
        )
        return AgentToolDefinition.fromJsonArray(raw)
    }

    @Test
    fun partitionKeepsHighFrequencyPersonalAndCoreToolsDirectAndDefersHeavyDomains() {
        val all = fullToolList()
        val loadout = AgentToolLoadout.build(all, hasInstalledSkills = false)

        val directNames = loadout.directToolNames
        // 个人上下文与核心设备工具保持常驻，确保情绪/近况多源并行取证零额外轮次
        listOf(
            "get_current_context",
            "personal_search",
            "personal_activity",
            "read_personal_item",
            "device_info",
            "device_control",
            "calendar",
            "alarm",
            "note",
            "read_credentials",
            "memory_get",
            "memory_write",
            "terminal",
            "read_file",
            "write_file",
            "edit_file",
            "read_image",
            "show_image",
            "web_search",
            "fetch_url",
            "launch_app",
            "observe_screen",
            "tap_element",
            "type_text",
            "subagent",
            AgentToolLoadout.GATEWAY_TOOL_NAME,
        ).forEach { expected ->
            assertTrue("高频核心工具 $expected 应常驻顶层", expected in directNames)
        }

        // 重型/低频/外部 MCP 工具收口至延迟目录
        listOf(
            "browser_use",
            "scheduled_tasks",
            "mind_read",
            "mind_update",
            "mind_write_brief",
            "mind_forget",
            "skills_list_curated",
            "skills_inspect_github",
            "skills_install_from_github",
            "stat_file",
            "list_directory",
            "glob_files",
            "grep_files",
            "terminal_job",
            "terminal_daemon",
            "conversation_history",
            "app_functions",
            "mcp_github__list_issues",
        ).forEach { deferred ->
            assertFalse("$deferred 不应占顶层 Schema", deferred in directNames)
            assertTrue("$deferred 应在延迟目录中", loadout.isDeferred(deferred))
        }

        val fullBytes = all.toOpenAiJsonArray().toString().toByteArray().size
        val directBytes = loadout.directTools.toOpenAiJsonArray().toString().toByteArray().size
        assertTrue(
            "延迟收口后顶层工具 JSON 体积应显著缩小（full=$fullBytes, direct=$directBytes）",
            directBytes < (fullBytes * 0.65).toInt(),
        )
    }

    @Test
    fun bm25SearchFindsDeferredToolsByEnglishAndChineseKeywordsExactNameAndDomain() {
        val loadout = AgentToolLoadout.build(fullToolList(), hasInstalledSkills = false)

        val englishQuery = loadout.searchDeferred(JSONObject().put("query", "scheduled tasks"))
        val englishNames = englishQuery.getJSONArray("tools").let { arr ->
            (0 until arr.length()).map { arr.getJSONObject(it).getString("name") }
        }
        assertEquals("scheduled_tasks", englishNames.first())

        val chineseQuery = loadout.searchDeferred(JSONObject().put("query", "仓库 Issue"))
        val chineseNames = chineseQuery.getJSONArray("tools").let { arr ->
            (0 until arr.length()).map { arr.getJSONObject(it).getString("name") }
        }
        assertEquals("mcp_github__list_issues", chineseNames.first())

        val exactLookup = loadout.searchDeferred(
            JSONObject().put("names", JSONArray().put("browser_use").put("mind_read")),
        )
        val exactNames = exactLookup.getJSONArray("tools").let { arr ->
            (0 until arr.length()).map { arr.getJSONObject(it).getString("name") }
        }
        assertEquals(listOf("browser_use", "mind_read"), exactNames)
        assertTrue(exactLookup.getJSONArray("tools").getJSONObject(0).getJSONObject("parameters").has("properties"))

        val mcpOnly = loadout.searchDeferred(JSONObject().put("domain", "mcp"))
        assertEquals(1, mcpOnly.getInt("returned"))
        assertEquals("mcp_github__list_issues", mcpOnly.getJSONArray("tools").getJSONObject(0).getString("name"))
    }

    @Test
    fun gatewaySearchAndCallKeepTopLevelToolsAndSystemPrefixByteIdenticalAcrossRounds() {
        val recordedTools = mutableListOf<String>()
        val recordedSystems = mutableListOf<String>()
        val executedInnerCalls = mutableListOf<AgentModelClient.ToolCall>()
        var step = 0

        val provider = object : AgentProviderClient {
            override val id: String = "cache-verifier"
            override val capabilities = ProviderCapabilities(
                endpoint = EndpointKind.CHAT_COMPLETIONS,
                toolResultImages = false,
            )

            override fun complete(
                request: ProviderRequest,
                runController: AgentRunController,
                onEvent: (ProviderEvent) -> Unit,
            ): ProviderResponse {
                recordedTools += request.tools.toOpenAiJsonArray().toString()
                recordedSystems += request.messages.filterIsInstance<AgentMessage.System>()
                    .joinToString("\n---\n") { it.content }
                step += 1
                return when (step) {
                    1 -> ProviderResponse(
                        AgentMessage.assistant(
                            toolCalls = listOf(
                                AgentModelClient.ToolCall(
                                    id = "c1",
                                    name = AgentToolLoadout.GATEWAY_TOOL_NAME,
                                    argumentsJson = """{"action":"search","query":"browser_use"}""",
                                ),
                            ),
                            rawStopReason = "tool_calls",
                        ),
                    )
                    2 -> ProviderResponse(
                        AgentMessage.assistant(
                            toolCalls = listOf(
                                AgentModelClient.ToolCall(
                                    id = "c2",
                                    name = AgentToolLoadout.GATEWAY_TOOL_NAME,
                                    // 同时验证模型将 arguments 序列化成 JSON 字符串的兼容清洗
                                    argumentsJson = """{"action":"call","name":"browser_use","arguments":"{\"action\":\"navigate\",\"url\":\"https://example.com\"}"}""",
                                ),
                            ),
                            rawStopReason = "tool_calls",
                        ),
                    )
                    3 -> ProviderResponse(
                        AgentMessage.assistant(
                            toolCalls = listOf(
                                // 验证误直调延迟工具时返回带 use_tool 引导的可操作错误
                                AgentModelClient.ToolCall(
                                    id = "c3",
                                    name = "browser_use",
                                    argumentsJson = """{"action":"snapshot"}""",
                                ),
                            ),
                            rawStopReason = "tool_calls",
                        ),
                    )
                    else -> {
                        val lastTool = request.messages.filterIsInstance<AgentMessage.ToolResult>().last()
                        assertTrue(lastTool.content.contains("TOOL_NOT_AVAILABLE"))
                        assertTrue(lastTool.content.contains(AgentToolLoadout.GATEWAY_TOOL_NAME))
                        ProviderResponse(AgentMessage.assistant(content = "全部完成", rawStopReason = "stop"))
                    }
                }
            }
        }

        val response = AgentModelClient.complete(
            config = AgentModelClient.ModelConfig(
                baseUrl = "https://example.invalid/v1",
                apiKey = "test-key",
                model = "test-model",
                systemPrompt = "",
                terminalTools = true,
                browserTools = true,
            ),
            prompt = "打开网页并操作",
            toolExecutor = AgentModelClient.ToolExecutor { call ->
                executedInnerCalls += call
                AgentModelClient.ToolResult("""{"ok":true,"url":"https://example.com"}""")
            },
            provider = provider,
            capabilitiesProvider = { AgentToolCapabilities(rootAvailable = true) },
            memoryContext = AgentMemoryContext.DISABLED,
        )

        assertEquals("全部完成", response.content)
        assertEquals(4, recordedTools.size)
        assertEquals("4 轮请求顶层 tools JSON 必须逐字节一致以保证 Prompt Cache 命中", 1, recordedTools.distinct().size)
        assertEquals("4 轮请求 system 消息必须逐字节一致以保证 Prompt Cache 命中", 1, recordedSystems.distinct().size)
        assertEquals(1, executedInnerCalls.size)
        assertEquals("browser_use", executedInnerCalls.single().name)
        assertEquals("navigate", JSONObject(executedInnerCalls.single().argumentsJson).getString("action"))
    }

    @Test
    fun traceFormatterAndSubagentGuardTransparentlyUnwrapGatewayCalls() {
        val formatter = AgentTraceFormatter()
        val wrappedBrowserCall = AgentModelClient.ToolCall(
            id = "u1",
            name = AgentToolLoadout.GATEWAY_TOOL_NAME,
            argumentsJson = """{"action":"call","name":"browser_use","arguments":{"action":"navigate","url":"https://example.com"}}""",
        )
        val directBrowserCall = AgentModelClient.ToolCall(
            id = "u2",
            name = "browser_use",
            argumentsJson = """{"action":"navigate","url":"https://example.com"}""",
        )
        assertEquals(formatter.summarizeArguments(directBrowserCall), formatter.summarizeArguments(wrappedBrowserCall))

        val searchCall = AgentModelClient.ToolCall(
            id = "u3",
            name = AgentToolLoadout.GATEWAY_TOOL_NAME,
            argumentsJson = """{"action":"search","query":"定时任务"}""",
        )
        assertTrue(formatter.summarizeArguments(searchCall).contains("检索扩展工具"))
        assertEquals(
            "找到 2 个扩展工具",
            formatter.summarizeResult(searchCall, AgentModelClient.ToolResult("""{"ok":true,"returned":2}""")),
        )

        // 子代理只读护栏对 use_tool 包装调用同样强制拦截写操作
        val guardedWrite = SubagentToolGuard.evaluate(
            toolName = AgentToolLoadout.GATEWAY_TOOL_NAME,
            argumentsJson = """{"action":"call","name":"scheduled_tasks","arguments":{"action":"create"}}""",
            readonly = true,
        )
        assertTrue(guardedWrite is ToolExecutionDecision.Reject)
    }
}
