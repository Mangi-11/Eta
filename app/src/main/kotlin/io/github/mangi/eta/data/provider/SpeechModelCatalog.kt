package io.github.mangi.eta.data.provider

import androidx.annotation.StringRes
import io.github.mangi.eta.R
import io.github.mangi.eta.data.model.AsrProvider
import io.github.mangi.eta.data.model.DEFAULT_GEMINI_TTS_MODEL_ID
import io.github.mangi.eta.data.model.DEFAULT_MIMO_ASR_MODEL_ID
import io.github.mangi.eta.data.model.DEFAULT_MIMO_TTS_MODEL_ID
import io.github.mangi.eta.data.model.DEFAULT_MINIMAX_TTS_MODEL_ID
import io.github.mangi.eta.data.model.DEFAULT_OPENAI_ASR_MODEL_ID
import io.github.mangi.eta.data.model.DEFAULT_OPENAI_TTS_MODEL_ID
import io.github.mangi.eta.data.model.SpeechSettings
import io.github.mangi.eta.data.model.TtsProvider

internal data class AsrCapabilities(
    val streaming: Boolean,
    val supportsModelSelection: Boolean,
    val usesResourceId: Boolean = false,
    val supportsSubModel: Boolean = false,
    val requiresOss: Boolean = false,
    val supportsQwenLanguage: Boolean = false,
    val supportsMimoLanguage: Boolean = false,
    val supportsOpenAiLanguage: Boolean = false,
)

internal data class AsrModelPreset(
    val id: String,
    val provider: AsrProvider,
    @param:StringRes val nameRes: Int,
    @param:StringRes val summaryRes: Int? = null,
    val subModelId: String? = null,
)

internal data class ResolvedAsrModel(
    val provider: AsrProvider,
    val preset: AsrModelPreset?,
    val modelId: String,
    val subModelId: String?,
    val capabilities: AsrCapabilities,
)

internal data class TtsCapabilities(
    val supportsModelSelection: Boolean,
    val supportsSessionStream: Boolean,
    val usesResourceId: Boolean = false,
    val supportsSubModel: Boolean = false,
    val supportsStreamModelOverride: Boolean = false,
    val supportsStyle: Boolean = false,
    val supportsSpeed: Boolean = false,
    val supportsFilterMarkdown: Boolean = false,
    val supportsAccountVoices: Boolean = false,
)

internal data class TtsModelPreset(
    val id: String,
    val provider: TtsProvider,
    @param:StringRes val nameRes: Int,
    @param:StringRes val summaryRes: Int? = null,
    val streamModelId: String? = null,
    val subModelId: String? = null,
    val voiceGroup: String,
    val capabilities: TtsCapabilities,
)

internal data class ResolvedTtsModel(
    val provider: TtsProvider,
    val preset: TtsModelPreset?,
    val modelId: String,
    val streamModelId: String?,
    val subModelId: String?,
    val voiceGroup: String,
    val capabilities: TtsCapabilities,
)

/**
 * 语音识别与播报的统一模型目录和能力事实源。
 * 协议驱动由 [AsrProvider]/[TtsProvider] 闭合维护，模型与资源标识以开放字符串配置，
 * 内置预设仅提供推荐路由、能力元数据与兼容音色分组，不限制用户填写新发布的同协议模型。
 */
internal object SpeechModelCatalog {
    const val DEFAULT_QWEN_ASR_REALTIME_MODEL = "qwen3-asr-flash-realtime"
    const val DEFAULT_QWEN_ASR_FLASH_MODEL = "qwen3-asr-flash"
    const val DEFAULT_QWEN_ASR_FILE_MODEL = "qwen3-asr-flash-filetrans"
    const val DEFAULT_DOUBAO_ASR_RESOURCE_ID = "volc.seedasr.sauc.duration"
    const val DOUBAO_ASR_CONCURRENT_RESOURCE_ID = "volc.seedasr.sauc.concurrent"
    const val DEFAULT_DOUBAO_ASR_MODEL_NAME = "bigmodel"

    const val DEFAULT_QWEN_TTS_MODEL = "qwen3-tts-flash"
    const val DEFAULT_QWEN_TTS_STREAM_MODEL = "qwen3-tts-flash-realtime"
    const val QWEN_TTS_INSTRUCT_MODEL = "qwen3-tts-instruct-flash"
    const val QWEN_TTS_INSTRUCT_STREAM_MODEL = "qwen3-tts-instruct-flash-realtime"

    const val DEFAULT_DOUBAO_TTS_RESOURCE_ID = "seed-tts-2.0"
    const val DOUBAO_TTS_3_MODEL_ID = "doubao-seed-tts-3.0"
    const val DOUBAO_TTS_3_LEGACY_RESOURCE_ID = "seed-tts-3.0"
    const val DOUBAO_TTS_ICL_2_RESOURCE_ID = "seed-icl-2.0"

    private val legacyGeminiModelMap = mapOf(
        "FLASH" to DEFAULT_GEMINI_TTS_MODEL_ID,
        "FLASH_LITE" to "gemini-3.8-flash-lite-tts",
    )

    private val legacyMiniMaxModelMap = mapOf(
        "TURBO" to DEFAULT_MINIMAX_TTS_MODEL_ID,
        "HD" to "speech-2.8-hd",
    )

    private val asrPresetsByProvider: Map<AsrProvider, List<AsrModelPreset>> = mapOf(
        AsrProvider.QWEN_REALTIME to listOf(
            AsrModelPreset(
                id = DEFAULT_QWEN_ASR_REALTIME_MODEL,
                provider = AsrProvider.QWEN_REALTIME,
                nameRes = R.string.speech_model_qwen_asr_realtime,
                summaryRes = R.string.speech_model_summary_realtime,
            ),
        ),
        AsrProvider.QWEN_FLASH to listOf(
            AsrModelPreset(
                id = DEFAULT_QWEN_ASR_FLASH_MODEL,
                provider = AsrProvider.QWEN_FLASH,
                nameRes = R.string.speech_model_qwen_asr_flash,
                summaryRes = R.string.speech_model_summary_short_audio,
            ),
        ),
        AsrProvider.QWEN_FILE to listOf(
            AsrModelPreset(
                id = DEFAULT_QWEN_ASR_FILE_MODEL,
                provider = AsrProvider.QWEN_FILE,
                nameRes = R.string.speech_model_qwen_asr_file,
                summaryRes = R.string.speech_model_summary_file_async,
            ),
        ),
        AsrProvider.DOUBAO to listOf(
            AsrModelPreset(
                id = DEFAULT_DOUBAO_ASR_RESOURCE_ID,
                provider = AsrProvider.DOUBAO,
                nameRes = R.string.speech_model_doubao_asr_duration,
                summaryRes = R.string.speech_model_summary_doubao_duration,
                subModelId = DEFAULT_DOUBAO_ASR_MODEL_NAME,
            ),
            AsrModelPreset(
                id = DOUBAO_ASR_CONCURRENT_RESOURCE_ID,
                provider = AsrProvider.DOUBAO,
                nameRes = R.string.speech_model_doubao_asr_concurrent,
                summaryRes = R.string.speech_model_summary_doubao_concurrent,
                subModelId = DEFAULT_DOUBAO_ASR_MODEL_NAME,
            ),
        ),
        AsrProvider.MIMO to listOf(
            AsrModelPreset(
                id = DEFAULT_MIMO_ASR_MODEL_ID,
                provider = AsrProvider.MIMO,
                nameRes = R.string.speech_model_mimo_asr_v25,
            ),
        ),
        AsrProvider.DEEPSEEK to emptyList(),
        AsrProvider.OPENAI_COMPATIBLE to listOf(
            AsrModelPreset(
                id = DEFAULT_OPENAI_ASR_MODEL_ID,
                provider = AsrProvider.OPENAI_COMPATIBLE,
                nameRes = R.string.speech_model_openai_asr_gpt_transcribe,
                summaryRes = R.string.speech_model_summary_recommended,
            ),
            AsrModelPreset(
                id = "gpt-4o-mini-transcribe",
                provider = AsrProvider.OPENAI_COMPATIBLE,
                nameRes = R.string.speech_model_openai_asr_gpt4o_mini,
                summaryRes = R.string.speech_model_summary_faster,
            ),
            AsrModelPreset(
                id = "whisper-1",
                provider = AsrProvider.OPENAI_COMPATIBLE,
                nameRes = R.string.speech_model_openai_asr_whisper1,
                summaryRes = R.string.speech_model_summary_compatible,
            ),
        ),
    )

    private val ttsPresetsByProvider: Map<TtsProvider, List<TtsModelPreset>> = mapOf(
        TtsProvider.NONE to emptyList(),
        TtsProvider.QWEN to listOf(
            TtsModelPreset(
                id = DEFAULT_QWEN_TTS_MODEL,
                provider = TtsProvider.QWEN,
                nameRes = R.string.speech_model_qwen_tts_flash,
                summaryRes = R.string.speech_model_summary_realtime_and_http,
                streamModelId = DEFAULT_QWEN_TTS_STREAM_MODEL,
                voiceGroup = SpeechVoiceCatalog.GROUP_QWEN,
                capabilities = TtsCapabilities(
                    supportsModelSelection = true,
                    supportsSessionStream = true,
                    supportsStreamModelOverride = true,
                ),
            ),
            TtsModelPreset(
                id = QWEN_TTS_INSTRUCT_MODEL,
                provider = TtsProvider.QWEN,
                nameRes = R.string.speech_model_qwen_tts_instruct_flash,
                summaryRes = R.string.speech_model_summary_instruct,
                streamModelId = QWEN_TTS_INSTRUCT_STREAM_MODEL,
                voiceGroup = SpeechVoiceCatalog.GROUP_QWEN,
                capabilities = TtsCapabilities(
                    supportsModelSelection = true,
                    supportsSessionStream = true,
                    supportsStreamModelOverride = true,
                ),
            ),
        ),
        TtsProvider.DOUBAO to listOf(
            TtsModelPreset(
                id = DEFAULT_DOUBAO_TTS_RESOURCE_ID,
                provider = TtsProvider.DOUBAO,
                nameRes = R.string.speech_model_doubao_tts_2,
                summaryRes = R.string.speech_model_summary_doubao_2,
                voiceGroup = SpeechVoiceCatalog.GROUP_DOUBAO_V2,
                capabilities = TtsCapabilities(
                    supportsModelSelection = true,
                    supportsSessionStream = true,
                    usesResourceId = true,
                    supportsSubModel = true,
                ),
            ),
            TtsModelPreset(
                id = DOUBAO_TTS_3_MODEL_ID,
                provider = TtsProvider.DOUBAO,
                nameRes = R.string.speech_model_doubao_tts_3,
                summaryRes = R.string.speech_model_summary_doubao_3,
                voiceGroup = SpeechVoiceCatalog.GROUP_DOUBAO_V3,
                capabilities = TtsCapabilities(
                    supportsModelSelection = true,
                    supportsSessionStream = true,
                    usesResourceId = false,
                    supportsSubModel = false,
                ),
            ),
            TtsModelPreset(
                id = DOUBAO_TTS_ICL_2_RESOURCE_ID,
                provider = TtsProvider.DOUBAO,
                nameRes = R.string.speech_model_doubao_tts_icl_2,
                summaryRes = R.string.speech_model_summary_doubao_icl,
                voiceGroup = SpeechVoiceCatalog.GROUP_DOUBAO_ICL,
                capabilities = TtsCapabilities(
                    supportsModelSelection = true,
                    supportsSessionStream = true,
                    usesResourceId = true,
                    supportsSubModel = true,
                ),
            ),
        ),
        TtsProvider.GEMINI to listOf(
            TtsModelPreset(
                id = DEFAULT_GEMINI_TTS_MODEL_ID,
                provider = TtsProvider.GEMINI,
                nameRes = R.string.speech_gemini_flash,
                voiceGroup = SpeechVoiceCatalog.GROUP_GEMINI,
                capabilities = TtsCapabilities(
                    supportsModelSelection = true,
                    supportsSessionStream = false,
                    supportsStyle = true,
                    supportsAccountVoices = true,
                ),
            ),
            TtsModelPreset(
                id = "gemini-3.8-flash-lite-tts",
                provider = TtsProvider.GEMINI,
                nameRes = R.string.speech_gemini_flash_lite,
                voiceGroup = SpeechVoiceCatalog.GROUP_GEMINI,
                capabilities = TtsCapabilities(
                    supportsModelSelection = true,
                    supportsSessionStream = false,
                    supportsStyle = true,
                    supportsAccountVoices = true,
                ),
            ),
        ),
        TtsProvider.MINIMAX to listOf(
            TtsModelPreset(
                id = DEFAULT_MINIMAX_TTS_MODEL_ID,
                provider = TtsProvider.MINIMAX,
                nameRes = R.string.speech_minimax_turbo,
                voiceGroup = SpeechVoiceCatalog.GROUP_MINIMAX,
                capabilities = TtsCapabilities(
                    supportsModelSelection = true,
                    supportsSessionStream = false,
                    supportsSpeed = true,
                    supportsAccountVoices = true,
                ),
            ),
            TtsModelPreset(
                id = "speech-2.8-hd",
                provider = TtsProvider.MINIMAX,
                nameRes = R.string.speech_minimax_hd,
                voiceGroup = SpeechVoiceCatalog.GROUP_MINIMAX,
                capabilities = TtsCapabilities(
                    supportsModelSelection = true,
                    supportsSessionStream = false,
                    supportsSpeed = true,
                    supportsAccountVoices = true,
                ),
            ),
            TtsModelPreset(
                id = "speech-2.6-turbo",
                provider = TtsProvider.MINIMAX,
                nameRes = R.string.speech_minimax_26_turbo,
                voiceGroup = SpeechVoiceCatalog.GROUP_MINIMAX,
                capabilities = TtsCapabilities(
                    supportsModelSelection = true,
                    supportsSessionStream = false,
                    supportsSpeed = true,
                    supportsAccountVoices = true,
                ),
            ),
            TtsModelPreset(
                id = "speech-2.6-hd",
                provider = TtsProvider.MINIMAX,
                nameRes = R.string.speech_minimax_26_hd,
                voiceGroup = SpeechVoiceCatalog.GROUP_MINIMAX,
                capabilities = TtsCapabilities(
                    supportsModelSelection = true,
                    supportsSessionStream = false,
                    supportsSpeed = true,
                    supportsAccountVoices = true,
                ),
            ),
        ),
        TtsProvider.MIMO to listOf(
            TtsModelPreset(
                id = DEFAULT_MIMO_TTS_MODEL_ID,
                provider = TtsProvider.MIMO,
                nameRes = R.string.speech_model_mimo_tts_v25,
                voiceGroup = SpeechVoiceCatalog.GROUP_MIMO,
                capabilities = TtsCapabilities(
                    supportsModelSelection = true,
                    supportsSessionStream = false,
                    supportsStyle = true,
                ),
            ),
        ),
        TtsProvider.DEEPSEEK to emptyList(),
        TtsProvider.OPENAI_COMPATIBLE to listOf(
            TtsModelPreset(
                id = DEFAULT_OPENAI_TTS_MODEL_ID,
                provider = TtsProvider.OPENAI_COMPATIBLE,
                nameRes = R.string.speech_model_openai_tts_gpt4o_mini,
                summaryRes = R.string.speech_model_summary_instruct,
                voiceGroup = SpeechVoiceCatalog.GROUP_OPENAI,
                capabilities = TtsCapabilities(
                    supportsModelSelection = true,
                    supportsSessionStream = false,
                    supportsStyle = true,
                    supportsSpeed = true,
                ),
            ),
            TtsModelPreset(
                id = "tts-1",
                provider = TtsProvider.OPENAI_COMPATIBLE,
                nameRes = R.string.speech_model_openai_tts_1,
                summaryRes = R.string.speech_model_summary_faster,
                voiceGroup = SpeechVoiceCatalog.GROUP_OPENAI,
                capabilities = TtsCapabilities(
                    supportsModelSelection = true,
                    supportsSessionStream = false,
                    supportsStyle = false,
                    supportsSpeed = true,
                ),
            ),
            TtsModelPreset(
                id = "tts-1-hd",
                provider = TtsProvider.OPENAI_COMPATIBLE,
                nameRes = R.string.speech_model_openai_tts_1_hd,
                summaryRes = R.string.speech_model_summary_quality,
                voiceGroup = SpeechVoiceCatalog.GROUP_OPENAI,
                capabilities = TtsCapabilities(
                    supportsModelSelection = true,
                    supportsSessionStream = false,
                    supportsStyle = false,
                    supportsSpeed = true,
                ),
            ),
        ),
    )

    fun asrPresets(provider: AsrProvider): List<AsrModelPreset> = asrPresetsByProvider[provider].orEmpty()

    fun ttsPresets(provider: TtsProvider): List<TtsModelPreset> = ttsPresetsByProvider[provider].orEmpty()

    fun asrCapabilities(provider: AsrProvider): AsrCapabilities = when (provider) {
        AsrProvider.QWEN_REALTIME -> AsrCapabilities(
            streaming = true,
            supportsModelSelection = true,
            supportsQwenLanguage = true,
        )
        AsrProvider.QWEN_FLASH -> AsrCapabilities(
            streaming = false,
            supportsModelSelection = true,
            supportsQwenLanguage = true,
        )
        AsrProvider.QWEN_FILE -> AsrCapabilities(
            streaming = false,
            supportsModelSelection = true,
            requiresOss = true,
            supportsQwenLanguage = true,
        )
        AsrProvider.DOUBAO -> AsrCapabilities(
            streaming = true,
            supportsModelSelection = true,
            usesResourceId = true,
            supportsSubModel = true,
        )
        AsrProvider.MIMO -> AsrCapabilities(
            streaming = false,
            supportsModelSelection = true,
            supportsMimoLanguage = true,
        )
        AsrProvider.DEEPSEEK -> AsrCapabilities(
            streaming = false,
            supportsModelSelection = false,
        )
        AsrProvider.OPENAI_COMPATIBLE -> AsrCapabilities(
            streaming = false,
            supportsModelSelection = true,
            supportsOpenAiLanguage = true,
        )
    }

    fun normalizeGeminiModelId(value: String): String {
        val trimmed = value.trim()
        return legacyGeminiModelMap[trimmed] ?: trimmed
    }

    fun normalizeMiniMaxModelId(value: String): String {
        val trimmed = value.trim()
        return legacyMiniMaxModelMap[trimmed] ?: trimmed
    }

    /** 兼容旧版落盘的 seed-tts-3.0 标识，统一归一化为官方 3.0 模型 ID。 */
    fun normalizeDoubaoTtsModelId(value: String): String {
        val trimmed = value.trim()
        return when {
            trimmed.isEmpty() -> DEFAULT_DOUBAO_TTS_RESOURCE_ID
            trimmed.equals(DOUBAO_TTS_3_LEGACY_RESOURCE_ID, ignoreCase = true) -> DOUBAO_TTS_3_MODEL_ID
            else -> trimmed
        }
    }

    /** 判断豆包播报模型是否走独立 3.0 协议（/api/v3/text-to-speech/{voice_id}/...，无 X-Api-Resource-Id）。 */
    fun isDoubaoTtsV3(modelId: String): Boolean {
        val normalized = normalizeDoubaoTtsModelId(modelId)
        return normalized.equals(DOUBAO_TTS_3_MODEL_ID, ignoreCase = true) ||
            normalized.startsWith("doubao-seed-tts-3", ignoreCase = true) ||
            normalized.startsWith("dola-seed-tts-3", ignoreCase = true)
    }

    fun resolveAsr(settings: SpeechSettings): ResolvedAsrModel {
        val capabilities = asrCapabilities(settings.asr)
        val presets = asrPresets(settings.asr)
        return when (settings.asr) {
            AsrProvider.QWEN_REALTIME -> {
                val id = settings.qwenAsr.model.trim().ifEmpty { DEFAULT_QWEN_ASR_REALTIME_MODEL }
                ResolvedAsrModel(settings.asr, presets.firstOrNull { it.id == id }, id, null, capabilities)
            }
            AsrProvider.QWEN_FLASH -> {
                val id = settings.qwenAsr.flashModel.trim().ifEmpty { DEFAULT_QWEN_ASR_FLASH_MODEL }
                ResolvedAsrModel(settings.asr, presets.firstOrNull { it.id == id }, id, null, capabilities)
            }
            AsrProvider.QWEN_FILE -> {
                val id = settings.qwenAsr.fileModel.trim().ifEmpty { DEFAULT_QWEN_ASR_FILE_MODEL }
                ResolvedAsrModel(settings.asr, presets.firstOrNull { it.id == id }, id, null, capabilities)
            }
            AsrProvider.DOUBAO -> {
                val id = settings.doubaoAsr.resourceId.trim().ifEmpty { DEFAULT_DOUBAO_ASR_RESOURCE_ID }
                val sub = settings.doubaoAsr.model.trim().ifEmpty { DEFAULT_DOUBAO_ASR_MODEL_NAME }
                ResolvedAsrModel(settings.asr, presets.firstOrNull { it.id == id }, id, sub, capabilities)
            }
            AsrProvider.MIMO -> {
                val id = settings.mimoAsr.model.trim()
                ResolvedAsrModel(settings.asr, presets.firstOrNull { it.id == id }, id, null, capabilities)
            }
            AsrProvider.DEEPSEEK -> ResolvedAsrModel(settings.asr, null, "", null, capabilities)
            AsrProvider.OPENAI_COMPATIBLE -> {
                val id = settings.openaiAsr.model.trim()
                ResolvedAsrModel(settings.asr, presets.firstOrNull { it.id == id }, id, null, capabilities)
            }
        }
    }

    fun resolveTts(settings: SpeechSettings): ResolvedTtsModel {
        val presets = ttsPresets(settings.tts)
        return when (settings.tts) {
            TtsProvider.NONE -> ResolvedTtsModel(
                provider = TtsProvider.NONE,
                preset = null,
                modelId = "",
                streamModelId = null,
                subModelId = null,
                voiceGroup = "",
                capabilities = TtsCapabilities(supportsModelSelection = false, supportsSessionStream = false),
            )
            TtsProvider.QWEN -> {
                val id = settings.qwenTts.model.trim().ifEmpty { DEFAULT_QWEN_TTS_MODEL }
                val preset = presets.firstOrNull { it.id == id }
                val explicitStream = settings.qwenTts.streamModel.trim()
                // 自定义非 realtime 模型不盲目连回旧版 qwen3-tts-flash-realtime，避免默默使用错误模型。
                val streamModel = when {
                    explicitStream.isNotEmpty() -> explicitStream
                    preset != null -> preset.streamModelId
                    id.endsWith("-realtime", ignoreCase = true) -> id
                    else -> null
                }
                val caps = TtsCapabilities(
                    supportsModelSelection = true,
                    supportsSessionStream = !streamModel.isNullOrBlank(),
                    supportsStreamModelOverride = true,
                )
                ResolvedTtsModel(
                    provider = TtsProvider.QWEN,
                    preset = preset,
                    modelId = id,
                    streamModelId = streamModel,
                    subModelId = null,
                    voiceGroup = preset?.voiceGroup ?: SpeechVoiceCatalog.GROUP_QWEN,
                    capabilities = caps,
                )
            }
            TtsProvider.DOUBAO -> {
                val id = normalizeDoubaoTtsModelId(settings.doubaoTts.resourceId)
                val v3 = isDoubaoTtsV3(id)
                val preset = presets.firstOrNull { it.id == id }
                val sub = if (v3) null else settings.doubaoTts.model.trim().ifEmpty { null }
                val voiceGroup = preset?.voiceGroup ?: inferDoubaoVoiceGroup(id)
                val caps = preset?.capabilities ?: TtsCapabilities(
                    supportsModelSelection = true,
                    supportsSessionStream = true,
                    usesResourceId = !v3,
                    supportsSubModel = !v3,
                )
                ResolvedTtsModel(
                    provider = TtsProvider.DOUBAO,
                    preset = preset,
                    modelId = id,
                    streamModelId = null,
                    subModelId = sub,
                    voiceGroup = voiceGroup,
                    capabilities = caps,
                )
            }
            TtsProvider.GEMINI -> {
                val id = normalizeGeminiModelId(settings.geminiTts.model)
                val preset = presets.firstOrNull { it.id == id }
                ResolvedTtsModel(
                    provider = TtsProvider.GEMINI,
                    preset = preset,
                    modelId = id,
                    streamModelId = null,
                    subModelId = null,
                    voiceGroup = SpeechVoiceCatalog.GROUP_GEMINI,
                    capabilities = preset?.capabilities ?: TtsCapabilities(
                        supportsModelSelection = true,
                        supportsSessionStream = false,
                        supportsStyle = true,
                        supportsAccountVoices = true,
                    ),
                )
            }
            TtsProvider.MINIMAX -> {
                val id = normalizeMiniMaxModelId(settings.minimaxTts.model)
                val preset = presets.firstOrNull { it.id == id }
                ResolvedTtsModel(
                    provider = TtsProvider.MINIMAX,
                    preset = preset,
                    modelId = id,
                    streamModelId = null,
                    subModelId = null,
                    voiceGroup = SpeechVoiceCatalog.GROUP_MINIMAX,
                    capabilities = preset?.capabilities ?: TtsCapabilities(
                        supportsModelSelection = true,
                        supportsSessionStream = false,
                        supportsSpeed = true,
                        supportsAccountVoices = true,
                    ),
                )
            }
            TtsProvider.MIMO -> {
                val id = settings.mimoTts.model.trim()
                val preset = presets.firstOrNull { it.id == id }
                ResolvedTtsModel(
                    provider = TtsProvider.MIMO,
                    preset = preset,
                    modelId = id,
                    streamModelId = null,
                    subModelId = null,
                    voiceGroup = SpeechVoiceCatalog.GROUP_MIMO,
                    capabilities = preset?.capabilities ?: TtsCapabilities(
                        supportsModelSelection = true,
                        supportsSessionStream = false,
                        supportsStyle = true,
                    ),
                )
            }
            TtsProvider.DEEPSEEK -> ResolvedTtsModel(
                provider = TtsProvider.DEEPSEEK,
                preset = null,
                modelId = "",
                streamModelId = null,
                subModelId = null,
                voiceGroup = SpeechVoiceCatalog.GROUP_DEEPSEEK,
                capabilities = TtsCapabilities(
                    supportsModelSelection = false,
                    supportsSessionStream = true,
                    supportsFilterMarkdown = true,
                ),
            )
            TtsProvider.OPENAI_COMPATIBLE -> {
                val id = settings.openaiTts.model.trim()
                val preset = presets.firstOrNull { it.id == id }
                ResolvedTtsModel(
                    provider = TtsProvider.OPENAI_COMPATIBLE,
                    preset = preset,
                    modelId = id,
                    streamModelId = null,
                    subModelId = null,
                    voiceGroup = SpeechVoiceCatalog.GROUP_OPENAI,
                    capabilities = preset?.capabilities ?: TtsCapabilities(
                        supportsModelSelection = true,
                        supportsSessionStream = false,
                        supportsStyle = true,
                        supportsSpeed = true,
                    ),
                )
            }
        }
    }

    fun applyAsrModel(
        settings: SpeechSettings,
        modelId: String,
        subModelId: String? = null,
    ): SpeechSettings {
        val trimmed = modelId.trim()
        return when (settings.asr) {
            AsrProvider.QWEN_REALTIME -> settings.copy(qwenAsr = settings.qwenAsr.copy(model = trimmed))
            AsrProvider.QWEN_FLASH -> settings.copy(qwenAsr = settings.qwenAsr.copy(flashModel = trimmed))
            AsrProvider.QWEN_FILE -> settings.copy(qwenAsr = settings.qwenAsr.copy(fileModel = trimmed))
            AsrProvider.DOUBAO -> settings.copy(
                doubaoAsr = settings.doubaoAsr.copy(
                    resourceId = trimmed,
                    model = subModelId?.trim() ?: settings.doubaoAsr.model,
                ),
            )
            AsrProvider.MIMO -> settings.copy(mimoAsr = settings.mimoAsr.copy(model = trimmed))
            AsrProvider.DEEPSEEK -> settings
            AsrProvider.OPENAI_COMPATIBLE -> settings.copy(openaiAsr = settings.openaiAsr.copy(model = trimmed))
        }
    }

    /**
     * 更新当前播报服务的模型选择；若新模型切换了音色分组（如豆包 2.0 ↔ 3.0 / 声音复刻），
     * 自动迁移旧分组的内置预置音色，同时完整保留用户的自定义音色 ID。
     */
    fun applyTtsModel(
        settings: SpeechSettings,
        modelId: String,
        streamModelId: String? = null,
        subModelId: String? = null,
    ): SpeechSettings {
        val before = resolveTts(settings)
        val trimmed = modelId.trim()
        val updated = when (settings.tts) {
            TtsProvider.NONE, TtsProvider.DEEPSEEK -> settings
            TtsProvider.QWEN -> settings.copy(
                qwenTts = settings.qwenTts.copy(
                    model = trimmed,
                    streamModel = streamModelId?.trim() ?: settings.qwenTts.streamModel,
                ),
            )
            TtsProvider.DOUBAO -> {
                val normalized = if (trimmed.equals(DOUBAO_TTS_3_LEGACY_RESOURCE_ID, ignoreCase = true)) {
                    DOUBAO_TTS_3_MODEL_ID
                } else {
                    trimmed
                }
                val nextV3 = isDoubaoTtsV3(normalized)
                settings.copy(
                    doubaoTts = settings.doubaoTts.copy(
                        baseUrl = settings.doubaoTts.resolvedTtsBaseUrl(nextV3),
                        resourceId = normalized,
                        model = if (nextV3) "" else (subModelId?.trim() ?: settings.doubaoTts.model),
                    ),
                )
            }
            TtsProvider.GEMINI -> settings.copy(geminiTts = settings.geminiTts.copy(model = trimmed))
            TtsProvider.MINIMAX -> settings.copy(minimaxTts = settings.minimaxTts.copy(model = trimmed))
            TtsProvider.MIMO -> settings.copy(mimoTts = settings.mimoTts.copy(model = trimmed))
            TtsProvider.OPENAI_COMPATIBLE -> settings.copy(openaiTts = settings.openaiTts.copy(model = trimmed))
        }
        val after = resolveTts(updated)
        if (before.voiceGroup == after.voiceGroup) return updated
        val currentVoice = voiceFor(updated, updated.tts)
        val reconciledVoice = SpeechVoiceCatalog.reconcileVoiceForGroup(
            currentVoice = currentVoice,
            previousGroup = before.voiceGroup,
            nextGroup = after.voiceGroup,
        )
        return withVoice(updated, updated.tts, reconciledVoice)
    }

    fun voiceFor(settings: SpeechSettings, provider: TtsProvider): String = when (provider) {
        TtsProvider.NONE -> ""
        TtsProvider.QWEN -> settings.qwenVoice
        TtsProvider.DOUBAO -> {
            val group = resolveTts(settings.copy(tts = TtsProvider.DOUBAO)).voiceGroup
            SpeechVoiceCatalog.normalizeDoubaoVoice(settings.doubaoVoice, group)
        }
        TtsProvider.GEMINI -> settings.geminiTts.voice
        TtsProvider.MINIMAX -> settings.minimaxTts.voice
        TtsProvider.MIMO -> settings.mimoTts.voice
        TtsProvider.DEEPSEEK -> settings.deepseekTts.voice
        TtsProvider.OPENAI_COMPATIBLE -> settings.openaiTts.voice
    }

    fun withVoice(settings: SpeechSettings, provider: TtsProvider, voice: String): SpeechSettings = when (provider) {
        TtsProvider.NONE -> settings
        TtsProvider.QWEN -> settings.copy(qwenVoice = voice)
        TtsProvider.DOUBAO -> settings.copy(doubaoVoice = voice)
        TtsProvider.GEMINI -> settings.copy(geminiTts = settings.geminiTts.copy(voice = voice))
        TtsProvider.MINIMAX -> settings.copy(minimaxTts = settings.minimaxTts.copy(voice = voice))
        TtsProvider.MIMO -> settings.copy(mimoTts = settings.mimoTts.copy(voice = voice))
        TtsProvider.DEEPSEEK -> settings.copy(deepseekTts = settings.deepseekTts.copy(voice = voice))
        TtsProvider.OPENAI_COMPATIBLE -> settings.copy(openaiTts = settings.openaiTts.copy(voice = voice))
    }

    private fun inferDoubaoVoiceGroup(resourceId: String): String = when {
        resourceId.contains("icl", ignoreCase = true) -> SpeechVoiceCatalog.GROUP_DOUBAO_ICL
        resourceId.contains("3.0") || resourceId.contains("v3", ignoreCase = true) -> SpeechVoiceCatalog.GROUP_DOUBAO_V3
        else -> SpeechVoiceCatalog.GROUP_DOUBAO_V2
    }
}
