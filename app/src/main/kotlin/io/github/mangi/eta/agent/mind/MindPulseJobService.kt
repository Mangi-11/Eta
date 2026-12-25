package io.github.mangi.eta.agent.mind

import android.app.job.JobParameters
import android.app.job.JobService
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 承载系统 `JobScheduler` 空闲/周期性低频心智维护窗口的后台服务（0 轮询，受系统省电配额统一调度）。
 */
class MindPulseJobService : JobService() {
    private val jobScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = ConcurrentHashMap<Int, RunningJob>()

    private class RunningJob(
        val stoppedBySystem: AtomicBoolean = AtomicBoolean(false),
    ) {
        @Volatile
        var job: Job? = null
    }

    override fun onStartJob(params: JobParameters?): Boolean {
        val jobParameters = params ?: return false
        val jobId = jobParameters.jobId
        val appContext = applicationContext
        val entry = RunningJob()
        activeJobs.put(jobId, entry)?.let { previous ->
            previous.stoppedBySystem.set(true)
            previous.job?.cancel()
        }
        entry.job = jobScope.launch {
            try {
                MindPulseCoordinator.runScheduledJobPass(appContext, jobId = jobId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                AndroidAgentLogger.warn("Agent mind pulse job failed: type=${failure.safeLogType()}")
            } finally {
                activeJobs.remove(jobId, entry)
                if (!entry.stoppedBySystem.get()) {
                    runCatching { jobFinished(jobParameters, false) }
                }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        val jobId = params?.jobId ?: return false
        activeJobs.remove(jobId)?.let { running ->
            running.stoppedBySystem.set(true)
            running.job?.cancel()
        }
        return false
    }
}
