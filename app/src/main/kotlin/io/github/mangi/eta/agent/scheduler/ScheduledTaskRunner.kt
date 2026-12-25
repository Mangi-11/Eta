package io.github.mangi.eta.agent.scheduler

import android.app.KeyguardManager
import android.content.Context
import android.os.PowerManager
import androidx.annotation.VisibleForTesting
import io.github.mangi.eta.EtaApp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.device.RootAccess
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.runtime.AgentExecutionService
import io.github.mangi.eta.agent.runtime.archive.AgentExternalArchivePayload
import io.github.mangi.eta.agent.runtime.archive.AgentRuntimeResultStore
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeClient
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeWire
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.core.safeLogType
import io.github.mangi.eta.data.model.ReasoningEffort
import io.github.mangi.eta.data.model.ScheduledTask
import io.github.mangi.eta.data.model.ScheduledTaskDeliveryMode
import io.github.mangi.eta.data.model.ScheduledTaskRun
import io.github.mangi.eta.data.model.ScheduledTaskRunStatus
import io.github.mangi.eta.data.model.ScheduledTaskSessionMode
import io.github.mangi.eta.data.model.ScheduledTaskTriggerSource
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import io.github.mangi.eta.data.repository.ScheduledTaskRepository
import io.github.mangi.eta.ui.MainActivity
import java.time.ZoneId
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 定时任务执行协调器。
 *
 * - 统一承接精确闹钟到期触发与 UI/工具触发的「立即试跑」；
 * - 严格复用 [AgentRuntimeClient] / [AgentRuntimeService]，共享工具、权限、MCP、虚拟屏、归档与取消链路；
 * - 负责单任务防重入、Android Doze 10 秒窗口内的 FGS 与有界 WakeLock 接管、锁屏 GUI 守门、
 *   单次硬超时守护、连续失败熔断与结果通知。
 */
internal object ScheduledTaskRunner {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val alarmDispatchMutex = Mutex()

    @VisibleForTesting
    internal data class RuntimeDriver(
        val nowMs: () -> Long = System::currentTimeMillis,
        val defaultZone: () -> ZoneId = ZoneId::systemDefault,
        val resolveModelConfig: suspend (ScheduledTask) -> AgentModelClient.ModelConfig? = ::resolveTaskModelConfig,
        val runAgent: suspend (Context, AgentRuntimeWire.RunRequest) -> AgentRuntimeClient.RunOutcome = { ctx, req ->
            AgentRuntimeClient(ctx, AndroidAgentLogger).run(req) { _ -> }
        },
        val cancelAgentRun: (Context, String) -> Unit = { ctx, runId ->
            AgentRuntimeClient(ctx, AndroidAgentLogger).cancelRun(runId)
        },
        val ackAgentResult: (Context, String) -> Unit = ::ackResult,
    )

    @Volatile
    @VisibleForTesting
    internal var driver: RuntimeDriver = RuntimeDriver()

    @VisibleForTesting
    internal fun resetForTests() {
        activeByTaskId.values.forEach { it.job?.cancel() }
        activeByTaskId.clear()
        publishActiveTasks()
        driver = RuntimeDriver()
    }

    private class ActiveExecution(
        val taskId: String,
        val runId: String,
    ) {
        @Volatile
        var job: Job? = null
        val timedOut = AtomicBoolean(false)
        val userCancelled = AtomicBoolean(false)
    }

    private val activeByTaskId = ConcurrentHashMap<String, ActiveExecution>()
    private val _activeTaskIds = MutableStateFlow<Set<String>>(emptySet())
    val activeTaskIds: StateFlow<Set<String>> = _activeTaskIds.asStateFlow()

    fun isTaskRunning(taskId: String): Boolean = activeByTaskId.containsKey(taskId)

    /** 取消某个正在运行的定时任务，并同步通知 AgentRuntimeService 停止模型流与工具资源。 */
    fun cancelRunningTask(context: Context, taskId: String): Boolean {
        val active = activeByTaskId[taskId] ?: return false
        active.userCancelled.set(true)
        val appContext = context.applicationContext
        val currentDriver = driver
        scope.launch {
            try {
                currentDriver.cancelAgentRun(appContext, active.runId)
            } catch (_: Throwable) {
            }
            active.job?.cancel()
        }
        return true
    }

    /** 系统闹钟触发入口：串行扫描到期任务、同步认领并推进排期后再统一同步下一次主闹钟。 */
    suspend fun onAlarmFired(
        context: Context,
        nowMs: Long = driver.nowMs(),
        defaultZone: ZoneId = driver.defaultZone(),
    ) = alarmDispatchMutex.withLock {
        val appContext = context.applicationContext
        val dueTasks = ScheduledTaskRepository.dueTasks(nowMs, appContext)
        for (task in dueTasks) {
            val scheduledFor = task.nextRunAt ?: nowMs
            val decision = ScheduledTaskScheduleCalculator.evaluateMisfire(
                task = task,
                scheduledForAt = scheduledFor,
                nowMs = nowMs,
                defaultZone = defaultZone,
            )
            when (decision) {
                is ScheduledTaskScheduleCalculator.MisfireDecision.Skip -> {
                    recordSkipped(
                        context = appContext,
                        task = task,
                        triggerSource = ScheduledTaskTriggerSource.SCHEDULE,
                        scheduledForAt = scheduledFor,
                        reason = decision.reason,
                        advanceSchedule = true,
                        nowMs = nowMs,
                        defaultZone = defaultZone,
                    )
                }
                ScheduledTaskScheduleCalculator.MisfireDecision.RunNow -> {
                    launchExecution(
                        context = appContext,
                        task = task,
                        triggerSource = ScheduledTaskTriggerSource.SCHEDULE,
                        scheduledForAt = scheduledFor,
                        advanceSchedule = true,
                        startedAt = nowMs,
                        defaultZone = defaultZone,
                    )
                }
                ScheduledTaskScheduleCalculator.MisfireDecision.RunCatchUp -> {
                    launchExecution(
                        context = appContext,
                        task = task,
                        triggerSource = ScheduledTaskTriggerSource.MISFIRE_CATCHUP,
                        scheduledForAt = scheduledFor,
                        advanceSchedule = true,
                        startedAt = nowMs,
                        defaultZone = defaultZone,
                    )
                }
            }
        }
        ScheduledTaskAlarmScheduler.syncNextAlarm(appContext, nowMs = nowMs)
    }

    /** 立即试跑（不修改原计划排期，也不受安静时段限制）。 */
    suspend fun triggerManualRun(context: Context, taskId: String): ManualTriggerResult {
        val appContext = context.applicationContext
        val task = ScheduledTaskRepository.getTask(taskId, appContext)
            ?: return ManualTriggerResult.NotFound
        if (isTaskRunning(taskId)) {
            return ManualTriggerResult.AlreadyRunning
        }
        val launched = launchExecution(
            context = appContext,
            task = task,
            triggerSource = ScheduledTaskTriggerSource.MANUAL,
            scheduledForAt = null,
            advanceSchedule = false,
            startedAt = driver.nowMs(),
            defaultZone = driver.defaultZone(),
        )
        return if (launched) ManualTriggerResult.Started else ManualTriggerResult.AlreadyRunning
    }

    sealed interface ManualTriggerResult {
        data object Started : ManualTriggerResult
        data object AlreadyRunning : ManualTriggerResult
        data object NotFound : ManualTriggerResult
    }

    private suspend fun launchExecution(
        context: Context,
        task: ScheduledTask,
        triggerSource: ScheduledTaskTriggerSource,
        scheduledForAt: Long?,
        advanceSchedule: Boolean,
        startedAt: Long,
        defaultZone: ZoneId,
    ): Boolean {
        val currentDriver = driver
        val runId = "sched-${UUID.randomUUID()}"
        val execution = ActiveExecution(taskId = task.id, runId = runId)

        // 先原子占坑防重入；若上次运行仍在进行，定时触发记为跳过并推进下次排期。
        if (activeByTaskId.putIfAbsent(task.id, execution) != null) {
            if (advanceSchedule) {
                recordSkipped(
                    context = context,
                    task = task,
                    triggerSource = triggerSource,
                    scheduledForAt = scheduledForAt,
                    reason = context.getString(R.string.scheduled_skip_overlap_running),
                    advanceSchedule = true,
                    nowMs = startedAt,
                    defaultZone = defaultZone,
                )
            }
            return false
        }

        val leaseId = "scheduled:$runId"
        var acquiredForegroundLease = false
        var wakeLock: PowerManager.WakeLock? = null
        var handedOffToJob = false

        try {
            // 锁屏状态下保护物理主屏 GUI 任务：非手动触发、开启 GUI、无后台虚拟屏且锁屏时不硬闯。
            if (triggerSource != ScheduledTaskTriggerSource.MANUAL &&
                task.capabilities.guiTools &&
                shouldDeferLockedGuiTask(context)
            ) {
                val reason = context.getString(R.string.scheduled_skip_locked_gui_deferred)
                recordSkipped(
                    context = context,
                    task = task,
                    triggerSource = triggerSource,
                    scheduledForAt = scheduledForAt,
                    reason = reason,
                    advanceSchedule = advanceSchedule,
                    nowMs = startedAt,
                    defaultZone = defaultZone,
                )
                ScheduledTaskNotificationManager.notifyGuiReadyForUser(context, task, reason)
                return false
            }

            // 未配置可用模型时直接同步失败并推进排期，避免无意义拉起前台服务或与主闹钟同步抢跑。
            val baseModelConfig = currentDriver.resolveModelConfig(task)
            if (baseModelConfig == null) {
                val message = context.getString(R.string.scheduled_error_no_model_configured)
                val failedRun = ScheduledTaskRun(
                    id = runId,
                    taskId = task.id,
                    triggerSource = triggerSource,
                    scheduledForAt = scheduledForAt,
                    startedAt = startedAt,
                    finishedAt = startedAt,
                    status = ScheduledTaskRunStatus.FAILED,
                    summary = message,
                    notified = false,
                )
                val commit = ScheduledTaskRepository.recordRunFinished(
                    run = failedRun,
                    advanceSchedule = advanceSchedule,
                    nowMs = startedAt,
                    defaultZone = defaultZone,
                    rescheduleAlarm = !advanceSchedule,
                    context = context,
                )
                if (commit != null) {
                    ScheduledTaskNotificationManager.notifyFailureOrAutoDisabled(
                        context = context,
                        task = commit.task,
                        reason = commit.task.autoDisabledReason ?: message,
                        autoDisabled = commit.autoDisabledNow,
                    )
                }
                return false
            }

            // 未开启「运行时显示进度通知」且设备具备免 FGS 后台网络豁免（电池无限制 / Root / 前台）时，
            // 跳过 AgentExecutionService，仅持有有界 WakeLock 与绑定服务，实现运行时 0 通知静默执行。
            val allowBoundFallback = RootAccess.isGranted
            val needForegroundLease = task.showRunningNotification || !canRunSilentlyWithoutForegroundService(context)
            if (needForegroundLease) {
                val fgsAcquired = AgentExecutionService.acquire(
                    context = context,
                    id = leaseId,
                    allowBoundFallback = allowBoundFallback,
                ) {
                    cancelRunningTask(context, task.id)
                }
                if (!fgsAcquired && !allowBoundFallback) {
                    recordSkipped(
                        context = context,
                        task = task,
                        triggerSource = triggerSource,
                        scheduledForAt = scheduledForAt,
                        reason = context.getString(R.string.scheduled_skip_fgs_denied),
                        advanceSchedule = advanceSchedule,
                        nowMs = startedAt,
                        defaultZone = defaultZone,
                    )
                    return false
                }
                acquiredForegroundLease = true
            }

            val timeoutMs = task.timeoutSeconds.coerceIn(
                ScheduledTask.MIN_TIMEOUT_SECONDS,
                ScheduledTask.MAX_TIMEOUT_SECONDS,
            ) * 1000L
            wakeLock = acquireBoundedWakeLock(context, timeoutMs + 30_000L)

            val archiveKey = when (task.sessionMode) {
                ScheduledTaskSessionMode.DEDICATED ->
                    task.dedicatedConversationKey?.takeIf { it.isNotBlank() } ?: "task-${task.id}"
                ScheduledTaskSessionMode.ISOLATED -> runId
            }
            val modelLabel = listOf(
                baseModelConfig.providerName,
                baseModelConfig.modelDisplayName.ifBlank { baseModelConfig.model },
            ).filter { it.isNotBlank() }.joinToString(" / ")

            // 在 onAlarmFired 同步下一次主闹钟前同步落库启动记录并推进排期，消除 5 秒重复触发。
            ScheduledTaskRepository.recordRunStarted(
                run = ScheduledTaskRun(
                    id = runId,
                    taskId = task.id,
                    triggerSource = triggerSource,
                    scheduledForAt = scheduledForAt,
                    startedAt = startedAt,
                    status = ScheduledTaskRunStatus.RUNNING,
                    archiveConversationKey = archiveKey,
                    modelLabel = modelLabel,
                ),
                advanceSchedule = advanceSchedule,
                nowMs = startedAt,
                defaultZone = defaultZone,
                context = context,
            )

            val heldWakeLock = wakeLock
            val heldForegroundLease = acquiredForegroundLease
            val job = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    executeInternal(
                        context = context,
                        task = task,
                        runId = runId,
                        triggerSource = triggerSource,
                        scheduledForAt = scheduledForAt,
                        startedAt = startedAt,
                        defaultZone = defaultZone,
                        timeoutMs = timeoutMs,
                        baseModelConfig = baseModelConfig,
                        archiveKey = archiveKey,
                        modelLabel = modelLabel,
                        execution = execution,
                        currentDriver = currentDriver,
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Throwable) {
                    AndroidAgentLogger.warn("Scheduled task execution crashed: type=${failure.safeLogType()}")
                    val finishedAt = currentDriver.nowMs()
                    val reason = failure.message?.takeIf { it.isNotBlank() } ?: failure.javaClass.simpleName
                    val failedRun = ScheduledTaskRun(
                        id = runId,
                        taskId = task.id,
                        triggerSource = triggerSource,
                        scheduledForAt = scheduledForAt,
                        startedAt = startedAt,
                        finishedAt = finishedAt,
                        status = ScheduledTaskRunStatus.FAILED,
                        summary = reason.take(300),
                        notified = false,
                        archiveConversationKey = archiveKey,
                        modelLabel = modelLabel,
                    )
                    val commit = ScheduledTaskRepository.recordRunFinished(
                        run = failedRun,
                        advanceSchedule = false,
                        nowMs = finishedAt,
                        defaultZone = defaultZone,
                        context = context,
                    )
                    if (commit != null) {
                        ScheduledTaskNotificationManager.notifyFailureOrAutoDisabled(
                            context = context,
                            task = commit.task,
                            reason = commit.task.autoDisabledReason ?: reason,
                            autoDisabled = commit.autoDisabledNow,
                        )
                    }
                } finally {
                    ScheduledTaskRunReportRegistry.clear(runId)
                    activeByTaskId.remove(task.id, execution)
                    publishActiveTasks()
                    if (heldForegroundLease) AgentExecutionService.release(leaseId)
                    releaseWakeLockSafely(heldWakeLock)
                }
            }
            execution.job = job
            handedOffToJob = true
            publishActiveTasks()
            job.start()
            return true
        } finally {
            if (!handedOffToJob) {
                activeByTaskId.remove(task.id, execution)
                publishActiveTasks()
                if (acquiredForegroundLease) AgentExecutionService.release(leaseId)
                releaseWakeLockSafely(wakeLock)
            }
        }
    }

    private suspend fun executeInternal(
        context: Context,
        task: ScheduledTask,
        runId: String,
        triggerSource: ScheduledTaskTriggerSource,
        scheduledForAt: Long?,
        startedAt: Long,
        defaultZone: ZoneId,
        timeoutMs: Long,
        baseModelConfig: AgentModelClient.ModelConfig,
        archiveKey: String,
        modelLabel: String,
        execution: ActiveExecution,
        currentDriver: RuntimeDriver,
    ) {
        val runContext = ScheduledTaskRunContext(
            taskId = task.id,
            taskName = task.name,
            runId = runId,
            triggerSource = triggerSource,
            deliveryMode = task.deliveryMode,
            showRunningNotification = task.showRunningNotification,
            sessionMode = task.sessionMode,
            capabilities = task.capabilities,
            memo = task.memo,
            scheduledForAt = scheduledForAt,
            startedAt = startedAt,
        )
        val archivePayload = AgentExternalArchivePayload(
            userText = task.prompt,
            conversationKey = archiveKey,
            title = task.name.ifBlank { context.getString(R.string.route_scheduled_tasks) },
            thinkingEnabled = baseModelConfig.thinkingEnabled,
            reasoningEffort = baseModelConfig.effectiveReasoningEffort,
            adapterPayload = runContext.toAdapterPayload(),
        )
        val request = AgentRuntimeWire.RunRequest(
            runId = runId,
            prompt = task.prompt,
            images = emptyList(),
            config = baseModelConfig,
            handoff = AgentRuntimeWire.EntryHandoff(
                id = runId,
                source = AgentRuntimeWire.SCHEDULED_TASK_HANDOFF_SOURCE,
                payload = archivePayload.toJson(),
                dismissEntrySurfaceOnForegroundOperation = false,
            ),
            modelSessionId = archiveKey,
        )

        var runtimeInvoked = false
        val runOutcome = if (execution.userCancelled.get()) {
            AgentRuntimeClient.RunOutcome.Completed(
                AgentRuntimeWire.RunResult(
                    runId = runId,
                    ok = false,
                    content = "",
                    error = context.getString(R.string.scheduled_run_cancelled_summary),
                    contextSnapshotRef = runId,
                ),
            )
        } else {
            runtimeInvoked = true
            // 硬超时看门狗：超出单次任务墙钟预算时主动取消 Runtime run，防止无限耗电或死循环。
            val watchdog = scope.launch {
                delay(timeoutMs)
                execution.timedOut.set(true)
                try {
                    currentDriver.cancelAgentRun(context, runId)
                } catch (_: Throwable) {
                }
            }
            try {
                currentDriver.runAgent(context, request)
            } catch (cancelled: CancellationException) {
                if (!execution.userCancelled.get()) throw cancelled
                AgentRuntimeClient.RunOutcome.Completed(
                    AgentRuntimeWire.RunResult(
                        runId = runId,
                        ok = false,
                        content = "",
                        error = context.getString(R.string.scheduled_run_cancelled_summary),
                        contextSnapshotRef = runId,
                    ),
                )
            } finally {
                watchdog.cancel()
            }
        }
        val runResult = when (runOutcome) {
            is AgentRuntimeClient.RunOutcome.Completed -> runOutcome.result
            AgentRuntimeClient.RunOutcome.Detached -> {
                // 定时任务执行器自身持有运行记录与看门狗，等待意外中断时显式取消孤儿运行，保持库与 Runtime 一致。
                try {
                    currentDriver.cancelAgentRun(context, runId)
                } catch (_: Throwable) {
                }
                AgentRuntimeWire.RunResult(
                    runId = runId,
                    ok = false,
                    content = "",
                    error = context.getString(R.string.runtime_err_wait_interrupted),
                    contextSnapshotRef = runId,
                )
            }
        }

        val finishedAt = currentDriver.nowMs()
        val reported = ScheduledTaskRunReportRegistry.consume(runId)
        val timedOut = execution.timedOut.get()
        val userCancelled = execution.userCancelled.get()

        val (status, summary, shouldNotifySuccess) = when {
            timedOut -> Triple(
                ScheduledTaskRunStatus.TIMEOUT,
                context.getString(R.string.scheduled_run_timeout_summary, task.timeoutSeconds),
                false,
            )
            userCancelled -> Triple(
                ScheduledTaskRunStatus.CANCELLED,
                context.getString(R.string.scheduled_run_cancelled_summary),
                false,
            )
            !runResult.ok -> Triple(
                ScheduledTaskRunStatus.FAILED,
                runResult.error?.takeIf { it.isNotBlank() }
                    ?: context.getString(R.string.scheduled_status_failed),
                false,
            )
            task.deliveryMode == ScheduledTaskDeliveryMode.ON_CHANGE &&
                reported?.outcome == ScheduledTaskReportedOutcome.Outcome.NO_CHANGE -> Triple(
                ScheduledTaskRunStatus.NO_CHANGE,
                reported.summary.ifBlank { context.getString(R.string.scheduled_run_no_change_summary) },
                false,
            )
            task.deliveryMode == ScheduledTaskDeliveryMode.SILENT -> Triple(
                ScheduledTaskRunStatus.NO_CHANGE,
                reported?.summary?.takeIf { it.isNotBlank() } ?: summarizeOutput(runResult.content),
                false,
            )
            else -> Triple(
                ScheduledTaskRunStatus.DELIVERED,
                reported?.summary?.takeIf { it.isNotBlank() } ?: summarizeOutput(runResult.content),
                true,
            )
        }

        val finalRun = ScheduledTaskRun(
            id = runId,
            taskId = task.id,
            triggerSource = triggerSource,
            scheduledForAt = scheduledForAt,
            startedAt = startedAt,
            finishedAt = finishedAt,
            status = status,
            summary = summary.take(300),
            notified = false,
            archiveConversationKey = archiveKey,
            modelLabel = modelLabel,
        )
        val notified = when {
            shouldNotifySuccess -> ScheduledTaskNotificationManager.notifyResult(
                context = context,
                task = task,
                run = finalRun,
                summaryText = summary,
            )
            status.countsAsFailure -> false // 失败通知在提交熔断判定后统一发送，避免连发两条。
            else -> false
        }

        val committedRun = finalRun.copy(notified = notified)
        val commit = withContext(NonCancellable) {
            ScheduledTaskRepository.recordRunFinished(
                run = committedRun,
                advanceSchedule = false,
                nowMs = finishedAt,
                defaultZone = defaultZone,
                context = context,
            ).also {
                if (runtimeInvoked) {
                    runCatching { currentDriver.ackAgentResult(context, runId) }
                        .onFailure { throwable ->
                            AndroidAgentLogger.warnThrottled("scheduled_task_ack_failed") {
                                "Scheduled task runtime result ack failed: type=${throwable.safeLogType()}"
                            }
                        }
                }
            }
        }
        if (commit != null && status.countsAsFailure) {
            ScheduledTaskNotificationManager.notifyFailureOrAutoDisabled(
                context = context,
                task = commit.task,
                reason = commit.task.autoDisabledReason ?: summary,
                autoDisabled = commit.autoDisabledNow,
            )
        }
    }

    private suspend fun recordSkipped(
        context: Context,
        task: ScheduledTask,
        triggerSource: ScheduledTaskTriggerSource,
        scheduledForAt: Long?,
        reason: String,
        advanceSchedule: Boolean,
        nowMs: Long,
        defaultZone: ZoneId,
    ) {
        val skippedRun = ScheduledTaskRun(
            id = "sched-skip-${UUID.randomUUID()}",
            taskId = task.id,
            triggerSource = triggerSource,
            scheduledForAt = scheduledForAt,
            startedAt = nowMs,
            finishedAt = nowMs,
            status = ScheduledTaskRunStatus.SKIPPED,
            summary = reason,
            notified = false,
        )
        ScheduledTaskRepository.recordRunFinished(
            run = skippedRun,
            advanceSchedule = advanceSchedule,
            nowMs = nowMs,
            defaultZone = defaultZone,
            rescheduleAlarm = false,
            context = context,
        )
    }

    private suspend fun resolveTaskModelConfig(task: ScheduledTask): AgentModelClient.ModelConfig? {
        val base = RuntimeConfigRepository.runtimeConfigFor(task.modelId) ?: return null
        return applyTaskPolicyToModelConfig(
            base = base,
            task = task,
            defaultReasoningEffort = Prefs.defaultReasoningEffort(),
            globalBrowserTools = Prefs.isEnabled(Prefs.Keys.AGENT_BROWSER_TOOLS),
            globalTerminalTools = Prefs.isEnabled(Prefs.Keys.AGENT_TERMINAL_TOOLS),
            globalDeviceDirectTools = Prefs.isEnabled(Prefs.Keys.AGENT_DEVICE_DIRECT_TOOLS),
            globalDeviceSensitiveReadTools = Prefs.isEnabled(Prefs.Keys.AGENT_DEVICE_SENSITIVE_READ_TOOLS),
            globalDeviceSensitiveActionTools = Prefs.isEnabled(Prefs.Keys.AGENT_DEVICE_SENSITIVE_ACTION_TOOLS),
            globalSubagentTools = Prefs.isEnabled(Prefs.Keys.AGENT_SUBAGENT_ENABLED),
        )
    }

    /**
     * 将单任务配置与全局用户开关取交集。
     *
     * `RuntimeConfigRepository.buildRuntimeConfig()` 不填充本地工具开关（使用 ModelConfig 构造默认值），
     * 因此这里必须显式以全局开关为基线再按任务能力裁剪，不能直接读取 `base` 的默认布尔值。
     */
    internal fun applyTaskPolicyToModelConfig(
        base: AgentModelClient.ModelConfig,
        task: ScheduledTask,
        defaultReasoningEffort: ReasoningEffort = Prefs.defaultReasoningEffort(),
        globalBrowserTools: Boolean,
        globalTerminalTools: Boolean,
        globalDeviceDirectTools: Boolean,
        globalDeviceSensitiveReadTools: Boolean,
        globalDeviceSensitiveActionTools: Boolean,
        globalSubagentTools: Boolean,
    ): AgentModelClient.ModelConfig {
        val requestedEffort = task.resolvedReasoningEffort ?: defaultReasoningEffort
        val capabilities = base.reasoningCapabilities
        val effort = when {
            capabilities != null -> capabilities.normalize(requestedEffort)
            requestedEffort == ReasoningEffort.OFF -> ReasoningEffort.OFF
            else -> base.effectiveReasoningEffort
        }
        return base.copy(
            thinkingEnabled = effort.enablesReasoning,
            reasoningEffort = effort,
            browserTools = globalBrowserTools && task.capabilities.browserTools,
            terminalTools = globalTerminalTools && task.capabilities.terminalTools,
            deviceDirectTools = globalDeviceDirectTools &&
                (task.capabilities.deviceReadTools || task.capabilities.deviceActionTools),
            deviceSensitiveReadTools = globalDeviceSensitiveReadTools && task.capabilities.deviceReadTools,
            deviceSensitiveActionTools = globalDeviceSensitiveActionTools && task.capabilities.deviceActionTools,
            subagentTools = globalSubagentTools,
        )
    }

    /** 仅当设备处于锁屏状态，且不满足后台受信任虚拟屏条件时，避免后台强闯物理主屏。 */
    private fun shouldDeferLockedGuiTask(context: Context): Boolean {
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        val isLocked = keyguard?.isKeyguardLocked == true
        if (!isLocked) return false
        val virtualDisplayPossible = Prefs.isEnabled(Prefs.Keys.AGENT_VIRTUAL_DISPLAY_ENABLED) &&
            (RootAccess.isGranted || EtaApp.serviceInstance != null)
        return !virtualDisplayPossible
    }

    private fun summarizeOutput(raw: String): String {
        val normalized = raw
            .replace(Regex("```[\\s\\S]*?```"), " ")
            .replace(Regex("[#>*`]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return normalized.take(220).ifBlank {
            AppStrings.get(R.string.scheduled_run_completed_summary, "已完成执行")
        }
    }

    /**
     * 判断当前设备是否允许静默定时任务跳过前台执行服务：
     * 处于前台、已授权 Root，或已加入电池优化白名单（Doze 不在 10 秒后切断后台网络）时安全放行。
     */
    internal fun canRunSilentlyWithoutForegroundService(context: Context): Boolean =
        MainActivity.isInForeground ||
            RootAccess.isGranted ||
            ScheduledTaskHealthChecker.inspect(context).ignoringBatteryOptimizations

    private fun acquireBoundedWakeLock(context: Context, timeoutMs: Long): PowerManager.WakeLock? =
        runCatching {
            val pm = context.getSystemService(PowerManager::class.java) ?: return null
            pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Eta:ScheduledTaskRun").apply {
                setReferenceCounted(false)
                acquire(timeoutMs)
            }
        }.getOrNull()

    private fun releaseWakeLockSafely(wakeLock: PowerManager.WakeLock?) {
        if (wakeLock == null) return
        try {
            if (wakeLock.isHeld) wakeLock.release()
        } catch (_: Throwable) {
        }
    }

    /**
     * 定时任务与 AgentRuntimeService 同驻主进程；消费并落库定时任务运行记录后，
     * 直接在本地结果仓确认移除该 runId，既消除 runtime_results 堆积，又避免在服务 stopSelf() 后重新拉起绑定。
     */
    private fun ackResult(context: Context, runId: String) {
        AgentRuntimeResultStore.remove(context, runId)
    }

    private fun publishActiveTasks() {
        _activeTaskIds.value = activeByTaskId.keys.toSet()
    }
}
