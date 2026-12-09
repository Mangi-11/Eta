package io.github.mangi.eta.agent.device

import io.github.mangi.eta.core.AgentLogger
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 只执行 Eta 内部构造的固定 Root 命令。调用方不得把模型参数直接拼成脚本。
 *
 * 输出在读取时即截断，但仍持续排空管道，避免子进程因缓冲区写满而挂起。
 */
internal class BoundedRootCommandExecutor(
    private val logger: AgentLogger,
    private val rootAvailable: () -> Boolean = { PrivilegePolicy.useSu() },
    private val shellAvailable: () -> Boolean = { PrivilegePolicy.useShell() },
    private val deviceOwnerAvailable: () -> Boolean = { PrivilegePolicy.useDeviceOwner() },
    private val executeShell: (String, ByteArray?, Long, Int) -> PrivilegedApiAccess.Result = { command, input, timeout, limit ->
        PrivilegedApiAccess.execute(command, input, timeout, limit)
    },
) : AutoCloseable {
    private val activeProcesses = ConcurrentHashMap.newKeySet<Process>()
    private val closed = AtomicBoolean(false)

    fun execute(
        command: String,
        timeoutMillis: Long = DEFAULT_TIMEOUT_MS,
        maxOutputBytes: Int = DEFAULT_MAX_OUTPUT_BYTES,
        input: ByteArray? = null,
    ): Result {
        if (input != null && input.size > 128 * 1024) return Result.failed("ROOT_INPUT_LIMIT")
        if (closed.get()) return Result.failed("ROOT_EXECUTOR_CLOSED")
        val useRoot = rootAvailable()
        val shell = shellAvailable()
        val deviceOwner = deviceOwnerAvailable()
        if (!useRoot && !privilegedCommandAllowed(command, shell, deviceOwner)) {
            return Result.failed("ROOT_REQUIRED")
        }
        val envelope = RootCommandEnvelope(command, requireUidZero = useRoot)
        if (!useRoot) return executePrivileged(envelope, timeoutMillis, maxOutputBytes, input)
        val process = runCatching {
            ProcessBuilder("su", "-c", envelope.script)
                .redirectErrorStream(false)
                .start()
        }.getOrElse {
            return Result.failed("ROOT_UNAVAILABLE")
        }
        if (!activeProcesses.add(process) || closed.get()) {
            terminate(process)
            return Result.failed("ROOT_EXECUTOR_CLOSED")
        }

        val ioPool = Executors.newFixedThreadPool(if (input == null) 2 else 3)
        return try {
            val stdoutFuture = ioPool.submit<BoundedOutput> {
                process.inputStream.use { it.readBounded(maxOutputBytes) }
            }
            val stderrFuture = ioPool.submit<BoundedOutput> {
                process.errorStream.use {
                    it.readBounded(maxOutputBytes.coerceIn(1, MAX_MAX_OUTPUT_BYTES) + envelope.markerBytes)
                }
            }
            // 正文从 stdin 传递，避免进入 su/app_process 的进程参数。
            val inputFuture = if (input == null) {
                process.outputStream.close()
                null
            } else ioPool.submit { process.outputStream.use { it.write(input) } }
            val completed = runCatching {
                process.waitFor(timeoutMillis.coerceIn(500L, MAX_TIMEOUT_MS), TimeUnit.MILLISECONDS)
            }.getOrDefault(false)
            if (!completed) {
                terminate(process)
            }
            val stdoutRead = runCatching { stdoutFuture.get(IO_JOIN_TIMEOUT_MS, TimeUnit.MILLISECONDS) }.getOrNull()
            val stdout = stdoutRead ?: BoundedOutput.EMPTY
            val stderrRead = runCatching { stderrFuture.get(IO_JOIN_TIMEOUT_MS, TimeUnit.MILLISECONDS) }.getOrNull()
            val stderr = stderrRead ?: BoundedOutput.EMPTY
            val rootOutput = envelope.inspect(stderr.text)
            val inputWritten = inputFuture == null || runCatching { inputFuture.get(IO_JOIN_TIMEOUT_MS, TimeUnit.MILLISECONDS) }.isSuccess
            if (stderrRead != null && rootOutput.denied(completed)) {
                RootAccess.markDenied()
                logger.warn("Agent root access outcome=denied code=ROOT_REQUIRED")
                return Result.failed("ROOT_REQUIRED")
            }
            Result(
                exitCode = if (completed) runCatching { process.exitValue() }.getOrDefault(-1) else -2,
                stdout = stdout.text,
                stderr = rootOutput.stderr,
                timedOut = !completed,
                truncated = stdout.truncated || stderr.truncated,
                errorCode = when {
                    !inputWritten -> "ROOT_INPUT_FAILED"
                    stdoutRead == null || stderrRead == null -> "ROOT_OUTPUT_FAILED"
                    else -> ""
                },
            )
        } finally {
            activeProcesses.remove(process)
            terminate(process)
            ioPool.shutdownNow()
        }.also { result ->
            logger.debug {
                "Agent root command outcome=${if (result.ok) "completed" else "failed"} " +
                    "exit=${result.exitCode} timeout=${result.timedOut} " +
                    "output_chars=${result.stdout.length + result.stderr.length} " +
                    "truncated=${result.truncated}"
            }
        }
    }

    private fun executePrivileged(
        envelope: RootCommandEnvelope,
        timeoutMillis: Long,
        maxOutputBytes: Int,
        input: ByteArray?,
    ): Result {
        val result = executeShell(
            envelope.script,
            input,
            timeoutMillis,
            maxOutputBytes + envelope.markerBytes,
        )
        if (result.errorCode.isNotBlank()) return Result.failed(result.errorCode)
        val inspected = envelope.inspect(result.stderr)
        if (inspected.denied(result.exitCode != -2)) {
            return if (result.truncated) Result.failed("PRIVILEGED_API_OUTPUT_FAILED")
            else Result.failed("PRIVILEGED_API_REQUIRED")
        }
        return Result(
            exitCode = result.exitCode,
            stdout = result.stdout,
            stderr = inspected.stderr,
            timedOut = result.timedOut,
            truncated = result.truncated,
        ).also { completed ->
            logger.debug {
                "Agent privileged command outcome=${if (completed.ok) "completed" else "failed"} " +
                    "exit=${completed.exitCode} timeout=${completed.timedOut}"
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        activeProcesses.toList().forEach(::terminate)
        activeProcesses.clear()
    }

    private fun terminate(process: Process) {
        if (process.isAlive) {
            runCatching { process.destroy() }
            runCatching { process.waitFor(250L, TimeUnit.MILLISECONDS) }
        }
        if (process.isAlive) runCatching { process.destroyForcibly() }
        runCatching { process.outputStream.close() }
        runCatching { process.inputStream.close() }
        runCatching { process.errorStream.close() }
    }

    private fun InputStream.readBounded(maxBytes: Int): BoundedOutput {
        val limit = maxBytes.coerceIn(1, MAX_MAX_OUTPUT_BYTES)
        val collected = ByteArrayOutputStream(limit.coerceAtMost(32 * 1024))
        val buffer = ByteArray(8 * 1024)
        var truncated = false
        while (true) {
            val read = read(buffer)
            if (read < 0) break
            val remaining = limit - collected.size()
            if (remaining > 0) collected.write(buffer, 0, read.coerceAtMost(remaining))
            if (read > remaining) truncated = true
        }
        return BoundedOutput(
            text = collected.toString(StandardCharsets.UTF_8.name()),
            truncated = truncated,
        )
    }

    data class Result(
        val exitCode: Int,
        val stdout: String,
        val stderr: String,
        val timedOut: Boolean,
        val truncated: Boolean,
        val errorCode: String = "",
    ) {
        val ok: Boolean get() = exitCode == 0 && !timedOut && errorCode.isBlank()

        companion object {
            fun failed(code: String): Result = Result(
                exitCode = -1,
                stdout = "",
                stderr = "",
                timedOut = false,
                truncated = false,
                errorCode = code,
            )
        }
    }

    private data class BoundedOutput(
        val text: String,
        val truncated: Boolean,
    ) {
        companion object {
            val EMPTY = BoundedOutput("", truncated = false)
        }
    }

    private companion object {
        const val DEFAULT_TIMEOUT_MS = 8_000L
        const val MAX_TIMEOUT_MS = 30_000L
        const val DEFAULT_MAX_OUTPUT_BYTES = 256 * 1024
        const val MAX_MAX_OUTPUT_BYTES = 2 * 1024 * 1024
        const val IO_JOIN_TIMEOUT_MS = 2_000L
    }
}
