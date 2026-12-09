package io.github.mangi.eta.agent.device

import io.github.mangi.eta.core.AgentLogger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivilegedApiCommandTest {
    @Test
    fun shellCommandDoesNotRequireUidZero() {
        val envelope = RootCommandEnvelope("pm list users", token = "api", requireUidZero = false)
        assertFalse(envelope.script.contains("id -u"))
        assertTrue(envelope.script.contains("pm list users"))
    }

    @Test
    fun privilegedShellRunsWhenRootIsUnavailable() {
        val calls = mutableListOf<String>()
        BoundedRootCommandExecutor(
            NoOpLogger,
            rootAvailable = { false },
            shellAvailable = { true },
            executeShell = { command, _, _, _ ->
                calls += command
                val marker = command.substringAfter("ETA_ROOT_GRANTED_").substringBefore("'")
                PrivilegedApiAccess.Result(0, "ok", "ETA_ROOT_GRANTED_$marker\n", false, false)
            },
        ).use { executor ->
            val result = executor.execute("settings get global airplane_mode_on")
            assertTrue(result.ok)
            assertEquals("ok", result.stdout)
        }
        assertEquals(1, calls.size)
        assertFalse(calls.single().contains("id -u"))
    }

    @Test
    fun truncatedPrivilegedOutputIsNotReportedAsMissingAuthorization() {
        BoundedRootCommandExecutor(
            NoOpLogger,
            rootAvailable = { false },
            shellAvailable = { true },
            executeShell = { _, _, _, _ ->
                PrivilegedApiAccess.Result(0, "partial", "", timedOut = false, truncated = true)
            },
        ).use { executor ->
            val result = executor.execute("settings get global airplane_mode_on")
            assertFalse(result.ok)
            assertEquals("PRIVILEGED_API_OUTPUT_FAILED", result.errorCode)
        }
    }

}

private object NoOpLogger : AgentLogger {
    override fun debug(message: () -> String) = Unit
    override fun info(message: String) = Unit
    override fun warn(message: String) = Unit
    override fun error(message: String, throwable: Throwable?) = Unit
}
