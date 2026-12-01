package io.github.mangi.eta.data.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** 助理目标与运行记录的 Room 入口。 */
@Dao
internal interface ProactiveDao {
    @Query("SELECT * FROM proactive_goals ORDER BY created_at DESC, id")
    fun observeGoals(): Flow<List<ProactiveGoalEntity>>

    @Query("SELECT * FROM proactive_goals WHERE enabled = 1 AND status IN ('active', 'attention') ORDER BY next_check_at, id")
    suspend fun activeGoals(): List<ProactiveGoalEntity>

    @Query("SELECT * FROM proactive_goals WHERE id = :id")
    suspend fun goal(id: String): ProactiveGoalEntity?

    @Upsert
    suspend fun saveGoal(goal: ProactiveGoalEntity)

    @Query("DELETE FROM proactive_goals WHERE id = :id")
    suspend fun deleteGoal(id: String)

    @Query("SELECT * FROM proactive_runs ORDER BY started_at DESC, id LIMIT :limit")
    fun observeRuns(limit: Int): Flow<List<ProactiveRunEntity>>

    @Query("SELECT * FROM proactive_runs WHERE origin = :origin AND finished_at <= :now ORDER BY finished_at DESC, id DESC LIMIT 1")
    suspend fun latestFinishedRun(origin: String, now: Long): ProactiveRunEntity?

    @Query("SELECT * FROM proactive_runs WHERE id = :id")
    suspend fun run(id: String): ProactiveRunEntity?

    @Query("UPDATE proactive_runs SET status = 'failed', summary = :summary, finished_at = :now WHERE status = 'running'")
    suspend fun failInterruptedRunRows(summary: String, now: Long)

    @androidx.room.Transaction
    suspend fun failInterruptedRuns(summary: String, now: Long) {
        failInterruptedRunRows(summary, now)
        pruneRuns()
    }

    @Query("DELETE FROM proactive_runs WHERE id NOT IN (" +
        "SELECT id FROM proactive_runs ORDER BY started_at DESC, id DESC LIMIT 200)")
    suspend fun pruneRuns()

    @Upsert
    suspend fun saveRunRow(run: ProactiveRunEntity)

    @androidx.room.Transaction
    suspend fun saveRun(run: ProactiveRunEntity) {
        saveRunRow(run)
        pruneRuns()
    }
}
