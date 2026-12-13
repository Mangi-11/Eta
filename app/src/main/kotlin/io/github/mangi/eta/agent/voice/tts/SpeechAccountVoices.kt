package io.github.mangi.eta.agent.voice.tts

import io.github.mangi.eta.R
import io.github.mangi.eta.agent.voice.audio.SpeechErrorCode
import io.github.mangi.eta.agent.voice.audio.SpeechFailure
import io.github.mangi.eta.agent.voice.audio.SpeechHttp
import io.github.mangi.eta.agent.voice.audio.speechBaseUrl
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.data.model.GeminiTtsConfig
import io.github.mangi.eta.data.model.MiniMaxTtsConfig
import io.github.mangi.eta.data.model.SpeechCredentials
import io.github.mangi.eta.data.model.SpeechSettings
import io.github.mangi.eta.data.model.TtsProvider
import io.github.mangi.eta.data.provider.AccountVoice
import io.github.mangi.eta.data.provider.AccountVoiceCategory
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/** 从支持音色列表接口的服务商实时拉取当前账号可用音色（含复刻/设计/系统音色）。 */
internal suspend fun fetchAccountVoices(
    settings: SpeechSettings,
    credentials: SpeechCredentials,
): List<AccountVoice> = withTimeout(FETCH_VOICES_TIMEOUT_MS) {
    when (settings.tts) {
        TtsProvider.MINIMAX -> fetchMiniMaxAccountVoices(settings.minimaxTts, credentials.minimaxTts)
        TtsProvider.GEMINI -> fetchGeminiAccountVoices(settings.geminiTts, credentials.geminiTts)
        else -> throw SpeechFailure(
            SpeechErrorCode.CONFIGURATION,
            AppStrings.get(R.string.voice_i18n_account_voices_unsupported, "当前语音服务不支持在线拉取账号音色"),
        )
    }
}

private suspend fun fetchMiniMaxAccountVoices(
    config: MiniMaxTtsConfig,
    key: String,
): List<AccountVoice> {
    if (key.isBlank()) {
        throw SpeechFailure(
            SpeechErrorCode.CONFIGURATION,
            AppStrings.get(
                R.string.voice_i18n_config_required_field,
                "请先配置%1\$s",
                AppStrings.get(R.string.voice_i18n_field_minimax_tts_api_key, "MiniMax 播报 API Key"),
            ),
        )
    }
    val response = SpeechHttp.json(minimaxAccountVoicesRequest(config, key))
    return parseMiniMaxAccountVoices(response)
}

internal fun minimaxAccountVoicesRequest(config: MiniMaxTtsConfig, key: String): Request =
    SpeechHttp.jsonRequest(
        speechBaseUrl(config.baseUrl) + "/v1/get_voice",
        key,
        JSONObject().put("voice_type", "all"),
    ).build()

internal fun parseMiniMaxAccountVoices(response: JSONObject): List<AccountVoice> {
    val baseResp = response.optJSONObject("base_resp")
    if (baseResp != null) {
        val code = baseResp.optInt("status_code", 0)
        if (code != 0) throw minimaxFailure(code)
    }
    val seen = LinkedHashSet<String>()
    val result = mutableListOf<AccountVoice>()
    fun collect(field: String, category: AccountVoiceCategory) {
        val items = response.optJSONArray(field) ?: return
        for (i in 0 until items.length()) {
            if (result.size >= MAX_ACCOUNT_VOICES) return
            val obj = items.optJSONObject(i) ?: continue
            val id = obj.optString("voice_id").trim()
            if (id.isEmpty() || !seen.add(id)) continue
            val name = obj.optString("voice_name").trim().ifEmpty { id }
            val desc = extractDescription(obj.opt("description"))
            result += AccountVoice(
                id = id,
                name = name,
                category = category,
                description = desc,
            )
        }
    }
    // 优先展示用户自己复刻和设计的音色，方便快速定位。
    collect("voice_cloning", AccountVoiceCategory.CLONED)
    collect("voice_generation", AccountVoiceCategory.DESIGNED)
    collect("system_voice", AccountVoiceCategory.SYSTEM)
    return result
}

private suspend fun fetchGeminiAccountVoices(
    config: GeminiTtsConfig,
    key: String,
): List<AccountVoice> {
    if (key.isBlank()) {
        throw SpeechFailure(
            SpeechErrorCode.CONFIGURATION,
            AppStrings.get(
                R.string.voice_i18n_config_required_field,
                "请先配置%1\$s",
                AppStrings.get(R.string.voice_i18n_field_gemini_tts_api_key, "Gemini 播报 API Key"),
            ),
        )
    }
    val seen = LinkedHashSet<String>()
    val collected = mutableListOf<AccountVoice>()
    val visitedTokens = mutableSetOf<String>()
    var pageToken: String? = null
    for (page in 0 until MAX_GEMINI_VOICE_PAGES) {
        val response = SpeechHttp.json(geminiAccountVoicesRequest(config, key, pageToken))
        val (voices, nextToken) = parseGeminiAccountVoicesPage(response)
        for (voice in voices) {
            if (collected.size >= MAX_ACCOUNT_VOICES) break
            if (seen.add(voice.id)) collected += voice
        }
        if (collected.size >= MAX_ACCOUNT_VOICES || nextToken.isNullOrBlank() || !visitedTokens.add(nextToken)) {
            break
        }
        pageToken = nextToken
    }
    return collected.sortedBy { voiceCategoryOrder(it.category) }
}

internal fun geminiAccountVoicesRequest(
    config: GeminiTtsConfig,
    key: String,
    pageToken: String? = null,
): Request {
    val urlBuilder = (speechBaseUrl(config.baseUrl) + "/v1beta/voices").toHttpUrl().newBuilder()
    pageToken?.trim()?.takeIf { it.isNotEmpty() }?.let {
        urlBuilder.addQueryParameter("pageToken", it)
    }
    return Request.Builder()
        .url(urlBuilder.build())
        .header("x-goog-api-key", key.trim())
        .get()
        .build()
}

internal fun parseGeminiAccountVoicesPage(response: JSONObject): Pair<List<AccountVoice>, String?> {
    if (response.has("error") && !response.isNull("error")) {
        throw geminiFailure(response.optJSONObject("error"))
    }
    val items = response.optJSONArray("voices") ?: JSONArray()
    val voices = buildList {
        for (i in 0 until items.length()) {
            val obj = items.optJSONObject(i) ?: continue
            val id = firstNonBlank(
                obj.optString("voice_id"),
                obj.optString("voiceId"),
                obj.optString("id"),
                obj.optString("name").substringAfterLast('/'),
            )
            if (id.isEmpty()) continue
            val displayName = firstNonBlank(
                obj.optString("display_name"),
                obj.optString("displayName"),
                id,
            )
            val rawType = firstNonBlank(obj.optString("type"), obj.optString("voice_type")).uppercase()
            val category = when {
                rawType.contains("REPLICAT") || rawType.contains("CLON") -> AccountVoiceCategory.CLONED
                rawType.contains("PROMPT") || rawType.contains("DESIGN") -> AccountVoiceCategory.DESIGNED
                rawType.contains("PREBUILT") || rawType.contains("SYSTEM") -> AccountVoiceCategory.SYSTEM
                id.startsWith("voice_") -> AccountVoiceCategory.DESIGNED
                else -> AccountVoiceCategory.OTHER
            }
            val language = firstNonBlank(obj.optString("language_code"), obj.optString("languageCode"))
            val description = firstNonBlank(
                extractDescription(obj.opt("description")),
                listOfNotNull(
                    obj.optString("gender").trim().ifEmpty { null },
                    obj.optString("accent").trim().ifEmpty { null },
                ).joinToString(" · "),
            )
            add(
                AccountVoice(
                    id = id,
                    name = displayName,
                    category = category,
                    description = description,
                    language = language,
                ),
            )
        }
    }
    val nextToken = firstNonBlank(
        response.optString("next_page_token"),
        response.optString("nextPageToken"),
    ).ifEmpty { null }
    return voices to nextToken
}

private fun extractDescription(raw: Any?): String = when (raw) {
    is String -> raw.trim().take(MAX_DESCRIPTION_CHARS)
    is JSONArray -> (0 until raw.length())
        .mapNotNull { raw.optString(it).trim().ifEmpty { null } }
        .joinToString("；")
        .take(MAX_DESCRIPTION_CHARS)
    else -> ""
}

private fun firstNonBlank(vararg values: String): String =
    values.firstOrNull { it.isNotBlank() }?.trim().orEmpty()

private fun voiceCategoryOrder(category: AccountVoiceCategory): Int = when (category) {
    AccountVoiceCategory.CLONED -> 0
    AccountVoiceCategory.DESIGNED -> 1
    AccountVoiceCategory.SYSTEM -> 2
    AccountVoiceCategory.OTHER -> 3
}

private const val FETCH_VOICES_TIMEOUT_MS = 20_000L
private const val MAX_GEMINI_VOICE_PAGES = 5
private const val MAX_ACCOUNT_VOICES = 500
private const val MAX_DESCRIPTION_CHARS = 160
