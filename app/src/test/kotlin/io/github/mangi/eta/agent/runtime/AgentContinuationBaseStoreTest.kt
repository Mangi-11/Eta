package io.github.mangi.eta.agent.runtime

import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeWire
import io.github.mangi.eta.agent.runtime.ipc.AgentUiHandoffPayload
import io.github.mangi.eta.agent.model.AgentContextSnapshot
import io.github.mangi.eta.agent.model.AgentConversationCodec
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import java.io.File
import java.util.Base64
import java.util.concurrent.LinkedBlockingQueue
import java.util.zip.GZIPInputStream
import kotlin.coroutines.CoroutineContext
import kotlin.random.Random
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AgentContinuationBaseStoreTest {
    @get:Rule val temporary = TemporaryFolder()
    private fun base(id: String = "conversation", savedAt: Long = System.currentTimeMillis()): AgentContinuationBaseStore.Base {
        val request = AgentRuntimeWire.RunRequest("run", "原任务", AgentModelClient.ModelConfig(
            baseUrl = "https://example.invalid", apiKey = "不能落盘的密钥", model = "model", systemPrompt = "敏感配置"),
            emptyList(), history = listOf(AgentModelClient.ConversationMessage("user", "历史")),
            handoff = AgentRuntimeWire.EntryHandoff("run", AgentRuntimeWire.AGENT_UI_HANDOFF_SOURCE,
                AgentUiHandoffPayload(id).toJson()), modelSessionId = "session")
        return AgentContinuationBaseStore.Base(id, "run", request,
            AgentContextSnapshot(operationId = "run", messages = request.history),
            listOf(AgentModelClient.ConversationMessage("assistant", "原结果")), savedAt)
    }

    @Test fun saveAndLoadPreserveContinuationContentWithoutConfig() {
        val store = AgentContinuationBaseStore(temporary.root)
        val original = base()
        store.save(original)
        val loaded = AgentContinuationBaseStore(temporary.root).load(original.conversationId)!!
        assertEquals(original.conversationId, loaded.conversationId)
        assertEquals(original.runId, loaded.runId)
        assertEquals(original.snapshot, loaded.snapshot)
        assertEquals(original.transcript, loaded.transcript)
        assertEquals(original.savedAt, loaded.savedAt)
        assertEquals(original.request.history, loaded.request.history)
        assertEquals(original.request.prompt, loaded.request.prompt)
        assertEquals(original.request.handoff, loaded.request.handoff)
        assertEquals("session", loaded.request.effectiveModelSessionId)
        assertEquals("", loaded.request.config.apiKey)
        store.remove(original.conversationId)
        assertNull(store.load(original.conversationId))
    }

    @Test fun provenanceRoundTripsAndOldJsonDefaultsRemainCompatible() {
        val store = AgentContinuationBaseStore(temporary.root)
        val original = base().copy(originModelId = "actual-wire-model", originModelDisplayName = "模型 A",
            historyUserMessageId = "user-origin", historyUserDigest = "digest", appliedRuntimeRunIds = listOf("previous"))
        store.save(original)
        val restored = store.load("conversation")!!
        assertEquals(original.originModelId, restored.originModelId)
        assertEquals(original.originModelDisplayName, restored.originModelDisplayName)
        assertEquals(original.historyUserMessageId, restored.historyUserMessageId)
        assertEquals(original.historyUserDigest, restored.historyUserDigest)
        assertEquals(original.appliedRuntimeRunIds, restored.appliedRuntimeRunIds)
        val file = temporary.root.listFiles()!!.single()
        val legacy = readCompressedRecord(file)
        val snapshot = legacy.getJSONObject("snapshot")
        legacy.put("snapshot", snapshot.toString())
        legacy.getJSONObject("request").apply {
            remove("historyFromSnapshot")
            put("history", snapshot.getJSONArray("messages"))
        }
        listOf("originModelId", "originModelDisplayName", "historyUserMessageId", "historyUserDigest", "appliedRuntimeRunIds")
            .forEach(legacy::remove)
        file.writeText(legacy.toString())
        val loaded = store.load("conversation")!!
        assertEquals("", loaded.originModelId)
        assertEquals("", loaded.originModelDisplayName)
        assertEquals("", loaded.historyUserMessageId)
        assertTrue(loaded.appliedRuntimeRunIds.isEmpty())
        assertEquals(original.request.history, loaded.request.history)
    }

    @Test fun newerBaseReplacesTheSameConversationAtomically() {
        val store = AgentContinuationBaseStore(temporary.root)
        val first = base()
        store.save(first)
        val newer = first.copy(request = first.request.copy(prompt = "新任务"), savedAt = first.savedAt + 1)
        store.save(newer)
        assertEquals("新任务", store.load("conversation")!!.request.prompt)
        assertEquals(newer.savedAt, store.load("conversation")!!.savedAt)
        assertEquals(1, temporary.root.listFiles().orEmpty().size)
    }

    @Test fun invalidationRejectsWakeupsAndFinishesBeforeTheNextBaseIsSaved() = runBlocking {
        val store = AgentContinuationBaseStore(temporary.root)
        val reader = AgentContinuationBaseStore(temporary.root)
        val original = base()
        store.save(original)
        store.save(base("another"))

        val removal = store.invalidate(original.conversationId)
        assertNull(reader.load(original.conversationId))
        assertEquals("another", reader.load("another")?.conversationId)
        store.invalidate(original.conversationId).join()
        removal.join()

        val replacement = original.copy(runId = "next-run")
        store.save(replacement)
        assertEquals(replacement.runId, reader.load(original.conversationId)?.runId)
    }

    @Test fun queuedInvalidationCannotDeleteANewerSave() = runBlocking {
        val queued = LinkedBlockingQueue<Runnable>()
        val dispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) { queued.add(block) }
        }
        val invalidator = AgentContinuationBaseStore(temporary.root, CoroutineScope(dispatcher))
        val writer = AgentContinuationBaseStore(temporary.root)
        val original = base()
        writer.save(original)
        val fence = writer.wakeFence(original.conversationId)
        writer.save(base("unrelated"))
        assertTrue(fence.isCurrent())
        val pending = invalidator.invalidate(original.conversationId)
        assertFalse(pending.isCompleted)
        assertFalse(fence.isCurrent())
        assertNull(writer.load(original.conversationId))

        val replacement = original.copy(runId = "newer", savedAt = original.savedAt + 1)
        writer.save(replacement)
        queued.remove().run()
        pending.join()

        assertEquals(replacement.runId, writer.load(original.conversationId)?.runId)
        assertTrue(writer.wakeFence(original.conversationId).isCurrent())
    }

    @Test fun largeBaseRoundTripsThroughGzipAndReusesExactSnapshotSlices() {
        val store = AgentContinuationBaseStore(temporary.root)
        val original = base()
        val history = listOf(AgentModelClient.ConversationMessage("user", "工程历史 ".repeat(160_000), messageId = "user-earlier"))
        val transcript = original.transcript
        val snapshot = original.snapshot!!.copy(messages = history + transcript)
        store.save(original.copy(request = original.request.copy(history = history), snapshot = snapshot))

        val file = temporary.root.listFiles()!!.single()
        assertEquals(listOf(0x1f, 0x8b), file.inputStream().use { listOf(it.read(), it.read()) })
        val record = readCompressedRecord(file)
        assertEquals(history.size, record.getJSONObject("request").getInt("historyFromSnapshot"))
        assertEquals(transcript.size, record.getInt("transcriptFromSnapshot"))
        assertFalse(record.getJSONObject("request").has("history"))
        assertFalse(record.has("transcript"))
        assertTrue(record.toString().toByteArray(Charsets.UTF_8).size > 512 * 1024)
        assertTrue(file.length() < 512L * 1024)

        val restored = store.load(original.conversationId)!!
        assertEquals(snapshot, restored.snapshot)
        assertEquals(history, restored.request.history)
        assertEquals(transcript, restored.transcript)
    }

    @Test fun oversizedToolBodyIsTrimmedWithoutLosingRecentTurnsOrToolLinks() {
        val store = AgentContinuationBaseStore(temporary.root)
        val original = base()
        val calls = AgentModelClient.ConversationMessage(
            "assistant", toolCallsJson = """[{"id":"call-old","type":"function","function":{"name":"terminal_job","arguments":"{}"}}]""",
        )
        val tool = AgentModelClient.ConversationMessage("tool", highEntropyText(), toolCallId = "call-old", messageId = "old-output")
        val recent = AgentModelClient.ConversationMessage("user", "recent turn", messageId = "user-recent")
        val completion = AgentModelClient.ConversationMessage("assistant", "recent answer", messageId = "answer")
        val messages = listOf(
            AgentModelClient.ConversationMessage("user", "old turn"), calls, tool,
            AgentModelClient.ConversationMessage("user", "intermediate turn"),
            AgentModelClient.ConversationMessage("assistant", "intermediate answer"),
            recent, completion,
        )
        store.save(original.copy(
            request = original.request.copy(history = messages.dropLast(1)),
            snapshot = original.snapshot!!.copy(messages = messages),
            transcript = listOf(completion),
        ))

        val loaded = store.load(original.conversationId)!!
        val loadedSnapshot = requireNotNull(loaded.snapshot)
        val trimmed = loadedSnapshot.messages[2]
        assertEquals(calls, loadedSnapshot.messages[1])
        assertEquals(tool.copy(content = trimmed.content), trimmed)
        assertTrue(trimmed.content.contains("Tool output shortened in saved continuation"))
        assertTrue(trimmed.content.length < 2_000)
        assertEquals(listOf(recent, completion), loadedSnapshot.messages.takeLast(2))
        assertEquals(trimmed, loaded.request.history[2])
        assertEquals(listOf(completion), loaded.transcript)
        assertTrue(temporary.root.listFiles()!!.single().length() <= 4L * 1024 * 1024)
    }

    @Test fun oversizedBaseIsRejectedAndDoesNotKeepStaleBase() {
        val store = AgentContinuationBaseStore(temporary.root)
        val base = base()
        store.save(base)
        store.save(base.copy(request = base.request.copy(prompt = highEntropyText())))
        assertNull(store.load(base.conversationId))
        assertTrue(temporary.root.listFiles().orEmpty().none { it.extension == "json" })
    }

    @Test fun oversizedOlderAssistantPayloadIsTrimmedAndToolBatchRemainsConsistent() {
        val store = AgentContinuationBaseStore(temporary.root)
        val original = base()
        val arguments = JSONObject().put("text", "x".repeat(20_000)).toString()
        val oldAssistant = AgentModelClient.ConversationMessage(
            "assistant",
            content = "Old context ".repeat(1_500),
            reasoningContent = highEntropyText(),
            toolCallsJson = """[{"id":"old-call","type":"function","function":{"name":"terminal_job","arguments":${JSONObject.quote(arguments)}}}]""",
            messageId = "assistant-old",
        )
        val history = listOf(
            AgentModelClient.ConversationMessage("user", "old turn", messageId = "user-old"),
            oldAssistant,
            AgentModelClient.ConversationMessage("tool", "Old result", toolCallId = "old-call"),
            AgentModelClient.ConversationMessage("user", "previous turn", messageId = "user-previous"),
            AgentModelClient.ConversationMessage("assistant", "previous response", reasoningContent = "Retain this"),
        )
        val recent = listOf(
            AgentModelClient.ConversationMessage("user", "current turn", messageId = "user-current"),
            AgentModelClient.ConversationMessage("assistant", "current response", reasoningContent = "Retain this too"),
        )
        store.save(original.copy(
            request = original.request.copy(history = history),
            snapshot = original.snapshot!!.copy(messages = history + recent),
            transcript = recent.takeLast(1),
        ))

        val restored = requireNotNull(store.load(original.conversationId))
        val messages = requireNotNull(restored.snapshot).messages
        val trimmed = messages.single { it.messageId == oldAssistant.messageId }
        assertTrue(trimmed.reasoningContent.isNotBlank() && trimmed.reasoningContent.length < 10_000)
        assertTrue(trimmed.content.contains("Historical tool call batch omitted"))
        assertTrue(trimmed.content.length < 10_000)
        assertTrue(trimmed.toolCallsJson.isBlank())
        assertFalse(messages.any { it.toolCallId == "old-call" })
        assertEquals(history.takeLast(2) + recent, messages.takeLast(4))
        assertEquals(messages.dropLast(2), restored.request.history)
        assertEquals(recent.takeLast(1), restored.transcript)
    }

    @Test fun oversizedHistoryFallsBackToRecentTurnsAndKeepsTheHumanWakeAnchor() {
        val store = AgentContinuationBaseStore(temporary.root)
        val original = base()
        val anchor = AgentModelClient.ConversationMessage("user", "Keep monitoring", messageId = "user-anchor")
        val history = listOf(
            AgentModelClient.ConversationMessage("user", highEntropyText(), messageId = "discarded-old"),
            anchor,
        ) + (1..10).flatMap { index ->
            listOf(
                AgentModelClient.ConversationMessage(AgentConversationCodec.JOB_NOTICE_ROLE, "Job $index completed"),
                AgentModelClient.ConversationMessage("assistant", "Report $index"),
            )
        }
        store.save(original.copy(
            request = original.request.copy(history = history.dropLast(2)),
            snapshot = original.snapshot!!.copy(messages = history),
            transcript = history.takeLast(1),
            historyUserMessageId = anchor.messageId,
        ))

        val restored = requireNotNull(store.load(original.conversationId))
        val messages = requireNotNull(restored.snapshot).messages
        assertFalse(messages.any { it.messageId == "discarded-old" })
        assertEquals(anchor, messages.first())
        assertEquals(history.takeLast(4), messages.takeLast(4))
        assertEquals(anchor, restored.request.history.first())
        assertEquals(history.takeLast(1), restored.transcript)
        assertEquals(anchor, AgentContinuationBuilder.buildJobNotice(restored, "Next result", "job-next")
            .history.last { it.role == "user" })
    }

    @Test fun seventeenthConversationEvictsOldestSavedAt() {
        val store = AgentContinuationBaseStore(temporary.root)
        val now = System.currentTimeMillis()
        ((16 downTo 1).toList() + 17).forEach { store.save(base("c$it", now - 100 + it)) }
        assertNull(store.load("c1"))
        (2..17).forEach { assertEquals("c$it", store.load("c$it")?.conversationId) }
        assertEquals(16, temporary.root.listFiles().orEmpty().count { it.extension == "json" })
    }

    @Test fun expiredBaseReturnsNullAndDeletesFile() {
        val store = AgentContinuationBaseStore(temporary.root)
        store.save(base(savedAt = System.currentTimeMillis() - 24 * 60 * 60 * 1000L - 1))
        assertNull(store.load("conversation"))
        assertTrue(temporary.root.listFiles().orEmpty().isEmpty())
    }

    @Test fun corruptJsonReturnsNullAndDeletesFile() {
        val store = AgentContinuationBaseStore(temporary.root)
        store.save(base())
        val file = temporary.root.listFiles()!!.single()
        file.writeText("{坏文件")
        assertNull(store.load("conversation"))
        assertFalse(file.exists())
    }

    @Test fun serializedBaseContainsNoCredentialFieldsOrConfigValues() {
        val store = AgentContinuationBaseStore(temporary.root)
        store.save(base())
        val stored = readCompressedRecord(temporary.root.listFiles()!!.single()).toString()
        listOf("apiKey", "token", "authorization", "config", "不能落盘的密钥", "敏感配置", "example.invalid")
            .forEach { assertFalse("不应序列化 $it", stored.contains(it, ignoreCase = true)) }
    }

    @Test fun conversationIdsCannotEscapeThePrivateDirectory() {
        val root = File(temporary.root, "bases")
        val store = AgentContinuationBaseStore(root)
        store.save(base("../../outside"))
        assertEquals("../../outside", store.load("../../outside")?.conversationId)
        assertEquals(root.canonicalFile, root.listFiles()!!.single().canonicalFile.parentFile)
    }

    private fun readCompressedRecord(file: File): JSONObject =
        GZIPInputStream(file.inputStream()).bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }

    private fun highEntropyText(): String =
        Base64.getEncoder().encodeToString(Random(17).nextBytes(4 * 1024 * 1024 + 128 * 1024))
}
