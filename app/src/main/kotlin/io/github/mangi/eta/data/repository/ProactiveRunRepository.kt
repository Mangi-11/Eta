package io.github.mangi.eta.data.repository

import io.github.mangi.eta.data.model.ProactiveTurnOrigin
import android.content.Context
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.db.ProactiveRunEntity

/** 运行日志包括静默、失败及取消结果。 */
internal object ProactiveRunRepository {
    @Volatile private var appContext: Context? = null

    fun init(context: Context) { appContext = context.applicationContext }
    private fun dao(context: Context?) = EtaDatabase.get(context ?: checkNotNull(appContext)).proactiveDao()

    fun observe(limit: Int = 100, context: Context? = null) = dao(context).observeRuns(limit.coerceIn(1, 200))
    suspend fun get(id: String, context: Context? = null) = dao(context).run(id)
    suspend fun latestFinished(origin: ProactiveTurnOrigin, now: Long, context: Context? = null) =
        dao(context).latestFinishedRun(origin.wireValue, now)
    suspend fun save(run: ProactiveRunEntity, context: Context? = null) = dao(context).saveRun(run)
    suspend fun recoverInterrupted(context: Context? = null) =
        dao(context).failInterruptedRuns("上次运行因进程退出而中断", System.currentTimeMillis())
}
