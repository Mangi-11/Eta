package io.github.mangi.eta.data.provider

import io.github.mangi.eta.data.model.AnthropicProviderSetting
import io.github.mangi.eta.data.model.ApiProtocol
import io.github.mangi.eta.data.model.OpenAiCompatibleProviderSetting
import io.github.mangi.eta.data.model.OpenAiEndpointMode
import io.github.mangi.eta.data.model.ProviderSourceTypes
import io.github.mangi.eta.data.repository.ImageGenSettingsRepository
import io.github.mangi.eta.data.repository.WebToolsSettingsRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BuiltinProvidersTest {
    @Test
    fun builtInsKeepStablePresetMetadataWithoutInliningModels() {
        val providers = BuiltinProviders.PROVIDERS.associateBy { it.id }

        assertTrue(providers[BuiltinProviders.OPENAI_ID] is OpenAiCompatibleProviderSetting)
        assertTrue(providers[BuiltinProviders.ANTHROPIC_ID] is AnthropicProviderSetting)
        assertEquals(0, providers.getValue(BuiltinProviders.OPENAI_ID).models.size)
        assertEquals(
            OpenAiEndpointMode.RESPONSES,
            (providers.getValue(BuiltinProviders.OPENAI_ID) as OpenAiCompatibleProviderSetting).endpointMode,
        )
        assertEquals(false, providers.getValue(BuiltinProviders.OPENAI_ID).hostedWebSearchEnabled)
        assertEquals(0, providers.getValue(BuiltinProviders.BAILIAN_ID).models.size)
        assertEquals(0, providers.getValue(BuiltinProviders.MIMO_ID).models.size)
        assertEquals(0, providers.getValue(BuiltinProviders.MINIMAX_ID).models.size)
        assertEquals(0, providers.getValue(BuiltinProviders.STEPFUN_ID).models.size)
        assertTrue(providers[BuiltinProviders.DEEPSEEK_ID] is AnthropicProviderSetting)
        assertEquals("https://api.deepseek.com/anthropic", providers.getValue(BuiltinProviders.DEEPSEEK_ID).baseUrl)
        assertTrue(providers[BuiltinProviders.KIMI_ID] is AnthropicProviderSetting)
        assertEquals("https://api.moonshot.cn/anthropic", providers.getValue(BuiltinProviders.KIMI_ID).baseUrl)
        assertTrue(providers[BuiltinProviders.MINIMAX_ID] is AnthropicProviderSetting)
        assertEquals("https://api.minimaxi.com/anthropic", providers.getValue(BuiltinProviders.MINIMAX_ID).baseUrl)
        assertEquals(ProviderSourceTypes.BAILIAN, providers.getValue(BuiltinProviders.BAILIAN_ID).sourceType)
        assertEquals(ProviderSourceTypes.MOONSHOT, providers.getValue(BuiltinProviders.KIMI_ID).sourceType)
        assertEquals(ProviderSourceTypes.MIMO, providers.getValue(BuiltinProviders.MIMO_ID).sourceType)
        assertEquals(ProviderSourceTypes.MINIMAX, providers.getValue(BuiltinProviders.MINIMAX_ID).sourceType)
        assertEquals(ProviderSourceTypes.STEPFUN, providers.getValue(BuiltinProviders.STEPFUN_ID).sourceType)
        assertEquals("https://api.x.ai/v1", providers.getValue(BuiltinProviders.XAI_ID).baseUrl)
        assertEquals(
            OpenAiEndpointMode.RESPONSES,
            (providers.getValue(BuiltinProviders.XAI_ID) as OpenAiCompatibleProviderSetting).endpointMode,
        )
        assertEquals(ProviderSourceTypes.XAI, providers.getValue(BuiltinProviders.XAI_ID).sourceType)
        assertEquals(
            listOf(ApiProtocol.ANTHROPIC_MESSAGES, ApiProtocol.OPENAI_RESPONSES, ApiProtocol.OPENAI_CHAT_COMPLETIONS),
            ApiProtocol.UNIVERSAL,
        )
        assertEquals(
            ApiProtocol.UNIVERSAL + ApiProtocol.GEMINI,
            ApiProtocol.entries,
        )
        assertEquals(
            "https://ark.cn-beijing.volces.com/api/v3",
            providers.getValue(BuiltinProviders.VOLCENGINE_ID).baseUrl,
        )
        assertEquals(
            OpenAiEndpointMode.RESPONSES,
            (providers.getValue(BuiltinProviders.VOLCENGINE_ID) as OpenAiCompatibleProviderSetting).endpointMode,
        )
        assertEquals("https://open.bigmodel.cn/api/v1", providers.getValue(BuiltinProviders.ZHIPU_ID).baseUrl)
        assertEquals(
            OpenAiEndpointMode.RESPONSES,
            (providers.getValue(BuiltinProviders.ZHIPU_ID) as OpenAiCompatibleProviderSetting).endpointMode,
        )
        assertEquals("https://tokenhub.tencentmaas.com/v1", providers.getValue(BuiltinProviders.HUNYUAN_ID).baseUrl)
        assertEquals(
            OpenAiEndpointMode.RESPONSES,
            (providers.getValue(BuiltinProviders.HUNYUAN_ID) as OpenAiCompatibleProviderSetting).endpointMode,
        )
        assertTrue(BuiltinProviders.SILICONFLOW_ID in providers)
        assertEquals((0 until BuiltinProviders.PROVIDERS.size).toList(), BuiltinProviders.PROVIDERS.map { it.sortOrder })
    }

    @Test
    fun xaiBrandingUsesExactOfficialHosts() {
        for (host in listOf("api.x.ai", "cli-chat-proxy.grok.com")) {
            assertEquals(ProviderSourceTypes.XAI, ProviderSourceRegistry.resolve(
                providerId = "custom", baseUrl = "https://$host/v1", providerType = "openai_compatible",
            ))
        }
        assertEquals(ProviderSourceTypes.CUSTOM, ProviderSourceRegistry.resolve(
            providerId = "custom", baseUrl = "https://api.x.ai.example.invalid/v1", providerType = "openai_compatible",
        ))
        assertEquals(ProviderSourceTypes.MISTRAL, ProviderSourceRegistry.resolve(
            providerId = "custom", baseUrl = "https://api.mistral.ai/v1", providerType = "openai_compatible",
        ))
    }

    @Test
    fun protocolUrlSwitchingAndFallbacksApplyOnlyToKnownOfficialDefaults() {
        assertEquals(
            "https://api.deepseek.com",
            BuiltinProviders.switchBaseUrlForProtocol(
                BuiltinProviders.DEEPSEEK_ID,
                "https://api.deepseek.com/anthropic",
                ApiProtocol.OPENAI_RESPONSES,
            ),
        )
        assertEquals(
            "https://dashscope.aliyuncs.com/apps/anthropic",
            BuiltinProviders.switchBaseUrlForProtocol(
                BuiltinProviders.BAILIAN_ID,
                "https://dashscope.aliyuncs.com/compatible-mode/v1",
                ApiProtocol.ANTHROPIC_MESSAGES,
            ),
        )
        assertEquals(
            "https://relay.example.com/v1",
            BuiltinProviders.switchBaseUrlForProtocol(
                BuiltinProviders.DEEPSEEK_ID,
                "https://relay.example.com/v1",
                ApiProtocol.ANTHROPIC_MESSAGES,
            ),
        )
        val deepSeek = BuiltinProviders.providerById(BuiltinProviders.DEEPSEEK_ID) as AnthropicProviderSetting
        assertEquals("https://api.deepseek.com", BuiltinProviders.openAiModelsFallbackBaseUrl(deepSeek))
        assertNull(BuiltinProviders.openAiModelsFallbackBaseUrl(deepSeek.copy(baseUrl = "https://relay.example.com/anthropic")))
        assertNull(BuiltinProviders.openAiModelsFallbackBaseUrl(deepSeek.copy(isBuiltIn = false)))

        assertEquals(
            "https://api.deepseek.com",
            WebToolsSettingsRepository.normalizeDeepSeekBaseUrl("https://api.deepseek.com/anthropic/"),
        )
        assertEquals(
            "https://api.deepseek.com",
            WebToolsSettingsRepository.normalizeDeepSeekBaseUrl("https://api.deepseek.com/anthropic/v1"),
        )
        assertEquals(
            "https://ws.cn-beijing.maas.aliyuncs.com",
            ImageGenSettingsRepository.normalizeDashScopeEndpoint(
                "https://ws.cn-beijing.maas.aliyuncs.com/apps/anthropic",
                "https://dashscope.aliyuncs.com",
            ),
        )
        assertEquals(
            "https://api.siliconflow.cn/v1",
            ImageGenSettingsRepository.normalizeSiliconFlowEndpoint(
                "https://api.siliconflow.cn",
                "https://api.siliconflow.cn/v1",
            ),
        )
    }
}
