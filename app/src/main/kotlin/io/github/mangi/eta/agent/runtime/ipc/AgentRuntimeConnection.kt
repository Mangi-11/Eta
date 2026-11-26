package io.github.mangi.eta.agent.runtime.ipc

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Messenger
import android.os.SystemClock
import io.github.mangi.eta.core.AgentLogger
import io.github.mangi.eta.core.safeLogType
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 进程内共享的 Runtime Binder 连接。
 *
 * 活跃调用共享同一连接，最后一个调用结束后短暂保活，以覆盖连续对话和结果确认；
 * 空闲超时后主动解绑，避免入口进程长期拉住 Eta。
 */
internal object AgentRuntimeConnection {
    class Lease internal constructor(
        val messenger: Messenger,
        private val releaseAction: () -> Unit,
    ) : AutoCloseable {
        val binder: IBinder get() = messenger.binder

        private var released = false

        override fun close() {
            synchronized(this) {
                if (released) return
                released = true
            }
            releaseAction()
        }
    }

    private val lock = Any()
    private var binding: Binding? = null

    private class PendingConnection {
        val latch = CountDownLatch(1)
        var waiters = 0
    }

    // Each bindService call owns its callbacks and cleanup, including late callbacks after a timeout.
    private class Binding(
        val context: Context,
        val handler: Handler,
        val logger: AgentLogger,
    ) : ServiceConnection {
        var pending = PendingConnection()
        var messenger: Messenger? = null
        var bound = false
        var activeLeases = 0
        var startedAt = SystemClock.elapsedRealtime()
        val bindTask = Runnable { bind(this) }
        val idleUnbind = Runnable {
            synchronized(lock) {
                if (binding === this && activeLeases == 0) retireLocked(this)
            }
        }

        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            synchronized(lock) {
                if (binding !== this) return
                if (service == null) return retireLocked(this)
                messenger = Messenger(service)
                pending.latch.countDown()
                logger.debug { "Agent runtime service connected: elapsed_ms=${SystemClock.elapsedRealtime() - startedAt}" }
                scheduleIdleUnbindLocked(this)
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            synchronized(lock) {
                if (binding !== this || messenger == null) return
                // Android reconnects the registered binding, so new callers wait on a fresh latch.
                messenger = null
                pending = PendingConnection()
                startedAt = SystemClock.elapsedRealtime()
            }
        }

        override fun onBindingDied(name: ComponentName?) = onNullBinding(name)

        override fun onNullBinding(name: ComponentName?) {
            synchronized(lock) {
                if (binding === this) retireLocked(this)
            }
        }
    }

    fun acquire(
        context: Context,
        callLogger: AgentLogger,
        bindTimeoutMillis: Long = BIND_TIMEOUT_MS,
    ): Lease? {
        val mainLooper = Looper.getMainLooper()
        check(Looper.myLooper() != mainLooper) {
            "Agent Runtime 同步客户端不能在主线程调用"
        }
        if (Thread.currentThread().isInterrupted) return null

        val appContext = context.applicationContext ?: context
        val attempt: Binding
        val pending: PendingConnection
        synchronized(lock) {
            binding?.let {
                if (it.context !== appContext || it.handler.looper !== mainLooper) retireLocked(it)
            }
            attempt = binding ?: Binding(appContext, Handler(mainLooper), callLogger).also {
                binding = it
                if (!it.handler.post(it.bindTask)) {
                    retireLocked(it)
                    return null
                }
            }
            attempt.handler.removeCallbacks(attempt.idleUnbind)
            leaseLocked(attempt)?.let { return it }

            pending = attempt.pending
            pending.waiters += 1
        }

        return try {
            val signaled = pending.latch.await(bindTimeoutMillis, TimeUnit.MILLISECONDS)
            synchronized(lock) {
                if (binding !== attempt || Thread.currentThread().isInterrupted) return@synchronized null
                if (signaled) leaseLocked(attempt) else {
                    if (attempt.pending === pending && attempt.messenger == null) retireLocked(attempt)
                    null
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        } finally {
            synchronized(lock) {
                pending.waiters -= 1
                // Cancellation only retires the wait when no other caller is still using it.
                if (pending.waiters == 0 && binding === attempt && attempt.pending === pending) {
                    if (attempt.messenger == null) retireLocked(attempt)
                    else scheduleIdleUnbindLocked(attempt)
                }
            }
        }
    }

    private fun bind(attempt: Binding) {
        synchronized(lock) {
            if (binding !== attempt) return
        }
        val succeeded = runCatching {
            attempt.context.bindService(
                AgentRuntimeWire.serviceIntent(),
                attempt,
                Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT or Context.BIND_INCLUDE_CAPABILITIES,
            )
        }.onFailure { throwable ->
            attempt.logger.warn("Agent runtime service bind failed: type=${throwable.safeLogType()}")
        }.getOrDefault(false)

        val needsUnbind = synchronized(lock) {
            when {
                // The bind call can outlive a timeout or invoke a null callback synchronously.
                binding !== attempt -> true
                !succeeded -> {
                    retireLocked(attempt)
                    true
                }
                else -> {
                    attempt.bound = true
                    scheduleIdleUnbindLocked(attempt)
                    false
                }
            }
        }
        if (needsUnbind) unbind(attempt)
    }

    private fun leaseLocked(attempt: Binding): Lease? = attempt.messenger?.let { connected ->
        attempt.handler.removeCallbacks(attempt.idleUnbind)
        attempt.activeLeases += 1
        Lease(connected) {
            synchronized(lock) {
                attempt.activeLeases -= 1
                if (binding === attempt) scheduleIdleUnbindLocked(attempt)
            }
        }
    }

    private fun scheduleIdleUnbindLocked(attempt: Binding) {
        if (!attempt.bound || attempt.activeLeases != 0) return
        attempt.handler.removeCallbacks(attempt.idleUnbind)
        attempt.handler.postDelayed(attempt.idleUnbind, IDLE_UNBIND_DELAY_MS)
    }

    private fun retireLocked(attempt: Binding) {
        binding = null
        attempt.handler.removeCallbacks(attempt.bindTask)
        attempt.handler.removeCallbacks(attempt.idleUnbind)
        attempt.messenger = null
        attempt.pending.latch.countDown()
        if (attempt.bound) {
            attempt.bound = false
            // Cleanup is tied to the retired ServiceConnection, even if another bind starts first.
            Handler(Looper.getMainLooper()).post { unbind(attempt) }
        }
    }

    private fun unbind(attempt: Binding) {
        runCatching { attempt.context.unbindService(attempt) }
    }

    private const val BIND_TIMEOUT_MS = 8_000L
    private const val IDLE_UNBIND_DELAY_MS = 30_000L
}
