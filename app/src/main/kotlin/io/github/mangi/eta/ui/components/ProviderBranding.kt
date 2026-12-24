package io.github.mangi.eta.ui.components

import androidx.annotation.DrawableRes
import io.github.mangi.eta.R
import io.github.mangi.eta.data.model.ProviderSetting
import io.github.mangi.eta.data.model.ProviderSourceTypes
import io.github.mangi.eta.data.provider.ProviderSourceRegistry

@DrawableRes
internal fun providerBrandLogoRes(provider: ProviderSetting): Int? =
    providerBrandLogoRes(ProviderSourceRegistry.resolve(provider))

@DrawableRes
internal fun providerBrandLogoRes(sourceType: String): Int? =
    when (ProviderSourceRegistry.normalize(sourceType)) {
        ProviderSourceTypes.OPENAI -> R.drawable.provider_logo_openai
        ProviderSourceTypes.XAI -> R.drawable.model_logo_grok
        ProviderSourceTypes.GEMINI -> R.drawable.model_logo_gemini
        ProviderSourceTypes.ANTHROPIC -> R.drawable.provider_logo_anthropic
        ProviderSourceTypes.BAILIAN -> R.drawable.provider_logo_bailian
        ProviderSourceTypes.DEEPSEEK -> R.drawable.provider_logo_deepseek
        ProviderSourceTypes.VOLCENGINE -> R.drawable.model_logo_doubao
        ProviderSourceTypes.ZHIPU -> R.drawable.model_logo_zai
        ProviderSourceTypes.HUNYUAN -> R.drawable.model_logo_hunyuan
        ProviderSourceTypes.MOONSHOT -> R.drawable.provider_logo_kimi
        ProviderSourceTypes.MIMO -> R.drawable.provider_logo_mimo
        ProviderSourceTypes.MINIMAX -> R.drawable.provider_logo_minimax
        ProviderSourceTypes.STEPFUN -> R.drawable.provider_logo_stepfun
        ProviderSourceTypes.SILICONFLOW -> R.drawable.provider_logo_siliconflow
        ProviderSourceTypes.OPENROUTER -> R.drawable.provider_logo_openrouter
        ProviderSourceTypes.MAGPIE -> R.drawable.provider_logo_magpie
        else -> null
    }

@DrawableRes
internal fun modelBrandLogoRes(modelId: String): Int? {
    val normalized = modelId.trim().lowercase()
    if (normalized.isEmpty()) return null
    return MODEL_BRAND_RULES.firstOrNull { it.pattern.containsMatchIn(normalized) }?.logo
}

/**
 * 优先按 `modelId` 识别模型原厂图标；当平台使用不透明内部代号（如 `qoder/jmodel`、`ep-xxx`）时，
 * 回退解析 `displayName`，最后才回退到提供商图标（如路由组 `group/...` 展示 Magpie 图标）。
 */
@DrawableRes
internal fun modelOrProviderBrandLogoRes(
    modelId: String?,
    sourceType: String?,
    displayName: String? = null,
): Int? =
    modelId?.let(::modelBrandLogoRes)
        ?: displayName?.let(::modelBrandLogoRes)
        ?: sourceType?.let(::providerBrandLogoRes)

private data class ModelBrandRule(
    @param:DrawableRes val logo: Int,
    val pattern: Regex,
)

private const val LEFT_BOUNDARY = "(?:^|[/_:.\\s(\\[-])"
private const val RIGHT_BOUNDARY = "(?:$|[/_:.\\s)\\]-]|\\d)"

private val MODEL_BRAND_RULES = listOf(
    // DeepSeek 优先于 Qwen/Meta，避免 deepseek-r1-distill-qwen / llama 被蒸馏底座抢占。
    ModelBrandRule(R.drawable.provider_logo_deepseek, modelFamilyPattern("deepseek")),
    ModelBrandRule(
        logo = R.drawable.provider_logo_openai,
        pattern = Regex(
            "$LEFT_BOUNDARY(?:(?:gpt|chatgpt|codex)$RIGHT_BOUNDARY|o[1-9](?:$|[/_:.\\s)\\]-]))",
        ),
    ),
    ModelBrandRule(
        logo = R.drawable.model_logo_claude,
        pattern = Regex(
            "$LEFT_BOUNDARY(?:claude$RIGHT_BOUNDARY|(?:opus|sonnet|haiku|fable|mythos)[-_.\\s]?\\d)",
        ),
    ),
    ModelBrandRule(R.drawable.provider_logo_kimi, modelFamilyPattern("kimi", "moonshot")),
    ModelBrandRule(R.drawable.model_logo_qwen, modelFamilyPattern("qwen", "qwq", "qvq")),
    ModelBrandRule(R.drawable.provider_logo_mimo, modelFamilyPattern("mimo")),
    ModelBrandRule(R.drawable.provider_logo_minimax, modelFamilyPattern("minimax", "abab")),
    ModelBrandRule(
        logo = R.drawable.provider_logo_stepfun,
        pattern = Regex(
            "$LEFT_BOUNDARY(?:(?:stepfun|stepaudio)$RIGHT_BOUNDARY|step[-_.\\s]?\\d)",
        ),
    ),
    // 智谱 GLM 4 代及以后（含 GLM-5/6/… 与 zai-glm）统一使用 Z.ai 图标，更早代与 ChatGLM 保留旧标。
    ModelBrandRule(
        logo = R.drawable.model_logo_zai,
        pattern = Regex(
            "$LEFT_BOUNDARY(?:glm[-_.\\s]?[4-9]\\d*(?:v)?(?:$|[/_:.\\s)\\]-])|zai[-_.\\s]?glm$RIGHT_BOUNDARY|z\\.ai(?:$|[/_:.\\s)\\]-]))",
        ),
    ),
    ModelBrandRule(R.drawable.model_logo_chatglm, modelFamilyPattern("glm", "chatglm")),
    ModelBrandRule(R.drawable.model_logo_gemini, modelFamilyPattern("gemini")),
    ModelBrandRule(R.drawable.model_logo_gemma, modelFamilyPattern("gemma")),
    ModelBrandRule(R.drawable.model_logo_grok, modelFamilyPattern("grok")),
    ModelBrandRule(
        logo = R.drawable.model_logo_meta,
        pattern = Regex("$LEFT_BOUNDARY(?:llama$RIGHT_BOUNDARY|muse[-_.\\s]?spark$RIGHT_BOUNDARY)"),
    ),
    ModelBrandRule(
        logo = R.drawable.model_logo_mistral,
        pattern = modelFamilyPattern(
            "mistral",
            "mixtral",
            "codestral",
            "devstral",
            "magistral",
            "pixtral",
            "ministral",
            "voxtral",
        ),
    ),
    ModelBrandRule(
        logo = R.drawable.model_logo_doubao,
        pattern = Regex(
            "$LEFT_BOUNDARY(?:doubao$RIGHT_BOUNDARY|seed[-_.\\s]?(?:\\d|(?:pro|lite|mini|flash|code|coder|thinking|vision|evolving|character)(?:$|[/_:.\\s)\\]-])))",
        ),
    ),
    // 腾讯混元：兼容 hunyuan 全称与 4 代官方简称 Hy4 / hy4flash，严格限定数字后缀避免误伤 hydrogen/hybrid。
    ModelBrandRule(
        logo = R.drawable.model_logo_hunyuan,
        pattern = Regex(
            "$LEFT_BOUNDARY(?:hunyuan$RIGHT_BOUNDARY|hy[-_.\\s]?\\d+(?:\\.\\d+)?(?:$|[/_:.\\s)\\]-]|flash|pro|lite|mini|turbo|max|preview|vision|standard|large))",
        ),
    ),
    ModelBrandRule(R.drawable.model_logo_yi, modelFamilyPattern("yi")),
)

private fun modelFamilyPattern(vararg names: String): Regex {
    val alternatives = names.joinToString("|") { Regex.escape(it) }
    return Regex("$LEFT_BOUNDARY(?:$alternatives)$RIGHT_BOUNDARY")
}
