package io.github.mangi.eta.agent.runtime

import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeWire
import android.content.Context
import io.github.mangi.eta.agent.model.AgentContextSnapshot
import io.github.mangi.eta.agent.model.AgentConversationCodec
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.core.AndroidAgentLogger
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/** 成功对话的续跑基座；不保存连接配置/密钥，仅保留非敏感模型与历史溯源。 */
internal class AgentContinuationBaseStore(
    rootDir: File,
    private val invalidationScope: CoroutineScope = removalScope,
) {
    private val rootDir = rootDir.absoluteFile.normalize()

    data class Base(
        val conversationId: String,
        val runId: String,
        val request: AgentRuntimeWire.RunRequest,
        val snapshot: AgentContextSnapshot?,
        val transcript: List<AgentModelClient.ConversationMessage>,
        val savedAt: Long,
        val originModelId: String = "",
        val originModelDisplayName: String = "",
        val historyUserMessageId: String = "",
        val historyUserDigest: String = "",
        val appliedRuntimeRunIds: List<String> = emptyList(),
    )

    fun save(base: Base) {
        io {
            // A queued invalidation for the previous turn must not delete this replacement.
            val key = rootDir to base.conversationId
            val previousRemoval = pendingRemovals[key]
            runCatching {
                val target = file(base.conversationId)
                val bytes = compressedPayload(base)
                if (bytes == null) {
                    warn("续跑基座裁剪后仍超过存储上限，放弃保存")
                    // 不能让更旧基座在新结果超限后继续被用于自动续跑。
                    deleteFile(base.conversationId)
                    return@runCatching
                }
                check(rootDir.isDirectory || rootDir.mkdirs())
                val temp = File(rootDir, "${target.name}.tmp")
                try {
                    temp.outputStream().use { it.write(bytes); it.fd.sync() }
                    clearWakeFence(key)
                    try {
                        Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                    } catch (_: AtomicMoveNotSupportedException) {
                        Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    }
                } finally { temp.delete() }
                if (previousRemoval != null) pendingRemovals.remove(key, previousRemoval)
                clearWakeFence(key)
                val files = rootDir.listFiles().orEmpty().filter { it.extension == "json" }
                if (files.size > MAX_BASES) {
                    val records = files.mapNotNull { record ->
                        readRecord(record) { Triple(record, it.getLong("savedAt"), it.getString("conversationId")) }
                    }
                    records.sortedBy { it.second }.take((records.size - MAX_BASES).coerceAtLeast(0))
                        .forEach { (record, _, conversationId) ->
                            clearWakeFence(rootDir to conversationId)
                            record.delete()
                        }
                }
            }.onFailure { warn("续跑基座保存失败：${it.javaClass.simpleName}") }
        }
    }

    fun load(conversationId: String): Base? = io {
        val key = rootDir to conversationId
        if (pendingRemovals.containsKey(key)) return@io null
        val target = file(conversationId)
        readRecord(target, ::decode)?.takeIf { base ->
            val valid = base.conversationId == conversationId && System.currentTimeMillis() - base.savedAt <= TTL_MS
            if (!valid) {
                clearWakeFence(key)
                target.delete()
            }
            valid && !pendingRemovals.containsKey(key)
        }
    }

    fun remove(conversationId: String) {
        io {
            pendingRemovals.remove(rootDir to conversationId)
            deleteFile(conversationId)
        }
    }

    /** Reject wakeups immediately while the application worker removes the stored base. */
    fun invalidate(conversationId: String): Job {
        val key = rootDir to conversationId
        val removal = checkNotNull(pendingRemovals.compute(key) { _, previous ->
            invalidationScope.launch(start = CoroutineStart.LAZY) {
                previous?.join()
                val self = this.coroutineContext[Job]
                synchronized(LOCK) {
                    if (pendingRemovals[key] === self) deleteFile(conversationId)
                }
            }
        })
        clearWakeFence(key)
        removal.invokeOnCompletion { pendingRemovals.remove(key, removal) }
        removal.start()
        return removal
    }

    private fun deleteFile(conversationId: String) {
        clearWakeFence(rootDir to conversationId)
        runCatching { file(conversationId).delete() }
    }

    /** Capture before loading on the worker. Main can reject a replaced base without reading it. */
    fun wakeFence(conversationId: String): WakeFence {
        val key = rootDir to conversationId
        val token = synchronized(WAKE_FENCE_LOCK) {
            wakeFences.getOrPut(key) {
                if (wakeFences.size >= MAX_WAKE_FENCES) wakeFences.remove(wakeFences.keys.first())
                Any()
            }
        }
        return WakeFence(key, token)
    }

    class WakeFence internal constructor(private val key: Pair<File, String>, private val token: Any) {
        fun isCurrent(): Boolean = !pendingRemovals.containsKey(key) &&
            synchronized(WAKE_FENCE_LOCK) { wakeFences[key] === token }
    }

    private fun <T> readRecord(target: File, decode: (JSONObject) -> T): T? {
        if (!target.exists()) return null
        return runCatching {
            require(target.length() <= MAX_BYTES)
            val bytes = target.inputStream().buffered().use { input ->
                input.mark(2)
                val gzip = input.read() == 0x1f && input.read() == 0x8b
                input.reset()
                if (gzip) {
                    GZIPInputStream(input).use { it.readNBytes(MAX_DECODED_BYTES + 1) }
                } else {
                    input.readNBytes(MAX_BYTES + 1)
                }
            }
            require(bytes.size <= MAX_DECODED_BYTES)
            decode(JSONObject(bytes.toString(Charsets.UTF_8)))
        }.getOrElse { target.delete(); null }
    }

    private fun compressedPayload(base: Base): ByteArray? {
        compress(base)?.let { return it }
        val olderTrimmed = trimToolResults(base, olderOnly = true, limit = 1_024)
        if (olderTrimmed != base) compress(olderTrimmed)?.let { return it }
        val allTrimmed = trimToolResults(olderTrimmed, olderOnly = false, limit = 8_192)
        if (allTrimmed != olderTrimmed) compress(allTrimmed)?.let { return it }
        val toolsTrimmed = trimToolResults(allTrimmed, olderOnly = false, limit = 1_024)
        if (toolsTrimmed != allTrimmed) compress(toolsTrimmed)?.let { return it }

        val assistantTrimmed = trimAssistantPayloads(toolsTrimmed, olderOnly = true)
        if (assistantTrimmed != toolsTrimmed) compress(assistantTrimmed)?.let { return it }

        var tail = assistantTrimmed
        for (turns in listOf(8, 4, 2)) {
            val shorter = keepRecentTurns(tail, turns)
            if (shorter != tail) compress(shorter)?.let { return it }
            tail = shorter
        }
        val trimmedTail = trimAssistantPayloads(tail, olderOnly = false)
        if (trimmedTail != tail) compress(trimmedTail)?.let { return it }
        val latestTurn = keepRecentTurns(trimmedTail, 1)
        return if (latestTurn == trimmedTail) null else compress(latestTurn)
    }

    private fun compress(base: Base): ByteArray? {
        val text = encode(base).toString()
        if (text.length > MAX_DECODED_BYTES) return null
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_DECODED_BYTES) return null
        val output = object : ByteArrayOutputStream() {
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                if (length > MAX_BYTES - size()) throw CompressedLimitExceeded()
                super.write(bytes, offset, length)
            }

            override fun write(value: Int) {
                if (size() >= MAX_BYTES) throw CompressedLimitExceeded()
                super.write(value)
            }
        }
        return try {
            GZIPOutputStream(output).use { it.write(bytes) }
            output.toByteArray()
        } catch (_: CompressedLimitExceeded) {
            null
        }
    }

    private class CompressedLimitExceeded : IOException()

    private fun trimToolResults(base: Base, olderOnly: Boolean, limit: Int): Base {
        fun trim(messages: List<AgentModelClient.ConversationMessage>, recentStart: Int) =
            messages.mapIndexed { index, message ->
                if (message.role != "tool" || index >= recentStart ||
                    maxOf(message.content.length, message.contentJson.length) <= limit) return@mapIndexed message
                // Do not copy a fragment of raw multipart data into the durable text field.
                val body = message.content
                val marker = "\n[Tool output shortened in saved continuation]\n"
                val preview = minOf(limit - marker.length, body.length)
                val head = body.take(preview / 2).trimEnd { it.isHighSurrogate() }
                val tail = body.takeLast(preview - preview / 2).trimStart { it.isLowSurrogate() }
                message.copy(content = "$head$marker$tail", contentJson = "")
            }

        fun recentStart(messages: List<AgentModelClient.ConversationMessage>): Int {
            if (!olderOnly) return messages.size
            val users = messages.indices.filter { messages[it].role == "user" }
            return users.getOrNull(users.size - 2) ?: 0
        }

        val snapshot = base.snapshot?.let { it.copy(messages = trim(it.messages, recentStart(it.messages))) }
        val history = base.request.history
        // The current request is itself a turn, so protect at least its nearest predecessor.
        val historyStart = if (olderOnly) history.indexOfLast { it.role == "user" }.coerceAtLeast(0) else history.size
        return base.copy(
            request = base.request.copy(history = trim(history, historyStart)),
            snapshot = snapshot,
            transcript = if (olderOnly) base.transcript else trim(base.transcript, base.transcript.size),
        )
    }

    private fun trimAssistantPayloads(base: Base, olderOnly: Boolean): Base {
        fun trim(messages: List<AgentModelClient.ConversationMessage>, protectedTurns: Int) =
            buildList {
                val recentStart = if (olderOnly) recentTurnStart(messages, protectedTurns) else messages.size
                var omitToolResults = false
                messages.forEachIndexed { index, message ->
                    if (message.role != "tool") omitToolResults = false
                    if (message.role == "tool" && omitToolResults) return@forEachIndexed
                    if (index >= recentStart || message.role != "assistant") {
                        add(message)
                        return@forEachIndexed
                    }
                    // Oversized call arguments cannot be sliced as JSON. Omit the whole batch together.
                    omitToolResults = message.toolCallsJson.length > HISTORICAL_FIELD_CHARS
                    val omitContentJson = message.contentJson.length > HISTORICAL_FIELD_CHARS
                    val content = message.content.take(HISTORICAL_FIELD_CHARS).trimEnd { it.isHighSurrogate() }
                    val reasoning = message.reasoningContent.take(HISTORICAL_FIELD_CHARS).trimEnd { it.isHighSurrogate() }
                    val note = if (omitToolResults) {
                        "\n[Historical tool call batch omitted in saved continuation]"
                    } else if (content != message.content || omitContentJson) {
                        "\n[Assistant message shortened in saved continuation]"
                    } else ""
                    add(message.copy(
                        content = content + note,
                        contentJson = if (note.isNotEmpty()) "" else message.contentJson,
                        reasoningContent = reasoning,
                        toolCallsJson = if (omitToolResults) "" else message.toolCallsJson,
                    ))
                }
            }
        return base.copy(
            request = base.request.copy(history = trim(base.request.history, protectedTurns = 1)),
            snapshot = base.snapshot?.let { it.copy(messages = trim(it.messages, protectedTurns = 2)) },
            transcript = if (olderOnly) base.transcript else trim(base.transcript, protectedTurns = 0),
        )
    }

    private fun keepRecentTurns(base: Base, turns: Int): Base {
        fun tail(messages: List<AgentModelClient.ConversationMessage>, count: Int): List<AgentModelClient.ConversationMessage> {
            val start = recentTurnStart(messages, count)
            if (start == 0) return messages
            val kept = messages.drop(start)
            if (base.historyUserMessageId.isBlank()) return kept
            // Several job notices can follow the last human turn. Keep its ID for the next wake's freshness check.
            val anchor = messages.subList(0, start).lastOrNull {
                it.role == "user" && it.messageId == base.historyUserMessageId
            } ?: return kept
            val bounded = if (maxOf(anchor.content.length, anchor.contentJson.length) > HISTORICAL_FIELD_CHARS) {
                anchor.copy(
                    content = anchor.content.take(HISTORICAL_FIELD_CHARS).trimEnd { it.isHighSurrogate() } +
                        "\n[Earlier user message shortened in saved continuation]",
                    contentJson = "",
                )
            } else anchor
            return listOf(bounded) + kept
        }
        return base.copy(
            request = base.request.copy(history = tail(base.request.history, turns - 1)),
            snapshot = base.snapshot?.let { it.copy(messages = tail(it.messages, turns)) },
        )
    }

    private fun recentTurnStart(messages: List<AgentModelClient.ConversationMessage>, turns: Int): Int {
        if (turns == 0) return messages.size
        var remaining = turns
        for (index in messages.indices.reversed()) {
            val role = messages[index].role
            if ((role == "user" || role == AgentConversationCodec.JOB_NOTICE_ROLE) && --remaining == 0) return index
        }
        return 0
    }

    private fun encode(base: Base): JSONObject {
        val request = base.request
        val safeSnapshot = base.snapshot?.let {
            it.copy(messages = AgentConversationCodec.decodeTranscript(AgentConversationCodec.encodeTranscriptForStorage(it.messages)))
        }
        return JSONObject().put("conversationId", base.conversationId).put("runId", base.runId)
            .put("savedAt", base.savedAt)
            .put("originModelId", base.originModelId).put("originModelDisplayName", base.originModelDisplayName)
            .put("historyUserMessageId", base.historyUserMessageId).put("historyUserDigest", base.historyUserDigest)
            .put("appliedRuntimeRunIds", JSONArray(base.appliedRuntimeRunIds))
            .put("snapshot", safeSnapshot?.let { JSONObject(it.encode()) } ?: JSONObject.NULL)
            .also { record ->
                val messages = base.snapshot?.messages
                if (messages != null && base.transcript.size <= messages.size &&
                    base.transcript == messages.takeLast(base.transcript.size)) {
                    record.put("transcriptFromSnapshot", base.transcript.size)
                } else {
                    record.put("transcript", JSONArray(AgentConversationCodec.encodeTranscriptForStorage(base.transcript)))
                }
            }
            .put("request", JSONObject().put("runId", request.runId).put("prompt", request.prompt)
                .put("operation", request.operation).put("modelSessionId", request.effectiveModelSessionId)
                .also { stored ->
                    val messages = base.snapshot?.messages
                    if (messages != null && request.history.size <= messages.size &&
                        request.history == messages.take(request.history.size)) {
                        stored.put("historyFromSnapshot", request.history.size)
                    } else {
                        stored.put("history", JSONArray(AgentConversationCodec.encodeTranscriptForStorage(request.history)))
                    }
                }
                .put("images", JSONArray().also { array -> request.images.forEach { image ->
                    array.put(JSONObject().put("reference", image.reference).put("mimeType", image.mimeType)
                        .put("bytes", image.bytes).put("width", image.width ?: JSONObject.NULL)
                        .put("height", image.height ?: JSONObject.NULL).put("source", image.source)
                        .put("preserveOriginal", image.preserveOriginal))
                } })
                .put("handoff", request.handoff?.let { handoff ->
                    JSONObject().put("id", handoff.id).put("source", handoff.source).put("payload", handoff.payload)
                        .put("dismissEntrySurfaceOnForegroundOperation", handoff.dismissEntrySurfaceOnForegroundOperation)
                } ?: JSONObject.NULL))
    }

    private fun decode(json: JSONObject): Base {
        val stored = json.getJSONObject("request")
        val handoff = stored.optJSONObject("handoff")?.let {
            AgentRuntimeWire.EntryHandoff(it.getString("id"), it.getString("source"), it.getString("payload"),
                it.optBoolean("dismissEntrySurfaceOnForegroundOperation", false))
        }
        val images = stored.optJSONArray("images") ?: JSONArray()
        val snapshot = AgentContextSnapshot.decode(json.optString("snapshot", "").takeUnless { it == "null" })
        fun snapshotSlice(count: Int, fromEnd: Boolean): List<AgentModelClient.ConversationMessage> {
            val messages = requireNotNull(snapshot).messages
            require(count in 0..messages.size)
            return if (fromEnd) messages.takeLast(count) else messages.take(count)
        }
        return Base(
            conversationId = json.getString("conversationId"), runId = json.getString("runId"),
            savedAt = json.getLong("savedAt"),
            originModelId = json.optString("originModelId"), originModelDisplayName = json.optString("originModelDisplayName"),
            historyUserMessageId = json.optString("historyUserMessageId"), historyUserDigest = json.optString("historyUserDigest"),
            appliedRuntimeRunIds = json.optJSONArray("appliedRuntimeRunIds")?.let { array ->
                (0 until array.length()).map { array.getString(it) }
            }.orEmpty(),
            request = AgentRuntimeWire.RunRequest(
                runId = stored.getString("runId"), prompt = stored.getString("prompt"),
                config = AgentModelClient.ModelConfig(baseUrl = "", apiKey = "", model = "", systemPrompt = ""),
                operation = stored.optString("operation", AgentRuntimeWire.OP_CHAT),
                modelSessionId = stored.optString("modelSessionId", ""), handoff = handoff,
                history = if (stored.has("historyFromSnapshot")) snapshotSlice(stored.getInt("historyFromSnapshot"), fromEnd = false)
                    else AgentConversationCodec.decodeTranscript(stored.optJSONArray("history")?.toString()),
                images = (0 until images.length()).map { index -> images.getJSONObject(index).let {
                    AgentModelClient.ModelImage(it.getString("reference"), it.getString("mimeType"), it.optInt("bytes"),
                        it.optInt("width").takeIf { value -> value > 0 }, it.optInt("height").takeIf { value -> value > 0 },
                        it.optString("source", "unknown"), it.optBoolean("preserveOriginal", false))
                } },
            ),
            snapshot = snapshot,
            transcript = if (json.has("transcriptFromSnapshot")) snapshotSlice(json.getInt("transcriptFromSnapshot"), fromEnd = true)
                else AgentConversationCodec.decodeTranscript(json.optJSONArray("transcript")?.toString()),
        )
    }

    /** 多个默认 store 实例共用锁，读、淘汰与原子替换不交叉。 */
    private fun <T> io(block: () -> T): T = runBlocking(Dispatchers.IO) { synchronized(LOCK) { block() } }
    private fun file(id: String): File = File(rootDir,
        MessageDigest.getInstance("SHA-256").digest(id.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) } + ".json")

    companion object {
        private val LOCK = Any()
        private val removalScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val pendingRemovals = ConcurrentHashMap<Pair<File, String>, Job>()
        private val WAKE_FENCE_LOCK = Any()
        private val wakeFences = linkedMapOf<Pair<File, String>, Any>()
        private const val MAX_WAKE_FENCES = 64
        private fun clearWakeFence(key: Pair<File, String>) {
            synchronized(WAKE_FENCE_LOCK) { wakeFences.remove(key) }
        }
        private const val MAX_BYTES = 4 * 1024 * 1024
        private const val MAX_DECODED_BYTES = 32 * 1024 * 1024
        private const val MAX_BASES = 16
        private const val HISTORICAL_FIELD_CHARS = 8_192
        private const val TTL_MS = 24 * 60 * 60 * 1000L
        fun default(context: Context) = AgentContinuationBaseStore(File(context.filesDir, "agent/continuation-bases"))
        private fun warn(message: String) { runCatching { AndroidAgentLogger.warn(message) } }
    }
}
