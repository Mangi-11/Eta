package io.github.mangi.eta.data.provider

import io.github.mangi.eta.data.model.AsrProvider
import io.github.mangi.eta.data.model.DoubaoSpeechConfig
import io.github.mangi.eta.data.model.OpenAiCompatibleTtsConfig
import io.github.mangi.eta.data.model.QwenSpeechConfig
import io.github.mangi.eta.data.model.SpeechSettings
import io.github.mangi.eta.data.model.TtsProvider
import org.junit.Assert.*
import org.junit.Test

class SpeechModelCatalogTest {
    @Test fun doubaoGenerationSwitchReconcilesPresetVoicesAndPreservesCustomVoices() {
        val v2Default = SpeechSettings(
            tts = TtsProvider.DOUBAO,
            doubaoTts = DoubaoSpeechConfig(resourceId = SpeechModelCatalog.DEFAULT_DOUBAO_TTS_RESOURCE_ID),
            doubaoVoice = "zh_female_vv_uranus_bigtts",
        )
        val switchedToV3 = SpeechModelCatalog.applyTtsModel(
            settings = v2Default,
            modelId = SpeechModelCatalog.DOUBAO_TTS_3_MODEL_ID,
            subModelId = "",
        )
        assertEquals(SpeechModelCatalog.DOUBAO_TTS_3_MODEL_ID, switchedToV3.doubaoTts.resourceId)
        assertEquals("https://voice.cn-beijing.volces.com", switchedToV3.doubaoTts.baseUrl)
        assertEquals("multi_female_tuanzi_v3_uranus_bigtts", switchedToV3.doubaoVoice)
        val resolvedV3 = SpeechModelCatalog.resolveTts(switchedToV3)
        assertEquals(SpeechVoiceCatalog.GROUP_DOUBAO_V3, resolvedV3.voiceGroup)
        assertFalse(resolvedV3.capabilities.usesResourceId)
        assertFalse(resolvedV3.capabilities.supportsSubModel)

        val switchedBackToV2 = SpeechModelCatalog.applyTtsModel(
            settings = switchedToV3,
            modelId = SpeechModelCatalog.DEFAULT_DOUBAO_TTS_RESOURCE_ID,
            subModelId = "",
        )
        assertEquals("https://openspeech.bytedance.com", switchedBackToV2.doubaoTts.baseUrl)
        assertEquals("zh_female_vv_uranus_bigtts", switchedBackToV2.doubaoVoice)

        val v2Xiaohe = v2Default.copy(doubaoVoice = "zh_female_xiaohe_uranus_bigtts")
        val v3Xiaohe = SpeechModelCatalog.applyTtsModel(v2Xiaohe, SpeechModelCatalog.DOUBAO_TTS_3_MODEL_ID)
        assertEquals("multi_female_xiaohe_taiwan_v3_uranus_bigtts", v3Xiaohe.doubaoVoice)
        assertEquals(
            "zh_female_xiaohe_uranus_bigtts",
            SpeechModelCatalog.applyTtsModel(v3Xiaohe, SpeechModelCatalog.DEFAULT_DOUBAO_TTS_RESOURCE_ID).doubaoVoice,
        )

        val legacyPersistedV3 = SpeechSettings(
            tts = TtsProvider.DOUBAO,
            doubaoTts = DoubaoSpeechConfig(
                baseUrl = "https://openspeech.bytedance.com",
                resourceId = SpeechModelCatalog.DOUBAO_TTS_3_LEGACY_RESOURCE_ID,
            ),
            doubaoVoice = "multi_female_vv_v3_uranus_bigtts",
        )
        val normalizedLegacy = SpeechModelCatalog.resolveTts(legacyPersistedV3)
        assertEquals(SpeechModelCatalog.DOUBAO_TTS_3_MODEL_ID, normalizedLegacy.modelId)
        assertEquals(SpeechVoiceCatalog.GROUP_DOUBAO_V3, normalizedLegacy.voiceGroup)
        assertEquals("multi_female_tuanzi_v3_uranus_bigtts", SpeechModelCatalog.voiceFor(legacyPersistedV3, TtsProvider.DOUBAO))
        assertEquals("https://voice.cn-beijing.volces.com", legacyPersistedV3.doubaoTts.resolvedTtsBaseUrl(isV3 = true))

        val customProxy = v2Default.copy(
            doubaoTts = DoubaoSpeechConfig(baseUrl = "https://voice.ap-southeast-1.bytepluses.com"),
        )
        val customProxyV3 = SpeechModelCatalog.applyTtsModel(customProxy, SpeechModelCatalog.DOUBAO_TTS_3_MODEL_ID)
        assertEquals("https://voice.ap-southeast-1.bytepluses.com", customProxyV3.doubaoTts.baseUrl)

        val switchedToIcl = SpeechModelCatalog.applyTtsModel(
            settings = v2Default,
            modelId = SpeechModelCatalog.DOUBAO_TTS_ICL_2_RESOURCE_ID,
            subModelId = "",
        )
        assertEquals(SpeechVoiceCatalog.GROUP_DOUBAO_ICL, SpeechModelCatalog.resolveTts(switchedToIcl).voiceGroup)
        assertEquals("", switchedToIcl.doubaoVoice)

        val withCustomVoice = v2Default.copy(doubaoVoice = "S_my_cloned_voice_01")
        val customToV3 = SpeechModelCatalog.applyTtsModel(
            settings = withCustomVoice,
            modelId = SpeechModelCatalog.DOUBAO_TTS_3_MODEL_ID,
        )
        assertEquals("S_my_cloned_voice_01", customToV3.doubaoVoice)
        val customToIcl = SpeechModelCatalog.applyTtsModel(
            settings = withCustomVoice,
            modelId = SpeechModelCatalog.DOUBAO_TTS_ICL_2_RESOURCE_ID,
        )
        assertEquals("S_my_cloned_voice_01", customToIcl.doubaoVoice)
    }

    @Test fun qwenTtsPairsBuiltinRealtimeModelsAndDoesNotHijackCustomHttpModels() {
        val defaultResolved = SpeechModelCatalog.resolveTts(SpeechSettings(tts = TtsProvider.QWEN))
        assertEquals(SpeechModelCatalog.DEFAULT_QWEN_TTS_MODEL, defaultResolved.modelId)
        assertEquals(SpeechModelCatalog.DEFAULT_QWEN_TTS_STREAM_MODEL, defaultResolved.streamModelId)
        assertTrue(defaultResolved.capabilities.supportsSessionStream)

        val instructResolved = SpeechModelCatalog.resolveTts(
            SpeechSettings(
                tts = TtsProvider.QWEN,
                qwenTts = QwenSpeechConfig(model = SpeechModelCatalog.QWEN_TTS_INSTRUCT_MODEL),
            ),
        )
        assertEquals(SpeechModelCatalog.QWEN_TTS_INSTRUCT_STREAM_MODEL, instructResolved.streamModelId)
        assertTrue(instructResolved.capabilities.supportsSessionStream)

        val customHttpOnly = SpeechModelCatalog.resolveTts(
            SpeechSettings(
                tts = TtsProvider.QWEN,
                qwenTts = QwenSpeechConfig(model = "qwen4-tts-flash"),
            ),
        )
        assertEquals("qwen4-tts-flash", customHttpOnly.modelId)
        assertNull(customHttpOnly.streamModelId)
        assertFalse(customHttpOnly.capabilities.supportsSessionStream)

        val customWithStream = SpeechModelCatalog.resolveTts(
            SpeechSettings(
                tts = TtsProvider.QWEN,
                qwenTts = QwenSpeechConfig(model = "qwen4-tts-flash", streamModel = "qwen4-tts-flash-realtime"),
            ),
        )
        assertEquals("qwen4-tts-flash-realtime", customWithStream.streamModelId)
        assertTrue(customWithStream.capabilities.supportsSessionStream)
    }

    @Test fun qwenAsrModesStoreIndependentModelsWithoutClobbering() {
        var settings = SpeechSettings(asr = AsrProvider.QWEN_REALTIME)
        settings = SpeechModelCatalog.applyAsrModel(settings, "qwen4-asr-realtime")
        settings = settings.copy(asr = AsrProvider.QWEN_FLASH)
        assertEquals(SpeechModelCatalog.DEFAULT_QWEN_ASR_FLASH_MODEL, SpeechModelCatalog.resolveAsr(settings).modelId)
        settings = SpeechModelCatalog.applyAsrModel(settings, "qwen4-asr-flash")
        settings = settings.copy(asr = AsrProvider.QWEN_FILE)
        assertEquals(SpeechModelCatalog.DEFAULT_QWEN_ASR_FILE_MODEL, SpeechModelCatalog.resolveAsr(settings).modelId)
        settings = SpeechModelCatalog.applyAsrModel(settings, "qwen4-asr-filetrans")

        assertEquals(
            "qwen4-asr-realtime",
            SpeechModelCatalog.resolveAsr(settings.copy(asr = AsrProvider.QWEN_REALTIME)).modelId,
        )
        assertEquals(
            "qwen4-asr-flash",
            SpeechModelCatalog.resolveAsr(settings.copy(asr = AsrProvider.QWEN_FLASH)).modelId,
        )
        assertEquals(
            "qwen4-asr-filetrans",
            SpeechModelCatalog.resolveAsr(settings.copy(asr = AsrProvider.QWEN_FILE)).modelId,
        )
    }

    @Test fun openAiTtsCapabilitiesDistinguishSteerableAndClassicModels() {
        val miniTts = SpeechModelCatalog.resolveTts(
            SpeechSettings(
                tts = TtsProvider.OPENAI_COMPATIBLE,
                openaiTts = OpenAiCompatibleTtsConfig(model = "gpt-4o-mini-tts"),
            ),
        )
        assertTrue(miniTts.capabilities.supportsStyle)
        assertTrue(miniTts.capabilities.supportsSpeed)

        val classicTts1 = SpeechModelCatalog.resolveTts(
            SpeechSettings(
                tts = TtsProvider.OPENAI_COMPATIBLE,
                openaiTts = OpenAiCompatibleTtsConfig(model = "tts-1"),
            ),
        )
        assertFalse(classicTts1.capabilities.supportsStyle)
        assertTrue(classicTts1.capabilities.supportsSpeed)

        val customGateway = SpeechModelCatalog.resolveTts(
            SpeechSettings(
                tts = TtsProvider.OPENAI_COMPATIBLE,
                openaiTts = OpenAiCompatibleTtsConfig(model = "custom-tts-v2"),
            ),
        )
        assertTrue(customGateway.capabilities.supportsStyle)
        assertTrue(customGateway.capabilities.supportsSpeed)
    }
}
