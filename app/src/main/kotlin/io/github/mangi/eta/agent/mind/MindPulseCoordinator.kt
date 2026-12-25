package io.github.mangi.eta.agent.mind

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeClient
import io.github.mangi.eta.agent.tool.AgentConsolidatedTools
import io.github.mangi.eta.agent.tool.AgentLocalTools
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.core.safeLogType
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.mind.MindMarkdownStructuredCodec
import io.github.mangi.eta.data.mind.MindPulseRunState
import io.github.mangi.eta.data.mind.MindTrustLevel
import io.github.mangi.eta.data.mind.MindVaultRepository
import io.github.mangi.eta.data.mind.MindVolume
import io.github.mangi.eta.data.mind.PendingActionProposal
import io.github.mangi.eta.data.mind.ProactiveDispatchStatus
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * 端侧主动心智脉冲（Pulse）与主动来信生命周期的唯一跨层协调门面。
 *
 * - 统一调度事件尾迹防抖（对话静默尾、高信噪比通知沉淀尾）与系统 `JobScheduler` 空闲维护窗口；
 * - 串行驱动四阶自适应心智管线（Stage 0 增量拾遗 -> Stage 1 微模型定向与记忆新陈代谢 -> Stage 2 沙箱深研 -> Stage 3 Pre-Speak 复核与投递）；
 * - 承接主动来信已读、忽略负反馈自校准（连续 2 次忽略自动退阶写入 `RAPPORT.md`）与 `PendingActionProposal` 确定性批准执行。
 */
object MindPulseCoordinator {
    internal const val JOB_ID_PERIODIC_PULSE = 49_210
    internal const val JOB_ID_IDLE_MAINTENANCE = 49_211
    private const val PERIODIC_INTERVAL_MS = 3L * 60 * 60 * 1_000L
    private const val PERIODIC_FLEX_MS = 45L * 60 * 1_000L
    private const val SESSION_TAIL_DEBOUNCE_MS = 3L * 60 * 1_000L
    private const val NOTIFICATION_TAIL_DEBOUNCE_MS = 4L * 60 * 1_000L
    private const val AUTO_PULSE_MIN_COOLDOWN_MS = 25L * 60 * 1_000L
    private const val CONSECUTIVE_DISMISS_THRESHOLD = 2

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pulseMutex = Mutex()
    private val approveMutex = Mutex()
    private val initialized = AtomicBoolean(false)
    private val runningFlag = AtomicBoolean(false)
    private val lastNotifScheduleMs = AtomicLong(0L)

    private val debounceLock = Any()
    private var sessionTailJob: Job? = null
    private var notificationTailJob: Job? = null

    fun initialize(context: Context) {
        val appContext = context.applicationContext
        if (initialized.compareAndSet(false, true)) {
            scope.launch {
                runCatching {
                    MindProactiveNotificationManager.ensureChannel(appContext)
                    EtaDatabase.get(appContext).mindDao().pruneExpiredRecords()
                }.onFailure { failure ->
                    if (failure is CancellationException) throw failure
                    AndroidAgentLogger.debug {
                        "Agent mind warmup prune skipped: type=${failure.safeLogType()}"
                    }
                }
            }
        }
        ensureScheduled(appContext)
    }

    fun ensureScheduled(context: Context, forceRescheduleIdle: Boolean = false) {
        val appContext = context.applicationContext
        val scheduler = appContext.getSystemService(JobScheduler::class.java) ?: return
        if (!Prefs.isMindEnabled()) {
            runCatching {
                scheduler.cancel(JOB_ID_PERIODIC_PULSE)
                scheduler.cancel(JOB_ID_IDLE_MAINTENANCE)
            }
            return
        }
        val serviceComponent = ComponentName(appContext, MindPulseJobService::class.java)
        runCatching {
            if (scheduler.getPendingJob(JOB_ID_PERIODIC_PULSE) == null) {
                val periodic = JobInfo.Builder(JOB_ID_PERIODIC_PULSE, serviceComponent)
                    .setPeriodic(PERIODIC_INTERVAL_MS, PERIODIC_FLEX_MS)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setRequiresBatteryNotLow(true)
                    .build()
                scheduler.schedule(periodic)
            }
            if (forceRescheduleIdle || scheduler.getPendingJob(JOB_ID_IDLE_MAINTENANCE) == null) {
                val idleMaintenance = JobInfo.Builder(JOB_ID_IDLE_MAINTENANCE, serviceComponent)
                    .setMinimumLatency(60L * 60 * 1_000L)
                    .setRequiresDeviceIdle(true)
                    .setRequiresCharging(true)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .build()
                scheduler.schedule(idleMaintenance)
            }
        }.onFailure { failure ->
            AndroidAgentLogger.debug {
                "Agent mind JobScheduler registration skipped: type=${failure.safeLogType()}"
            }
        }
    }

    fun notifySessionActivityTail(context: Context, @Suppress("UNUSED_PARAMETER") conversationId: String? = null) {
        if (!Prefs.isMindEnabled()) return
        val appContext = context.applicationContext
        synchronized(debounceLock) {
            sessionTailJob?.cancel()
            sessionTailJob = scope.launch {
                delay(SESSION_TAIL_DEBOUNCE_MS)
                executePulseIfEligible(appContext, manualTrigger = false)
            }
        }
    }

    fun notifyIncomingNotificationTail(context: Context, packageName: String, isOngoing: Boolean) {
        if (isOngoing || !Prefs.isMindEnabled() || !Prefs.isMindMultiSourceEnabled()) return
        if (packageName.isBlank() || packageName == context.packageName) return
        if (packageName in Prefs.mindExcludedPackages()) return

        val now = System.currentTimeMillis()
        val prev = lastNotifScheduleMs.get()
        if (now - prev < NOTIFICATION_TAIL_DEBOUNCE_MS / 2) return
        lastNotifScheduleMs.set(now)

        val appContext = context.applicationContext
        synchronized(debounceLock) {
            notificationTailJob?.cancel()
            notificationTailJob = scope.launch {
                delay(NOTIFICATION_TAIL_DEBOUNCE_MS)
                executePulseIfEligible(appContext, manualTrigger = false)
            }
        }
    }

    fun triggerManualPulse(context: Context) {
        val appContext = context.applicationContext
        if (runningFlag.get()) return
        scope.launch {
            executePulseIfEligible(appContext, manualTrigger = true)
        }
    }

    suspend fun markDispatchOpened(
        context: Context,
        dispatchId: String,
        conversationId: String? = null,
    ) = withContext(Dispatchers.IO) {
        if (dispatchId.isBlank()) return@withContext
        val appContext = context.applicationContext
        MindProactiveNotificationManager.cancelNotification(appContext, dispatchId)
        EtaDatabase.get(appContext).mindDao().markDispatchOpened(
            id = dispatchId,
            conversationId = conversationId?.takeIf { it.isNotBlank() },
            updatedAt = System.currentTimeMillis(),
        )
    }

    suspend fun dismissDispatch(context: Context, dispatchId: String) = withContext(Dispatchers.IO) {
        if (dispatchId.isBlank()) return@withContext
        val appContext = context.applicationContext
        MindProactiveNotificationManager.cancelNotification(appContext, dispatchId)
        val dao = EtaDatabase.get(appContext).mindDao()
        val entity = dao.getDispatch(dispatchId) ?: return@withContext
        val nowMs = System.currentTimeMillis()
        dao.updateDispatchStatus(
            id = dispatchId,
            status = ProactiveDispatchStatus.DISMISSED.wireValue,
            updatedAt = nowMs,
            resolvedAt = nowMs,
        )
        calibrateRapportOnConsecutiveDismissals(appContext, entity.topicKey, entity.title)
    }

    internal suspend fun muteDispatchTopic(context: Context, dispatchId: String) = withContext(Dispatchers.IO) {
        if (dispatchId.isBlank()) return@withContext
        val appContext = context.applicationContext
        MindProactiveNotificationManager.cancelNotification(appContext, dispatchId)
        val dao = EtaDatabase.get(appContext).mindDao()
        val entity = dao.getDispatch(dispatchId) ?: return@withContext
        val nowMs = System.currentTimeMillis()
        dao.updateDispatchStatus(
            id = dispatchId,
            status = ProactiveDispatchStatus.DISMISSED.wireValue,
            updatedAt = nowMs,
            resolvedAt = nowMs,
        )
        recordSilentBoundaryInRapport(appContext, entity.topicKey, entity.title)
        runCatching {
            val focusSnap = MindVaultRepository.snapshot(appContext, MindVolume.FOCUS)
            val cleaned = MindMarkdownStructuredCodec.removeMatchingItems(
                focusSnap.content,
                entity.title.ifBlank { entity.topicKey },
            )
            if (cleaned.removedItems.isNotEmpty()) {
                MindVaultRepository.replaceVolumeIfRevision(
                    context = appContext,
                    volume = MindVolume.FOCUS,
                    content = cleaned.content,
                    expectedRevision = focusSnap.revision,
                    trustLevel = MindTrustLevel.T1_USER_UTTERANCE,
                    reason = "user_mute_topic",
                )
            }
        }
    }

    suspend fun approvePendingAction(context: Context, dispatchId: String): Result<String> =
        withContext(Dispatchers.IO) {
            if (dispatchId.isBlank()) {
                return@withContext Result.failure(IllegalArgumentException("来信标识不能为空"))
            }
            approveMutex.withLock {
                val appContext = context.applicationContext
                val dao = EtaDatabase.get(appContext).mindDao()
                val entity = dao.getDispatch(dispatchId)
                    ?: return@withLock Result.failure(IllegalStateException("未找到对应的主动来信"))
                val proposal = PendingActionProposal.decodeOrNull(entity.pendingActionJson)
                    ?: return@withLock Result.failure(IllegalStateException("当前来信不包含待确认动作"))

                if (proposal.status == PendingActionProposal.STATUS_EXECUTED) {
                    return@withLock Result.success("该动作已执行完成")
                }
                if (proposal.status != PendingActionProposal.STATUS_PENDING &&
                    proposal.status != PendingActionProposal.STATUS_FAILED
                ) {
                    return@withLock Result.failure(IllegalStateException("该动作提案已关闭，请在对话中重新发起"))
                }
                val nowMs = System.currentTimeMillis()
                if (proposal.expiresAtMs != null && nowMs > proposal.expiresAtMs) {
                    val expired = proposal.copy(status = PendingActionProposal.STATUS_EXPIRED)
                    dao.updatePendingActionJson(dispatchId, expired.encode(), nowMs)
                    return@withLock Result.failure(IllegalStateException("该动作提案已过期，请在对话中重新发起"))
                }
                if (!isAllowedRing1Proposal(proposal)) {
                    return@withLock Result.failure(SecurityException("该动作不在允许一键批准的安全白名单内"))
                }

                val executionResult = executeApprovedProposal(appContext, proposal)
                val json = runCatching { JSONObject(executionResult.content) }.getOrNull()
                val succeeded = json?.optBoolean("ok", false) == true
                if (succeeded) {
                    val executed = proposal.copy(status = PendingActionProposal.STATUS_EXECUTED)
                    dao.updatePendingActionJson(dispatchId, executed.encode(), nowMs)
                    Result.success("已执行：${proposal.title}")
                } else {
                    val failed = proposal.copy(status = PendingActionProposal.STATUS_FAILED)
                    dao.updatePendingActionJson(dispatchId, failed.encode(), nowMs)
                    val message = json?.optString("message")?.takeIf { it.isNotBlank() } ?: "执行未成功"
                    Result.failure(IllegalStateException(message))
                }
            }
        }

    suspend fun rejectPendingAction(context: Context, dispatchId: String) = withContext(Dispatchers.IO) {
        if (dispatchId.isBlank()) return@withContext
        approveMutex.withLock {
            val appContext = context.applicationContext
            val dao = EtaDatabase.get(appContext).mindDao()
            val entity = dao.getDispatch(dispatchId) ?: return@withLock
            val proposal = PendingActionProposal.decodeOrNull(entity.pendingActionJson) ?: return@withLock
            if (proposal.status == PendingActionProposal.STATUS_EXECUTED) return@withLock
            val rejected = proposal.copy(status = PendingActionProposal.STATUS_REJECTED)
            dao.updatePendingActionJson(dispatchId, rejected.encode(), System.currentTimeMillis())
        }
    }

    internal suspend fun runScheduledJobPass(context: Context, jobId: Int = -1) {
        val appContext = context.applicationContext
        executePulseIfEligible(appContext, manualTrigger = false)
        ensureScheduled(
            context = appContext,
            forceRescheduleIdle = jobId == JOB_ID_IDLE_MAINTENANCE,
        )
    }

    private suspend fun executePulseIfEligible(
        appContext: Context,
        manualTrigger: Boolean,
    ) {
        if (!manualTrigger) {
            val now = System.currentTimeMillis()
            if (now - MindTokenBudgetTracker.lastAutoPulseAtMs(appContext) < AUTO_PULSE_MIN_COOLDOWN_MS) {
                return
            }
            if (MindSignalCollector.checkAutoRunGate(appContext, now) !is MindSignalCollector.GateCheck.Allowed) {
                return
            }
        }
        if (!runningFlag.compareAndSet(false, true)) return

        pulseMutex.withLock {
            val startedAt = System.currentTimeMillis()
            try {
                if (!manualTrigger) {
                    MindTokenBudgetTracker.markAutoPulseRan(appContext, startedAt)
                }
                MindVaultRepository.updatePulseRunState(
                    MindPulseRunState.Running(
                        stageLabel = appContext.getString(R.string.mind_pulse_stage_signals),
                        startedAt = startedAt,
                    ),
                )

                val activeRuns = queryActiveNonPulseConversationIds(appContext)
                val collected = MindSignalCollector.collect(
                    context = appContext,
                    nowMs = startedAt,
                    activeConversationIdsProvider = { activeRuns },
                )

                MindVaultRepository.updatePulseRunState(
                    MindPulseRunState.Running(
                        stageLabel = appContext.getString(R.string.mind_pulse_stage_orient),
                        startedAt = startedAt,
                    ),
                )

                val plan = MindOrientPlanner.runOrientation(
                    context = appContext,
                    collected = collected,
                    manualTrigger = manualTrigger,
                    hasActiveConversationRuns = activeRuns.isNotEmpty(),
                    nowMs = System.currentTimeMillis(),
                )

                var deliveredCount = 0
                var silentBriefCount = 0
                for ((idx, candidate) in plan.candidates.withIndex()) {
                    MindVaultRepository.updatePulseRunState(
                        MindPulseRunState.Running(
                            stageLabel = appContext.getString(
                                R.string.mind_pulse_stage_research,
                                idx + 1,
                                plan.candidates.size,
                                candidate.title.take(14),
                            ),
                            startedAt = startedAt,
                        ),
                    )
                    val dispatched = MindDeepResearchRunner.executeCandidate(
                        context = appContext,
                        candidate = candidate,
                        manualTrigger = manualTrigger,
                    )
                    if (dispatched != null) {
                        if (dispatched.status == ProactiveDispatchStatus.UNREAD) {
                            deliveredCount++
                        } else {
                            silentBriefCount++
                        }
                    }
                }

                val finishedAt = System.currentTimeMillis()
                val summary = buildCompletionSummary(
                    orientStatus = plan.status,
                    signalCount = collected.signals.size,
                    focusUpdated = plan.focusUpdatedCount,
                    memoryUpdated = plan.memoryUpdatedCount,
                    delivered = deliveredCount,
                    silentBriefs = silentBriefCount,
                )
                MindVaultRepository.updatePulseRunState(
                    MindPulseRunState.Completed(
                        timestampMs = finishedAt,
                        summary = summary,
                    ),
                )
                AndroidAgentLogger.info(
                    "Agent mind pulse completed: manual=$manualTrigger status=${plan.status.name} " +
                        "signals=${collected.signals.size} focus=${plan.focusUpdatedCount} " +
                        "mem=${plan.memoryUpdatedCount} candidates=${plan.candidates.size} delivered=$deliveredCount",
                )
            } catch (cancelled: CancellationException) {
                MindVaultRepository.updatePulseRunState(MindPulseRunState.Idle)
                throw cancelled
            } catch (failure: Throwable) {
                AndroidAgentLogger.warn("Agent mind pulse aborted: type=${failure.safeLogType()}")
                MindVaultRepository.updatePulseRunState(
                    MindPulseRunState.Completed(
                        timestampMs = System.currentTimeMillis(),
                        summary = appContext.getString(R.string.mind_pulse_summary_failed),
                    ),
                )
            } finally {
                runningFlag.set(false)
            }
        }
    }

    private suspend fun calibrateRapportOnConsecutiveDismissals(
        appContext: Context,
        topicKey: String,
        title: String,
    ) {
        if (topicKey.isBlank()) return
        val recent = EtaDatabase.get(appContext).mindDao()
            .recentStatusesForTopic(topicKey, limit = CONSECUTIVE_DISMISS_THRESHOLD)
        if (recent.size >= CONSECUTIVE_DISMISS_THRESHOLD &&
            recent.take(CONSECUTIVE_DISMISS_THRESHOLD).all { it == ProactiveDispatchStatus.DISMISSED.wireValue }
        ) {
            recordSilentBoundaryInRapport(appContext, topicKey, title)
        }
    }

    private fun recordSilentBoundaryInRapport(
        appContext: Context,
        topicKey: String,
        title: String,
    ) {
        val cleanLabel = title.trim().ifBlank { topicKey }.take(36)
        val ruleText = "对「$cleanLabel」（$topicKey）方向保持静默，非用户主动问及不再推送提醒。"
        runCatching {
            MindVaultRepository.upsertSectionItem(
                context = appContext,
                volume = MindVolume.RAPPORT,
                sectionTitle = MindMarkdownStructuredCodec.RAPPORT_SECTION_CALIBRATION,
                itemText = ruleText,
                replaceMatching = topicKey,
                trustLevel = MindTrustLevel.T1_USER_UTTERANCE,
                reason = "dismiss_feedback_calibration",
            )
        }.onFailure { failure ->
            AndroidAgentLogger.debug {
                "Agent mind rapport calibration skipped: type=${failure.safeLogType()}"
            }
        }
    }

    internal fun isAllowedRing1Proposal(proposal: PendingActionProposal): Boolean {
        val toolName = proposal.toolName.trim()
        val args = runCatching { JSONObject(proposal.argumentsJson.ifBlank { "{}" }) }.getOrNull() ?: return false
        if (toolName == "open_uri") {
            return ProactiveActionGate.isSafeOpenUri(args.optString("uri"))
        }
        val resolved = AgentConsolidatedTools.resolve(toolName, args)
        return resolved is AgentConsolidatedTools.Resolution.Matched &&
            resolved.legacyName != "open_uri" &&
            resolved.legacyName in ProactiveActionGate.RING_1_EFFECTIVE_TOOLS
    }

    private fun executeApprovedProposal(
        appContext: Context,
        proposal: PendingActionProposal,
    ): AgentModelClient.ToolResult {
        val localTools = AgentLocalTools(
            context = appContext,
            logger = AndroidAgentLogger,
            browserRunId = "proposal-${proposal.id}",
            browserToolsEnabled = { false },
            terminalToolsEnabled = { false },
            deviceDirectToolsEnabled = { true },
            deviceSensitiveReadToolsEnabled = { false },
            deviceSensitiveActionToolsEnabled = { true },
            memoryToolsEnabled = { false },
            memoryWritable = false,
            virtualDisplayEnabled = { false },
            isToolEnabled = { true },
        )
        return localTools.use { executor ->
            executor.execute(
                AgentModelClient.ToolCall(
                    id = "approve-${UUID.randomUUID()}",
                    name = proposal.toolName.trim(),
                    argumentsJson = proposal.argumentsJson,
                ),
            )
        }
    }

    private fun queryActiveNonPulseConversationIds(context: Context): Set<String> {
        val active = runCatching {
            AgentRuntimeClient(context, AndroidAgentLogger).queryActiveRuns()
        }.getOrNull()
        return if (active is AgentRuntimeClient.ActiveRunsQuery.Known) {
            active.runs
                .filter { it.handoffSource != io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeWire.ETA_MIND_PULSE_HANDOFF_SOURCE }
                .mapNotNullTo(hashSetOf()) { it.conversationId.takeIf(String::isNotBlank) }
        } else {
            emptySet()
        }
    }

    internal fun buildCompletionSummary(
        orientStatus: MindOrientPlanner.OrientStatus,
        signalCount: Int,
        focusUpdated: Int,
        memoryUpdated: Int,
        delivered: Int,
        silentBriefs: Int,
    ): String {
        when (orientStatus) {
            MindOrientPlanner.OrientStatus.NO_MODEL_CONFIGURED ->
                return AppStrings.get(
                    R.string.mind_pulse_summary_no_model,
                    "尚未配置可用模型，请先在模型设置中启用服务商",
                )
            MindOrientPlanner.OrientStatus.REQUEST_FAILED ->
                return AppStrings.get(
                    R.string.mind_pulse_summary_failed,
                    "本次整理未完成，稍后将在空闲时重试",
                )
            MindOrientPlanner.OrientStatus.COMPLETED -> Unit
        }
        val parts = buildList {
            if (delivered > 0) {
                add(AppStrings.get(R.string.mind_pulse_part_delivered, "新增 %1\$d 条主动提醒", delivered))
            }
            if (silentBriefs > 0) {
                add(AppStrings.get(R.string.mind_pulse_part_briefs, "保存 %1\$d 篇探索笔记", silentBriefs))
            }
            if (focusUpdated > 0) {
                add(AppStrings.get(R.string.mind_pulse_part_focus, "更新 %1\$d 项关注", focusUpdated))
            }
            if (memoryUpdated > 0) {
                add(AppStrings.get(R.string.mind_pulse_part_memory, "更新 %1\$d 条长期记忆", memoryUpdated))
            }
        }
        return when {
            parts.isNotEmpty() -> parts.joinToString(" · ")
            signalCount > 0 -> AppStrings.get(
                R.string.mind_pulse_summary_reviewed_quiet,
                "已整理 %1\$d 条近期动态，当前无需打扰",
                signalCount,
            )
            else -> AppStrings.get(
                R.string.mind_pulse_summary_all_clear,
                "整理完成，暂无新增提醒",
            )
        }
    }
}
