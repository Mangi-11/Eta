package io.github.mangi.eta.agent.approval

import android.content.Context
import io.github.mangi.eta.agent.runtime.AgentRunController
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/** 只有队首可审批，等待超时和运行取消都原子地移除请求。 */
internal class ToolApprovalGate(
    val grants: ApprovalGrantStore,
    private val timeoutMs: Long = 180_000L,
    private val clock: () -> Long = System::currentTimeMillis,
    private val onPending: (ApprovalRequest) -> Unit = {},
    private val onWithdrawn: (ApprovalRequest) -> Unit = {},
) {
    private data class Entry(
        val request: ApprovalRequest,
        val completion: CompletableDeferred<ApprovalDecision>,
        val onEvent: (ApprovalRequest, ApprovalDecision?) -> Unit,
        val active: CompletableDeferred<Unit> = CompletableDeferred(),
        var resolving: Boolean = false,
    )

    private val lock = Any()
    private val queue = ArrayDeque<Entry>()
    private val current = MutableStateFlow<ApprovalRequest?>(null)
    val pending = current.asStateFlow()
    private val waiting = MutableStateFlow(0)
    val queuedCount = waiting.asStateFlow()

    // 只发布状态和排队回调时持锁；耗时通知、IPC 和授权写盘在锁外。
    private val callbacks = Channel<() -> Unit>(Channel.UNLIMITED)

    init {
        callbackScope.launch {
            for (action in callbacks) runCatching(action)
        }
    }

    fun evaluateBlocking(
        runId: String, conversationId: String?, tool: String, assessment: ToolRiskAssessment,
        controller: AgentRunController, handoffSessionKey: String? = null, onHandoff: () -> Unit = {},
        allowConversation: Boolean = true, argumentsPreview: String = "",
        onEvent: (ApprovalRequest, ApprovalDecision?) -> Unit = { _, _ -> },
    ): ApprovalDecision = runBlocking {
        evaluate(runId, conversationId, tool, assessment, controller, handoffSessionKey, onHandoff,
            allowConversation, argumentsPreview, onEvent)
    }.also { controller.throwIfCancelled() }

    suspend fun evaluate(
        runId: String, conversationId: String?, tool: String, assessment: ToolRiskAssessment,
        controller: AgentRunController, handoffSessionKey: String? = null, onHandoff: () -> Unit = {},
        allowConversation: Boolean = true, argumentsPreview: String = "",
        onEvent: (ApprovalRequest, ApprovalDecision?) -> Unit = { _, _ -> },
    ): ApprovalDecision = coroutineScope {
        val grantConversation = conversationId.takeIf { allowConversation }
        val cancelled = if (assessment.requiresHumanHandoff) ApprovalDecision.HANDOFF_CANCELLED else ApprovalDecision.DENY
        if (controller.isCancelled) return@coroutineScope cancelled
        if (!assessment.requiresApproval || grants.allows(tool, assessment, grantConversation)) {
            return@coroutineScope ApprovalDecision.ALLOW_ONCE
        }
        val request = ApprovalRequest(UUID.randomUUID().toString(), runId, conversationId, tool,
            argumentsPreview.take(640).ifBlank { ToolRiskClassifier.preview(tool, assessment) }, assessment,
            assessment.canGrantConversation && !grantConversation.isNullOrBlank(), assessment.canGrantAlways,
            clock(), timeoutMs, handoffSessionKey.takeIf { assessment.requiresHumanHandoff })
        val entry = Entry(request, CompletableDeferred(), onEvent)
        val binding = controller.register { finish(entry, cancelled) }
        try {
            synchronized(lock) {
                if (controller.isCancelled) return@coroutineScope cancelled
                queue.addLast(entry)
                publishLocked()
            }
            withTimeoutOrNull(timeoutMs) {
                if (entry.awaitActivation() && assessment.requiresHumanHandoff && !controller.isCancelled) runCatching(onHandoff)
                entry.completion.await()
            } ?: run {
                finish(entry, ApprovalDecision.TIMEOUT)
                entry.completion.getCompletedDecision()
            }
        } finally {
            binding.close()
            finish(entry, cancelled)
        }
    }

    fun resolve(id: String, decision: ApprovalDecision): Boolean {
        val entry = synchronized(lock) {
            val active = queue.firstOrNull()?.takeIf { it.request.id == id && !it.resolving } ?: return false
            val request = active.request
            val handoff = request.assessment.requiresHumanHandoff
            val allowed = when (decision) {
                ApprovalDecision.ALLOW_ONCE, ApprovalDecision.DENY -> !handoff
                ApprovalDecision.ALLOW_CONVERSATION -> request.canGrantConversation
                ApprovalDecision.ALLOW_ALWAYS -> request.canGrantAlways
                ApprovalDecision.HANDOFF_COMPLETED, ApprovalDecision.HANDOFF_CANCELLED -> handoff
                ApprovalDecision.TIMEOUT -> false
            }
            if (!allowed) return false
            active.resolving = true
            active
        }
        val request = entry.request
        val saved = runCatching {
            when (decision) {
                ApprovalDecision.ALLOW_ALWAYS -> grants.grant(request.toolName, request.assessment, ApprovalGrantScope.ALWAYS, null)
                ApprovalDecision.ALLOW_CONVERSATION ->
                    grants.grant(request.toolName, request.assessment, ApprovalGrantScope.CONVERSATION, request.conversationId)
                else -> true
            }
        }.getOrDefault(false)
        if (!saved) {
            synchronized(lock) { entry.resolving = false }
            return false
        }
        return finish(entry, decision)
    }

    private fun finish(entry: Entry, decision: ApprovalDecision): Boolean = synchronized(lock) {
        val wasActive = queue.firstOrNull() === entry
        if (!queue.remove(entry)) return@synchronized false
        if (wasActive) callbacks.trySend { onWithdrawn(entry.request) }
        callbacks.trySend { entry.onEvent(entry.request, decision) }
        entry.completion.complete(decision)
        entry.active.complete(Unit)
        publishLocked()
        true
    }

    private fun publishLocked() {
        while (true) {
            val queued = queue.firstOrNull() ?: break
            if (queued.request == current.value || !grants.allows(queued.request.toolName,
                    queued.request.assessment, queued.request.conversationId.takeIf { queued.request.canGrantConversation },
                )
            ) break
            queue.removeFirst()
            queued.completion.complete(ApprovalDecision.ALLOW_ONCE)
            queued.active.complete(Unit)
        }
        val next = queue.firstOrNull()
        val changed = current.value != next?.request
        current.value = next?.request
        waiting.value = (queue.size - 1).coerceAtLeast(0)
        if (changed && next != null) {
            next.active.complete(Unit)
            callbacks.trySend { next.onEvent(next.request, null) }
            callbacks.trySend { if (pending.value?.id == next.request.id) onPending(next.request) }
        }
    }

    private companion object {
        val callbackScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    private suspend fun Entry.awaitActivation(): Boolean {
        active.await()
        return !completion.isCompleted
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun CompletableDeferred<ApprovalDecision>.getCompletedDecision(): ApprovalDecision = getCompleted()
}

/** Runtime 与通知操作共享同一队列。 */
internal object RuntimeToolApprovals {
    @Volatile private var gate: ToolApprovalGate? = null

    fun get(context: Context): ToolApprovalGate = gate ?: synchronized(this) {
        gate ?: context.applicationContext.let { app ->
            ToolApprovalGate(ApprovalGrantStore(app.filesDir),
                onPending = { ApprovalNotificationManager.show(app, it) },
                onWithdrawn = { ApprovalNotificationManager.dismiss(app, it.id) },
            ).also { gate = it }
        }
    }

    fun clearConversation(conversationId: String) { gate?.grants?.clearConversation(conversationId) }
}
