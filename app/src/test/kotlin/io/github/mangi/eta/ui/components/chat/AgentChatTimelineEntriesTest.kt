package io.github.mangi.eta.ui.components.chat

import io.github.mangi.eta.agent.media.ToolImageActivityPayload
import io.github.mangi.eta.ui.model.AgentMessageUi
import io.github.mangi.eta.ui.model.ThinkingMessageUi
import io.github.mangi.eta.ui.model.ToolActivityMessageUi
import io.github.mangi.eta.ui.model.ToolActivityStatusUi
import io.github.mangi.eta.ui.model.UserMessageUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentChatTimelineEntriesTest {

    @Test
    fun unchangedWorkProcessReusesPreviousEntry() {
        val thinking = ThinkingMessageUi(id = "think-1", content = "分析", isStreaming = false)
        val first = listOf(
            UserMessageUi(id = "user-1", content = "问题"),
            thinking,
            AgentMessageUi(id = "agent-1", content = "答", isStreaming = true),
        )
        val previous = first.toTimelineEntries()
        val next = listOf(
            first[0],
            thinking,
            AgentMessageUi(id = "agent-1", content = "答案", isStreaming = true),
        ).toTimelineEntries(previous)

        assertSame(previous[1], next[1])
    }

    @Test
    fun changedWorkProcessMemberCreatesNewEntry() {
        val first = listOf(ThinkingMessageUi(id = "think-1", content = "分析", isStreaming = true))
        val previous = first.toTimelineEntries()
        val next = listOf(
            ThinkingMessageUi(id = "think-1", content = "分析中", isStreaming = true),
        ).toTimelineEntries(previous)

        assertNotSame(previous[0], next[0])
    }

    @Test
    fun prependingTheStartOfAWorkProcessPreservesItsVisibleKey() {
        val partialThinking = ThinkingMessageUi("think-tail", "后续思考", isStreaming = false)
        val answer = AgentMessageUi("answer", "结果")
        val previous = listOf(partialThinking, answer).toTimelineEntries()
        val next = listOf(
            UserMessageUi("user", "问题"),
            ThinkingMessageUi("think-start", "起始思考", isStreaming = false),
            partialThinking,
            answer,
        ).toTimelineEntries(previous)

        assertEquals(previous[0].key, next[1].key)
        assertEquals(previous[1].key, next[2].key)
        assertEquals(2, (next[1] as AgentTimelineEntry.WorkProcess).messages.size)
    }

    @Test
    fun splittingAPreviouslyPrependedGroupDoesNotReuseItsKeyTwice() {
        val first = ThinkingMessageUi("think-first", "起始思考", isStreaming = false)
        val last = ThinkingMessageUi("think-last", "后续思考", isStreaming = false)
        val previous = listOf(first, last).toTimelineEntries(listOf(last).toTimelineEntries())

        val next = listOf(first, AgentMessageUi("answer", "中间结果"), last).toTimelineEntries(previous)

        assertEquals(next.size, next.map { it.key }.distinct().size)
    }

    @Test
    fun completedBlankThinkingIsExcludedFromTimelineAndWorkSummary() {
        val messages = listOf(
            UserMessageUi("user", "问题"),
            ThinkingMessageUi("think-valid", "分析过程", isStreaming = false),
            AgentMessageUi("answer", "最终回答"),
            ThinkingMessageUi("think-blank", " ", isStreaming = false),
        )

        val entries = messages.toTimelineEntries()
        assertEquals(3, entries.size)
        assertEquals(1, messages.workSummary().thinkingCount)
    }

    @Test
    fun mcpImageToolProjectsMediaEntryBelowWorkProcessWithoutSplittingIt() {
        val imagePayload = ToolImageActivityPayload(
            serverName = "ChartMCP",
            toolName = "render_line",
            images = listOf(
                ToolImageActivityPayload.ToolImageItem(
                    id = "mcpimg_1",
                    filePath = "/tmp/mcpimg_1.png",
                    width = 1200,
                    height = 800,
                ),
            ),
        )
        val thinking = ThinkingMessageUi("think-1", "规划绘图", isStreaming = false)
        val mcpTool = ToolActivityMessageUi(
            id = "tool-mcp-1",
            toolName = "mcp_srv_render_line_1234",
            status = ToolActivityStatusUi.Success,
            argumentsSummary = "调用 MCP 工具",
            command = imagePayload.encode(),
            resultSummary = "1 张图片",
            imageCount = 1,
        )
        val followUpTool = ToolActivityMessageUi(
            id = "tool-read-2",
            toolName = "read_file",
            status = ToolActivityStatusUi.Success,
            argumentsSummary = "读取文件",
        )
        val messages = listOf(
            UserMessageUi("user-1", "画一个图表"),
            thinking,
            mcpTool,
            followUpTool,
            AgentMessageUi("agent-1", "图表已完成", isStreaming = true),
        )

        val entries = messages.toTimelineEntries()
        assertEquals(4, entries.size)
        val work = entries[1] as AgentTimelineEntry.WorkProcess
        assertEquals(3, work.messages.size)
        val media = entries[2] as AgentTimelineEntry.ToolMedia
        assertEquals("media-tool-mcp-1", media.key)
        assertEquals(1, media.payload.images.size)

        // 流式正文刷新时，WorkProcess 与 ToolMedia 实例均被复用，跳过无谓重组。
        val next = messages.dropLast(1) + AgentMessageUi("agent-1", "图表已完成，说明如下", isStreaming = true)
        val nextEntries = next.toTimelineEntries(entries)
        assertSame(entries[1], nextEntries[1])
        assertSame(entries[2], nextEntries[2])
    }

    @Test
    fun singleToolImageSpecClampsTallWideAndTinyDimensionsGracefully() {
        val tall = resolveSingleToolImageSpec(1080, 2600, assistantOverlay = false, isWideScreen = false)
        assertTrue(tall.isTallCrop)
        assertFalse(tall.isWideCrop)
        assertTrue(tall.height.value <= 308f)

        val wide = resolveSingleToolImageSpec(2400, 320, assistantOverlay = false, isWideScreen = false)
        assertTrue(wide.isWideCrop)
        assertFalse(wide.isTallCrop)
        assertTrue(wide.height.value >= 112f)

        val tiny = resolveSingleToolImageSpec(160, 160, assistantOverlay = false, isWideScreen = false)
        assertTrue(tiny.isTinyInside)
        assertEquals(164f, tiny.width.value)

        val normal = resolveSingleToolImageSpec(1600, 900, assistantOverlay = false, isWideScreen = false)
        assertFalse(normal.isTallCrop)
        assertFalse(normal.isWideCrop)
        assertFalse(normal.isTinyInside)
    }
}
