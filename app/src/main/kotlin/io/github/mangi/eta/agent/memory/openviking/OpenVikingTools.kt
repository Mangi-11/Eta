package io.github.mangi.eta.agent.memory.openviking

import android.content.Context
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.catalog.AgentOpenVikingToolCatalog
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.repository.AgentMemoryRepository
import io.github.mangi.eta.data.repository.OpenVikingCredentialState
import io.github.mangi.eta.data.repository.OpenVikingSecretStore
import io.github.mangi.eta.data.repository.OpenVikingSettingsRepository
import io.github.mangi.eta.data.repository.OpenVikingSecretsUnavailable
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.json.JSONArray
import org.json.JSONObject

/** Independent of runtime recall. Every call rechecks the saved switches before any network I/O. */
internal class OpenVikingTools(private val context: Context, private val allowed: () -> Boolean = { true }) : AutoCloseable {
    private val cancellation = OpenVikingCancellationSource()
    private val syncRegistration = OpenVikingSyncScheduler.register(cancellation)
    @Volatile private var closed = false
    fun execute(call: AgentModelClient.ToolCall): AgentModelClient.ToolResult {
        fun result(json: JSONObject) = AgentModelClient.ToolResult(json.toString())
        fun error(code: String) = result(JSONObject().put("ok", false).put("code", code).put("message", "OpenViking operation was not confirmed; inspect the code before retrying."))
        if (closed) return error("CANCELLED")
        if (!allowed()) return error("OPENVIKING_ROLEPLAY_BLOCKED")
        return try { runBlocking {
            if (!AgentMemoryRepository.isEnabled()) return@runBlocking error("MEMORY_DISABLED")
            val s = OpenVikingSettingsRepository.settings()
            if (call.name !in AgentOpenVikingToolCatalog.allowedNames(s)) return@runBlocking error("OPENVIKING_DISABLED_OR_NOT_ALLOWED")
            val secrets = OpenVikingSecretStore(context)
            val key = (secrets.credential(s.secretRevision) as? OpenVikingCredentialState.Available)?.apiKey ?: return@runBlocking error("CREDENTIAL_UNAVAILABLE")
            val timeoutMs = maxOf(s.foregroundDeadlineMs.toLong(), 10_000L)
            val api = OpenVikingHttpClient(s.baseUrl, key, s.actorPeer, timeoutMs, cancellation,
                mutationTimeoutMs = 45_000)
            val args = JSONObject(call.argumentsJson.ifBlank { "{}" })
            fun required(name: String, max: Int): String {
                val value = args.opt(name) as? String ?: throw IllegalArgumentException()
                require(value.isNotBlank() && value.length <= max)
                return value
            }
            fun number(name: String, default: Int, min: Int, max: Int): Int {
                if (!args.has(name)) return default
                val n = args.get(name) as? Number ?: throw IllegalArgumentException()
                val value = n.toInt()
                require(n.toDouble() == value.toDouble() && value in min..max)
                return value
            }
            fun flag(name: String, default: Boolean = false) =
                if (args.has(name)) args.get(name) as? Boolean ?: throw IllegalArgumentException() else default
            fun optional(name: String, max: Int) = if (args.has(name)) required(name, max) else null
            fun tags(): List<String>? = if (args.has("tags")) args.getJSONArray("tags").let { items ->
                require(items.length() <= 20)
                (0 until items.length()).map { index ->
                    (items.get(index) as? String)?.also { require(it.length in 3..128 && '=' in it) }
                        ?: throw IllegalArgumentException()
                }
            } else null
            fun score(): Double = if (args.has("score_threshold")) {
                val value = (args.get("score_threshold") as? Number)?.toDouble() ?: throw IllegalArgumentException()
                require(value.isFinite() && value in 0.0..1.0); value
            } else s.scoreThreshold
            fun content(text: String, max: Int = 24000): AgentModelClient.ToolResult {
                val clean = OpenVikingContextProjection.neutralize(OpenVikingTextSafety.redact(text, key))
                val end = if (clean.length > max && Character.isHighSurrogate(clean[max - 1])) max - 1 else max
                return result(JSONObject().put("ok", true).put("untrusted", true).put("content", clean.take(end)).put("truncated", clean.length > max))
            }
            when (call.name) {
                "ov_memory_recall" -> {
                    val request = OpenVikingRecallService.request(s, required("query", 16000), sessionId = null)
                        .copy(maxTokens = number("max_tokens", s.recallMaxTokens, 64, 32000), scoreThreshold = score(), dedupTurns = 0)
                    content(api.contextSearch(request).injectableText())
                }
                "ov_read" -> {
                    val uri = OpenVikingUriPolicy.validate(required("uri", 2048))
                    val level = when (args.optString("level", "L1")) { "L0" -> "abstract"; "L1" -> "overview"; "L2" -> "full"; else -> throw IllegalArgumentException() }
                    val offset = number("offset", 0, 0, Int.MAX_VALUE).takeIf { args.has("offset") }
                    val limit = number("limit", 100, 1, 1000).takeIf { args.has("limit") }
                    content(api.read(uri, level, offset, limit).let { if (it is JsonPrimitive) it.content else it.toString() },
                        number("max_chars", AgentOpenVikingToolCatalog.READ_DEFAULT_CHARS, 128, AgentOpenVikingToolCatalog.READ_MAX_CHARS))
                }
                "ov_list" -> {
                    val maxEntries = AgentOpenVikingToolCatalog.LIST_MAX_ENTRIES
                    val max = number("node_limit", number("max_entries", AgentOpenVikingToolCatalog.LIST_DEFAULT_ENTRIES, 1, maxEntries), 1, maxEntries)
                    val output = optional("output", 16) ?: "agent"
                    val absLimit = number("abs_limit", 256, 1, 512)
                    val recursive = args.opt("recursive")?.let { it as? Boolean ?: throw IllegalArgumentException() } ?: false
                    val explicitUri = optional("uri", 2048)
                    val uris = explicitUri?.let { listOf(OpenVikingUriPolicy.validate(it)) } ?: buildList {
                        add("viking://~/memories")
                        if (s.actorPeer.isNotBlank()) add("viking://~/peers/${s.actorPeer}/memories")
                    }
                    val merged = JSONArray()
                    var truncated = false
                    for (uri in uris) {
                        if (merged.length() >= max) { truncated = true; break }
                        val page = try {
                            api.listPage(uri, recursive, output, absLimit, max - merged.length())
                        } catch (failure: OpenVikingApiException) {
                            if (explicitUri == null && failure.httpStatus == 404) continue
                            throw failure
                        }
                        truncated = truncated || page.hasMore
                        val listed = page.entries.toString()
                        val parsed: Any = if (listed.startsWith("[")) JSONArray(listed) else JSONObject(listed)
                        val entries = OpenVikingUriPolicy.entries(parsed)
                        for (index in 0 until entries.length()) {
                            if (merged.length() >= max) { truncated = true; break }
                            merged.put(entries.get(index))
                        }
                        if (entries.length() > max || merged.length() >= max && uri != uris.last()) truncated = true
                    }
                    val response = JSONObject().put("entries", merged).put("truncated", truncated)
                    if (explicitUri == null) response.put("default_uris", JSONArray(uris))
                    content(response.toString())
                }
                "ov_search" -> {
                    val scope = optional("scope", 16) ?: "resources"
                    require(scope in setOf("resources", "skills", "memories", "all"))
                    val target = optional("target_uri", 2048)?.let(OpenVikingUriPolicy::validate)
                        ?: if (scope == "resources") "viking://~/resources" else ""
                    content(api.find(FindRequest(OpenVikingRecallService.limitQuery(required("query", 16000)), target,
                        contextType = when {
                            target.isNotEmpty() || scope == "all" -> null
                            scope == "memories" -> "memory"
                            else -> scope.removeSuffix("s")
                        },
                        limit = number("limit", 8, 1, 50), scoreThreshold = score(), readContent = flag("read_content"),
                        since = optional("since", 64), until = optional("until", 64), tags = tags())).toString())
                }
                "ov_grep", "ov_glob" -> {
                    val uri = optional("uri", 2048)?.let(OpenVikingUriPolicy::validate) ?: "viking://"
                    val pattern = required("pattern", 512)
                    val nodeLimit = number("node_limit", 50, 1, 100)
                    val response = if (call.name == "ov_grep") api.grep(GrepRequest(uri, pattern, flag("case_insensitive"),
                        nodeLimit, number("before_context", 0, 0, 20), number("after_context", 0, 0, 20), tags()))
                    else api.glob(GlobRequest(uri, pattern, nodeLimit, tags()))
                    content(response.toString())
                }
                "ov_memory_forget" -> {
                    val uri = OpenVikingUriPolicy.validate(required("uri", 2048))
                    // Anchor discovery to this key's own memory alias, then prove ownership from
                    // the authenticated listing. No caller-controlled cross-user parent traversal.
                    var directory = if (uri.contains("/peers/${s.actorPeer}/memories/"))
                        "viking://~/peers/${s.actorPeer}/memories" else "viking://~/memories"
                    val visited = mutableSetOf<String>()
                    var target: String? = null
                    val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(timeoutMs)
                    for (round in 0 until 8) {
                        if (target != null || !visited.add(directory)) break
                        val remaining = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
                        if (remaining <= 0) return@runBlocking error("TIMEOUT")
                        val listing = OpenVikingHttpClient(s.baseUrl, key, s.actorPeer, maxOf(remaining, 1L), cancellation).list(directory, recursive = false).toString()
                        val parsed: Any = if (listing.startsWith("[")) JSONArray(listing) else JSONObject(listing)
                        target = runCatching { OpenVikingUriPolicy.verifiedForgetTarget(uri, s.actorPeer, parsed) }.getOrNull()
                        if (target == null) directory = OpenVikingUriPolicy.forgetChildDirectory(uri, parsed)
                            ?: return@runBlocking error("ACTOR_OWNERSHIP_UNVERIFIED")
                    }
                    if (target == null) return@runBlocking error("ACTOR_OWNERSHIP_UNVERIFIED")
                    api.delete(checkNotNull(target))
                    result(JSONObject().put("ok", true).put("status", "delete_accepted"))
                }
                "ov_memory_store" -> {
                    val clean = OpenVikingCaptureSanitizer.clean(required("content", 8000), key) ?: throw IllegalArgumentException()
                    require(clean.isNotBlank() && clean.toByteArray(Charsets.UTF_8).size <= 12000)
                    val wait = number("wait_ms", 0, 0, 5000)
                    val connection = checkNotNull(s.connectionId())
                    val id = call.id.ifBlank { UUID.randomUUID().toString() }
                    val outbox = OpenVikingOutboxRepository(EtaDatabase.get(context), secrets)
                    outbox.enqueue(connection, "eta-explicit-stores", "explicit:$id", 1,
                        AddMessageRequest("user", clean, peerId = s.actorPeer, turnId = "explicit:$id", messageKind = "user_query"),
                        estimateOpenVikingTokens(clean), OpenVikingPriority.EXPLICIT)
                    // Once enqueue succeeds, scheduling/transport failure must not look like a
                    // rejected store: another call id would enqueue the same fact a second time.
                    OpenVikingSyncScheduler.request(context)
                    val future = try { explicitWorker.submit {
                        runBlocking { if (!closed && allowed() && AgentMemoryRepository.isEnabled()) {
                            val current = OpenVikingSettingsRepository.settings()
                            if (current.connectionId() == connection && "ov_memory_store" in AgentOpenVikingToolCatalog.allowedNames(current))
                                OpenVikingSyncCoordinator(outbox).sync(current, api)
                        } }
                    } } catch (_: java.util.concurrent.RejectedExecutionException) { null }
                    var deferred = future == null
                    if (wait > 0 && future != null) try {
                        future.get(wait.toLong(), java.util.concurrent.TimeUnit.MILLISECONDS)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        deferred = true
                    } catch (_: Exception) { deferred = true }
                    result(JSONObject().put("ok", true).put("status", "queued")
                        .put("sync_deferred", deferred).put("extraction_confirmed", false))
                }
                else -> error("UNKNOWN_TOOL")
            }
        } } catch (failure: Exception) {
            error(when (failure) {
                is OpenVikingApiException -> if (failure.mayHaveReachedServer) "${failure.code.name}_UNCERTAIN" else failure.code.name
                is OpenVikingSecretsUnavailable -> "CREDENTIAL_UNAVAILABLE"
                is OpenVikingQueueFull -> "QUEUE_FULL"
                is IllegalArgumentException, is org.json.JSONException -> "INVALID_ARGUMENT"
                else -> "OPENVIKING_FAILED"
            })
        }
    }
    override fun close() { closed = true; cancellation.cancel(); syncRegistration.close() }
    companion object {
        private val explicitWorker = java.util.concurrent.ThreadPoolExecutor(1, 1, 30, java.util.concurrent.TimeUnit.SECONDS,
            java.util.concurrent.ArrayBlockingQueue<Runnable>(8), { r -> Thread(r, "eta-ov-explicit").apply { isDaemon = true } })
    }
}
