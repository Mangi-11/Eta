package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.model.provider.ProviderReasoning
import io.github.mangi.eta.agent.model.provider.gemini.GeminiInteractionsRequest
import io.github.mangi.eta.agent.model.provider.gemini.GeminiEphemeralState
import io.github.mangi.eta.agent.model.provider.gemini.VertexGenerateContentRequest
import io.github.mangi.eta.agent.model.provider.openai.OpenAiChatCompletionsProvider
import io.github.mangi.eta.agent.memory.openviking.OpenVikingContextProjection
import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.agent.runtime.AgentRuntimeRunExecutor
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeWire
import io.github.mangi.eta.agent.runtime.AgentTokenUsage
import io.github.mangi.eta.data.model.ModelReasoningCapabilities
import io.github.mangi.eta.data.model.ProviderSourceTypes
import io.github.mangi.eta.data.model.ProviderTypes
import io.github.mangi.eta.data.model.ReasoningEffort
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import io.github.mangi.eta.agent.model.catalog.AgentConversationToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentToolCatalog
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentModelExecutionException
import io.github.mangi.eta.agent.model.provider.AgentModelFailure
import io.github.mangi.eta.agent.model.provider.AgentProviderClient
import io.github.mangi.eta.agent.model.provider.AnthropicEphemeralState
import io.github.mangi.eta.agent.model.provider.AssistantBlockKind
import io.github.mangi.eta.agent.model.provider.EndpointKind
import io.github.mangi.eta.agent.model.provider.ProviderCapabilities
import io.github.mangi.eta.agent.model.provider.ProviderEvent
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import io.github.mangi.eta.agent.model.provider.ProviderRequestPurpose
import io.github.mangi.eta.agent.model.provider.ProviderResponse
import io.github.mangi.eta.agent.model.provider.openai.ResponsesEphemeralState

class AgentContextCompactionTest {
    @Test
    fun archiveRecoveryInstructionsRespectHistoryToolAvailabilityForSummaryAndFallback() {
        for (historyAvailable in listOf(false, true)) for (fallback in listOf(false, true)) {
            val messages = JSONArray().put(AgentConversationCodec.userTextMessage("current task"))
            repeat(12) { index ->
                val call = AgentModelClient.ToolCall("read-$index", "read_file", "{}")
                messages.put(AgentConversationCodec.assistantHistoryMessage(JSONObject().put("content", ""), listOf(call)))
                    .put(AgentConversationCodec.toolResultMessage(call, AgentModelClient.ToolResult("code".repeat(4_000))))
            }
            val compactor = AgentContextCompactor(config, provider { _, _ -> response("已读文件和确认结论") }, AgentRunController(),
                historyToolAvailable = historyAvailable)
            val result = if (fallback) compactor.fallbackCompact(messages, 0) else compactor.compact(messages, 0)
            val archive = result.getJSONObject(0).getString("content")
            assertEquals(historyAvailable, archive.contains(AgentConversationToolCatalog.READ_HISTORY))
            if (!historyAvailable) assertTrue(archive.contains("避免从头重读"))
        }
    }


    private val config = AgentModelClient.ModelConfig(
        baseUrl = "https://example.invalid", apiKey = "fixture", model = "fixture", systemPrompt = "固定约束",
        contextWindow = 128_000,
    )

    @Test
    fun largeResumedHistoryCompactsBeforeItsFirstRequestWithoutUsage() {
        val original = "历史事实".repeat(40_000)
        var summaries = 0
        var requests = 0
        val result = AgentModelClient.complete(config, "继续", AgentModelClient.ToolExecutor { error("不应执行工具") },
            history = listOf(AgentModelClient.ConversationMessage("assistant", original)),
            provider = provider { request, _ ->
                if (request.purpose == ProviderRequestPurpose.COMPACTION) {
                    summaries++
                    response("保留此前事实。")
                } else {
                    requests++
                    assertTrue(summaries > 0)
                    assertFalse(request.messages.toString().contains(original))
                    response("完成")
                }
            })
        assertEquals(1, requests)
        assertNotNull(result.contextSnapshot!!.lastContextTokens)
    }

    @Test
    fun interruptedToolBatchKeepsCompletedResultAndMarksOnlyUnknownResults() {
        val call = AgentModelClient.ConversationMessage("assistant", "", toolCallsJson = """[
            {"id":"a","type":"function","function":{"name":"fixture","arguments":"{}"}},
            {"id":"b","type":"function","function":{"name":"fixture","arguments":"{}"}}]""")
        val completed = AgentModelClient.ConversationMessage("tool", "真实完成结果", toolCallId = "a")
        val restored = AgentToolBatchRecovery.completeInterrupted(listOf(call, completed))
        assertEquals(completed, restored[1])
        assertEquals("b", restored.last().toolCallId)
        assertTrue(restored.last().content.contains("TOOL_INTERRUPTED"))
        assertEquals(restored, AgentToolBatchRecovery.completeInterrupted(restored))
    }

    @Test
    fun automaticCompactionPreservesIncrementalTranscriptAndLatestRequest() {
        val history = (1..8).flatMap { turn -> listOf(
            AgentModelClient.ConversationMessage("user", "第 $turn 个任务"),
            AgentModelClient.ConversationMessage("assistant", "事实 $turn ".repeat(2200)),
        ) }
        val events = mutableListOf<AgentEvent>()
        var summaries = 0
        val snapshots = mutableListOf<AgentContextSnapshot>()
        val provider = provider { request, emit ->
            if (request.purpose == ProviderRequestPurpose.COMPACTION) {
                summaries++
                assertTrue(request.effectiveTools.length() > 0)
                response("已完成前面的任务，继续处理最新请求。")
            } else {
                assertTrue(request.messages.toString().contains("最新请求必须保留"))
                assertTrue(request.messages.toString().contains("固定约束"))
                emit(ProviderEvent.Usage(AgentTokenUsage(inputTokens = 45_000)))
                response("完成最新请求")
            }
        }
        val result = AgentModelClient.complete(
            config.copy(contextWindow = 50_000), "最新请求必须保留", AgentModelClient.ToolExecutor { error("不应执行工具") },
            history = history, provider = provider, onContextSnapshot = snapshots::add, onEvent = events::add,
        )
        assertTrue(summaries > 0)
        assertEquals(listOf("完成最新请求"), result.transcript.map { it.content })
        val snapshot = checkNotNull(result.contextSnapshot)
        assertTrue(snapshot.messages.any { it.contextSummary })
        assertEquals("完成最新请求", snapshot.messages.last().content)
        assertTrue(snapshot.messages.any { it.role == "user" && it.content == "最新请求必须保留" })
        assertEquals(9, snapshot.consumedUserTurns)
        assertTrue(events.filterIsInstance<AgentEvent.ContextCompaction>().any { it.phase == "completed" })
        assertTrue(snapshots.all { AgentContextSnapshot.decode(it.encode()) == it })
    }

    @Test
    fun manualCompactionDoesNotCreateUserOrAssistantTranscript() {
        val result = AgentModelClient.complete(
            config, "", AgentModelClient.ToolExecutor { error("不应执行工具") },
            history = history(), compactOnly = true, provider = provider { request, _ ->
                assertEquals(ProviderRequestPurpose.COMPACTION, request.purpose)
                response("历史工作已完成，保留后续问题。")
            },
        )
        assertTrue(result.transcript.isEmpty())
        assertEquals("", result.content)
        assertNotNull(result.contextSnapshot)
        assertTrue(result.contextSnapshot!!.messages.none { it.role == "user" && it.content.isBlank() })
    }

    @Test
    fun truncatedSummaryNeverReplacesOriginalContext() {
        val original = jsonHistory()
        val before = original.toString()
        val session = AgentContextSession(config, original, 1, "operation", provider { _, _ ->
            response("半截摘要", "length")
        }, AgentRunController(), {}, { fail("不应提交快照") })
        assertThrows(AgentModelFailure::class.java) { session.compact(force = true) }
        assertEquals(before, original.toString())
        assertNull(session.snapshot())
    }

    @Test
    fun cancellationAndPersistenceFailureKeepOriginalContext() {
        for (cancel in listOf(true, false)) {
            val original = jsonHistory()
            val before = original.toString()
            val controller = AgentRunController()
            val session = AgentContextSession(config, original, 1, "operation", provider { _, _ ->
                if (cancel) controller.cancel()
                response("有界摘要")
            }, controller, {}, { throw IllegalStateException("fixture storage failure") })
            assertThrows(Exception::class.java) { session.compact(force = true) }
            assertEquals(before, original.toString())
            assertNull(session.snapshot())
        }
    }

    @Test
    fun isolatedSummaryIncludesToolDataAndDescribesImagesWithoutEmbeddingThem() {
        val messages = JSONArray().put(JSONObject().put("role", "system").put("content", "规则"))
        messages.put(AgentConversationCodec.userMessage("旧任务", listOf(
            AgentModelClient.ModelImage("data:image/png;base64,DURABLE_IMAGE", "image/png", 10),
        )))
        val assistant = JSONObject().put("role", "assistant").put("content", "读取结果")
            .put("reasoning_content", "PRIVATE_THINKING")
            .put("tool_calls", JSONArray().put(JSONObject().put("id", "sensitive").put("type", "function")
                .put("function", JSONObject().put("name", "read_secret").put("arguments", "SECRET_ARGUMENT"))))
        ResponsesEphemeralState.attachOutputItems(assistant, JSONArray().put(JSONObject().put("encrypted", "OPAQUE_SECRET")))
        messages.put(assistant)
        messages.put(JSONObject().put("role", "tool").put("tool_call_id", "sensitive").put("content", "SECRET_RESULT"))
        history().forEach { messages.put(AgentConversationCodec.toJsonObject(it)) }
        val pending = AgentConversationCodec.userMessage("瞬时观察", listOf(
            AgentModelClient.ModelImage("data:image/png;base64,PRIVATE_IMAGE", "image/png", 10),
        )).put("_eta_observation", true)
        messages.put(pending)
        val compacted = AgentContextCompactor(config, provider { request, _ ->
            val text = request.messages.toString()
            listOf("SECRET_ARGUMENT", "SECRET_RESULT", "[图片观察已省略]").forEach {
                assertTrue("Missing summary input: $it", text.contains(it))
            }
            listOf("PRIVATE_THINKING", "OPAQUE_SECRET", "PRIVATE_IMAGE", "DURABLE_IMAGE").forEach {
                assertFalse(text.contains(it))
            }
            response("已读取过信息。")
        }, AgentRunController()).compact(messages, 1)
        assertSame(pending, compacted.getJSONObject(compacted.length() - 1))
        assertFalse(compacted.toString().contains("OPAQUE_SECRET"))
    }

    @Test
    fun toolBatchCannotBeSplitUntilEveryResultIsPresent() {
        val call = JSONObject().put("role", "assistant").put("tool_calls", JSONArray().apply {
            listOf("a", "b").forEach { put(JSONObject().put("id", it).put("type", "function")
                .put("function", JSONObject().put("name", "fixture").put("arguments", "{}"))) }
        })
        val messages = listOf(call,
            JSONObject().put("role", "tool").put("tool_call_id", "a"),
            JSONObject().put("role", "tool").put("tool_call_id", "b"),
            AgentConversationCodec.userTextMessage("继续"))
        assertFalse(AgentContextCompactor.canSplit(messages, 1))
        assertFalse(AgentContextCompactor.canSplit(messages, 2))
        assertTrue(AgentContextCompactor.canSplit(messages, 3))
    }

    @Test
    fun signedAnthropicToolRoundCannotCompactBeforeReturningToolResults() {
        val messages = jsonHistory()
        messages.put(AgentConversationCodec.userTextMessage("继续查询"))
        val assistant = JSONObject().put("role", "assistant").put("content", "")
            .put("tool_calls", JSONArray().put(JSONObject().put("id", "toolu_current")
                .put("type", "function").put("function", JSONObject().put("name", "device_info")
                    .put("arguments", "{}"))))
        AnthropicEphemeralState.attachContentBlocks(assistant, JSONArray()
            .put(JSONObject().put("type", "thinking").put("thinking", "")
                .put("signature", "CURRENT_SIGNATURE"))
            .put(JSONObject().put("type", "tool_use").put("id", "toolu_current")
                .put("name", "device_info").put("input", JSONObject())))
        messages.put(assistant)
        messages.put(JSONObject().put("role", "tool").put("tool_call_id", "toolu_current")
            .put("content", "工具结果"))
        val original = messages.toString()
        val session = AgentContextSession(config, messages, 1, "operation", provider { _, _ ->
            fail("签名未用前不能改写历史")
            response("不应执行")
        }, AgentRunController(), {}, { fail("不应提交快照") })

        val failure = assertThrows(AgentModelFailure::class.java) {
            session.compact(force = true)
        }
        assertEquals("ANTHROPIC_THINKING_CONTEXT_LOCKED", failure.code)
        assertEquals(original, messages.toString())
        assertNull(session.snapshot())
    }

    @Test
    fun compactionDropsCompletedAnthropicSignaturesAfterChangingPrefix() {
        val messages = jsonHistory()
        messages.put(AgentConversationCodec.userTextMessage("已完成的工具任务"))
        val assistant = JSONObject().put("role", "assistant").put("content", "读取中")
            .put("reasoning_content", "保留普通推理文本")
            .put("tool_calls", JSONArray().put(JSONObject().put("id", "toolu_old")
                .put("type", "function").put("function", JSONObject().put("name", "device_info")
                    .put("arguments", "{}"))))
        AnthropicEphemeralState.attachContentBlocks(assistant, JSONArray()
            .put(JSONObject().put("type", "thinking").put("thinking", "")
                .put("signature", "STALE_SIGNATURE"))
            .put(JSONObject().put("type", "tool_use").put("id", "toolu_old")
                .put("name", "device_info").put("input", JSONObject())))
        messages.put(assistant)
        messages.put(JSONObject().put("role", "tool").put("tool_call_id", "toolu_old")
            .put("content", "完成"))
        messages.put(JSONObject().put("role", "assistant").put("content", "查询完成"))
        messages.put(AgentConversationCodec.userTextMessage("新的问题"))

        val compacted = AgentContextCompactor(config, provider { _, _ ->
            response("此前任务已完成。")
        }, AgentRunController()).compact(messages, 1)

        assertFalse(compacted.toString().contains("STALE_SIGNATURE"))
        assertTrue(compacted.toString().contains("保留普通推理文本"))
        assertTrue(compacted.toString().contains("新的问题"))
        assertTrue(compacted.toString().contains("toolu_old")) // retained closed exchange, without its stale signature
    }

    @Test
    fun overflowClassificationDoesNotTreatEveryBadRequestAsCapacityFailure() {
        assertEquals("CONTEXT_OVERFLOW", AgentModelFailure.http(400,
            """{"error":{"code":"context_length_exceeded","message":"private fixture"}}""").code)
        assertEquals("CONTEXT_OVERFLOW", AgentModelFailure.http(400,
            """{"error":{"type":"invalid_request_error","message":"prompt is too long: fixture"}}""").code)
        assertEquals("HTTP_400", AgentModelFailure.http(400,
            """{"error":{"message":"invalid tool parameter"}}""").code)
    }

    @Test
    fun explicitOverflowCompactsAndRetriesWithoutFailedAttemptReasoning() {
        var normalRequests = 0
        var summaryRequests = 0
        val result = AgentModelClient.complete(config, "继续", AgentModelClient.ToolExecutor { error("不应执行工具") },
            history = history(), initialTokenBaseline = AgentContextTokenBaseline(
                1_000, history().size, AgentTokenEstimator.fingerprint(history()), 0,
                AgentTokenEstimator.modelKey(config), compactionCooldownRemaining = 64,
            ), provider = provider { request, emit ->
                if (request.purpose == ProviderRequestPurpose.COMPACTION) {
                    summaryRequests++
                    response("之前的任务已完成。")
                } else if (normalRequests++ == 0) {
                    emit(ProviderEvent.BlockDelta(AssistantBlockKind.THINKING, 0, "失败思考"))
                    throw AgentModelFailure("CONTEXT_OVERFLOW", false, "fixture")
                } else response("完成")
            })
        assertEquals("完成", result.content)
        assertEquals(2, normalRequests)
        assertEquals(1, summaryRequests)
        assertEquals("", result.reasoningContent)
        assertEquals(listOf("完成"), result.transcript.map { it.content })
    }

    @Test
    fun hostedToolOverflowDoesNotReplayOrStartCompaction() {
        var requests = 0
        val error = assertThrows(AgentModelExecutionException::class.java) {
            AgentModelClient.complete(config, "查询", AgentModelClient.ToolExecutor { error("不应执行工具") },
                history = history(), provider = provider { _, emit ->
                    requests++
                    emit(ProviderEvent.HostedToolStarted("hosted", "web_search"))
                    throw AgentModelFailure("CONTEXT_OVERFLOW", false, "fixture")
                })
        }
        assertEquals(1, requests)
        assertFalse((error.cause as AgentModelFailure).retryable)
    }

    @Test
    fun summaryRequestIncludesOnlyCompactedPrefixAndRetainsRecentTurns() {
        var requests = 0
        val seen = mutableListOf<String>()
        val result = AgentContextCompactor(config, provider { request, _ ->
            requests++
            val historyText = request.messages.getJSONObject(1).getString("content")
            seen += historyText.substringAfter("待整理的历史：\n")
            assertTrue(historyText.substringBefore("待整理的历史：").contains("问题 6"))
            response("之前的工作已完成。")
        }, AgentRunController()).compact(jsonHistory(), 1)
        assertEquals(1, requests)
        for (turn in 1..2) assertTrue(seen.any { it.contains("问题 $turn") })
        for (turn in 3..6) {
            assertFalse(seen.any { it.contains("问题 $turn") })
            assertTrue(result.toString().contains("问题 $turn"))
        }
    }

    @Test
    fun completedAnswerRemainsSuccessfulWhenFinalCompactionFails() {
        val events = mutableListOf<AgentEvent>()
        val finalText = "完整结果".repeat(17_000)
        val result = AgentModelClient.complete(config.copy(contextWindow = 80_000), "继续", AgentModelClient.ToolExecutor { error("不应执行工具") },
            history = history(), provider = provider { request, emit ->
                if (request.purpose == ProviderRequestPurpose.COMPACTION) response("不完整", "length")
                else {
                    emit(ProviderEvent.Usage(AgentTokenUsage(inputTokens = 70_000)))
                    response(finalText)
                }
            }, onEvent = events::add)
        assertEquals(finalText, result.content)
        assertTrue(events.filterIsInstance<AgentEvent.ContextCompaction>().any { it.phase == "failed" })
        assertNotNull(result.contextSnapshot)
        assertEquals(finalText, result.contextSnapshot!!.messages.last().content)
        assertEquals(finalText, result.transcript.last().content)
    }

    @Test
    fun compactionPreservesFourRecentClosedFileExchangesAndCountsOnlyPrefixUsers() {
        val source = (1..6).flatMap { turn -> listOf(
            AgentModelClient.ConversationMessage("user", "inspect $turn"),
            AgentModelClient.ConversationMessage("assistant", toolCallsJson = """[{"id":"read-$turn","type":"function","function":{"name":"read_file","arguments":"{}"}}]"""),
            AgentModelClient.ConversationMessage("tool", "file $turn line 10 expected_revision=hash-$turn\n" + "code $turn\n".repeat(3_000),
                toolCallId = "read-$turn"),
            AgentModelClient.ConversationMessage("assistant", "found $turn"),
        ) }
        val messages = JSONArray().put(JSONObject().put("role", "system").put("content", "rules"))
        source.forEach { messages.put(AgentConversationCodec.toJsonObject(it)) }
        val result = AgentContextCompactor(config, provider { _, _ -> response("older findings") }, AgentRunController())
            .compact(messages, 1)
        val history = AgentConversationCodec.transcript(result, 1)
        val summary = history.first()
        assertTrue(summary.contextSummary)
        assertEquals(2, summary.compactedUserTurns)
        assertEquals(summary.compactedUserTurns, summary.summaryThroughUserTurn)
        assertEquals(6, history.sumOf { it.compactedUserTurns + if (it.role == "user") 1 else 0 })
        for (turn in 3..6) assertTrue(history.contains(source.first { it.toolCallId == "read-$turn" }))
        assertTrue(AgentContextCompactor.canSplit((1 until result.length()).map(result::getJSONObject), result.length() - 1))
        assertTrue(result.toString().length < messages.toString().length)
    }

    @Test
    fun singleTurnTailBudgetScalesWithWindowAndStopsAt480KCharacters() {
        val messages = JSONArray().put(AgentConversationCodec.userTextMessage("继续"))
        repeat(30) { index ->
            val call = AgentModelClient.ToolCall("read-$index", "read_file", """{"path":"File.kt"}""")
            messages.put(AgentConversationCodec.assistantHistoryMessage(JSONObject().put("content", ""), listOf(call)))
            messages.put(AgentConversationCodec.toolResultMessage(call, AgentModelClient.ToolResult("x".repeat(50_000))))
        }
        for ((window, retainedTools) in listOf(300_000 to 7, 600_000 to 9)) {
            val result = AgentContextCompactor(config.copy(contextWindow = window), provider { _, _ -> response("已完整读取 File.kt，结论待验证。") },
                AgentRunController()).compact(messages, 0)
            val tail = AgentConversationCodec.transcript(result, 0).filter { it.role == "tool" }
            assertEquals(retainedTools, tail.size)
            assertTrue(tail.all { it.content == "x".repeat(50_000) })
            assertEquals("read-${30 - retainedTools}", tail.first().toolCallId)
            assertTrue(result.toString().length <= messages.toString().length * 0.85)
        }
    }

    @Test
    fun nonReducingTailStepsDownAndSingleHugeTurnProtectsLatestUser() {
        var requests = 0
        val source = listOf(
            AgentModelClient.ConversationMessage("user", "old"), AgentModelClient.ConversationMessage("assistant", "ok"),
            AgentModelClient.ConversationMessage("user", "middle"), AgentModelClient.ConversationMessage("assistant", "ok"),
            AgentModelClient.ConversationMessage("user", "latest"), AgentModelClient.ConversationMessage("assistant", "x".repeat(30_000)),
        )
        val messages = JSONArray(source.map(AgentConversationCodec::toJsonObject))
        val result = AgentContextCompactor(config, provider { _, _ -> requests++; response("s".repeat(1_000)) }, AgentRunController())
            .compact(messages, 0)
        // 前两个边界尾部本身已超目标，预检直接越过它们，仅请求可行边界。
        assertEquals(1, requests)
        val summary = AgentConversationCodec.fromJsonObject(result.getJSONObject(0))
        assertEquals(2, summary.compactedUserTurns)
        assertEquals(3, summary.summaryThroughUserTurn)
        assertEquals("latest", result.getJSONObject(1).getString("content"))
        assertTrue(result.toString().length < messages.toString().length)

        val single = JSONArray(source.takeLast(2).map(AgentConversationCodec::toJsonObject))
        val compacted = AgentContextCompactor(config, provider { _, _ -> response("bounded") }, AgentRunController())
            .compact(single, 0)
        assertFalse(compacted.getJSONObject(0).has("_eta_compacted_users"))
        assertEquals(1, compacted.getJSONObject(0).getInt("_eta_summary_through_user"))
        assertEquals("latest", compacted.getJSONObject(1).getString("content"))
    }

    @Test
    fun retainedTailDropsOpaqueProviderStateAndKeepsToolExchange() {
        val messages = jsonHistory()
        val call = JSONObject().put("role", "assistant").put("content", "tail")
            .put("reasoning_content", "PRIVATE_REASONING")
            .put("tool_calls", JSONArray("""[{"id":"tail-secret","type":"function","function":{"name":"fixture","arguments":"PRIVATE_ARGS"}}]"""))
        ResponsesEphemeralState.attachOutputItems(call, JSONArray().put(JSONObject().put("opaque", "PRIVATE_RESPONSES")))
        AnthropicEphemeralState.attachContentBlocks(call, JSONArray().put(JSONObject().put("type", "thinking")
            .put("thinking", "PRIVATE_ANTHROPIC").put("signature", "PRIVATE_SIGNATURE")))
        GeminiEphemeralState.attachSteps(call, JSONArray().put(JSONObject().put("type", "thought").put("text", "PRIVATE_GEMINI")))
        messages.put(AgentConversationCodec.userTextMessage("tail user"))
        messages.put(call)
        messages.put(JSONObject().put("role", "tool").put("tool_call_id", "tail-secret").put("content", "PRIVATE_RESULT"))
        messages.put(JSONObject().put("role", "assistant").put("content", "closed"))
        val result = AgentContextCompactor(config, provider { _, _ -> response("summary") }, AgentRunController())
            .compact(messages, 1)
        val retained = AgentConversationCodec.transcript(result, 1)
        val assistant = retained.single { it.content == "tail" }
        assertEquals("PRIVATE_REASONING", assistant.reasoningContent)
        val retainedCalls = AgentConversationCodec.parseToolCalls(AgentConversationCodec.toJsonObject(assistant))
        assertEquals("PRIVATE_ARGS", retainedCalls.single().argumentsJson)
        assertEquals("PRIVATE_RESULT", retained.single { it.toolCallId == "tail-secret" }.content)
        for (opaque in listOf("PRIVATE_RESPONSES", "PRIVATE_ANTHROPIC", "PRIVATE_SIGNATURE", "PRIVATE_GEMINI")) {
            assertFalse(result.toString().contains(opaque))
        }
    }


    @Test
    fun summarizerUsesPlainTextAndBoundsHugeContentsAndArgumentsWithHeadAndTail() {
        val output = "HEAD file.kt:10 expected_revision=abc\n" + "body\n".repeat(100_000) + "TAIL file.kt:999"
        val history = listOf(
            AgentModelClient.ConversationMessage("assistant", "line one\nline two \"quoted\"", reasoningContent = "PRIVATE_REASONING",
                toolCallsJson = """[{"id":"read","type":"function","function":{"name":"read_file","arguments":"{\"path\":\"file.kt\"}"}}]"""),
            AgentModelClient.ConversationMessage("tool", output, toolCallId = "read"),
        )
        val summarizer = AgentContextSummarizer(config, provider { request, _ ->
            val instructions = request.messages.getJSONObject(0).getString("content")
            listOf("方法签名", "已验证的调用关系", "已确认事实 / 尚未验证假设 / 已排除方案",
                "本段历史中已完整读过的文件及其结论", "用户硬约束与禁止项的原文要点").forEach {
                assertTrue(instructions.contains(it))
            }
            val text = request.messages.getJSONObject(1).getString("content")
            assertTrue(text.contains("[assistant]\nline one\nline two \"quoted\""))
            assertTrue(text.contains("[tool_call read_file id=read]\n{\"path\":\"file.kt\"}"))
            assertTrue(text.contains("HEAD file.kt:10 expected_revision=abc"))
            assertTrue(text.contains("TAIL file.kt:999"))
            assertTrue(text.contains("已截断"))
            assertFalse(text.contains("PRIVATE_REASONING"))
            assertTrue(text.length < 7_000)
            response("bounded")
        }, AgentRunController(), false)
        assertEquals("bounded", summarizer.summarize(history))
    }

    @Test
    fun largeFormattedHistoryUsesBoundedRollingChunksAtMessageBoundaries() {
        var calls = 0
        val seen = mutableListOf<String>()
        val source = (1..90).map { AgentModelClient.ConversationMessage("tool", "message-$it\n" + "code\n".repeat(2_000)) }
        val summary = AgentContextSummarizer(config, provider { request, emit ->
            val text = request.messages.getJSONObject(1).getString("content")
            assertTrue(text.length < 144_000)
            if (calls > 0) assertTrue(text.contains("rolling-$calls"))
            assertEquals(ProviderRequestPurpose.COMPACTION, request.purpose)
            assertEquals(config.model, request.config.model)
            assertEquals(0, request.effectiveTools.length())
            seen += text
            emit(ProviderEvent.Usage(AgentTokenUsage(inputTokens = 100, cachedTokens = 20,
                cacheWriteTokens = 10, outputTokens = 5)))
            response("rolling-${++calls}")
        }, AgentRunController(), false).summarizeWithUsage(source)
        assertTrue(calls > 1)
        assertEquals("rolling-$calls", summary.summary)
        assertEquals(100 * calls, summary.usage?.inputTokens)
        assertEquals(20 * calls, summary.usage?.cachedTokens)
        assertEquals(10 * calls, summary.usage?.cacheWriteTokens)
        assertEquals(5 * calls, summary.usage?.outputTokens)
        assertEquals(calls, summary.usage?.stepCount)
        for (index in 1..90) assertEquals(1, seen.count { it.contains("message-$index\n") })
    }

    @Test
    fun summarizationLowersEffortWithinProtocolAndModelCapabilities() {
        for ((type, source) in listOf(ProviderTypes.GEMINI to ProviderSourceTypes.GEMINI,
            ProviderTypes.OPENAI_COMPATIBLE to ProviderSourceTypes.DEEPSEEK,
            ProviderTypes.ANTHROPIC to ProviderSourceTypes.ANTHROPIC)) {
            val efforts = if (type == ProviderTypes.GEMINI) listOf(ReasoningEffort.LOW, ReasoningEffort.HIGH)
                else listOf(ReasoningEffort.MINIMAL, ReasoningEffort.LOW, ReasoningEffort.HIGH)
            val configured = config.copy(providerType = type, providerSourceType = source, thinkingEnabled = true,
                reasoningEffort = ReasoningEffort.HIGH, reasoningCapabilities = ModelReasoningCapabilities(
                    supportedEfforts = efforts, mandatory = true))
            AgentContextSummarizer(configured, provider { request, _ ->
                assertEquals(ReasoningEffort.LOW, request.config.effectiveReasoningEffort)
                when (type) {
                    ProviderTypes.GEMINI -> GeminiInteractionsRequest.build(request.effectiveConfig, request.messages, JSONArray())
                    ProviderTypes.ANTHROPIC -> ProviderReasoning.applyAnthropicRequest(JSONObject(), request.effectiveConfig)
                    else -> ProviderReasoning.applyOpenAiCompatibleRequest(JSONObject(), request.effectiveConfig)
                }
                response("bounded")
            }, AgentRunController(), false).summarize(history())
            assertEquals(ReasoningEffort.HIGH, configured.effectiveReasoningEffort)
        }
    }

    @Test
    fun summaryCanDisableOptionalThinkingAndUsesDefaultForUnknownOrMandatoryDefaultModels() {
        val optional = ModelReasoningCapabilities(supportedEfforts = listOf(ReasoningEffort.LOW, ReasoningEffort.HIGH), canDisable = true)
        val defaultOnly = ModelReasoningCapabilities(mandatory = true)
        for ((capabilities, expected) in listOf(optional to ReasoningEffort.OFF,
            defaultOnly to ReasoningEffort.DEFAULT, null to ReasoningEffort.DEFAULT)) {
            AgentContextSummarizer(config.copy(reasoningEffort = ReasoningEffort.HIGH, reasoningCapabilities = capabilities),
                provider { request, _ ->
                    assertEquals(expected, request.config.effectiveReasoningEffort)
                    response("bounded")
                }, AgentRunController(), false).summarize(history())
        }
    }

    @Test
    fun localFallbackIsExplicitBoundedAndDoesNotInvokeProvider() {
        val fallback = AgentContextSummarizer.fallbackSummary(listOf(
            AgentModelClient.ConversationMessage("user", "goal"),
            AgentModelClient.ConversationMessage("assistant", reasoningContent = "PRIVATE_REASONING",
                toolCallsJson = """[{"id":"secret","function":{"name":"read_sms_code","arguments":"PRIVATE_ARGS"}}]"""),
            AgentModelClient.ConversationMessage("tool", "PRIVATE_RESULT", toolCallId = "secret"),
        ))
        assertTrue(fallback.contains("goal"))
        assertFalse(fallback.contains("PRIVATE_REASONING"))
        assertTrue(fallback.contains("PRIVATE_ARGS"))
        assertTrue(fallback.contains("PRIVATE_RESULT"))
        assertTrue(fallback.length <= 24_000)
        val original = jsonHistory()
        val before = original.toString()
        val result = AgentContextCompactor(config, provider { _, _ -> error("fallback must not call the model") }, AgentRunController())
            .fallbackCompact(original, 1)
        assertTrue(result.toString().length < before.length)
        assertEquals(before, original.toString())
    }

    @Test
    fun singleUserToolHeavyHistoryNeverCompactsOnlyItsOldSummaryAndHeadersStayUnique() {
        val header = AgentContextSummarizer.SUMMARY_HEADER
        var requests = 0
        val summaryInputs = mutableListOf<String>()
        val compactor = AgentContextCompactor(config, provider { request, _ ->
            requests++
            val input = request.messages.getJSONObject(1).getString("content")
            summaryInputs += input
            assertFalse(input.contains("[Eta 上下文摘要"))
            assertTrue(input.contains("当前任务"))
            assertTrue(input.contains("现在直接修改 Kotlin，不要再等待确认"))
            response("$header\n$header\n已经读取文件，下一步按当前指令修改。")
        }, AgentRunController())
        val original = JSONArray().put(AgentConversationCodec.toJsonObject(AgentModelClient.ConversationMessage(
            "assistant", "$header\n[Eta 上下文摘要 · 2026-10-01]\n等待上一轮确认。", contextSummary = true,
        ))).put(AgentConversationCodec.userTextMessage("现在直接修改 Kotlin，不要再等待确认"))
        repeat(200) { index ->
            val call = AgentModelClient.ToolCall("read-$index", "read_file", """{"path":"File.kt"}""")
            original.put(AgentConversationCodec.assistantHistoryMessage(JSONObject().put("content", ""), listOf(call)))
            original.put(AgentConversationCodec.toolResultMessage(call, AgentModelClient.ToolResult("代码 $index\n".repeat(800))))
        }
        var previous = original
        repeat(2) {
            val result = compactor.compact(previous, 0)
            assertTrue(result.toString().length <= previous.toString().length * 0.85)
            val oldTools = (0 until previous.length()).count { previous.getJSONObject(it).optString("role") == "tool" }
            val newTools = (0 until result.length()).count { result.getJSONObject(it).optString("role") == "tool" }
            assertTrue(newTools < oldTools) // end 不能退化为 1，只改旧摘要。
            assertEquals(1, Regex("\\[Eta 上下文摘要").findAll(result.getJSONObject(0).getString("content")).count())
            assertEquals("现在直接修改 Kotlin，不要再等待确认", result.getJSONObject(1).getString("content"))
            val retained = (2 until result.length()).map { result.getJSONObject(it).optString("tool_call_id") }.filter { it.isNotBlank() }.toSet()
            val source = (0 until previous.length()).map(previous::getJSONObject)
            val end = source.indexOfFirst { it.optString("role") == "assistant" &&
                AgentConversationCodec.parseToolCalls(it).any { call -> call.id in retained } }
                .let { if (it < 0) source.size else it }
            assertTrue(end > 1)
            assertTrue(AgentContextCompactor.canSplit(source, end))
            assertNotEquals(previous.toString(), result.toString())
            previous = result
        }
        // 分片预算放大后，单个分片可能从工具结果处开始，不含 assistant 的 tool_calls；
        // 因此断言“整体覆盖了工具历史”，而不是要求每个分片都出现 read_file。
        assertTrue(summaryInputs.any { it.substringAfter("待整理的历史：").contains("read_file") })
        assertTrue(requests >= 2)
    }

    @Test
    fun tinyCharacterSavingsAreNoProgressAndAutomaticCooldownSurvivesRestart() {
        val messages = JSONArray().put(AgentConversationCodec.toJsonObject(AgentModelClient.ConversationMessage(
            "assistant", AgentContextSummarizer.normalizeSummary("旧".repeat(900)), contextSummary = true,
        ))).put(AgentConversationCodec.userTextMessage("当前任务"))
            .put(JSONObject().put("role", "assistant").put("content", "完成"))
        val before = messages.toString()
        var requests = 0
        val noProgressProvider = provider { _, _ -> requests++; response("旧".repeat(899)) }
        assertEquals("CONTEXT_NO_REDUCTION", assertThrows(AgentModelFailure::class.java) {
            AgentContextCompactor(config, noProgressProvider, AgentRunController()).compact(messages, 0)
        }.code)
        // 摘要模型预算需容纳 899 字；用正常窗口生成，再以真实 usage 触发自动压缩。
        val automatic = AgentContextSession(config, messages, 0, "cooldown", noProgressProvider,
            AgentRunController(), {}, {})
        automatic.observeInputTokens(116_000)
        automatic.compact()
        val saved = AgentContextSnapshot.decode(automatic.snapshot()!!.encode())!!
        assertTrue(saved.tokenBaseline!!.compactionNoProgressCount > 0)
        assertTrue(saved.tokenBaseline.compactionCooldownRemaining > 0)
        assertEquals(before, messages.toString())
        val calls = requests
        automatic.compact()
        val restored = AgentContextSession(config, JSONArray(messages.toString()), 0, "restored", noProgressProvider,
            AgentRunController(), {}, {}, initialTokenBaseline = saved.tokenBaseline)
        restored.compact()
        assertEquals(calls, requests)
        // 强制操作绕过退避，纯摘要历史则在发请求前就判定不可压缩。
        assertEquals("CONTEXT_NO_REDUCTION", assertThrows(AgentModelFailure::class.java) { restored.compact(force = true) }.code)
        assertEquals("CONTEXT_NOT_COMPACTABLE", assertThrows(AgentModelFailure::class.java) {
            AgentContextCompactor(config, noProgressProvider, AgentRunController())
                .compact(JSONArray().put(messages.getJSONObject(0)), 0)
        }.code)
    }

    @Test
    fun fixedPrefixBeyondWindowSkipsSummaryAndEntersCooldown() {
        val messages = JSONArray().put(JSONObject().put("role", "system").put("content", "固定规则".repeat(3_000)))
            .put(AgentConversationCodec.userTextMessage("当前任务"))
            .put(JSONObject().put("role", "assistant").put("content", "x".repeat(12_000)))
        var calls = 0
        val session = AgentContextSession(config.copy(contextWindow = 1_000), messages, 1, "test",
            provider { _, _ -> calls++; response("完成检查。") }, AgentRunController(), {}, {})
        session.observeInputTokens(1_000)
        session.compact()
        val saved = session.snapshot()!!
        // 固定规则已超过缩减目标；必须在 LLM 前短路，保留完整上下文。
        assertFalse(saved.messages.any { it.contextSummary })
        assertEquals("x".repeat(12_000), messages.getJSONObject(2).getString("content"))
        assertTrue(saved.tokenBaseline!!.compactionCooldownRemaining > 0)
        session.compact()
        assertEquals(0, calls)
    }

    @Test
    fun repeatedCompactionsIncrementArchiveIdAndFallBackIfModelAttemptsToolCall() {
        val firstMessages = jsonHistory()
        val firstCompacted = AgentContextCompactor(
            config = config,
            provider = provider { _, _ -> response("第一段摘要。") },
            controller = AgentRunController(),
            mainTools = AgentToolCatalog.build(terminalTools = false, browserTools = false),
            mainSessionId = "s1",
            enableCacheReuse = true,
        ).compactWithOutcome(firstMessages, 1)
        assertEquals("fold-1", firstCompacted.archiveId)

        val secondMessages = JSONArray(firstCompacted.messages.toString()).apply {
            put(AgentConversationCodec.userTextMessage("新一轮任务"))
            put(JSONObject().put("role", "assistant").put("content", "后续结果 ".repeat(1500)))
        }
        var attempts = 0
        val secondCompacted = AgentContextCompactor(
            config = config,
            provider = provider { request, emit ->
                attempts++
                if (attempts == 1) {
                    assertTrue(request.tools.length() > 0)
                    emit(ProviderEvent.BlockStart(AssistantBlockKind.TOOL_CALL, 0, "c1", "get_current_context"))
                    response("")
                } else {
                    assertEquals(0, request.tools.length())
                    response("合并后的第二段摘要。")
                }
            },
            controller = AgentRunController(),
            mainTools = AgentToolCatalog.build(terminalTools = false, browserTools = false),
            mainSessionId = "s1",
            enableCacheReuse = true,
        ).compactWithOutcome(secondMessages, 1)
        assertEquals(2, attempts)
        assertEquals("fold-2", secondCompacted.archiveId)
        assertTrue(secondCompacted.messages.toString().contains("fold-2"))
    }

    @Test
    fun manualCompactionPreservesConversationHistoryAndScheduledTaskTools() {
        assertTrue(AgentRuntimeRunExecutor.supportsHistoryTool(AgentRuntimeWire.OP_CHAT))
        assertTrue(AgentRuntimeRunExecutor.supportsHistoryTool(AgentRuntimeWire.OP_COMPACT))
        assertFalse(AgentRuntimeRunExecutor.supportsHistoryTool(AgentRuntimeWire.OP_REWRITE_REPLY))

        val chatAdditionalTools = AgentRuntimeRunExecutor.buildRunTools(
            mcpTools = JSONArray(),
            subagentAllowed = true,
            includeHistoryTool = AgentRuntimeRunExecutor.supportsHistoryTool(AgentRuntimeWire.OP_CHAT),
            includeCharacterMemoryTools = false,
            includeScheduledManageTool = true,
        )
        val compactAdditionalTools = AgentRuntimeRunExecutor.buildRunTools(
            mcpTools = JSONArray(),
            subagentAllowed = true,
            includeHistoryTool = AgentRuntimeRunExecutor.supportsHistoryTool(AgentRuntimeWire.OP_COMPACT),
            includeCharacterMemoryTools = false,
            includeScheduledManageTool = true,
        )
        assertEquals(chatAdditionalTools.toString(), compactAdditionalTools.toString())

        val capturedRequests = mutableListOf<ProviderRequest>()
        val recordingProvider = provider { request, _ ->
            capturedRequests += request
            response("已完成。")
        }

        AgentModelClient.complete(
            config = config,
            prompt = "继续",
            toolExecutor = AgentModelClient.ToolExecutor { error("不应执行工具") },
            history = history(),
            provider = recordingProvider,
            sessionId = "manual-compact-session",
            additionalTools = chatAdditionalTools,
        )
        AgentModelClient.complete(
            config = config,
            prompt = "",
            toolExecutor = AgentModelClient.ToolExecutor { error("不应执行工具") },
            history = history(),
            provider = recordingProvider,
            sessionId = "manual-compact-session",
            compactOnly = true,
            additionalTools = compactAdditionalTools,
        )

        val chatRequest = capturedRequests.first { it.purpose == ProviderRequestPurpose.CHAT }
        val compactRequest = capturedRequests.first { it.purpose == ProviderRequestPurpose.COMPACTION }
        val compactToolNames = (0 until compactRequest.effectiveTools.length()).map { index ->
            compactRequest.effectiveTools.getJSONObject(index).getJSONObject("function").getString("name")
        }
        assertTrue(AgentConversationToolCatalog.READ_HISTORY in compactToolNames)
        assertTrue("scheduled_tasks" in compactToolNames)
        assertEquals(chatRequest.effectiveTools.toString(), compactRequest.effectiveTools.toString())
    }

    @Test
    fun cacheReuseCopiesTheProjectedMainPrefixByteForByte() {
        val messages = jsonHistory()
        val firstUser = AgentConversationCodec.userMessage("first question", listOf(
            AgentModelClient.ModelImage("data:image/png;base64,REPLAY_IMAGE", "image/png", 10),
        ))
        AssistantScreenContextProjection.attach(firstUser, "REPLAY_SCREEN")
        OpenVikingContextProjection.attach(firstUser, "REPLAY_REMOTE_CONTEXT")
        messages.put(1, firstUser)
        val firstAssistant = messages.getJSONObject(2)
        firstAssistant.put("reasoning_content", "REPLAY_REASONING")
        firstAssistant.put("tool_calls", JSONArray("""[{"id":"call","type":"function","function":{"name":"fixture","arguments":"{ }"}}]"""))
        val withResult = JSONArray()
        for (index in 0 until messages.length()) {
            withResult.put(messages.getJSONObject(index))
            if (index == 2) withResult.put(JSONObject().put("role", "tool")
                .put("tool_call_id", "call").put("content", "REPLAY_RESULT"))
        }
        val main = AssistantScreenContextProjection.project(withResult)
        val tools = AgentToolCatalog.build(terminalTools = false, browserTools = false)
        var requests = 0
        AgentContextCompactor(config, provider { request, _ ->
            requests++
            assertSame(config, request.config)
            assertEquals("stable-main-session", request.sessionId)
            assertEquals(tools.toString(), request.tools.toString())
            assertNull(request.outputLimit)
            for (index in 0 until request.messages.length() - 1) {
                assertEquals(main.getJSONObject(index).toString(), request.messages.getJSONObject(index).toString())
            }
            val prefix = request.messages.toString()
            listOf("REPLAY_IMAGE", "REPLAY_SCREEN", "REPLAY_REMOTE_CONTEXT", "REPLAY_REASONING", "REPLAY_RESULT").forEach {
                assertTrue(prefix.contains(it))
            }
            response("已保留工具结果。")
        }, AgentRunController(), mainTools = tools,
            mainSessionId = "stable-main-session", enableCacheReuse = true,
        ).compactWithOutcome(withResult, 1)
        assertEquals(1, requests)
    }

    @Test
    fun overflowingCachePrefixFallsBackToBoundedIsolatedSummary() {
        var requests = 0
        AgentContextCompactor(config, provider { request, _ ->
            if (requests++ == 0) {
                assertTrue(request.tools.length() > 0)
                throw AgentModelFailure("CONTEXT_OVERFLOW", false, "fixture")
            }
            assertEquals(0, request.tools.length())
            assertNotNull(request.outputLimit)
            response("已完成此前任务。")
        }, AgentRunController(), mainTools = AgentToolCatalog.build(terminalTools = false, browserTools = false),
            enableCacheReuse = true,
        ).compactWithOutcome(jsonHistory(), 1)
        assertEquals(2, requests)
    }

    @Test
    fun invalidCacheSummaryFallsBackToBoundedIsolatedSummary() {
        for (invalid in listOf("", "null", "长".repeat(48_001))) {
            var requests = 0
            AgentContextCompactor(config, provider { request, _ ->
                if (requests++ == 0) {
                    assertTrue(request.tools.length() > 0)
                    response(invalid)
                } else {
                    assertEquals(0, request.tools.length())
                    val limit = Regex("不超过 (\\d+) 字符").find(request.messages.toString())!!.groupValues[1].toInt()
                    assertEquals(minOf(16_384, limit), request.outputLimit)
                    assertTrue(limit in 128 until 24_000)
                    response("保留已核实的事实。")
                }
            }, AgentRunController(), mainTools = AgentToolCatalog.build(terminalTools = false, browserTools = false),
                enableCacheReuse = true,
            ).compactWithOutcome(jsonHistory(), 1)
            assertEquals(2, requests)
        }
    }

    @Test
    fun automaticScreenContentIsNotCopiedIntoCompactionInput() {
        val messages = JSONArray().put(JSONObject().put("role", "system").put("content", "规则"))
        val user = AgentConversationCodec.userTextMessage("保留最新问题")
        AssistantScreenContextProjection.attach(user, "PRIVATE_AUTOMATIC_SCREEN_CONTENT")
        OpenVikingContextProjection.attach(user, "PRIVATE_CURRENT_REMOTE_CONTEXT")
        messages.put(user)
        messages.put(JSONObject().put("role", "assistant").put("content", "已完成的步骤".repeat(2_000)))
        val compacted = AgentContextCompactor(config, provider { request, _ ->
            assertFalse(request.messages.toString().contains("PRIVATE_AUTOMATIC_SCREEN_CONTENT"))
            assertFalse(request.messages.toString().contains("PRIVATE_CURRENT_REMOTE_CONTEXT"))
            assertNotNull(request.outputLimit)
            response("已完成此前的任务。")
        }, AgentRunController(), enableCacheReuse = true).compact(messages, 1)
        val stored = AgentConversationCodec.encodeTranscriptForStorage(AgentConversationCodec.transcript(compacted, 1))
        val live = AssistantScreenContextProjection.project(compacted).toString()
        assertTrue(OpenVikingContextProjection.hasContext(compacted.getJSONObject(2)))
        listOf("PRIVATE_AUTOMATIC_SCREEN_CONTENT", "PRIVATE_CURRENT_REMOTE_CONTEXT").forEach {
            assertTrue(live.contains(it))
            assertFalse(stored.contains(it))
        }
    }

    @Test
    fun protectedUserWithOpenVikingMemoryReusesTheWirePrefixOnce() {
        val memory = OpenVikingContextProjection.render("PRIVATE_REMOTE_FACT")
        val user = AgentConversationCodec.userTextMessage("继续检查")
        OpenVikingContextProjection.attach(user, memory)
        val call = AgentModelClient.ToolCall("read", "fixture", "{}")
        val messages = JSONArray().put(JSONObject().put("role", "system").put("content", "规则")).put(user)
            .put(AgentConversationCodec.assistantHistoryMessage(JSONObject().put("content", ""), listOf(call)))
            .put(AgentConversationCodec.toolResultMessage(call, AgentModelClient.ToolResult("证据".repeat(1_500))))
        val projected = AssistantScreenContextProjection.project(messages)
        val chat = OpenAiChatCompletionsProvider.buildRequestJson(config, projected, JSONArray())
            .getJSONArray("messages")
        for (firstSummary in listOf(null, memory, "已检查文件。 PRIVATE_REMOTE_FACT")) {
            var requests = 0
            val compacted = AgentContextCompactor(config, provider { request, _ ->
                if (++requests == 1) {
                    assertNull(request.outputLimit)
                    val body = OpenAiChatCompletionsProvider.buildRequestJson(
                        request.config, request.messages, request.tools, request.purpose,
                    ).getJSONArray("messages")
                    assertEquals(chat.toString(), body.apply { remove(length() - 1) }.toString())
                    assertEquals(1, Regex("<remote_memory ").findAll(request.messages.toString()).count())
                    response(firstSummary ?: "已检查文件。")
                } else {
                    assertNotNull(request.outputLimit)
                    assertFalse(request.messages.toString().contains("PRIVATE_REMOTE_FACT"))
                    response("已检查文件。")
                }
            }, AgentRunController(), enableCacheReuse = true).compact(messages, 1)
            assertEquals(if (firstSummary == null) 1 else 2, requests)
            val stored = AgentConversationCodec.transcript(compacted, 1)
            assertEquals("继续检查", stored.single { it.role == "user" }.content)
            assertFalse(AgentConversationCodec.encodeTranscriptForStorage(stored).contains("PRIVATE_REMOTE_FACT"))
            assertEquals(memory, OpenVikingContextProjection.contextOf(compacted.getJSONObject(2)))
            assertEquals(1, Regex("<remote_memory ").findAll(AssistantScreenContextProjection.project(compacted).toString()).count())
        }
    }

    @Test
    fun geminiCompactionPromptKeepsTheActiveUserProjectionWithoutARunMarker() {
        val original = JSONArray().put(AgentConversationCodec.userTextMessage("当前任务"))
            .put(JSONObject().put("role", "assistant").put("content", "已完成".repeat(1_500)))
        val gemini = config.copy(
            providerType = ProviderTypes.GEMINI,
            model = "gemini-2.5-pro",
            thinkingEnabled = true,
            reasoningEffort = ReasoningEffort.DEFAULT,
        )
        val tools = JSONArray()
        val chatSteps = GeminiInteractionsRequest.build(gemini, original, tools).getJSONArray("input")
        val chatParts = VertexGenerateContentRequest.build(gemini, original, tools).getJSONArray("contents")
        AgentContextCompactor(gemini, provider { request, _ ->
            assertNull(request.outputLimit)
            val compactionSteps = GeminiInteractionsRequest.build(gemini, request.messages, tools, request.purpose)
                .getJSONArray("input")
            assertEquals(chatSteps.getJSONObject(0).toString(), compactionSteps.getJSONObject(0).toString())
            val compactionParts = VertexGenerateContentRequest.build(gemini, request.messages, tools, request.purpose)
                .getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
            val parts = chatParts.getJSONObject(0).getJSONArray("parts")
            for (index in 0 until parts.length()) {
                assertEquals(parts.getJSONObject(index).toString(), compactionParts.getJSONObject(index).toString())
            }
            response("已完成任务。")
        }, AgentRunController(), enableCacheReuse = true).compact(original, 0)
    }

    @Test
    fun compactionReusesMainPrefixToolsAndSessionIdWithoutLeakingObservationsOrScreenContext() {
        val history = (1..4).flatMap { turn ->
            listOf(
                AgentModelClient.ConversationMessage("user", "历史任务 $turn"),
                AgentModelClient.ConversationMessage("assistant", "历史响应 $turn ".repeat(1_000)),
            )
        }
        val events = mutableListOf<AgentEvent>()
        val capturedRequests = mutableListOf<ProviderRequest>()
        var round = 0
        val provider = provider { request, emit ->
            capturedRequests += ProviderRequest(
                config = request.config,
                messages = JSONArray(request.messages.toString()),
                tools = JSONArray(request.tools.toString()),
                sessionId = request.sessionId,
                purpose = request.purpose,
            )
            if (request.purpose == ProviderRequestPurpose.COMPACTION) {
                emit(
                    ProviderEvent.Usage(
                        AgentTokenUsage(
                            contextTokens = 45_500,
                            inputTokens = 45_500,
                            outputTokens = 180,
                            cachedTokens = 44_000,
                            cacheWriteTokens = 300,
                        ),
                    ),
                )
                response("已归档此前历史与工具结果。\n关键实体与线索：get_current_context")
            } else if (round++ == 0) {
                emit(ProviderEvent.Usage(AgentTokenUsage(inputTokens = 45_000, cachedTokens = 40_000)))
                ProviderResponse(
                    JSONObject()
                        .put("role", "assistant")
                        .put("content", "")
                        .put("finish_reason", "tool_calls")
                        .put(
                            "tool_calls",
                            JSONArray().put(
                                JSONObject()
                                    .put("id", "call-1")
                                    .put("type", "function")
                                    .put(
                                        "function",
                                        JSONObject()
                                            .put("name", "get_current_context")
                                            .put("arguments", "{}"),
                                    ),
                            ),
                        ),
                )
            } else {
                emit(ProviderEvent.Usage(AgentTokenUsage(inputTokens = 4_000, cachedTokens = 2_000)))
                response("全部完成")
            }
        }
        val result = AgentModelClient.complete(
            config = config.copy(contextWindow = 50_000),
            prompt = "当前问题",
            toolExecutor = AgentModelClient.ToolExecutor {
                AgentModelClient.ToolResult(
                    content = """{"ok":true}""",
                    images = listOf(
                        AgentModelClient.ModelImage("data:image/png;base64,PRIVATE_OBS_IMAGE", "image/png", 16),
                    ),
                )
            },
            history = history,
            provider = provider,
            sessionId = "stable-conv-session",
            assistantScreenContext = "PRIVATE_AUTOMATIC_SCREEN_CONTENT",
            additionalTools = JSONArray().put(AgentConversationToolCatalog.schema()),
            toolFilter = { tools ->
                JSONArray((0 until tools.length()).map(tools::getJSONObject).filter {
                    it.getJSONObject("function").getString("name") in setOf("get_current_context", AgentConversationToolCatalog.READ_HISTORY)
                })
            },
            onEvent = events::add,
        )

        assertEquals("全部完成", result.content)
        val mainRound1 = capturedRequests.first { it.purpose == ProviderRequestPurpose.CHAT }
        val compactionReq = capturedRequests.first { it.purpose == ProviderRequestPurpose.COMPACTION }
        assertEquals("stable-conv-session", compactionReq.sessionId)
        assertEquals(mainRound1.effectiveTools.toString(), compactionReq.effectiveTools.toString())
        assertEquals(mainRound1.messages.getJSONObject(0).toString(), compactionReq.messages.getJSONObject(0).toString())
        assertFalse(compactionReq.messages.toString().contains("PRIVATE_OBS_IMAGE"))
        assertFalse(compactionReq.messages.toString().contains("PRIVATE_AUTOMATIC_SCREEN_CONTENT"))
        assertTrue(compactionReq.messages.toString().contains("历史任务 1"))
        assertTrue(compactionReq.messages.toString().contains("当前问题"))
        assertEquals(
            true,
            compactionReq.messages.getJSONObject(compactionReq.messages.length() - 1)
                .optBoolean("_eta_compaction_prompt"),
        )
        val completedCompaction = events.filterIsInstance<AgentEvent.ContextCompaction>()
            .single { it.phase == AgentEvent.ContextCompaction.PHASE_COMPLETED }
        assertEquals("fold-1", completedCompaction.archiveId)
        assertEquals(45_500, completedCompaction.usage?.inputTokens)
        assertEquals(44_000, completedCompaction.usage?.cachedTokens)
        assertEquals(300, completedCompaction.usage?.cacheWriteTokens)
        assertEquals(AgentTokenUsage.REQUEST_KIND_COMPACTION, completedCompaction.usage?.requestKind)
        val snapshot = checkNotNull(result.contextSnapshot)
        val summaryMsg = snapshot.messages.first { it.contextSummary }
        assertEquals("fold-1", summaryMsg.compactionArchiveId)
        assertTrue(summaryMsg.content.contains("fold-1"))
        assertTrue(summaryMsg.content.contains(AgentConversationToolCatalog.READ_HISTORY))
    }

    @Test
    fun summaryInputPreservesToolTextWithoutLeakingOpaqueReasoningOrImages() {
        val messages = JSONArray().put(JSONObject().put("role", "system").put("content", "规则"))
        messages.put(AgentConversationCodec.userTextMessage("旧任务"))
        val assistant = JSONObject().put("role", "assistant").put("content", "读取结果")
            .put("reasoning_content", "PRIVATE_THINKING")
            .put("tool_calls", JSONArray().put(JSONObject().put("id", "sensitive").put("type", "function")
                .put("function", JSONObject().put("name", "read_secret").put("arguments", "SECRET_ARGUMENT"))))
        ResponsesEphemeralState.attachOutputItems(assistant, JSONArray().put(JSONObject().put("encrypted", "OPAQUE_SECRET")))
        messages.put(assistant)
        messages.put(JSONObject().put("role", "tool").put("tool_call_id", "sensitive").put("content", "SECRET_RESULT"))
        history().forEach { messages.put(AgentConversationCodec.toJsonObject(it)) }
        val pending = AgentConversationCodec.userMessage("瞬时观察", listOf(
            AgentModelClient.ModelImage("data:image/png;base64,PRIVATE_IMAGE", "image/png", 10),
        )).put("_eta_observation", true)
        messages.put(pending)
        val compacted = AgentContextCompactor(config, provider { request, _ ->
            val text = request.messages.toString()
            assertTrue(text.contains("SECRET_ARGUMENT"))
            assertTrue(text.contains("SECRET_RESULT"))
            listOf("PRIVATE_THINKING", "OPAQUE_SECRET", "PRIVATE_IMAGE").forEach {
                assertFalse("摘要包含敏感数据 $it", text.contains(it))
            }
            response("已读取过信息，原始敏感结果未保留。")
        }, AgentRunController()).compact(messages, 1)
        assertSame(pending, compacted.getJSONObject(compacted.length() - 1))
        assertFalse(compacted.toString().contains("OPAQUE_SECRET"))
    }

    private fun history() = (1..6).flatMap { turn -> listOf(
        AgentModelClient.ConversationMessage("user", "问题 $turn"),
        AgentModelClient.ConversationMessage("assistant", "事实 ".repeat(1000)),
    ) }

    private fun jsonHistory() = JSONArray().put(JSONObject().put("role", "system").put("content", "固定规则")).also {
        history().forEach { message -> it.put(AgentConversationCodec.toJsonObject(message)) }
    }

    private fun response(text: String, stop: String = "stop") = ProviderResponse(
        JSONObject().put("role", "assistant").put("content", text).put("finish_reason", stop),
    )

    private fun provider(block: (ProviderRequest, (ProviderEvent) -> Unit) -> ProviderResponse) = object : AgentProviderClient {
        override val id = "fixture"
        override val capabilities = ProviderCapabilities(EndpointKind.CHAT_COMPLETIONS, true, true, true, true, false, false)
        override fun complete(request: ProviderRequest, runController: AgentRunController, onEvent: (ProviderEvent) -> Unit): ProviderResponse =
            block(request, onEvent)
    }
}
