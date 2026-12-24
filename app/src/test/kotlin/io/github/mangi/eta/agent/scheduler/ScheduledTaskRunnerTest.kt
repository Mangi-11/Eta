package io.github.mangi.eta.agent.scheduler

import android.app.AlarmManager
import android.content.Context
import android.os.PowerManager
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeClient
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeWire
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.model.ScheduledTask
import io.github.mangi.eta.data.model.ScheduledTaskDeliveryMode
import io.github.mangi.eta.data.model.ScheduledTaskRunStatus
import io.github.mangi.eta.data.model.ScheduledTaskSchedule
import io.github.mangi.eta.data.model.ScheduledTaskTriggerKind
import io.github.mangi.eta.data.repository.ScheduledTaskRepository
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ScheduledTaskRunnerTest {
    private lateinit var context: Context
    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")
    private val fakeModel = AgentModelClient.ModelConfig(
        baseUrl = "https://example.com/v1",
        apiKey = "test-key",
        model = "test-model",
        providerName = "TestProvider",
        modelDisplayName = "TestModel",
        systemPrompt = "",
    )

    private fun zdt(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int = 0): Long =
        ZonedDateTime.of(year, month, day, hour, minute, second, 0, zone).toInstant().toEpochMilli()

    @Before
    fun setUp() {
        ScheduledTaskRunner.resetForTests()
        EtaDatabase.closeForTests()
        context = RuntimeEnvironment.getApplication()
        ScheduledTaskRepository.init(context)
        val powerManager = context.getSystemService(PowerManager::class.java)!!
        shadowOf(powerManager).setIgnoringBatteryOptimizations(context.packageName, true)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
    }

    @After
    fun tearDown() {
        ScheduledTaskRunner.resetForTests()
        EtaDatabase.closeForTests()
    }

    private suspend fun awaitTaskIdle(taskId: String) {
        repeat(200) {
            if (!ScheduledTaskRunner.isTaskRunning(taskId)) return
            delay(10)
        }
        error("Task $taskId did not finish within timeout")
    }

    @Test
    fun dailyAlarmAdvancesScheduleBeforeSyncAndDoesNotRetriggerInFiveSeconds() = runBlocking {
        val t0 = zdt(2026, 12, 21, 15, 0, 0)
        val tomorrow = zdt(2026, 12, 22, 15, 0, 0)
        val clock = AtomicLong(t0)
        val runEntered = CompletableDeferred<Unit>()
        val releaseRun = CompletableDeferred<Unit>()

        ScheduledTaskRunner.driver = ScheduledTaskRunner.RuntimeDriver(
            nowMs = { clock.get() },
            defaultZone = { zone },
            resolveModelConfig = { fakeModel },
            runAgent = { _, req ->
                runEntered.complete(Unit)
                releaseRun.await()
                AgentRuntimeClient.RunOutcome.Completed(
                    AgentRuntimeWire.RunResult(
                        runId = req.runId,
                        ok = true,
                        content = "今日汇报完成",
                        contextSnapshotRef = req.runId,
                    ),
                )
            },
            cancelAgentRun = { _, _ -> },
        )

        val task = ScheduledTaskRepository.saveTask(
            task = ScheduledTask(
                id = "daily-1500",
                name = "每日简报",
                prompt = "生成今日简报",
                schedule = ScheduledTaskSchedule(kind = ScheduledTaskTriggerKind.DAILY, hour = 15, minute = 0),
                deliveryMode = ScheduledTaskDeliveryMode.SILENT,
            ),
            nowMs = t0 - 60_000L,
            defaultZone = zone,
            rescheduleAlarm = false,
            context = context,
        )
        assertEquals(t0, task.nextRunAt)

        ScheduledTaskRunner.onAlarmFired(context, nowMs = t0, defaultZone = zone)
        runEntered.await()

        // 1. 派发完成后 next_run_at 应已推进至明天，主闹钟不应被排在 5 秒后。
        val duringRun = ScheduledTaskRepository.getTask(task.id, context)
        assertEquals(tomorrow, duringRun?.nextRunAt)
        assertEquals(ScheduledTaskRunStatus.RUNNING, duringRun?.lastStatus)
        val alarmManager = context.getSystemService(AlarmManager::class.java)!!
        val nextAlarm = shadowOf(alarmManager).peekNextScheduledAlarm()
        assertNotNull(nextAlarm)
        assertEquals(tomorrow, nextAlarm!!.triggerAtMs)

        // 2. 即使 5 秒后再次进入 onAlarmFired，也不应写入假的 skipped 记录。
        clock.set(t0 + 5_000L)
        ScheduledTaskRunner.onAlarmFired(context, nowMs = t0 + 5_000L, defaultZone = zone)
        val runsMidway = ScheduledTaskRepository.listRuns(task.id, context = context)
        assertEquals(1, runsMidway.size)
        assertEquals(ScheduledTaskRunStatus.RUNNING, runsMidway.single().status)

        // 3. 原任务完成后仅有一条终态记录，排期保持明天。
        clock.set(t0 + 90_000L)
        releaseRun.complete(Unit)
        awaitTaskIdle(task.id)

        val runsAfter = ScheduledTaskRepository.listRuns(task.id, context = context)
        assertEquals(1, runsAfter.size)
        assertEquals(ScheduledTaskRunStatus.NO_CHANGE, runsAfter.single().status)
        val finishedTask = ScheduledTaskRepository.getTask(task.id, context)
        assertEquals(tomorrow, finishedTask?.nextRunAt)
        assertEquals(ScheduledTaskRunStatus.NO_CHANGE, finishedTask?.lastStatus)
    }

    @Test
    fun oneShotAlarmDoesNotScheduleFollowUpAlarmAndDisablesAfterFinish() = runBlocking {
        val t0 = zdt(2026, 12, 21, 18, 0, 0)
        val clock = AtomicLong(t0)
        val runEntered = CompletableDeferred<Unit>()
        val releaseRun = CompletableDeferred<Unit>()

        ScheduledTaskRunner.driver = ScheduledTaskRunner.RuntimeDriver(
            nowMs = { clock.get() },
            defaultZone = { zone },
            resolveModelConfig = { fakeModel },
            runAgent = { _, req ->
                runEntered.complete(Unit)
                releaseRun.await()
                AgentRuntimeClient.RunOutcome.Completed(
                    AgentRuntimeWire.RunResult(
                        runId = req.runId,
                        ok = true,
                        content = "提醒已执行",
                        contextSnapshotRef = req.runId,
                    ),
                )
            },
            cancelAgentRun = { _, _ -> },
        )

        val task = ScheduledTaskRepository.saveTask(
            task = ScheduledTask(
                id = "once-1800",
                name = "一次性任务",
                prompt = "执行一次",
                schedule = ScheduledTaskSchedule(
                    kind = ScheduledTaskTriggerKind.ONCE,
                    triggerAtEpochMs = t0,
                ),
                deliveryMode = ScheduledTaskDeliveryMode.SILENT,
            ),
            nowMs = t0 - 60_000L,
            defaultZone = zone,
            rescheduleAlarm = false,
            context = context,
        )

        ScheduledTaskRunner.onAlarmFired(context, nowMs = t0, defaultZone = zone)
        runEntered.await()

        val duringRun = ScheduledTaskRepository.getTask(task.id, context)
        assertTrue(duringRun?.enabled == true)
        assertNull(duringRun?.nextRunAt)
        val alarmManager = context.getSystemService(AlarmManager::class.java)!!
        assertNull(shadowOf(alarmManager).peekNextScheduledAlarm())

        clock.set(t0 + 20_000L)
        releaseRun.complete(Unit)
        awaitTaskIdle(task.id)

        val finished = ScheduledTaskRepository.getTask(task.id, context)
        assertFalse(finished?.enabled == true)
        assertNull(finished?.nextRunAt)
        assertEquals(1, ScheduledTaskRepository.listRuns(task.id, context = context).size)
    }

    @Test
    fun otherTaskFiringWhileFirstTaskIsRunningDoesNotProduceFakeOverlapSkip() = runBlocking {
        val tA = zdt(2026, 12, 21, 15, 0, 0)
        val tB = zdt(2026, 12, 21, 15, 1, 0)
        val clock = AtomicLong(tA)
        val aEntered = CompletableDeferred<Unit>()
        val bEntered = CompletableDeferred<Unit>()
        val releaseAll = CompletableDeferred<Unit>()

        ScheduledTaskRunner.driver = ScheduledTaskRunner.RuntimeDriver(
            nowMs = { clock.get() },
            defaultZone = { zone },
            resolveModelConfig = { fakeModel },
            runAgent = { _, req ->
                if (req.prompt == "taskA") aEntered.complete(Unit)
                if (req.prompt == "taskB") bEntered.complete(Unit)
                releaseAll.await()
                AgentRuntimeClient.RunOutcome.Completed(
                    AgentRuntimeWire.RunResult(
                        runId = req.runId,
                        ok = true,
                        content = "ok",
                        contextSnapshotRef = req.runId,
                    ),
                )
            },
            cancelAgentRun = { _, _ -> },
        )

        val taskA = ScheduledTaskRepository.saveTask(
            task = ScheduledTask(
                id = "task-a",
                name = "任务 A",
                prompt = "taskA",
                schedule = ScheduledTaskSchedule(kind = ScheduledTaskTriggerKind.DAILY, hour = 15, minute = 0),
                deliveryMode = ScheduledTaskDeliveryMode.SILENT,
            ),
            nowMs = tA - 60_000L,
            defaultZone = zone,
            rescheduleAlarm = false,
            context = context,
        )
        val taskB = ScheduledTaskRepository.saveTask(
            task = ScheduledTask(
                id = "task-b",
                name = "任务 B",
                prompt = "taskB",
                schedule = ScheduledTaskSchedule(kind = ScheduledTaskTriggerKind.DAILY, hour = 15, minute = 1),
                deliveryMode = ScheduledTaskDeliveryMode.SILENT,
            ),
            nowMs = tA - 60_000L,
            defaultZone = zone,
            rescheduleAlarm = false,
            context = context,
        )

        // 15:00 任务 A 触发，下一个主闹钟应精确指向 15:01（任务 B），而不是 15:00:05。
        ScheduledTaskRunner.onAlarmFired(context, nowMs = tA, defaultZone = zone)
        aEntered.await()
        val alarmManager = context.getSystemService(AlarmManager::class.java)!!
        assertEquals(tB, shadowOf(alarmManager).peekNextScheduledAlarm()?.triggerAtMs)

        // 15:01 任务 B 触发，任务 A 仍在运行，不应为任务 A 生成假跳过记录。
        clock.set(tB)
        ScheduledTaskRunner.onAlarmFired(context, nowMs = tB, defaultZone = zone)
        bEntered.await()

        val runsAWhileRunning = ScheduledTaskRepository.listRuns(taskA.id, context = context)
        assertEquals(1, runsAWhileRunning.size)
        assertEquals(ScheduledTaskRunStatus.RUNNING, runsAWhileRunning.single().status)

        clock.set(tB + 30_000L)
        releaseAll.complete(Unit)
        awaitTaskIdle(taskA.id)
        awaitTaskIdle(taskB.id)

        assertEquals(1, ScheduledTaskRepository.listRuns(taskA.id, context = context).size)
        assertEquals(1, ScheduledTaskRepository.listRuns(taskB.id, context = context).size)
    }

    @Test
    fun realIntervalOverlapStillRecordsSingleSkippedRunAndAdvancesSchedule() = runBlocking {
        val t0 = zdt(2026, 12, 21, 15, 0, 0)
        val t5 = t0 + 5 * 60_000L
        val t10 = t0 + 10 * 60_000L
        val clock = AtomicLong(t0)
        val runEntered = CompletableDeferred<Unit>()
        val releaseRun = CompletableDeferred<Unit>()

        ScheduledTaskRunner.driver = ScheduledTaskRunner.RuntimeDriver(
            nowMs = { clock.get() },
            defaultZone = { zone },
            resolveModelConfig = { fakeModel },
            runAgent = { _, req ->
                runEntered.complete(Unit)
                releaseRun.await()
                AgentRuntimeClient.RunOutcome.Completed(
                    AgentRuntimeWire.RunResult(
                        runId = req.runId,
                        ok = true,
                        content = "done",
                        contextSnapshotRef = req.runId,
                    ),
                )
            },
            cancelAgentRun = { _, _ -> },
        )

        val task = ScheduledTaskRepository.saveTask(
            task = ScheduledTask(
                id = "interval-5m",
                name = "5 分钟巡检",
                prompt = "巡检",
                schedule = ScheduledTaskSchedule(kind = ScheduledTaskTriggerKind.INTERVAL, intervalMinutes = 5),
                deliveryMode = ScheduledTaskDeliveryMode.SILENT,
            ),
            nowMs = t0 - 5 * 60_000L,
            defaultZone = zone,
            rescheduleAlarm = false,
            context = context,
        )
        assertEquals(t0, task.nextRunAt)

        ScheduledTaskRunner.onAlarmFired(context, nowMs = t0, defaultZone = zone)
        runEntered.await()
        assertEquals(t5, ScheduledTaskRepository.getTask(task.id, context)?.nextRunAt)

        // 真正跨越下一个 5 分钟周期时仍未结束，此时应记录真实的 overlap skipped 并推进至 t10。
        clock.set(t5)
        ScheduledTaskRunner.onAlarmFired(context, nowMs = t5, defaultZone = zone)
        assertEquals(t10, ScheduledTaskRepository.getTask(task.id, context)?.nextRunAt)
        val runsDuringOverlap = ScheduledTaskRepository.listRuns(task.id, context = context)
        assertEquals(2, runsDuringOverlap.size)
        assertTrue(runsDuringOverlap.any { it.status == ScheduledTaskRunStatus.SKIPPED })
        assertTrue(runsDuringOverlap.any { it.status == ScheduledTaskRunStatus.RUNNING })

        // 原任务在 t0 + 6min 完成，nextRunAt 保持 t10 不被二次漂移覆盖。
        clock.set(t0 + 6 * 60_000L)
        releaseRun.complete(Unit)
        awaitTaskIdle(task.id)

        val finalTask = ScheduledTaskRepository.getTask(task.id, context)
        assertEquals(t10, finalTask?.nextRunAt)
        assertEquals(ScheduledTaskRunStatus.NO_CHANGE, finalTask?.lastStatus)
    }

    @Test
    fun missingModelConfigFailsSynchronouslyAndAdvancesNextAlarm() = runBlocking {
        val t0 = zdt(2026, 12, 21, 15, 0, 0)
        val tomorrow = zdt(2026, 12, 22, 15, 0, 0)
        ScheduledTaskRunner.driver = ScheduledTaskRunner.RuntimeDriver(
            nowMs = { t0 },
            defaultZone = { zone },
            resolveModelConfig = { null },
        )

        val task = ScheduledTaskRepository.saveTask(
            task = ScheduledTask(
                id = "no-model",
                name = "缺模型任务",
                prompt = "执行",
                schedule = ScheduledTaskSchedule(kind = ScheduledTaskTriggerKind.DAILY, hour = 15, minute = 0),
                deliveryMode = ScheduledTaskDeliveryMode.SILENT,
            ),
            nowMs = t0 - 60_000L,
            defaultZone = zone,
            rescheduleAlarm = false,
            context = context,
        )

        ScheduledTaskRunner.onAlarmFired(context, nowMs = t0, defaultZone = zone)

        val updated = ScheduledTaskRepository.getTask(task.id, context)
        assertEquals(tomorrow, updated?.nextRunAt)
        assertEquals(ScheduledTaskRunStatus.FAILED, updated?.lastStatus)
        val alarmManager = context.getSystemService(AlarmManager::class.java)!!
        assertEquals(tomorrow, shadowOf(alarmManager).peekNextScheduledAlarm()?.triggerAtMs)
        val runs = ScheduledTaskRepository.listRuns(task.id, context = context)
        assertEquals(1, runs.size)
        assertEquals(ScheduledTaskRunStatus.FAILED, runs.single().status)
    }

    @Test
    fun cancellingRunningScheduledTaskRecordsCancelledStatusAndKeepsNextSchedule() = runBlocking {
        val t0 = zdt(2026, 12, 21, 15, 0, 0)
        val tomorrow = zdt(2026, 12, 22, 15, 0, 0)
        val clock = AtomicLong(t0)
        val runEntered = CompletableDeferred<Unit>()
        val neverFinishes = CompletableDeferred<Unit>()

        ScheduledTaskRunner.driver = ScheduledTaskRunner.RuntimeDriver(
            nowMs = { clock.get() },
            defaultZone = { zone },
            resolveModelConfig = { fakeModel },
            runAgent = { _, req ->
                runEntered.complete(Unit)
                neverFinishes.await()
                AgentRuntimeClient.RunOutcome.Completed(
                    AgentRuntimeWire.RunResult(runId = req.runId, ok = true, content = ""),
                )
            },
            cancelAgentRun = { _, _ -> },
        )

        val task = ScheduledTaskRepository.saveTask(
            task = ScheduledTask(
                id = "cancel-daily",
                name = "可取消任务",
                prompt = "执行",
                schedule = ScheduledTaskSchedule(kind = ScheduledTaskTriggerKind.DAILY, hour = 15, minute = 0),
                deliveryMode = ScheduledTaskDeliveryMode.SILENT,
            ),
            nowMs = t0 - 60_000L,
            defaultZone = zone,
            rescheduleAlarm = false,
            context = context,
        )

        ScheduledTaskRunner.onAlarmFired(context, nowMs = t0, defaultZone = zone)
        runEntered.await()

        clock.set(t0 + 15_000L)
        assertTrue(ScheduledTaskRunner.cancelRunningTask(context, task.id))
        awaitTaskIdle(task.id)

        val updated = ScheduledTaskRepository.getTask(task.id, context)
        assertEquals(tomorrow, updated?.nextRunAt)
        assertEquals(ScheduledTaskRunStatus.CANCELLED, updated?.lastStatus)
        val runs = ScheduledTaskRepository.listRuns(task.id, context = context)
        assertEquals(1, runs.size)
        assertEquals(ScheduledTaskRunStatus.CANCELLED, runs.single().status)
    }
}
