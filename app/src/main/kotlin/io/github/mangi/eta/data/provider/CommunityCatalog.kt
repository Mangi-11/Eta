package io.github.mangi.eta.data.provider

import io.github.mangi.eta.data.model.ApiProtocol
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

internal enum class CommunityCatalogSource {
    SNAPSHOT,
    CACHE,
    ONLINE,
}

internal data class CommunityCatalog(
    val providers: List<CommunityCatalogProvider>,
    val source: CommunityCatalogSource,
    val fetchedAt: Long? = null,
)

internal data class CommunityCatalogProvider(
    val id: String,
    val name: String,
    val baseUrl: String,
    val models: List<CommunityCatalogModel>,
    val protocol: ApiProtocol = ApiProtocol.OPENAI_CHAT_COMPLETIONS,
)

internal data class CommunityCatalogModel(
    val modelId: String,
    val displayName: String,
    val contextWindow: Int,
    val inputModalities: List<String>,
    val releaseDate: String?,
    val reasoning: Boolean,
    val structuredOutput: Boolean?,
    val supportsTemperature: Boolean?,
    val protocolOverride: ApiProtocol? = null,
    val baseUrlOverride: String? = null,
)

/** 社区目录仅负责候选项；Eta 的请求协议与认证地址由本地过滤规则决定。 */
internal object CommunityCatalogParser {
    private val supportedNpms = mapOf(
        "@ai-sdk/openai" to ApiProtocol.OPENAI_RESPONSES,
        "@ai-sdk/anthropic" to ApiProtocol.ANTHROPIC_MESSAGES,
        "@ai-sdk/openai-compatible" to ApiProtocol.OPENAI_CHAT_COMPLETIONS,
    )
    private val providerIdPattern = Regex("[a-z0-9][a-z0-9_-]{0,79}")
    private val releaseDatePattern = Regex("\\d{4}-\\d{2}(-\\d{2})?")
    private val knownChatEndpoints = mapOf(
        "xai" to "https://api.x.ai/v1",
        "mistral" to "https://api.mistral.ai/v1",
    )

    fun parse(raw: String, source: CommunityCatalogSource, fetchedAt: Long? = null): CommunityCatalog {
        val root = JSONObject(raw)
        val providers = buildList {
            val ids = root.keys()
            while (ids.hasNext()) {
                val id = ids.next()
                val item = root.optJSONObject(id) ?: continue
                parseProvider(id, item)?.let(::add)
            }
        }.sortedWith(compareBy(CommunityCatalogProvider::name, CommunityCatalogProvider::id))
        require(providers.isNotEmpty()) { "目录中没有可导入的对话提供商" }
        return CommunityCatalog(providers, source, fetchedAt)
    }

    private fun parseProvider(id: String, source: JSONObject): CommunityCatalogProvider? {
        if (!providerIdPattern.matches(id)) return null
        val pinnedEndpoint = knownChatEndpoints[id]
        val protocol = if (pinnedEndpoint != null) {
            ApiProtocol.OPENAI_CHAT_COMPLETIONS
        } else {
            supportedNpms[source.optString("npm").trim()] ?: return null
        }
        val rawBaseUrl = pinnedEndpoint ?: source.optString("api")
        val baseUrl = rawBaseUrl.safeChatBaseUrl() ?: return null
        val providerHost = baseUrl.toHttpUrlOrNull()?.host ?: return null
        val models = source.optJSONObject("models") ?: return null
        val candidates = buildList {
            val ids = models.keys()
            while (ids.hasNext()) {
                val modelId = ids.next()
                val model = models.optJSONObject(modelId) ?: continue
                parseModel(
                    modelId = modelId,
                    source = model,
                    providerProtocol = protocol,
                    providerHost = providerHost,
                    providerBaseUrl = baseUrl,
                    allowModelBaseUrlOverride = pinnedEndpoint == null,
                )?.let(::add)
            }
        }.sortedWith(
            compareByDescending<CommunityCatalogModel> { it.releaseDate.orEmpty() }
                .thenBy(CommunityCatalogModel::displayName)
        )
        if (candidates.isEmpty()) return null
        return CommunityCatalogProvider(
            id = id,
            name = source.optString("name").trim().takeIf(String::isNotBlank)?.take(120) ?: id,
            baseUrl = baseUrl,
            models = candidates,
            protocol = protocol,
        )
    }

    private fun parseModel(
        modelId: String,
        source: JSONObject,
        providerProtocol: ApiProtocol,
        providerHost: String,
        providerBaseUrl: String,
        allowModelBaseUrlOverride: Boolean,
    ): CommunityCatalogModel? {
        if (modelId.isBlank() || modelId.length > 200 || modelId.any(Char::isISOControl)) return null
        var protocolOverride: ApiProtocol? = null
        var baseUrlOverride: String? = null
        if (source.has("provider")) {
            val override = source.optJSONObject("provider") ?: return null
            val rawNpm = override.optString("npm").trim()
            val resolvedProtocol = if (rawNpm.isEmpty()) {
                providerProtocol
            } else {
                supportedNpms[rawNpm] ?: return null
            }
            val rawApi = override.optString("api").trim()
            if (rawApi.isNotEmpty()) {
                if (!allowModelBaseUrlOverride) return null
                val safeApi = rawApi.safeChatBaseUrl() ?: return null
                // 仅允许同主机子路径覆写，防止社区目录里的单模型条目把 API Key 导向其他域名。
                val overrideHost = safeApi.toHttpUrlOrNull()?.host ?: return null
                if (!overrideHost.equals(providerHost, ignoreCase = true)) return null
                baseUrlOverride = safeApi.takeUnless { it == providerBaseUrl }
            }
            protocolOverride = resolvedProtocol.takeUnless { it == providerProtocol }
        }
        if (source.optString("status").lowercase() in setOf("alpha", "deprecated", "retired", "removed")) {
            return null
        }
        if (!source.optBoolean("tool_call")) return null
        val modalities = source.optJSONObject("modalities") ?: return null
        val input = modalities.optJSONArray("input")?.strings().orEmpty()
        val output = modalities.optJSONArray("output")?.strings().orEmpty()
        if ("text" !in input || output != listOf("text")) return null
        val context = source.optJSONObject("limit")?.optLong("context") ?: return null
        if (context !in 1..Int.MAX_VALUE.toLong()) return null
        return CommunityCatalogModel(
            modelId = modelId,
            displayName = source.optString("name").trim().takeIf(String::isNotBlank)?.take(120) ?: modelId,
            contextWindow = context.toInt(),
            inputModalities = input,
            releaseDate = source.optString("release_date").takeIf(releaseDatePattern::matches),
            reasoning = source.optBoolean("reasoning"),
            structuredOutput = source.opt("structured_output") as? Boolean,
            supportsTemperature = source.opt("temperature") as? Boolean,
            protocolOverride = protocolOverride,
            baseUrlOverride = baseUrlOverride,
        )
    }

    private fun String.safeChatBaseUrl(): String? {
        val url = trim().toHttpUrlOrNull() ?: return null
        if (url.scheme != "https" || url.username.isNotEmpty() || url.password.isNotEmpty() ||
            url.query != null || url.fragment != null || url.host == "localhost" ||
            url.host.endsWith(".local") || url.host.contains(':') ||
            url.host.all { it.isDigit() || it == '.' }
        ) return null
        val path = url.encodedPath.trimEnd('/').lowercase()
        if (listOf("/chat/completions", "/responses", "/messages", "/models").any(path::endsWith)) {
            return null
        }
        return url.toString().trimEnd('/')
    }

    private fun org.json.JSONArray.strings(): List<String> = buildList {
        for (index in 0 until length()) {
            optString(index).lowercase().takeIf(String::isNotBlank)?.let(::add)
        }
    }
}
