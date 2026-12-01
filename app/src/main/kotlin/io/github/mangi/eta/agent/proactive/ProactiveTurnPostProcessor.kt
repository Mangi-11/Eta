package io.github.mangi.eta.agent.proactive

import io.github.mangi.eta.data.model.ProactiveSettings
import io.github.mangi.eta.data.model.ProactiveGoalStatus
import kotlinx.serialization.encodeToString
import android.content.Context
import androidx.room.withTransaction
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.db.ProactiveGoalEntity
import io.github.mangi.eta.data.model.ProactiveGoalStep
import io.github.mangi.eta.data.model.ProactiveMessageMeta
import io.github.mangi.eta.data.model.ProactiveTurnOrigin
import io.github.mangi.eta.data.repository.ProactiveGoalRepository
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import java.time.ZoneId
import java.util.UUID
import kotlinx.serialization.json.Json

/** 按触发范围写入卡片，自动检查只能更新本次检查的目标。 */
internal object ProactiveTurnPostProcessor {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun process(
        context: Context, runId: String, text: String, origin: ProactiveTurnOrigin,
        sourceId: String? = null, now: Long = System.currentTimeMillis(),
    ): ProactiveMessageMeta {
        return process(EtaDatabase.get(context), RuntimeConfigRepository.proactiveSettings(), runId, text, origin, sourceId, now)
    }

    internal suspend fun process(
        database: EtaDatabase, settings: ProactiveSettings, runId: String, text: String,
        origin: ProactiveTurnOrigin, sourceId: String?, now: Long,
    ): ProactiveMessageMeta {
        val parsed = ProactiveFenceParser.parse(text)
        return database.withTransaction {
            val dao = database.proactiveDao()
            val zone = ZoneId.systemDefault()
            val created = if (origin == ProactiveTurnOrigin.HUMAN) parsed.goalsCreated.mapIndexed { index, card ->
                val id = UUID.nameUUIDFromBytes("eta-goal:$runId:$index".toByteArray()).toString()
                val time = ProactiveFenceParser.parseTime(card.checkTime)
                val firstAt = ProactiveFenceParser.firstCheck(card.firstCheck, zone)
                val goal = ProactiveGoalEntity(id, card.title, card.why, card.category,
                    stepsJson = ProactiveGoalRepository.encodeSteps(card.steps.map { ProactiveGoalStep(it) }),
                    checkEveryHours = card.checkEveryHours, checkHour = time.hour, checkMinute = time.minute,
                    dueDate = card.due, lastNote = card.firstCheck?.take(500)?.takeIf { firstAt == null },
                    createdAt = now, updatedAt = now)
                val requested = firstAt?.takeIf { it > now }
                if (dao.goal(id) == null) dao.saveGoal(goal.copy(nextCheckAt =
                    requested?.let { ProactiveScheduleCalculator.deferQuiet(it, settings, zone) }
                        ?: ProactiveScheduleCalculator.nextGoalCheck(now, goal, settings, zone)))
                card.copy(goalId = id)
            } else emptyList()
            val updates = parsed.goalUpdates.distinctBy { it.goalId }.mapNotNull { card ->
                val allowed = when (origin) {
                    ProactiveTurnOrigin.HUMAN, ProactiveTurnOrigin.HEARTBEAT -> true
                    ProactiveTurnOrigin.GOAL_CHECK -> sourceId == card.goalId
                    else -> false
                }
                if (!allowed) return@mapNotNull null
                val goal = dao.goal(card.goalId) ?: return@mapNotNull null
                if (origin.isProactive && (!goal.enabled || !ProactiveGoalStatus.schedules(goal.status))) return@mapNotNull null
                val steps = ProactiveGoalRepository.steps(goal)
                val completed = card.completedSteps.filter { it <= steps.size }
                val updated = goal.copy(
                    progress = if (card.status == "done") 100 else card.progress,
                    status = when {
                        card.status == "done" -> ProactiveGoalStatus.DONE
                        !ProactiveGoalStatus.schedules(goal.status) -> goal.status
                        card.status == "attention" -> ProactiveGoalStatus.ATTENTION
                        else -> ProactiveGoalStatus.ACTIVE
                    },
                    lastNote = card.note.takeIf(String::isNotBlank),
                    stepsJson = ProactiveGoalRepository.encodeSteps(steps.mapIndexed { index, step ->
                        step.copy(completed = step.completed || index + 1 in completed)
                    }),
                    updatedAt = now,
                )
                dao.saveGoal(updated.copy(nextCheckAt = updated.nextCheckAt.takeIf { ProactiveGoalStatus.schedules(updated.status) }))
                card.copy(progress = updated.progress, completedSteps = completed, goalTitle = goal.title)
            }
            ProactiveMessageMeta(updates, created, parsed.feed.takeIf {
                origin in setOf(ProactiveTurnOrigin.FEED, ProactiveTurnOrigin.HUMAN, ProactiveTurnOrigin.HEARTBEAT)
            }.orEmpty())
        }
    }

    fun encode(meta: ProactiveMessageMeta): String? = if (meta.isEmpty) null else json.encodeToString(meta)
    fun decode(value: String?): ProactiveMessageMeta? =
        value?.let { runCatching { json.decodeFromString<ProactiveMessageMeta>(it) }.getOrNull() }
}
