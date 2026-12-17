package io.github.mangi.eta.agent.runtime.ipc

import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.core.AgentLogger
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class AgentRuntimeClientDetachTest {
    private val noOpLogger = object : AgentLogger {
        override fun debug(message: () -> String) = Unit
        override fun info(message: String) = Unit
        override fun warn(message: String) = Unit
        override fun error(message: String, throwable: Throwable?) = Unit
    }

    @Test
    fun interruptingRunWaitDetachesWithoutCancellingRuntimeRun() {
        val serviceThread = HandlerThread("fake-runtime-run").apply { start() }
        try {
            val receivedWhats = CopyOnWriteArrayList<Int>()
            val startedLatch = CountDownLatch(1)
            val replyToRef = AtomicReference<Messenger?>()
            val serviceMessenger = Messenger(object : Handler(serviceThread.looper) {
                override fun handleMessage(msg: Message) {
                    receivedWhats += msg.what
                    if (msg.what == AgentRuntimeWire.MSG_START_RUN) {
                        replyToRef.set(msg.replyTo)
                        startedLatch.countDown()
                    }
                }
            })
            val leaseClosed = AtomicBoolean(false)
            val client = AgentRuntimeClient(
                context = RuntimeEnvironment.getApplication(),
                logger = noOpLogger,
                acquireLease = {
                    AgentRuntimeConnection.Lease(serviceMessenger) { leaseClosed.set(true) }
                },
            )
            val observedEvents = CopyOnWriteArrayList<AgentEvent>()
            val outcomeRef = AtomicReference<AgentRuntimeClient.RunOutcome?>()
            val interruptedFlagAfterReturn = AtomicBoolean(false)
            val worker = Thread {
                outcomeRef.set(
                    client.run(sampleRequest("run-detach-1")) { event ->
                        observedEvents += event
                    },
                )
                interruptedFlagAfterReturn.set(Thread.currentThread().isInterrupted)
            }.apply { start() }

            assertTrue(startedLatch.await(3, TimeUnit.SECONDS))
            worker.interrupt()
            worker.join(3_000)
            assertFalse(worker.isAlive)
            assertTrue(leaseClosed.get())
            assertTrue(interruptedFlagAfterReturn.get())
            assertEquals(AgentRuntimeClient.RunOutcome.Detached, outcomeRef.get())

            // 等待服务端 Looper 排空，确保没有补发 MSG_CANCEL。
            val drainLatch = CountDownLatch(1)
            Handler(serviceThread.looper).post { drainLatch.countDown() }
            assertTrue(drainLatch.await(3, TimeUnit.SECONDS))
            assertEquals(listOf(AgentRuntimeWire.MSG_START_RUN), receivedWhats.toList())

            // 脱离后晚到的事件不得再投递给已脱离的观察者回调。
            replyToRef.get()!!.send(
                Message.obtain(null, AgentRuntimeWire.MSG_EVENT).apply {
                    data = AgentRuntimeWire.eventToBundle(AgentEvent.RoundStarted(round = 1, messageCount = 1))
                },
            )
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(observedEvents.isEmpty())
        } finally {
            serviceThread.quitSafely()
        }
    }

    @Test
    fun localSendDuplicatesImageDescriptorSoReceiverCanReadAfterClientDetaches() {
        val serviceThread = HandlerThread("fake-runtime-image-dup").apply { start() }
        val app = RuntimeEnvironment.getApplication()
        val imageFile = File(app.cacheDir, "detach-test-image.bin")
        val payloadBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3, 4, 5, 6)
        imageFile.writeBytes(payloadBytes)
        try {
            val startedLatch = CountDownLatch(1)
            val receivedBundleRef = AtomicReference<Bundle?>()
            val serviceMessenger = Messenger(object : Handler(serviceThread.looper) {
                override fun handleMessage(msg: Message) {
                    if (msg.what == AgentRuntimeWire.MSG_START_RUN) {
                        receivedBundleRef.set(msg.data)
                        startedLatch.countDown()
                    }
                }
            })
            val client = AgentRuntimeClient(
                context = app,
                logger = noOpLogger,
                acquireLease = { AgentRuntimeConnection.Lease(serviceMessenger) {} },
            )
            val request = sampleRequest("run-detach-image").copy(
                images = listOf(
                    AgentModelClient.ModelImage(
                        reference = imageFile.absolutePath,
                        mimeType = "image/png",
                        bytes = payloadBytes.size,
                        source = "user_attach",
                    ),
                ),
            )
            val outcomeRef = AtomicReference<AgentRuntimeClient.RunOutcome?>()
            val worker = Thread {
                outcomeRef.set(client.run(request) {})
            }.apply { start() }

            assertTrue(startedLatch.await(3, TimeUnit.SECONDS))
            worker.interrupt()
            worker.join(3_000)
            assertFalse(worker.isAlive)
            assertEquals(AgentRuntimeClient.RunOutcome.Detached, outcomeRef.get())

            // 客户端已经返回并释放 PreparedImages，接收端独立 dup 出的 fd 仍可读出完整字节。
            val receivedBundle = receivedBundleRef.get()
            assertNotNull(receivedBundle)
            AgentRuntimeWire.incomingRunRequestFromBundle(receivedBundle!!).use { incoming ->
                assertEquals(1, incoming.images.size)
                val descriptor = incoming.images.single().fileDescriptor
                assertNotNull(descriptor)
                val actualBytes = ParcelFileDescriptor.AutoCloseInputStream(descriptor!!).use { it.readBytes() }
                assertArrayEquals(payloadBytes, actualBytes)
            }
        } finally {
            imageFile.delete()
            serviceThread.quitSafely()
        }
    }

    @Test
    fun interruptingAttachRunDetachesWithoutCancellingAndDropsLateEvents() {
        val serviceThread = HandlerThread("fake-runtime-attach").apply { start() }
        try {
            val receivedWhats = CopyOnWriteArrayList<Int>()
            val attachedLatch = CountDownLatch(1)
            val replyToRef = AtomicReference<Messenger?>()
            val serviceMessenger = Messenger(object : Handler(serviceThread.looper) {
                override fun handleMessage(msg: Message) {
                    receivedWhats += msg.what
                    if (msg.what == AgentRuntimeWire.MSG_ATTACH_RUN) {
                        val replyTo = msg.replyTo
                        replyToRef.set(replyTo)
                        replyTo?.send(
                            Message.obtain(null, AgentRuntimeWire.MSG_ATTACH_RUN_RESPONSE).apply {
                                data = AgentRuntimeWire.attachRunResponseBundle("run-attach-1", true)
                            },
                        )
                        attachedLatch.countDown()
                    }
                }
            })
            val leaseClosed = AtomicBoolean(false)
            val client = AgentRuntimeClient(
                context = RuntimeEnvironment.getApplication(),
                logger = noOpLogger,
                acquireLease = {
                    AgentRuntimeConnection.Lease(serviceMessenger) { leaseClosed.set(true) }
                },
            )
            val observedEvents = CopyOnWriteArrayList<AgentEvent>()
            val outcomeRef = AtomicReference<AgentRuntimeClient.AttachOutcome?>()
            val worker = Thread {
                outcomeRef.set(
                    client.attachRun(
                        runId = "run-attach-1",
                        onReplay = {},
                        onEvent = { event -> observedEvents += event },
                    ),
                )
            }.apply { start() }

            assertTrue(attachedLatch.await(3, TimeUnit.SECONDS))
            shadowOf(Looper.getMainLooper()).idle()
            worker.interrupt()
            worker.join(3_000)
            assertFalse(worker.isAlive)
            assertTrue(leaseClosed.get())
            assertEquals(AgentRuntimeClient.AttachOutcome.Unavailable, outcomeRef.get())
            assertEquals(listOf(AgentRuntimeWire.MSG_ATTACH_RUN), receivedWhats.toList())

            replyToRef.get()!!.send(
                Message.obtain(null, AgentRuntimeWire.MSG_EVENT).apply {
                    data = AgentRuntimeWire.eventToBundle(AgentEvent.RoundStarted(round = 2, messageCount = 2))
                },
            )
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(observedEvents.isEmpty())
        } finally {
            serviceThread.quitSafely()
        }
    }

    @Test
    fun explicitCancelRunStillSendsCancelMessage() {
        val serviceThread = HandlerThread("fake-runtime-cancel").apply { start() }
        try {
            val cancelLatch = CountDownLatch(1)
            val cancelledRunId = AtomicReference("")
            val serviceMessenger = Messenger(object : Handler(serviceThread.looper) {
                override fun handleMessage(msg: Message) {
                    if (msg.what == AgentRuntimeWire.MSG_CANCEL) {
                        cancelledRunId.set(AgentRuntimeWire.runIdFromBundle(msg.data))
                        cancelLatch.countDown()
                    }
                }
            })
            val client = AgentRuntimeClient(
                context = RuntimeEnvironment.getApplication(),
                logger = noOpLogger,
                acquireLease = { AgentRuntimeConnection.Lease(serviceMessenger) {} },
            )

            client.cancelRun("run-explicit-cancel")

            assertTrue(cancelLatch.await(3, TimeUnit.SECONDS))
            assertEquals("run-explicit-cancel", cancelledRunId.get())
        } finally {
            serviceThread.quitSafely()
        }
    }

    private fun sampleRequest(runId: String) = AgentRuntimeWire.RunRequest(
        runId = runId,
        prompt = "继续执行",
        config = AgentModelClient.ModelConfig(
            baseUrl = "https://example.invalid/v1",
            apiKey = "test-key",
            model = "test-model",
            systemPrompt = "",
        ),
        images = emptyList(),
        history = emptyList(),
    )
}
