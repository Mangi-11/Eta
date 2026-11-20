package io.github.mangi.eta.agent.device

import android.os.Process
import java.io.InputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** 运行在 Shizuku 或 Dhizuku 提供的 shell 进程中，不提升为 uid 0。 */
class PrivilegedShellUserService : IPrivilegedShellService.Stub() {
    private val workers = Executors.newCachedThreadPool()

    override fun identity(): Int = Process.myUid()

    override fun execute(
        command: String,
        input: ByteArray?,
        timeoutMillis: Long,
        maxOutputBytes: Int,
        callback: IPrivilegedShellCallback,
    ) {
        val process = runCatching {
            ProcessBuilder("/system/bin/sh", "-c", command)
                .redirectErrorStream(false)
                .start()
        }.getOrElse {
            callback.onComplete(-1, false, false)
            return
        }
        val limit = maxOutputBytes.coerceIn(1, 2 * 1024 * 1024)
        val stdoutLimit = (limit * 3 / 4).coerceAtLeast(1)
        val stderrLimit = (limit - stdoutLimit).coerceAtLeast(1)
        val stdoutTruncated = booleanArrayOf(false)
        val stderrTruncated = booleanArrayOf(false)
        val stdout = workers.submit {
            runCatching {
                process.inputStream.use { stream ->
                    stream.copyTo(callback, streamId = 1, limit = stdoutLimit, truncated = stdoutTruncated)
                }
            }
        }
        val stderr = workers.submit {
            runCatching {
                process.errorStream.use { stream ->
                    stream.copyTo(callback, streamId = 2, limit = stderrLimit, truncated = stderrTruncated)
                }
            }
        }
        val writer = if (input == null) {
            process.outputStream.close()
            null
        } else workers.submit {
            runCatching { process.outputStream.use { output -> output.write(input) } }
        }
        val finished = runCatching {
            process.waitFor(timeoutMillis.coerceIn(500L, 30_000L), TimeUnit.MILLISECONDS)
        }.getOrDefault(false)
        if (!finished) {
            runCatching { process.destroy() }
            if (!runCatching { process.waitFor(250L, TimeUnit.MILLISECONDS) }.getOrDefault(false)) {
                runCatching { process.destroyForcibly() }
            }
        }
        runCatching { stdout.get(1, TimeUnit.SECONDS) }
        runCatching { stderr.get(1, TimeUnit.SECONDS) }
        if (writer != null) runCatching { writer.get(1, TimeUnit.SECONDS) }
        callback.onComplete(
            if (finished) runCatching { process.exitValue() }.getOrDefault(-1) else -2,
            !finished,
            stdoutTruncated[0] || stderrTruncated[0],
        )
    }

    companion object {
        @JvmStatic
        fun main(arguments: Array<String>) {
            // Dhizuku 以普通进程方式加载 UserService；Shizuku 直接构造实例。
        }
    }
}

private fun InputStream.copyTo(
    callback: IPrivilegedShellCallback,
    streamId: Int,
    limit: Int,
    truncated: BooleanArray,
) {
    val buffer = ByteArray(8 * 1024)
    var sent = 0
    while (true) {
        val read = read(buffer)
        if (read < 0) return
        val remaining = limit - sent
        if (remaining > 0) {
            val count = read.coerceAtMost(remaining)
            callback.onOutput(streamId, buffer.copyOf(count), count)
            sent += count
        }
        if (read > remaining) truncated[0] = true
    }
}
