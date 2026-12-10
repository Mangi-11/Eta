package io.github.mangi.eta.agent.subagent

import android.content.Context
import io.github.mangi.eta.agent.model.AgentConversationCodec
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.db.SubagentSessionEntity
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/**
 * 子分身持久化状态与活跃运行句柄中心。
 *
 * - 活跃期仅在内存中登记 [ActiveHandle]，支持按单实例精确停止且不影响同轮其他子分身；
 * - 结算后将完整脱敏 Transcript、未裁剪步骤列表与用量落入 Room `subagent_sessions` 并释放内存（空闲零内存驻留）；
 * - 续接（`resume`）优先从 Room 冷恢复；无 Android `Context` 的纯内存单测自动走有界内存回退。
 */
internal object SubagentSessionStore {
    const val RESERVED_ROOT_NAME = "lead"
    private const val MAX_MEMORY_SCOPES = 16
    private const val MAX_MEMORY_AGENTS_PER_SCOPE = 24
    private const val MAX_HISTORY_MESSAGES_PER_AGENT = 96
    private const val EPHEMERAL_TTL_MS = 24L * 60L * 60L * 1_000L
    // 限制 1~32 位小写字母开头的短横线标识符，避免与 36 位 UUID 混淆并保持终端/面板展示紧凑。
    private val SUBAGENT_NAME_REGEX = Regex("^[a-z][a-z0-9-]{0,31}$")
    private val SUBAGENT_SEQ_REGEX = Regex("^(?:agent-|sub_)(\\d+)$")

    fun isValidSubagentName(name: String): Boolean =
        name != RESERVED_ROOT_NAME && SUBAGENT_NAME_REGEX.matches(name)

    data class SessionRecord(
        val subagentId: String,
        val sessionScopeKey: String,
        val conversationId: String?,
        val readonly: Boolean,
        val forked: Boolean,
        val modelId: String = "",
        val modelDisplayName: String = "",
        val history: List<AgentModelClient.ConversationMessage> = emptyList(),
        val hasSensitiveReads: Boolean = false,
        val createdAt: Long = System.currentTimeMillis(),
    )

    class ActiveHandle(
        val parentRunId: String,
        val parentToolCallId: String,
        val sessionScopeKey: String,
        val subagentId: String,
        val controller: AgentRunController,
        val userCancelled: AtomicBoolean = AtomicBoolean(false),
    )

    sealed interface CreateOutcome {
        data class Created(val record: SessionRecord, val handle: ActiveHandle) : CreateOutcome
        data class InvalidName(val requestedName: String) : CreateOutcome
        data class DuplicateName(val requestedName: String, val currentlyRunning: Boolean) : CreateOutcome
    }

    sealed interface AcquireResumeOutcome {
        data class Ready(val record: SessionRecord, val handle: ActiveHandle) : AcquireResumeOutcome
        data object NotFound : AcquireResumeOutcome
        data object AlreadyRunning : AcquireResumeOutcome
    }

    private class MemoryBucket {
        val sequence = AtomicInteger(0)
        var initializedFromDb = false
        val records = object : LinkedHashMap<String, SessionRecord>(8, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, SessionRecord>?,
            ): Boolean = size > MAX_MEMORY_AGENTS_PER_SCOPE
        }
    }

    private val lock = Any()
    private val activeHandles = LinkedHashMap<String, ActiveHandle>()
    private val memoryBuckets = object : LinkedHashMap<String, MemoryBucket>(8, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, MemoryBucket>?,
        ): Boolean = size > MAX_MEMORY_SCOPES
    }

    fun createNew(
        context: Context?,
        sessionScopeKey: String,
        conversationId: String?,
        parentRunId: String,
        parentToolCallId: String,
        requestedName: String? = null,
        description: String,
        prompt: String,
        readonly: Boolean,
        forked: Boolean,
        initialHistory: List<AgentModelClient.ConversationMessage>,
        controller: AgentRunController,
    ): CreateOutcome {
        val trimmedName = requestedName?.trim().orEmpty()
        if (trimmedName.isNotEmpty() && !isValidSubagentName(trimmedName)) {
            return CreateOutcome.InvalidName(trimmedName)
        }
        val existingIds = if (context != null) {
            runCatching {
                runBlocking {
                    val dao = EtaDatabase.get(context).subagentSessionDao()
                    dao.pruneExpiredEphemeral(System.currentTimeMillis() - EPHEMERAL_TTL_MS)
                    dao.listSubagentIds(sessionScopeKey)
                }
            }.getOrDefault(emptyList()).toSet()
        } else {
            emptySet()
        }
        val now = System.currentTimeMillis()
        val createdPair: Pair<SessionRecord, ActiveHandle>
        synchronized(lock) {
            val bucket = memoryBuckets.getOrPut(sessionScopeKey) { MemoryBucket() }
            if (!bucket.initializedFromDb && existingIds.isNotEmpty()) {
                val maxDbSeq = existingIds.maxOfOrNull { id ->
                    SUBAGENT_SEQ_REGEX.find(id)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                } ?: 0
                if (maxDbSeq > bucket.sequence.get()) {
                    bucket.sequence.set(maxDbSeq)
                }
                bucket.initializedFromDb = true
            }

            val subagentId = if (trimmedName.isNotEmpty()) {
                val runningNow = activeHandles.containsKey(composeKey(sessionScopeKey, trimmedName))
                if (runningNow || trimmedName in existingIds || bucket.records.containsKey(trimmedName)) {
                    return CreateOutcome.DuplicateName(
                        requestedName = trimmedName,
                        currentlyRunning = runningNow,
                    )
                }
                val explicitOrdinal = SUBAGENT_SEQ_REGEX.find(trimmedName)?.groupValues?.getOrNull(1)?.toIntOrNull()
                if (explicitOrdinal != null && explicitOrdinal > bucket.sequence.get()) {
                    bucket.sequence.set(explicitOrdinal)
                }
                trimmedName
            } else {
                var candidate: String
                do {
                    candidate = "agent-${bucket.sequence.incrementAndGet()}"
                } while (
                    candidate in existingIds ||
                    bucket.records.containsKey(candidate) ||
                    activeHandles.containsKey(composeKey(sessionScopeKey, candidate))
                )
                candidate
            }

            val boundedSeed = boundHistoryWithNotice(initialHistory)
            val record = SessionRecord(
                subagentId = subagentId,
                sessionScopeKey = sessionScopeKey,
                conversationId = conversationId,
                readonly = readonly,
                forked = forked,
                history = boundedSeed,
                createdAt = now,
            )
            val handle = ActiveHandle(
                parentRunId = parentRunId,
                parentToolCallId = parentToolCallId,
                sessionScopeKey = sessionScopeKey,
                subagentId = subagentId,
                controller = controller,
            )
            activeHandles[composeKey(sessionScopeKey, subagentId)] = handle
            if (context == null) {
                bucket.records[subagentId] = record
            }
            createdPair = record to handle
        }

        if (context != null) {
            val (record, _) = createdPair
            persistToRoom(
                context = context,
                entity = SubagentSessionEntity(
                    id = SubagentSessionEntity.composeId(sessionScopeKey, record.subagentId),
                    sessionScopeKey = sessionScopeKey,
                    subagentId = record.subagentId,
                    conversationId = conversationId,
                    parentToolCallId = parentToolCallId,
                    description = description,
                    prompt = prompt,
                    readonlyMode = readonly,
                    forkedContext = forked,
                    status = SubagentActivitySnapshot.STATUS_RUNNING,
                    stopReason = "",
                    transcriptJson = AgentConversationCodec.encodeTranscriptForStorage(record.history),
                    createdAt = now,
                    updatedAt = now,
                ),
            )
        }
        return CreateOutcome.Created(createdPair.first, createdPair.second)
    }

    fun acquireForResume(
        context: Context?,
        sessionScopeKey: String,
        subagentId: String,
        parentRunId: String,
        parentToolCallId: String,
        controller: AgentRunController,
    ): AcquireResumeOutcome {
        val key = composeKey(sessionScopeKey, subagentId)
        synchronized(lock) {
            if (activeHandles.containsKey(key)) return AcquireResumeOutcome.AlreadyRunning
        }

        val dbEntity = if (context != null) {
            runCatching {
                runBlocking {
                    EtaDatabase.get(context).subagentSessionDao().findSession(sessionScopeKey, subagentId)
                }
            }.getOrNull()
        } else {
            null
        }

        synchronized(lock) {
            if (activeHandles.containsKey(key)) return AcquireResumeOutcome.AlreadyRunning
            val restoredRecord = if (dbEntity != null) {
                SessionRecord(
                    subagentId = dbEntity.subagentId,
                    sessionScopeKey = dbEntity.sessionScopeKey,
                    conversationId = dbEntity.conversationId,
                    readonly = dbEntity.readonlyMode,
                    forked = dbEntity.forkedContext,
                    modelId = dbEntity.modelId,
                    modelDisplayName = dbEntity.modelDisplayName,
                    history = boundHistoryWithNotice(AgentConversationCodec.decodeTranscript(dbEntity.transcriptJson)),
                    hasSensitiveReads = dbEntity.hasSensitiveReads,
                    createdAt = dbEntity.createdAt,
                )
            } else {
                memoryBuckets[sessionScopeKey]?.records?.get(subagentId)
            } ?: return AcquireResumeOutcome.NotFound

            val handle = ActiveHandle(
                parentRunId = parentRunId,
                parentToolCallId = parentToolCallId,
                sessionScopeKey = sessionScopeKey,
                subagentId = subagentId,
                controller = controller,
            )
            activeHandles[key] = handle
            return AcquireResumeOutcome.Ready(restoredRecord, handle)
        }
    }

    fun settle(
        context: Context?,
        record: SessionRecord,
        parentToolCallId: String,
        description: String,
        prompt: String,
        modelId: String,
        modelDisplayName: String,
        status: String,
        stopReason: String,
        updatedHistory: List<AgentModelClient.ConversationMessage>?,
        fullSteps: List<SubagentStepSnapshot>,
        outputText: String,
        errorText: String?,
        usage: SubagentUsageSnapshot?,
        totalToolSteps: Int,
        hasSensitiveReads: Boolean,
    ) {
        val boundedHistory = updatedHistory?.let(::boundHistoryWithNotice) ?: record.history
        val mergedSensitive = record.hasSensitiveReads || hasSensitiveReads
        val now = System.currentTimeMillis()

        synchronized(lock) {
            activeHandles.remove(composeKey(record.sessionScopeKey, record.subagentId))
            val bucket = memoryBuckets.getOrPut(record.sessionScopeKey) { MemoryBucket() }
            if (context == null) {
                bucket.records[record.subagentId] = record.copy(
                    modelId = modelId,
                    modelDisplayName = modelDisplayName,
                    history = boundedHistory,
                    hasSensitiveReads = mergedSensitive,
                )
            } else {
                // Room 已落盘后不在内存中保留空闲会话历史。
                bucket.records.remove(record.subagentId)
            }
        }

        if (context != null) {
            val snapshotShell = SubagentActivitySnapshot(
                subagentId = record.subagentId,
                steps = fullSteps,
                usage = usage,
            )
            persistToRoom(
                context = context,
                entity = SubagentSessionEntity(
                    id = SubagentSessionEntity.composeId(record.sessionScopeKey, record.subagentId),
                    sessionScopeKey = record.sessionScopeKey,
                    subagentId = record.subagentId,
                    conversationId = record.conversationId,
                    parentToolCallId = parentToolCallId,
                    description = description,
                    prompt = prompt,
                    readonlyMode = record.readonly,
                    forkedContext = record.forked,
                    modelId = modelId,
                    modelDisplayName = modelDisplayName,
                    status = status,
                    stopReason = stopReason,
                    transcriptJson = AgentConversationCodec.encodeTranscriptForStorage(boundedHistory),
                    stepsJson = snapshotShell.encodeSteps(),
                    outputText = outputText,
                    errorText = errorText,
                    usageJson = snapshotShell.encodeUsage(),
                    totalToolSteps = totalToolSteps,
                    hasSensitiveReads = mergedSensitive,
                    createdAt = record.createdAt,
                    updatedAt = now,
                ),
            )
        }
    }

    fun releaseActive(sessionScopeKey: String, subagentId: String) {
        synchronized(lock) {
            activeHandles.remove(composeKey(sessionScopeKey, subagentId))
        }
    }

    /**
     * 用户从检视面板单独停止某一个运行中的子分身。
     * 只取消目标子分身，不扩散到父运行或同轮并发的其他子分身。
     */
    fun cancelSubagentByUser(
        parentRunId: String,
        toolCallId: String,
        subagentId: String,
    ): Boolean {
        val target = synchronized(lock) {
            activeHandles.values.firstOrNull { handle ->
                (parentRunId.isBlank() || handle.parentRunId == parentRunId) &&
                    (
                        (toolCallId.isNotBlank() && handle.parentToolCallId == toolCallId) ||
                            (subagentId.isNotBlank() && handle.subagentId == subagentId)
                        )
            }
        } ?: return false
        target.userCancelled.set(true)
        target.controller.cancel()
        return true
    }

    fun getInMemoryForTest(sessionScopeKey: String, subagentId: String): SessionRecord? = synchronized(lock) {
        memoryBuckets[sessionScopeKey]?.records?.get(subagentId)
    }

    fun clearConversation(sessionScopeKey: String, context: Context? = null) {
        if (sessionScopeKey.isBlank()) return
        val handlesToStop = synchronized(lock) {
            memoryBuckets.remove(sessionScopeKey)
            val matched = activeHandles.values.filter { it.sessionScopeKey == sessionScopeKey }
            matched.forEach { activeHandles.remove(composeKey(it.sessionScopeKey, it.subagentId)) }
            matched
        }
        handlesToStop.forEach { handle ->
            runCatching { handle.controller.cancel() }.onFailure { err ->
                AndroidAgentLogger.warn("Subagent cancel on clear failed: type=${err.javaClass.simpleName}")
            }
        }
        if (context != null) {
            runCatching {
                runBlocking {
                    EtaDatabase.get(context).subagentSessionDao().deleteByScope(sessionScopeKey)
                }
            }.onFailure { err ->
                AndroidAgentLogger.warn("Subagent DB scope delete failed: type=${err.javaClass.simpleName}")
            }
        }
    }

    /**
     * 供 UI 检视面板异步加载本地未折叠的完整步骤列表与汇报正文。
     */
    suspend fun loadFullSnapshot(
        context: Context,
        sessionScopeKey: String,
        subagentId: String,
    ): SubagentActivitySnapshot? = withContext(Dispatchers.IO) {
        if (sessionScopeKey.isBlank() || subagentId.isBlank()) return@withContext null
        val row = runCatching {
            EtaDatabase.get(context).subagentSessionDao().findSession(sessionScopeKey, subagentId)
        }.getOrNull() ?: return@withContext null
        val steps = SubagentActivitySnapshot.decodeSteps(row.stepsJson)
        val usage = SubagentActivitySnapshot.decodeUsage(row.usageJson)
        SubagentActivitySnapshot(
            subagentId = row.subagentId,
            subagentType = SubagentActivitySnapshot.modeLabel(
                readonly = row.readonlyMode,
                forked = row.forkedContext,
            ),
            description = row.description,
            prompt = row.prompt,
            model = row.modelDisplayName.ifBlank { row.modelId },
            readonly = row.readonlyMode,
            forked = row.forkedContext,
            status = row.status,
            stopReason = row.stopReason,
            steps = steps,
            output = row.outputText,
            error = row.errorText,
            usage = usage,
            totalToolSteps = maxOf(row.totalToolSteps, steps.count { it.kind == SubagentStepSnapshot.KIND_TOOL }),
            omittedSteps = 0,
            parentToolCallId = row.parentToolCallId,
            sessionScopeKey = row.sessionScopeKey,
        )
    }

    /**
     * 主会话上下文压缩时生成的 `<subagents>` 索引块，防止压缩后父模型遗忘可续接的 `subagent_id`。
     */
    fun formatCompactionDigest(context: Context?, sessionScopeKey: String): String {
        if (sessionScopeKey.isBlank()) return ""
        val rows = if (context != null) {
            runCatching {
                runBlocking {
                    EtaDatabase.get(context).subagentSessionDao().listDigests(sessionScopeKey, limit = 12)
                }
            }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        if (rows.isEmpty()) return ""
        return buildString {
            appendLine("<subagents>")
            rows.forEach { row ->
                val mode = SubagentActivitySnapshot.modeLabel(row.readonlyMode, row.forkedContext)
                val statusText = row.status.ifBlank { SubagentActivitySnapshot.STATUS_COMPLETED }
                val title = row.description.replace(Regex("\\s+"), " ").trim().takeUtf16Safe(100)
                append("- ").append(row.subagentId)
                    .append(" (").append(mode).append(", ").append(statusText)
                    .append(", tools=").append(row.totalToolSteps).append(")")
                if (title.isNotEmpty()) {
                    append(": ").append(title)
                }
                appendLine()
            }
            append("</subagents>")
        }
    }

    /**
     * 保留最近窗口并从完整的 user 边界切齐，同时在头部插入明确的裁剪说明，避免将删头历史冒充完整上下文。
     */
    internal fun boundHistoryWithNotice(
        history: List<AgentModelClient.ConversationMessage>,
    ): List<AgentModelClient.ConversationMessage> {
        if (history.size <= MAX_HISTORY_MESSAGES_PER_AGENT) return history
        val dropTarget = history.size - MAX_HISTORY_MESSAGES_PER_AGENT
        val startIndex = (dropTarget until history.size)
            .firstOrNull { history[it].role == "user" }
            ?: dropTarget
        if (startIndex <= 0) return history
        val notice = AgentModelClient.ConversationMessage(
            role = "user",
            content = "[Eta 子智能体历史裁剪提示：更早的 $startIndex 条消息已超出保留窗口并省略，以下为最近保留的完整对话轮次。]",
        )
        return buildList(history.size - startIndex + 1) {
            add(notice)
            addAll(history.subList(startIndex, history.size))
        }
    }

    private fun persistToRoom(context: Context, entity: SubagentSessionEntity) {
        runCatching {
            runBlocking {
                EtaDatabase.get(context).subagentSessionDao().upsert(entity)
            }
        }.onFailure { err ->
            AndroidAgentLogger.warn("Subagent session persist failed: type=${err.javaClass.simpleName}")
        }
    }

    private fun composeKey(sessionScopeKey: String, subagentId: String): String =
        "$sessionScopeKey::$subagentId"
}
