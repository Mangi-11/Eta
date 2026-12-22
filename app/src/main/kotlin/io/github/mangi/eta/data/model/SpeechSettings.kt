package io.github.mangi.eta.data.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

private const val MIMO_SPEECH_BASE_URL = "https://api.xiaomimimo.com/v1"
private const val DEEPSEEK_SPEECH_BASE_URL = "https://api.deepseek.com"
private const val OPENAI_SPEECH_BASE_URL = "https://api.openai.com/v1"

internal const val DEFAULT_GEMINI_TTS_MODEL_ID = "gemini-3.8-flash-tts"
internal const val DEFAULT_MINIMAX_TTS_MODEL_ID = "speech-2.8-turbo"
internal const val DEFAULT_MIMO_ASR_MODEL_ID = "mimo-v2.5-asr"
internal const val DEFAULT_MIMO_TTS_MODEL_ID = "mimo-v2.5-tts"
internal const val DEFAULT_OPENAI_ASR_MODEL_ID = "gpt-transcribe"
internal const val DEFAULT_OPENAI_TTS_MODEL_ID = "gpt-4o-mini-tts"

@Serializable
enum class AsrProvider { QWEN_REALTIME, QWEN_FLASH, QWEN_FILE, DOUBAO, MIMO, DEEPSEEK, OPENAI_COMPATIBLE }

@Serializable
enum class TtsProvider { NONE, QWEN, DOUBAO, GEMINI, MINIMAX, MIMO, DEEPSEEK, OPENAI_COMPATIBLE }

@Serializable
enum class SpeechRegion { BEIJING, SINGAPORE }

@Serializable
data class QwenSpeechConfig(
    val region: SpeechRegion = SpeechRegion.BEIJING,
    val baseUrl: String = "",
    /** 千问实时识别或千问播报的主模型 ID；留空表示跟随预设默认。 */
    val model: String = "",
    /** 千问播报的实时 WebSocket 模型 ID 覆写；留空时由所选预设配对决定。 */
    val streamModel: String = "",
    /** 千问短音频识别模型 ID，与实时识别独立保存以免切换模式时互相覆盖。 */
    val flashModel: String = "",
    /** 千问异步文件转写模型 ID，与实时和短音频识别独立保存。 */
    val fileModel: String = "",
) {
    fun endpoint(): String = baseUrl.trim().trimEnd('/').ifEmpty {
        if (region == SpeechRegion.BEIJING) "https://dashscope.aliyuncs.com"
        else "https://dashscope-intl.aliyuncs.com"
    }
}

@Serializable
enum class MimoAsrLanguage(val apiId: String) {
    AUTO("auto"),
    CHINESE("zh"),
    ENGLISH("en"),
}

@Serializable
data class MimoAsrConfig(
    val baseUrl: String = MIMO_SPEECH_BASE_URL,
    val language: MimoAsrLanguage = MimoAsrLanguage.AUTO,
    val model: String = DEFAULT_MIMO_ASR_MODEL_ID,
)

internal const val DEFAULT_DOUBAO_SPEECH_BASE_URL = "https://openspeech.bytedance.com"
internal const val DEFAULT_DOUBAO_TTS_3_BASE_URL = "https://voice.cn-beijing.volces.com"

@Serializable
data class DoubaoSpeechConfig(
    val baseUrl: String = DEFAULT_DOUBAO_SPEECH_BASE_URL,
    val legacyAuth: Boolean = false,
    val appId: String = "",
    /** 请求头 X-Api-Resource-Id（2.0 / 复刻）或 3.0 模型 ID；留空时由所选默认预设提供。 */
    val resourceId: String = "",
    /** 可选子模型标识：TTS 2.0 对应 req_params.model，ASR 对应 request.model_name。 */
    val model: String = "",
) {
    /**
     * 按豆包 TTS 协议版本解析实际服务地址：
     * 未改写或仍为另一协议官方默认域名时自动切到当前协议默认域名，用户自定义网关地址原样保留。
     */
    fun resolvedTtsBaseUrl(isV3: Boolean): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        if (isV3) {
            return if (trimmed.isEmpty() || trimmed.equals(DEFAULT_DOUBAO_SPEECH_BASE_URL, ignoreCase = true)) {
                DEFAULT_DOUBAO_TTS_3_BASE_URL
            } else {
                trimmed
            }
        }
        return if (trimmed.isEmpty() || trimmed.equals(DEFAULT_DOUBAO_TTS_3_BASE_URL, ignoreCase = true)) {
            DEFAULT_DOUBAO_SPEECH_BASE_URL
        } else {
            trimmed
        }
    }
}

/**
 * 兼容旧版以闭集枚举名落盘的模型字段（如 FLASH / TURBO），升级后按开放模型 ID 字符串持久化，
 * 避免新模型发布时必须修改客户端枚举。
 */
internal open class LegacyMappedModelIdSerializer(
    serialName: String,
    private val legacyMapping: Map<String, String>,
) : KSerializer<String> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor(serialName, PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): String {
        val raw = decoder.decodeString().trim()
        return legacyMapping[raw] ?: raw
    }

    override fun serialize(encoder: Encoder, value: String) {
        val trimmed = value.trim()
        encoder.encodeString(legacyMapping[trimmed] ?: trimmed)
    }
}

internal object GeminiTtsModelIdSerializer : LegacyMappedModelIdSerializer(
    serialName = "GeminiTtsModelId",
    legacyMapping = mapOf(
        "FLASH" to "gemini-3.8-flash-tts",
        "FLASH_LITE" to "gemini-3.8-flash-lite-tts",
    ),
)

internal object MiniMaxTtsModelIdSerializer : LegacyMappedModelIdSerializer(
    serialName = "MiniMaxTtsModelId",
    legacyMapping = mapOf(
        "TURBO" to "speech-2.8-turbo",
        "HD" to "speech-2.8-hd",
    ),
)

@Serializable
data class GeminiTtsConfig(
    val baseUrl: String = "https://generativelanguage.googleapis.com",
    @Serializable(with = GeminiTtsModelIdSerializer::class)
    val model: String = DEFAULT_GEMINI_TTS_MODEL_ID,
    val voice: String = "Kore",
    val style: String = "",
)

@Serializable
data class MiniMaxTtsConfig(
    val baseUrl: String = "https://api.minimax.cn",
    @Serializable(with = MiniMaxTtsModelIdSerializer::class)
    val model: String = DEFAULT_MINIMAX_TTS_MODEL_ID,
    val voice: String = "female-chengshu",
    val speed: Float = 1f,
)

@Serializable
data class MimoTtsConfig(
    val baseUrl: String = MIMO_SPEECH_BASE_URL,
    val voice: String = "mimo_default",
    val style: String = "",
    val model: String = DEFAULT_MIMO_TTS_MODEL_ID,
)

@Serializable
data class DeepSeekAsrConfig(
    val baseUrl: String = DEEPSEEK_SPEECH_BASE_URL,
)

@Serializable
data class DeepSeekTtsConfig(
    val baseUrl: String = DEEPSEEK_SPEECH_BASE_URL,
    val voice: String = "stella",
    val filterMarkdown: Boolean = true,
)

@Serializable
data class OpenAiCompatibleAsrConfig(
    val baseUrl: String = OPENAI_SPEECH_BASE_URL,
    val model: String = DEFAULT_OPENAI_ASR_MODEL_ID,
    /** 可选 ISO-639-1 语言代码（如 zh、en）；留空由服务端自动检测。 */
    val language: String = "",
)

@Serializable
data class OpenAiCompatibleTtsConfig(
    val baseUrl: String = OPENAI_SPEECH_BASE_URL,
    val model: String = DEFAULT_OPENAI_TTS_MODEL_ID,
    val voice: String = "alloy",
    val speed: Float = 1f,
    val instructions: String = "",
)

@Serializable
data class SpeechOssConfig(
    val region: String = "cn-beijing",
    val endpoint: String = "https://oss-cn-beijing.aliyuncs.com",
    val bucket: String = "",
    val prefix: String = "eta-speech/",
)

@Serializable
data class SpeechSettings(
    val asr: AsrProvider = AsrProvider.QWEN_REALTIME,
    val tts: TtsProvider = TtsProvider.NONE,
    val autoSpeak: Boolean = false,
    /** 聊天页回答完成后自动朗读最终回答；与助手浮窗的自动播报分开保存。 */
    val chatAutoSpeak: Boolean = false,
    val language: String = "",
    val qwenAsr: QwenSpeechConfig = QwenSpeechConfig(),
    val qwenTts: QwenSpeechConfig = QwenSpeechConfig(),
    val doubaoAsr: DoubaoSpeechConfig = DoubaoSpeechConfig(),
    val doubaoTts: DoubaoSpeechConfig = DoubaoSpeechConfig(),
    val qwenVoice: String = "Cherry",
    val doubaoVoice: String = "zh_female_vv_uranus_bigtts",
    val geminiTts: GeminiTtsConfig = GeminiTtsConfig(),
    val minimaxTts: MiniMaxTtsConfig = MiniMaxTtsConfig(),
    val oss: SpeechOssConfig = SpeechOssConfig(),
    /** 助手浮窗停顿多久后自动发送；0 表示只在用户点击完成或松手时发送。 */
    val autoSendSilenceMs: Int = DEFAULT_AUTO_SEND_SILENCE_MS,
    /** 识别结果交付前使用当前对话模型保守纠错。 */
    val refineTranscript: Boolean = false,
    /** 只控制 Eta 自身的语音输入，关闭时保留服务配置以便再次开启。 */
    val recognitionEnabled: Boolean = true,
    val mimoAsr: MimoAsrConfig = MimoAsrConfig(),
    val mimoTts: MimoTtsConfig = MimoTtsConfig(),
    val deepseekAsr: DeepSeekAsrConfig = DeepSeekAsrConfig(),
    val deepseekTts: DeepSeekTtsConfig = DeepSeekTtsConfig(),
    val openaiAsr: OpenAiCompatibleAsrConfig = OpenAiCompatibleAsrConfig(),
    val openaiTts: OpenAiCompatibleTtsConfig = OpenAiCompatibleTtsConfig(),
) {
    companion object {
        const val DEFAULT_AUTO_SEND_SILENCE_MS = 2_000
        val AUTO_SEND_SILENCE_OPTIONS = listOf(1_000, 1_500, 2_000, 3_000, 0)
    }
}

internal enum class SpeechCredentialField {
    QWEN_ASR, QWEN_TTS, DOUBAO_ASR, DOUBAO_TTS, GEMINI_TTS, MINIMAX_TTS, OSS_KEY_ID, OSS_KEY_SECRET,
    MIMO_ASR, MIMO_TTS, DEEPSEEK_ASR, DEEPSEEK_TTS, OPENAI_ASR, OPENAI_TTS,
}

/** 凭据不属于 Settings，避免被普通配置导出或调试输出带出。 */
@Serializable
class SpeechCredentials(
    val qwenAsr: String = "",
    val qwenTts: String = "",
    val doubaoAsr: String = "",
    val doubaoTts: String = "",
    val ossAccessKeyId: String = "",
    val ossAccessKeySecret: String = "",
    val geminiTts: String = "",
    val minimaxTts: String = "",
    val mimoAsr: String = "",
    val mimoTts: String = "",
    val deepseekAsr: String = "",
    val deepseekTts: String = "",
    val openaiAsr: String = "",
    val openaiTts: String = "",
) {
    internal fun withValue(field: SpeechCredentialField, value: String): SpeechCredentials = SpeechCredentials(
        qwenAsr = if (field == SpeechCredentialField.QWEN_ASR) value else qwenAsr,
        qwenTts = if (field == SpeechCredentialField.QWEN_TTS) value else qwenTts,
        doubaoAsr = if (field == SpeechCredentialField.DOUBAO_ASR) value else doubaoAsr,
        doubaoTts = if (field == SpeechCredentialField.DOUBAO_TTS) value else doubaoTts,
        ossAccessKeyId = if (field == SpeechCredentialField.OSS_KEY_ID) value else ossAccessKeyId,
        ossAccessKeySecret = if (field == SpeechCredentialField.OSS_KEY_SECRET) value else ossAccessKeySecret,
        geminiTts = if (field == SpeechCredentialField.GEMINI_TTS) value else geminiTts,
        minimaxTts = if (field == SpeechCredentialField.MINIMAX_TTS) value else minimaxTts,
        mimoAsr = if (field == SpeechCredentialField.MIMO_ASR) value else mimoAsr,
        mimoTts = if (field == SpeechCredentialField.MIMO_TTS) value else mimoTts,
        deepseekAsr = if (field == SpeechCredentialField.DEEPSEEK_ASR) value else deepseekAsr,
        deepseekTts = if (field == SpeechCredentialField.DEEPSEEK_TTS) value else deepseekTts,
        openaiAsr = if (field == SpeechCredentialField.OPENAI_ASR) value else openaiAsr,
        openaiTts = if (field == SpeechCredentialField.OPENAI_TTS) value else openaiTts,
    )

    override fun toString(): String = "SpeechCredentials(redacted)"
}
