package io.github.mangi.eta.agent.terminal

import io.github.mangi.eta.core.AgentLogger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConsoleSessionControllerTest {

    @Test
    fun openFailureLeavesNoSessionBehind() {
        // 缺失原生 PTY 组件的 supervisor 保证进程启动失败，不依赖宿主机环境。
        val controller = ConsoleSessionController(
            logger = NoopLogger,
            processSupervisor = ShellProcessSupervisor(ptyExecutable = { null }),
        )
        try {
            val result = controller.open(
                environment = TerminalEnvironment.ANDROID,
                cols = 80,
                rows = 24,
                onOutput = { _, _ -> },
                onExit = { },
            )

            assertTrue("$result", result is ConsoleSessionController.OpenResult.Failed)
            assertEquals(
                "PROCESS_START_FAILED",
                (result as ConsoleSessionController.OpenResult.Failed).code,
            )
            assertTrue(controller.listSessions().isEmpty())
        } finally {
            controller.close()
        }
    }

    @Test
    fun failedOpenDoesNotConsumeSessionLimit() {
        val controller = ConsoleSessionController(
            logger = NoopLogger,
            processSupervisor = ShellProcessSupervisor(ptyExecutable = { null }),
        )
        try {
            repeat(8) {
                val result = controller.open(
                    environment = TerminalEnvironment.ANDROID,
                    cols = 80,
                    rows = 24,
                    onOutput = { _, _ -> },
                    onExit = { },
                )
                // 失败路径必须先于上限检查清理自身；反复失败不得退化出 SESSION_LIMIT_REACHED。
                assertEquals(
                    "PROCESS_START_FAILED",
                    (result as ConsoleSessionController.OpenResult.Failed).code,
                )
            }
        } finally {
            controller.close()
        }
    }

    @Test
    fun closeIsIdempotentAndRejectsFurtherSessions() {
        val supervisor = ShellProcessSupervisor(ptyExecutable = { null })
        val controller = ConsoleSessionController(logger = NoopLogger, processSupervisor = supervisor)

        controller.close()
        controller.close()

        assertTrue(controller.listSessions().isEmpty())
        assertFalse(controller.sessionAlive("missing"))
        // close 后 supervisor 已 closing，任何 open 都不再启动进程。
        val result = controller.open(
            environment = TerminalEnvironment.ANDROID,
            cols = 80,
            rows = 24,
            onOutput = { _, _ -> },
            onExit = { },
        )
        assertTrue(result is ConsoleSessionController.OpenResult.Failed)
    }

    @Test
    fun bootstrapCommandLoadsProfilesThenBashrcAndPassesPosixSyntaxCheck() {
        val controller = ConsoleSessionController(logger = NoopLogger)
        val bootstrap = controller.buildBootstrapCommand(defaultCwd = "/workspace", cwd = "/workspace/demo")

        val etcProfile = bootstrap.indexOf(". /etc/profile")
        val homeProfile = bootstrap.indexOf(". \"\$HOME/.profile\"")
        val bashGuard = bootstrap.indexOf("BASH_VERSION")
        val etcBashrc = bootstrap.indexOf(". /etc/bash.bashrc")
        val homeBashrc = bootstrap.indexOf(". \"\$HOME/.bashrc\"")
        assertTrue(etcProfile in 0 until homeProfile)
        assertTrue(homeProfile < bashGuard)
        assertTrue(bashGuard < etcBashrc)
        assertTrue(etcBashrc < homeBashrc)
        assertTrue(bootstrap.contains("cd '/workspace/demo' 2>/dev/null || cd '/workspace'"))
        assertTrue(bootstrap.endsWith("&& clear\n"))

        val syntax = ProcessBuilder("sh", "-n", "-c", bootstrap).redirectErrorStream(true).start()
        val output = syntax.inputStream.bufferedReader().readText()
        assertEquals(output, 0, syntax.waitFor())
    }

    @Test
    fun openSpawnsPtyOnDedicatedWaiterThreadInsteadOfCallerPoolThread() {
        val callerThreadName = Thread.currentThread().name
        val spawnThreadName = AtomicReference<String?>()
        val controller = ConsoleSessionController(
            logger = NoopLogger,
            processSupervisor = ShellProcessSupervisor(
                ptyExecutable = {
                    spawnThreadName.set(Thread.currentThread().name)
                    null
                },
            ),
        )
        try {
            val result = controller.open(
                environment = TerminalEnvironment.ANDROID,
                cols = 80,
                rows = 24,
                onOutput = { _, _ -> },
                onExit = { },
            )
            assertTrue(result is ConsoleSessionController.OpenResult.Failed)
            val actual = spawnThreadName.get().orEmpty()
            assertNotEquals(callerThreadName, actual)
            assertTrue("expected dedicated waiter thread, got: $actual", actual.startsWith("console-pty-waiter-"))
        } finally {
            controller.close()
        }
    }

    private object NoopLogger : AgentLogger {
        override fun debug(message: () -> String) = Unit
        override fun info(message: String) = Unit
        override fun warn(message: String) = Unit
        override fun error(message: String, throwable: Throwable?) = Unit
    }
}
