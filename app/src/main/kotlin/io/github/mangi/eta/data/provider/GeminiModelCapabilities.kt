package io.github.mangi.eta.data.provider

import io.github.mangi.eta.data.model.ModelReasoningCapabilities
import io.github.mangi.eta.data.model.Model
import io.github.mangi.eta.data.model.ReasoningEffort

/** 仅明确确认的模型启用原生能力，不能由 generateContent 目录能力推断工具混用。 */
internal object GeminiModelCapabilities {
    private data class Capabilities(
        val reasoning: ModelReasoningCapabilities,
        val hostedSearch: Boolean,
    )

    private val lowToHigh = listOf(ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH)
    private val lowToXHigh = lowToHigh + ReasoningEffort.XHIGH
    private val minimalToHigh = listOf(ReasoningEffort.MINIMAL) + lowToHigh
    private val minimalToXHigh = minimalToHigh + ReasoningEffort.XHIGH
    private val validModelId = Regex("[a-z0-9][a-z0-9._-]*")
    val configurableEfforts: List<ReasoningEffort> = minimalToXHigh
    private val knownModels = mapOf(
        "gemini-helium" to capabilities(minimalToXHigh, ReasoningEffort.HIGH, hostedSearch = true),
        "gemini-4-neon" to capabilities(lowToXHigh, ReasoningEffort.HIGH, hostedSearch = true),
        "gemini-4-hydrogen" to capabilities(lowToXHigh, ReasoningEffort.HIGH, hostedSearch = true),
        "gemini-4-carbon" to capabilities(lowToHigh, ReasoningEffort.MEDIUM, hostedSearch = true),
        "gemini-4-argon" to capabilities(lowToHigh, ReasoningEffort.MEDIUM, hostedSearch = true),
        "gemini-3.8-flash" to capabilities(lowToHigh, ReasoningEffort.MEDIUM, hostedSearch = true),
        "gemini-3.6-flash" to capabilities(minimalToHigh, ReasoningEffort.MEDIUM, hostedSearch = true),
        "gemini-3.5-flash-lite" to capabilities(minimalToHigh, ReasoningEffort.MINIMAL, hostedSearch = true),
        "gemini-3.1-pro-preview" to capabilities(lowToHigh, ReasoningEffort.HIGH, hostedSearch = true),
        "gemini-3-flash-preview" to capabilities(minimalToHigh, ReasoningEffort.HIGH, hostedSearch = true),
        "gemini-3-pro-preview" to capabilities(
            listOf(ReasoningEffort.LOW, ReasoningEffort.HIGH), ReasoningEffort.HIGH, hostedSearch = true,
        ),
    )

    fun reasoningCapabilities(modelId: String): ModelReasoningCapabilities? = knownModels[normalize(modelId)]?.reasoning

    fun resolveReasoning(model: Model): ModelReasoningCapabilities = when (model.reasoningOverride) {
        false -> ModelReasoningCapabilities()
        true -> model.reasoningCapabilitiesOverride ?: ModelReasoningCapabilities()
        null -> if (model.reasoning == false) ModelReasoningCapabilities() else {
            model.reasoningCapabilities ?: requestReasoningCapabilities(model.modelId)
        }
    }

    /** 标准 `generateContent` 同时兼容带档位的 Gemini 3/4、预算制的 Gemini 2.5 以及无思考模型。 */
    fun resolveGenerateContentReasoning(model: Model): ModelReasoningCapabilities? {
        if (model.effectiveReasoning == false) return null
        model.effectiveReasoningCapabilities?.let { return it }
        val id = normalize(model.modelId)
        knownModels[id]?.reasoning?.let { return it }
        return when {
            "2.5-pro" in id -> ModelReasoningCapabilities(
                supportedEfforts = minimalToHigh,
                defaultEnabled = true,
                mandatory = true,
                supportsBudget = true,
                maxBudgetTokens = 32_768,
            )
            "2.5-flash" in id -> ModelReasoningCapabilities(
                supportedEfforts = minimalToHigh,
                defaultEnabled = true,
                canDisable = true,
                supportsBudget = true,
                maxBudgetTokens = 24_576,
            )
            "gemma-4" in id || "gemma4" in id -> ModelReasoningCapabilities(
                defaultEnabled = true,
                canDisable = true,
            )
            model.effectiveReasoning == true -> ModelReasoningCapabilities(
                defaultEnabled = true,
                mandatory = true,
            )
            else -> null
        }
    }

    // 未知模型只使用服务端默认值；不据此推断支持思考或必须思考。
    fun requestReasoningCapabilities(modelId: String): ModelReasoningCapabilities =
        reasoningCapabilities(modelId) ?: ModelReasoningCapabilities()

    fun supportsHostedSearch(modelId: String): Boolean = knownModels[normalize(modelId)]?.hostedSearch == true

    fun isValidModelId(modelId: String): Boolean = validModelId.matches(normalize(modelId))

    fun normalize(modelId: String): String = modelId.trim().lowercase()
        .removePrefix("publishers/google/models/").removePrefix("models/")

    private fun capabilities(
        efforts: List<ReasoningEffort>,
        default: ReasoningEffort,
        hostedSearch: Boolean = false,
    ) = Capabilities(
        reasoning = ModelReasoningCapabilities(
            supportedEfforts = efforts,
            defaultEffort = default,
            defaultEnabled = true,
            mandatory = true,
        ),
        hostedSearch = hostedSearch,
    )
}
