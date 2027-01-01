package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.model.catalog.AgentConversationToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentToolCatalog
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentModelExecutionException
import io.github.mangi.eta.agent.model.provider.AgentModelFailure
import io.github.mangi.eta.agent.model.provider.AgentProviderClient
import io.github.mangi.eta.agent.model.provider.AssistantBlockKind
import io.github.mangi.eta.agent.model.provider.AssistantStopReason
import io.github.mangi.eta.agent.model.provider.EndpointKind
import io.github.mangi.eta.agent.model.provider.ProviderCapabilities
import io.github.mangi.eta.agent.model.provider.ProviderEvent
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import io.github.mangi.eta.agent.model.provider.ProviderRequestPurpose
import io.github.mangi.eta.agent.model.provider.ProviderResponse
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.agent.runtime.AgentRuntimeRunExecutor
import io.github.mangi.eta.agent.runtime.AgentTokenUsage
import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeWire
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AgentContextCompactionTest {
    @Test
    fun automaticScreenContentIsNotCopiedIntoCompactionInput() {
        val messages = typedHistory()
        val user = AssistantScreenContextProjection.attach(
            AgentMessage.userText("保留最新问题"),
            "PRIVATE_AUTOMATIC_SCREEN_CONTENT",
        )
        messages += user
        val compacted = AgentContextCompactor(
            config,
            provider { request, _ ->
                assertFalse(request.messages.toString().contains("PRIVATE_AUTOMATIC_SCREEN_CONTENT"))
                response("已完成此前的任务。")
            },
            AgentRunController(),
        ).compact(messages, 1)
        assertFalse(
            AgentConversationCodec.encodeTranscriptForStorage(
                AgentConversationCodec.transcript(compacted, 1),
            ).contains("PRIVATE_AUTOMATIC_SCREEN_CONTENT"),
        )
        assertTrue(AssistantScreenContextProjection.project(compacted).toString().contains("PRIVATE_AUTOMATIC_SCREEN_CONTENT"))
    }

    private val config = AgentModelClient.ModelConfig(
        baseUrl = "https://example.invalid",
        apiKey = "fixture",
        model = "fixture",
        systemPrompt = "固定约束",
        contextWindow = 128_000,
    )

    @Test
    fun largeHistoryWithoutUsageDoesNotTriggerCompaction() {
        val original = "历史事实".repeat(40_000)
        var requests = 0
        val result = AgentModelClient.complete(
            config,
            "继续",
            AgentModelClient.ToolExecutor { error("不应执行工具") },
            history = listOf(AgentModelClient.ConversationMessage("assistant", original)),
            provider = provider { request, _ ->
                requests++
                assertEquals(ProviderRequestPurpose.CHAT, request.purpose)
                assertTrue(request.messages.toString().contains(original))
                response("完成")
            },
        )
        assertEquals(1, requests)
        assertNull(result.contextSnapshot)
    }

    @Test
    fun interruptedToolBatchKeepsCompletedResultAndMarksOnlyUnknownResults() {
        val call = AgentModelClient.ConversationMessage(
            "assistant",
            "",
            toolCallsJson = """[
            {"id":"a","type":"function","function":{"name":"fixture","arguments":"{}"}},
            {"id":"b","type":"function","function":{"name":"fixture","arguments":"{}"}}]""",
        )
        val completed = AgentModelClient.ConversationMessage("tool", "真实完成结果", toolCallId = "a")
        val restored = AgentToolBatchRecovery.completeInterrupted(listOf(call, completed))
        assertEquals(completed, restored[1])
        assertEquals("b", restored.last().toolCallId)
        assertTrue(restored.last().content.contains("TOOL_INTERRUPTED"))
        assertEquals(restored, AgentToolBatchRecovery.completeInterrupted(restored))
    }

    @Test
    fun automaticCompactionPreservesIncrementalTranscriptAndLatestRequest() {
        val history = (1..8).flatMap { turn ->
            listOf(
                AgentModelClient.ConversationMessage("user", "第 $turn 个任务"),
                AgentModelClient.ConversationMessage("assistant", "事实 $turn ".repeat(2200)),
            )
        }
        val events = mutableListOf<AgentEvent>()
        var summaries = 0
        val snapshots = mutableListOf<AgentContextSnapshot>()
        val provider = provider { request, emit ->
            if (request.purpose == ProviderRequestPurpose.COMPACTION) {
                summaries++
                assertTrue(request.effectiveTools.isNotEmpty())
                response("已完成前面的任务，继续处理最新请求。")
            } else {
                assertTrue(request.messages.toString().contains("最新请求必须保留"))
                assertTrue(request.messages.toString().contains("固定约束"))
                emit(ProviderEvent.Usage(AgentTokenUsage(inputTokens = 45_000)))
                response("完成最新请求")
            }
        }
        val result = AgentModelClient.complete(
            config.copy(contextWindow = 50_000),
            "最新请求必须保留",
            AgentModelClient.ToolExecutor { error("不应执行工具") },
            history = history,
            provider = provider,
            onContextSnapshot = snapshots::add,
            onEvent = events::add,
        )
        assertTrue(summaries > 0)
        assertEquals(listOf("完成最新请求"), result.transcript.map { it.content })
        val snapshot = checkNotNull(result.contextSnapshot)
        assertTrue(snapshot.messages.any { it.contextSummary })
        // 热尾窗保留最近完整闭合轮次：最新用户请求与其回答成对留存，不再把已答完的 user 悬空留在末尾。
        assertTrue(snapshot.messages.any { it.role == "user" && it.content == "最新请求必须保留" })
        assertEquals("assistant", snapshot.messages.last().role)
        assertEquals("完成最新请求", snapshot.messages.last().content)
        assertEquals(9, snapshot.consumedUserTurns)
        assertTrue(events.filterIsInstance<AgentEvent.ContextCompaction>().any { it.phase == "completed" })
        assertTrue(snapshots.all { AgentContextSnapshot.decode(it.encode()) == it })
    }

    @Test
    fun manualCompactionDoesNotCreateUserOrAssistantTranscript() {
        val result = AgentModelClient.complete(
            config,
            "",
            AgentModelClient.ToolExecutor { error("不应执行工具") },
            history = history(),
            compactOnly = true,
            provider = provider { request, _ ->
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
        val original = typedHistory()
        val before = original.toList()
        val session = AgentContextSession(
            config,
            original,
            1,
            "operation",
            provider { _, _ -> response("半截摘要", "length") },
            AgentRunController(),
            {},
            { fail("不应提交快照") },
        )
        assertThrows(AgentModelFailure::class.java) { session.compact(force = true) }
        assertEquals(before, original)
        assertNull(session.snapshot())
    }

    @Test
    fun cancellationAndPersistenceFailureKeepOriginalContext() {
        for (cancel in listOf(true, false)) {
            val original = typedHistory()
            val before = original.toList()
            val controller = AgentRunController()
            val session = AgentContextSession(
                config,
                original,
                1,
                "operation",
                provider { _, _ ->
                    if (cancel) controller.cancel()
                    response("有界摘要")
                },
                controller,
                {},
                { throw IllegalStateException("fixture storage failure") },
            )
            assertThrows(Exception::class.java) { session.compact(force = true) }
            assertEquals(before, original)
            assertNull(session.snapshot())
        }
    }

    @Test
    fun summaryInputStripsOpaqueReasoningAndImagesWhilePreservingToolContext() {
        val messages = mutableListOf<AgentMessage>(AgentMessage.system("规则"))
        messages += AgentMessage.userText("旧任务")
        val assistant = AgentMessage.assistant(
            content = "读取结果",
            reasoningContent = "PRIVATE_THINKING",
            toolCalls = listOf(AgentModelClient.ToolCall("call_ctx", "search_notes", """{"query":"行程"}""")),
            replayState = ProviderReplayState.OpenAiResponses(
                outputItemsJson = listOf(JSONObject().put("encrypted", "OPAQUE_SECRET").toString()),
            ),
        )
        messages += assistant
        messages += AgentMessage.ToolResult(toolCallId = "call_ctx", content = """{"ok":true,"note":"周五出差"}""")
        history().mapNotNull(AgentConversationCodec::toAgentMessage).forEach(messages::add)
        val pending = AgentMessage.user(
            text = "瞬时观察",
            images = listOf(AgentModelClient.ModelImage("data:image/png;base64,PRIVATE_IMAGE", "image/png", 10)),
            origin = AgentUserTurnOrigin.OBSERVATION,
        )
        messages += pending
        val compacted = AgentContextCompactor(
            config,
            provider { request, _ ->
                val text = request.messages.toString()
                listOf("PRIVATE_THINKING", "OPAQUE_SECRET", "PRIVATE_IMAGE").forEach {
                    assertFalse("摘要包含非文本内部数据 $it", text.contains(it))
                }
                assertTrue(text.contains("周五出差"))
                response("已整理历史上下文。")
            },
            AgentRunController(),
        ).compact(messages, 1)
        assertSame(pending, compacted.last())
        assertFalse(compacted.toString().contains("OPAQUE_SECRET"))
    }

    @Test
    fun toolBatchCannotBeSplitUntilEveryResultIsPresent() {
        val call = AgentMessage.assistant(
            toolCalls = listOf(
                AgentModelClient.ToolCall("a", "fixture", "{}"),
                AgentModelClient.ToolCall("b", "fixture", "{}"),
            ),
        )
        val messages = listOf(
            call,
            AgentMessage.ToolResult(toolCallId = "a", content = ""),
            AgentMessage.ToolResult(toolCallId = "b", content = ""),
            AgentMessage.userText("继续"),
        )
        assertFalse(AgentContextCompactor.canSplit(messages, 1))
        assertFalse(AgentContextCompactor.canSplit(messages, 2))
        assertTrue(AgentContextCompactor.canSplit(messages, 3))
    }

    @Test
    fun signedAnthropicToolRoundCannotCompactBeforeReturningToolResults() {
        val messages = typedHistory()
        messages += AgentMessage.userText("继续查询")
        val assistant = AgentMessage.Assistant(
            blocks = listOf(
                AgentAssistantBlock.Thinking(thinking = "", signature = "CURRENT_SIGNATURE"),
                AgentAssistantBlock.ToolCall(id = "toolu_current", name = "device_info", argumentsJson = "{}"),
            ),
            stopReason = AssistantStopReason.TOOL_USE,
            rawStopReason = "tool_use",
            replayState = ProviderReplayState.AnthropicSignedTurn(),
        )
        messages += assistant
        messages += AgentMessage.ToolResult(toolCallId = "toolu_current", content = "工具结果")
        val original = messages.toList()
        val session = AgentContextSession(
            config,
            messages,
            1,
            "operation",
            provider { _, _ ->
                fail("签名未用前不能改写历史")
                response("不应执行")
            },
            AgentRunController(),
            {},
            { fail("不应提交快照") },
        )

        val failure = assertThrows(AgentModelFailure::class.java) {
            session.compact(force = true)
        }
        assertEquals("ANTHROPIC_THINKING_CONTEXT_LOCKED", failure.code)
        assertEquals(original, messages)
        assertNull(session.snapshot())
    }

    @Test
    fun compactionDropsCompletedAnthropicSignaturesAfterChangingPrefix() {
        val messages = typedHistory()
        messages += AgentMessage.userText("已完成的工具任务")
        val assistant = AgentMessage.Assistant(
            blocks = listOf(
                AgentAssistantBlock.Thinking(thinking = "", signature = "STALE_SIGNATURE"),
                AgentAssistantBlock.Text(text = "读取中"),
                AgentAssistantBlock.ToolCall(id = "toolu_old", name = "device_info", argumentsJson = "{}"),
            ),
            stopReason = AssistantStopReason.TOOL_USE,
            rawStopReason = "tool_use",
            replayState = ProviderReplayState.AnthropicSignedTurn(),
        )
        messages += assistant
        messages += AgentMessage.ToolResult(toolCallId = "toolu_old", content = "完成")
        messages += AgentMessage.assistant(content = "查询完成")
        messages += AgentMessage.userText("新的问题")

        val compacted = AgentContextCompactor(
            config,
            provider { _, _ -> response("此前任务已完成。") },
            AgentRunController(),
        ).compact(messages, 1)

        assertFalse(compacted.toString().contains("STALE_SIGNATURE"))
        assertTrue(compacted.toString().contains("新的问题"))
        // 热尾窗保留最近已完成的工具轮次原文（同时已剥离过期签名）；全量折叠（retainRecentTail=false）则将其一并折入摘要。
        assertTrue(compacted.toString().contains("toolu_old"))
        val fullCompacted = AgentContextCompactor(
            config,
            provider { _, _ -> response("此前任务已完成。") },
            AgentRunController(),
        ).compact(messages, 1, retainRecentTail = false)
        assertFalse(fullCompacted.toString().contains("STALE_SIGNATURE"))
        assertTrue(fullCompacted.toString().contains("新的问题"))
        assertFalse(fullCompacted.toString().contains("toolu_old"))
    }

    @Test
    fun overflowClassificationDoesNotTreatEveryBadRequestAsCapacityFailure() {
        assertEquals(
            "CONTEXT_OVERFLOW",
            AgentModelFailure.http(
                400,
                """{"error":{"code":"context_length_exceeded","message":"private fixture"}}""",
            ).code,
        )
        assertEquals(
            "CONTEXT_OVERFLOW",
            AgentModelFailure.http(
                400,
                """{"error":{"type":"invalid_request_error","message":"prompt is too long: fixture"}}""",
            ).code,
        )
        assertEquals(
            "HTTP_400",
            AgentModelFailure.http(
                400,
                """{"error":{"message":"invalid tool parameter"}}""",
            ).code,
        )
    }

    @Test
    fun explicitOverflowFailsWithoutCompactionOrReplay() {
        var normalRequests = 0
        var summaryRequests = 0
        val failure = assertThrows(AgentModelExecutionException::class.java) {
            AgentModelClient.complete(
                config,
                "继续",
                AgentModelClient.ToolExecutor { error("不应执行工具") },
                history = history(),
                provider = provider { request, emit ->
                    if (request.purpose == ProviderRequestPurpose.COMPACTION) {
                        summaryRequests++
                        response("之前的任务已完成。")
                    } else if (normalRequests++ == 0) {
                        emit(ProviderEvent.BlockDelta(AssistantBlockKind.THINKING, 0, "失败思考"))
                        throw AgentModelFailure("CONTEXT_OVERFLOW", false, "fixture")
                    } else {
                        response("完成")
                    }
                },
            )
        }
        assertEquals("CONTEXT_OVERFLOW", (failure.cause as AgentModelFailure).code)
        assertEquals(1, normalRequests)
        assertEquals(0, summaryRequests)
        assertTrue(failure.transcript.isEmpty())
    }

    @Test
    fun hostedToolOverflowDoesNotReplayOrStartCompaction() {
        var requests = 0
        val error = assertThrows(AgentModelExecutionException::class.java) {
            AgentModelClient.complete(
                config,
                "查询",
                AgentModelClient.ToolExecutor { error("不应执行工具") },
                history = history(),
                provider = provider { _, emit ->
                    requests++
                    emit(ProviderEvent.HostedToolStarted("hosted", "web_search"))
                    throw AgentModelFailure("CONTEXT_OVERFLOW", false, "fixture")
                },
            )
        }
        assertEquals(1, requests)
        assertFalse((error.cause as AgentModelFailure).retryable)
    }

    @Test
    fun summaryRequestIncludesAllCompletedHistoryInOneRequest() {
        var requests = 0
        val seen = mutableListOf<String>()
        val result = AgentContextCompactor(
            config,
            provider { request, _ ->
                requests++
                val historyText = (request.messages[1] as AgentMessage.User).plainText()
                seen += historyText
                response("之前的工作已完成。")
            },
            AgentRunController(),
        ).compact(typedHistory(), 1)
        assertEquals(1, requests)
        for (turn in 1..4) assertTrue(seen.any { it.contains("问题 $turn") })
        assertTrue(result.toString().contains("问题 6"))
    }

    @Test
    fun completedAnswerRemainsSuccessfulWhenFinalCompactionFails() {
        val events = mutableListOf<AgentEvent>()
        val finalText = "完整结果".repeat(17_000)
        val result = AgentModelClient.complete(
            config.copy(contextWindow = 80_000),
            "继续",
            AgentModelClient.ToolExecutor { error("不应执行工具") },
            history = history(),
            provider = provider { request, emit ->
                if (request.purpose == ProviderRequestPurpose.COMPACTION) {
                    response("不完整", "length")
                } else {
                    emit(ProviderEvent.Usage(AgentTokenUsage(inputTokens = 70_000)))
                    response(finalText)
                }
            },
            onEvent = events::add,
        )
        assertEquals(finalText, result.content)
        val failedEvent = events.filterIsInstance<AgentEvent.ContextCompaction>()
            .single { it.phase == AgentEvent.ContextCompaction.PHASE_FAILED }
        assertEquals("CONTEXT_SUMMARY_TRUNCATED", failedEvent.reasonCode)
        assertTrue(failedEvent.errorDetail.isNotBlank())
        assertEquals(failedEvent.errorDetail, failedEvent.displayMessage)
        assertNotNull(result.contextSnapshot)
        assertEquals(finalText, result.contextSnapshot!!.messages.last().content)
        assertEquals(finalText, result.transcript.last().content)
    }

    @Test
    fun compactionReusesMainPrefixToolsAndSessionIdWithoutLeakingObservationsOrScreenContext() {
        val history = (1..4).flatMap { turn ->
            listOf(
                AgentModelClient.ConversationMessage("user", "历史任务 $turn"),
                AgentModelClient.ConversationMessage("assistant", "历史响应 $turn ".repeat(1500)),
            )
        }
        val events = mutableListOf<AgentEvent>()
        val capturedRequests = mutableListOf<ProviderRequest>()
        var round = 0
        val provider = provider { request, emit ->
            capturedRequests += ProviderRequest(
                config = request.config,
                messages = request.messages.toList(),
                tools = request.tools.toList(),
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
                    AgentMessage.assistant(
                        toolCalls = listOf(AgentModelClient.ToolCall("call-1", "get_current_context", "{}")),
                        stopReason = AssistantStopReason.TOOL_USE,
                        rawStopReason = "tool_calls",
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
            onEvent = events::add,
        )

        assertEquals("全部完成", result.content)
        val mainRound1 = capturedRequests.first { it.purpose == ProviderRequestPurpose.CHAT }
        val compactionReq = capturedRequests.first { it.purpose == ProviderRequestPurpose.COMPACTION }
        assertEquals("stable-conv-session", compactionReq.sessionId)
        assertEquals(mainRound1.effectiveTools.toString(), compactionReq.effectiveTools.toString())
        assertEquals(mainRound1.messages[0], compactionReq.messages[0])
        assertFalse(compactionReq.messages.toString().contains("PRIVATE_OBS_IMAGE"))
        assertFalse(compactionReq.messages.toString().contains("PRIVATE_AUTOMATIC_SCREEN_CONTENT"))
        assertTrue(compactionReq.messages.toString().contains("历史任务 1"))
        // 热尾窗保留当前未答完的活跃轮次与刚执行的工具结果，压缩请求只折叠此前已完成的旧前缀。
        assertFalse(compactionReq.messages.toString().contains("当前问题"))
        assertEquals(
            AgentUserTurnOrigin.COMPACTION_PROMPT,
            (compactionReq.messages.last() as AgentMessage.User).origin,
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
        assertTrue(snapshot.messages.any { it.role == "user" && it.content == "当前问题" })
        assertTrue(snapshot.messages.any { it.role == "tool" && it.toolCallId == "call-1" })
    }

    @Test
    fun repeatedCompactionsIncrementArchiveIdAndFallBackIfModelAttemptsToolCall() {
        val firstMessages = typedHistory()
        val firstCompacted = AgentContextCompactor(
            config = config,
            provider = provider { _, _ -> response("第一段摘要。") },
            controller = AgentRunController(),
            mainTools = AgentToolDefinition.fromJsonArray(
                AgentToolCatalog.build(terminalTools = false, browserTools = false),
            ),
            mainSessionId = "s1",
            enableCacheReuse = true,
        ).compactWithOutcome(firstMessages, 1)
        assertEquals("fold-1", firstCompacted.archiveId)

        val secondMessages = firstCompacted.messages.toMutableList().apply {
            add(AgentMessage.userText("新一轮任务"))
            add(AgentMessage.assistant(content = "后续结果 ".repeat(1500)))
        }
        var attempts = 0
        val secondCompacted = AgentContextCompactor(
            config = config,
            provider = provider { request, emit ->
                attempts++
                if (attempts == 1) {
                    assertTrue(request.tools.isNotEmpty())
                    emit(ProviderEvent.BlockStart(AssistantBlockKind.TOOL_CALL, 0, "c1", "get_current_context"))
                    response("")
                } else {
                    assertEquals(0, request.tools.size)
                    response("合并后的第二段摘要。")
                }
            },
            controller = AgentRunController(),
            mainTools = AgentToolDefinition.fromJsonArray(
                AgentToolCatalog.build(terminalTools = false, browserTools = false),
            ),
            mainSessionId = "s1",
            enableCacheReuse = true,
        ).compactWithOutcome(secondMessages, 1)
        assertEquals(2, attempts)
        assertEquals("fold-2", secondCompacted.archiveId)
        assertTrue(secondCompacted.messages.toString().contains("fold-2"))
    }

    @Test
    fun manualCompactionIncludesConversationHistoryInRunToolsMatchingChat() {
        assertTrue(AgentRuntimeRunExecutor.supportsHistoryTool(AgentRuntimeWire.OP_CHAT))
        assertTrue(AgentRuntimeRunExecutor.supportsHistoryTool(AgentRuntimeWire.OP_COMPACT))
        assertFalse(AgentRuntimeRunExecutor.supportsHistoryTool(AgentRuntimeWire.OP_REWRITE_REPLY))

        val chatAdditionalTools = AgentRuntimeRunExecutor.buildRunTools(
            mcpTools = JSONArray(),
            subagentAllowed = true,
            includeHistoryTool = AgentRuntimeRunExecutor.supportsHistoryTool(AgentRuntimeWire.OP_CHAT),
            includeCharacterMemoryTools = false,
        )
        val compactAdditionalTools = AgentRuntimeRunExecutor.buildRunTools(
            mcpTools = JSONArray(),
            subagentAllowed = true,
            includeHistoryTool = AgentRuntimeRunExecutor.supportsHistoryTool(AgentRuntimeWire.OP_COMPACT),
            includeCharacterMemoryTools = false,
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
        val compactToolNames = compactRequest.effectiveTools.map { it.name }
        assertTrue(AgentToolLoadout.GATEWAY_TOOL_NAME in compactToolNames)
        assertTrue(
            compactRequest.messages.filterIsInstance<AgentMessage.System>()
                .joinToString("\n") { it.content }
                .contains(AgentConversationToolCatalog.READ_HISTORY),
        )
        assertEquals(chatRequest.effectiveTools, compactRequest.effectiveTools)
    }

    @Test
    fun manualCompactionOfSingleCompletedTurnDoesNotLeaveAnsweredUserDangling() {
        val singleTurn = listOf(
            AgentModelClient.ConversationMessage("user", "请排查内存泄漏"),
            AgentModelClient.ConversationMessage("assistant", "已定位根因并给出修复方案。".repeat(200)),
        )
        val result = AgentModelClient.complete(
            config = config,
            prompt = "",
            toolExecutor = AgentModelClient.ToolExecutor { error("不应执行工具") },
            history = singleTurn,
            compactOnly = true,
            provider = provider { _, _ -> response("### 当前目标\n- 内存泄漏已排查完成。") },
        )
        val snapshot = checkNotNull(result.contextSnapshot)
        assertEquals(1, snapshot.messages.size)
        assertTrue(snapshot.messages.single().contextSummary)
        assertEquals(1, snapshot.messages.single().compactedUserTurns)
    }

    @Test
    fun preOutputContextOverflowAutoCompactsOnceAndRetriesCleanly() {
        var chatRequests = 0
        var compactionRequests = 0
        val events = mutableListOf<AgentEvent>()
        val result = AgentModelClient.complete(
            config = config.copy(autoCompactionEnabled = true),
            prompt = "继续完成排查",
            toolExecutor = AgentModelClient.ToolExecutor { error("不应执行工具") },
            history = history(),
            onEvent = events::add,
            provider = provider { request, _ ->
                if (request.purpose == ProviderRequestPurpose.COMPACTION) {
                    compactionRequests++
                    response("### 当前目标\n- 此前历史已压缩。")
                } else {
                    chatRequests++
                    if (chatRequests == 1) {
                        throw AgentModelFailure("CONTEXT_OVERFLOW", false, "模型上下文超过容量限制。")
                    }
                    assertTrue(request.messages.toString().contains("此前历史已压缩"))
                    assertTrue(request.messages.toString().contains("继续完成排查"))
                    response("压缩自救后完成回答")
                }
            },
        )

        assertEquals("压缩自救后完成回答", result.content)
        assertEquals(2, chatRequests)
        assertEquals(1, compactionRequests)
        assertTrue(events.filterIsInstance<AgentEvent.ContextCompaction>().any {
            it.phase == AgentEvent.ContextCompaction.PHASE_COMPLETED
        })

        // 关闭自动压缩时，CONTEXT_OVERFLOW 不触发自救，直接报错。
        var disabledCompactions = 0
        val disabledFailure = assertThrows(AgentModelExecutionException::class.java) {
            AgentModelClient.complete(
                config = config.copy(autoCompactionEnabled = false),
                prompt = "继续",
                toolExecutor = AgentModelClient.ToolExecutor { error("不应执行工具") },
                history = history(),
                provider = provider { request, _ ->
                    if (request.purpose == ProviderRequestPurpose.COMPACTION) {
                        disabledCompactions++
                        response("不应触发")
                    } else {
                        throw AgentModelFailure("CONTEXT_OVERFLOW", false, "模型上下文超过容量限制。")
                    }
                },
            )
        }
        assertEquals("CONTEXT_OVERFLOW", (disabledFailure.cause as AgentModelFailure).code)
        assertEquals(0, disabledCompactions)

        // 即使压缩后仍然溢出，每轮最多自救一次，不陷入死循环。
        var persistentChatRequests = 0
        var persistentCompactions = 0
        val persistentFailure = assertThrows(AgentModelExecutionException::class.java) {
            AgentModelClient.complete(
                config = config.copy(autoCompactionEnabled = true),
                prompt = "继续",
                toolExecutor = AgentModelClient.ToolExecutor { error("不应执行工具") },
                history = history(),
                provider = provider { request, _ ->
                    if (request.purpose == ProviderRequestPurpose.COMPACTION) {
                        persistentCompactions++
                        response("压缩摘要")
                    } else {
                        persistentChatRequests++
                        throw AgentModelFailure("CONTEXT_OVERFLOW", false, "模型上下文超过容量限制。")
                    }
                },
            )
        }
        assertEquals("CONTEXT_OVERFLOW", (persistentFailure.cause as AgentModelFailure).code)
        assertEquals(2, persistentChatRequests)
        assertEquals(1, persistentCompactions)
    }

    @Test
    fun cacheReuseOverflowFallsBackToBoundedIsolatedSummary() {
        val giantToolOutput = "LOG_LINE_".repeat(2_000)
        val messages = mutableListOf<AgentMessage>(
            AgentMessage.system("规则"),
            AgentMessage.userText("查看日志"),
            AgentMessage.assistant(
                toolCalls = listOf(AgentModelClient.ToolCall("call-log", "run_command", "{}")),
                stopReason = AssistantStopReason.TOOL_USE,
                rawStopReason = "tool_calls",
            ),
            AgentMessage.ToolResult(toolCallId = "call-log", content = giantToolOutput),
            AgentMessage.assistant(content = "已读取日志。"),
        )
        var attempts = 0
        var isolatedPromptText = ""
        val outcome = AgentContextCompactor(
            config = config,
            provider = provider { request, _ ->
                attempts++
                if (attempts == 1) {
                    assertTrue(request.tools.isNotEmpty())
                    throw AgentModelFailure("CONTEXT_OVERFLOW", false, "模型上下文超过容量限制。")
                }
                assertTrue(request.tools.isEmpty())
                isolatedPromptText = (request.messages[1] as AgentMessage.User).plainText()
                response("### 当前目标\n- 已完成日志检查。")
            },
            controller = AgentRunController(),
            mainTools = AgentToolDefinition.fromJsonArray(
                AgentToolCatalog.build(terminalTools = false, browserTools = false),
            ),
            mainSessionId = "s-overflow",
            enableCacheReuse = true,
        ).compactWithOutcome(messages, 1, retainRecentTail = false)

        assertEquals(2, attempts)
        assertEquals("fold-1", outcome.archiveId)
        assertTrue(isolatedPromptText.contains("已省略"))
        assertTrue(isolatedPromptText.length < giantToolOutput.length)
    }

    private fun history() = (1..6).flatMap { turn ->
        listOf(
            AgentModelClient.ConversationMessage("user", "问题 $turn"),
            AgentModelClient.ConversationMessage("assistant", "事实 ".repeat(1000)),
        )
    }

    private fun typedHistory(): MutableList<AgentMessage> = buildList {
        add(AgentMessage.system("固定规则"))
        addAll(history().mapNotNull(AgentConversationCodec::toAgentMessage))
    }.toMutableList()

    private fun response(text: String, stop: String = "stop") = ProviderResponse(
        AgentMessage.assistant(
            content = text,
            stopReason = AssistantStopReason.fromWireValue(stop),
            rawStopReason = stop,
        ),
    )

    private fun provider(block: (ProviderRequest, (ProviderEvent) -> Unit) -> ProviderResponse) = object : AgentProviderClient {
        override val id = "fixture"
        override val capabilities = ProviderCapabilities(EndpointKind.CHAT_COMPLETIONS, toolResultImages = true)
        override fun complete(request: ProviderRequest, runController: AgentRunController, onEvent: (ProviderEvent) -> Unit): ProviderResponse =
            block(request, onEvent)
    }
}
