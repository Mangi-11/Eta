package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentProviderClient
import io.github.mangi.eta.agent.model.provider.AssistantStopReason
import io.github.mangi.eta.agent.model.provider.EndpointKind
import io.github.mangi.eta.agent.model.provider.ProviderCapabilities
import io.github.mangi.eta.agent.model.provider.ProviderEvent
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import io.github.mangi.eta.agent.model.provider.ProviderResponse
import io.github.mangi.eta.agent.model.provider.anthropic.AnthropicMessagesProvider
import io.github.mangi.eta.agent.model.provider.gemini.GeminiGenerateContentRequest
import io.github.mangi.eta.agent.model.provider.openai.OpenAiChatCompletionsProvider
import io.github.mangi.eta.agent.model.provider.openai.OpenAiResponsesProvider
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.data.model.OpenAiEndpointMode
import io.github.mangi.eta.data.model.ProviderTypes
import java.io.File
import java.nio.file.Files
import java.util.Base64
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentSessionContextCacheTest {

    private fun sampleDataUrl(seed: Byte, size: Int = 64): String {
        val raw = ByteArray(size) { idx -> (seed.toInt() + idx).toByte() }
        return "data:image/jpeg;base64,${Base64.getEncoder().encodeToString(raw)}"
    }

    private fun sampleImage(seed: Byte, size: Int = 64): AgentModelClient.ModelImage =
        AgentModelClient.ModelImage(
            reference = sampleDataUrl(seed, size),
            mimeType = "image/jpeg",
            bytes = size,
            width = 720,
            height = 1568,
            source = "screen",
            preserveOriginal = true,
        )

    private fun withTempDir(block: (File) -> Unit) {
        val dir = Files.createTempDirectory("eta-session-cache-test-").toFile()
        try {
            block(dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun restoresToolImagesUserImagesAndSameModelReplayAcrossProcessRestart() = withTempDir { rootDir ->
        val sessionId = "conv-cross-run-1"
        val origin = ProviderReplayOrigin(EndpointKind.RESPONSES, "openai", "gpt-5.4")
        val userPhoto = sampleImage(1)
        val screenShot = sampleImage(2)

        val userMsg = AgentMessage.user(
            text = "帮我看下这张图并打开高德",
            images = listOf(userPhoto),
            messageId = "user-run-1",
        )
        val assistantMsg = AgentMessage.Assistant(
            blocks = listOf(
                AgentAssistantBlock.Thinking("先分析图片", signature = "enc-sig-1"),
                AgentAssistantBlock.ToolCall("call_1", "observe_screen", """{"include_screenshot":true}"""),
            ),
            messageId = "assistant-run-1-1",
            stopReason = AssistantStopReason.TOOL_USE,
            replayState = ProviderReplayState.OpenAiResponses(
                outputItemsJson = listOf(
                    """{"type":"reasoning","id":"rs_1","encrypted_content":"opaque_blob"}""",
                    """{"type":"function_call","id":"fc_1","call_id":"call_1","name":"observe_screen","arguments":"{\"include_screenshot\":true}"}""",
                ),
                origin = origin,
            ),
        )
        val toolResult = AgentMessage.ToolResult(
            toolCallId = "call_1",
            content = """{"ok":true,"package":"com.autonavi.minimap"}""",
            toolName = "observe_screen",
        )

        val cacheBeforeRestart = AgentSessionContextCache(rootDir)
        cacheBeforeRestart.recordUserMessage(sessionId, userMsg)
        cacheBeforeRestart.recordAssistantReplay(sessionId, assistantMsg)
        cacheBeforeRestart.recordToolImages(sessionId, "call_1", listOf(screenShot))

        // 模拟持久 transcript（不含原始图片与回放态）+ 进程重启后新实例
        val durable = AgentConversationCodec.transcript(listOf(userMsg, assistantMsg, toolResult), 0)
        val decodedHistory = durable.mapNotNull(AgentConversationCodec::toAgentMessage)

        val cacheAfterRestart = AgentSessionContextCache(rootDir)
        val restored = cacheAfterRestart.restoreHistory(sessionId, decodedHistory, origin)

        // 1. 用户原图逐字节还原
        val restoredUser = restored.messages[0] as AgentMessage.User
        val restoredUserImages = restoredUser.parts.filterIsInstance<AgentUserContentPart.Image>()
        assertEquals(1, restoredUserImages.size)
        assertEquals(userPhoto.reference, restoredUserImages[0].reference)
        assertFalse(restoredUser.plainText().contains(AgentConversationCodec.IMAGE_OMITTED_TEXT))

        // 2. 同模型助手原生回放态逐字节还原
        val restoredAssistant = restored.messages[1] as AgentMessage.Assistant
        val restoredReplay = restoredAssistant.replayState as? ProviderReplayState.OpenAiResponses
        assertNotNull(restoredReplay)
        assertEquals(2, restoredReplay!!.outputItemsJson.size)
        assertTrue(restoredReplay.outputItemsJson[0].contains("opaque_blob"))

        // 3. 工具截图逐字节还原
        val restoredToolImages = restored.toolResultImages["call_1"]
        assertNotNull(restoredToolImages)
        assertEquals(1, restoredToolImages!!.size)
        assertEquals(screenShot.reference, restoredToolImages[0].reference)

        // 4. 切换不同模型时自动忽略异构回放态，但仍保留图片
        val otherModelOrigin = ProviderReplayOrigin(EndpointKind.ANTHROPIC_MESSAGES, "anthropic", "claude-sonnet-4")
        val restoredForOther = cacheAfterRestart.restoreHistory(sessionId, decodedHistory, otherModelOrigin)
        assertNull((restoredForOther.messages[1] as AgentMessage.Assistant).replayState)
        assertEquals(screenShot.reference, restoredForOther.toolResultImages["call_1"]?.single()?.reference)
    }

    @Test
    fun editedUserMessageClearsStaleImageAndModifiedAssistantRejectsStaleReplay() = withTempDir { rootDir ->
        val cache = AgentSessionContextCache(rootDir)
        val sessionId = "conv-edit-1"
        val origin = ProviderReplayOrigin(EndpointKind.RESPONSES, "openai", "gpt-5.4")

        val originalUser = AgentMessage.user("原问题", listOf(sampleImage(3)), messageId = "u1")
        cache.recordUserMessage(sessionId, originalUser)
        // 用户编辑该消息为纯文本后，重新记录必须清掉旧图
        cache.recordUserMessage(sessionId, AgentMessage.userText("修改后纯文本", messageId = "u1"))

        val staleHistoryUser = AgentConversationCodec.toAgentMessage(
            AgentConversationCodec.durableMessage(originalUser),
        )!!
        val restoredUser = cache.restoreHistory(sessionId, listOf(staleHistoryUser), origin).messages[0] as AgentMessage.User
        assertTrue(restoredUser.parts.filterIsInstance<AgentUserContentPart.Image>().isEmpty())

        val originalAssistant = AgentMessage.Assistant(
            blocks = listOf(AgentAssistantBlock.Text("原始回答")),
            messageId = "a1",
            replayState = ProviderReplayState.OpenAiResponses(
                outputItemsJson = listOf("""{"type":"message","role":"assistant","content":"原始回答"}"""),
                origin = origin,
            ),
        )
        cache.recordAssistantReplay(sessionId, originalAssistant)
        val rewrittenAssistant = AgentMessage.assistant(content = "已改写回答", messageId = "a1")
        val restoredAssistant = cache.restoreHistory(sessionId, listOf(rewrittenAssistant), origin).messages[0] as AgentMessage.Assistant
        assertNull(restoredAssistant.replayState)
    }

    @Test
    fun pruneDeletesOrphanedBlobsAndLruEvictsOldestSession() = withTempDir { rootDir ->
        var clock = 1_000L
        val cache = AgentSessionContextCache(rootDir, maxDiskBytes = 4_096L, nowMs = { clock })

        cache.recordToolImages("session-old", "call_old", listOf(sampleImage(10, size = 2_500)))
        clock = 2_000L
        cache.recordToolImages("session-keep", "call_1", listOf(sampleImage(20, size = 1_000)))
        cache.recordToolImages("session-keep", "call_2", listOf(sampleImage(30, size = 1_000)))
        clock = 3_000L
        // 写入新会话触发超出 4KB 配额，应淘汰最老的 session-old，保留当前受保护的 session-new
        cache.recordToolImages("session-new", "call_new", listOf(sampleImage(40, size = 2_500)))

        val origin = ProviderReplayOrigin.of(EndpointKind.ANTHROPIC_MESSAGES)
        val oldHistory = listOf(AgentMessage.ToolResult(toolCallId = "call_old", content = "{}"))
        assertTrue(cache.restoreHistory("session-old", oldHistory, origin).toolResultImages.isEmpty())

        val newHistory = listOf(AgentMessage.ToolResult(toolCallId = "call_new", content = "{}"))
        assertEquals(1, cache.restoreHistory("session-new", newHistory, origin).toolResultImages["call_new"]?.size)

        // 压缩裁剪掉 call_1 后，只保留 call_2 的 blob
        cache.recordToolImages("session-prune", "call_a", listOf(sampleImage(50, size = 512)))
        cache.recordToolImages("session-prune", "call_b", listOf(sampleImage(60, size = 512)))
        cache.pruneSession(
            sessionId = "session-prune",
            activeToolCallIds = setOf("call_b"),
            activeUserMessageIds = emptySet(),
            activeAssistantMessageIds = emptySet(),
        )
        val prunedRestored = cache.restoreHistory(
            "session-prune",
            listOf(
                AgentMessage.ToolResult(toolCallId = "call_a", content = "{}"),
                AgentMessage.ToolResult(toolCallId = "call_b", content = "{}"),
            ),
            origin,
        )
        assertNull(prunedRestored.toolResultImages["call_a"])
        assertEquals(1, prunedRestored.toolResultImages["call_b"]?.size)

        cache.deleteSession("session-prune")
        assertTrue(
            cache.restoreHistory(
                "session-prune",
                listOf(AgentMessage.ToolResult(toolCallId = "call_b", content = "{}")),
                origin,
            ).toolResultImages.isEmpty(),
        )
    }

    @Test
    fun crossRunPrefixMatchesByteForByteAcrossOpenAiChatResponsesAnthropicAndGemini() = withTempDir { rootDir ->
        val cache = AgentSessionContextCache(rootDir)
        val sessionId = "conv-prefix-match"
        val screenshot = sampleImage(7)

        // --- 1. OpenAI Chat Completions 跨 Run 工具图前缀完全一致 ---
        val chatConfig = AgentModelClient.ModelConfig(
            providerType = ProviderTypes.OPENAI_COMPATIBLE,
            openAiEndpointMode = OpenAiEndpointMode.CHAT_COMPLETIONS,
            baseUrl = "https://api.openai.com/v1",
            apiKey = "test-key",
            model = "gpt-4o",
            systemPrompt = "你是测试助手。",
        )
        val capturedChatRequests = mutableListOf<ProviderRequest>()
        val chatFakeProvider = object : AgentProviderClient {
            override val id = "fake-chat"
            override val capabilities = ProviderCapabilities(EndpointKind.CHAT_COMPLETIONS, toolResultImages = true)
            private var callCount = 0
            override fun complete(
                request: ProviderRequest,
                runController: AgentRunController,
                onEvent: (ProviderEvent) -> Unit,
            ): ProviderResponse {
                capturedChatRequests += request
                callCount++
                return when (callCount) {
                    1 -> ProviderResponse(
                        AgentMessage.assistant(
                            toolCalls = listOf(AgentModelClient.ToolCall("call_chat_1", "observe_screen", "{}")),
                        ),
                    )
                    else -> ProviderResponse(AgentMessage.assistant(content = "已完成第 $callCount 轮"))
                }
            }
        }
        val run1 = AgentModelClient.complete(
            config = chatConfig,
            prompt = "帮我看下当前页面",
            toolExecutor = AgentModelClient.ToolExecutor {
                AgentModelClient.ToolResult("""{"ok":true}""", images = listOf(screenshot))
            },
            provider = chatFakeProvider,
            sessionId = sessionId,
            operationId = "run-1",
            initialUserMessageId = "user-run-1",
            sessionCache = cache,
        )
        val run1History = listOf(
            AgentModelClient.buildUserHistoryMessage("帮我看下当前页面", emptyList()).copy(messageId = "user-run-1"),
        ) + run1.transcript

        AgentModelClient.complete(
            config = chatConfig,
            prompt = "刚才截图里第二项是什么？",
            history = run1History,
            toolExecutor = AgentModelClient.ToolExecutor { AgentModelClient.ToolResult("""{"ok":true}""") },
            provider = chatFakeProvider,
            sessionId = sessionId,
            operationId = "run-2",
            initialUserMessageId = "user-run-2",
            sessionCache = cache,
        )

        val run1FinalWire = OpenAiChatCompletionsProvider.buildRequestJson(
            config = chatConfig,
            messages = capturedChatRequests[1].messages,
            tools = capturedChatRequests[1].tools,
            toolResultImages = capturedChatRequests[1].toolResultImages,
        ).getJSONArray("messages")
        val run2FirstWire = OpenAiChatCompletionsProvider.buildRequestJson(
            config = chatConfig,
            messages = capturedChatRequests[2].messages,
            tools = capturedChatRequests[2].tools,
            toolResultImages = capturedChatRequests[2].toolResultImages,
        ).getJSONArray("messages")

        // Run 1 最后一步的所有前缀消息（含 tool 与紧随其后的附带截图 user 消息）必须在 Run 2 中逐字节完全一致
        assertTrue(run2FirstWire.length() > run1FinalWire.length())
        for (i in 0 until run1FinalWire.length()) {
            assertEquals(
                "OpenAI Chat Completions 跨 Run 第 $i 条消息前缀分叉",
                run1FinalWire.getJSONObject(i).toString(),
                run2FirstWire.getJSONObject(i).toString(),
            )
        }
        // 确认截图确实出现在 Chat Completions 的 wire 消息中
        assertTrue(run2FirstWire.toString().contains(screenshot.reference))

        // --- 2. Gemini GenerateContent 跨 Run 保持原生回放态与内联截图（不降级纯文本） ---
        val geminiSessionId = "conv-gemini-prefix"
        val geminiConfig = AgentModelClient.ModelConfig(
            providerType = ProviderTypes.GEMINI,
            baseUrl = "https://generativelanguage.googleapis.com/v1beta",
            apiKey = "test-key",
            model = "gemini-2.5-pro",
            systemPrompt = "你是测试助手。",
        )
        val geminiOrigin = ProviderReplayOrigin(EndpointKind.GEMINI_GENERATE_CONTENT, "", "gemini-2.5-pro")
        val capturedGeminiRequests = mutableListOf<ProviderRequest>()
        val geminiFakeProvider = object : AgentProviderClient {
            override val id = "fake-gemini"
            override val capabilities = ProviderCapabilities(EndpointKind.GEMINI_GENERATE_CONTENT, toolResultImages = true)
            private var callCount = 0
            override fun complete(
                request: ProviderRequest,
                runController: AgentRunController,
                onEvent: (ProviderEvent) -> Unit,
            ): ProviderResponse {
                capturedGeminiRequests += request
                callCount++
                return when (callCount) {
                    1 -> ProviderResponse(
                        AgentMessage.Assistant(
                            blocks = listOf(
                                AgentAssistantBlock.ToolCall("gcall_1", "observe_screen", "{}"),
                            ),
                            stopReason = AssistantStopReason.TOOL_USE,
                            replayState = ProviderReplayState.GeminiGenerateContent(
                                partsJson = listOf(
                                    """{"thoughtSignature":"sig_g1","functionCall":{"id":"gcall_1","name":"observe_screen","args":{}}}""",
                                ),
                                hasFunctionCall = true,
                                hasSignedFunctionCall = true,
                                origin = geminiOrigin,
                            ),
                        ),
                    )
                    else -> ProviderResponse(
                        AgentMessage.Assistant(
                            blocks = listOf(AgentAssistantBlock.Text("第 $callCount 轮回复")),
                            stopReason = AssistantStopReason.END_TURN,
                            replayState = ProviderReplayState.GeminiGenerateContent(
                                partsJson = listOf("""{"text":"第 $callCount 轮回复"}"""),
                                hasFunctionCall = false,
                                origin = geminiOrigin,
                            ),
                        ),
                    )
                }
            }
        }
        val geminiRun1 = AgentModelClient.complete(
            config = geminiConfig,
            prompt = "截个屏看看",
            toolExecutor = AgentModelClient.ToolExecutor {
                AgentModelClient.ToolResult("""{"ok":true}""", images = listOf(screenshot))
            },
            provider = geminiFakeProvider,
            sessionId = geminiSessionId,
            operationId = "grun-1",
            initialUserMessageId = "guser-1",
            sessionCache = cache,
        )
        val geminiRun1History = listOf(
            AgentModelClient.buildUserHistoryMessage("截个屏看看", emptyList()).copy(messageId = "guser-1"),
        ) + geminiRun1.transcript

        AgentModelClient.complete(
            config = geminiConfig,
            prompt = "点开第一项",
            history = geminiRun1History,
            toolExecutor = AgentModelClient.ToolExecutor { AgentModelClient.ToolResult("""{"ok":true}""") },
            provider = geminiFakeProvider,
            sessionId = geminiSessionId,
            operationId = "grun-2",
            initialUserMessageId = "guser-2",
            sessionCache = cache,
        )

        val geminiRun1Contents = GeminiGenerateContentRequest.build(
            config = geminiConfig,
            messages = capturedGeminiRequests[1].messages,
            tools = capturedGeminiRequests[1].tools,
            toolResultImages = capturedGeminiRequests[1].toolResultImages,
        ).getJSONArray("contents")
        val geminiRun2Contents = GeminiGenerateContentRequest.build(
            config = geminiConfig,
            messages = capturedGeminiRequests[2].messages,
            tools = capturedGeminiRequests[2].tools,
            toolResultImages = capturedGeminiRequests[2].toolResultImages,
        ).getJSONArray("contents")

        assertFalse(geminiRun2Contents.toString().contains("历史对话文本记录"))
        assertTrue(geminiRun2Contents.toString().contains("sig_g1"))
        assertTrue(geminiRun2Contents.length() > geminiRun1Contents.length())
        for (i in 0 until geminiRun1Contents.length()) {
            assertEquals(
                "Gemini GenerateContent 跨 Run 第 $i 条 contents 前缀分叉",
                geminiRun1Contents.getJSONObject(i).toString(),
                geminiRun2Contents.getJSONObject(i).toString(),
            )
        }

        // --- 3. OpenAI Responses & Anthropic 跨 Run 确认截图都保留 ---
        val responsesBody = OpenAiResponsesProvider.buildRequestJson(
            config = chatConfig.copy(openAiEndpointMode = OpenAiEndpointMode.RESPONSES),
            messages = capturedChatRequests[2].messages,
            tools = capturedChatRequests[2].tools,
            sessionId = sessionId,
            toolResultImages = capturedChatRequests[2].toolResultImages,
        )
        assertTrue(responsesBody.toString().contains(screenshot.reference))

        val anthropicBody = AnthropicMessagesProvider.buildRequestJson(
            config = chatConfig.copy(providerType = ProviderTypes.ANTHROPIC, model = "claude-sonnet-4"),
            messages = capturedChatRequests[2].messages,
            tools = capturedChatRequests[2].tools,
            toolResultImages = capturedChatRequests[2].toolResultImages,
        )
        assertTrue(anthropicBody.toString().contains("image/jpeg"))
    }
}
