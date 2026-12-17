package io.github.mangi.eta.agent.runtime.ipc

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import io.github.mangi.eta.R
import io.github.mangi.eta.core.AgentLogger
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.core.safeLogType
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import io.github.mangi.eta.agent.runtime.archive.AgentResultMailbox

/**
 * 入口进程侧的 Runtime 客户端。
 *
 * 它只负责把一次 Agent 请求交给模块进程，并把事件/结果带回入口适配层；
 * 不执行模型、不执行工具、不渲染 UI。
 */
internal class AgentRuntimeClient(
    private val context: Context,
    private val logger: AgentLogger,
    private val acquireLease: () -> AgentRuntimeConnection.Lease? = {
        AgentRuntimeConnection.acquire(context, logger)
    },
) {
    sealed interface RunOutcome {
        data class Completed(val result: AgentRuntimeWire.RunResult) : RunOutcome
        data object Detached : RunOutcome
    }

    sealed interface AttachOutcome {
        data class Completed(val result: AgentRuntimeWire.RunResult) : AttachOutcome
        data object NotActive : AttachOutcome
        data object Unavailable : AttachOutcome
    }

    sealed interface SteerOutcome {
        data class Accepted(val supplementIndex: Int) : SteerOutcome
        data object Rejected : SteerOutcome
        data object Unavailable : SteerOutcome
    }

    sealed interface ActiveRunQuery {
        data class Known(val runId: String?) : ActiveRunQuery
        data object Unavailable : ActiveRunQuery
    }

    sealed interface ActiveRunsQuery {
        data class Known(val runs: List<AgentRuntimeWire.ActiveRunSnapshot>) : ActiveRunsQuery {
            val runIds: Set<String> get() = runs.mapTo(linkedSetOf()) { it.runId }
        }
        data object Unavailable : ActiveRunsQuery
    }

    sealed interface CompletedRunsQuery {
        data class Known(val runs: List<AgentRuntimeWire.CompletedRun>) : CompletedRunsQuery
        data object Unavailable : CompletedRunsQuery
    }

    fun run(
        request: AgentRuntimeWire.RunRequest,
        onEvent: (AgentEvent) -> Unit
    ): RunOutcome {
        val resultLatch = CountDownLatch(1)
        val resultRef = AgentResultMailbox()
        val activeOnEvent = AtomicReference<((AgentEvent) -> Unit)?>(onEvent)
        val clientMessenger = Messenger(
            ClientHandler(
                onEvent = { event -> activeOnEvent.get()?.invoke(event) },
                onResult = { result ->
                    resultRef.set(result)
                    resultLatch.countDown()
                },
            )
        )

        val lease = acquireLease()
            ?: return RunOutcome.Completed(
                AgentRuntimeWire.RunResult(
                    "",
                    false,
                    "",
                    AppStrings.get(R.string.runtime_err_bind_failed, "Agent Runtime 服务绑定失败"),
                ),
            )
        val serviceMessenger = lease.messenger
        val deathRecipient = IBinder.DeathRecipient {
            if (resultRef.get() == null) {
                resultRef.set(
                    AgentRuntimeWire.toBundle(
                        AgentRuntimeWire.RunResult(
                            request.runId,
                            false,
                            "",
                            AppStrings.get(R.string.runtime_err_disconnected, "Agent Runtime 服务连接已断开"),
                            contextSnapshotRef = request.runId,
                        )
                    )
                )
                resultLatch.countDown()
            }
        }

        try {
            lease.binder.linkToDeath(deathRecipient, 0)
            AgentRuntimeImageTransfer.prepare(context, request.images).use { preparedImages ->
                val msg = Message.obtain(null, AgentRuntimeWire.MSG_START_RUN)
                msg.replyTo = clientMessenger
                msg.data = AgentRuntimeWire.toBundle(request, preparedImages.images, context.cacheDir)
                AgentRuntimeWire.sendStartRequest(serviceMessenger, msg)
            }
            // 最终结果或 Binder 断连负责唤醒；正常长任务不因客户端等待时长被取消。
            resultLatch.await()
            return RunOutcome.Completed(
                resultRef.get()?.let(AgentRuntimeWire::runResultFromBundle)
                    ?: AgentRuntimeWire.RunResult(
                        "",
                        false,
                        "",
                        AppStrings.get(R.string.runtime_err_no_result, "Agent Runtime 未返回结果"),
                    ),
            )
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            // 等待线程被中断仅表示前端观察者脱离（例如 Activity 因返回被系统销毁），
            // 不代表取消后台任务；显式停止统一通过 cancelRun(runId)。
            return RunOutcome.Detached
        } catch (throwable: Throwable) {
            logger.warn("Agent runtime start request failed: type=${throwable.safeLogType()}")
            return RunOutcome.Completed(
                AgentRuntimeWire.RunResult(
                    runId = request.runId,
                    contextSnapshotRef = request.runId,
                    ok = false,
                    content = "",
                    error = when (throwable) {
                        is AgentRuntimeWire.PayloadTooLargeException -> throwable.message
                        is AgentRuntimeImageTransfer.ImageTransferException -> throwable.message
                        else -> AppStrings.get(
                            R.string.runtime_err_send_failed,
                            "Agent Runtime 请求发送失败（%1\$s）",
                            throwable.safeLogType(),
                        )
                    },
                ),
            )
        } finally {
            activeOnEvent.set(null)
            resultRef.close()
            runCatching { lease.binder.unlinkToDeath(deathRecipient, 0) }
            lease.close()
        }
    }

    fun cancelRun(runId: String) {
        if (runId.isBlank()) return
        withRuntimeMessenger(Unit) { serviceMessenger ->
            val msg = Message.obtain(null, AgentRuntimeWire.MSG_CANCEL)
            msg.data = AgentRuntimeWire.ackBundle(runId)
            serviceMessenger.send(msg)
        }
    }

    fun cancelSubagent(runId: String, toolCallId: String, subagentId: String) {
        if (toolCallId.isBlank() && subagentId.isBlank()) return
        withRuntimeMessenger(Unit) { serviceMessenger ->
            val msg = Message.obtain(null, AgentRuntimeWire.MSG_CANCEL_SUBAGENT)
            msg.data = AgentRuntimeWire.cancelSubagentBundle(runId, toolCallId, subagentId)
            serviceMessenger.send(msg)
        }
    }

    fun steerRun(runId: String, text: String): SteerOutcome {
        val trimmed = text.trim()
        if (runId.isBlank() || trimmed.isBlank()) return SteerOutcome.Rejected
        val responseLatch = CountDownLatch(1)
        val acceptedRef = AtomicReference<Boolean?>(null)
        val indexRef = AtomicReference(0)
        val clientMessenger = Messenger(
            SteerHandler { accepted, supplementIndex ->
                acceptedRef.set(accepted)
                indexRef.set(supplementIndex)
                responseLatch.countDown()
            }
        )
        val lease = acquireLease()
            ?: return SteerOutcome.Unavailable
        val deathRecipient = IBinder.DeathRecipient {
            responseLatch.countDown()
        }
        return try {
            lease.binder.linkToDeath(deathRecipient, 0)
            val msg = Message.obtain(null, AgentRuntimeWire.MSG_STEER)
            msg.replyTo = clientMessenger
            msg.data = AgentRuntimeWire.steerBundle(runId, trimmed, context.cacheDir)
            AgentWireText.send(lease.messenger, msg)
            if (!responseLatch.await(RESPONSE_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                SteerOutcome.Unavailable
            } else {
                when (acceptedRef.get()) {
                    true -> SteerOutcome.Accepted(indexRef.get())
                    false -> SteerOutcome.Rejected
                    null -> SteerOutcome.Unavailable
                }
            }
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            SteerOutcome.Unavailable
        } catch (throwable: Throwable) {
            logger.warn("Agent runtime steer failed: type=${throwable.safeLogType()}")
            SteerOutcome.Unavailable
        } finally {
            runCatching { lease.binder.unlinkToDeath(deathRecipient, 0) }
            lease.close()
        }
    }

    fun ackResult(runId: String): Boolean {
        if (runId.isBlank()) return false
        return withRuntimeMessenger(false) { serviceMessenger ->
            val msg = Message.obtain(null, AgentRuntimeWire.MSG_ACK_RESULT)
            msg.data = AgentRuntimeWire.ackBundle(runId)
            serviceMessenger.send(msg)
            true
        }
    }

    fun drainCompletedRuns(): List<AgentRuntimeWire.CompletedRun> {
        return when (val query = queryCompletedRuns()) {
            is CompletedRunsQuery.Known -> query.runs
            CompletedRunsQuery.Unavailable -> emptyList()
        }
    }

    fun queryCompletedRuns(): CompletedRunsQuery {
        val resultLatch = CountDownLatch(1)
        val resultRef = AtomicReference<List<AgentRuntimeWire.CompletedRun>>(emptyList())
        val clientMessenger = Messenger(
            DrainHandler { results ->
                resultRef.set(results)
                resultLatch.countDown()
            }
        )

        return withRuntimeMessenger<CompletedRunsQuery>(CompletedRunsQuery.Unavailable) { serviceMessenger ->
            val msg = Message.obtain(null, AgentRuntimeWire.MSG_DRAIN_RESULTS)
            msg.data = Bundle().apply { putBoolean("complete_result_refs", true) }
            msg.replyTo = clientMessenger
            serviceMessenger.send(msg)
            if (resultLatch.await(RESPONSE_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                val resolved = resultRef.get().map { completed ->
                    if (completed.result.contextSnapshotRef.isBlank()) completed else {
                        val full = readCompletedResult(serviceMessenger, completed)
                            ?: return@withRuntimeMessenger CompletedRunsQuery.Unavailable
                        completed.copy(result = full)
                    }
                }
                CompletedRunsQuery.Known(resolved)
            } else {
                CompletedRunsQuery.Unavailable
            }
        }
    }

    private fun readCompletedResult(
        service: Messenger,
        completed: AgentRuntimeWire.CompletedRun,
    ): AgentRuntimeWire.RunResult? = AgentResultMailbox().use { mailbox ->
        val received = CountDownLatch(1)
        val receiver = Messenger(ClientHandler(onEvent = {}, onResult = {
            mailbox.set(it)
            received.countDown()
        }))
        service.send(Message.obtain(null, AgentRuntimeWire.MSG_READ_CONTEXT_RESULT).apply {
            replyTo = receiver
            data = AgentRuntimeWire.ackBundle(completed.result.runId).apply {
                putString("context_owner", completed.handoff.payload)
            }
        })
        if (!received.await(RESPONSE_TIMEOUT_SECONDS, TimeUnit.SECONDS)) return@use null
        val bundle = mailbox.get() ?: return@use null
        AgentRuntimeWire.runResultFromBundle(bundle).takeIf {
            it.runId == completed.result.runId && it.contextSnapshotRef.isBlank()
        }
    }

    fun queryActiveRun(): ActiveRunQuery {
        val responseLatch = CountDownLatch(1)
        val runIdRef = AtomicReference("")
        val clientMessenger = Messenger(
            ActiveRunHandler { runId ->
                runIdRef.set(runId)
                responseLatch.countDown()
            }
        )

        return withRuntimeMessenger<ActiveRunQuery>(ActiveRunQuery.Unavailable) { serviceMessenger ->
            val msg = Message.obtain(null, AgentRuntimeWire.MSG_QUERY_ACTIVE_RUN)
            msg.replyTo = clientMessenger
            serviceMessenger.send(msg)
            if (!responseLatch.await(RESPONSE_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                ActiveRunQuery.Unavailable
            } else {
                ActiveRunQuery.Known(runIdRef.get().takeIf(String::isNotBlank))
            }
        }
    }

    fun queryActiveRuns(): ActiveRunsQuery {
        val responseLatch = CountDownLatch(1)
        val response = AtomicReference<List<AgentRuntimeWire.ActiveRunSnapshot>>()
        val clientMessenger = Messenger(object : Handler(Looper.getMainLooper()) {
            override fun handleMessage(msg: Message) {
                if (msg.what != AgentRuntimeWire.MSG_QUERY_ACTIVE_RUNS_RESPONSE) return
                response.set(AgentRuntimeWire.activeRunsFromBundle(msg.data ?: Bundle()))
                responseLatch.countDown()
            }
        })
        return withRuntimeMessenger<ActiveRunsQuery>(ActiveRunsQuery.Unavailable) { serviceMessenger ->
            serviceMessenger.send(Message.obtain(null, AgentRuntimeWire.MSG_QUERY_ACTIVE_RUNS).apply {
                replyTo = clientMessenger
            })
            if (responseLatch.await(RESPONSE_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                ActiveRunsQuery.Known(response.get().orEmpty())
            } else {
                ActiveRunsQuery.Unavailable
            }
        }
    }

    /** 历史一次性交给 onReplay；未指定时沿用 onEvent。后续新增事件始终交给 onEvent。 */
    fun attachRun(
        runId: String,
        onReplay: ((List<AgentEvent>) -> Unit)? = null,
        onEvent: (AgentEvent) -> Unit,
    ): AttachOutcome {
        if (runId.isBlank()) return AttachOutcome.NotActive
        val terminalLatch = CountDownLatch(1)
        val attachLatch = CountDownLatch(1)
        val attachedRef = AtomicReference<Boolean?>(null)
        val resultRef = AgentResultMailbox()
        val activeOnReplay = AtomicReference(onReplay)
        val activeOnEvent = AtomicReference<((AgentEvent) -> Unit)?>(onEvent)
        val clientMessenger = Messenger(
            AttachHandler(
                onReplay = onReplay?.let { { events -> activeOnReplay.get()?.invoke(events) } },
                onEvent = { event -> activeOnEvent.get()?.invoke(event) },
                onAttachResponse = { attached ->
                    attachedRef.set(attached)
                    attachLatch.countDown()
                    if (!attached) terminalLatch.countDown()
                },
                onResult = { result ->
                    resultRef.set(result)
                    attachLatch.countDown()
                    terminalLatch.countDown()
                },
            )
        )
        val lease = acquireLease()
            ?: return AttachOutcome.Unavailable
        val deathRecipient = IBinder.DeathRecipient {
            attachLatch.countDown()
            terminalLatch.countDown()
        }

        try {
            lease.binder.linkToDeath(deathRecipient, 0)
            val msg = Message.obtain(null, AgentRuntimeWire.MSG_ATTACH_RUN)
            msg.replyTo = clientMessenger
            msg.data = AgentRuntimeWire.ackBundle(runId)
            lease.messenger.send(msg)
            if (!attachLatch.await(RESPONSE_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                return AttachOutcome.Unavailable
            }
            terminalLatch.await()
            resultRef.get()?.let { return AttachOutcome.Completed(AgentRuntimeWire.runResultFromBundle(it)) }
            return if (attachedRef.get() == false) {
                AttachOutcome.NotActive
            } else {
                AttachOutcome.Unavailable
            }
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            return AttachOutcome.Unavailable
        } catch (throwable: Throwable) {
            logger.warn("Agent runtime attach failed: type=${throwable.safeLogType()}")
            return AttachOutcome.Unavailable
        } finally {
            activeOnReplay.set(null)
            activeOnEvent.set(null)
            resultRef.close()
            runCatching { lease.binder.unlinkToDeath(deathRecipient, 0) }
            lease.close()
        }
    }

    private fun <T> withRuntimeMessenger(defaultValue: T, block: (Messenger) -> T): T {
        val lease = acquireLease() ?: return defaultValue
        try {
            return block(lease.messenger)
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            return defaultValue
        } catch (throwable: Throwable) {
            logger.warn("Agent runtime service call failed: type=${throwable.safeLogType()}")
            return defaultValue
        } finally {
            lease.close()
        }
    }

    private class ClientHandler(
        private val onEvent: (AgentEvent) -> Unit,
        private val onResult: (Bundle) -> Unit,
    ) : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            when (msg.what) {
                AgentRuntimeWire.MSG_EVENT -> {
                    AgentRuntimeWire.eventFromBundle(msg.data ?: return)?.let(onEvent)
                }

                AgentRuntimeWire.MSG_RESULT -> {
                    onResult(msg.data ?: return)
                }
            }
        }
    }

    private class DrainHandler(
        private val onResults: (List<AgentRuntimeWire.CompletedRun>) -> Unit
    ) : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            if (msg.what == AgentRuntimeWire.MSG_DRAIN_RESULTS_RESPONSE) {
                onResults(AgentRuntimeWire.completedRunsFromBundle(msg.data ?: return))
            }
        }
    }

    private class ActiveRunHandler(
        private val onResponse: (String) -> Unit,
    ) : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            if (msg.what == AgentRuntimeWire.MSG_QUERY_ACTIVE_RUN_RESPONSE) {
                onResponse(AgentRuntimeWire.runIdFromBundle(msg.data ?: return))
            }
        }
    }

    private class AttachHandler(
        onReplay: ((List<AgentEvent>) -> Unit)?,
        onEvent: (AgentEvent) -> Unit,
        onAttachResponse: (Boolean) -> Unit,
        private val onResult: (Bundle) -> Unit,
    ) : Handler(Looper.getMainLooper()) {
        private val delivery = AgentRuntimeAttachDelivery(
            onReplay = onReplay,
            onEvent = onEvent,
            onAttachResponse = onAttachResponse,
            onResult = {},
        )

        override fun handleMessage(msg: Message) {
            when (msg.what) {
                AgentRuntimeWire.MSG_EVENT ->
                    AgentRuntimeWire.eventFromBundle(msg.data ?: return)?.let(delivery::event)
                AgentRuntimeWire.MSG_RESULT ->
                    if (delivery.beginResult()) onResult(msg.data ?: return)
                AgentRuntimeWire.MSG_ATTACH_RUN_RESPONSE ->
                    delivery.attachResponse(AgentRuntimeWire.attachRunSucceeded(msg.data ?: return))
            }
        }
    }

    private class SteerHandler(
        private val onResponse: (Boolean, Int) -> Unit,
    ) : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            if (msg.what == AgentRuntimeWire.MSG_STEER_RESPONSE) {
                val data = msg.data ?: return
                onResponse(
                    AgentRuntimeWire.steerAcceptedFromBundle(data),
                    AgentRuntimeWire.steerSupplementIndexFromBundle(data),
                )
            }
        }
    }

    private companion object {
        const val RESPONSE_TIMEOUT_SECONDS = 8L
    }
}
