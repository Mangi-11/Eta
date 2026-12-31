package io.github.mangi.eta.data.provider

import io.github.mangi.eta.data.model.ModelSource
import io.github.mangi.eta.data.model.Model
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class OfficialModelCatalogTest {
    @Test
    fun catalogWindowAppliesByDefaultAndYieldsToUserOverride() {
        val model = OfficialModelCatalog.modelsForProvider(BuiltinProviders.providerById(BuiltinProviders.DEEPSEEK_ID)!!).first()
        assertTrue(model.contextWindow!! > 0)
        assertNull(model.contextWindowOverride)
        assertEquals(model.contextWindow, model.effectiveContextWindow)
        assertEquals(64_000, model.copy(contextWindowOverride = 64_000).effectiveContextWindow)
    }

    @Test
    fun openAiPresetsHaveTheDocumentedWindowConfiguredForRuntime() {
        val models = OfficialModelCatalog.modelsForProvider(BuiltinProviders.providerById(BuiltinProviders.OPENAI_ID)!!)
        assertEquals(
            setOf("gpt-6.3-astra", "gpt-6.2-sol", "gpt-6.1-terra"),
            models.mapTo(mutableSetOf()) { it.modelId },
        )
        models.forEach { model ->
            assertEquals(1_050_000, model.contextWindow)
            assertEquals(1_050_000, model.effectiveContextWindow)
            assertEquals(64_000, model.copy(contextWindowOverride = 64_000).effectiveContextWindow)
        }
    }

    @Test
    fun revisionOnlyOffersNewModelsAndEveryModelIdIsUnique() {
        BuiltinProviders.PROVIDERS.forEach { provider ->
            val models = OfficialModelCatalog.modelsForProvider(provider)
            val added = OfficialModelCatalog.modelsAddedSince(provider, revision = 0)

            assertEquals(models.size, models.map { it.modelId.lowercase() }.toSet().size)
            assertEquals(models.indices.toList(), models.map { it.sortOrder })
            assertTrue(models.all { it.source == ModelSource.CATALOG })
            assertTrue(added.all { addition -> models.any { it.modelId == addition.modelId } })
            assertTrue(OfficialModelCatalog.modelsAddedSince(provider, OfficialModelCatalog.CURRENT_REVISION).isEmpty())
        }
    }

    @Test
    fun newPresetsUseCurrentPlatformIdsAndCapabilities() {
        fun models(providerId: String) = OfficialModelCatalog.modelsForProvider(
            BuiltinProviders.providerById(providerId)!!
        ).associateBy { it.modelId }

        assertEquals(setOf("gpt-6.3-astra", "gpt-6.2-sol", "gpt-6.1-terra"), models(BuiltinProviders.OPENAI_ID).keys)
        assertEquals(1_050_000, models(BuiltinProviders.OPENAI_ID).getValue("gpt-6.3-astra").contextWindow)
        assertEquals(1_050_000, models(BuiltinProviders.OPENAI_ID).getValue("gpt-6.2-sol").contextWindow)
        assertEquals(
            setOf("claude-fable-5-2", "claude-opus-5-6", "claude-sonnet-5-6"),
            models(BuiltinProviders.ANTHROPIC_ID).keys,
        )
        assertTrue(models(BuiltinProviders.ANTHROPIC_ID).getValue("claude-opus-5-6").supportsTools)
        assertTrue(models(BuiltinProviders.XAI_ID).isEmpty())
        assertEquals(setOf("qwen4-max", "deepseek-v4.1-flash-1214"), models(BuiltinProviders.BAILIAN_ID).keys)
        assertTrue(models(BuiltinProviders.BAILIAN_ID).getValue("qwen4-max").supportsVision)
        assertTrue(models(BuiltinProviders.BAILIAN_ID).getValue("deepseek-v4.1-flash-1214").supportsVision)
        assertEquals(
            setOf("doubao-seed-2-2-turbo-261215", "deepseek-v4-1-flash-261214"),
            models(BuiltinProviders.VOLCENGINE_ID).keys,
        )
        assertEquals(setOf("deepseek-flash"), models(BuiltinProviders.DEEPSEEK_ID).keys)
        assertTrue(models(BuiltinProviders.DEEPSEEK_ID).getValue("deepseek-flash").supportsVision)
        assertEquals(setOf("kimi-k3.1-pro", "kimi-k3.2-flash"), models(BuiltinProviders.KIMI_ID).keys)
        assertEquals(setOf("mimo-v2.6-pro", "mimo-v2.6-flash"), models(BuiltinProviders.MIMO_ID).keys)
        assertTrue("audio" in models(BuiltinProviders.MIMO_ID).getValue("mimo-v2.6-pro").inputModalities)
        assertEquals(setOf("MiniMax-M4", "MiniMax-M3.1-Flash", "DeepSeek-Flash"), models(BuiltinProviders.MINIMAX_ID).keys)
        assertTrue("video" in models(BuiltinProviders.MINIMAX_ID).getValue("MiniMax-M4").inputModalities)
        assertEquals(setOf("step-5-preview"), models(BuiltinProviders.STEPFUN_ID).keys)
        assertEquals(1_000_000, models(BuiltinProviders.STEPFUN_ID).getValue("step-5-preview").contextWindow)
        assertEquals(setOf("glm-5.4", "glm-5.3-flash"), models(BuiltinProviders.ZHIPU_ID).keys)
        assertEquals(setOf("hy4", "hy4-flash", "deepseek/deepseek-v4.1-flash-1214"), models(BuiltinProviders.HUNYUAN_ID).keys)
        assertEquals("Hunyuan 4.1 Flash", models(BuiltinProviders.HUNYUAN_ID).getValue("hy4-flash").displayName)
    }
}
