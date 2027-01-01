package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.memory.AgentMemoryContextBuilder
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentModelExecutionException
import io.github.mangi.eta.agent.model.provider.AgentModelFailure
import io.github.mangi.eta.agent.model.provider.AgentProviderClient
import io.github.mangi.eta.agent.model.provider.AssistantStopReason
import io.github.mangi.eta.agent.model.provider.ProviderEvent
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import io.github.mangi.eta.agent.model.provider.ProviderRequestPurpose
import io.github.mangi.eta.agent.model.provider.ProviderResponse
import io.github.mangi.eta.agent.model.provider.openai.OpenAiChatCompletionsProvider
import io.github.mangi.eta.agent.model.provider.openai.OpenAiRequestMessages
import io.github.mangi.eta.agent.model.provider.openai.ResponsesRequestBuilder
import io.github.mangi.eta.agent.roleplay.CharacterCardCodec
import io.github.mangi.eta.agent.roleplay.CharacterMemoryTools
import io.github.mangi.eta.agent.roleplay.RoleplayRunContext
import io.github.mangi.eta.agent.runtime.AgentRunController
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentRoleplayRuntimeTest {
    @Test
    fun continuationPromptAndLaterSteeringKeepTheirUiSupplementIdentifiers() {
        val controller = AgentRunController()
        controller.steer("后一条补充")
        val provider = provider { request ->
            val users = request.messages.filterIsInstance<AgentMessage.User>()
            assertEquals(
                listOf("user-next-supplement-7", "user-next-supplement-8"),
                users.map { it.messageId },
            )
            reply("完成补充")
        }
        val result = AgentModelClient.complete(
            config = config(),
            prompt = "最初续接",
            operationId = "next",
            initialUserMessageId = "user-next-supplement-7",
            initialSupplementIndex = 7,
            runController = controller,
            provider = provider,
            toolExecutor = { error("无需工具") },
        )
        assertEquals("user-next-supplement-8", result.transcript.first().messageId)
    }

    @Test
    fun characterReplacesIdentityButKeepsAgentToolsAndRealMemoryReadOnly() {
        val context = roleplay()
        val provider = provider { request ->
            val text = request.messages.toString()
            assertTrue(text.contains("林舟"))
            assertTrue(text.contains("<roleplay_boundary>"))
            assertFalse(text.contains("Eta is an open-source Android agent harness and personal assistant"))
            assertFalse(text.contains("PROVIDER_IDENTITY"))
            assertFalse(text.contains("现实工具操作仍由 Eta 完成"))
            assertTrue(text.contains("Stay in the character persona that follows"))
            val names = request.tools.map { it.name }
            assertTrue("observe_screen" in names)
            assertTrue("memory_get" in names)
            assertFalse("memory_write" in names)
            assertTrue(CharacterMemoryTools.WRITE in names)
            reply("我们走吧。")
        }
        val response = AgentModelClient.complete(
            config = config(),
            prompt = "同行",
            roleplayContext = context,
            memoryContext = AgentMemoryContextBuilder.empty(null),
            additionalTools = JSONArray().also(CharacterMemoryTools::appendSchemas),
            provider = provider,
            toolExecutor = { error("本次不应执行工具") },
            sessionId = "conversation",
            operationId = "run-one",
        )
        assertEquals("assistant-run-one-1", response.transcript.single().messageId)
    }

    @Test
    fun rewriteProducesOnlyTextWithoutReplacingMainContextOrExecutingTools() {
        var snapshots = 0
        val provider = provider { request ->
            assertEquals(ProviderRequestPurpose.REPLY_REWRITE, request.purpose)
            assertEquals(0, request.effectiveTools.size)
            assertFalse(request.effectiveConfig.hostedWebSearchEnabled)
            assertEquals("", request.effectiveConfig.extraBodyJson)
            assertTrue(request.messages.toString().contains("原来的实际结果"))
            reply("改写后的结果")
        }
        val result = AgentModelClient.complete(
            config = config().copy(hostedWebSearchEnabled = true, extraBodyJson = "{\"tools\":[{}]}"),
            prompt = "原来的实际结果",
            roleplayContext = roleplay(),
            rewriteReply = true,
            provider = provider,
            toolExecutor = { error("改写不能执行任何工具") },
            onContextSnapshot = { snapshots++ },
        )
        assertEquals("改写后的结果", result.content)
        assertNull(result.contextSnapshot)
        assertEquals(0, snapshots)
    }

    @Test
    fun unexpectedToolCallDuringRewriteFailsBeforeExecutionOrTranscriptCommit() {
        var executions = 0
        var transcriptCommits = 0
        val provider = provider {
            ProviderResponse(
                AgentMessage.assistant(
                    toolCalls = listOf(AgentModelClient.ToolCall("danger", "get_current_context", "{}")),
                    stopReason = AssistantStopReason.TOOL_USE,
                    rawStopReason = "tool_calls",
                ),
            )
        }
        val failure = assertThrows(AgentModelExecutionException::class.java) {
            AgentModelClient.complete(
                config = config(),
                prompt = "重新措辞",
                rewriteReply = true,
                provider = provider,
                toolExecutor = { executions++; AgentModelClient.ToolResult("{}") },
                onTranscript = { transcriptCommits++ },
            )
        }
        assertEquals("REPLY_REWRITE_TOOL_CALL", (failure.cause as AgentModelFailure).code)
        assertEquals(0, executions)
        assertEquals(0, transcriptCommits)
        assertTrue(failure.transcript.isEmpty())
    }

    @Test
    fun worldbookUsesCurrentDialogueAndDepthNeverSplitsToolExchange() {
        val context = RoleplayRunContext(
            "fixture",
            CharacterCardCodec.decodeJson(
                """{
                "name":"林舟","description":"旅人",
                "character_book":{"scan_depth":1,"entries":[
                    {"keys":["钟楼"],"content":"塔顶住着信使","enabled":true}
                ]},"extensions":{"depth_prompt":{"prompt":"深度设定","depth":1,"role":"user"}}
            }""",
            ),
            "用户",
            "",
            contextWindow = 16_000,
        )
        val source = mutableListOf<AgentMessage>(
            context.personaMessage(),
            AgentMessage.userText("在广场等候"),
            AgentMessage.assistant(
                content = "钟楼",
                toolCalls = listOf(AgentModelClient.ToolCall("call", "lookup", "{}")),
            ),
            AgentMessage.ToolResult(toolCallId = "call", content = "钟楼"),
        )
        val original = source.toList()
        val first = context.projectMessages(source)
        assertFalse(first.toString().contains("塔顶住着信使"))
        assertEquals(original, source)
        val toolCallIndex = first.indexOfFirst { it is AgentMessage.Assistant && it.toolCalls.isNotEmpty() }
        assertTrue(first[toolCallIndex + 1] is AgentMessage.ToolResult)
        source += AgentMessage.userText("我们去钟楼")
        assertTrue(context.projectMessages(source).toString().contains("塔顶住着信使"))
    }

    @Test
    fun worldbookDoesNotScanImageUrlsOrStructuredContentFieldNames() {
        val context = RoleplayRunContext(
            "fixture",
            CharacterCardCodec.decodeJson(
                """{
            "name":"林舟","character_book":{"entries":[
                {"keys":["image_url"],"content":"不该被结构字段触发"},
                {"keys":["tower.png"],"content":"不该被图片链接触发"},
                {"keys":["钟楼"],"content":"正文触发的设定"}
            ]}
        }""",
            ),
            "用户",
            "",
            contextWindow = 128_000,
        )
        val input = listOf(
            context.personaMessage(),
            AgentMessage.user(
                text = "前往钟楼",
                images = listOf(AgentModelClient.ModelImage("https://example.com/tower.png", "image/png", 10)),
            ),
        )
        val persona = (context.projectMessages(input)[0] as AgentMessage.System).content
        assertTrue(persona.contains("正文触发的设定"))
        assertFalse(persona.contains("不该被"))
    }

    @Test
    fun worldbookBudgetUsesConfiguredWindowWithoutEstimatingDialogue() {
        val lore = "世界知识".repeat(1_000)
        val card = CharacterCardCodec.decodeJson(
            JSONObject().put("name", "林舟")
                .put("character_book", JSONObject().put("entries", JSONArray().put(JSONObject().put("constant", true).put("content", lore))))
                .toString(),
        )
        val context = RoleplayRunContext("fixture", card, "用户", "", contextWindow = 64_000)
        val source = mutableListOf<AgentMessage>(
            context.personaMessage(),
            AgentMessage.userText("出发"),
        )
        assertTrue(context.projectMessages(source).toString().contains(lore))
        source += AgentMessage.assistant(content = "长历史".repeat(30_000))
        assertTrue(context.projectMessages(source).toString().contains(lore))
        assertFalse(context.copy(contextWindow = 8_000).projectMessages(source).toString().contains(lore))
    }

    @Test
    fun providerProjectionKeepsDialogueDepthAndSystemTextWithoutInternalIdentifiers() {
        listOf("user", "assistant", "system").forEach { depthRole ->
            val card = CharacterCardCodec.decodeJson(
                """{
                "name":"林舟","extensions":{"depth_prompt":{"prompt":"深度设定","depth":1,"role":"$depthRole"}}
            }""",
            )
            val context = RoleplayRunContext("fixture", card, "用户", "", contextWindow = 128_000)
            val source = listOf(
                context.personaMessage(),
                AgentMessage.userText("第一句").copy(messageId = "first-id"),
                AgentMessage.assistant(content = "第二句"),
            )
            val projected = context.projectMessages(source)
            val chat = OpenAiRequestMessages.forChatCompletions(projected)
            val responses = ResponsesRequestBuilder.build(config(), projected)
            assertTrue(chat.toString().contains("深度设定"))
            assertTrue(responses.toString().contains("深度设定"))
            assertFalse(chat.toString().contains("_eta_message_id"))
            assertFalse(chat.toString().contains("first-id"))
            assertFalse(responses.toString().contains("_eta_message_id"))
            assertFalse(responses.toString().contains("first-id"))
            if (depthRole != "system") {
                val chatTexts = (0 until chat.length()).map { chat.getJSONObject(it).optString("content") }
                assertTrue(chatTexts.indexOf("第一句") < chatTexts.indexOf("深度设定"))
                assertTrue(chatTexts.indexOf("深度设定") < chatTexts.indexOf("第二句"))
                val input = responses.getJSONArray("input").toString()
                assertTrue(input.indexOf("第一句") < input.indexOf("深度设定"))
                assertTrue(input.indexOf("深度设定") < input.indexOf("第二句"))
            }
        }
    }

    @Test
    fun roleplaySummarySeparatesStoryFromRealExecution() {
        val provider = provider { request ->
            assertEquals(ProviderRequestPurpose.COMPACTION, request.purpose)
            assertTrue(request.messages.toString().contains("虚构剧情与真实设备操作分开记录"))
            reply("剧情：二人在塔下相识。现实：尚未执行设备操作。")
        }
        val messages = mutableListOf<AgentMessage>(AgentMessage.system("固定规则"))
        repeat(8) { index ->
            messages += AgentMessage.userText("第$index 幕".repeat(300))
            messages += AgentMessage.assistant(content = "剧情内容".repeat(300))
        }
        val result = AgentContextCompactor(config(), provider, AgentRunController(), roleplay = true)
            .compact(messages, 1)
        assertTrue(result.toString().contains("剧情：二人在塔下相识"))
    }

    private fun roleplay() = RoleplayRunContext(
        "fixture",
        CharacterCardCodec.create("林舟").withEdits(description = "一位旅人"),
        "旅伴",
        "",
        contextWindow = 128_000,
    )

    private fun config() = AgentModelClient.ModelConfig(
        baseUrl = "https://fixture.invalid/v1",
        apiKey = "fixture",
        model = "fixture",
        contextWindow = 128_000,
        systemPrompt = "PROVIDER_IDENTITY",
        browserTools = false,
    )

    private fun reply(text: String) = ProviderResponse(
        AgentMessage.assistant(content = text, rawStopReason = "stop"),
    )

    private fun provider(block: (ProviderRequest) -> ProviderResponse) = object : AgentProviderClient {
        override val id = "fixture"
        override val capabilities = OpenAiChatCompletionsProvider.capabilities
        override fun complete(request: ProviderRequest, runController: AgentRunController, onEvent: (ProviderEvent) -> Unit) =
            block(request)
    }
}
