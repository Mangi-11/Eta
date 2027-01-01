package io.github.mangi.eta.agent.terminal

import io.github.mangi.eta.core.AgentLogger
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BackgroundTerminalJobsTest {
    @get:Rule val temporary = TemporaryFolder()
    private val hosts = mutableListOf<BackgroundTerminalJobs>()
    private val notifications = AtomicInteger()

    private fun supervisor() = DetachedTaskSupervisor(NoopLogger, File(temporary.root, "tasks.json"),
        daemonDir = File(temporary.root, "logs").path, rootAvailable = { false })

    private fun host(supervisor: DetachedTaskSupervisor) = BackgroundTerminalJobs(supervisor, NoopLogger,
        onCompleted = { notifications.incrementAndGet() }).also { hosts += it }

    private fun controller(supervisor: DetachedTaskSupervisor, jobs: BackgroundTerminalJobs) =
        RootShellTerminalController(NoopLogger, detachedSupervisor = supervisor, backgroundJobs = jobs, rootAvailable = { false })

    @After fun closeHosts() { hosts.forEach { it.close() } }

    @Test fun commandContinuesAfterReplyAndItsResultIsVisibleToTheNextRun() {
        val supervisor = supervisor()
        val jobs = host(supervisor)
        val first = controller(supervisor, jobs)
        val started = JSONObject(first.executeTool("terminal_job", JSONObject().put("action", "start")
            .put("command", "sleep 0.3; printf '完成\\n'").put("description", "生成报告").put("cwd", temporary.root.path)))
        assertTrue(started.toString(), started.getBoolean("ok"))
        first.closeAll()
        val second = controller(supervisor, jobs)
        try {
            val jobId = started.getString("job_id")
            val waited = JSONObject(second.executeTool("terminal_job", JSONObject().put("action", "wait")
                .put("job_id", jobId).put("wait_ms", 5000)))
            assertFalse(waited.toString(), waited.getBoolean("running"))
            val result = JSONObject(second.executeTool("terminal_job", JSONObject().put("action", "read").put("job_id", jobId)))
            assertEquals("completed", result.getString("status"))
            assertEquals(0, result.getInt("exit_code"))
            assertEquals("完成\n", result.getString("output"))
            assertEquals("完成\n", File(result.getString("output_path")).readText())
            assertEquals(1, notifications.get())
            assertEquals(1, JSONObject(jobs.list(false)).getJSONArray("tasks").length())
            assertEquals(0, JSONObject(jobs.list(true)).getJSONArray("tasks").length())
        } finally { second.closeAll() }
    }

    @Test fun fullOutputSurvivesPreviewTruncationAndHostRecreation() {
        val supervisor = supervisor()
        val jobs = host(supervisor)
        val started = JSONObject(jobs.start(supervisor, "head -c 70000 /dev/zero | tr '\\000' x", temporary.root.path,
            "user", TerminalEnvironment.ANDROID, "长日志", 5000))
        val id = started.getString("job_id")
        jobs.waitFor(id, 5000) { false }
        val result = JSONObject(jobs.read(id, 1024))
        assertEquals("completed", result.getString("status"))
        assertEquals(1024, result.getString("output").length)
        assertTrue(result.getBoolean("output_truncated"))
        assertEquals(70000L, File(result.getString("output_path")).length())
        assertEquals(1, notifications.get())
        jobs.close()
        val restored = host(supervisor())
        restored.resume()
        val reread = JSONObject(restored.read(id))
        assertEquals("completed", reread.getString("status"))
        assertEquals(result.getString("output_path"), reread.getString("output_path"))
        assertEquals(1, notifications.get())
    }

    @Test fun failureTimeoutAndStopRemainDistinguishable() {
        val supervisor = supervisor()
        val jobs = host(supervisor)
        val failed = JSONObject(jobs.start(supervisor, "printf problem; exit 7", temporary.root.path,
            "user", TerminalEnvironment.ANDROID, "失败任务", 5000)).getString("job_id")
        jobs.waitFor(failed, 5000) { false }
        val failure = JSONObject(jobs.read(failed))
        assertEquals("failed", failure.getString("status"))
        assertEquals(7, failure.getInt("exit_code"))
        val expired = JSONObject(jobs.start(supervisor, "sleep 30", temporary.root.path,
            "user", TerminalEnvironment.ANDROID, "超时任务", 100)).getString("job_id")
        jobs.waitFor(expired, 5000) { false }
        assertEquals("timed_out", JSONObject(jobs.read(expired)).getString("status"))
        val stopped = JSONObject(jobs.start(supervisor, "sleep 30", temporary.root.path,
            "user", TerminalEnvironment.ANDROID, "停止任务", 0)).getString("job_id")
        assertEquals("stopped", JSONObject(jobs.stop(stopped)).getString("status"))
        assertEquals("stopped", JSONObject(jobs.read(stopped)).getString("status"))
        assertEquals(3, notifications.get())
    }

    @Test fun workingDirectoryFailureIsPreservedInTheLog() {
        val supervisor = supervisor()
        val jobs = host(supervisor)
        val started = JSONObject(jobs.start(supervisor, "printf must-not-run", File(temporary.root, "missing").path,
            "user", TerminalEnvironment.ANDROID, "错误目录", 5000))
        val id = started.getString("job_id")
        jobs.waitFor(id, 5000) { false }
        val result = JSONObject(jobs.read(id))
        assertEquals("failed", result.getString("status"))
        assertTrue(result.getInt("exit_code") != 0)
        assertTrue(result.getString("output").contains("missing"))
        assertFalse(result.getString("output").contains("must-not-run"))
    }

    @Test fun fastCommandsKeepTheirResultsAndNotifyOnce() {
        val supervisor = supervisor()
        val jobs = host(supervisor)
        repeat(12) { index ->
            val started = JSONObject(jobs.start(supervisor, "printf '$index'", temporary.root.path,
                "user", TerminalEnvironment.ANDROID, "快速命令", 5000))
            assertTrue(started.toString(), started.getBoolean("ok"))
            val id = started.getString("job_id")
            jobs.waitFor(id, 5000) { false }
            assertEquals(index.toString(), JSONObject(jobs.read(id)).getString("output"))
        }
        assertEquals(12, notifications.get())
    }

    @Test fun cancellingOrTimingOutTheWaitDoesNotStopTheCommand() {
        val supervisor = supervisor()
        val jobs = host(supervisor)
        val id = JSONObject(jobs.start(supervisor, "sleep 30", temporary.root.path,
            "user", TerminalEnvironment.ANDROID, "等待测试", 0)).getString("job_id")
        val timeout = JSONObject(jobs.waitFor(id, 10) { false })
        assertTrue(timeout.getBoolean("wait_timed_out"))
        assertEquals("CANCELLED", JSONObject(jobs.waitFor(id, 1000) { true }).getString("code"))
        assertTrue(JSONObject(jobs.read(id)).getBoolean("running"))
        jobs.stop(id)
    }

    @Test fun activeCommandsArePublishedUntilTheyFinish() {
        val supervisor = supervisor()
        val published = CopyOnWriteArrayList<List<String>>()
        val jobs = BackgroundTerminalJobs(supervisor, NoopLogger, onActiveChanged = { tasks -> published += tasks.map { it.description } })
            .also { hosts += it }
        val id = JSONObject(jobs.start(supervisor, "sleep 0.3", temporary.root.path,
            "user", TerminalEnvironment.ANDROID, "抓取日志", 0)).getString("job_id")
        jobs.waitFor(id, 5000) { false }
        jobs.list(activeOnly = false)
        assertEquals(listOf(listOf("抓取日志"), emptyList<String>()), published.toList())
    }

    @Test fun unverifiableRootCommandDoesNotHoldTheForegroundNotification() {
        val orphan = DetachedTask(
            id = "job_orphan", pid = 4242, token = "token", command = "logcat -f /data/local/tmp/eta/test.log",
            cwd = "/data/local/tmp/eta", identity = "root", environment = TerminalEnvironment.ANDROID,
            logPath = "/data/local/tmp/eta/daemon/job_orphan.log", startedAt = 1L, commandTask = true,
        )
        File(temporary.root, "tasks.json").writeText(JSONArray().put(orphan.toRecordJson()).toString())
        val leases = AtomicInteger()
        val published = CopyOnWriteArrayList<List<DetachedTask>>()
        val jobs = BackgroundTerminalJobs(supervisor(), NoopLogger,
            acquireLease = { leases.incrementAndGet(); true },
            onActiveChanged = { published += it },
            rootAvailable = { false },
        ).also { hosts += it }
        jobs.resume()
        assertEquals(0, leases.get())
        assertTrue(published.isEmpty())
        // 记录保留：Root 恢复后仍可认领、查看和停止。
        assertEquals(1, JSONObject(jobs.list(activeOnly = true)).getJSONArray("tasks").length())
    }

    @Test fun terminalBackgroundTrueBindsConversationAndWaitReturnsOutput() {
        val supervisor = supervisor()
        val completedTasks = CopyOnWriteArrayList<DetachedTask>()
        val jobs = BackgroundTerminalJobs(
            supervisor = supervisor,
            logger = NoopLogger,
            onCompleted = { completedTasks += it },
        ).also { hosts += it }
        val ctrl = RootShellTerminalController(
            logger = NoopLogger,
            detachedSupervisor = supervisor,
            backgroundJobs = jobs,
            rootAvailable = { false },
            conversationId = "conv-bg-1",
        )
        try {
            val started = JSONObject(
                ctrl.executeTool(
                    "terminal",
                    JSONObject()
                        .put("command", "printf 'build-ok\\n'")
                        .put("background", true)
                        .put("description", "编译检查")
                        .put("cwd", temporary.root.path),
                ),
            )
            assertTrue(started.toString(), started.getBoolean("ok"))
            assertTrue(started.getBoolean("auto_notify"))
            assertTrue(started.optString("hint").contains("automatically"))
            val jobId = started.getString("job_id")

            val waited = JSONObject(
                ctrl.executeTool(
                    "terminal_job",
                    JSONObject().put("action", "wait").put("job_id", jobId).put("wait_ms", 5_000),
                ),
            )
            assertTrue(waited.toString(), waited.getBoolean("ok"))
            assertFalse(waited.getBoolean("running"))
            assertEquals("build-ok\n", waited.getString("output"))
            assertFalse(waited.getBoolean("output_truncated"))
            assertEquals("conv-bg-1", supervisor.findTask(jobId)?.conversationId)
            assertEquals("conv-bg-1", completedTasks.single().conversationId)
        } finally {
            ctrl.closeAll()
        }
    }

    @Test fun terminalBackgroundRejectsSessionId() {
        val supervisor = supervisor()
        val jobs = host(supervisor)
        val ctrl = controller(supervisor, jobs)
        try {
            val rejected = JSONObject(
                ctrl.executeTool(
                    "terminal",
                    JSONObject()
                        .put("command", "echo hi")
                        .put("background", true)
                        .put("session_id", "term_1234"),
                ),
            )
            assertFalse(rejected.getBoolean("ok"))
            assertEquals("INVALID_ARGUMENT", rejected.getString("code"))
        } finally {
            ctrl.closeAll()
        }
    }

    @Test fun detachedTaskJsonRoundTripPreservesAndDefaultsConversationId() {
        val legacy = DetachedTask(
            id = "job_legacy",
            pid = 11L,
            token = "tok",
            command = "echo ok",
            cwd = "/tmp",
            identity = "user",
            environment = TerminalEnvironment.ANDROID,
            logPath = "/tmp/job_legacy.log",
            startedAt = 100L,
            commandTask = true,
        ).toRecordJson().apply { remove("conversation_id") }
        assertEquals(null, legacy.toDetachedTask().conversationId)

        val bound = legacy.toDetachedTask().copy(conversationId = "conv-42").toRecordJson().toDetachedTask()
        assertEquals("conv-42", bound.conversationId)
    }

    private object NoopLogger : AgentLogger {
        override fun debug(message: () -> String) = Unit
        override fun info(message: String) = Unit
        override fun warn(message: String) = Unit
        override fun error(message: String, throwable: Throwable?) = Unit
    }
}
