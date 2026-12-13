package io.github.mangi.eta.data.provider

import androidx.annotation.StringRes
import io.github.mangi.eta.R
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.data.model.AnthropicProviderSetting
import io.github.mangi.eta.data.model.ApiProtocol
import io.github.mangi.eta.data.model.GeminiProviderSetting
import io.github.mangi.eta.data.model.OpenAiCompatibleProviderSetting
import io.github.mangi.eta.data.model.OpenAiEndpointMode
import io.github.mangi.eta.data.model.ProviderSetting
import io.github.mangi.eta.data.model.ProviderSourceTypes
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal object BuiltinProviders {
    /** 留空时完全使用内置 Agent 系统提示词，避免与 `<identity>`、`<style>` 重复或冲突。 */
    const val DEFAULT_SYSTEM_PROMPT = ""

    /** 历史上预填进内置服务商的默认系统提示词，升级时自动清空，保留用户自行编写的内容。 */
    val LEGACY_DEFAULT_SYSTEM_PROMPTS = listOf(
        "你是运行在 Android 设备上的手机 Agent。回答要简洁、直接，并保留必要的操作上下文。",
        "你是 Eta，运行在 Android 设备上的 AI 助手。你可以回答问题、与用户交流，也可以通过当前可用的工具了解设备情况并执行操作。" +
            "回答使用用户的语言，简洁、直接、自然。",
    )

    const val OPENAI_ID = "builtin-openai"
    const val ANTHROPIC_ID = "builtin-anthropic"
    const val GEMINI_ID = "builtin-gemini"
    const val XAI_ID = "builtin-xai"
    const val DEEPSEEK_ID = "builtin-deepseek"
    const val BAILIAN_ID = "builtin-dashscope"
    const val VOLCENGINE_ID = "builtin-volcengine"
    const val ZHIPU_ID = "builtin-zhipu"
    const val HUNYUAN_ID = "builtin-hunyuan"
    const val KIMI_ID = "builtin-kimi"
    const val MINIMAX_ID = "builtin-minimax"
    const val MIMO_ID = "builtin-mimo"
    const val STEPFUN_ID = "builtin-stepfun"
    const val OPENROUTER_ID = "builtin-openrouter"
    const val SILICONFLOW_ID = "builtin-siliconflow"

    val PROVIDERS: List<ProviderSetting> = listOf(
        OpenAiCompatibleProviderSetting(
            id = OPENAI_ID,
            name = "OpenAI",
            baseUrl = "https://api.openai.com/v1",
            sourceType = ProviderSourceTypes.OPENAI,
            isBuiltIn = true,
            sortOrder = 0,
            systemPrompt = DEFAULT_SYSTEM_PROMPT,
            endpointMode = OpenAiEndpointMode.RESPONSES,
        ),
        AnthropicProviderSetting(
            id = ANTHROPIC_ID,
            name = "Anthropic",
            baseUrl = "https://api.anthropic.com",
            sourceType = ProviderSourceTypes.ANTHROPIC,
            isBuiltIn = true,
            sortOrder = 1,
            systemPrompt = DEFAULT_SYSTEM_PROMPT,
        ),
        GeminiProviderSetting(
            id = GEMINI_ID,
            name = "Gemini",
            isBuiltIn = true,
            sortOrder = 2,
            systemPrompt = DEFAULT_SYSTEM_PROMPT,
        ),
        OpenAiCompatibleProviderSetting(
            id = XAI_ID,
            name = "xAI",
            baseUrl = "https://api.x.ai/v1",
            sourceType = ProviderSourceTypes.XAI,
            isBuiltIn = true,
            sortOrder = 3,
            systemPrompt = DEFAULT_SYSTEM_PROMPT,
            endpointMode = OpenAiEndpointMode.RESPONSES,
        ),
        AnthropicProviderSetting(
            id = DEEPSEEK_ID,
            name = "DeepSeek",
            baseUrl = "https://api.deepseek.com/anthropic",
            sourceType = ProviderSourceTypes.DEEPSEEK,
            isBuiltIn = true,
            sortOrder = 4,
            systemPrompt = DEFAULT_SYSTEM_PROMPT,
        ),
        OpenAiCompatibleProviderSetting(
            id = BAILIAN_ID,
            name = "阿里百炼",
            baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
            sourceType = ProviderSourceTypes.BAILIAN,
            isBuiltIn = true,
            sortOrder = 5,
            systemPrompt = DEFAULT_SYSTEM_PROMPT,
        ),
        OpenAiCompatibleProviderSetting(
            id = VOLCENGINE_ID,
            name = "火山方舟",
            baseUrl = "https://ark.cn-beijing.volces.com/api/v3",
            sourceType = ProviderSourceTypes.VOLCENGINE,
            isBuiltIn = true,
            sortOrder = 6,
            systemPrompt = DEFAULT_SYSTEM_PROMPT,
            endpointMode = OpenAiEndpointMode.RESPONSES,
        ),
        OpenAiCompatibleProviderSetting(
            id = ZHIPU_ID,
            name = "智谱 AI",
            baseUrl = "https://open.bigmodel.cn/api/v1",
            sourceType = ProviderSourceTypes.ZHIPU,
            isBuiltIn = true,
            sortOrder = 7,
            systemPrompt = DEFAULT_SYSTEM_PROMPT,
            endpointMode = OpenAiEndpointMode.RESPONSES,
        ),
        OpenAiCompatibleProviderSetting(
            id = HUNYUAN_ID,
            name = "腾讯混元",
            baseUrl = "https://tokenhub.tencentmaas.com/v1",
            sourceType = ProviderSourceTypes.HUNYUAN,
            isBuiltIn = true,
            sortOrder = 8,
            systemPrompt = DEFAULT_SYSTEM_PROMPT,
            endpointMode = OpenAiEndpointMode.RESPONSES,
        ),
        AnthropicProviderSetting(
            id = KIMI_ID,
            name = "Kimi",
            baseUrl = "https://api.moonshot.cn/anthropic",
            sourceType = ProviderSourceTypes.MOONSHOT,
            isBuiltIn = true,
            sortOrder = 9,
            systemPrompt = DEFAULT_SYSTEM_PROMPT,
        ),
        AnthropicProviderSetting(
            id = MINIMAX_ID,
            name = "MiniMax",
            baseUrl = "https://api.minimaxi.com/anthropic",
            sourceType = ProviderSourceTypes.MINIMAX,
            isBuiltIn = true,
            sortOrder = 10,
            systemPrompt = DEFAULT_SYSTEM_PROMPT,
        ),
        OpenAiCompatibleProviderSetting(
            id = MIMO_ID,
            name = "MiMo",
            baseUrl = "https://api.xiaomimimo.com/v1",
            sourceType = ProviderSourceTypes.MIMO,
            isBuiltIn = true,
            sortOrder = 11,
            systemPrompt = DEFAULT_SYSTEM_PROMPT,
        ),
        OpenAiCompatibleProviderSetting(
            id = STEPFUN_ID,
            name = "StepFun",
            baseUrl = "https://api.stepfun.com/v1",
            sourceType = ProviderSourceTypes.STEPFUN,
            isBuiltIn = true,
            sortOrder = 12,
            systemPrompt = DEFAULT_SYSTEM_PROMPT,
        ),
        OpenAiCompatibleProviderSetting(
            id = OPENROUTER_ID,
            name = "OpenRouter",
            baseUrl = "https://openrouter.ai/api/v1",
            sourceType = ProviderSourceTypes.OPENROUTER,
            isBuiltIn = true,
            sortOrder = 13,
            systemPrompt = DEFAULT_SYSTEM_PROMPT,
        ),
        OpenAiCompatibleProviderSetting(
            id = SILICONFLOW_ID,
            name = "硅基流动",
            baseUrl = "https://api.siliconflow.cn/v1",
            sourceType = ProviderSourceTypes.SILICONFLOW,
            isBuiltIn = true,
            sortOrder = 14,
            systemPrompt = DEFAULT_SYSTEM_PROMPT,
        ),
    )

    private val PROTOCOL_BASE_URLS: Map<String, Map<ApiProtocol, String>> = mapOf(
        GEMINI_ID to mapOf(
            ApiProtocol.GEMINI_INTERACTIONS to GeminiProviderSetting.DEFAULT_BASE_URL,
            ApiProtocol.GEMINI_GENERATE_CONTENT to GeminiProviderSetting.DEFAULT_BASE_URL,
            ApiProtocol.GEMINI_VERTEX_AI to GeminiProviderSetting.DEFAULT_VERTEX_BASE_URL,
        ),
        DEEPSEEK_ID to mapOf(
            ApiProtocol.ANTHROPIC_MESSAGES to "https://api.deepseek.com/anthropic",
            ApiProtocol.OPENAI_RESPONSES to "https://api.deepseek.com",
            ApiProtocol.OPENAI_CHAT_COMPLETIONS to "https://api.deepseek.com",
        ),
        BAILIAN_ID to mapOf(
            ApiProtocol.ANTHROPIC_MESSAGES to "https://dashscope.aliyuncs.com/apps/anthropic",
            ApiProtocol.OPENAI_CHAT_COMPLETIONS to "https://dashscope.aliyuncs.com/compatible-mode/v1",
        ),
        ZHIPU_ID to mapOf(
            ApiProtocol.OPENAI_RESPONSES to "https://open.bigmodel.cn/api/v1",
            ApiProtocol.ANTHROPIC_MESSAGES to "https://open.bigmodel.cn/api/anthropic",
        ),
        KIMI_ID to mapOf(
            ApiProtocol.ANTHROPIC_MESSAGES to "https://api.moonshot.cn/anthropic",
            ApiProtocol.OPENAI_CHAT_COMPLETIONS to "https://api.moonshot.cn/v1",
        ),
        MINIMAX_ID to mapOf(
            ApiProtocol.ANTHROPIC_MESSAGES to "https://api.minimaxi.com/anthropic",
            ApiProtocol.OPENAI_CHAT_COMPLETIONS to "https://api.minimaxi.com/v1",
        ),
        MIMO_ID to mapOf(
            ApiProtocol.ANTHROPIC_MESSAGES to "https://api.xiaomimimo.com/anthropic",
            ApiProtocol.OPENAI_CHAT_COMPLETIONS to "https://api.xiaomimimo.com/v1",
        ),
        STEPFUN_ID to mapOf(
            ApiProtocol.ANTHROPIC_MESSAGES to "https://api.stepfun.com",
            ApiProtocol.OPENAI_CHAT_COMPLETIONS to "https://api.stepfun.com/v1",
        ),
        OPENROUTER_ID to mapOf(
            ApiProtocol.ANTHROPIC_MESSAGES to "https://openrouter.ai/api",
            ApiProtocol.OPENAI_CHAT_COMPLETIONS to "https://openrouter.ai/api/v1",
            ApiProtocol.OPENAI_RESPONSES to "https://openrouter.ai/api/v1",
        ),
        SILICONFLOW_ID to mapOf(
            ApiProtocol.ANTHROPIC_MESSAGES to "https://api.siliconflow.cn",
            ApiProtocol.OPENAI_CHAT_COMPLETIONS to "https://api.siliconflow.cn/v1",
        ),
    )

    private val BAILIAN_DEFAULT_NAMES = setOf("阿里百炼", "阿里百煉", "Alibaba Bailian")
    private val VOLCENGINE_DEFAULT_NAMES = setOf("火山方舟", "Volcengine Ark")
    private val ZHIPU_DEFAULT_NAMES = setOf("智谱 AI", "智譜 AI", "Zhipu AI")
    private val HUNYUAN_DEFAULT_NAMES = setOf("腾讯混元", "騰訊混元", "Tencent Hunyuan")
    private val SILICONFLOW_DEFAULT_NAMES = setOf("硅基流动", "矽基流動", "SiliconFlow")

    fun providerById(id: String): ProviderSetting? =
        PROVIDERS.firstOrNull { it.id == id }

    /**
     * 切换协议时仅当当前地址仍属于该内置提供商的已知官方默认地址，才替换为目标协议的官方按量地址；
     * 用户填写的自建中转、国际站域名、专属空间或套餐地址保持不变。
     */
    fun switchBaseUrlForProtocol(
        providerId: String?,
        currentBaseUrl: String,
        targetProtocol: ApiProtocol,
    ): String {
        val trimmed = currentBaseUrl.trim().trimEnd('/')
        val urls = providerId?.let(PROTOCOL_BASE_URLS::get) ?: if (targetProtocol.isGemini) {
            PROTOCOL_BASE_URLS.getValue(GEMINI_ID)
        } else {
            return currentBaseUrl
        }
        val target = urls[targetProtocol] ?: return currentBaseUrl
        val matchesKnownDefault = urls.values.any { it.trimEnd('/').equals(trimmed, ignoreCase = true) }
        return if (matchesKnownDefault) target else currentBaseUrl
    }

    /**
     * 部分内置厂商的 Anthropic 兼容路径仅实现 `/v1/messages`，查询 `/v1/models` 会返回 404。
     * 仅在配置严格匹配官方 Anthropic 地址且目标同主机时，返回对应的 OpenAI 兼容根地址用于目录回退。
     */
    fun openAiModelsFallbackBaseUrl(provider: AnthropicProviderSetting): String? {
        if (!provider.isBuiltIn) return null
        val urls = PROTOCOL_BASE_URLS[provider.id] ?: return null
        val officialAnthropic = urls[ApiProtocol.ANTHROPIC_MESSAGES]?.trimEnd('/') ?: return null
        val configured = provider.baseUrl.trim().trimEnd('/')
        if (!configured.equals(officialAnthropic, ignoreCase = true)) return null
        val fallback = urls[ApiProtocol.OPENAI_CHAT_COMPLETIONS]
            ?: urls[ApiProtocol.OPENAI_RESPONSES]
            ?: return null
        val configuredHost = configured.toHttpUrlOrNull()?.host ?: return null
        val fallbackHost = fallback.toHttpUrlOrNull()?.host ?: return null
        return fallback.takeIf { configuredHost.equals(fallbackHost, ignoreCase = true) }
    }

    /**
     * 仅当内置 Provider 名称仍为默认名称时返回对应多语言资源；用户手动改名后保留用户自定义名称。
     */
    @StringRes
    fun defaultNameRes(id: String, storedName: String): Int? {
        val trimmed = storedName.trim()
        return when (id) {
            BAILIAN_ID -> R.string.provider_i18n_builtin_bailian.takeIf { trimmed in BAILIAN_DEFAULT_NAMES }
            VOLCENGINE_ID -> R.string.provider_i18n_builtin_volcengine.takeIf { trimmed in VOLCENGINE_DEFAULT_NAMES }
            ZHIPU_ID -> R.string.provider_i18n_builtin_zhipu.takeIf { trimmed in ZHIPU_DEFAULT_NAMES }
            HUNYUAN_ID -> R.string.provider_i18n_builtin_hunyuan.takeIf { trimmed in HUNYUAN_DEFAULT_NAMES }
            SILICONFLOW_ID -> R.string.provider_i18n_builtin_siliconflow.takeIf { trimmed in SILICONFLOW_DEFAULT_NAMES }
            else -> null
        }
    }

    fun localizedDisplayName(id: String, storedName: String): String =
        defaultNameRes(id, storedName)?.let { AppStrings.get(it, storedName) } ?: storedName
}
