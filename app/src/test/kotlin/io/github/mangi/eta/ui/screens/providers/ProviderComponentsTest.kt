package io.github.mangi.eta.ui.screens.providers

import androidx.compose.runtime.saveable.SaverScope
import io.github.mangi.eta.R
import io.github.mangi.eta.data.model.AnthropicProviderSetting
import io.github.mangi.eta.data.model.ApiProtocol
import io.github.mangi.eta.data.model.CustomProviderSetting
import io.github.mangi.eta.data.model.GeminiProviderSetting
import io.github.mangi.eta.data.model.Model
import io.github.mangi.eta.data.model.OpenAiCompatibleProviderSetting
import io.github.mangi.eta.data.model.OpenAiEndpointMode
import io.github.mangi.eta.data.model.ProviderAuthModes
import io.github.mangi.eta.data.model.ProviderSourceTypes
import io.github.mangi.eta.data.provider.BuiltinProviders
import io.github.mangi.eta.data.provider.ProviderConnectionProfile
import io.github.mangi.eta.data.provider.effectiveProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderComponentsTest {
    @Test
    fun providerDraftSaverPreservesUnsavedConfiguration() {
        val draft = ProviderConfigDraft(
            headers = listOf(ProviderHeaderDraft(header = io.github.mangi.eta.data.model.CustomHeader("User-Agent", "test-client"))),
            customBodyJson = """{"temperature": 0.5}""",
            name = "临时提供商",
            baseUrl = "https://api.example.com/v1",
            apiKey = "temporary-key",
            systemPrompt = "临时提示词",
            isEnabled = false,
            protocol = ApiProtocol.OPENAI_RESPONSES,
            hostedWebSearchEnabled = true,
            anthropicVersion = "2023-06-01",
            authMode = ProviderAuthModes.OPENAI_CHATGPT,
        )

        val saved = with(ProviderConfigDraftSaver) {
            SaverScope { true }.save(draft)
        }

        assertEquals(draft, ProviderConfigDraftSaver.restore(requireNotNull(saved)))
    }

    @Test
    fun providerDraftRoundTripsAndClearsCustomBody() {
        val provider = CustomProviderSetting(
            id = "custom-body-provider",
            name = "自定义中转",
            baseUrl = "https://relay.example.test/v1",
            apiKey = "test-key",
        )
        val draft = ProviderConfigDraft.from(provider).copy(
            customBodyJson = """{"thinking":{"type":"enabled"},"temperature":0.4}""",
        )

        val updated = draft.toProvider(provider)
        assertEquals(listOf("thinking", "temperature"), updated.customBody.map { it.key })

        val reloaded = ProviderConfigDraft.from(updated)
        assertEquals(updated.customBody, reloaded.toProvider(updated).customBody)

        val cleared = reloaded.copy(customBodyJson = "   ").toProvider(updated)
        assertTrue(cleared.customBody.isEmpty())
    }

    @Test
    fun oauthDraftCannotChangeOfficialDestinationOrProtocol() {
        val provider = requireNotNull(BuiltinProviders.providerById(BuiltinProviders.OPENAI_ID))
        val draft = ProviderConfigDraft.from(provider).copy(
            authMode = ProviderAuthModes.OPENAI_CHATGPT,
            baseUrl = "https://untrusted.example/v1",
            protocol = ApiProtocol.OPENAI_CHAT_COMPLETIONS,
        )

        val updated = draft.toProvider(provider)

        assertEquals(ProviderConnectionProfile.OPENAI_CODEX.baseUrl, updated.baseUrl)
        assertEquals(ProviderAuthModes.OPENAI_CHATGPT, updated.authMode)
        assertEquals(ApiProtocol.OPENAI_RESPONSES, ProviderConfigDraft.from(updated).protocol)
        assertEquals("OpenAI Responses", updated.effectiveProtocol().listLabel)
    }

    @Test
    fun subscriptionDraftUsesCurrentConnectionProfileForLegacySettings() {
        for (profile in ProviderConnectionProfile.entries) {
            val providers = listOf(
                OpenAiCompatibleProviderSetting(
                    id = "legacy-built-in", name = "订阅", baseUrl = "https://old.example/v1",
                    authMode = profile.authMode, endpointMode = OpenAiEndpointMode.CHAT_COMPLETIONS,
                    hostedWebSearchEnabled = true,
                ),
                CustomProviderSetting(
                    id = "legacy-custom", name = "订阅副本", baseUrl = "https://old.example/v1",
                    authMode = profile.authMode, endpointMode = OpenAiEndpointMode.CHAT_COMPLETIONS,
                    hostedWebSearchEnabled = true,
                ),
            )

            for (provider in providers) {
                val draft = ProviderConfigDraft.from(provider)

                assertEquals(profile.baseUrl, draft.baseUrl)
                assertEquals(ApiProtocol.OPENAI_RESPONSES, draft.protocol)
                assertEquals(true, draft.hostedWebSearchEnabled)
                assertEquals(provider.authMode, draft.authMode)
            }
        }
    }

    @Test
    fun returningFromSubscriptionToApiKeyUsesTheApiEndpointAndProtocol() {
        val accounts = mapOf(
            BuiltinProviders.XAI_ID to ProviderAuthModes.XAI_GROK,
            BuiltinProviders.OPENAI_ID to ProviderAuthModes.OPENAI_CHATGPT,
        )
        for ((providerId, authMode) in accounts) {
            val provider = requireNotNull(BuiltinProviders.providerById(providerId))
            val original = ProviderConfigDraft.from(provider)
            val subscription = original.withAuthMode(authMode, provider).toProvider(provider)

            val apiDraft = ProviderConfigDraft.from(subscription).withAuthMode(ProviderAuthModes.API_KEY, subscription)

            assertEquals(original.baseUrl, apiDraft.baseUrl)
            assertEquals(original.protocol, apiDraft.protocol)
            assertEquals(ProviderAuthModes.API_KEY, apiDraft.authMode)
        }
    }

    @Test
    fun switchingBackBeforeSavingPreservesCustomApiConfiguration() {
        val provider = CustomProviderSetting(
            id = "custom-xai", name = "自定义", baseUrl = "https://gateway.example/v1",
            endpointMode = OpenAiEndpointMode.CHAT_COMPLETIONS,
        )
        val original = ProviderConfigDraft.from(provider)

        val restored = original.withAuthMode(ProviderAuthModes.XAI_GROK, provider)
            .withAuthMode(ProviderAuthModes.API_KEY, provider)

        assertEquals(original, restored)
    }

    @Test
    fun validatesOptionalPositiveContextWindowOverride() {
        assertEquals("Context window must be a positive integer", contextWindowInputError(""))
        assertEquals(null, contextWindowInputError(" 256000 "))
        assertEquals("Context window must be a positive integer", contextWindowInputError("0"))
        assertEquals("Context window must be a positive integer", contextWindowInputError("999999999999"))
    }

    @Test
    fun knownSourcesMapToDistinctBrandLogos() {
        val expected = mapOf(
            ProviderSourceTypes.OPENAI to R.drawable.provider_logo_openai,
            ProviderSourceTypes.XAI to R.drawable.model_logo_grok,
            ProviderSourceTypes.ANTHROPIC to R.drawable.provider_logo_anthropic,
            ProviderSourceTypes.BAILIAN to R.drawable.provider_logo_bailian,
            ProviderSourceTypes.DEEPSEEK to R.drawable.provider_logo_deepseek,
            ProviderSourceTypes.VOLCENGINE to R.drawable.model_logo_doubao,
            ProviderSourceTypes.ZHIPU to R.drawable.model_logo_zai,
            ProviderSourceTypes.HUNYUAN to R.drawable.model_logo_hunyuan,
            ProviderSourceTypes.MOONSHOT to R.drawable.provider_logo_kimi,
            ProviderSourceTypes.MIMO to R.drawable.provider_logo_mimo,
            ProviderSourceTypes.MINIMAX to R.drawable.provider_logo_minimax,
            ProviderSourceTypes.STEPFUN to R.drawable.provider_logo_stepfun,
            ProviderSourceTypes.SILICONFLOW to R.drawable.provider_logo_siliconflow,
            ProviderSourceTypes.OPENROUTER to R.drawable.provider_logo_openrouter,
        )

        expected.forEach { (sourceType, logo) ->
            assertEquals(logo, providerBrandLogoRes(sourceType))
        }
        assertEquals(expected.size, expected.values.toSet().size)
    }

    @Test
    fun everyBuiltInProviderHasABrandLogo() {
        val logos = BuiltinProviders.PROVIDERS.map(::providerBrandLogoRes)

        assertEquals(BuiltinProviders.PROVIDERS.size, logos.filterNotNull().size)
        assertEquals(BuiltinProviders.PROVIDERS.size, logos.filterNotNull().toSet().size)
    }

    @Test
    fun customProviderUsesRecognizedBaseUrlAndUnknownSourceFallsBack() {
        val recognized = CustomProviderSetting(
            id = "custom-deepseek",
            name = "DeepSeek 副本",
            baseUrl = "https://api.deepseek.com/v1",
        )
        val unknown = CustomProviderSetting(
            id = "custom-unknown",
            name = "自定义",
            baseUrl = "https://api.example.com/v1",
        )

        assertEquals(R.drawable.provider_logo_deepseek, providerBrandLogoRes(recognized))
        assertNull(providerBrandLogoRes(unknown))
    }

    @Test
    fun displayBrandLogoDoesNotMaskThirdPartyGatewaysAsOfficialProtocolVendors() {
        val anthropicProxy = AnthropicProviderSetting(
            id = "custom-msg-proxy",
            name = "Relay",
            baseUrl = "https://relay.example.com/v1",
            sourceType = ProviderSourceTypes.ANTHROPIC,
        )
        val deepseekAnthropic = AnthropicProviderSetting(
            id = "custom-ds-msg",
            name = "DeepSeek Messages",
            baseUrl = "https://api.deepseek.com/anthropic",
            sourceType = ProviderSourceTypes.ANTHROPIC,
        )
        val geminiProxy = GeminiProviderSetting(
            id = "custom-gemini-proxy",
            name = "Gemini Relay",
            baseUrl = "https://relay.example.com/v1beta",
            sourceType = ProviderSourceTypes.GEMINI,
        )
        val builtInAnthropic = requireNotNull(BuiltinProviders.providerById(BuiltinProviders.ANTHROPIC_ID))

        assertNull(providerDisplayBrandLogoRes(anthropicProxy))
        assertNull(providerDisplayBrandLogoRes(geminiProxy))
        assertEquals(R.drawable.provider_logo_deepseek, providerDisplayBrandLogoRes(deepseekAnthropic))
        assertEquals(R.drawable.provider_logo_anthropic, providerDisplayBrandLogoRes(builtInAnthropic))
    }

    @Test
    fun switchingProtocolConvertsProviderSettingAndPreservesIdentity() {
        val builtIn = requireNotNull(BuiltinProviders.providerById(BuiltinProviders.DEEPSEEK_ID))
        assertTrue(builtIn is AnthropicProviderSetting)
        val backToResponses = ProviderConfigDraft.from(builtIn)
            .withProtocol(ApiProtocol.OPENAI_RESPONSES, builtIn.id)
            .toProvider(builtIn)
        assertTrue(backToResponses is OpenAiCompatibleProviderSetting)
        assertEquals("https://api.deepseek.com", backToResponses.baseUrl)
        assertEquals(builtIn.id, backToResponses.id)
        assertTrue(backToResponses.isBuiltIn)
        assertEquals(ApiProtocol.OPENAI_RESPONSES, backToResponses.effectiveProtocol())

        val asMessages = ProviderConfigDraft.from(backToResponses)
            .withProtocol(ApiProtocol.ANTHROPIC_MESSAGES, builtIn.id)
            .toProvider(backToResponses)
        assertTrue(asMessages is AnthropicProviderSetting)
        assertEquals("https://api.deepseek.com/anthropic", asMessages.baseUrl)
        assertEquals(ApiProtocol.ANTHROPIC_MESSAGES, asMessages.effectiveProtocol())

        val customProxy = ProviderConfigDraft.from(builtIn)
            .copy(baseUrl = "https://proxy.example.com/anthropic")
            .withProtocol(ApiProtocol.OPENAI_CHAT_COMPLETIONS, builtIn.id)
        assertEquals("https://proxy.example.com/anthropic", customProxy.baseUrl)
    }

    @Test
    fun modelSearchSupportsCaseInsensitiveFuzzyTokensAcrossNameAndId() {
        val models = listOf(
            model(id = "1", modelId = "openai/gpt-5", displayName = "GPT 5", sortOrder = 2),
            model(id = "2", modelId = "deepseek/deepseek-v3", displayName = "DeepSeek V3", sortOrder = 1),
            model(
                id = "3",
                modelId = "liquid/lfm-2.5-2.6b:free",
                displayName = "LiquidAI: LFM2.5-2.6B (free)",
                sortOrder = 3,
            ),
        )

        assertEquals(listOf("1"), filterProviderModels(models, "  gPt  ").map { it.id })
        assertEquals(listOf("2"), filterProviderModels(models, "  DEEPSEEK-V3  ").map { it.id })
        assertEquals(listOf("2"), filterProviderModels(models, "deep v3").map { it.id })
        assertEquals(listOf("2"), filterProviderModels(models, "dsv3").map { it.id })
        assertEquals(listOf("2"), filterProviderModels(models, "deep___v3").map { it.id })
        assertEquals(listOf("3"), filterProviderModels(models, "liquid 2.6b").map { it.id })
        assertEquals(emptyList<Model>(), filterProviderModels(models, "3vds"))
    }

    @Test
    fun modelSearchKeepsSortOrderForBlankQueryAndReturnsEmptyForNoMatch() {
        val models = listOf(
            model(id = "later", modelId = "model-b", displayName = "Model B", sortOrder = 20),
            model(id = "first", modelId = "model-a", displayName = "Model A", sortOrder = 10),
        )

        assertEquals(listOf("first", "later"), filterProviderModels(models, "   ").map { it.id })
        assertEquals(listOf("first", "later"), filterProviderModels(models, "---").map { it.id })
        assertEquals(emptyList<Model>(), filterProviderModels(models, "missing"))
    }

    private fun model(
        id: String,
        modelId: String,
        displayName: String,
        sortOrder: Int,
    ) = Model(
        id = id,
        modelId = modelId,
        displayName = displayName,
        sortOrder = sortOrder,
    )
}
