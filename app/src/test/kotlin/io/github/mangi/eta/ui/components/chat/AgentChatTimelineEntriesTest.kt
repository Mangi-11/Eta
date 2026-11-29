package io.github.mangi.eta.ui.components.chat

import io.github.mangi.eta.ui.model.AgentMessageUi
import io.github.mangi.eta.ui.model.ThinkingMessageUi
import io.github.mangi.eta.ui.model.ToolActivityMessageUi
import io.github.mangi.eta.ui.model.ToolActivityStatusUi
import io.github.mangi.eta.ui.model.UserMessageOrigin
import io.github.mangi.eta.ui.model.UserMessageUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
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
    fun backgroundJobJoinsFollowingWorkAndHumanMessageStillSeparatesWorkProcesses() {
        val earlierThinking = ThinkingMessageUi("earlier-thinking", "Earlier work", isStreaming = false)
        val human = UserMessageUi("human", "Question", origin = UserMessageOrigin.Human)
        val notice = backgroundJobNotice()
        val thinking = ThinkingMessageUi("wakeup-thinking", "Review the command result", isStreaming = false)
        val tool = ToolActivityMessageUi(
            id = "read-job",
            toolName = "terminal_job",
            status = ToolActivityStatusUi.Success,
            argumentsSummary = "Read job output",
        )
        val answer = AgentMessageUi("answer", "Result")

        assertEquals(
            listOf(
                AgentTimelineEntry.WorkProcess("work-earlier-thinking", listOf(earlierThinking)),
                AgentTimelineEntry.Message(human),
                AgentTimelineEntry.WorkProcess("work-wakeup", listOf(notice, thinking, tool)),
                AgentTimelineEntry.Message(answer),
            ),
            listOf(earlierThinking, human, notice, thinking, tool, answer).toTimelineEntries(),
        )
    }

    @Test
    fun standaloneBackgroundJobFormsAWorkProcessAndKeepsItsKeyWhenThinkingAppends() {
        val notice = backgroundJobNotice()
        val previous = listOf(notice).toTimelineEntries()
        val thinking = ThinkingMessageUi("wakeup-thinking", "Review the command result", isStreaming = true)
        val next = listOf(notice, thinking).toTimelineEntries(previous)

        assertEquals(AgentTimelineEntry.WorkProcess("work-wakeup", listOf(notice)), previous.single())
        assertEquals(AgentTimelineEntry.WorkProcess(previous.single().key, listOf(notice, thinking)), next.single())
    }

    @Test
    fun prependingBackgroundJobFromHistoryPreservesTheVisibleWorkProcessKey() {
        val notice = backgroundJobNotice()
        val thinking = ThinkingMessageUi("wakeup-thinking", "Review the command result", isStreaming = false)
        val answer = AgentMessageUi("answer", "Result")
        val previous = listOf(thinking, answer).toTimelineEntries()

        val next = listOf(notice, thinking, answer).toTimelineEntries(previous)

        assertEquals(AgentTimelineEntry.WorkProcess(previous[0].key, listOf(notice, thinking)), next[0])
        assertEquals(previous[1].key, next[1].key)
    }

    private fun backgroundJobNotice() = UserMessageUi(
        id = "wakeup",
        content = "Background command job_3a20f04c completed\nExit code: 0",
        origin = UserMessageOrigin.BackgroundJob,
    )
}
