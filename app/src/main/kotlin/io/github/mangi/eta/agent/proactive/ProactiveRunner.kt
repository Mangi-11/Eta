package io.github.mangi.eta.agent.proactive

import io.github.mangi.eta.R
import io.github.mangi.eta.agent.runtime.AgentRuntimeService
import io.github.mangi.eta.data.model.PersonalAssistantSession
import io.github.mangi.eta.data.model.ProactiveMessageMeta
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import io.github.mangi.eta.data.model.ProactiveGoalStatus
import android.content.Context
import android.os.PowerManager
import androidx.room.withTransaction
import io.github.mangi.eta.agent.runtime.AgentExecutionService
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeClient
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeWire
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.db.ProactiveGoalEntity
import io.github.mangi.eta.data.db.ProactiveRunEntity
import io.github.mangi.eta.data.model.ProactiveRunStatus
import io.github.mangi.eta.data.model.ProactiveSettings
import io.github.mangi.eta.data.model.ProactiveTurnOrigin
import io.github.mangi.eta.data.model.ReasoningEffort
import io.github.mangi.eta.data.model.RoutineMeta
import io.github.mangi.eta.data.repository.ProactiveGoalRepository
import io.github.mangi.eta.data.repository.ProactiveRunRepository
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** 后台任务与交互会话分别执行，通过事务交付主动结果。 */
internal object ProactiveRunner {
    private const val TIMEOUT_MS = 300_000L
    private const val MAX_ACTIVE_CHECKS = 2
    private const val FEED_LABEL = "每日动态简报"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val active = ConcurrentHashMap<String, Execution>()
    private val activeCount = MutableStateFlow(0)

    private fun reserve(key: String, execution: Execution, requireIdle: Boolean = false): Boolean = synchronized(active) {
        if (requireIdle && (active.isNotEmpty() ||
                AgentRuntimeService.hasActiveConversationRun(PersonalAssistantSession.CONVERSATION_ID))
        ) return@synchronized false
        if (!hasCapacity() || active.putIfAbsent(key, execution) != null) return@synchronized false
        activeCount.value = active.size
        true
    }

    private fun release(context: Context, key: String, execution: Execution) {
        synchronized(active) {
            if (!active.remove(key, execution)) return
            activeCount.value = active.size
        }
        requestScheduleReconciliation(context)
    }

    internal fun requestScheduleReconciliation(context: Context) {
        val app = context.applicationContext
        scope.launch {
            runCatching { ProactiveAlarmScheduler.reconcile(app) }
                .onFailure { AndroidAgentLogger.warn("Proactive reschedule failed: type=${it.javaClass.simpleName}") }
        }
    }
    private val startup = Mutex()
    private var recovered = false

    private data class Execution(val runId: String, val job: Job)
    internal data class Result(val status: ProactiveRunStatus, val summary: String, val notified: Boolean = false)

    internal suspend fun recover(context: Context): Unit = startup.withLock {
        if (!recovered) {
            ProactiveRunRepository.recoverInterrupted(context)
            recovered = true
        }
    }

    suspend fun runFeedNow(context: Context): String? = launch(context, ProactiveTurnOrigin.FEED, "feed", FEED_LABEL)

    suspend fun runHeartbeatNow(context: Context): String? =
        launch(context, ProactiveTurnOrigin.HEARTBEAT, "heartbeat", context.getString(R.string.assistant_heartbeat_title))

    internal suspend fun scheduledHeartbeat(context: Context, due: Long): String? =
        launch(context, ProactiveTurnOrigin.HEARTBEAT, "heartbeat",
            context.getString(R.string.assistant_heartbeat_title), scheduledAt = due)

    suspend fun checkGoalNow(context: Context, goalId: String): String? {
        val goal = ProactiveGoalRepository.get(goalId, context)?.takeIf { it.enabled && ProactiveGoalStatus.schedules(it.status) } ?: return null
        return launch(context, ProactiveTurnOrigin.GOAL_CHECK, goal.id, goal.title, goal)
    }

    internal suspend fun scheduledFeed(context: Context, due: Long): String? =
        launch(context, ProactiveTurnOrigin.FEED, "feed", FEED_LABEL, scheduledAt = due)

    internal suspend fun scheduledGoal(context: Context, goal: ProactiveGoalEntity): String? =
        launch(context, ProactiveTurnOrigin.GOAL_CHECK, goal.id, goal.title, goal, goal.nextCheckAt)

    internal fun hasActiveChecks() = active.isNotEmpty()

    internal fun hasCapacity() = active.size < MAX_ACTIVE_CHECKS

    internal fun isActive(origin: ProactiveTurnOrigin, sourceId: String) = active.containsKey("${origin.wireValue}:$sourceId")

    fun cancel(runId: String): Boolean {
        val execution = active.values.firstOrNull { it.runId == runId } ?: return false
        execution.job.cancel()
        return true
    }

    private suspend fun launch(
        context: Context, origin: ProactiveTurnOrigin, sourceId: String, label: String,
        goal: ProactiveGoalEntity? = null, scheduledAt: Long? = null,
    ): String? {
        val app = context.applicationContext
        recover(app)
        val settings = RuntimeConfigRepository.proactiveSettings()
        if (!settings.enabled || origin == ProactiveTurnOrigin.FEED && scheduledAt != null && !settings.feedEnabled) return null
        val key = "${origin.wireValue}:$sourceId"
        val periodicHeartbeat = origin == ProactiveTurnOrigin.HEARTBEAT && scheduledAt != null
        if (periodicHeartbeat && !settings.periodicHeartbeatEnabled) return null
        val runId = if (scheduledAt != null && (origin == ProactiveTurnOrigin.FEED || periodicHeartbeat)) {
            "${origin.wireValue}-alarm-$scheduledAt"
        } else "${origin.wireValue}-${UUID.randomUUID()}"
        val run = ProactiveRunEntity(runId, origin.wireValue, sourceId, label,
            status = ProactiveRunStatus.RUNNING.wireValue, startedAt = System.currentTimeMillis())
        val lease = "proactive:$runId"
        if (ProactiveRunRepository.get(runId, app) != null) return null
        val leased = AtomicBoolean(false)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                if (!leased.get()) {
                    finish(app, run, origin, settings, ProactiveRunStatus.FAILED, "系统未允许启动后台执行服务")
                    return@launch
                }
                val permissions = io.github.mangi.eta.agent.runtime.AgentRuntimePolicy.permissions(
                    io.github.mangi.eta.config.Prefs.localAgentPreferences(),
                )
                val config = RuntimeConfigRepository.proactiveModelConfigFor(origin, goal?.modelId,
                    ReasoningEffort.fromWireValue(goal?.reasoningEffort))?.let { base ->
                    base.copy(
                        terminalTools = false, browserTools = permissions.browserTools,
                        deviceDirectTools = permissions.deviceDirectTools,
                        deviceSensitiveReadTools = permissions.deviceSensitiveReadTools,
                        deviceSensitiveActionTools = false, subagentTools = false,
                    )
                }
                val resolved = run.copy(modelLabel = config?.let {
                    listOf(it.providerName, it.modelDisplayName.ifBlank { it.model }).filter(String::isNotBlank).joinToString(" / ")
                }.orEmpty())
                if (config == null) {
                    finish(app, resolved, origin, settings, ProactiveRunStatus.FAILED, "没有可用的助理模型")
                    return@launch
                }
                val request = AgentRuntimeWire.RunRequest(
                    runId = runId, prompt = ProactivePromptBuilder.trigger(origin, label, goal),
                    config = config, images = emptyList(), proactiveOrigin = origin, proactiveSourceId = sourceId,
                )
                execute(app, resolved, origin, settings, request, TIMEOUT_MS, allowQuiet = true)
            } catch (cancelled: CancellationException) {
                withContext(NonCancellable) {
                    val saved = ProactiveRunRepository.get(runId, app)
                    if (saved == null || saved.status == ProactiveRunStatus.RUNNING.wireValue) {
                        finish(app, saved ?: run, origin, settings, ProactiveRunStatus.CANCELLED, "运行已取消")
                    }
                }
                throw cancelled
            } catch (failure: Exception) {
                AndroidAgentLogger.warn("Proactive run failed: type=${failure.javaClass.simpleName}")
                val saved = ProactiveRunRepository.get(runId, app)
                if (saved == null || saved.status == ProactiveRunStatus.RUNNING.wireValue) {
                    finish(app, saved ?: run, origin, settings, ProactiveRunStatus.FAILED, "助理任务运行失败")
                }
            }
        }
        val execution = Execution(runId, job)
        val reserved = reserve(key, execution, requireIdle = periodicHeartbeat && settings.heartbeatSkipWhenBusy)
        if (!reserved) {
            job.cancel()
            return null
        }
        val leaseAcquired = AgentExecutionService.acquire(app, lease) { execution.job.cancel() }
        leased.set(leaseAcquired)
        val wakeLock = if (leaseAcquired) acquireWakeLock(app) else null
        job.invokeOnCompletion {
            release(app, key, execution)
            if (leaseAcquired) AgentExecutionService.release(lease)
            runCatching { wakeLock?.let { if (it.isHeld) it.release() } }
        }
        job.start()
        return runId
    }

    /** 例程已在定时任务执行器中取得前台租约和唤醒锁。 */
    suspend fun executeRoutine(
        context: Context, run: ProactiveRunEntity, request: AgentRuntimeWire.RunRequest,
        timeoutMs: Long, allowQuiet: Boolean, silent: Boolean,
    ): Result {
        recover(context)
        val settings = RuntimeConfigRepository.proactiveSettings()
        if (!settings.enabled) return finish(context, run, ProactiveTurnOrigin.ROUTINE, settings,
            ProactiveRunStatus.QUIET, "主动助理已关闭")
        val key = "routine:${checkNotNull(run.sourceId)}"
        val execution = Execution(run.id, checkNotNull(currentCoroutineContext()[Job]))
        val deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs
        try {
            val reserved = withTimeoutOrNull(timeoutMs) {
                while (!reserve(key, execution)) activeCount.first { hasCapacity() && !active.containsKey(key) }
                true
            } == true
            if (!reserved) return finish(context, run, ProactiveTurnOrigin.ROUTINE, settings,
                ProactiveRunStatus.TIMEOUT, "等待主动任务执行位置超时")
            return execute(context, run, ProactiveTurnOrigin.ROUTINE, settings, request,
                (deadline - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(1), allowQuiet, silent)
        } finally {
            release(context, key, execution)
        }
    }

    private suspend fun execute(
        context: Context, run: ProactiveRunEntity, origin: ProactiveTurnOrigin, settings: ProactiveSettings,
        request: AgentRuntimeWire.RunRequest, timeoutMs: Long, allowQuiet: Boolean, silent: Boolean = false,
    ): Result {
        ProactiveRunRepository.save(run, context)
        val client = AgentRuntimeClient(context, AndroidAgentLogger)
        try {
            val response = withTimeout(timeoutMs) { runInterruptible { client.run(request) { } } }
            if (!response.ok) return finish(context, run, origin, settings, ProactiveRunStatus.FAILED,
                response.error?.take(300) ?: "模型未完成任务")
            val report = if (origin == ProactiveTurnOrigin.ROUTINE)
                io.github.mangi.eta.agent.scheduler.ScheduledTaskRunReportRegistry.consume(run.id) else null
            val noChange = report?.outcome ==
                io.github.mangi.eta.agent.scheduler.ScheduledTaskReportedOutcome.Outcome.NO_CHANGE
            val (quiet, responseText) = ProactiveFenceParser.splitQuiet(ProactiveFenceParser.stripFences(response.content))
            val heartbeat = origin == ProactiveTurnOrigin.HEARTBEAT
            val text = if (responseText.isBlank() && report != null && !noChange && (!allowQuiet || !quiet)) report.summary.take(1200) else responseText
            val now = System.currentTimeMillis()
            val database = EtaDatabase.get(context)
            val liveSettings = RuntimeConfigRepository.proactiveSettings()
            val event = database.withTransaction {
                val activeGoal = if (origin == ProactiveTurnOrigin.GOAL_CHECK && run.sourceId != null)
                    database.proactiveDao().goal(run.sourceId)?.let { it.enabled && ProactiveGoalStatus.schedules(it.status) } == true else true
                if (!liveSettings.enabled || !activeGoal) {
                    ProactiveRunRepository.save(run.copy(status = ProactiveRunStatus.QUIET.wireValue,
                        summary = "任务在执行期间已停用", finishedAt = now), context)
                    return@withTransaction null
                }
                val cards = ProactiveTurnPostProcessor.process(context, run.id, response.content, origin, run.sourceId, now)
                val meta = if (origin == ProactiveTurnOrigin.ROUTINE) cards.copy(routine =
                    RoutineMeta(checkNotNull(run.sourceId), run.label)) else cards
                advanceGoal(context, origin, run.sourceId, now, liveSettings, ProactiveRunStatus.DELIVERED)
                val suppressAck = quiet && (!heartbeat || text.isBlank() && meta.feed.isEmpty())
                if (shouldSuppressDelivery(text, meta, suppressAck || noChange, allowQuiet, silent)) {
                    ProactiveRunRepository.save(run.copy(status = ProactiveRunStatus.QUIET.wireValue,
                        summary = ProactiveMainSessionMerger.summary(text, cards).take(300), finishedAt = now), context)
                    null
                } else {
                    ProactiveMainSessionMerger.append(database, run, text, meta, now)
                }
            }
            if (event == null) {
                val committed = ProactiveRunRepository.get(run.id, context)
                val status = if (committed?.status == ProactiveRunStatus.DELIVERED.wireValue) ProactiveRunStatus.DELIVERED
                    else ProactiveRunStatus.QUIET
                return Result(status, committed?.summary.orEmpty())
            }
            withContext(NonCancellable) { ProactiveMainSessionMerger.publish(context, event) }
            val summary = ProactiveRunRepository.get(run.id, context)?.summary.orEmpty()
            val notified = !ProactiveScheduleCalculator.isQuiet(now, liveSettings) &&
                ProactiveNotificationManager.deliver(context, event, origin, run.label, summary)
            return Result(ProactiveRunStatus.DELIVERED, summary, notified)
        } catch (_: TimeoutCancellationException) {
            runCatching { client.cancelRun(run.id) }
            return finish(context, run, origin, settings, ProactiveRunStatus.TIMEOUT, "超过任务执行时限")
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                runCatching { client.cancelRun(run.id) }
                if (ProactiveRunRepository.get(run.id, context)?.status == ProactiveRunStatus.RUNNING.wireValue) {
                    finish(context, run, origin, settings, ProactiveRunStatus.CANCELLED, "运行已取消")
                }
            }
            throw cancelled
        } catch (failure: Exception) {
            AndroidAgentLogger.warn("Proactive runtime failed: type=${failure.javaClass.simpleName}")
            val saved = ProactiveRunRepository.get(run.id, context)
            if (saved != null && saved.status != ProactiveRunStatus.RUNNING.wireValue) {
                return Result(ProactiveRunStatus.entries.first { it.wireValue == saved.status }, saved.summary)
            }
            return finish(context, run, origin, settings, ProactiveRunStatus.FAILED, "助理任务运行失败")
        }
    }

    private suspend fun finish(
        context: Context, run: ProactiveRunEntity, origin: ProactiveTurnOrigin, settings: ProactiveSettings,
        status: ProactiveRunStatus, summary: String,
    ): Result {
        val now = System.currentTimeMillis()
        return EtaDatabase.get(context).withTransaction {
            val saved = ProactiveRunRepository.get(run.id, context)
            if (saved != null && saved.status != ProactiveRunStatus.RUNNING.wireValue) {
                return@withTransaction Result(ProactiveRunStatus.entries.first { it.wireValue == saved.status }, saved.summary)
            }
            advanceGoal(context, origin, run.sourceId, now, settings, status)
            ProactiveRunRepository.save(run.copy(status = status.wireValue, summary = summary.take(300), finishedAt = now), context)
            Result(status, summary.take(300))
        }
    }

    internal fun shouldSuppressDelivery(
        text: String, meta: ProactiveMessageMeta, quiet: Boolean, allowQuiet: Boolean, silent: Boolean,
    ): Boolean {
        if (meta.goalUpdates.any { it.status == ProactiveGoalStatus.ATTENTION }) return false
        return silent || allowQuiet && quiet || text.isBlank() && meta.goalUpdates.isEmpty() && meta.feed.isEmpty()
    }

    private suspend fun advanceGoal(
        context: Context, origin: ProactiveTurnOrigin, goalId: String?, now: Long, settings: ProactiveSettings,
        status: ProactiveRunStatus,
    ) {
        if (origin != ProactiveTurnOrigin.GOAL_CHECK || goalId == null) return
        ProactiveGoalRepository.update(goalId, context) { goal ->
            val checked = status == ProactiveRunStatus.DELIVERED || status == ProactiveRunStatus.QUIET
            val nextCheck = ProactiveScheduleCalculator.afterGoalRun(now, goal, settings, status)
            goal.copy(lastCheckedAt = if (checked) now else goal.lastCheckedAt, nextCheckAt = nextCheck, updatedAt = now)
        }
    }

    private fun acquireWakeLock(context: Context): PowerManager.WakeLock? = runCatching {
        context.getSystemService(PowerManager::class.java)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Eta:ProactiveRun")?.apply {
                setReferenceCounted(false)
                acquire(TIMEOUT_MS + 30_000)
            }
    }.getOrNull()
}
