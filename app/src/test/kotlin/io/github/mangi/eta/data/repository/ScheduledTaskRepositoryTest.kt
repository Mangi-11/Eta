package io.github.mangi.eta.data.repository

import android.content.Context
import io.github.mangi.eta.agent.model.catalog.AgentToolDirectory
import io.github.mangi.eta.agent.model.catalog.AgentToolSchema
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.scheduler.ScheduledTaskRunContext
import io.github.mangi.eta.agent.scheduler.ScheduledTaskRunner
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.model.ScheduledTask
import io.github.mangi.eta.data.model.ScheduledTaskCapabilities
import io.github.mangi.eta.data.model.ScheduledTaskDeliveryMode
import io.github.mangi.eta.data.model.ScheduledTaskRun
import io.github.mangi.eta.data.model.ScheduledTaskRunStatus
import io.github.mangi.eta.data.model.ScheduledTaskSessionMode
import io.github.mangi.eta.data.model.ScheduledTaskSchedule
import io.github.mangi.eta.data.model.ScheduledTaskTriggerKind
import io.github.mangi.eta.data.model.ScheduledTaskTriggerSource
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject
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
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ScheduledTaskRepositoryTest {
    private lateinit var context: Context
    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    @Before
    fun setUp() {
        EtaDatabase.closeForTests()
        context = RuntimeEnvironment.getApplication()
        ScheduledTaskRepository.init(context)
    }

    @After
    fun tearDown() {
        EtaDatabase.closeForTests()
    }

    @Test
    fun recipeCapabilityDefaultsOnForLegacyRowsAndAdapterPayloadsAndPersistsOptOut() = runBlocking {
        val legacy = Json.decodeFromString<ScheduledTaskCapabilities>("""{"browserTools":false,"guiTools":false}""")
        assertTrue(legacy.recipeTools)
        assertFalse(legacy.browserTools)
        val saved = ScheduledTaskRepository.saveTask(
            task = ScheduledTask(
                id = "recipes-opt-out", name = "Recipe policy", prompt = "Check the fixture",
                capabilities = legacy.copy(recipeTools = false),
            ),
            rescheduleAlarm = false,
            context = context,
        )
        val capabilities = requireNotNull(ScheduledTaskRepository.getTask(saved.id, context)).capabilities
        assertFalse(capabilities.recipeTools)
        val run = ScheduledTaskRunContext(
            taskId = saved.id, taskName = saved.name, runId = "recipe-run",
            triggerSource = ScheduledTaskTriggerSource.SCHEDULE, deliveryMode = saved.deliveryMode,
            sessionMode = saved.sessionMode, capabilities = capabilities, memo = "",
            scheduledForAt = null, startedAt = 1L,
        )
        val payload = run.toAdapterPayload()
        assertEquals(run, ScheduledTaskRunContext.fromAdapterPayload(payload))
        payload.remove("cap_recipe")
        assertTrue(requireNotNull(ScheduledTaskRunContext.fromAdapterPayload(payload)).capabilities.recipeTools)

        val schemas = JSONArray()
        for (name in listOf("tap", "eta_author_tool", "eta_list_recipes", "recipe_fixture", "tool_call")) {
            schemas.put(AgentToolSchema.function(name, name, JSONObject().put("type", "object")))
        }
        val filtered = requireNotNull(run.toolFilter()).invoke(schemas)
        assertEquals(setOf("eta_author_tool", "eta_list_recipes", "recipe_fixture", "tool_call"),
            AgentToolDirectory.schemas(filtered).keys)
        assertNull(run.copy(capabilities = capabilities.copy(guiTools = true)).toolFilter())
    }

    @Test
    fun enablingRecipesLeavesExistingStepCapabilityPolicyInForce() {
        val base = AgentModelClient.ModelConfig(
            baseUrl = "https://example.invalid/v1", apiKey = "fixture", model = "fixture",
            systemPrompt = "", terminalTools = true, browserTools = true,
        )
        val task = ScheduledTask(
            id = "recipe-policy", name = "Recipe policy", prompt = "Check a fixture",
            capabilities = ScheduledTaskCapabilities(
                browserTools = false, terminalTools = true, deviceReadTools = false,
                deviceActionTools = false, recipeTools = true,
            ),
        )
        fun policy(task: ScheduledTask) = ScheduledTaskRunner.applyTaskPolicyToModelConfig(
            base, task, globalThinkingEnabled = true, globalBrowserTools = true, globalTerminalTools = false,
            globalDeviceDirectTools = true, globalDeviceSensitiveReadTools = true,
            globalDeviceSensitiveActionTools = true, globalSubagentTools = false,
        )
        val allowed = policy(task)
        assertFalse(allowed.browserTools)
        assertFalse(allowed.terminalTools)
        assertFalse(allowed.deviceDirectTools)
        assertFalse(allowed.deviceSensitiveReadTools)
        assertFalse(allowed.deviceSensitiveActionTools)
        assertEquals(allowed, policy(task.copy(capabilities = task.capabilities.copy(recipeTools = false))))
    }

    @Test
    fun saveUpdateMemoAndAutoDisableAfterConsecutiveFailures() = runBlocking {
        val nowMs = ZonedDateTime.of(2026, 11, 19, 8, 0, 0, 0, zone).toInstant().toEpochMilli()
        val created = ScheduledTaskRepository.saveTask(
            task = ScheduledTask(
                id = "task-watch",
                name = "网页雷达",
                prompt = "检查价格变化",
                schedule = ScheduledTaskSchedule(kind = ScheduledTaskTriggerKind.INTERVAL, intervalMinutes = 60),
                deliveryMode = ScheduledTaskDeliveryMode.ON_CHANGE,
                sessionMode = ScheduledTaskSessionMode.ISOLATED,
            ),
            nowMs = nowMs,
            defaultZone = zone,
            rescheduleAlarm = false,
            context = context,
        )
        assertTrue(created.enabled)
        assertFalse(created.showRunningNotification)
        assertNotNull(created.nextRunAt)

        val withProgress = ScheduledTaskRepository.saveTask(
            task = created.copy(showRunningNotification = true),
            nowMs = nowMs + 500,
            defaultZone = zone,
            rescheduleAlarm = false,
            context = context,
        )
        assertTrue(withProgress.showRunningNotification)
        assertTrue(ScheduledTaskRepository.getTask(created.id, context)?.showRunningNotification == true)

        assertTrue(ScheduledTaskRepository.updateMemo(created.id, "last_price=299", nowMs + 1000, context))
        assertEquals("last_price=299", ScheduledTaskRepository.getTask(created.id, context)?.memo)

        var lastCommit: ScheduledTaskRepository.FinishedRunCommit? = null
        repeat(ScheduledTask.MAX_CONSECUTIVE_FAILURES) { index ->
            val t = nowMs + (index + 1) * 60_000L
            lastCommit = ScheduledTaskRepository.recordRunFinished(
                run = ScheduledTaskRun(
                    id = "run-$index",
                    taskId = created.id,
                    triggerSource = ScheduledTaskTriggerSource.SCHEDULE,
                    scheduledForAt = t,
                    startedAt = t,
                    finishedAt = t + 2_000L,
                    status = ScheduledTaskRunStatus.FAILED,
                    summary = "HTTP 500",
                ),
                advanceSchedule = true,
                nowMs = t + 2_000L,
                defaultZone = zone,
                rescheduleAlarm = false,
                context = context,
            )
        }
        val commit = requireNotNull(lastCommit)
        assertTrue(commit.autoDisabledNow)
        assertFalse(commit.task.enabled)
        assertNull(commit.task.nextRunAt)
        assertNotNull(commit.task.autoDisabledReason)

        // 手动重新开启后应清零失败计数并恢复排期。
        val reenabled = ScheduledTaskRepository.setEnabled(
            taskId = created.id,
            enabled = true,
            nowMs = nowMs + 10 * 60_000L,
            defaultZone = zone,
            rescheduleAlarm = false,
            context = context,
        )
        assertNotNull(reenabled)
        assertTrue(reenabled!!.enabled)
        assertEquals(0, reenabled.consecutiveFailures)
        assertNull(reenabled.autoDisabledReason)
        assertNotNull(reenabled.nextRunAt)
    }

    @Test
    fun reconcileMarksDanglingRunningRunsAsFailed() = runBlocking {
        val nowMs = ZonedDateTime.of(2026, 11, 19, 10, 0, 0, 0, zone).toInstant().toEpochMilli()
        val task = ScheduledTaskRepository.saveTask(
            task = ScheduledTask(
                id = "task-reconcile",
                name = "测试任务",
                prompt = "执行检查",
                schedule = ScheduledTaskSchedule(kind = ScheduledTaskTriggerKind.DAILY, hour = 21, minute = 0),
            ),
            nowMs = nowMs,
            defaultZone = zone,
            rescheduleAlarm = false,
            context = context,
        )
        ScheduledTaskRepository.recordRunStarted(
            run = ScheduledTaskRun(
                id = "run-dangling",
                taskId = task.id,
                triggerSource = ScheduledTaskTriggerSource.MANUAL,
                scheduledForAt = null,
                startedAt = nowMs + 1000L,
                status = ScheduledTaskRunStatus.RUNNING,
            ),
            context = context,
        )
        ScheduledTaskRepository.reconcileAfterRestartOrClockChange(
            nowMs = nowMs + 5000L,
            defaultZone = zone,
            recomputeAllSchedules = true,
            rescheduleAlarm = false,
            context = context,
        )
        val run = ScheduledTaskRepository.getRun("run-dangling", context)
        assertEquals(ScheduledTaskRunStatus.FAILED, run?.status)
        val reloaded = ScheduledTaskRepository.getTask(task.id, context)
        assertEquals(ScheduledTaskRunStatus.FAILED, reloaded?.lastStatus)
        assertNotNull(reloaded?.nextRunAt)
    }
}
