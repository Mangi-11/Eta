package io.github.mangi.eta.agent.tool.chat

import io.github.mangi.eta.agent.model.AgentConversationCodec
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationHistoryToolTest {
    @Test fun pagesReconstructEveryCharacterOfLargeMessage() {
        val message = AgentModelClient.ConversationMessage("assistant", "事实😀".repeat(15_000))
        var loads = 0
        val tool = ConversationHistoryTool { loads++; listOf(message) }
        val rebuilt = StringBuilder()
        var index = 0
        var offset = 0
        do {
            val result = JSONObject(tool.execute(AgentModelClient.ToolCall("call", "conversation_history",
                JSONObject().put("message_index", index).put("offset", offset).put("max_chars", 8000).toString())).content)
            val entries = result.getJSONArray("entries")
            for (i in 0 until entries.length()) rebuilt.append(entries.getJSONObject(i).getString("text"))
            index = result.getInt("next_message_index")
            offset = result.getInt("next_offset")
        } while (result.getBoolean("has_more"))
        assertEquals(AgentConversationCodec.toHistoryEntryJson(message).toString(), rebuilt.toString())
        assertEquals(1, loads)
    }

    @Test fun searchReturnsOnlyMatchingCurrentSessionMessages() {
        val tool = ConversationHistoryTool { listOf(
            AgentModelClient.ConversationMessage("user", "旧请求"),
            AgentModelClient.ConversationMessage("tool", "关键标识 FileABC"),
        ) }
        val result = JSONObject(tool.execute(AgentModelClient.ToolCall("c", "conversation_history", """{"query":"fileabc"}""")).content)
        assertEquals(1, result.getJSONArray("entries").length())
        assertEquals(1, result.getJSONArray("entries").getJSONObject(0).getInt("message_index"))
    }

    @Test fun searchInLargeMessageReturnsFocusedSnippetAndCanBeExpandedByIndex() {
        val largeContent = "无关日志。".repeat(3_600) + "目标标识 PACKAGE_XYZ_123 与错误码 E42" + "后续日志。".repeat(2_000)
        val message = AgentModelClient.ConversationMessage("tool", largeContent, toolCallId = "call_large")
        val tool = ConversationHistoryTool { listOf(message) }

        val searchResult = JSONObject(
            tool.execute(
                AgentModelClient.ToolCall("search", "conversation_history", """{"query":"PACKAGE_XYZ_123"}"""),
            ).content,
        )
        val entries = searchResult.getJSONArray("entries")
        assertEquals(1, entries.length())
        val entry = entries.getJSONObject(0)
        assertEquals(0, entry.getInt("message_index"))
        assertTrue(entry.getBoolean("snippet"))
        assertFalse(entry.getBoolean("complete"))
        assertTrue(entry.getInt("offset") > 0)
        assertTrue(entry.getString("text").contains("PACKAGE_XYZ_123"))
        assertTrue(entry.getString("text").length <= 1_200)
        assertEquals(AgentConversationCodec.toHistoryEntryJson(message).toString().length, entry.getInt("total_chars"))

        val expanded = JSONObject(
            tool.execute(
                AgentModelClient.ToolCall(
                    "expand",
                    "conversation_history",
                    JSONObject().put("message_index", 0).put("offset", entry.getInt("offset")).put("max_chars", 2_000).toString(),
                ),
            ).content,
        )
        assertTrue(expanded.getJSONArray("entries").getJSONObject(0).getString("text").contains("PACKAGE_XYZ_123"))
    }

    @Test fun searchAcrossMultipleLargeMessagesReturnsMultipleMatchingSnippets() {
        val messages = (0 until 3).map { index ->
            AgentModelClient.ConversationMessage(
                role = "tool",
                content = "前缀数据".repeat(2_500) + "HIT_MARKER_$index" + "后缀数据".repeat(500),
                toolCallId = "call_$index",
            )
        }
        val tool = ConversationHistoryTool { messages }
        val result = JSONObject(
            tool.execute(AgentModelClient.ToolCall("s", "conversation_history", """{"query":"HIT_MARKER_"}""")).content,
        )
        val entries = result.getJSONArray("entries")
        assertEquals(3, entries.length())
        assertEquals(listOf(0, 1, 2), (0 until entries.length()).map { entries.getJSONObject(it).getInt("message_index") })
        (0 until entries.length()).forEach { idx ->
            assertTrue(entries.getJSONObject(idx).getString("text").contains("HIT_MARKER_$idx"))
        }
    }

    @Test fun crossConversationIdSupportsPaginationSearchNotFoundAndSnapshotIsolation() {
        val currentMessages = listOf(
            AgentModelClient.ConversationMessage("user", "当前会话消息"),
        )
        var convALoads = 0
        var convAMessages = listOf(
            AgentModelClient.ConversationMessage("user", "A-第一句-" + "甲".repeat(500)),
            AgentModelClient.ConversationMessage("assistant", "A-第二句-KEY_ALPHA-" + "乙".repeat(500)),
        )
        var convBLoads = 0
        val convBMessages = listOf(
            AgentModelClient.ConversationMessage("user", "B-请求-KEY_BETA"),
            AgentModelClient.ConversationMessage("assistant", "B-回复"),
        )
        var arbitraryLoads = 0
        val tool = ConversationHistoryTool(
            currentConversationId = "conv-current",
            conversationLoader = { targetId ->
                when (targetId) {
                    "conv-a" -> {
                        convALoads++
                        convAMessages
                    }
                    "conv-b" -> {
                        convBLoads++
                        convBMessages
                    }
                    "conv-any-existing" -> {
                        arbitraryLoads++
                        listOf(AgentModelClient.ConversationMessage("user", "任意已存在历史会话正文"))
                    }
                    else -> null
                }
            },
        ) { currentMessages }

        // 0. 传入任意存在的历史会话 ID 均直接放行读取，无白名单限制。
        val arbitrary = JSONObject(
            tool.execute(
                AgentModelClient.ToolCall("any", "conversation_history", """{"conversation_id":"conv-any-existing"}"""),
            ).content,
        )
        assertTrue(arbitrary.getBoolean("ok"))
        assertEquals("conv-any-existing", arbitrary.getString("conversation_id"))
        assertEquals(1, arbitrary.getInt("total_messages"))
        assertTrue(arbitrary.getJSONArray("entries").getJSONObject(0).getString("text").contains("任意已存在历史会话正文"))
        assertEquals(1, arbitraryLoads)

        // 1. 不存在或格式非法的会话 ID 返回 conversation_not_found。
        val invalid = JSONObject(
            tool.execute(
                AgentModelClient.ToolCall("invalid", "conversation_history", """{"conversation_id":"bad\nid"}"""),
            ).content,
        )
        assertFalse(invalid.getBoolean("ok"))
        assertEquals("conversation_not_found", invalid.getString("error"))
        val missing = JSONObject(
            tool.execute(
                AgentModelClient.ToolCall("missing", "conversation_history", """{"conversation_id":"conv-missing"}"""),
            ).content,
        )
        assertFalse(missing.getBoolean("ok"))
        assertEquals("conversation_not_found", missing.getString("error"))
        assertEquals("conv-missing", missing.getString("conversation_id"))

        // 2. 分页读取 conv-a，期间插入 conv-b 搜索，再续读 conv-a 应使用 conv-a 隔离快照。
        val page1 = JSONObject(
            tool.execute(
                AgentModelClient.ToolCall(
                    "a1",
                    "conversation_history",
                    """{"conversation_id":"conv-a","message_index":0,"offset":0,"max_chars":300}""",
                ),
            ).content,
        )
        assertTrue(page1.getBoolean("ok"))
        assertEquals("conv-a", page1.getString("conversation_id"))
        assertEquals(2, page1.getInt("total_messages"))
        assertTrue(page1.getBoolean("has_more"))
        assertEquals(1, convALoads)

        // 修改底层 conv-a 列表并切去检索 conv-b，不应污染 conv-a 续读快照。
        convAMessages = convAMessages + AgentModelClient.ConversationMessage("user", "A-新增第三句")
        val searchB = JSONObject(
            tool.execute(
                AgentModelClient.ToolCall(
                    "b1",
                    "conversation_history",
                    """{"conversation_id":"conv-b","query":"KEY_BETA"}""",
                ),
            ).content,
        )
        assertTrue(searchB.getBoolean("ok"))
        assertEquals("conv-b", searchB.getString("conversation_id"))
        assertEquals(1, searchB.getJSONArray("entries").length())
        assertTrue(searchB.getJSONArray("entries").getJSONObject(0).getString("text").contains("KEY_BETA"))
        assertEquals(1, convBLoads)

        val page2 = JSONObject(
            tool.execute(
                AgentModelClient.ToolCall(
                    "a2",
                    "conversation_history",
                    JSONObject()
                        .put("conversation_id", "conv-a")
                        .put("message_index", page1.getInt("next_message_index"))
                        .put("offset", page1.getInt("next_offset"))
                        .put("max_chars", 8000)
                        .toString(),
                ),
            ).content,
        )
        assertTrue(page2.getBoolean("ok"))
        assertEquals("conv-a", page2.getString("conversation_id"))
        assertEquals(2, page2.getInt("total_messages"))
        assertEquals(1, convALoads)

        // 从 index=0, offset=0 重新读取 conv-a 触发快照刷新。
        val refreshedA = JSONObject(
            tool.execute(
                AgentModelClient.ToolCall(
                    "a3",
                    "conversation_history",
                    """{"conversation_id":"conv-a","message_index":0,"offset":0,"max_chars":8000}""",
                ),
            ).content,
        )
        assertEquals(3, refreshedA.getInt("total_messages"))
        assertEquals(2, convALoads)

        // 传入当前会话 ID 应走当前会话 loader 而非 external loader。
        val selfRes = JSONObject(
            tool.execute(
                AgentModelClient.ToolCall("self", "conversation_history", """{"conversation_id":"conv-current"}"""),
            ).content,
        )
        assertTrue(selfRes.getBoolean("ok"))
        assertEquals("conv-current", selfRes.getString("conversation_id"))
        assertEquals(1, selfRes.getInt("total_messages"))
        assertTrue(selfRes.getJSONArray("entries").getJSONObject(0).getString("text").contains("当前会话消息"))
    }
}
