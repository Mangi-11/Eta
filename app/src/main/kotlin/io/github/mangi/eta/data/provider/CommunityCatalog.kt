package io.github.mangi.eta.data.provider

import io.github.mangi.eta.data.model.ApiProtocol
import io.github.mangi.eta.data.model.Model
import io.github.mangi.eta.data.model.ModelReasoningCapabilities
import io.github.mangi.eta.data.model.ReasoningEffort
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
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
) {
    /** 默认协议在前，其余来自单模型覆写的协议按通用协议优先级去重排列。 */
    val availableProtocols: List<ApiProtocol>
        get() = buildList {
            val present = models.mapTo(mutableSetOf()) { it.effectiveProtocol(protocol) }
            if (protocol in present || present.isEmpty()) add(protocol)
            ApiProtocol.MODEL_OVERRIDABLE.forEach { candidate ->
                if (candidate in present && candidate != protocol) add(candidate)
            }
        }
}

internal data class CommunityCatalogModel(
    val modelId: String,
    val displayName: String,
    val contextWindow: Int,
    val maxOutputTokens: Int? = null,
    val inputModalities: List<String>,
    val releaseDate: String?,
    val reasoning: Boolean,
    val reasoningCapabilities: ModelReasoningCapabilities? = null,
    val reasoningField: String? = null,
    val structuredOutput: Boolean?,
    val supportsTemperature: Boolean?,
    val protocolOverride: ApiProtocol? = null,
    val baseUrlOverride: String? = null,
) {
    fun effectiveProtocol(providerProtocol: ApiProtocol): ApiProtocol =
        protocolOverride ?: providerProtocol
}

/** 社区目录仅负责候选项；Eta 的请求协议与认证地址由本地过滤规则决定。 */
internal object CommunityCatalogParser {
    private val supportedNpms = mapOf(
        "@ai-sdk/openai" to ApiProtocol.OPENAI_RESPONSES,
        "@ai-sdk/anthropic" to ApiProtocol.ANTHROPIC_MESSAGES,
        "@ai-sdk/openai-compatible" to ApiProtocol.OPENAI_CHAT_COMPLETIONS,
        "@ai-sdk/google" to ApiProtocol.GEMINI_GENERATE_CONTENT,
    )
    private val providerIdPattern = Regex("[a-z0-9][a-z0-9_-]{0,79}")
    private val releaseDatePattern = Regex("\\d{4}-\\d{2}(-\\d{2})?")
    private val knownNativeEndpoints = mapOf(
        "xai" to ("https://api.x.ai/v1" to ApiProtocol.OPENAI_RESPONSES),
        "mistral" to ("https://api.mistral.ai/v1" to ApiProtocol.OPENAI_CHAT_COMPLETIONS),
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
        val pinnedEndpoint = knownNativeEndpoints[id]
        val protocol = pinnedEndpoint?.second
            ?: supportedNpms[source.optString("npm").trim()]
            ?: return null
        val rawBaseUrl = pinnedEndpoint?.first ?: source.optString("api")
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
        var resolvedProtocol = providerProtocol
        var protocolOverride: ApiProtocol? = null
        var baseUrlOverride: String? = null
        if (source.has("provider")) {
            val override = source.optJSONObject("provider") ?: return null
            val rawNpm = override.optString("npm").trim()
            val baseProtocol = if (rawNpm.isEmpty()) {
                providerProtocol
            } else {
                supportedNpms[rawNpm] ?: return null
            }
            resolvedProtocol = applyProtocolShape(baseProtocol, override.optString("shape"))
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
        val limit = source.optJSONObject("limit") ?: return null
        val context = limit.optLong("context")
        if (context !in 1..Int.MAX_VALUE.toLong()) return null
        val maxOutputTokens = limit.optLong("output").takeIf { it in 1..Int.MAX_VALUE.toLong() }?.toInt()
        val reasoning = source.optBoolean("reasoning")
        val reasoningField = source.optJSONObject("interleaved")
            ?.optString("field")
            ?.trim()
            ?.lowercase()
            ?.takeIf { it in Model.KNOWN_REASONING_FIELDS }
        return CommunityCatalogModel(
            modelId = modelId,
            displayName = source.optString("name").trim().takeIf(String::isNotBlank)?.take(120) ?: modelId,
            contextWindow = context.toInt(),
            maxOutputTokens = maxOutputTokens,
            inputModalities = input,
            releaseDate = source.optString("release_date").takeIf(releaseDatePattern::matches),
            reasoning = reasoning,
            reasoningCapabilities = parseReasoningCapabilities(source, reasoning, resolvedProtocol),
            reasoningField = reasoningField,
            structuredOutput = source.opt("structured_output") as? Boolean,
            supportsTemperature = source.opt("temperature") as? Boolean,
            protocolOverride = protocolOverride,
            baseUrlOverride = baseUrlOverride,
        )
    }

    private fun applyProtocolShape(baseProtocol: ApiProtocol, rawShape: String): ApiProtocol {
        if (!baseProtocol.isOpenAi) return baseProtocol
        return when (rawShape.trim().lowercase()) {
            "responses" -> ApiProtocol.OPENAI_RESPONSES
            "completions" -> ApiProtocol.OPENAI_CHAT_COMPLETIONS
            else -> baseProtocol
        }
    }

    private fun parseReasoningCapabilities(
        source: JSONObject,
        reasoning: Boolean,
        protocol: ApiProtocol,
    ): ModelReasoningCapabilities? {
        if (!reasoning) return null
        val options = source.optJSONArray("reasoning_options") ?: return null
        var hasToggle = false
        var hasNone = false
        var supportsBudget = false
        var maxBudgetTokens: Int? = null
        val efforts = mutableListOf<ReasoningEffort>()
        for (index in 0 until options.length()) {
            val option = options.optJSONObject(index) ?: continue
            when (option.optString("type").trim().lowercase()) {
                "toggle" -> hasToggle = true
                "effort" -> {
                    val values = option.optJSONArray("values") ?: continue
                    for (valueIndex in 0 until values.length()) {
                        val parsed = ReasoningEffort.fromWireValue(values.optString(valueIndex)) ?: continue
                        when (parsed) {
                            ReasoningEffort.OFF -> hasNone = true
                            ReasoningEffort.DEFAULT -> Unit
                            // Anthropic Messages 请求参数不接受 minimal 思考档位。
                            ReasoningEffort.MINIMAL -> if (!protocol.isAnthropic) efforts += parsed
                            else -> efforts += parsed
                        }
                    }
                }
                "budget_tokens" -> {
                    supportsBudget = true
                    val max = option.optLong("max").takeIf { it in 1..Int.MAX_VALUE.toLong() }?.toInt()
                    if (max != null) {
                        maxBudgetTokens = maxOf(maxBudgetTokens ?: 0, max)
                    }
                }
            }
        }
        val canDisable = hasToggle || hasNone
        return ModelReasoningCapabilities(
            supportedEfforts = efforts.distinct().sortedBy(ReasoningEffort::rank),
            defaultEnabled = true,
            mandatory = !canDisable,
            canDisable = canDisable,
            supportsBudget = supportsBudget,
            maxBudgetTokens = maxBudgetTokens,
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

    private fun JSONArray.strings(): List<String> = buildList {
        for (index in 0 until length()) {
            optString(index).lowercase().takeIf(String::isNotBlank)?.let(::add)
        }
    }
}
