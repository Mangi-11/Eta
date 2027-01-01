package io.github.mangi.eta.agent.voice.audio

import io.github.mangi.eta.R
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.data.model.AsrProvider
import io.github.mangi.eta.data.model.SpeechCredentials
import io.github.mangi.eta.data.model.SpeechSettings
import io.github.mangi.eta.data.model.TtsProvider
import io.github.mangi.eta.data.provider.SpeechModelCatalog
import io.github.mangi.eta.data.repository.SpeechCredentialsUnavailable
import java.io.IOException
import java.util.Locale
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal enum class SpeechErrorCode {
    CONFIGURATION, CREDENTIALS, PERMISSION, AUDIO, NETWORK, TIMEOUT, AUTHENTICATION,
    RATE_LIMITED, SERVER, PROTOCOL, NO_SPEECH, BACKPRESSURE, STORAGE,
}

internal class SpeechFailure(val code: SpeechErrorCode, val userMessage: String) : IOException(code.name)

internal fun Throwable.speechFailure(): SpeechFailure = when (this) {
    is SpeechFailure -> this
    is SpeechCredentialsUnavailable -> SpeechFailure(
        SpeechErrorCode.CREDENTIALS,
        AppStrings.get(R.string.voice_i18n_credentials_decrypt_failed, "语音凭据无法解密，请重新填写并保存"),
    )
    is SecurityException -> SpeechFailure(
        SpeechErrorCode.PERMISSION,
        AppStrings.get(R.string.voice_i18n_mic_permission_required, "请允许 Eta 使用麦克风"),
    )
    is kotlinx.coroutines.TimeoutCancellationException -> SpeechFailure(
        SpeechErrorCode.TIMEOUT,
        AppStrings.get(R.string.voice_i18n_service_timeout, "语音服务响应超时，请重试"),
    )
    is IOException -> SpeechFailure(
        SpeechErrorCode.NETWORK,
        AppStrings.get(R.string.voice_i18n_network_unavailable, "无法连接语音服务，请检查网络"),
    )
    else -> SpeechFailure(
        SpeechErrorCode.PROTOCOL,
        AppStrings.get(R.string.voice_i18n_service_unreadable_data, "语音服务返回了无法处理的数据"),
    )
}

internal fun validateSpeechSettings(
    settings: SpeechSettings,
    secrets: SpeechCredentials,
    synthesis: Boolean,
    hasProviderDeepSeekKey: Boolean = false,
) {
    if (!synthesis && !settings.recognitionEnabled) return
    fun required(value: String, nameResId: Int, fallbackName: String) {
        if (value.isBlank()) {
            val name = AppStrings.get(nameResId, fallbackName)
            throw SpeechFailure(
                SpeechErrorCode.CONFIGURATION,
                AppStrings.get(R.string.voice_i18n_config_required_field, "请先配置%1\$s", name),
            )
        }
    }
    if (synthesis) {
        val resolved = SpeechModelCatalog.resolveTts(settings)
        when (settings.tts) {
            TtsProvider.NONE -> throw SpeechFailure(
                SpeechErrorCode.CONFIGURATION,
                AppStrings.get(R.string.voice_i18n_config_tts_required, "请先在设置中配置语音播报"),
            )
            TtsProvider.QWEN -> {
                required(secrets.qwenTts, R.string.voice_i18n_field_qwen_tts_api_key, "千问播报 API Key")
                required(resolved.modelId, R.string.voice_i18n_field_tts_model, "语音模型")
                required(settings.qwenVoice, R.string.voice_i18n_field_voice, "音色")
                speechBaseUrl(settings.qwenTts.endpoint())
            }
            TtsProvider.DOUBAO -> {
                val isV3 = SpeechModelCatalog.isDoubaoTtsV3(resolved.modelId)
                required(secrets.doubaoTts, R.string.voice_i18n_field_doubao_tts_credentials, "豆包播报凭据")
                if (isV3) {
                    required(resolved.modelId, R.string.voice_i18n_field_tts_model, "语音模型")
                } else {
                    required(resolved.modelId, R.string.voice_i18n_field_doubao_resource_id, "资源 ID")
                }
                required(SpeechModelCatalog.voiceFor(settings, TtsProvider.DOUBAO), R.string.voice_i18n_field_voice, "音色")
                speechBaseUrl(settings.doubaoTts.resolvedTtsBaseUrl(isV3))
                if (!isV3 && settings.doubaoTts.legacyAuth) {
                    required(settings.doubaoTts.appId, R.string.voice_i18n_field_doubao_app_id, "豆包 App ID")
                }
            }
            TtsProvider.GEMINI -> {
                required(secrets.geminiTts, R.string.voice_i18n_field_gemini_tts_api_key, "Gemini 播报 API Key")
                required(resolved.modelId, R.string.voice_i18n_field_tts_model, "语音模型")
                required(settings.geminiTts.voice, R.string.voice_i18n_field_voice, "音色")
                speechBaseUrl(settings.geminiTts.baseUrl)
                if (settings.geminiTts.style.length > MAX_STYLE_LENGTH) {
                    throw SpeechFailure(
                        SpeechErrorCode.CONFIGURATION,
                        AppStrings.get(R.string.voice_i18n_config_style_too_long, "朗读风格请控制在 500 字以内"),
                    )
                }
            }
            TtsProvider.MINIMAX -> {
                required(secrets.minimaxTts, R.string.voice_i18n_field_minimax_tts_api_key, "MiniMax 播报 API Key")
                required(resolved.modelId, R.string.voice_i18n_field_tts_model, "语音模型")
                required(settings.minimaxTts.voice, R.string.voice_i18n_field_voice, "音色")
                speechBaseUrl(settings.minimaxTts.baseUrl)
                if (settings.minimaxTts.speed !in 0.5f..2f) {
                    throw SpeechFailure(
                        SpeechErrorCode.CONFIGURATION,
                        AppStrings.get(R.string.voice_i18n_config_minimax_speed_range, "MiniMax 语速须在 0.5～2 倍之间"),
                    )
                }
            }
            TtsProvider.MIMO -> {
                required(secrets.mimoTts, R.string.voice_i18n_field_mimo_tts_api_key, "MiMo 播报 API Key")
                required(resolved.modelId, R.string.voice_i18n_field_tts_model, "语音模型")
                required(settings.mimoTts.voice, R.string.voice_i18n_field_voice, "音色")
                speechBaseUrl(settings.mimoTts.baseUrl)
                if (settings.mimoTts.style.length > MAX_STYLE_LENGTH) {
                    throw SpeechFailure(
                        SpeechErrorCode.CONFIGURATION,
                        AppStrings.get(R.string.voice_i18n_config_style_too_long, "朗读风格请控制在 500 字以内"),
                    )
                }
            }
            TtsProvider.DEEPSEEK -> {
                if (!hasProviderDeepSeekKey) {
                    required(secrets.deepseekTts, R.string.voice_i18n_field_deepseek_tts_api_key, "DeepSeek 播报 API Key")
                }
                required(settings.deepseekTts.voice, R.string.voice_i18n_field_voice, "音色")
                speechBaseUrl(settings.deepseekTts.baseUrl)
            }
            TtsProvider.OPENAI_COMPATIBLE -> {
                required(secrets.openaiTts, R.string.voice_i18n_field_openai_tts_api_key, "OpenAI 兼容播报 API Key")
                required(resolved.modelId, R.string.voice_i18n_field_tts_model, "语音模型")
                required(settings.openaiTts.voice, R.string.voice_i18n_field_voice, "音色")
                speechBaseUrl(settings.openaiTts.baseUrl)
                if (settings.openaiTts.speed !in 0.25f..4f) {
                    throw SpeechFailure(
                        SpeechErrorCode.CONFIGURATION,
                        AppStrings.get(R.string.voice_i18n_config_openai_speed_range, "语速须在 0.25～4 倍之间"),
                    )
                }
                if (settings.openaiTts.instructions.length > MAX_STYLE_LENGTH) {
                    throw SpeechFailure(
                        SpeechErrorCode.CONFIGURATION,
                        AppStrings.get(R.string.voice_i18n_config_style_too_long, "朗读风格请控制在 500 字以内"),
                    )
                }
            }
        }
    } else {
        val resolved = SpeechModelCatalog.resolveAsr(settings)
        when (settings.asr) {
            AsrProvider.MIMO -> {
                required(secrets.mimoAsr, R.string.voice_i18n_field_mimo_asr_api_key, "MiMo 识别 API Key")
                required(resolved.modelId, R.string.voice_i18n_field_asr_model, "识别模型")
                speechBaseUrl(settings.mimoAsr.baseUrl)
            }
            AsrProvider.DEEPSEEK -> {
                if (!hasProviderDeepSeekKey) {
                    required(secrets.deepseekAsr, R.string.voice_i18n_field_deepseek_asr_api_key, "DeepSeek 识别 API Key")
                }
                speechBaseUrl(settings.deepseekAsr.baseUrl)
            }
            AsrProvider.OPENAI_COMPATIBLE -> {
                required(secrets.openaiAsr, R.string.voice_i18n_field_openai_asr_api_key, "OpenAI 兼容识别 API Key")
                required(resolved.modelId, R.string.voice_i18n_field_asr_model, "识别模型")
                speechBaseUrl(settings.openaiAsr.baseUrl)
            }
            AsrProvider.DOUBAO -> {
                required(secrets.doubaoAsr, R.string.voice_i18n_field_doubao_asr_credentials, "豆包识别凭据")
                required(resolved.modelId, R.string.voice_i18n_field_doubao_resource_id, "资源 ID")
                speechBaseUrl(settings.doubaoAsr.baseUrl)
                if (settings.doubaoAsr.legacyAuth) {
                    required(settings.doubaoAsr.appId, R.string.voice_i18n_field_doubao_app_id, "豆包 App ID")
                }
            }
            AsrProvider.QWEN_REALTIME,
            AsrProvider.QWEN_FLASH,
            AsrProvider.QWEN_FILE,
            -> {
                required(secrets.qwenAsr, R.string.voice_i18n_field_qwen_asr_api_key, "千问识别 API Key")
                required(resolved.modelId, R.string.voice_i18n_field_asr_model, "识别模型")
                speechBaseUrl(settings.qwenAsr.endpoint())
                if (settings.asr == AsrProvider.QWEN_FILE) {
                    required(settings.oss.bucket, R.string.voice_i18n_field_oss_bucket, "OSS Bucket")
                    required(settings.oss.region, R.string.voice_i18n_field_oss_region, "OSS 地域")
                    required(secrets.ossAccessKeyId, R.string.voice_i18n_field_oss_access_key_id, "OSS AccessKey ID")
                    required(
                        secrets.ossAccessKeySecret,
                        R.string.voice_i18n_field_oss_access_key_secret,
                        "OSS AccessKey Secret",
                    )
                    speechOssEndpointUrl(settings.oss.endpoint)
                    if (!Regex("[a-z0-9][a-z0-9-]{1,61}[a-z0-9]").matches(settings.oss.bucket) ||
                        settings.oss.prefix.split('/').any { it == ".." || it == "." }
                    ) throw SpeechFailure(
                        SpeechErrorCode.CONFIGURATION,
                        AppStrings.get(R.string.voice_i18n_config_oss_bucket_prefix_invalid, "请检查 OSS Bucket 和目录前缀"),
                    )
                }
            }
        }
    }
}

internal fun speechBaseUrl(value: String): String {
    val url = value.trim().toHttpUrlOrNull()
    if (url == null || !(url.isHttps || isLocalOrPrivateSpeechHost(url.host)) ||
        url.username.isNotEmpty() || url.password.isNotEmpty() ||
        url.query != null || url.fragment != null
    ) throw SpeechFailure(
        SpeechErrorCode.CONFIGURATION,
        AppStrings.get(
            R.string.voice_i18n_config_base_url_invalid,
            "服务地址须为不含认证信息和查询参数的 HTTPS 地址（本机或局域网可使用 HTTP）",
        ),
    )
    return url.toString().trimEnd('/')
}

/** 阿里云 OSS 签名上传固定走虚拟主机风格与 443 HTTPS 标准地域域名，不允许明文 HTTP、自定义端口或路径。 */
internal fun speechOssEndpointUrl(value: String): HttpUrl {
    val url = value.trim().toHttpUrlOrNull()
    if (url == null || !url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() ||
        url.query != null || url.fragment != null || url.encodedPath != "/" || url.port != 443
    ) throw SpeechFailure(
        SpeechErrorCode.CONFIGURATION,
        AppStrings.get(R.string.voice_i18n_oss_endpoint_invalid, "OSS Endpoint 须为标准地域域名，不包含路径或端口"),
    )
    return url
}

internal fun speechWebSocketUrl(httpUrl: HttpUrl): String = speechWebSocketUrl(httpUrl.toString())

internal fun speechWebSocketUrl(httpUrl: String): String = when {
    httpUrl.startsWith("https://", ignoreCase = true) -> "wss://" + httpUrl.substring("https://".length)
    httpUrl.startsWith("http://", ignoreCase = true) -> "ws://" + httpUrl.substring("http://".length)
    else -> throw SpeechFailure(
        SpeechErrorCode.CONFIGURATION,
        AppStrings.get(
            R.string.voice_i18n_config_base_url_invalid,
            "服务地址须为不含认证信息和查询参数的 HTTPS 地址（本机或局域网可使用 HTTP）",
        ),
    )
}

/**
 * 仅做纯本地字面量判断，绝不触发 DNS 解析（避免主线程网络阻塞与 DNS Rebinding）。
 * 允许明文 HTTP 的主机范围：localhost / *.localhost / *.local / *.home.arpa、
 * IPv4 回环/RFC1918 私网/链路本地/100.64.0.0/10（Tailscale/CGNAT）、IPv6 回环/ULA/链路本地。
 */
internal fun isLocalOrPrivateSpeechHost(host: String): Boolean {
    val lowered = host.trim().lowercase(Locale.ROOT).removeSurrounding("[", "]")
    if (lowered.isEmpty()) return false
    parseCanonicalIpv4(lowered)?.let { octets ->
        return isLocalOrPrivateIpv4(octets[0], octets[1])
    }
    if (':' in lowered) {
        val bytes = parseIpv6Bytes(lowered) ?: return false
        return isLocalOrPrivateIpv6(bytes)
    }
    val domain = lowered.removeSuffix(".")
    if (domain.isEmpty() || domain.startsWith('.') || ".." in domain) return false
    return domain == "localhost" ||
        (domain.endsWith(".localhost") && domain.length > ".localhost".length) ||
        (domain.endsWith(".local") && domain.length > ".local".length) ||
        (domain.endsWith(".home.arpa") && domain.length > ".home.arpa".length)
}

private fun parseCanonicalIpv4(host: String): IntArray? {
    val parts = host.split('.')
    if (parts.size != 4) return null
    val octets = IntArray(4)
    for (i in 0 until 4) {
        val part = parts[i]
        if (part.isEmpty() || part.length > 3 || (part.length > 1 && part[0] == '0')) return null
        var value = 0
        for (ch in part) {
            if (ch !in '0'..'9') return null
            value = value * 10 + (ch - '0')
        }
        if (value !in 0..255) return null
        octets[i] = value
    }
    return octets
}

private fun isLocalOrPrivateIpv4(b0: Int, b1: Int): Boolean =
    b0 == 127 ||
        b0 == 10 ||
        (b0 == 172 && b1 in 16..31) ||
        (b0 == 192 && b1 == 168) ||
        (b0 == 169 && b1 == 254) ||
        (b0 == 100 && (b1 and 0xc0) == 64)

private fun parseIpv6Bytes(host: String): ByteArray? {
    val halves = host.split("::")
    if (halves.size > 2) return null
    fun parseGroups(segment: String, allowIpv4Tail: Boolean): List<Int>? {
        if (segment.isEmpty()) return emptyList()
        val tokens = segment.split(':')
        val groups = ArrayList<Int>(tokens.size + 1)
        for (index in tokens.indices) {
            val token = tokens[index]
            if (token.isEmpty()) return null
            if ('.' in token) {
                if (!allowIpv4Tail || index != tokens.lastIndex) return null
                val ipv4 = parseCanonicalIpv4(token) ?: return null
                groups += (ipv4[0] shl 8) or ipv4[1]
                groups += (ipv4[2] shl 8) or ipv4[3]
            } else {
                if (token.length > 4 || token.any { it !in '0'..'9' && it !in 'a'..'f' }) return null
                val value = token.toIntOrNull(16) ?: return null
                groups += value
            }
        }
        return groups
    }
    val groups = if (halves.size == 1) {
        val all = parseGroups(halves[0], allowIpv4Tail = true) ?: return null
        if (all.size != 8) return null
        all
    } else {
        val left = parseGroups(halves[0], allowIpv4Tail = false) ?: return null
        val right = parseGroups(halves[1], allowIpv4Tail = true) ?: return null
        val missing = 8 - left.size - right.size
        if (missing <= 0) return null
        buildList(8) {
            addAll(left)
            repeat(missing) { add(0) }
            addAll(right)
        }
    }
    val bytes = ByteArray(16)
    for (i in 0 until 8) {
        bytes[i * 2] = (groups[i] ushr 8).toByte()
        bytes[i * 2 + 1] = (groups[i] and 0xff).toByte()
    }
    return bytes
}

private fun isLocalOrPrivateIpv6(bytes: ByteArray): Boolean {
    val isLoopback = (0 until 15).all { bytes[it].toInt() == 0 } && bytes[15].toInt() == 1
    if (isLoopback) return true
    val b0 = bytes[0].toInt() and 0xff
    val b1 = bytes[1].toInt() and 0xff
    if ((b0 and 0xfe) == 0xfc) return true // fc00::/7 ULA
    if (b0 == 0xfe && (b1 and 0xc0) == 0x80) return true // fe80::/10 link-local
    val isV4Mapped = (0 until 10).all { bytes[it].toInt() == 0 } &&
        (bytes[10].toInt() and 0xff) == 0xff &&
        (bytes[11].toInt() and 0xff) == 0xff
    if (isV4Mapped) {
        return isLocalOrPrivateIpv4(bytes[12].toInt() and 0xff, bytes[13].toInt() and 0xff)
    }
    return false
}

private const val MAX_STYLE_LENGTH = 500
