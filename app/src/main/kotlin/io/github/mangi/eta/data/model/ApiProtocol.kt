package io.github.mangi.eta.data.model

/** 模型请求的线协议，与服务商品牌、凭据及内置身份解耦。 */
internal enum class ApiProtocol(
    val wireId: String,
    val runtimeProviderType: String,
    val openAiEndpointMode: String = OpenAiEndpointMode.CHAT_COMPLETIONS,
    val geminiEndpointMode: String = GeminiEndpointMode.AI_STUDIO,
    val displayName: String,
    val listLabel: String,
    val shortLabel: String,
    val placeholderBaseUrl: String,
) {
    ANTHROPIC_MESSAGES(
        wireId = "anthropic_messages",
        runtimeProviderType = ProviderTypes.ANTHROPIC,
        displayName = "Anthropic Messages",
        listLabel = "Anthropic Messages",
        shortLabel = "Messages",
        placeholderBaseUrl = "https://api.example.com/v1",
    ),
    OPENAI_RESPONSES(
        wireId = "openai_responses",
        runtimeProviderType = ProviderTypes.OPENAI_COMPATIBLE,
        openAiEndpointMode = OpenAiEndpointMode.RESPONSES,
        displayName = "OpenAI Responses",
        listLabel = "OpenAI Responses",
        shortLabel = "Responses",
        placeholderBaseUrl = "https://api.example.com/v1",
    ),
    OPENAI_CHAT_COMPLETIONS(
        wireId = "openai_chat_completions",
        runtimeProviderType = ProviderTypes.OPENAI_COMPATIBLE,
        openAiEndpointMode = OpenAiEndpointMode.CHAT_COMPLETIONS,
        displayName = "OpenAI Chat Completions",
        listLabel = "OpenAI Chat",
        shortLabel = "Chat",
        placeholderBaseUrl = "https://api.example.com/v1",
    ),
    GEMINI_INTERACTIONS(
        wireId = "gemini_interactions",
        runtimeProviderType = ProviderTypes.GEMINI,
        geminiEndpointMode = GeminiEndpointMode.AI_STUDIO,
        displayName = "Gemini Interactions",
        listLabel = "Gemini Interactions",
        shortLabel = "Gemini Interactions",
        placeholderBaseUrl = GeminiProviderSetting.DEFAULT_BASE_URL,
    ),
    GEMINI_VERTEX_AI(
        wireId = "gemini_vertex_ai",
        runtimeProviderType = ProviderTypes.GEMINI,
        geminiEndpointMode = GeminiEndpointMode.VERTEX_AI,
        displayName = "Google Cloud Vertex AI",
        listLabel = "Vertex AI",
        shortLabel = "Vertex AI",
        placeholderBaseUrl = GeminiProviderSetting.DEFAULT_VERTEX_BASE_URL,
    );

    val isOpenAi: Boolean
        get() = this == OPENAI_RESPONSES || this == OPENAI_CHAT_COMPLETIONS

    val isAnthropic: Boolean
        get() = this == ANTHROPIC_MESSAGES

    val isGemini: Boolean
        get() = this == GEMINI_INTERACTIONS || this == GEMINI_VERTEX_AI

    val isVertexAi: Boolean
        get() = this == GEMINI_VERTEX_AI

    val supportsHostedWebSearch: Boolean
        get() = this == OPENAI_RESPONSES || this == GEMINI_INTERACTIONS

    companion object {
        /** 跨厂商通用的三大协议，主流协议在前，经典 Chat 协议作为兼容项保留。 */
        val UNIVERSAL: List<ApiProtocol> = listOf(
            ANTHROPIC_MESSAGES,
            OPENAI_RESPONSES,
            OPENAI_CHAT_COMPLETIONS,
        )

        val GEMINI: List<ApiProtocol> = listOf(
            GEMINI_INTERACTIONS,
            GEMINI_VERTEX_AI,
        )

        fun fromWire(value: String?): ApiProtocol? {
            val normalized = value?.trim()?.lowercase().orEmpty()
            if (normalized.isEmpty()) return null
            return entries.firstOrNull { it.wireId == normalized }
        }

        /** 单模型级协议覆写仅开放跨厂商通用的三大协议，避免与 Gemini 平台鉴权及校验语义耦合。 */
        fun normalizeOverride(value: String?): ApiProtocol? =
            fromWire(value)?.takeIf { it in UNIVERSAL }

        fun fromStorage(
            providerType: String,
            openAiEndpointMode: String = OpenAiEndpointMode.CHAT_COMPLETIONS,
            geminiEndpointMode: String = GeminiEndpointMode.AI_STUDIO,
        ): ApiProtocol = when (providerType) {
            ProviderTypes.ANTHROPIC -> ANTHROPIC_MESSAGES
            ProviderTypes.GEMINI -> if (GeminiEndpointMode.normalize(geminiEndpointMode) == GeminiEndpointMode.VERTEX_AI) {
                GEMINI_VERTEX_AI
            } else {
                GEMINI_INTERACTIONS
            }
            else -> if (openAiEndpointMode == OpenAiEndpointMode.RESPONSES) {
                OPENAI_RESPONSES
            } else {
                OPENAI_CHAT_COMPLETIONS
            }
        }
    }
}

internal val ProviderSetting.configuredProtocol: ApiProtocol
    get() = when (this) {
        is AnthropicProviderSetting -> ApiProtocol.ANTHROPIC_MESSAGES
        is GeminiProviderSetting -> if (isVertexAi) ApiProtocol.GEMINI_VERTEX_AI else ApiProtocol.GEMINI_INTERACTIONS
        is OpenAiCompatibleProviderSetting -> ApiProtocol.fromStorage(ProviderTypes.OPENAI_COMPATIBLE, openAiEndpointMode = endpointMode)
        is CustomProviderSetting -> ApiProtocol.fromStorage(ProviderTypes.CUSTOM, openAiEndpointMode = endpointMode)
    }
