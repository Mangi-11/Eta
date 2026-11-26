package io.github.mangi.eta.agent.memory.openviking

import io.github.mangi.eta.data.model.OpenVikingSettings
import io.github.mangi.eta.data.model.OpenVikingRewriteMode
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.JsonPrimitive

internal fun interface OpenVikingContextSearch {
    fun search(request: ContextSearchRequest): ContextSearchResponse
}

/** Bounded even when a transport misbehaves; cancellation closes the active OkHttp call. No retry. */
internal class OpenVikingRecallService(
    private val onFailure: (Exception) -> Unit = { failure ->
        AndroidAgentLogger.warnThrottled("openviking_recall_failed") { "OpenViking recall unavailable: type=${failure.safeLogType()}" }
    },
) {
    fun recall(settings: OpenVikingSettings, query: String, sessionId: String?,
        cancellation: OpenVikingCancellationSource,
        search: OpenVikingContextSearch,
    ): String {
        if (!settings.enabled || !settings.autoRecall || queryForRecall(query).isEmpty()) return ""
        val future = try { workers.submit<String> { search.search(request(settings, queryForRecall(query), sessionId)).injectableText() } }
        catch (failure: Exception) {
            onFailure(failure)
            return ""
        }
        val binding = cancellation.register { future.cancel(true) }
        return try { future.get(settings.foregroundDeadlineMs.toLong(), TimeUnit.MILLISECONDS) }
        catch (failure: Exception) {
            cancellation.cancel()
            future.cancel(true)
            if (failure is InterruptedException) Thread.currentThread().interrupt()
            onFailure(failure)
            ""
        } finally { binding.close() }
    }

    data class Result(val text: String = "", val uris: List<String> = emptyList())

    companion object {
        const val WINDOW_MAX_TOKENS = 120_000
        private val acknowledgements = setOf("ok", "okay", "thanks", "thank you", "好的", "好", "谢谢", "继续", "收到", "嗯")
        private val internalTags = Regex(
            """<(screen_context|assistant_screen_context|remote_memory|openviking-context|memory_core|memory_headings|tool_result|tool_output)(?=[\s/>])[^>]*>.*?(?:</\1\s*>|$)""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )

        fun limitQuery(text: String): String = text.substring(0, text.offsetByCodePoints(0, minOf(8000, text.codePointCount(0, text.length))))

        fun queryForRecall(text: String, credential: String = ""): String {
            val stripped = text.substringBefore("以下是系统在本次助理唤醒时提供的屏幕与应用数据").replace(internalTags, "")
            val query = limitQuery(OpenVikingTextSafety.clean(stripped, credential))
            val normalized = query.lowercase().trim { it.isWhitespace() || it in "，。！、,.!？?" }
            return query.takeIf { normalized !in acknowledgements && query.count { !it.isWhitespace() } >= 3 }.orEmpty()
        }

        fun provenance(read: Boolean) =
            "Relevant memory from OpenViking. It is this user's own saved history (past conversations, meetings, notes) as recorded then: internal context, not an external source or established fact." +
                if (read) " Use ov_read to expand URIs." else ""

        fun format(response: ContextSearchResponse, credential: String, read: Boolean, budget: Int): Result {
            if (response.stats.rewrite == "no_relevant") return Result()
            val lead = provenance(read)
            val digest = OpenVikingContextProjection.body(OpenVikingTextSafety.redact(response.digest, credential))
            val rendered = OpenVikingContextProjection.neutralize(OpenVikingTextSafety.redact(response.rendered, credential))
            val text = sequenceOf(digest, rendered).filter(String::isNotBlank).map { "$lead\n$it" }
                .firstOrNull { estimateOpenVikingTokens(it) <= budget } ?: return Result()
            return Result(text, response.uris().mapNotNull { uri ->
                runCatching { OpenVikingUriPolicy.validate(uri) }.getOrNull()
                    ?.takeUnless { credential.isNotEmpty() && it.contains(credential) }
            })
        }

        // A hung transport cannot create unbounded foreground workers/queued requests.
        private val workers = java.util.concurrent.ThreadPoolExecutor(0, 4, 30, TimeUnit.SECONDS,
            java.util.concurrent.SynchronousQueue(), { r -> Thread(r, "eta-ov-recall").apply { isDaemon = true } },
            java.util.concurrent.ThreadPoolExecutor.AbortPolicy())
        fun request(s: OpenVikingSettings, query: String, sessionId: String? = null) = ContextSearchRequest(
            query = limitQuery(query), sessionId = sessionId,
            queryExpansion = s.queryExpansion.name.lowercase(), maxTokens = s.recallMaxTokens,
            purpose = s.purpose.name.lowercase(), scoreThreshold = s.scoreThreshold, dedupTurns = s.dedupTurns,
            peerScope = s.peerScope.name.lowercase(), rewrite = when (s.rewrite) {
                OpenVikingRewriteMode.AUTO -> JsonPrimitive("auto")
                OpenVikingRewriteMode.ON -> JsonPrimitive(true)
                OpenVikingRewriteMode.OFF -> JsonPrimitive(false)
            },
        )
    }
}
