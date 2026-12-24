package io.github.mangi.eta.data.provider

import io.github.mangi.eta.agent.magpie.MagpieGatewayHost
import io.github.mangi.eta.data.model.ProviderSetting
import io.github.mangi.eta.data.model.ProviderSourceTypes
import io.github.mangi.eta.data.model.ProviderTypes
import io.github.mangi.eta.data.model.runtimeProviderType
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal object ProviderSourceRegistry {
    private val knownSourceTypes = setOf(
        ProviderSourceTypes.CUSTOM,
        ProviderSourceTypes.OPENAI,
        ProviderSourceTypes.XAI,
        ProviderSourceTypes.ANTHROPIC,
        ProviderSourceTypes.GEMINI,
        ProviderSourceTypes.BAILIAN,
        ProviderSourceTypes.DEEPSEEK,
        ProviderSourceTypes.VOLCENGINE,
        ProviderSourceTypes.ZHIPU,
        ProviderSourceTypes.HUNYUAN,
        ProviderSourceTypes.MOONSHOT,
        ProviderSourceTypes.MIMO,
        ProviderSourceTypes.MINIMAX,
        ProviderSourceTypes.STEPFUN,
        ProviderSourceTypes.SILICONFLOW,
        ProviderSourceTypes.OPENROUTER,
        ProviderSourceTypes.MISTRAL,
        ProviderSourceTypes.MAGPIE,
    )

    fun normalize(sourceType: String?): String {
        val normalized = sourceType?.trim()?.lowercase().orEmpty()
        return normalized.takeIf { it in knownSourceTypes } ?: ProviderSourceTypes.CUSTOM
    }

    fun resolve(provider: ProviderSetting): String =
        ProviderConnectionProfile.forAuthMode(provider.authMode)?.sourceType ?: resolve(
            providerId = provider.id,
            sourceType = provider.sourceType,
            baseUrl = provider.baseUrl,
            providerType = provider.runtimeProviderType,
        )

    fun resolve(
        providerId: String?,
        sourceType: String? = null,
        baseUrl: String?,
        providerType: String,
    ): String {
        if (providerType == ProviderTypes.GEMINI) return ProviderSourceTypes.GEMINI
        val normalized = normalize(sourceType)
        if (normalized != ProviderSourceTypes.CUSTOM) {
            return normalized
        }
        sourceTypeFromProviderId(providerId)?.let { return it }
        sourceTypeFromBaseUrl(baseUrl)?.let { return it }
        if (providerType == ProviderTypes.ANTHROPIC) {
            return ProviderSourceTypes.ANTHROPIC
        }
        return ProviderSourceTypes.CUSTOM
    }

    /** 仅依据账号绑定、内置身份与域名识别品牌来源，不按协议类型把第三方兼容网关伪装为原厂。 */
    fun resolveExplicitBrand(provider: ProviderSetting): String? {
        ProviderConnectionProfile.forAuthMode(provider.authMode)?.let { return it.sourceType }
        sourceTypeFromProviderId(provider.id)?.let { return it }
        sourceTypeFromBaseUrl(provider.baseUrl)?.let { return it }
        if (isOfficialGeminiHost(provider.baseUrl)) {
            return ProviderSourceTypes.GEMINI
        }
        if (provider.isBuiltIn) {
            return normalize(provider.sourceType).takeIf { it != ProviderSourceTypes.CUSTOM }
        }
        return null
    }

    private fun isOfficialGeminiHost(baseUrl: String?): Boolean {
        val host = baseUrl?.trim()?.toHttpUrlOrNull()?.host ?: return false
        return host == "generativelanguage.googleapis.com" ||
            host == "aiplatform.googleapis.com" ||
            host.endsWith("-aiplatform.googleapis.com") ||
            host in setOf("aiplatform.us.rep.googleapis.com", "aiplatform.eu.rep.googleapis.com")
    }

    private fun sourceTypeFromProviderId(providerId: String?): String? =
        when (providerId) {
            BuiltinProviders.OPENAI_ID -> ProviderSourceTypes.OPENAI
            BuiltinProviders.XAI_ID -> ProviderSourceTypes.XAI
            BuiltinProviders.GEMINI_ID -> ProviderSourceTypes.GEMINI
            BuiltinProviders.ANTHROPIC_ID -> ProviderSourceTypes.ANTHROPIC
            BuiltinProviders.BAILIAN_ID -> ProviderSourceTypes.BAILIAN
            BuiltinProviders.DEEPSEEK_ID -> ProviderSourceTypes.DEEPSEEK
            BuiltinProviders.VOLCENGINE_ID -> ProviderSourceTypes.VOLCENGINE
            BuiltinProviders.ZHIPU_ID -> ProviderSourceTypes.ZHIPU
            BuiltinProviders.HUNYUAN_ID -> ProviderSourceTypes.HUNYUAN
            BuiltinProviders.KIMI_ID -> ProviderSourceTypes.MOONSHOT
            BuiltinProviders.MIMO_ID -> ProviderSourceTypes.MIMO
            BuiltinProviders.MINIMAX_ID -> ProviderSourceTypes.MINIMAX
            BuiltinProviders.STEPFUN_ID -> ProviderSourceTypes.STEPFUN
            BuiltinProviders.SILICONFLOW_ID -> ProviderSourceTypes.SILICONFLOW
            BuiltinProviders.OPENROUTER_ID -> ProviderSourceTypes.OPENROUTER
            MagpieGatewayHost.LOCAL_PROVIDER_ID -> ProviderSourceTypes.MAGPIE
            else -> null
        }

    private fun sourceTypeFromBaseUrl(baseUrl: String?): String? {
        val httpUrl = baseUrl?.trim()?.toHttpUrlOrNull() ?: return null
        return when {
            httpUrl.host == "api.openai.com" -> ProviderSourceTypes.OPENAI
            httpUrl.host == "api.x.ai" || httpUrl.host == "cli-chat-proxy.grok.com" -> ProviderSourceTypes.XAI
            httpUrl.host == "api.anthropic.com" -> ProviderSourceTypes.ANTHROPIC
            httpUrl.host == "api.deepseek.com" -> ProviderSourceTypes.DEEPSEEK
            httpUrl.host.startsWith("ark.") && httpUrl.host.endsWith(".volces.com") -> ProviderSourceTypes.VOLCENGINE
            httpUrl.host == "open.bigmodel.cn" || httpUrl.host == "api.z.ai" -> ProviderSourceTypes.ZHIPU
            httpUrl.host == "tokenhub.tencentmaas.com" ||
                httpUrl.host == "tokenhub-intl.tencentmaas.com" ||
                httpUrl.host == "api.hunyuan.cloud.tencent.com" -> ProviderSourceTypes.HUNYUAN
            httpUrl.host == "api.moonshot.cn" || httpUrl.host == "api.moonshot.ai" ||
                httpUrl.host == "api.kimi.com" || httpUrl.host == "api.kimi.ai" -> ProviderSourceTypes.MOONSHOT
            httpUrl.host == "api.xiaomimimo.com" -> ProviderSourceTypes.MIMO
            httpUrl.host == "api.minimax.io" || httpUrl.host == "api.minimax.cn" ||
                httpUrl.host == "api.minimaxi.com" -> ProviderSourceTypes.MINIMAX
            httpUrl.host == "api.stepfun.com" -> ProviderSourceTypes.STEPFUN
            httpUrl.host == "dashscope.aliyuncs.com" -> ProviderSourceTypes.BAILIAN
            httpUrl.host.endsWith(".maas.aliyuncs.com") -> ProviderSourceTypes.BAILIAN
            httpUrl.host == "api.siliconflow.cn" -> ProviderSourceTypes.SILICONFLOW
            httpUrl.host == "openrouter.ai" -> ProviderSourceTypes.OPENROUTER
            httpUrl.host == "api.mistral.ai" -> ProviderSourceTypes.MISTRAL
            MagpieGatewayHost.isLocalMagpieEndpoint(httpUrl) -> ProviderSourceTypes.MAGPIE
            else -> null
        }
    }
}
