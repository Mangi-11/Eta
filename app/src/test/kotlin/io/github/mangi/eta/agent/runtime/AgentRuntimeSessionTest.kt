package io.github.mangi.eta.agent.runtime

import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeWire

class AgentRuntimeSessionTest {
    @Test fun backgroundSteeringPreservesTurnMetricsWhileHumanSteeringResetsThem() {
        for (source in listOf(AgentRuntimeWire.SUPPLEMENT_SOURCE_USER, AgentRuntimeWire.SUPPLEMENT_SOURCE_BACKGROUND_JOB)) {
            for (afterTool in listOf(false, true)) {
                val controller = AgentRunController()
                val events = mutableListOf<AgentEvent>()
                var round = 0
                val provider = object : io.github.mangi.eta.agent.model.provider.AgentProviderClient {
                    override val id = "steering-fixture"
                    override val capabilities = io.github.mangi.eta.agent.model.provider.ProviderCapabilities(
                        io.github.mangi.eta.agent.model.provider.EndpointKind.CHAT_COMPLETIONS, true, true, false, false, false, false)
                    override fun complete(request: io.github.mangi.eta.agent.model.provider.ProviderRequest,
                        runController: AgentRunController,
                        onEvent: (io.github.mangi.eta.agent.model.provider.ProviderEvent) -> Unit,
                    ): io.github.mangi.eta.agent.model.provider.ProviderResponse {
                        round++
                        if (round == 1 && !afterTool) controller.steer("完成通报", source)
                        val response = org.json.JSONObject().put("role", "assistant").put("content", "第 $round 轮结果")
                            .put("finish_reason", if (round == 1 && afterTool) "tool_calls" else "stop")
                        if (round == 1 && afterTool) response.put("tool_calls", org.json.JSONArray().put(
                            org.json.JSONObject().put("id", "call").put("type", "function").put("function",
                                org.json.JSONObject().put("name", "get_current_context").put("arguments", "{}"))))
                        return io.github.mangi.eta.agent.model.provider.ProviderResponse(response)
                    }
                }
                val result = io.github.mangi.eta.agent.model.provider.AgentModelClient.complete(
                    config = io.github.mangi.eta.agent.model.provider.AgentModelClient.ModelConfig(
                        baseUrl = "https://example.invalid", apiKey = "fixture", model = "fixture", systemPrompt = "",
                        browserTools = false, autoCompactionEnabled = false),
                    prompt = "原任务", operationId = "run", runController = controller, provider = provider,
                    toolExecutor = io.github.mangi.eta.agent.model.provider.AgentModelClient.ToolExecutor {
                        controller.steer("完成通报", source)
                        io.github.mangi.eta.agent.model.provider.AgentModelClient.ToolResult("{}")
                    }, onEvent = events::add,
                )
                val supplement = result.transcript.single {
                    it.role == "user" || it.role == io.github.mangi.eta.agent.model.AgentConversationCodec.JOB_NOTICE_ROLE
                }
                val background = source == AgentRuntimeWire.SUPPLEMENT_SOURCE_BACKGROUND_JOB
                val prefix = if (background) io.github.mangi.eta.agent.model.AgentLoop.JOB_STEERING_PREFIX
                    else io.github.mangi.eta.agent.model.AgentLoop.USER_STEERING_PREFIX
                assertTrue(supplement.content.startsWith(prefix))
                assertEquals("user-run-supplement-1", supplement.messageId)
                assertEquals(if (background) "job_notice" else "user", supplement.role)
                assertEquals(if (background) 1 else 2, result.contextSnapshot?.consumedUserTurns)
                assertEquals(1, result.contextSnapshot?.consumedSupplementCount)
                assertEquals(listOf(1, if (background) 2 else 1),
                    events.filterIsInstance<AgentEvent.UsageReceived>().map { it.usage.stepCount })
            }
        }
    }

    @Test fun supplementsKeepSourceInEventsRecordsAndQueue() {
        val events = mutableListOf<AgentEvent>()
        val session = AgentRuntimeSession("run", eventSink = events::add)
        val user = session.supplement("用户追加")!!
        val job = session.supplement("命令完成", AgentRuntimeWire.SUPPLEMENT_SOURCE_BACKGROUND_JOB, "job-1")!!
        assertEquals(AgentRuntimeWire.SUPPLEMENT_SOURCE_USER, user.source)
        assertEquals(AgentRuntimeWire.SUPPLEMENT_SOURCE_BACKGROUND_JOB, job.source)
        assertEquals(listOf(user, job), events)
        assertEquals(listOf(user.source, job.source), session.supplements.map { it.source })
        assertEquals("job-1", session.supplements.last().jobId)
        assertEquals("用户追加", session.controller.pollSteeringMessage()!!.text)
        assertEquals(job.source, session.controller.pollSteeringOrSeal()!!.source)
        assertEquals(null, session.controller.pollSteeringOrSeal())
        assertEquals(null, session.supplement("封口后通知", job.source))
    }

    @Test
    fun searchSuggestionsSurviveActiveReplayButStopAtCancellationAndBudget() {
        val delivered = mutableListOf<AgentEvent>()
        val session = AgentRuntimeSession("search", eventSink = delivered::add)
        val event = AgentEvent.SearchSuggestions(1, 0, "<div>搜索建议</div>")
        assertTrue(session.emit(event))
        assertFalse(session.emit(event))
        repeat(SearchSuggestionsPayload.MAX_FRAGMENTS - 1) { index ->
            assertTrue(session.emit(event.copy(index = index + 1)))
        }
        assertFalse(session.emit(event.copy(index = 20)))
        assertFalse(session.emit(event.copy(html = "x".repeat(SearchSuggestionsPayload.MAX_HTML_BYTES + 1))))
        val replay = mutableListOf<AgentEvent>()
        assertTrue(session.attach(replay::add, {}))
        assertEquals(delivered, replay)
        assertTrue(session.cancel("已停止"))
        assertFalse(session.emit(event.copy(round = 2)))
        assertFalse(session.attach({ error("取消后不能回放 HTML") }, {}))
    }

    @Test
    fun compactionDoesNotAcceptPendingTaskInstructions() {
        val session = AgentRuntimeSession("compact", operation = AgentRuntimeWire.OP_COMPACT)
        assertFalse(session.steer("继续执行设备操作"))
        assertEquals(null, session.steer("继续执行设备操作") { error("不应登记补充事件") })
        assertFalse(session.controller.hasPendingSteering)
    }

    @Test
    fun cancellationDeliversCommittedContextAndRejectsLaterUpdates() {
        val delivered = mutableListOf<AgentRuntimeWire.RunResult>()
        val session = AgentRuntimeSession("run", resultSink = delivered::add)
        val snapshot = io.github.mangi.eta.agent.model.AgentContextSnapshot(operationId = "run", messages = emptyList())
        session.updateContext(snapshot)
        assertTrue(session.cancel("已停止"))
        session.updateContext(snapshot.copy(coveredUserTurns = 2))
        assertEquals(snapshot, delivered.single().contextSnapshot)
        assertEquals(snapshot, session.contextSnapshot)
        assertFalse(session.complete(AgentRuntimeWire.RunResult("run", true, "不应送达")))
    }

    @Test
    fun replayBoundaryPrecedesConcurrentLiveEventsAndTerminalResult() {
        val deliveries = Collections.synchronizedList(mutableListOf<String>())
        val replayBoundaryReached = CountDownLatch(1)
        val releaseReplayBoundary = CountDownLatch(1)
        val producerStarted = CountDownLatch(1)
        val session = AgentRuntimeSession(runId = "run-boundary")
        session.emit(AgentEvent.RoundStarted(round = 1, messageCount = 1))
        val attached = AtomicBoolean(false)
        val attachThread = Thread {
            attached.set(
                session.attach(
                    eventSink = { event -> deliveries += "round-${(event as AgentEvent.RoundStarted).round}" },
                    resultSink = { deliveries += "result" },
                    onReplayComplete = {
                        replayBoundaryReached.countDown()
                        assertTrue(releaseReplayBoundary.await(2, TimeUnit.SECONDS))
                        deliveries += "replay-complete"
                    },
                )
            )
        }.apply { isDaemon = true }
        val producerThread = Thread {
            producerStarted.countDown()
            session.emit(AgentEvent.RoundStarted(round = 2, messageCount = 2))
            session.complete(
                AgentRuntimeWire.RunResult(runId = "run-boundary", ok = true, content = "完成")
            )
        }.apply { isDaemon = true }

        attachThread.start()
        try {
            assertTrue(replayBoundaryReached.await(1, TimeUnit.SECONDS))
            producerThread.start()
            assertTrue(producerStarted.await(1, TimeUnit.SECONDS))
            assertEquals(listOf("round-1"), deliveries.toList())
        } finally {
            releaseReplayBoundary.countDown()
            attachThread.join(2_000)
            producerThread.join(2_000)
        }

        assertTrue(attached.get())
        assertEquals(listOf("round-1", "replay-complete", "round-2", "result"), deliveries)
    }

    @Test
    fun emptyReplayStillAcknowledgesBeforeLaterEvents() {
        val deliveries = mutableListOf<String>()
        val session = AgentRuntimeSession(runId = "run-empty")

        assertTrue(
            session.attach(
                eventSink = { deliveries += "event" },
                resultSink = { deliveries += "result" },
                onReplayComplete = { deliveries += "replay-complete" },
            )
        )
        session.emit(AgentEvent.RoundStarted(round = 1, messageCount = 1))

        assertEquals(listOf("replay-complete", "event"), deliveries)
    }

    @Test
    fun terminalSessionRejectsAttachWithoutAcknowledgingReplay() {
        val deliveries = mutableListOf<String>()
        val session = AgentRuntimeSession(runId = "run-terminal")
        session.complete(
            AgentRuntimeWire.RunResult(runId = "run-terminal", ok = true, content = "完成")
        )

        assertFalse(
            session.attach(
                eventSink = { deliveries += "event" },
                resultSink = { deliveries += "result" },
                onReplayComplete = { deliveries += "replay-complete" },
            )
        )
        assertTrue(deliveries.isEmpty())
    }

    @Test
    fun replacementSubscriberReceivesSafeReplayThenLiveEventsAndResult() {
        val firstEvents = mutableListOf<AgentEvent>()
        val firstResults = mutableListOf<AgentRuntimeWire.RunResult>()
        val replacementEvents = mutableListOf<AgentEvent>()
        val replacementResults = mutableListOf<AgentRuntimeWire.RunResult>()
        val session = AgentRuntimeSession(
            runId = "run-attach",
            eventSink = firstEvents::add,
            resultSink = firstResults::add,
        )
        val visibleDelta = AgentEvent.AssistantBlockDelta(
            round = 1,
            kind = AgentEvent.AssistantBlockKind.TEXT,
            index = 0,
            deltaChars = 2,
            delta = "你好",
        )
        val privateToolDelta = AgentEvent.AssistantBlockDelta(
            round = 1,
            kind = AgentEvent.AssistantBlockKind.TOOL_CALL,
            index = 1,
            deltaChars = 16,
            delta = "{\"token\":\"secret\"}",
        )
        session.emit(visibleDelta)
        session.emit(privateToolDelta)

        assertTrue(session.attach(replacementEvents::add, replacementResults::add))
        assertEquals(listOf(visibleDelta), replacementEvents)

        val liveEvent = AgentEvent.ToolFinished(
            round = 1,
            toolCallId = "call-1",
            name = "run_command",
            resultSummary = "完成",
            imageCount = 0,
            imageBytes = 0,
            success = true,
        )
        session.emit(liveEvent)
        val result = AgentRuntimeWire.RunResult(
            runId = "run-attach",
            ok = true,
            content = "完成",
        )
        session.complete(result)

        assertEquals(listOf(visibleDelta, privateToolDelta, liveEvent), firstEvents)
        assertEquals(listOf(visibleDelta, liveEvent), replacementEvents)
        assertEquals(listOf(result), firstResults)
        assertEquals(listOf(result), replacementResults)
        assertFalse(session.attach({}, {}))
    }

    @Test
    fun concurrentCompletionAndCancellationPublishExactlyOneTerminalResult() {
        repeat(100) { iteration ->
            val results = Collections.synchronizedList(mutableListOf<AgentRuntimeWire.RunResult>())
            val session = AgentRuntimeSession(
                runId = "run-$iteration",
                resultSink = results::add,
            )
            val start = CountDownLatch(1)
            val finished = CountDownLatch(2)
            val completed = AtomicBoolean(false)
            val cancelled = AtomicBoolean(false)
            val completeThread = Thread {
                start.await()
                completed.set(
                    session.complete(
                        AgentRuntimeWire.RunResult(
                            runId = "run-$iteration",
                            ok = true,
                            content = "done",
                        )
                    )
                )
                finished.countDown()
            }.apply { isDaemon = true }
            val cancelThread = Thread {
                start.await()
                cancelled.set(session.cancel("stopped"))
                finished.countDown()
            }.apply { isDaemon = true }

            completeThread.start()
            cancelThread.start()
            start.countDown()
            assertTrue(finished.await(2, TimeUnit.SECONDS))
            completeThread.join(2_000)
            cancelThread.join(2_000)

            assertTrue(completed.get() xor cancelled.get())
            assertEquals(1, results.size)
            assertTrue(session.isTerminal)
            if (!results.single().ok) assertTrue(session.controller.isCancelled)
        }
    }

    @Test
    fun terminalResultIsDeliveredExactlyOnceAndStopsLaterEvents() {
        val events = mutableListOf<AgentEvent>()
        val results = mutableListOf<AgentRuntimeWire.RunResult>()
        val session = AgentRuntimeSession(
            runId = "run-1",
            eventSink = events::add,
            resultSink = results::add,
        )

        assertTrue(session.emit(AgentEvent.RoundStarted(round = 1, messageCount = 1)))
        assertTrue(
            session.complete(
                AgentRuntimeWire.RunResult(
                    runId = "run-1",
                    ok = true,
                    content = "done",
                )
            )
        )
        assertFalse(session.cancel("late cancel"))
        assertFalse(session.steer("late steer"))
        assertFalse(session.emit(AgentEvent.RoundStarted(round = 2, messageCount = 2)))

        assertEquals(1, events.size)
        assertEquals(1, results.size)
        assertEquals("done", results.single().content)
    }

    @Test
    fun cancellationCancelsControllerBeforePublishingTerminalResult() {
        val observedCancelled = mutableListOf<Boolean>()
        val results = mutableListOf<AgentRuntimeWire.RunResult>()
        lateinit var session: AgentRuntimeSession
        session = AgentRuntimeSession(
            runId = "run-1",
            resultSink = { result ->
                observedCancelled += session.controller.isCancelled
                results += result
            },
        )

        assertTrue(session.cancel("stopped"))
        assertTrue(session.controller.isCancelled)
        assertEquals("stopped", results.single().error)
        assertTrue(observedCancelled.single())
    }

    @Test
    fun completionClaimOwnsPersistenceAndRejectsConcurrentCancellation() {
        val persistenceStarted = CountDownLatch(1)
        val allowPersistence = CountDownLatch(1)
        val results = Collections.synchronizedList(mutableListOf<AgentRuntimeWire.RunResult>())
        val session = AgentRuntimeSession(runId = "run-1", resultSink = results::add)
        val completionReturned = AtomicBoolean(false)
        val worker = Thread {
            completionReturned.set(
                session.complete(
                    result = AgentRuntimeWire.RunResult(
                        runId = "run-1",
                        ok = true,
                        content = "done",
                    ),
                    beforePublish = {
                        persistenceStarted.countDown()
                        allowPersistence.await(2, TimeUnit.SECONDS)
                    },
                )
            )
        }.apply { isDaemon = true }

        worker.start()
        try {
            assertTrue(persistenceStarted.await(1, TimeUnit.SECONDS))
            assertFalse(session.cancel("too late"))
        } finally {
            allowPersistence.countDown()
            worker.join(2_000)
        }

        assertTrue(completionReturned.get())
        assertEquals(1, results.size)
        assertTrue(results.single().ok)
    }

    @Test
    fun commitCallbackFailureCannotLeaveSessionWithoutTerminalResult() {
        val results = mutableListOf<AgentRuntimeWire.RunResult>()
        val session = AgentRuntimeSession(runId = "run-1", resultSink = results::add)

        assertThrows(IllegalStateException::class.java) {
            session.complete(
                result = AgentRuntimeWire.RunResult(
                    runId = "run-1",
                    ok = false,
                    content = "",
                    error = "persistence failed",
                ),
                beforePublish = { error("disk full") },
            )
        }

        assertTrue(session.isTerminal)
        assertEquals(1, results.size)
        assertFalse(session.cancel("late"))
    }
}
