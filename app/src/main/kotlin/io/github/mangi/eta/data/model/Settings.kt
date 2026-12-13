package io.github.mangi.eta.data.model

import kotlinx.serialization.Serializable

/** 冷启动进入应用主界面时的初始会话策略。 */
@Serializable
enum class StartupConversationMode(val persistedValue: String) {
    /** 每次冷启动进入空白新对话。 */
    NEW_CONVERSATION("new_conversation"),

    /** 恢复上次退出前的对话状态（包括退出前主动新建的空白对话）。 */
    RESUME_LAST("resume_last"),
    ;

    companion object {
        fun fromPersistedValue(value: String?): StartupConversationMode =
            entries.firstOrNull { it.persistedValue == value } ?: NEW_CONVERSATION
    }
}

@Serializable
data class Settings(
    val selectedProviderId: String? = null,
    val selectedModelId: String? = null,
    val memoryEnabled: Boolean = true,
    val startupConversationMode: StartupConversationMode = StartupConversationMode.NEW_CONVERSATION,
    val appearance: AppearanceSettings = AppearanceSettings(),
)
