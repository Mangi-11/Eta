package io.github.mangi.eta.data.repository

import io.github.mangi.eta.data.model.ProactiveGoalStatus
import kotlinx.serialization.encodeToString
import android.content.Context
import androidx.room.withTransaction
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.db.ProactiveGoalEntity
import io.github.mangi.eta.data.model.ProactiveGoalStep
import java.time.LocalDate
import kotlinx.serialization.json.Json

/** 校验并持久化目标，供调度器、助理工具和界面共用。 */
internal object ProactiveGoalRepository {
    @Volatile private var appContext: Context? = null
    private val json = Json { ignoreUnknownKeys = true }

    fun init(context: Context) { appContext = context.applicationContext }
    private fun db(context: Context?) = EtaDatabase.get(context ?: checkNotNull(appContext))

    fun observe(context: Context? = null) = db(context).proactiveDao().observeGoals()
    suspend fun active(context: Context? = null) = db(context).proactiveDao().activeGoals()
    suspend fun get(id: String, context: Context? = null) = db(context).proactiveDao().goal(id)
    suspend fun delete(id: String, context: Context? = null) = db(context).proactiveDao().deleteGoal(id)

    suspend fun save(goal: ProactiveGoalEntity, context: Context? = null) {
        val database = db(context)
        database.withTransaction {
            val dao = database.proactiveDao()
            dao.saveGoal(validate(rescheduleChangedGoal(dao.goal(goal.id), goal)))
        }
    }

    /** 使用事务内最新目标，避免检查结果覆盖同时提交的编辑。 */
    suspend fun update(
        id: String,
        context: Context? = null,
        transform: (ProactiveGoalEntity) -> ProactiveGoalEntity,
    ): ProactiveGoalEntity? {
        val database = db(context)
        return database.withTransaction {
            val dao = database.proactiveDao()
            val current = dao.goal(id) ?: return@withTransaction null
            validate(rescheduleChangedGoal(current, transform(current))).also {
                require(it.id == id)
                dao.saveGoal(it)
            }
        }
    }

    fun steps(goal: ProactiveGoalEntity): List<ProactiveGoalStep> = json.decodeFromString(goal.stepsJson)
    fun encodeSteps(steps: List<ProactiveGoalStep>): String = json.encodeToString(steps)

    private fun rescheduleChangedGoal(old: ProactiveGoalEntity?, goal: ProactiveGoalEntity): ProactiveGoalEntity {
        if (old == null || goal.nextCheckAt != old.nextCheckAt) return goal
        val cadenceChanged = old.checkEveryHours != goal.checkEveryHours ||
            old.checkHour != goal.checkHour || old.checkMinute != goal.checkMinute
        return if (cadenceChanged) goal.copy(nextCheckAt = null) else goal
    }

    private fun validate(goal: ProactiveGoalEntity): ProactiveGoalEntity {
        require(goal.id.isNotBlank() && goal.title.isNotBlank())
        require(goal.progress in 0..100 && goal.status in ProactiveGoalStatus.all)
        require(goal.checkEveryHours >= 0 && goal.checkHour in 0..23 && goal.checkMinute in 0..59)
        goal.dueDate?.let { require(LocalDate.parse(it).toString() == it) }
        steps(goal)
        return if (goal.enabled && ProactiveGoalStatus.schedules(goal.status)) goal else goal.copy(nextCheckAt = null)
    }
}
