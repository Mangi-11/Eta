package io.github.mangi.eta.agent.terminal

import java.io.File
import java.util.Locale

/**
 * 面向界面的目录浏览与创建。Linux 侧在环境内按 guest 语义执行（含 /workspace 与共享文件夹挂载），
 * 不读取宿主 rootfs 目录，否则 chroot 下只能看到挂载前的空目录。所有方法同步阻塞，调用方负责切到 IO。
 */
internal class TerminalDirectoryBrowser(
    private val executionContext: TerminalExecutionContext,
    private val rootAvailable: () -> Boolean = { TerminalRuntime.rootAvailable },
    private val supervisor: ShellProcessSupervisor = ShellProcessSupervisor(rootAvailable = rootAvailable),
) : AutoCloseable {
    sealed interface Listing {
        data class Success(val path: String, val directories: List<String>) : Listing
        data class Failure(val reason: Reason) : Listing
    }

    enum class Reason {
        LINUX_NOT_READY,
        ROOT_REQUIRED,
        UNREADABLE,
    }

    fun list(environment: TerminalEnvironment, path: String): Listing {
        val normalized = normalizeDirectory(path) ?: return Listing.Failure(Reason.UNREADABLE)
        val identity = identityFor(environment)
        preflight(environment, identity)?.let { return Listing.Failure(it) }
        if (!environment.isLinux && identity == "user") {
            val children = File(normalized).listFiles() ?: return Listing.Failure(Reason.UNREADABLE)
            return Listing.Success(normalized, children.filter { it.isDirectory }.map { it.name }.visibleSorted())
        }
        val script = "cd ${shellQuote(normalized)} 2>/dev/null || exit $EXIT_UNREADABLE\n" +
            "for d in *; do [ -d \"\$d\" ] && printf '%s\\n' \"\$d\"; done\nexit 0"
        val result = run(environment, identity, script)
        if (result.exitCode != 0) return Listing.Failure(Reason.UNREADABLE)
        return Listing.Success(normalized, result.output.decodeToString().lines().visibleSorted())
    }

    /** 目录已存在或创建成功时返回 true；Linux 环境未就绪时退回宿主侧对应目录创建。 */
    fun ensureDirectory(environment: TerminalEnvironment, path: String): Boolean {
        val normalized = normalizeDirectory(path) ?: return false
        val identity = identityFor(environment)
        if (preflight(environment, identity) == null) {
            if (!environment.isLinux && identity == "user") {
                val directory = File(normalized)
                return directory.isDirectory || directory.mkdirs()
            }
            if (run(environment, identity, "mkdir -p ${shellQuote(normalized)}").exitCode == 0) return true
        }
        if (!environment.isLinux) return false
        val hostPath = executionContext.androidPathOf(normalized) ?: return false
        return ensureDirectory(TerminalEnvironment.ANDROID, hostPath)
    }

    override fun close() {
        supervisor.beginClosing()
    }

    private fun identityFor(environment: TerminalEnvironment): String =
        executionContext.identityFor(environment, rootAvailable())

    private fun preflight(environment: TerminalEnvironment, identity: String): Reason? = when {
        environment.isLinux && !executionContext.linuxReady -> Reason.LINUX_NOT_READY
        identity == "root" && !rootAvailable() -> Reason.ROOT_REQUIRED
        else -> null
    }

    private fun run(environment: TerminalEnvironment, identity: String, script: String): OneShotShellResult =
        if (environment.isLinux) {
            runOneShotShell(
                processSupervisor = supervisor,
                identity = identity,
                command = script,
                timeoutSeconds = TIMEOUT_SECONDS,
                environment = executionContext.linuxEnvironment,
                linuxRootfsPath = executionContext.linuxRootfsPath,
                linuxSharedMounts = executionContext.sharedMounts,
                maxOutputBytes = MAX_OUTPUT_BYTES,
            )
        } else {
            runOneShotShell(
                processSupervisor = supervisor,
                identity = identity,
                command = script,
                timeoutSeconds = TIMEOUT_SECONDS,
                maxOutputBytes = MAX_OUTPUT_BYTES,
            )
        }

    private fun List<String>.visibleSorted(): List<String> =
        filter { it.isNotBlank() && !it.startsWith(".") }.sortedBy { it.lowercase(Locale.ROOT) }

    companion object {
        private const val EXIT_UNREADABLE = 42
        private const val TIMEOUT_SECONDS = 15L
        private const val MAX_OUTPUT_BYTES = 256 * 1024

        /** 词法归一化绝对目录；根目录 `/` 合法。 */
        fun normalizeDirectory(raw: String): String? {
            val trimmed = raw.trim()
            if (!trimmed.startsWith("/") || trimmed.any { it == '\u0000' || it == '\n' || it == '\r' }) return null
            val segments = mutableListOf<String>()
            trimmed.split('/').forEach { segment ->
                when (segment) {
                    "", "." -> Unit
                    ".." -> if (segments.isNotEmpty()) segments.removeAt(segments.lastIndex)
                    else -> segments += segment
                }
            }
            return "/" + segments.joinToString("/")
        }

        fun parentOf(path: String): String? =
            if (path == "/") null else path.substringBeforeLast('/').ifEmpty { "/" }
    }
}
