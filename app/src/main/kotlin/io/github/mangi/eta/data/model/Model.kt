package io.github.mangi.eta.data.model

import kotlinx.serialization.Serializable

@Serializable
data class Model(
    val id: String,
    val modelId: String,
    val displayName: String,
    val ownedBy: String? = null,
    val isEnabled: Boolean = true,
    val isBuiltIn: Boolean = false,
    val sortOrder: Int = 0,
    val contextWindow: Int? = null,
    val contextWindowOverride: Int? = null,
    val maxOutputTokens: Int? = null,
    val maxOutputTokensOverride: Int? = null,
    val inputModalities: List<String> = listOf(TEXT_MODALITY),
    val outputModalities: List<String> = listOf(TEXT_MODALITY),
    val attachment: Boolean? = null,
    val toolCall: Boolean? = null,
    val reasoning: Boolean? = null,
    val reasoningCapabilities: ModelReasoningCapabilities? = null,
    val reasoningOverride: Boolean? = null,
    val reasoningCapabilitiesOverride: ModelReasoningCapabilities? = null,
    val structuredOutput: Boolean? = null,
    val supportsTemperature: Boolean? = null,
    val reasoningField: String? = null,
    val apiProtocolOverride: String? = null,
    val baseUrlOverride: String? = null,
    val customHeaders: List<CustomHeader> = emptyList(),
    val customBody: List<CustomBody> = emptyList(),
    val source: ModelSource = ModelSource.MANUAL,
    val createdAt: Long = System.currentTimeMillis()
) {
    val effectiveContextWindow: Int?
        get() = contextWindowOverride ?: contextWindow

    val effectiveMaxOutputTokens: Int?
        get() = maxOutputTokensOverride ?: maxOutputTokens

    val effectiveReasoning: Boolean?
        get() = reasoningOverride ?: reasoning

    val effectiveReasoningCapabilities: ModelReasoningCapabilities?
        get() = when (reasoningOverride) {
            false -> null
            true -> reasoningCapabilitiesOverride ?: ModelReasoningCapabilities()
            null -> reasoningCapabilities
        }

    val supportsVision: Boolean
        get() = attachment == true || inputModalities.any { it.equals(IMAGE_MODALITY, ignoreCase = true) }

    /**
     * 仅在权威元数据明确声明不支持视觉输入时返回 `true`（远端显式标记 `attachment = false`，
     * 或官方/社区目录未声明图片模态）；手动添加或未返回模态元数据的 `/models` 模型默认放行图片。
     */
    val isKnownTextOnly: Boolean
        get() = attachment == false || (source == ModelSource.CATALOG && !supportsVision)

    val supportsTools: Boolean
        get() = toolCall == true

    val supportsReasoning: Boolean
        get() = effectiveReasoning == true

    internal val effectiveApiProtocolOverride: ApiProtocol?
        get() = ApiProtocol.normalizeOverride(apiProtocolOverride)

    val normalizedBaseUrlOverride: String?
        get() = baseUrlOverride?.trim()?.takeIf(String::isNotBlank)

    val normalizedReasoningField: String?
        get() = reasoningField?.trim()?.lowercase()?.takeIf { it in KNOWN_REASONING_FIELDS }

    companion object {
        const val TEXT_MODALITY = "text"
        const val IMAGE_MODALITY = "image"
        val KNOWN_REASONING_FIELDS: Set<String> = setOf(
            "reasoning_content",
            "reasoning",
            "reasoning_text",
            "reasoning_details",
        )
    }
}

@Serializable
enum class ModelSource {
    MANUAL,
    REMOTE,
    CATALOG,
}
