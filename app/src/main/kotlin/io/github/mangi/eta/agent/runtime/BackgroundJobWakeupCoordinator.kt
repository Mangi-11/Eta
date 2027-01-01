package io.github.mangi.eta.agent.runtime

import android.content.Context
import io.github.mangi.eta.agent.device.RootAccess
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeClient
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeWire
import io.github.mangi.eta.agent.terminal.DaemonLogsResult
import io.github.mangi.eta.agent.terminal.DetachedTask
import io.github.mangi.eta.agent.terminal.commandStatus
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 后台终端任务完成后的会话唤醒协调器。
 *
 * 进程级单例持有最近完成回合的续跑上下文，不受 [AgentRuntimeService] 空闲回收影响：
 * - 来源会话正在执行时，以静默 steer 注入当前回合；
 * - 来源会话正在收尾提交时，先入待投递队列，待回合落盘后立即续跑；
 * - 来源会话空闲时，按连续唤醒上限构造续跑请求并重新唤醒 Runtime。
 */
internal class BackgroundJobWakeupCoordinator(
    private val deliverToActiveRun: (conversationId: String, notice: String) -> ActiveRunDelivery,
    private val launchContinuation: (AgentRuntimeWire.RunRequest) -> Unit,
    private val maxConsecutiveWakes: Int = MAX_CONSECUTIVE_WAKES,
    private val maxTrackedConversations: Int = MAX_TRACKED_CONVERSATIONS,
    private val maxPendingNotices: Int = MAX_PENDING_NOTICES_PER_CONVERSATION,
) {
    enum class ActiveRunDelivery {
        DELIVERED,
        RUN_ENDING,
        NO_ACTIVE_RUN,
    }

    private data class CompletedTurn(
        val request: AgentRuntimeWire.RunRequest,
        val response: AgentModelClient.ModelResponse.Text,
    )

    private val lock = Any()
    private val lastCompleted = object : LinkedHashMap<String, CompletedTurn>(
        maxTrackedConversations + 1,
        0.75f,
        true,
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CompletedTurn>): Boolean =
            size > maxTrackedConversations
    }
    private val consecutiveWakes = mutableMapOf<String, Int>()
    private val wakeupRunIds = mutableSetOf<String>()
    private val launchingConversations = mutableSetOf<String>()
    private val pendingNotices = mutableMapOf<String, MutableList<String>>()

    fun recordUserTurn(conversationId: String) {
        if (conversationId.isBlank()) return
        synchronized(lock) {
            consecutiveWakes.remove(conversationId)
            pendingNotices.remove(conversationId)
        }
    }

    fun consumeWakeupRunId(runId: String): Boolean {
        if (runId.isBlank()) return false
        return synchronized(lock) { wakeupRunIds.remove(runId) }
    }

    /** 唤醒请求已被 Runtime 接纳后，顺带把启动窗口期内到达的其他完成通知注入该活跃回合。 */
    fun markWakeupAdmitted(conversationId: String): List<String> {
        if (conversationId.isBlank()) return emptyList()
        return synchronized(lock) {
            launchingConversations.remove(conversationId)
            pendingNotices.remove(conversationId).orEmpty()
        }
    }

    fun clearPendingLaunch(runId: String, conversationId: String) {
        synchronized(lock) {
            wakeupRunIds.remove(runId)
            launchingConversations.remove(conversationId)
        }
    }

    fun recordCompletedTurn(
        conversationId: String,
        request: AgentRuntimeWire.RunRequest,
        response: AgentModelClient.ModelResponse.Text,
    ) {
        if (conversationId.isBlank()) return
        if (request.operation != AgentRuntimeWire.OP_CHAT ||
            request.handoff?.source != AgentRuntimeWire.AGENT_UI_HANDOFF_SOURCE
        ) {
            return
        }
        val queuedRequest = synchronized(lock) {
            lastCompleted[conversationId] = CompletedTurn(request, response)
            launchingConversations.remove(conversationId)
            val queued = pendingNotices.remove(conversationId)
            if (queued.isNullOrEmpty()) {
                null
            } else {
                prepareIdleWakeupLocked(conversationId, queued.joinToString("\n\n"))
            }
        }
        queuedRequest?.let { dispatchContinuation(conversationId, it) }
    }

    fun recordRunEndedWithoutCompletion(conversationId: String) {
        if (conversationId.isBlank()) return
        synchronized(lock) {
            launchingConversations.remove(conversationId)
            pendingNotices.remove(conversationId)
        }
    }

    fun onTaskCompleted(
        task: DetachedTask,
        outputPath: String,
        tailOutput: String,
        outputTruncated: Boolean,
    ): Boolean {
        val conversationId = task.conversationId?.takeIf { it.isNotBlank() } ?: return false
        if (task.endReason == "stopped") return false
        val notice = formatCompletionNotice(
            task = task,
            outputPath = outputPath,
            tailOutput = tailOutput,
            outputTruncated = outputTruncated,
        )
        return deliverOrWake(conversationId, notice)
    }

    private fun deliverOrWake(conversationId: String, notice: String): Boolean {
        synchronized(lock) {
            if (conversationId in launchingConversations) {
                enqueuePendingLocked(conversationId, notice)
                return true
            }
        }
        return when (deliverToActiveRun(conversationId, notice)) {
            ActiveRunDelivery.DELIVERED -> true
            ActiveRunDelivery.RUN_ENDING -> {
                synchronized(lock) { enqueuePendingLocked(conversationId, notice) }
                true
            }
            ActiveRunDelivery.NO_ACTIVE_RUN -> {
                val continuation = synchronized(lock) {
                    if (conversationId in launchingConversations) {
                        enqueuePendingLocked(conversationId, notice)
                        return true
                    }
                    prepareIdleWakeupLocked(conversationId, notice)
                } ?: return false
                dispatchContinuation(conversationId, continuation)
            }
        }
    }

    private fun enqueuePendingLocked(conversationId: String, notice: String) {
        val list = pendingNotices.getOrPut(conversationId) { mutableListOf() }
        if (list.size >= maxPendingNotices) {
            list.removeAt(0)
        }
        list += notice
    }

    private fun prepareIdleWakeupLocked(
        conversationId: String,
        notice: String,
    ): AgentRuntimeWire.RunRequest? {
        val currentWakes = consecutiveWakes[conversationId] ?: 0
        if (currentWakes >= maxConsecutiveWakes) return null
        val completed = lastCompleted[conversationId] ?: return null
        val continuation = AgentContinuationBuilder.build(
            request = completed.request,
            response = completed.response,
            supplement = notice,
            displayInUi = false,
        )
        consecutiveWakes[conversationId] = currentWakes + 1
        wakeupRunIds += continuation.runId
        launchingConversations += conversationId
        return continuation
    }

    private fun dispatchContinuation(
        conversationId: String,
        request: AgentRuntimeWire.RunRequest,
    ): Boolean {
        return try {
            launchContinuation(request)
            true
        } catch (failure: Throwable) {
            synchronized(lock) {
                wakeupRunIds.remove(request.runId)
                launchingConversations.remove(conversationId)
                val count = consecutiveWakes[conversationId] ?: 0
                if (count <= 1) consecutiveWakes.remove(conversationId) else consecutiveWakes[conversationId] = count - 1
            }
            false
        }
    }

    companion object {
        const val MAX_CONSECUTIVE_WAKES = 3
        const val MAX_TRACKED_CONVERSATIONS = 16
        const val MAX_PENDING_NOTICES_PER_CONVERSATION = 8
        const val INLINE_TAIL_READ_BYTES = 4_096
        private const val INLINE_TAIL_MAX_CHARS = 4_000

        private val wakeupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        @Volatile
        private var hostContext: Context? = null

        val shared = BackgroundJobWakeupCoordinator(
            deliverToActiveRun = AgentRuntimeService::deliverBackgroundNotice,
            launchContinuation = ::launchViaRuntimeClient,
        )

        fun onTaskCompleted(
            context: Context,
            task: DetachedTask,
            outputPath: String,
            logs: DaemonLogsResult,
        ): Boolean {
            hostContext = context.applicationContext
            val tail = if (logs.ok) logs.text else ""
            val truncated = if (logs.ok) logs.truncated else false
            return shared.onTaskCompleted(
                task = task,
                outputPath = outputPath,
                tailOutput = tail,
                outputTruncated = truncated,
            )
        }

        private fun launchViaRuntimeClient(request: AgentRuntimeWire.RunRequest) {
            val app = hostContext ?: throw IllegalStateException("Background wakeup host context unavailable")
            val conversationId = AgentConversationIdentity.fromHandoff(request.handoff, request.runId)
            val leaseId = "bg-wakeup:${request.runId}"
            // 后台命令的 FGS 租约即将释放；先接力持有租约，避免退后台或锁屏后无法拉起 Runtime。
            AgentExecutionService.acquire(
                app,
                leaseId,
                allowBoundFallback = RootAccess.isGranted,
                onStop = {},
            )
            wakeupScope.launch {
                try {
                    when (val outcome = AgentRuntimeClient(app, AndroidAgentLogger).run(request) { _ -> }) {
                        is AgentRuntimeClient.RunOutcome.Completed -> if (!outcome.result.ok) {
                            shared.clearPendingLaunch(request.runId, conversationId)
                        }
                        AgentRuntimeClient.RunOutcome.Detached -> Unit
                    }
                } catch (failure: Throwable) {
                    shared.clearPendingLaunch(request.runId, conversationId)
                    AndroidAgentLogger.warn(
                        "Background job wakeup launch failed: type=${failure.safeLogType()}",
                    )
                } finally {
                    AgentExecutionService.release(leaseId)
                }
            }
        }

        internal fun formatCompletionNotice(
            task: DetachedTask,
            outputPath: String,
            tailOutput: String,
            outputTruncated: Boolean,
        ): String {
            val durationMs = ((task.completedAt ?: System.currentTimeMillis()) - task.startedAt).coerceAtLeast(0)
            val trimmedTail = tailOutput.trimEnd('\r', '\n')
            val charTruncated = trimmedTail.length > INLINE_TAIL_MAX_CHARS
            val inlineTail = if (charTruncated) {
                trimmedTail.takeLast(INLINE_TAIL_MAX_CHARS)
            } else {
                trimmedTail
            }
            val truncated = outputTruncated || charTruncated
            return buildString {
                appendLine("[Background terminal job finished]")
                appendLine("job_id: ${task.id}")
                if (task.description.isNotBlank()) {
                    appendLine("description: ${task.description}")
                }
                appendLine("status: ${task.commandStatus}")
                task.exitCode?.let { appendLine("exit_code: $it") }
                task.endReason?.let { appendLine("end_reason: $it") }
                appendLine("duration: ${formatDuration(durationMs)}")
                appendLine("cwd: ${task.cwd}")
                if (outputPath.isNotBlank()) {
                    appendLine("output_path: $outputPath")
                }
                if (inlineTail.isEmpty()) {
                    append("output: (no output)")
                } else {
                    val header = if (truncated) {
                        "output (tail, truncated; read output_path for full log):"
                    } else {
                        "output:"
                    }
                    appendLine(header)
                    append(inlineTail)
                }
            }
        }

        private fun formatDuration(durationMs: Long): String {
            if (durationMs < 1_000) return "${durationMs}ms"
            val totalSeconds = durationMs / 1_000
            val minutes = totalSeconds / 60
            val seconds = totalSeconds % 60
            return if (minutes > 0) "${minutes}m${seconds}s" else "${seconds}s"
        }
    }
}
