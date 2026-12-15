package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.openai.OpenAiRequestMessages
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatToolCallHistoryTest {
    @Test
    fun repeatedBatchesKeepEveryResultPairedWithoutChangingSource() {
        val source = listOf(
            AgentMessage.system("规则"),
            assistant("tool_call_0"),
            result("tool_call_0", "第一轮结果"),
            AgentMessage.userText("继续"),
            assistant("tool_call_0", "unique"),
            result("unique", "第二轮另一个结果"),
            result("tool_call_0", "第二轮结果"),
            assistant("tool_call_0"),
            result("tool_call_0", "第三轮结果"),
        )
        val original = source.toList()

        val projected = OpenAiRequestMessages.forChatCompletions(source)
        val ids = callIds(projected)

        assertEquals(4, ids.size)
        assertEquals(ids.size, ids.toSet().size)
        assertEquals("tool_call_0", ids[0])
        assertEquals("unique", ids[2])
        assertEquals(ids[0], resultId(projected, "第一轮结果"))
        assertEquals(ids[1], resultId(projected, "第二轮结果"))
        assertEquals(ids[2], resultId(projected, "第二轮另一个结果"))
        assertEquals(ids[3], resultId(projected, "第三轮结果"))
        assertEquals(source.size, projected.length())
        assertEquals("先执行工具", projected.getJSONObject(4).getString("content"))
        assertEquals(
            "{\"fixture\":true}",
            projected.getJSONObject(4).getJSONArray("tool_calls").getJSONObject(0)
                .getJSONObject("function").getString("arguments"),
        )
        assertEquals(original, source)
        assertEquals(projected.toString(), OpenAiRequestMessages.forChatCompletions(source).toString())

        val repairedTwice = OpenAiRequestMessages.forChatCompletions(ChatToolCallHistory.repairCompleteBatches(source))
        assertEquals(ids, callIds(repairedTwice))
    }

    @Test
    fun distinctIdsAndUnrelatedMessageFieldsStayUnchanged() {
        val source = listOf(
            AgentMessage.userText("请求"),
            assistant(
                "first",
                reasoning = "思考",
                replayState = ProviderReplayState.OpenAiChatReasoning(field = "reasoning_content"),
            ),
            result("first", "结果"),
            assistant("second", reasoning = "仅持久化展示思考"),
            result("second", "另一个结果"),
        )

        val projected = OpenAiRequestMessages.forChatCompletions(source)
        assertEquals(listOf("first", "second"), callIds(projected))
        assertEquals("思考", projected.getJSONObject(1).getString("reasoning_content"))
        assertFalse(projected.getJSONObject(3).has("reasoning_content"))
        assertEquals("first", resultId(projected, "结果"))
        assertEquals("second", resultId(projected, "另一个结果"))
    }

    @Test
    fun replacementsAvoidLaterCallIdsAndOrphanResultIds() {
        val source = listOf(
            assistant("duplicate"),
            result("duplicate", "第一轮结果"),
            assistant("duplicate"),
            result("duplicate", "待修复结果"),
            assistant("call_eta_history_2_0"),
            result("call_eta_history_2_0", "后续结果"),
            AgentMessage.userText("边界"),
            result("call_eta_history_2_0_1", "孤立结果"),
        )
        val reserved = ChatToolCallHistory.referencedIds(source)

        val projected = OpenAiRequestMessages.forChatCompletions(source)
        val replacement = resultId(projected, "待修复结果")

        assertFalse(replacement in reserved)
        assertEquals(callIds(projected)[1], replacement)
        assertEquals("call_eta_history_2_0", resultId(projected, "后续结果"))
        assertEquals("call_eta_history_2_0_1", resultId(projected, "孤立结果"))
        assertEquals(projected.toString(), OpenAiRequestMessages.forChatCompletions(source).toString())
    }

    @Test
    fun resultsCannotCrossAnyMessageBoundaryEvenWhenSystemMessagesAreMerged() {
        val boundaries = listOf(
            "user" to AgentMessage.userText("边界"),
            "system" to AgentMessage.system("边界"),
            "assistant" to AgentMessage.assistant(content = "边界"),
        )
        for ((role, boundary) in boundaries) {
            val source = listOf(
                assistant("duplicate"),
                result("duplicate", "完整结果"),
                assistant("duplicate"),
                boundary,
                result("duplicate", "跨边界结果"),
            )
            val original = source.toList()

            val projected = OpenAiRequestMessages.forChatCompletions(source)

            assertEquals(role, listOf("duplicate", "duplicate"), callIds(projected))
            assertEquals(role, "duplicate", resultId(projected, "跨边界结果"))
            assertEquals(role, original, source)
        }
    }

    @Test
    fun malformedAndAmbiguousBatchesStayUntouched() {
        val invalidBatches = listOf(
            listOf(assistant("duplicate", "duplicate"), result("duplicate", "结果一"), result("duplicate", "结果二")),
            listOf(assistant("duplicate", "missing"), result("duplicate", "缺少一个结果")),
            listOf(assistant("duplicate")),
            listOf(assistant("duplicate"), result("duplicate", "结果"), result("extra", "多余结果")),
            listOf(assistant("duplicate"), result("duplicate", "结果"), result("duplicate", "重复结果")),
            listOf(assistant("duplicate"), result("other", "不匹配的结果")),
            listOf(assistant("duplicate"), result("", "空结果 ID")),
            listOf(assistant("duplicate"), result(" ", "空白结果 ID")),
            listOf(AgentMessage.assistant(content = "无调用"), result("duplicate", "孤立结果")),
            listOf(assistant("duplicate", ""), result("duplicate", "结果")),
            listOf(assistant("duplicate", " "), result("duplicate", "结果")),
        )

        invalidBatches.forEachIndexed { index, invalid ->
            val messages = listOf(assistant("duplicate"), result("duplicate", "先前结果")) + invalid
            val repaired = ChatToolCallHistory.repairCompleteBatches(messages)
            assertEquals("invalid batch $index", messages, repaired)
        }
    }

    @Test
    fun incompleteEarlierBatchRemainsUntouchedWhileLaterCompletePairGetsDistinctId() {
        val source = listOf(
            assistant("duplicate"),
            AgentMessage.userText("新的请求"),
            assistant("duplicate"),
            result("duplicate", "已完整配对的结果"),
        )

        val projected = OpenAiRequestMessages.forChatCompletions(source)
        val ids = callIds(projected)

        assertEquals("duplicate", ids[0])
        assertNotEquals(ids[0], ids[1])
        assertEquals(ids[1], resultId(projected, "已完整配对的结果"))
        assertEquals(source.size, projected.length())
    }

    @Test
    fun referencedIdsOnlyIncludesNonBlankStringsInCallAndResultMessages() {
        val source = listOf(
            assistant("real", "", " "),
            result("orphan", "结果"),
            result("", "空 ID"),
            result("   ", "空白 ID"),
            AgentMessage.userText("无关用户消息"),
        )

        assertEquals(setOf("real", "orphan"), ChatToolCallHistory.referencedIds(source))
    }

    @Test
    fun responsesInstructionsDoNotRepairOrModifyMessages() {
        val source = listOf(
            AgentMessage.system("规则"),
            assistant("duplicate"),
            result("duplicate", "结果一"),
            assistant("duplicate"),
            result("duplicate", "结果二"),
        )
        val before = source.toList()

        assertEquals("规则", OpenAiRequestMessages.responsesInstructions(source))
        assertEquals(before, source)
    }

    @Test
    fun pipeSeparatedResponsesToolIdsNormalizeCleanlyForChatCompletions() {
        val longPipeId = "call_abc123|fc_" + "x".repeat(420)
        val source = listOf(
            AgentMessage.userText("切换协议"),
            assistant(longPipeId),
            result(longPipeId, "结果"),
        )

        val projected = OpenAiRequestMessages.forChatCompletions(source)
        val normalizedId = callIds(projected).single()
        assertFalse(normalizedId.contains("|"))
        assertTrue(normalizedId.length <= 40)
        assertEquals(normalizedId, resultId(projected, "结果"))
    }

    private fun assistant(
        vararg ids: String,
        reasoning: String = "",
        replayState: ProviderReplayState? = null,
    ): AgentMessage.Assistant =
        AgentMessage.assistant(
            content = "先执行工具",
            reasoningContent = reasoning,
            replayState = replayState,
            toolCalls = ids.map { id ->
                AgentModelClient.ToolCall(
                    id = id,
                    name = "fixture_tool",
                    argumentsJson = "{\"fixture\":true}",
                )
            },
        )

    private fun result(id: String, content: String): AgentMessage.ToolResult =
        AgentMessage.ToolResult(toolCallId = id, content = content)

    private fun callIds(messages: JSONArray): List<String> = buildList {
        for (index in 0 until messages.length()) {
            val message = messages.optJSONObject(index) ?: continue
            if (message.optString("role") != "assistant") continue
            val calls = message.optJSONArray("tool_calls") ?: continue
            for (callIndex in 0 until calls.length()) add(calls.getJSONObject(callIndex).getString("id"))
        }
    }

    private fun resultId(messages: JSONArray, content: String): String =
        (0 until messages.length()).map { messages.getJSONObject(it) }
            .single { it.optString("role") == "tool" && it.optString("content") == content }
            .getString("tool_call_id")
}
