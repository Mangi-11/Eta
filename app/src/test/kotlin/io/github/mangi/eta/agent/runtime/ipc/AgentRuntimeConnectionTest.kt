package io.github.mangi.eta.agent.runtime.ipc

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.Looper
import android.os.Messenger
import io.github.mangi.eta.core.AndroidAgentLogger
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class AgentRuntimeConnectionTest {
    private val context = BindingContext(RuntimeEnvironment.getApplication())
    private val workers = mutableListOf<Thread>()

    @After
    fun tearDown() {
        workers.forEach(Thread::interrupt)
        workers.forEach { it.join(1_000) }
        context.connections.forEach { it.onBindingDied(null) }
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun timedOutBindingIsUnboundAndLateCallbacksCannotAffectTheNextAttempt() {
        val (_, timedOut) = startWorker {
            AgentRuntimeConnection.acquire(context, AndroidAgentLogger, bindTimeoutMillis = 1_000)
        }
        waitUntil { context.connections.size == 1 }
        val old = context.connections.single()
        assertNull(timedOut.get(5, TimeUnit.SECONDS))

        val newBinder = Messenger(Handler(Looper.getMainLooper())).binder
        context.onBind = { connection ->
            old.onServiceConnected(null, Messenger(Handler(Looper.getMainLooper())).binder)
            old.onBindingDied(null)
            connection.onServiceConnected(null, newBinder)
        }
        val (_, retried) = startWorker { AgentRuntimeConnection.acquire(context, AndroidAgentLogger) }
        waitUntil { retried.isDone }

        checkNotNull(retried.get()).use { lease -> assertSame(newBinder, lease.binder) }
        assertEquals(2, context.connections.size)
        assertEquals(listOf(old), context.unbound)
    }

    @Test
    fun interruptedWaitRetiresAQueuedBindAndRestoresTheInterruptFlag() {
        val (worker, interrupted) = startWorker {
            val lease = AgentRuntimeConnection.acquire(context, AndroidAgentLogger)
            lease to Thread.currentThread().isInterrupted
        }
        waitUntil(pumpMain = false) { worker.state == Thread.State.TIMED_WAITING }
        worker.interrupt()

        val (lease, interruptFlag) = interrupted.get(5, TimeUnit.SECONDS)
        assertNull(lease)
        assertTrue(interruptFlag)
        assertTrue(context.connections.isEmpty())

        val binder = Messenger(Handler(Looper.getMainLooper())).binder
        context.onBind = { it.onServiceConnected(null, binder) }
        val (_, retried) = startWorker { AgentRuntimeConnection.acquire(context, AndroidAgentLogger) }
        waitUntil { retried.isDone }

        checkNotNull(retried.get()).use { assertSame(binder, it.binder) }
        assertEquals(1, context.connections.size)
    }

    @Test
    fun synchronousNullCallbackUnbindsAndReleasesWaiters() {
        context.onBind = { it.onServiceConnected(null, null) }
        val (_, result) = startWorker { AgentRuntimeConnection.acquire(context, AndroidAgentLogger) }
        waitUntil { result.isDone }

        assertNull(result.get())
        assertEquals(1, context.connections.size)
        assertEquals(context.connections, context.unbound)
    }

    @Test
    fun interruptingOneWaiterKeepsTheBindingForTheOtherCaller() {
        val (firstWorker, first) = startWorker { AgentRuntimeConnection.acquire(context, AndroidAgentLogger) }
        val (secondWorker, second) = startWorker { AgentRuntimeConnection.acquire(context, AndroidAgentLogger) }
        waitUntil {
            context.connections.size == 1 &&
                firstWorker.state == Thread.State.TIMED_WAITING && secondWorker.state == Thread.State.TIMED_WAITING
        }

        firstWorker.interrupt()
        assertNull(first.get(5, TimeUnit.SECONDS))
        val binder = Messenger(Handler(Looper.getMainLooper())).binder
        context.connections.single().onServiceConnected(null, binder)
        waitUntil { second.isDone }

        checkNotNull(second.get()).use { assertSame(binder, it.binder) }
        assertTrue(context.unbound.isEmpty())
    }

    private fun <T> startWorker(block: () -> T): Pair<Thread, FutureTask<T>> {
        val task = FutureTask<T> { block() }
        val worker = Thread(task).apply { isDaemon = true }
        workers += worker
        worker.start()
        return worker to task
    }

    private fun waitUntil(pumpMain: Boolean = true, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!condition() && System.nanoTime() < deadline) {
            if (pumpMain) shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(1)
        }
        assertTrue("Runtime binding did not reach the expected state", condition())
    }

    private class BindingContext(base: Context) : ContextWrapper(base) {
        val connections = mutableListOf<ServiceConnection>()
        val unbound = mutableListOf<ServiceConnection>()
        var onBind: (ServiceConnection) -> Unit = {}

        override fun getApplicationContext(): Context = this

        override fun bindService(service: Intent, conn: ServiceConnection, flags: Int): Boolean {
            connections += conn
            onBind(conn)
            return true
        }

        override fun unbindService(conn: ServiceConnection) {
            unbound += conn
        }
    }
}
