package io.github.mangi.eta.agent.model.provider

import io.github.mangi.eta.agent.model.AgentAssistantBlock
import io.github.mangi.eta.agent.model.AgentMessage
import io.github.mangi.eta.agent.model.AgentToolDefinition
import io.github.mangi.eta.agent.model.AgentUserContentPart
import io.github.mangi.eta.agent.model.ProviderReplayOrigin
import io.github.mangi.eta.data.model.ProviderSourceTypes
import io.github.mangi.eta.data.model.ReasoningEffort
import io.github.mangi.eta.data.provider.ProviderConnectionProfile
import io.github.mangi.eta.data.provider.GeminiModelCapabilities
import io.github.mangi.eta.data.provider.ProviderSourceRegistry
import kotlin.math.ceil
import kotlin.math.max
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal enum class AnthropicThinkingMode {
    ADAPTIVE,
    ENABLED,
}

internal enum class OpenAiChatThinkingFormat {
    OPENAI_EFFORT,
    OPENROUTER_OBJECT,
    THINKING_TOGGLE,
    ZHIPU_THINKING,
    QWEN_BUDGET,
    SILICONFLOW_BUDGET,
    UNSUPPORTED,
}

internal enum class OpenAiResponsesThinkingFormat {
    OPENAI_REASONING,
    THINKING_TOGGLE_AND_REASONING,
    REASONING_WITHOUT_SUMMARY,
    THINKING_TOGGLE_ONLY,
}

internal enum class OpenAiChatCacheControlFormat {
    ANTHROPIC,
}

internal enum class OpenAiChatToolCallIdFormat {
    STANDARD,
    ALNUM_9,
}

internal enum class OpenAiChatMaxTokensField(val wireKey: String) {
    MAX_TOKENS("max_tokens"),
    MAX_COMPLETION_TOKENS("max_completion_tokens"),
}

internal enum class OpenAiTemperatureSupport {
    ALWAYS,
    NEVER,
    EFFORT_NONE_ONLY,
}

internal data class AnthropicProtocolCompat(
    val sourceType: String,
    val supportsCacheControl: Boolean,
    val supportsCacheControlOnTools: Boolean,
    val thinkingMode: AnthropicThinkingMode,
    val supportsThinkingDisplaySummarized: Boolean,
    val requiresThinkingSignatureOnToolTurn: Boolean,
    val supportsTemperature: Boolean,
    val defaultMaxTokens: Int,
    val reasoningMinMaxTokens: Int,
    val largeReasoningMaxTokens: Int,
    val maxOutputTokensCeiling: Int?,
)

internal data class OpenAiChatProtocolCompat(
    val sourceType: String,
    val dialectLabel: String,
    val thinkingFormat: OpenAiChatThinkingFormat,
    /** 为 `null` 时放行全部已声明的非 Off 档位；非空时仅允许映射表中的档位并映射为目标线值。 */
    val effortMap: Map<ReasoningEffort, ReasoningEffort>? = null,
    val keepAllThinking: Boolean = false,
    val keepAllOnDefault: Boolean = false,
    val clearIncompatibleBudgetField: Boolean = false,
    val supportsLegacyReasoningFallback: Boolean = false,
    val supportsDeveloperRole: Boolean = false,
    val requiresReasoningContentOnAssistantMessages: Boolean = false,
    val normalizeOpencodeReasoningField: Boolean = false,
    val cacheControlFormat: OpenAiChatCacheControlFormat? = null,
    val supportsTemperature: OpenAiTemperatureSupport = OpenAiTemperatureSupport.ALWAYS,
    val supportsStreamUsageOptions: Boolean = true,
    val toolCallIdFormat: OpenAiChatToolCallIdFormat = OpenAiChatToolCallIdFormat.STANDARD,
    val maxTokensField: OpenAiChatMaxTokensField = OpenAiChatMaxTokensField.MAX_TOKENS,
)

internal data class OpenAiResponsesProtocolCompat(
    val sourceType: String,
    val dialectLabel: String,
    val thinkingFormat: OpenAiResponsesThinkingFormat,
    val effortMap: Map<ReasoningEffort, ReasoningEffort>? = null,
    val supportsPromptCacheKey: Boolean,
    val promptCacheKeyMaxLength: Int = 64,
    val requestsEncryptedReasoningInStatelessMode: Boolean = true,
    val supportsTemperature: OpenAiTemperatureSupport = OpenAiTemperatureSupport.ALWAYS,
    val supportsMaxOutputTokens: Boolean = true,
)

internal data class GeminiGenerateContentProtocolCompat(
    val sourceType: String,
    val supportsTemperature: Boolean,
    val usesDiscreteThinkingLevel: Boolean,
)

/**
 * 协议级与兼容端点行为差异的声明式单点定义。
 *
 * 请求构建器、推理参数注入与历史消息投影只消费此处归一化后的能力描述符，不在协议实现中散落厂商名称分支。
 */
internal object ProtocolCompat {
    private const val ANTHROPIC_DEFAULT_MAX_TOKENS = 4_096
    private const val ANTHROPIC_ADAPTIVE_DEFAULT_MAX_TOKENS = 16_384
    private const val ANTHROPIC_LARGE_MAX_TOKENS = 65_536
    private const val DEEPSEEK_MAX_OUTPUT_TOKENS = 64_000

    private const val CONTEXT_SAFETY_TOKENS = 4_096
    private const val CONTEXT_SAFETY_RATIO = 0.15
    private const val MIN_OUTPUT_WITH_RATIO_MARGIN = 32_768
    private const val MIN_CLAMPED_MAX_TOKENS = 1_024
    private const val ESTIMATED_IMAGE_TOKENS = 1_600
    private const val ASCII_CHAR_WEIGHT = 1L
    private const val NON_ASCII_CHAR_WEIGHT = 3L
    private const val TOKEN_WEIGHT_DIVISOR = 4L
    const val OPENAI_RESPONSES_MIN_OUTPUT_TOKENS = 16

    // 仅旧代 Gemini 1.x / 2.x（如 2.5）使用 thinkingBudget，新一代及未来新命名模型默认使用离散 thinkingLevel。
    private val GEMINI_BUDGET_MODEL_REGEX = Regex("""gemini-(?:1(?:\.\d+)?|2(?:\.\d+)?)\b""")

    private val DEEPSEEK_CHAT_EFFORT_MAP = mapOf(
        ReasoningEffort.LOW to ReasoningEffort.LOW,
        ReasoningEffort.MEDIUM to ReasoningEffort.HIGH,
        ReasoningEffort.HIGH to ReasoningEffort.HIGH,
        ReasoningEffort.XHIGH to ReasoningEffort.MAX,
        ReasoningEffort.MAX to ReasoningEffort.MAX,
    )
    private val VOLCENGINE_EFFORT_MAP = mapOf(
        ReasoningEffort.MINIMAL to ReasoningEffort.MINIMAL,
        ReasoningEffort.LOW to ReasoningEffort.LOW,
        ReasoningEffort.MEDIUM to ReasoningEffort.MEDIUM,
        ReasoningEffort.HIGH to ReasoningEffort.HIGH,
    )
    private val ZHIPU_EFFORT_MAP = mapOf(
        ReasoningEffort.LOW to ReasoningEffort.LOW,
        ReasoningEffort.HIGH to ReasoningEffort.HIGH,
        ReasoningEffort.MAX to ReasoningEffort.MAX,
    )
    private val KIMI_K3_EFFORT_MAP = ZHIPU_EFFORT_MAP
    private val STEPFUN_THREE_TIER_MAP = mapOf(
        ReasoningEffort.LOW to ReasoningEffort.LOW,
        ReasoningEffort.MEDIUM to ReasoningEffort.MEDIUM,
        ReasoningEffort.HIGH to ReasoningEffort.HIGH,
    )
    private val STEPFUN_TWO_TIER_MAP = mapOf(
        ReasoningEffort.LOW to ReasoningEffort.LOW,
        ReasoningEffort.HIGH to ReasoningEffort.HIGH,
    )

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
        val host = config.baseUrl.toHttpUrlOrNull()?.host?.lowercase().orEmpty()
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
            normalizedModel in setOf(
                "claude-fable-5-1",
                "claude-fable-5-2",
                "claude-opus-5-5",
                "claude-opus-5-6",
                "claude-sonnet-5-6",
            ) ||
            normalizedModel.startsWith("claude-mythos")
        ) {
            ANTHROPIC_ADAPTIVE_DEFAULT_MAX_TOKENS
        } else {
            ANTHROPIC_DEFAULT_MAX_TOKENS
        }
        val isOfficialAnthropic = resolvedSource == ProviderSourceTypes.ANTHROPIC
        val supportsCacheControl = resolvedSource != ProviderSourceTypes.DEEPSEEK
        val isFireworksHost = host == "api.fireworks.ai" || host.endsWith(".fireworks.ai")
        return AnthropicProtocolCompat(
            sourceType = resolvedSource,
            supportsCacheControl = supportsCacheControl,
            supportsCacheControlOnTools = supportsCacheControl && !isFireworksHost,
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
            supportsTemperature = config.supportsTemperature != false && !hasActiveReasoning,
            defaultMaxTokens = ceiling?.let { rawDefaultMaxTokens.coerceAtMost(it) } ?: rawDefaultMaxTokens,
            reasoningMinMaxTokens = ANTHROPIC_ADAPTIVE_DEFAULT_MAX_TOKENS,
            largeReasoningMaxTokens = ANTHROPIC_LARGE_MAX_TOKENS,
            maxOutputTokensCeiling = ceiling,
        )
    }

    /**
     * 按上下文窗口与估算输入占用动态收紧 `max_tokens`。
     *
     * 部分网关会在路由前按自建分词器预检 `input_tokens + max_tokens <= context_window`（误差最高约 12%~15%）；
     * 在长会话逼近自动压缩阈值前动态收缩单轮 `max_tokens`，可避免明明剩余数万空间却因固定 64K 输出预算直接触发 400。
     */
    fun clampMaxTokensToContext(
        requestedMaxTokens: Int,
        contextWindow: Int?,
        estimatedInputTokens: Int,
    ): Int {
        val window = contextWindow?.takeIf { it > 0 } ?: return requestedMaxTokens.coerceAtLeast(1)
        val input = estimatedInputTokens.coerceAtLeast(0)
        val ratioMargin = max(CONTEXT_SAFETY_TOKENS, ceil(input * CONTEXT_SAFETY_RATIO).toInt())
        var room = window - input - ratioMargin
        if (room < MIN_OUTPUT_WITH_RATIO_MARGIN) {
            room = minOf(MIN_OUTPUT_WITH_RATIO_MARGIN, window - input - CONTEXT_SAFETY_TOKENS)
        }
        val floor = minOf(MIN_CLAMPED_MAX_TOKENS, requestedMaxTokens).coerceAtLeast(1)
        return minOf(requestedMaxTokens, max(floor, room))
    }

    /**
     * 基于结构化消息与工具定义估算输入 Token 占用。
     *
     * 直接统计文本与工具 Schema，跳过图片的 Data URL / Base64 载荷并按固定视觉预算计费，
     * 避免把多张截图的 Base64 长度误算成数十万 Token 导致输出上限被错误压到下限，
     * 同时免去每轮把整包消息 JSON 序列化为字符串的内存开销。
     */
    fun estimateInputTokens(
        messages: List<AgentMessage>,
        tools: List<AgentToolDefinition> = emptyList(),
        extraText: String = "",
    ): Int {
        var textWeight = textTokenWeight(extraText)
        var imageCount = 0
        for (message in messages) {
            when (message) {
                is AgentMessage.System -> textWeight += textTokenWeight(message.content)
                is AgentMessage.User -> {
                    for (part in message.parts) {
                        when (part) {
                            is AgentUserContentPart.Text -> textWeight += textTokenWeight(part.text)
                            is AgentUserContentPart.Image -> if (part.reference.isNotBlank()) imageCount++
                        }
                    }
                }
                is AgentMessage.Assistant -> {
                    for (block in message.blocks) {
                        when (block) {
                            is AgentAssistantBlock.Text -> textWeight += textTokenWeight(block.text)
                            is AgentAssistantBlock.Thinking -> {
                                if (!block.redacted) textWeight += textTokenWeight(block.thinking)
                            }
                            is AgentAssistantBlock.ToolCall -> {
                                textWeight += textTokenWeight(block.name)
                                textWeight += textTokenWeight(block.argumentsJson)
                            }
                        }
                    }
                }
                is AgentMessage.ToolResult -> {
                    textWeight += textTokenWeight(message.toolName)
                    textWeight += textTokenWeight(message.content)
                    imageCount += message.images.count { it.reference.isNotBlank() }
                }
            }
        }
        for (tool in tools) {
            textWeight += textTokenWeight(tool.name)
            textWeight += textTokenWeight(tool.description)
            textWeight += textTokenWeight(tool.parametersJson)
        }
        val textTokens = (textWeight + TOKEN_WEIGHT_DIVISOR - 1L) / TOKEN_WEIGHT_DIVISOR
        val total = textTokens + imageCount.toLong() * ESTIMATED_IMAGE_TOKENS
        return total.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    private fun textTokenWeight(text: String): Long {
        if (text.isEmpty()) return 0L
        var weight = 0L
        for (index in 0 until text.length) {
            weight += if (text[index].code <= 0x7F) ASCII_CHAR_WEIGHT else NON_ASCII_CHAR_WEIGHT
        }
        return weight
    }

    /**
     * 按上下文窗口与估算输入 Token 裁切可选的最大输出上限。
     *
     * 仅在模型存在有效输出上限时返回结果；若目录误标为不小于上下文窗口则先做半窗保护，
     * 再按当前请求占用动态收缩，避免长对话触发超窗 400。
     */
    fun resolveMaxOutputTokens(
        requestedMaxTokens: Int?,
        contextWindow: Int?,
        estimatedInputTokens: Int,
        minFloor: Int = 1,
    ): Int? {
        val raw = requestedMaxTokens?.takeIf { it > 0 } ?: return null
        val window = contextWindow?.takeIf { it > 0 }
        val capped = if (window != null && raw >= window) {
            (window / 2).coerceAtLeast(minFloor)
        } else {
            raw
        }
        return clampMaxTokensToContext(
            requestedMaxTokens = capped,
            contextWindow = window,
            estimatedInputTokens = estimatedInputTokens.coerceAtLeast(0),
        ).coerceAtLeast(minFloor)
    }

    fun openAiChat(config: AgentModelClient.ModelConfig): OpenAiChatProtocolCompat {
        val resolvedSource = sourceType(config)
        val model = config.model.trim().lowercase()
        val host = config.baseUrl.toHttpUrlOrNull()?.host?.lowercase().orEmpty()
        val hasActiveReasoning = (config.reasoningCapabilities != null || isLegacyReasoningModel(resolvedSource, model)) &&
            config.effectiveReasoningEffort != ReasoningEffort.OFF
        val isOfficialOpenAiHost = host == "api.openai.com"
        val cacheControlFormat = if (
            resolvedSource == ProviderSourceTypes.OPENROUTER &&
            model.startsWith("anthropic/")
        ) {
            OpenAiChatCacheControlFormat.ANTHROPIC
        } else {
            null
        }
        val temperatureSupport = resolveOpenAiTemperatureSupport(config, resolvedSource, model)

        data class DialectSpec(
            val label: String,
            val format: OpenAiChatThinkingFormat,
            val effortMap: Map<ReasoningEffort, ReasoningEffort>? = null,
            val keepAllThinking: Boolean = false,
            val keepAllOnDefault: Boolean = false,
            val clearBudgetField: Boolean = false,
        )

        val dialect = when (resolvedSource) {
            ProviderSourceTypes.BAILIAN -> when {
                model.startsWith("qwen3.7-") -> DialectSpec(
                    label = "百炼 Qwen",
                    format = OpenAiChatThinkingFormat.QWEN_BUDGET,
                )
                model.startsWith("qwen3.8-") || model.startsWith("qwen4-") -> DialectSpec(
                    label = "百炼 Qwen",
                    format = OpenAiChatThinkingFormat.OPENAI_EFFORT,
                    clearBudgetField = true,
                )
                "deepseek" in model || model.startsWith("kimi-k3") -> DialectSpec(
                    label = "阿里百炼",
                    format = OpenAiChatThinkingFormat.OPENAI_EFFORT,
                )
                model.startsWith("kimi-k2.6") || model.startsWith("kimi-k2.5") -> DialectSpec(
                    label = "百炼 Kimi",
                    format = OpenAiChatThinkingFormat.THINKING_TOGGLE,
                    effortMap = emptyMap(),
                    keepAllThinking = model.startsWith("kimi-k2.6"),
                    keepAllOnDefault = model.startsWith("kimi-k2.6"),
                )
                else -> DialectSpec(
                    label = "阿里百炼",
                    format = OpenAiChatThinkingFormat.OPENAI_EFFORT,
                )
            }
            ProviderSourceTypes.SILICONFLOW -> DialectSpec(
                label = "硅基流动",
                format = OpenAiChatThinkingFormat.SILICONFLOW_BUDGET,
            )
            ProviderSourceTypes.DEEPSEEK -> DialectSpec(
                label = "DeepSeek",
                format = OpenAiChatThinkingFormat.THINKING_TOGGLE,
                effortMap = DEEPSEEK_CHAT_EFFORT_MAP,
            )
            ProviderSourceTypes.VOLCENGINE -> DialectSpec(
                label = "火山方舟",
                format = OpenAiChatThinkingFormat.THINKING_TOGGLE,
                effortMap = VOLCENGINE_EFFORT_MAP,
            )
            ProviderSourceTypes.ZHIPU -> DialectSpec(
                label = "智谱 AI",
                format = OpenAiChatThinkingFormat.ZHIPU_THINKING,
                effortMap = ZHIPU_EFFORT_MAP,
            )
            ProviderSourceTypes.HUNYUAN -> DialectSpec(
                label = "腾讯混元",
                format = OpenAiChatThinkingFormat.THINKING_TOGGLE,
                effortMap = emptyMap(),
            )
            ProviderSourceTypes.MOONSHOT -> when {
                model.startsWith("kimi-k3.2") -> DialectSpec(
                    label = "Kimi K3",
                    format = OpenAiChatThinkingFormat.OPENAI_EFFORT,
                )
                model.startsWith("kimi-k3") -> DialectSpec(
                    label = "Kimi K3",
                    format = OpenAiChatThinkingFormat.OPENAI_EFFORT,
                    effortMap = KIMI_K3_EFFORT_MAP,
                )
                model.startsWith("kimi-k2.7-code") -> DialectSpec(
                    label = "Kimi K2.7 Code",
                    format = OpenAiChatThinkingFormat.UNSUPPORTED,
                )
                model.startsWith("kimi-k2.6") || model.startsWith("kimi-k2.5") -> DialectSpec(
                    label = "Kimi",
                    format = OpenAiChatThinkingFormat.THINKING_TOGGLE,
                    effortMap = emptyMap(),
                    keepAllThinking = model.startsWith("kimi-k2.6"),
                    keepAllOnDefault = model.startsWith("kimi-k2.6"),
                )
                else -> DialectSpec(
                    label = "Kimi",
                    format = OpenAiChatThinkingFormat.OPENAI_EFFORT,
                )
            }
            ProviderSourceTypes.MIMO -> DialectSpec(
                label = "MiMo",
                format = OpenAiChatThinkingFormat.THINKING_TOGGLE,
                effortMap = emptyMap(),
            )
            ProviderSourceTypes.MINIMAX -> when {
                model.startsWith("minimax-m4") || model.startsWith("minimax-m3.1") -> DialectSpec(
                    label = "MiniMax",
                    format = OpenAiChatThinkingFormat.OPENAI_EFFORT,
                )
                "deepseek" in model -> DialectSpec(
                    label = "MiniMax",
                    format = OpenAiChatThinkingFormat.THINKING_TOGGLE,
                    effortMap = emptyMap(),
                )
                else -> DialectSpec(
                    label = "MiniMax",
                    format = OpenAiChatThinkingFormat.UNSUPPORTED,
                )
            }
            ProviderSourceTypes.OPENROUTER -> DialectSpec(
                label = "OpenRouter",
                format = OpenAiChatThinkingFormat.OPENROUTER_OBJECT,
            )
            ProviderSourceTypes.MISTRAL -> DialectSpec(
                label = "Mistral",
                format = OpenAiChatThinkingFormat.OPENAI_EFFORT,
            )
            ProviderSourceTypes.STEPFUN -> DialectSpec(
                label = "StepFun",
                format = OpenAiChatThinkingFormat.OPENAI_EFFORT,
                effortMap = if (model == "step-5-preview" || model == "step-3.7-flash") {
                    STEPFUN_THREE_TIER_MAP
                } else {
                    STEPFUN_TWO_TIER_MAP
                },
            )
            else -> DialectSpec(
                label = config.providerName.ifBlank { "OpenAI" },
                format = OpenAiChatThinkingFormat.OPENAI_EFFORT,
            )
        }

        return OpenAiChatProtocolCompat(
            sourceType = resolvedSource,
            dialectLabel = dialect.label,
            thinkingFormat = dialect.format,
            effortMap = dialect.effortMap,
            keepAllThinking = dialect.keepAllThinking,
            keepAllOnDefault = dialect.keepAllOnDefault,
            clearIncompatibleBudgetField = dialect.clearBudgetField,
            supportsLegacyReasoningFallback = isLegacyReasoningModel(resolvedSource, model),
            supportsDeveloperRole = isOfficialOpenAiHost && hasActiveReasoning,
            requiresReasoningContentOnAssistantMessages = resolvedSource == ProviderSourceTypes.DEEPSEEK && hasActiveReasoning,
            normalizeOpencodeReasoningField = host == "opencode.ai",
            cacheControlFormat = cacheControlFormat,
            supportsTemperature = temperatureSupport,
            supportsStreamUsageOptions = resolvedSource != ProviderSourceTypes.OPENROUTER &&
                resolvedSource != ProviderSourceTypes.MISTRAL,
            toolCallIdFormat = if (resolvedSource == ProviderSourceTypes.MISTRAL) {
                OpenAiChatToolCallIdFormat.ALNUM_9
            } else {
                OpenAiChatToolCallIdFormat.STANDARD
            },
            maxTokensField = if (resolvedSource == ProviderSourceTypes.OPENAI) {
                OpenAiChatMaxTokensField.MAX_COMPLETION_TOKENS
            } else {
                OpenAiChatMaxTokensField.MAX_TOKENS
            },
        )
    }

    fun openAiResponses(config: AgentModelClient.ModelConfig): OpenAiResponsesProtocolCompat {
        val resolvedSource = sourceType(config)
        val model = config.model.trim().lowercase()
        val profile = ProviderConnectionProfile.forAuthMode(config.authMode)
        val supportsMaxOutputTokens = profile != ProviderConnectionProfile.OPENAI_CODEX
        val temperatureSupport = if (profile == ProviderConnectionProfile.OPENAI_CODEX) {
            OpenAiTemperatureSupport.NEVER
        } else {
            resolveOpenAiTemperatureSupport(config, resolvedSource, model)
        }
        return when (resolvedSource) {
            ProviderSourceTypes.VOLCENGINE -> OpenAiResponsesProtocolCompat(
                sourceType = resolvedSource,
                dialectLabel = "火山方舟",
                thinkingFormat = OpenAiResponsesThinkingFormat.THINKING_TOGGLE_AND_REASONING,
                effortMap = VOLCENGINE_EFFORT_MAP,
                supportsPromptCacheKey = profile == null,
                supportsTemperature = temperatureSupport,
                supportsMaxOutputTokens = supportsMaxOutputTokens,
            )
            ProviderSourceTypes.ZHIPU -> OpenAiResponsesProtocolCompat(
                sourceType = resolvedSource,
                dialectLabel = "智谱 AI",
                thinkingFormat = OpenAiResponsesThinkingFormat.REASONING_WITHOUT_SUMMARY,
                effortMap = ZHIPU_EFFORT_MAP,
                supportsPromptCacheKey = profile == null,
                supportsTemperature = temperatureSupport,
                supportsMaxOutputTokens = supportsMaxOutputTokens,
            )
            ProviderSourceTypes.HUNYUAN -> OpenAiResponsesProtocolCompat(
                sourceType = resolvedSource,
                dialectLabel = "腾讯混元",
                thinkingFormat = OpenAiResponsesThinkingFormat.THINKING_TOGGLE_ONLY,
                effortMap = emptyMap(),
                supportsPromptCacheKey = profile == null,
                supportsTemperature = temperatureSupport,
                supportsMaxOutputTokens = supportsMaxOutputTokens,
            )
            else -> OpenAiResponsesProtocolCompat(
                sourceType = resolvedSource,
                dialectLabel = config.providerName.ifBlank { "OpenAI" },
                thinkingFormat = OpenAiResponsesThinkingFormat.OPENAI_REASONING,
                supportsPromptCacheKey = profile == null,
                supportsTemperature = temperatureSupport,
                supportsMaxOutputTokens = supportsMaxOutputTokens,
            )
        }
    }

    fun geminiGenerateContent(config: AgentModelClient.ModelConfig): GeminiGenerateContentProtocolCompat {
        val resolvedSource = sourceType(config)
        val normalizedModel = GeminiModelCapabilities.normalize(config.model)
        val usesBudget = config.reasoningCapabilities?.supportsBudget == true ||
            GEMINI_BUDGET_MODEL_REGEX.containsMatchIn(normalizedModel)
        return GeminiGenerateContentProtocolCompat(
            sourceType = resolvedSource,
            supportsTemperature = config.supportsTemperature != false,
            usesDiscreteThinkingLevel = !usesBudget,
        )
    }

    fun allowsTemperature(
        support: OpenAiTemperatureSupport,
        sentReasoningEffortWireValue: String?,
    ): Boolean = when (support) {
        OpenAiTemperatureSupport.ALWAYS -> true
        OpenAiTemperatureSupport.NEVER -> false
        OpenAiTemperatureSupport.EFFORT_NONE_ONLY -> sentReasoningEffortWireValue == "none"
    }

    private fun resolveOpenAiTemperatureSupport(
        config: AgentModelClient.ModelConfig,
        resolvedSource: String,
        model: String,
    ): OpenAiTemperatureSupport {
        if (config.supportsTemperature == false) return OpenAiTemperatureSupport.NEVER
        if (config.supportsTemperature == true) return OpenAiTemperatureSupport.ALWAYS
        if (resolvedSource != ProviderSourceTypes.OPENAI) return OpenAiTemperatureSupport.ALWAYS
        return when {
            model.startsWith("gpt-6") || (model.startsWith("gpt-5.") && !model.startsWith("gpt-5.0")) ->
                OpenAiTemperatureSupport.EFFORT_NONE_ONLY
            model == "gpt-5" || model.startsWith("gpt-5-") ||
                model.startsWith("o1") || model.startsWith("o3") || model.startsWith("o4") ->
                OpenAiTemperatureSupport.NEVER
            else -> OpenAiTemperatureSupport.ALWAYS
        }
    }

    private fun isLegacyReasoningModel(sourceType: String, model: String): Boolean = when (sourceType) {
        ProviderSourceTypes.OPENAI ->
            model.startsWith("gpt-5") || model.startsWith("gpt-6") || model.startsWith("o")
        ProviderSourceTypes.ANTHROPIC -> model.startsWith("claude-")
        ProviderSourceTypes.BAILIAN ->
            model.startsWith("qwen4-") ||
                model.startsWith("qwen3.7-") ||
                model.startsWith("qwen3.8-") ||
                model.startsWith("kimi-") ||
                "deepseek" in model
        ProviderSourceTypes.DEEPSEEK -> true
        ProviderSourceTypes.VOLCENGINE -> model.startsWith("doubao-seed-") || "deepseek" in model
        ProviderSourceTypes.ZHIPU ->
            model.startsWith("glm-5") ||
                model.startsWith("glm-4.7") ||
                model.startsWith("glm-4.6") ||
                model.startsWith("glm-4.5")
        ProviderSourceTypes.HUNYUAN -> model == "hy4" || model.startsWith("hy4-") || "deepseek" in model
        ProviderSourceTypes.MOONSHOT -> model.startsWith("kimi-")
        ProviderSourceTypes.MIMO -> model.startsWith("mimo-v2.5") || model.startsWith("mimo-v2.6")
        ProviderSourceTypes.MINIMAX ->
            model.startsWith("minimax-m4") || model.startsWith("minimax-m3.1") || "deepseek" in model
        ProviderSourceTypes.STEPFUN ->
            model == "step-5-preview" ||
                model == "step-3.7-flash" ||
                model.startsWith("step-3.5-flash-2603")
        ProviderSourceTypes.OPENROUTER -> true
        else -> false
    }
}
