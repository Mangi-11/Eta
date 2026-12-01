package io.github.mangi.eta.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** 助理主会话使用固定身份，重置内容时仍保留该身份。 */
internal object PersonalAssistantSession {
    const val CONVERSATION_ID = "eta_personal_assistant_main"
    const val KIND = "personal_assistant"
    const val TITLE = "个人助理"
}

@Serializable
internal enum class ProactiveTurnOrigin(val wireValue: String) {
    HUMAN("human"),
    BACKGROUND_JOB("background_job"),
    ROUTINE("routine"),
    FEED("feed"),
    GOAL_CHECK("goal_check"), HEARTBEAT("heartbeat");

    val isProactive: Boolean get() = this == ROUTINE || this == FEED || this == GOAL_CHECK || this == HEARTBEAT

    companion object {
        fun fromWireValue(value: String?): ProactiveTurnOrigin =
            entries.firstOrNull { it.wireValue == value } ?: HUMAN
    }
}

internal object ProactiveGoalStatus {
    const val ACTIVE = "active"
    const val ATTENTION = "attention"
    const val PAUSED = "paused"
    const val DONE = "done"
    val all = setOf(ACTIVE, ATTENTION, PAUSED, DONE)

    fun schedules(status: String): Boolean = status == ACTIVE || status == ATTENTION
}

internal enum class ProactiveRunStatus(val wireValue: String) {
    RUNNING("running"), DELIVERED("delivered"), QUIET("quiet"), FAILED("failed"),
    CANCELLED("cancelled"), TIMEOUT("timeout"),
}

@Serializable
internal data class ProactiveGoalStep(val title: String, val completed: Boolean = false)

@Serializable
internal data class GoalUpdateCard(
    @SerialName("goal_id") val goalId: String,
    val progress: Int,
    val status: String,
    val note: String = "",
    @SerialName("completed_steps") val completedSteps: List<Int> = emptyList(),
    val goalTitle: String? = null,
)

@Serializable
internal data class GoalCreatedCard(
    val title: String,
    val why: String = "",
    val category: String = "",
    val due: String? = null,
    @SerialName("check_every_hours") val checkEveryHours: Int = 0,
    @SerialName("check_time") val checkTime: String = "09:00",
    val steps: List<String> = emptyList(),
    @SerialName("first_check") val firstCheck: String? = null,
    @SerialName("goal_id") val goalId: String? = null,
)

@Serializable
internal data class FeedBriefCard(
    val emoji: String = "",
    val title: String,
    val type: String,
    val body: String,
    val source: List<String> = emptyList(),
)

@Serializable
internal data class RoutineMeta(val taskId: String, val name: String)

@Serializable
internal data class ProactiveMessageMeta(
    val goalUpdates: List<GoalUpdateCard> = emptyList(),
    val goalsCreated: List<GoalCreatedCard> = emptyList(),
    val feed: List<FeedBriefCard> = emptyList(),
    val routine: RoutineMeta? = null,
) {
    val isEmpty: Boolean get() = goalUpdates.isEmpty() && goalsCreated.isEmpty() && feed.isEmpty() && routine == null
}
