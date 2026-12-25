package io.github.mangi.eta.agent.mind

import android.content.Context
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.runtime.archive.AgentExternalArchivePayload
import io.github.mangi.eta.agent.runtime.archive.AgentRunArchiveStore
import io.github.mangi.eta.agent.runtime.archive.AgentRuntimeResultStore
import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeClient
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeWire
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.core.safeLogType
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.db.toEntity
import io.github.mangi.eta.data.mind.MindVaultRepository
import io.github.mangi.eta.data.mind.MindVolume
import io.github.mangi.eta.data.mind.ProactiveDeliveryTier
import io.github.mangi.eta.data.mind.ProactiveDispatchItem
import io.github.mangi.eta.data.mind.ProactiveDispatchStatus
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

/**
 * Stage 2 & Stage 3：受限沙箱多步深研、Pre-Speak 开口前本机复核与分级投递。
 *
 * - 通过 [AgentRuntimeClient] 以 [AgentRuntimeWire.ETA_MIND_PULSE_HANDOFF_SOURCE] 静默执行（`maxRounds = 8`，`repeatToolBreakerEnabled = true`）；
 * - 动态时间与课题上下文全部置于首条 User 消息中，保持 System 提示词字节稳定以命中 Provider 前缀缓存；
 * - 完成后立即在本地 ACK 清理 `runtime_results`，执行 Pre-Speak 复核，并将有实质价值的成果固化为
 *   AI 先开口会话归档（`agentInitiated = true, userText = ""`）与 `mind_proactive_dispatches` 记录。
 */
internal object MindDeepResearchRunner {
    const val MAX_RESEARCH_ROUNDS = 8
    private const val RESEARCH_RUN_TIMEOUT_MS = 180_000L
    private const val SILENT_SKIP_MARKER = "[SILENT_NO_VALUE]"

    suspend fun executeCandidate(
        context: Context,
        candidate: MindOrientPlanner.ResearchCandidate,
        manualTrigger: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): ProactiveDispatchItem? = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val baseConfig = resolveResearchModelConfig() ?: return@withContext null

        val dispatchId = UUID.randomUUID().toString()
        val runId = "pulse-$dispatchId"
        val archiveKey = "mind_dispatch:$dispatchId"

        val gate = ProactiveActionGate(
            initiallyTainted = candidate.carriesUntrustedContext,
            userExplicitUrls = candidate.allowedUserUrls,
            dispatchId = dispatchId,
        )
        MindPulseSandboxRegistry.register(
            MindPulseSandboxRegistry.SandboxSession(
                runId = runId,
                dispatchId = dispatchId,
                topicKey = candidate.topicKey,
                gate = gate,
            ),
        )

        val initialArchivePayload = AgentExternalArchivePayload(
            userText = "",
            conversationKey = archiveKey,
            title = candidate.title,
            thinkingEnabled = baseConfig.thinkingEnabled,
            reasoningEffort = baseConfig.effectiveReasoningEffort,
            agentInitiated = true,
            originSummary = candidate.originSummary,
            dispatchId = dispatchId,
        )

        val rapportExcerpt = MindVaultRepository.snapshot(appContext, MindVolume.RAPPORT).content.take(2_400)
        val researchPrompt = buildResearchUserPrompt(
            candidate = candidate,
            rapportExcerpt = rapportExcerpt,
            nowMs = nowMs,
        )

        val request = AgentRuntimeWire.RunRequest(
            runId = runId,
            prompt = researchPrompt,
            images = emptyList(),
            config = baseConfig,
            handoff = AgentRuntimeWire.EntryHandoff(
                id = runId,
                source = AgentRuntimeWire.ETA_MIND_PULSE_HANDOFF_SOURCE,
                payload = initialArchivePayload.toJson(),
                dismissEntrySurfaceOnForegroundOperation = false,
            ),
            modelSessionId = archiveKey,
        )

        val inputTokensByRound = ConcurrentHashMap<Int, Int>()
        val runtimeClient = AgentRuntimeClient(appContext, AndroidAgentLogger)
        val timedOut = AtomicBoolean(false)
        val outcome = try {
            coroutineScope {
                val watchdog = launch {
                    delay(RESEARCH_RUN_TIMEOUT_MS)
                    timedOut.set(true)
                    runCatching { runtimeClient.cancelRun(runId) }
                }
                try {
                    runInterruptible(Dispatchers.IO) {
                        runtimeClient.run(request) { event ->
                            if (event is AgentEvent.UsageReceived) {
                                val roundTokens = event.usage.inputTokens ?: 0
                                if (roundTokens > 0) {
                                    inputTokensByRound[event.round] = roundTokens
                                }
                            }
                        }
                    }
                } finally {
                    watchdog.cancel()
                }
            }
        } catch (cancelled: CancellationException) {
            runCatching { runtimeClient.cancelRun(runId) }
            runCatching { AgentRunArchiveStore.remove(appContext, runId) }
            if (!timedOut.get()) throw cancelled
            null
        } catch (failure: Throwable) {
            AndroidAgentLogger.warn("Agent mind Stage 2 research run failed: type=${failure.safeLogType()}")
            null
        } finally {
            MindPulseSandboxRegistry.unregister(runId)
            runCatching { AgentRuntimeResultStore.remove(appContext, runId) }
        }

        if (outcome is AgentRuntimeClient.RunOutcome.Detached) {
            runCatching { runtimeClient.cancelRun(runId) }
        }
        val runResult = (outcome as? AgentRuntimeClient.RunOutcome.Completed)?.result
        if (runResult == null || !runResult.ok || timedOut.get()) {
            runCatching { AgentRunArchiveStore.remove(appContext, runId) }
            return@withContext null
        }

        val consumedInputTokens = inputTokensByRound.values.sum()
        if (consumedInputTokens > 0) {
            MindTokenBudgetTracker.recordTokens(appContext, consumedInputTokens)
        }

        val finalTimeMs = System.currentTimeMillis()
        val briefSlug = gate.writtenBriefSlug
        val pendingProposal = gate.pendingProposal?.let { prop ->
            if (prop.evidenceBriefSlug == null && briefSlug != null) {
                prop.copy(evidenceBriefSlug = briefSlug)
            } else {
                prop
            }
        }

        // Stage 3：Pre-Speak 本机复核
        val suppressedDuringRun = MindVaultRepository.isSuppressed(
            context = appContext,
            queryOrTopic = candidate.title,
            topicKey = candidate.topicKey,
            nowMs = finalTimeMs,
        )
        val rawReply = runResult.content.trim()
        val selfJudgedNoValue = rawReply.contains(SILENT_SKIP_MARKER) ||
            (rawReply.isEmpty() && briefSlug == null && pendingProposal == null)

        if (suppressedDuringRun || selfJudgedNoValue) {
            runCatching { AgentRunArchiveStore.remove(appContext, runId) }
            if (!suppressedDuringRun && briefSlug != null) {
                val silentItem = ProactiveDispatchItem(
                    id = dispatchId,
                    topicKey = candidate.topicKey,
                    title = candidate.title,
                    preview = AppStrings.get(R.string.mind_silent_brief_saved_preview, "已保存探索笔记"),
                    originSummary = candidate.originSummary,
                    deliveryTier = ProactiveDeliveryTier.SILENT,
                    status = ProactiveDispatchStatus.AUTO_RESOLVED,
                    archiveConversationKey = null,
                    briefSlug = briefSlug,
                    createdAtMs = finalTimeMs,
                    updatedAtMs = finalTimeMs,
                    resolvedAtMs = finalTimeMs,
                )
                EtaDatabase.get(appContext).mindDao().upsertDispatch(silentItem.toEntity())
                return@withContext silentItem
            }
            return@withContext null
        }

        val cleanOpeningMessage = rawReply.replace(SILENT_SKIP_MARKER, "").trim()
        val previewLine = summarizeDispatchPreview(cleanOpeningMessage, candidate.title)
        val effectiveTier = resolveFinalDeliveryTier(
            appContext = appContext,
            suggested = candidate.suggestedDeliveryTier,
            topicKey = candidate.topicKey,
            manualTrigger = manualTrigger,
            nowMs = finalTimeMs,
        )

        // 若最终判定为 SILENT，不留未读会话打扰，仅保留简报与静默记录。
        if (effectiveTier == ProactiveDeliveryTier.SILENT) {
            runCatching { AgentRunArchiveStore.remove(appContext, runId) }
        }

        val dispatchItem = ProactiveDispatchItem(
            id = dispatchId,
            topicKey = candidate.topicKey,
            title = candidate.title,
            preview = previewLine,
            originSummary = candidate.originSummary,
            deliveryTier = effectiveTier,
            status = if (effectiveTier == ProactiveDeliveryTier.SILENT) {
                ProactiveDispatchStatus.AUTO_RESOLVED
            } else {
                ProactiveDispatchStatus.UNREAD
            },
            archiveConversationKey = archiveKey.takeIf { effectiveTier != ProactiveDeliveryTier.SILENT },
            briefSlug = briefSlug,
            pendingAction = pendingProposal,
            notified = false,
            createdAtMs = finalTimeMs,
            updatedAtMs = finalTimeMs,
            resolvedAtMs = finalTimeMs.takeIf { effectiveTier == ProactiveDeliveryTier.SILENT },
        )

        val dao = EtaDatabase.get(appContext).mindDao()
        dao.upsertDispatch(dispatchItem.toEntity())

        if (effectiveTier == ProactiveDeliveryTier.NOTIFICATION) {
            val notified = MindProactiveNotificationManager.notifyDispatch(appContext, dispatchItem)
            if (notified) {
                val updated = dispatchItem.copy(notified = true)
                dao.upsertDispatch(updated.toEntity())
                return@withContext updated
            }
        }
        dispatchItem
    }

    private suspend fun resolveResearchModelConfig(): AgentModelClient.ModelConfig? {
        val base = RuntimeConfigRepository.currentRuntimeConfig() ?: return null
        return base.copy(
            terminalTools = false,
            browserTools = Prefs.isEnabled(Prefs.Keys.AGENT_BROWSER_TOOLS),
            deviceDirectTools = Prefs.isEnabled(Prefs.Keys.AGENT_DEVICE_DIRECT_TOOLS),
            deviceSensitiveReadTools = Prefs.isEnabled(Prefs.Keys.AGENT_DEVICE_SENSITIVE_READ_TOOLS),
            // 开启基础能力目录投影以便模型看到 Ring 1 提案工具（calendar/note/alarm），实际执行由 ProactiveActionGate 确定性挂起拦截！
            deviceSensitiveActionTools = true,
            subagentTools = false,
            hostedWebSearchEnabled = false,
        )
    }

    private suspend fun resolveFinalDeliveryTier(
        appContext: Context,
        suggested: ProactiveDeliveryTier,
        topicKey: String,
        manualTrigger: Boolean,
        nowMs: Long,
    ): ProactiveDeliveryTier {
        if (suggested == ProactiveDeliveryTier.SILENT) return ProactiveDeliveryTier.SILENT
        if (suggested == ProactiveDeliveryTier.QUIET_DESK) return ProactiveDeliveryTier.QUIET_DESK

        if (!Prefs.isMindProactiveNotificationsEnabled()) {
            return ProactiveDeliveryTier.QUIET_DESK
        }
        // 夜间静默窗口（23:00 - 08:00）：自动脉冲降级为桌角留笺，不响铃弹窗打扰睡眠。
        if (!manualTrigger) {
            val hour = Instant.ofEpochMilli(nowMs).atZone(ZoneId.systemDefault()).hour
            if (hour >= 23 || hour < 8) {
                return ProactiveDeliveryTier.QUIET_DESK
            }
        }
        val recent = EtaDatabase.get(appContext).mindDao().recentStatusesForTopic(topicKey, limit = 2)
        if (recent.firstOrNull() == ProactiveDispatchStatus.DISMISSED.wireValue) {
            return ProactiveDeliveryTier.QUIET_DESK
        }
        return ProactiveDeliveryTier.NOTIFICATION
    }

    private fun buildResearchUserPrompt(
        candidate: MindOrientPlanner.ResearchCandidate,
        rapportExcerpt: String,
        nowMs: Long,
    ): String {
        val nowStr = Instant.ofEpochMilli(nowMs)
            .atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm (EEEE) VV", Locale.CHINA))
        return buildString {
            appendLine("[后台自主深研任务 · 用户尚未开口，你将作为深思熟虑的个人幕僚先开口汇报]")
            appendLine("当前时间：$nowStr")
            appendLine("课题标识：${candidate.topicKey}")
            appendLine("课题标题：${candidate.title}")
            appendLine("触发缘起：${candidate.originSummary}")
            appendLine()
            appendLine("核实目标：")
            appendLine(candidate.question)
            appendLine()
            if (rapportExcerpt.isNotBlank()) {
                appendLine("<user_rapport_preferences>")
                appendLine(rapportExcerpt)
                appendLine("</user_rapport_preferences>")
                appendLine()
            }
            appendLine("执行与先开口规范：")
            appendLine("1. 优先并行调用只读工具（web_search / fetch_url / 日历 / 个人检索 / mind_read）交叉核实事实，不猜测、不编造。")
            appendLine("2. 若查证包含多条资料、对比分析或参考链接，先调用 mind_write_brief(slug=\"${candidate.topicKey}\", ...) 沉淀完整 Markdown 研究简报，再在开场白中给出精炼结论。")
            appendLine("3. 若需帮用户创建日程、便签或闹钟，直接调用对应工具一次，系统会自动挂起为待用户一键批准的提案卡片。")
            appendLine("4. 若核实后发现并无实质新进展、误报或无需打扰用户，请只输出 $SILENT_SKIP_MARKER，不要凑字数寒暄。")
            appendLine("5. 确有价值时，直接以自然、克制、真诚的第一人称幕僚口吻向用户先开口（2~4 个简短自然段，结论前置，省去“你好/打扰了”等套话）。")
        }
    }

    private fun summarizeDispatchPreview(content: String, fallback: String): String {
        val cleaned = content
            .replace(Regex("```[\\s\\S]*?```"), " ")
            .replace(Regex("\\[([^\\]]+)]\\([^)]+\\)"), "$1")
            .replace(Regex("[#>*`]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return if (cleaned.isEmpty()) {
            fallback
        } else if (cleaned.length <= 120) {
            cleaned
        } else {
            cleaned.take(119).trimEnd() + "…"
        }
    }
}
