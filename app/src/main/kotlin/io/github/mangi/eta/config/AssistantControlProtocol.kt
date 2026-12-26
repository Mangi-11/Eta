package io.github.mangi.eta.config

import io.github.mangi.eta.BuildConfig

/**
 * Eta App 与 system_server 助理管理后端之间的实时同步协议。
 *
 * 持久化仍以 `eta_prefs`（RemotePreferences）为跨重启事实源；当模块热更新未重启或框架
 * 偏好推送延迟/中断时，设置页额外通过受 `signature` 权限、协议版本与发送者 UID 共同校验的
 * 有序广播直达 system_server，确保电源键目标与自动接管开关实时生效。
 */
internal object AssistantControlProtocol {
    const val VERSION = 1

    const val ACTION_SYNC_SELECTION =
        "io.github.mangi.eta.action.SYNC_ASSISTANT_SELECTION"
    const val PERMISSION =
        "${BuildConfig.APPLICATION_ID}.permission.CONTROL_ASSISTANT_SELECTION"
    const val RECEIVER_PACKAGE = "android"

    const val EXTRA_PROTOCOL_VERSION = "protocol_version"
    const val EXTRA_TARGET = "power_key_assistant_target"
    const val EXTRA_AUTO_CONFIG = "assistant_auto_config"

    const val RESULT_UNAVAILABLE = 0
    const val RESULT_APPLIED = 1
    const val RESULT_REJECTED = 2

    fun parseTarget(raw: String?): PowerAssistantTarget? =
        PowerAssistantTarget.entries.firstOrNull { it.persistedValue == raw }

    fun isRequestValid(
        action: String?,
        ordered: Boolean,
        protocolVersion: Int,
        senderUid: Int,
        appUid: Int,
        target: PowerAssistantTarget?,
    ): Boolean =
        action == ACTION_SYNC_SELECTION &&
            ordered &&
            protocolVersion == VERSION &&
            senderUid >= 0 &&
            senderUid == appUid &&
            target != null
}
