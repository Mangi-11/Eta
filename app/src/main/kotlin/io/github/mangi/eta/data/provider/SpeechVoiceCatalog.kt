package io.github.mangi.eta.data.provider

import androidx.annotation.StringRes
import io.github.mangi.eta.R

internal data class SpeechVoicePreset(
    val id: String,
    @param:StringRes val name: Int,
    @param:StringRes val summary: Int? = null,
)

internal enum class AccountVoiceCategory {
    CLONED,
    DESIGNED,
    SYSTEM,
    OTHER,
}

/** 从厂商账号接口动态拉取的可用音色（如 MiniMax /v1/get_voice、Gemini /v1beta/voices）。 */
internal data class AccountVoice(
    val id: String,
    val name: String,
    val category: AccountVoiceCategory,
    val description: String = "",
    val language: String = "",
)

internal object SpeechVoiceCatalog {
    const val GROUP_QWEN = "qwen"
    const val GROUP_DOUBAO_V2 = "doubao_v2"
    const val GROUP_DOUBAO_V3 = "doubao_v3"
    const val GROUP_DOUBAO_ICL = "doubao_icl"
    const val GROUP_GEMINI = "gemini"
    const val GROUP_MINIMAX = "minimax"
    const val GROUP_MIMO = "mimo"
    const val GROUP_DEEPSEEK = "deepseek"
    const val GROUP_OPENAI = "openai"

    private val qwen = listOf(
        SpeechVoicePreset("Cherry", R.string.speech_voice_qwen_cherry, R.string.speech_voice_female),
        SpeechVoicePreset("Serena", R.string.speech_voice_qwen_serena, R.string.speech_voice_female),
        SpeechVoicePreset("Ethan", R.string.speech_voice_qwen_ethan, R.string.speech_voice_male),
        SpeechVoicePreset("Chelsie", R.string.speech_voice_qwen_chelsie, R.string.speech_voice_female),
        SpeechVoicePreset("Momo", R.string.speech_voice_qwen_momo, R.string.speech_voice_female),
        SpeechVoicePreset("Vivian", R.string.speech_voice_qwen_vivian, R.string.speech_voice_female),
        SpeechVoicePreset("Moon", R.string.speech_voice_qwen_moon, R.string.speech_voice_male),
        SpeechVoicePreset("Maia", R.string.speech_voice_qwen_maia, R.string.speech_voice_female),
        SpeechVoicePreset("Kai", R.string.speech_voice_qwen_kai, R.string.speech_voice_male),
        SpeechVoicePreset("Nofish", R.string.speech_voice_qwen_nofish, R.string.speech_voice_male),
        SpeechVoicePreset("Bella", R.string.speech_voice_qwen_bella, R.string.speech_voice_female),
        SpeechVoicePreset("Katerina", R.string.speech_voice_qwen_katerina, R.string.speech_voice_female),
        SpeechVoicePreset("Vincent", R.string.speech_voice_qwen_vincent, R.string.speech_voice_male),
        SpeechVoicePreset("Neil", R.string.speech_voice_qwen_neil, R.string.speech_voice_male),
        SpeechVoicePreset("Dylan", R.string.speech_voice_qwen_dylan, R.string.speech_voice_beijing_male),
        SpeechVoicePreset("Jada", R.string.speech_voice_qwen_jada, R.string.speech_voice_shanghai_female),
    )

    private val doubaoV2 = listOf(
        SpeechVoicePreset("zh_female_vv_uranus_bigtts", R.string.speech_voice_doubao_vv, R.string.speech_voice_female),
        SpeechVoicePreset("zh_female_xiaohe_uranus_bigtts", R.string.speech_voice_doubao_xiaohe, R.string.speech_voice_female),
        SpeechVoicePreset("zh_male_m191_uranus_bigtts", R.string.speech_voice_doubao_yunzhou, R.string.speech_voice_male),
        SpeechVoicePreset("zh_male_taocheng_uranus_bigtts", R.string.speech_voice_doubao_xiaotian, R.string.speech_voice_male),
        SpeechVoicePreset("zh_male_liufei_uranus_bigtts", R.string.speech_voice_doubao_liufei, R.string.speech_voice_male),
        SpeechVoicePreset("zh_female_qingxinnvsheng_uranus_bigtts", R.string.speech_voice_doubao_qingxin, R.string.speech_voice_female),
        SpeechVoicePreset("zh_female_cancan_uranus_bigtts", R.string.speech_voice_doubao_cancan, R.string.speech_voice_female),
        SpeechVoicePreset("zh_female_tianmeixiaoyuan_uranus_bigtts", R.string.speech_voice_doubao_xiaoyuan, R.string.speech_voice_female),
        SpeechVoicePreset("zh_female_tianmeitaozi_uranus_bigtts", R.string.speech_voice_doubao_taozi, R.string.speech_voice_female),
        SpeechVoicePreset("zh_female_shuangkuaisisi_uranus_bigtts", R.string.speech_voice_doubao_sisi, R.string.speech_voice_female),
        SpeechVoicePreset("zh_female_linjianvhai_uranus_bigtts", R.string.speech_voice_doubao_linjia, R.string.speech_voice_female),
        SpeechVoicePreset("zh_male_shaonianzixin_uranus_bigtts", R.string.speech_voice_doubao_zixin, R.string.speech_voice_male),
        SpeechVoicePreset("zh_male_wennuanahu_uranus_bigtts", R.string.speech_voice_doubao_ahu, R.string.speech_voice_male),
        SpeechVoicePreset("zh_male_ruyayichen_uranus_bigtts", R.string.speech_voice_doubao_yichen, R.string.speech_voice_male),
        SpeechVoicePreset("zh_male_jieshuoxiaoming_uranus_bigtts", R.string.speech_voice_doubao_xiaoming, R.string.speech_voice_male),
        SpeechVoicePreset("zh_male_shenyeboke_uranus_bigtts", R.string.speech_voice_doubao_podcast, R.string.speech_voice_male),
    )

    private val doubaoV3 = listOf(
        SpeechVoicePreset("multi_female_tuanzi_v3_uranus_bigtts", R.string.speech_voice_doubao_v3_tuanzi, R.string.speech_voice_multilingual_female),
        SpeechVoicePreset("multi_female_xiaohe_taiwan_v3_uranus_bigtts", R.string.speech_voice_doubao_v3_xiaohe, R.string.speech_voice_multilingual_female),
        SpeechVoicePreset("multi_male_m191_v3_uranus_bigtts", R.string.speech_voice_doubao_v3_yunzhou, R.string.speech_voice_multilingual_male),
        SpeechVoicePreset("multi_male_taocheng_v3_uranus_bigtts", R.string.speech_voice_doubao_v3_xiaotian, R.string.speech_voice_multilingual_male),
        SpeechVoicePreset("multi_female_wenroushunv_v3_uranus_bigtts", R.string.speech_voice_doubao_v3_wenroushunv, R.string.speech_voice_multilingual_female),
        SpeechVoicePreset("multi_female_wenrouxiaoya_v3_uranus_bigtts", R.string.speech_voice_doubao_v3_wenrouxiaoya, R.string.speech_voice_multilingual_female),
        SpeechVoicePreset("multi_female_zhixingnv_v3_uranus_bigtts", R.string.speech_voice_doubao_v3_zhixingnv, R.string.speech_voice_multilingual_female),
        SpeechVoicePreset("multi_male_youyoujunzi_v3_uranus_bigtts", R.string.speech_voice_doubao_v3_youyoujunzi, R.string.speech_voice_multilingual_male),
        SpeechVoicePreset("multi_male_yangguangqingnian_v3_uranus_bigtts", R.string.speech_voice_doubao_v3_yangguangqingnian, R.string.speech_voice_multilingual_male),
        SpeechVoicePreset("multi_male_ruyayichen_v3_uranus_bigtts", R.string.speech_voice_doubao_v3_yichen, R.string.speech_voice_multilingual_male),
        SpeechVoicePreset("multi_male_shenyeboke_v3_uranus_bigtts", R.string.speech_voice_doubao_v3_podcast, R.string.speech_voice_multilingual_male),
        SpeechVoicePreset("multi_female_dacey_v3_uranus_bigtts", R.string.speech_voice_doubao_v3_dacey, R.string.speech_voice_multilingual_female),
        SpeechVoicePreset("multi_male_jamie_v3_uranus_bigtts", R.string.speech_voice_doubao_v3_jamie, R.string.speech_voice_multilingual_male),
    )

    private val gemini = listOf(
        SpeechVoicePreset("Kore", R.string.speech_voice_gemini_kore, R.string.speech_voice_firm),
        SpeechVoicePreset("Puck", R.string.speech_voice_gemini_puck, R.string.speech_voice_upbeat),
        SpeechVoicePreset("Charon", R.string.speech_voice_gemini_charon, R.string.speech_voice_informative),
        SpeechVoicePreset("Aoede", R.string.speech_voice_gemini_aoede, R.string.speech_voice_breezy),
        SpeechVoicePreset("Zephyr", R.string.speech_voice_gemini_zephyr, R.string.speech_voice_bright),
        SpeechVoicePreset("Leda", R.string.speech_voice_gemini_leda, R.string.speech_voice_youthful),
        SpeechVoicePreset("Sulafat", R.string.speech_voice_gemini_sulafat, R.string.speech_voice_warm),
        SpeechVoicePreset("Achernar", R.string.speech_voice_gemini_achernar, R.string.speech_voice_soft),
    )

    private val minimax = listOf(
        SpeechVoicePreset("female-chengshu", R.string.speech_voice_minimax_mature, R.string.speech_voice_female),
        SpeechVoicePreset("female-tianmei", R.string.speech_voice_minimax_sweet, R.string.speech_voice_female),
        SpeechVoicePreset("female-shaonv", R.string.speech_voice_minimax_girl, R.string.speech_voice_female),
        SpeechVoicePreset("female-yujie", R.string.speech_voice_minimax_yujie, R.string.speech_voice_female),
        SpeechVoicePreset("male-qn-qingse", R.string.speech_voice_minimax_young, R.string.speech_voice_male),
        SpeechVoicePreset("male-qn-jingying", R.string.speech_voice_minimax_elite, R.string.speech_voice_male),
        SpeechVoicePreset("Chinese (Mandarin)_Reliable_Executive", R.string.speech_voice_minimax_executive, R.string.speech_voice_male),
        SpeechVoicePreset("Chinese (Mandarin)_News_Anchor", R.string.speech_voice_minimax_news, R.string.speech_voice_female),
    )

    private val mimo = listOf(
        SpeechVoicePreset("mimo_default", R.string.speech_voice_mimo_default),
        SpeechVoicePreset("冰糖", R.string.speech_voice_mimo_bingtang, R.string.speech_voice_chinese_female),
        SpeechVoicePreset("茉莉", R.string.speech_voice_mimo_moli, R.string.speech_voice_chinese_female),
        SpeechVoicePreset("苏打", R.string.speech_voice_mimo_suda, R.string.speech_voice_chinese_male),
        SpeechVoicePreset("白桦", R.string.speech_voice_mimo_baihua, R.string.speech_voice_chinese_male),
        SpeechVoicePreset("Mia", R.string.speech_voice_mimo_mia, R.string.speech_voice_english_female),
        SpeechVoicePreset("Chloe", R.string.speech_voice_mimo_chloe, R.string.speech_voice_english_female),
        SpeechVoicePreset("Milo", R.string.speech_voice_mimo_milo, R.string.speech_voice_english_male),
        SpeechVoicePreset("Dean", R.string.speech_voice_mimo_dean, R.string.speech_voice_english_male),
    )

    private val deepseek = listOf(
        SpeechVoicePreset("stella", R.string.speech_voice_deepseek_stella, R.string.speech_voice_female),
        SpeechVoicePreset("tide", R.string.speech_voice_deepseek_tide, R.string.speech_voice_male),
    )

    private val openai = listOf(
        SpeechVoicePreset("alloy", R.string.speech_voice_openai_alloy),
        SpeechVoicePreset("ash", R.string.speech_voice_openai_ash),
        SpeechVoicePreset("ballad", R.string.speech_voice_openai_ballad),
        SpeechVoicePreset("coral", R.string.speech_voice_openai_coral),
        SpeechVoicePreset("echo", R.string.speech_voice_openai_echo),
        SpeechVoicePreset("fable", R.string.speech_voice_openai_fable),
        SpeechVoicePreset("nova", R.string.speech_voice_openai_nova),
        SpeechVoicePreset("onyx", R.string.speech_voice_openai_onyx),
        SpeechVoicePreset("sage", R.string.speech_voice_openai_sage),
        SpeechVoicePreset("shimmer", R.string.speech_voice_openai_shimmer),
        SpeechVoicePreset("verse", R.string.speech_voice_openai_verse),
    )

    /** 豆包 2.0 与 3.0 同名主力音色的双向映射，切换世代时优先保持相近人设。 */
    private val doubaoV2ToV3 = mapOf(
        "zh_female_xiaohe_uranus_bigtts" to "multi_female_xiaohe_taiwan_v3_uranus_bigtts",
        "zh_male_m191_uranus_bigtts" to "multi_male_m191_v3_uranus_bigtts",
        "zh_male_taocheng_uranus_bigtts" to "multi_male_taocheng_v3_uranus_bigtts",
        "zh_male_ruyayichen_uranus_bigtts" to "multi_male_ruyayichen_v3_uranus_bigtts",
        "zh_male_shenyeboke_uranus_bigtts" to "multi_male_shenyeboke_v3_uranus_bigtts",
    )
    private val doubaoV3ToV2 = doubaoV2ToV3.entries.associate { (v2, v3) -> v3 to v2 }

    /** 兼容早期版本曾内置但官方 3.0 音色表不存在的预置 ID，升级后平滑迁移到有效 3.0 音色。 */
    private val legacyInvalidDoubaoV3Voices = mapOf(
        "multi_female_vv_v3_uranus_bigtts" to "multi_female_tuanzi_v3_uranus_bigtts",
        "multi_female_xiaohe_v3_uranus_bigtts" to "multi_female_xiaohe_taiwan_v3_uranus_bigtts",
        "multi_male_alex_v3_uranus_bigtts" to "multi_male_jamie_v3_uranus_bigtts",
    )

    fun normalizeDoubaoVoice(voice: String, voiceGroup: String): String {
        val trimmed = voice.trim()
        if (voiceGroup == GROUP_DOUBAO_V3) {
            return legacyInvalidDoubaoV3Voices[trimmed] ?: trimmed
        }
        return trimmed
    }

    fun presetsForGroup(group: String): List<SpeechVoicePreset> = when (group) {
        GROUP_QWEN -> qwen
        GROUP_DOUBAO_V2 -> doubaoV2
        GROUP_DOUBAO_V3 -> doubaoV3
        GROUP_DOUBAO_ICL -> emptyList()
        GROUP_GEMINI -> gemini
        GROUP_MINIMAX -> minimax
        GROUP_MIMO -> mimo
        GROUP_DEEPSEEK -> deepseek
        GROUP_OPENAI -> openai
        else -> emptyList()
    }

    /**
     * 切换模型导致音色分组变化时，只自动迁移原分组的内置预置音色，避免跨代调用触发资源不匹配；
     * 用户手工填写的自定义音色 ID 始终原样保留。
     */
    fun reconcileVoiceForGroup(
        currentVoice: String,
        previousGroup: String,
        nextGroup: String,
    ): String {
        if (previousGroup == nextGroup) return currentVoice
        val trimmed = normalizeDoubaoVoice(currentVoice, previousGroup)
        val nextPresets = presetsForGroup(nextGroup)
        if (trimmed.isNotEmpty() && nextPresets.any { it.id == trimmed }) {
            return trimmed
        }
        val previousPresets = presetsForGroup(previousGroup)
        val wasBuiltInOrBlank = trimmed.isEmpty() ||
            previousPresets.any { it.id == trimmed } ||
            (previousGroup == GROUP_DOUBAO_V3 && currentVoice.trim() in legacyInvalidDoubaoV3Voices)
        if (!wasBuiltInOrBlank) {
            return currentVoice
        }
        if (previousGroup == GROUP_DOUBAO_V2 && nextGroup == GROUP_DOUBAO_V3) {
            doubaoV2ToV3[trimmed]?.let { return it }
        } else if (previousGroup == GROUP_DOUBAO_V3 && nextGroup == GROUP_DOUBAO_V2) {
            doubaoV3ToV2[trimmed]?.let { return it }
        }
        return nextPresets.firstOrNull()?.id.orEmpty()
    }
}
