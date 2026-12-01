package io.github.mangi.eta.agent.memory.openviking

import io.github.mangi.eta.agent.model.provider.providerMessageText
import android.content.Context
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.AgentRequestContext
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.model.OpenVikingSettings
import io.github.mangi.eta.data.model.openVikingHash
import io.github.mangi.eta.data.repository.AgentMemoryRepository
import io.github.mangi.eta.data.repository.OpenVikingCredentialState
import io.github.mangi.eta.data.repository.OpenVikingSecretStore
import io.github.mangi.eta.data.repository.OpenVikingSettingsRepository
import java.util.concurrent.CompletableFuture
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray

/** One per top-level real-world run. Roleplay exits before settings/key/network access. */
internal class OpenVikingRuntimeContext(
    val settings: OpenVikingSettings,
    private val scope: String,
    controller: AgentRunController,
    private val skipRecallMessageId: String?,
    private val db: EtaDatabase,
    private val cache: OpenVikingContextCache,
    private val credential: String,
    private val stillEnabled: suspend () -> Boolean,
    private val scheduleSync: () -> Unit,
    private val client: (Long, OpenVikingCancellation) -> OpenVikingHttpClient,
) : AgentRequestContext, AutoCloseable {
    private val connection = checkNotNull(settings.connectionId())
    private val cancellation = OpenVikingCancellationSource()
    private val binding = controller.register(cancellation::cancel)
    private val syncRegistration = OpenVikingSyncScheduler.register(cancellation)
    private val reads = OpenVikingReads(cancellation)
    private val resolved = mutableMapOf<Pair<Int, String>, String>()
    private val recalls = mutableMapOf<String, OpenVikingRecallService.Result>()
    private val userInputs = mutableMapOf<String, String>()
    private var toolNames = emptySet<String>()
    private var initialId: String? = null
    private var initial: PendingTurn? = null
    @Volatile private var closed = false
    var hasInjected: Boolean = false
        private set

    private data class PendingTurn(
        val epoch: Int,
        val id: String,
        val deadline: Long,
        val opening: String?,
        val pendingOpening: OpenVikingOpening.Pending?,
        val recall: CompletableFuture<OpenVikingRecallService.Result>?,
    )

    /** Starts both first-turn lookups before any wait for the optional system prompt. */
    fun startPrewarm(history: List<AgentModelClient.ConversationMessage>, id: String?, text: String,
        tools: Set<String>,
        injectPersona: Boolean = true,
    ): OpenVikingOpening.SystemPrompt = guarded("prewarm", OpenVikingOpening.SystemPrompt()) {
        toolNames = tools
        initialId = id
        runBlocking {
            if (closed || !stillEnabled()) return@runBlocking OpenVikingOpening.SystemPrompt()
            history.lastOrNull { it.contextSummary && it.compactionEpochId.isNotBlank() }
                ?.let { advance(it.compactionEpochId) }
            val epoch = cache.epoch(connection, scope)
            val deadline = openVikingDeadline(settings.foregroundDeadlineMs)
            initial = id?.takeUnless { it == skipRecallMessageId }?.let { startTurn(epoch, it, text, deadline) }
            if (injectPersona && settings.soulPromptEnabled) systemPrompt(epoch, deadline) else OpenVikingOpening.SystemPrompt()
        }
    }

    private suspend fun systemPrompt(epoch: Int, deadline: Long): OpenVikingOpening.SystemPrompt {
        val files = OpenVikingOpening.PromptFile.entries
        val pinned = files.associateWith { cache.pinnedPromptFile(connection, scope, epoch, it) }
        val cached = files.filter { pinned[it] == null }.associateWith { cache.cachedPromptFile(connection, it) }
        val pending = cached.filterValues { it == null }.keys.associateWith { file ->
            reads.submit(deadline) { timeout, source ->
                try {
                    OpenVikingOpening.promptBody(file, client(timeout, source).read(file.uri, "full"), credential)
                } catch (failure: OpenVikingApiException) {
                    if (failure.httpStatus == 404) "" else throw failure
                }
            }
        }
        suspend fun resolve(file: OpenVikingOpening.PromptFile): String =
            pinned[file] ?: cached[file] ?: pending[file]?.let { read ->
                await(read, deadline, file.kind)?.also { cache.putValue(connection, file.kind, file.cacheKey, it, TTL) }
            }.orEmpty()
        val prompt = OpenVikingOpening.SystemPrompt(
            soul = resolve(OpenVikingOpening.PromptFile.SOUL),
            identity = resolve(OpenVikingOpening.PromptFile.IDENTITY),
        )
        if (prompt.soul.isNotBlank() || prompt.identity.isNotBlank()) hasInjected = true
        return if (pinned.values.all { it != null }) prompt else cache.pinSystemPrompt(connection, scope, epoch, prompt)
    }

    fun systemPromptAfterCompaction(): OpenVikingOpening.SystemPrompt? = guarded("persona", null) {
        if (!settings.soulPromptEnabled) return@guarded null
        runBlocking {
            if (closed || !stillEnabled()) return@runBlocking null
            systemPrompt(cache.epoch(connection, scope), openVikingDeadline(settings.foregroundDeadlineMs))
        }
    }

    override fun userInput(messageId: String, text: String, source: String) {
        userInputs[messageId] = text
    }

    override fun prepare(messages: JSONArray) {
        guarded("context", Unit) {
            runBlocking {
                val all = (0 until messages.length()).map(messages::getJSONObject)
                val users = all.filter {
                    io.github.mangi.eta.agent.model.AgentConversationCodec.isHumanUser(it) && !it.optBoolean("_eta_context_summary")
                }
                if (closed || !stillEnabled()) {
                    users.forEach { OpenVikingContextProjection.attach(it, "") }
                    return@runBlocking
                }
                all.lastOrNull { it.optBoolean("_eta_context_summary") && it.optString("_eta_compaction_epoch_id").isNotBlank() }
                    ?.let { advance(it.getString("_eta_compaction_epoch_id")) }
                val epoch = cache.epoch(connection, scope)
                val latest = users.lastOrNull()?.takeUnless {
                    it.optBoolean("_eta_openviking_skip_recall") || it.optString("_eta_message_id") == skipRecallMessageId
                }
                for (user in users) {
                    val id = user.optString("_eta_message_id")
                    val key = epoch to id
                    val block = if (id.isBlank()) "" else resolved[key]
                        ?: cache.frozen(connection, scope, id, epoch)
                        ?: if (user === latest && initialId != null) freezeTurn(epoch, id, userInputs[id] ?: providerMessageText(user.opt("content"))) else ""
                    if (block.isNotBlank() || user === latest) resolved[key] = block
                    if (block.isNotBlank()) hasInjected = true
                    OpenVikingContextProjection.attach(user, block)
                }
            }
        }
    }

    private val includeSkills get() = "ov_read" in toolNames || "ov_search" in toolNames
    private val openingKey get() = "${settings.actorPeer}:${settings.profileMaxTokens}:$includeSkills:${"ov_list" in toolNames}:${"ov_read" in toolNames}:${"ov_search" in toolNames}"

    private suspend fun startTurn(epoch: Int, id: String, text: String, deadline: Long): PendingTurn? {
        if (cache.frozen(connection, scope, id, epoch) != null) return null
        val window = cache.window(connection, scope, epoch)
        val query = OpenVikingRecallService.queryForRecall(text, credential)
        val budget = minOf(settings.recallMaxTokens, OpenVikingRecallService.WINDOW_MAX_TOKENS - window.spent)
        val overhead = estimateOpenVikingTokens(OpenVikingRecallService.provenance("ov_read" in toolNames) + "\n") + 4
        val pendingRecall = if (id !in recalls && settings.autoRecall && query.isNotEmpty() && budget - overhead >= 64) {
            val remote = db.openVikingDao().scopedSession(connection, openVikingHash(scope), epoch)
                ?.takeIf { it.remoteCreated }?.remoteSessionId
            val request = OpenVikingRecallService.request(settings, query, remote).copy(
                maxTokens = budget - overhead, excludeUris = window.exclusions(),
            )
            reads.submit(deadline) { timeout, source ->
                OpenVikingRecallService.format(client(timeout, source).contextSearch(request), credential, "ov_read" in toolNames, budget)
            }
        } else null

        val shouldOpen = !window.opened && settings.profileInjection && settings.profileMaxTokens > 0
        val opening = if (shouldOpen) cache.value(connection, "opening", openingKey) else null
        val pendingOpening = if (shouldOpen && opening == null) {
            OpenVikingOpening.start(reads, deadline, settings.actorPeer, includeSkills, credential, client)
        } else null
        return PendingTurn(epoch, id, deadline, opening, pendingOpening, pendingRecall)
    }

    private suspend fun freezeTurn(epoch: Int, id: String, query: String): String {
        val lock = turnLocks[Math.floorMod((connection + scope + epoch).hashCode(), turnLocks.size)]
        return lock.withLock {
            cache.frozen(connection, scope, id, epoch)?.let { return@withLock it }
            val pending = initial?.takeIf { it.id == id && it.epoch == epoch }
                ?: startTurn(epoch, id, query, openVikingDeadline(settings.foregroundDeadlineMs))
                ?: return@withLock cache.frozen(connection, scope, id, epoch).orEmpty()
            if (initial === pending) initial = null
            val listHint = when {
                "ov_list" in toolNames && "ov_read" in toolNames -> "use ov_list or ov_read"
                "ov_list" in toolNames -> "use ov_list"
                "ov_read" in toolNames -> "use ov_read"
                else -> "more entries omitted"
            }
            val skillTool = if ("ov_read" in toolNames) "ov_read" else if ("ov_search" in toolNames) "ov_search" else ""
            val result = pending.pendingOpening?.collect(settings.profileMaxTokens, listHint, skillTool)
            if (result?.cacheable == true && !closed && stillEnabled()) {
                cache.putValue(connection, "opening", openingKey, result.text, TTL)
            }
            val window = cache.window(connection, scope, epoch)
            val opening = listOf(
                if (window.opened) "" else historyHint(epoch),
                pending.opening ?: result?.text.orEmpty(),
            ).filter(String::isNotBlank).joinToString("\n\n")
            val recall = recalls.getOrPut(id) {
                pending.recall?.let { await(it, pending.deadline, "recall") } ?: OpenVikingRecallService.Result()
            }
            if (closed || !stillEnabled()) return@withLock ""
            // An earlier run might have finished this window while this run was prewarming.
            val budget = OpenVikingRecallService.WINDOW_MAX_TOKENS - window.spent
            val accepted = recall.takeIf { estimateOpenVikingTokens(it.text) <= budget }
                ?: OpenVikingRecallService.Result()
            cache.freezeTurn(connection, scope, id, epoch, opening, accepted.text, accepted.uris,
                openingComplete = pending.opening != null || result?.cacheable == true)
        }
    }

    private suspend fun historyHint(epoch: Int): String {
        if (epoch == 0 || !settings.autoCapture || !toolNames.containsAll(listOf("ov_grep", "ov_read"))) return ""
        val sessions = db.openVikingDao().sessions(connection).filter {
            it.localScopeKey == openVikingHash(scope) && it.contextEpoch < epoch && it.remoteCreated && it.ackedSeq > 0
        }.sortedByDescending { it.contextEpoch }.take(5)
        if (sessions.isEmpty()) return ""
        return buildString {
            appendLine("Earlier turns in this conversation are available in these OpenViking sessions:")
            sessions.forEach { appendLine("- viking://~/sessions/${it.remoteSessionId}/") }
            append("Use ov_grep to find lines in messages.jsonl and history/archive_NNN/messages.jsonl. Use ov_read with offset and limit for nearby lines.")
        }
    }

    private suspend fun advance(compactionId: String) {
        val before = cache.epoch(connection, scope)
        if (cache.advance(connection, scope, compactionId) != before) scheduleSync()
    }

    fun compacted(compactionId: String) = guarded("epoch", Unit) { runBlocking { advance(compactionId) } }

    override fun close() {
        closed = true
        cancellation.cancel()
        binding.close()
        syncRegistration.close()
    }

    companion object {
        private const val TTL = 10 * 60_000L
        private val turnLocks = Array(64) { Mutex() }

        fun create(context: Context, scope: String, controller: AgentRunController, roleplay: Boolean, memoryEnabled: Boolean,
            skipRecallMessageId: String? = null,
        ): OpenVikingRuntimeContext? {
            if (roleplay || !memoryEnabled) return null
            return guarded("setup", null) { runBlocking {
                val settings = OpenVikingSettingsRepository.settings()
                if (!settings.enabled) return@runBlocking null
                settings.validate()
                val app = context.applicationContext
                val secrets = OpenVikingSecretStore(app)
                val credential = (secrets.credential(settings.secretRevision) as? OpenVikingCredentialState.Available)?.apiKey
                    ?: return@runBlocking null
                val db = EtaDatabase.get(app)
                OpenVikingRuntimeContext(settings, scope, controller, skipRecallMessageId, db, OpenVikingContextCache(db, secrets), credential,
                    stillEnabled = {
                        !controller.isCancelled && AgentMemoryRepository.isEnabled() && OpenVikingSettingsRepository.settings().let {
                            it.enabled && it.connectionId() == settings.connectionId()
                        }
                    },
                    scheduleSync = { OpenVikingSyncScheduler.request(app) },
                    client = { timeout, source -> OpenVikingHttpClient(settings.baseUrl, credential, settings.actorPeer, timeout, source, maxResponseBytes = 2 * 1024 * 1024) },
                )
            } }
        }

        private fun <T> await(future: CompletableFuture<T>, deadline: Long, operation: String): T? =
            guarded(operation, null) {
                try { OpenVikingReads.await(future, deadline) } finally { future.cancel(false) }
            }

        private inline fun <T> guarded(operation: String, fallback: T, work: () -> T): T = try {
            work()
        } catch (failure: Exception) {
            if (failure is InterruptedException) Thread.currentThread().interrupt()
            AndroidAgentLogger.warnThrottled("openviking_$operation") {
                "OpenViking $operation unavailable: type=${failure.safeLogType()}"
            }
            fallback
        }
    }
}
