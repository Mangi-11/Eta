package io.github.mangi.eta.agent.magpie

import io.github.mangi.eta.agent.runtime.AgentRunCancelledException
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.core.AgentLogger
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MagpieStartCoordinatorTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val noopLogger = object : AgentLogger {
        override fun debug(message: () -> String) = Unit
        override fun info(message: String) = Unit
        override fun warn(message: String) = Unit
        override fun error(message: String, throwable: Throwable?) = Unit
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun coalescesConcurrentStartsIntoSingleExecution() {
        val coordinator = MagpieStartCoordinator(scope = scope, logger = noopLogger)
        val started = CountDownLatch(1)
        val release = CompletableDeferred<MagpieActionResult>()
        val invocations = AtomicInteger()
        val firstResult = CompletableFuture<MagpieActionResult>()
        val secondResult = CompletableFuture<MagpieActionResult>()

        val firstThread = Thread {
            firstResult.complete(
                coordinator.awaitStart(AgentRunController()) {
                    invocations.incrementAndGet()
                    started.countDown()
                    release.await()
                },
            )
        }.apply { start() }
        assertTrue(started.await(5, TimeUnit.SECONDS))

        val secondThread = Thread {
            secondResult.complete(
                coordinator.awaitStart(AgentRunController()) {
                    invocations.incrementAndGet()
                    MagpieActionResult.Failed("SHOULD_NOT_RUN_SECOND_START")
                },
            )
        }.apply { start() }
        awaitThreadWaiting(secondThread)

        release.complete(MagpieActionResult.Success)
        assertEquals(MagpieActionResult.Success, firstResult.get(5, TimeUnit.SECONDS))
        assertEquals(MagpieActionResult.Success, secondResult.get(5, TimeUnit.SECONDS))
        firstThread.join(5_000)
        secondThread.join(5_000)
        assertEquals(1, invocations.get())
    }

    @Test
    fun cancellingOneWaiterUnblocksImmediatelyWithoutAbortingPeer() {
        val coordinator = MagpieStartCoordinator(scope = scope, logger = noopLogger)
        val started = CountDownLatch(1)
        val release = CompletableDeferred<MagpieActionResult>()
        val firstController = AgentRunController()
        val secondController = AgentRunController()
        val firstFailure = CompletableFuture<Throwable?>()
        val secondResult = CompletableFuture<MagpieActionResult>()

        val firstThread = Thread {
            firstFailure.complete(
                runCatching {
                    coordinator.awaitStart(firstController) {
                        started.countDown()
                        release.await()
                    }
                }.exceptionOrNull(),
            )
        }.apply { start() }
        assertTrue(started.await(5, TimeUnit.SECONDS))

        val secondThread = Thread {
            secondResult.complete(
                coordinator.awaitStart(secondController) {
                    error("并发调用应复用进行中的启动")
                },
            )
        }.apply { start() }
        awaitThreadWaiting(secondThread)

        firstController.cancel()
        assertTrue(firstFailure.get(5, TimeUnit.SECONDS) is AgentRunCancelledException)

        release.complete(MagpieActionResult.Success)
        assertEquals(MagpieActionResult.Success, secondResult.get(5, TimeUnit.SECONDS))
        firstThread.join(5_000)
        secondThread.join(5_000)
    }

    @Test
    fun subsequentRequestAfterFinishedStartRunsFreshAttempt() {
        val coordinator = MagpieStartCoordinator(scope = scope, logger = noopLogger)
        val invocations = AtomicInteger()

        val first = coordinator.awaitStart(AgentRunController()) {
            invocations.incrementAndGet()
            MagpieActionResult.Failed("NOT_INSTALLED")
        }
        val second = coordinator.awaitStart(AgentRunController()) {
            invocations.incrementAndGet()
            MagpieActionResult.Success
        }

        assertEquals(MagpieActionResult.Failed("NOT_INSTALLED"), first)
        assertEquals(MagpieActionResult.Success, second)
        assertEquals(2, invocations.get())
    }

    @Test
    fun starterExceptionReturnsStartFailedWithoutPoisoningNextCall() {
        val coordinator = MagpieStartCoordinator(scope = scope, logger = noopLogger)

        val first = coordinator.awaitStart(AgentRunController()) {
            throw IllegalStateException("fixture-start-error")
        }
        val second = coordinator.awaitStart(AgentRunController()) {
            MagpieActionResult.Success
        }

        assertEquals(MagpieActionResult.Failed("START_FAILED"), first)
        assertEquals(MagpieActionResult.Success, second)
    }

    private fun awaitThreadWaiting(thread: Thread) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (thread.state != Thread.State.WAITING && System.nanoTime() < deadline) {
            Thread.sleep(5)
        }
        assertEquals(Thread.State.WAITING, thread.state)
    }
}
