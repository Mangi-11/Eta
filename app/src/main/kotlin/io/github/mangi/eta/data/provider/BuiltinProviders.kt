package io.github.mangi.eta.data.provider

import androidx.annotation.StringRes
import io.github.mangi.eta.R
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.data.model.AnthropicProviderSetting
import io.github.mangi.eta.data.model.GeminiProviderSetting
import io.github.mangi.eta.data.model.OpenAiCompatibleProviderSetting
import io.github.mangi.eta.data.model.OpenAiEndpointMode
import io.github.mangi.eta.data.model.ProviderSetting
import io.github.mangi.eta.data.model.ProviderSourceTypes

internal object BuiltinProviders {
    const val DEFAULT_SYSTEM_PROMPT =
        "你是 Eta，运行在 Android 设备上的 AI 助手。你可以回答问题、与用户交流，也可以通过当前可用的工具了解设备情况并执行操作。" +
            "回答使用用户的语言，简洁、直接、自然。"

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
        ),
        OpenAiCompatibleProviderSetting(
            id = DEEPSEEK_ID,
            name = "DeepSeek",
            baseUrl = "https://api.deepseek.com",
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
        OpenAiCompatibleProviderSetting(
            id = KIMI_ID,
            name = "Kimi",
            baseUrl = "https://api.moonshot.cn/v1",
            sourceType = ProviderSourceTypes.MOONSHOT,
            isBuiltIn = true,
            sortOrder = 9,
            systemPrompt = DEFAULT_SYSTEM_PROMPT,
        ),
        OpenAiCompatibleProviderSetting(
            id = MINIMAX_ID,
            name = "MiniMax",
            baseUrl = "https://api.minimaxi.com/v1",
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

    private val BAILIAN_DEFAULT_NAMES = setOf("阿里百炼", "阿里百煉", "Alibaba Bailian")
    private val VOLCENGINE_DEFAULT_NAMES = setOf("火山方舟", "Volcengine Ark")
    private val ZHIPU_DEFAULT_NAMES = setOf("智谱 AI", "智譜 AI", "Zhipu AI")
    private val HUNYUAN_DEFAULT_NAMES = setOf("腾讯混元", "騰訊混元", "Tencent Hunyuan")
    private val SILICONFLOW_DEFAULT_NAMES = setOf("硅基流动", "矽基流動", "SiliconFlow")

    fun providerById(id: String): ProviderSetting? =
        PROVIDERS.firstOrNull { it.id == id }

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
