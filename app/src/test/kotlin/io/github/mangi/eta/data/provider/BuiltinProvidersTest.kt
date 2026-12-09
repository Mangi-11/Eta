package io.github.mangi.eta.data.provider

import io.github.mangi.eta.data.model.AnthropicProviderSetting
import io.github.mangi.eta.data.model.OpenAiCompatibleProviderSetting
import io.github.mangi.eta.data.model.OpenAiEndpointMode
import io.github.mangi.eta.data.model.ProviderSourceTypes
import org.junit.Assert.assertEquals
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
        assertEquals("https://api.moonshot.cn/v1", providers.getValue(BuiltinProviders.KIMI_ID).baseUrl)
        assertEquals(ProviderSourceTypes.BAILIAN, providers.getValue(BuiltinProviders.BAILIAN_ID).sourceType)
        assertEquals(ProviderSourceTypes.MOONSHOT, providers.getValue(BuiltinProviders.KIMI_ID).sourceType)
        assertEquals(ProviderSourceTypes.MIMO, providers.getValue(BuiltinProviders.MIMO_ID).sourceType)
        assertEquals(ProviderSourceTypes.MINIMAX, providers.getValue(BuiltinProviders.MINIMAX_ID).sourceType)
        assertEquals(ProviderSourceTypes.STEPFUN, providers.getValue(BuiltinProviders.STEPFUN_ID).sourceType)
        assertEquals("https://api.x.ai/v1", providers.getValue(BuiltinProviders.XAI_ID).baseUrl)
        assertEquals(ProviderSourceTypes.XAI, providers.getValue(BuiltinProviders.XAI_ID).sourceType)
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
    }
}
