package io.github.mangi.eta.agent.model.provider

import io.github.mangi.eta.agent.model.ProviderReplayOrigin
import io.github.mangi.eta.data.model.ProviderSourceTypes
import io.github.mangi.eta.data.model.ReasoningEffort
import io.github.mangi.eta.data.provider.ProviderConnectionProfile
import io.github.mangi.eta.data.provider.ProviderSourceRegistry

internal enum class AnthropicThinkingMode {
    ADAPTIVE,
    ENABLED,
}

internal data class AnthropicProtocolCompat(
    val sourceType: String,
    val supportsCacheControl: Boolean,
    val thinkingMode: AnthropicThinkingMode,
    val supportsThinkingDisplaySummarized: Boolean,
    val requiresThinkingSignatureOnToolTurn: Boolean,
    val defaultMaxTokens: Int,
    val reasoningMinMaxTokens: Int,
    val largeReasoningMaxTokens: Int,
    val maxOutputTokensCeiling: Int?,
)

internal data class OpenAiChatProtocolCompat(
    val sourceType: String,
    val supportsStreamUsageOptions: Boolean,
    val maxPipeToolCallIdLength: Int = 40,
)

internal data class OpenAiResponsesProtocolCompat(
    val sourceType: String,
    val supportsPromptCacheKey: Boolean,
    val promptCacheKeyMaxLength: Int = 64,
    val requestsEncryptedReasoningInStatelessMode: Boolean = true,
)

/**
 * 协议级与厂商兼容端点行为差异的声明式单点定义。
 *
 * 协议适配器只读取此处归一化后的能力属性，不在各请求构建器或思考参数拼接中散落厂商名称分支。
 */
internal object ProtocolCompat {
    private const val ANTHROPIC_DEFAULT_MAX_TOKENS = 4_096
    private const val ANTHROPIC_ADAPTIVE_DEFAULT_MAX_TOKENS = 16_384
    private const val ANTHROPIC_LARGE_MAX_TOKENS = 65_536
    private const val DEEPSEEK_MAX_OUTPUT_TOKENS = 64_000

    fun sourceType(config: AgentModelClient.ModelConfig): String =
        ProviderConnectionProfile.forAuthMode(config.authMode)?.sourceType
            ?: ProviderSourceRegistry.resolve(
                providerId = config.providerId,
                sourceType = config.providerSourceType,
                baseUrl = config.baseUrl,
                providerType = config.providerType,
            )

    fun replayOrigin(
        endpoint: EndpointKind,
        config: AgentModelClient.ModelConfig,
    ): ProviderReplayOrigin = ProviderReplayOrigin(
        endpoint = endpoint,
        sourceType = sourceType(config),
        model = config.model.trim(),
    )

    fun anthropic(config: AgentModelClient.ModelConfig): AnthropicProtocolCompat {
        val resolvedSource = sourceType(config)
        val providerCeiling = when (resolvedSource) {
            ProviderSourceTypes.DEEPSEEK -> DEEPSEEK_MAX_OUTPUT_TOKENS
            else -> null
        }
        val knownOutput = config.knownMaxOutputTokens
        // 部分目录将 output 写成与 context 等值，若原样下发会因 input + max_tokens 超窗触发 400。
        val contextSafeCap = config.knownContextWindow
            ?.takeIf { window -> knownOutput != null && knownOutput >= window }
            ?.let { (it / 2).coerceAtLeast(1) }
        val ceiling = listOfNotNull(knownOutput, providerCeiling, contextSafeCap).minOrNull()
        val normalizedModel = config.model.trim().lowercase()
        val hasActiveReasoning = config.reasoningCapabilities != null &&
            config.effectiveReasoningEffort != ReasoningEffort.OFF
        val rawDefaultMaxTokens = knownOutput?.coerceAtMost(ANTHROPIC_LARGE_MAX_TOKENS) ?: if (
            hasActiveReasoning ||
            normalizedModel in setOf("claude-fable-5-1", "claude-opus-5-5") ||
            normalizedModel.startsWith("claude-mythos")
        ) {
            ANTHROPIC_ADAPTIVE_DEFAULT_MAX_TOKENS
        } else {
            ANTHROPIC_DEFAULT_MAX_TOKENS
        }
        val isOfficialAnthropic = resolvedSource == ProviderSourceTypes.ANTHROPIC
        return AnthropicProtocolCompat(
            sourceType = resolvedSource,
            supportsCacheControl = resolvedSource != ProviderSourceTypes.DEEPSEEK,
            thinkingMode = if (
                resolvedSource == ProviderSourceTypes.DEEPSEEK ||
                resolvedSource == ProviderSourceTypes.MOONSHOT
            ) {
                AnthropicThinkingMode.ENABLED
            } else {
                AnthropicThinkingMode.ADAPTIVE
            },
            supportsThinkingDisplaySummarized = isOfficialAnthropic,
            requiresThinkingSignatureOnToolTurn = isOfficialAnthropic,
            defaultMaxTokens = ceiling?.let { rawDefaultMaxTokens.coerceAtMost(it) } ?: rawDefaultMaxTokens,
            reasoningMinMaxTokens = ANTHROPIC_ADAPTIVE_DEFAULT_MAX_TOKENS,
            largeReasoningMaxTokens = ANTHROPIC_LARGE_MAX_TOKENS,
            maxOutputTokensCeiling = ceiling,
        )
    }

    fun openAiChat(config: AgentModelClient.ModelConfig): OpenAiChatProtocolCompat {
        val resolvedSource = sourceType(config)
        return OpenAiChatProtocolCompat(
            sourceType = resolvedSource,
            supportsStreamUsageOptions = resolvedSource != ProviderSourceTypes.OPENROUTER,
        )
    }

    fun openAiResponses(config: AgentModelClient.ModelConfig): OpenAiResponsesProtocolCompat {
        val resolvedSource = sourceType(config)
        return OpenAiResponsesProtocolCompat(
            sourceType = resolvedSource,
            supportsPromptCacheKey = ProviderConnectionProfile.forAuthMode(config.authMode) == null,
        )
    }
}
