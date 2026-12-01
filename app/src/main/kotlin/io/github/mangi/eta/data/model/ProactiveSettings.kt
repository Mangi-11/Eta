package io.github.mangi.eta.data.model

import kotlinx.serialization.Serializable

@Serializable
internal enum class ProactivityLevel { LOW, BALANCED, HIGH }

@Serializable
internal enum class ApprovalGateScope { ALL_TURNS, PROACTIVE_ONLY }

/** 任务绑定使用本地模型 ID，模型停用后回退到当前默认模型。 */
@Serializable
internal data class TaskModelBinding(
    val modelId: String? = null,
    val reasoningEffort: String? = null,
)

@Serializable
internal data class ProactiveSettings(
    val enabled: Boolean = true,
    val proactivityLevel: ProactivityLevel = ProactivityLevel.BALANCED,
    val quietHoursEnabled: Boolean = true,
    val quietStartHour: Int = 23,
    val quietStartMinute: Int = 0,
    val quietEndHour: Int = 7,
    val quietEndMinute: Int = 30,
    val feedEnabled: Boolean = true,
    val feedHour: Int = 8,
    val feedMinute: Int = 0,
    val feedPreferences: String = "",
    val approvalGateEnabled: Boolean = true,
    val approvalGateScope: ApprovalGateScope = ApprovalGateScope.ALL_TURNS,
    val assistantChatModel: TaskModelBinding = TaskModelBinding(),
    val heartbeatCheckModel: TaskModelBinding = TaskModelBinding(),
    val feedDigestModel: TaskModelBinding = TaskModelBinding(),
    val routineDefaultModel: TaskModelBinding = TaskModelBinding(),
    val heartbeatEnabled: Boolean = true,
    val heartbeatIntervalMinutes: Int = 30,
    val heartbeatSkipWhenBusy: Boolean = true,
    val backgroundLocalInspection: Boolean = true,
) {
    val periodicHeartbeatEnabled get() = enabled && heartbeatEnabled && heartbeatIntervalMinutes > 0
    val effectiveHeartbeatIntervalMinutes get() = if (heartbeatIntervalMinutes > 0)
        heartbeatIntervalMinutes.coerceIn(5, 1440) else 0

    fun bindingFor(origin: ProactiveTurnOrigin): TaskModelBinding = when (origin) {
        ProactiveTurnOrigin.HUMAN -> assistantChatModel
        ProactiveTurnOrigin.BACKGROUND_JOB -> TaskModelBinding()
        ProactiveTurnOrigin.ROUTINE -> routineDefaultModel
        ProactiveTurnOrigin.FEED -> feedDigestModel
        ProactiveTurnOrigin.GOAL_CHECK, ProactiveTurnOrigin.HEARTBEAT -> heartbeatCheckModel
    }
}
