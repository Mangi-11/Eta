package io.github.mangi.eta.agent.magpie

import android.content.Context
import android.os.Build
import io.github.mangi.eta.agent.terminal.LinuxDistribution
import io.github.mangi.eta.agent.terminal.LinuxExecutionBackend
import io.github.mangi.eta.agent.terminal.TerminalEnvironment
import io.github.mangi.eta.agent.terminal.linux.AlpineEnvironmentPaths
import io.github.mangi.eta.agent.terminal.linux.AndroidBusyBox
import io.github.mangi.eta.agent.terminal.linux.InstallerShellRunner
import io.github.mangi.eta.agent.terminal.linux.LinuxEnvironmentPaths
import io.github.mangi.eta.agent.terminal.linux.LinuxLaunchDiagnostics
import io.github.mangi.eta.agent.terminal.linux.VerifiedArtifactDownloader
import io.github.mangi.eta.agent.terminal.shellQuote
import io.github.mangi.eta.agent.terminal.terminalEnvironment
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import java.io.File
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

internal enum class MagpieInstallStage {
    CHECKING,
    RESOLVING,
    DOWNLOADING,
    ACTIVATING,
    VERIFYING,
    COMPLETE,
}

internal data class MagpieInstallProgress(
    val stage: MagpieInstallStage,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val version: String? = null,
)

internal sealed interface MagpieInstallResult {
    data object EnvironmentNotReady : MagpieInstallResult
    data class UnsupportedAbi(val abi: String) : MagpieInstallResult
    data class InsufficientSpace(val requiredBytes: Long, val availableBytes: Long) : MagpieInstallResult
    data class Installed(val version: String) : MagpieInstallResult
    data class Failed(val stage: MagpieInstallStage) : MagpieInstallResult
}

internal data class MagpieInstallStatus(
    val installed: Boolean,
    val version: String? = null,
)

/**
 * 在 Eta 既有 Linux 环境（PRoot 与 chroot 双后端）内按需原子安装、升级与卸载 Magpie。
 *
 * 二进制落盘于 rootfs 内 `/opt/eta/magpie/current/magpie`，用户配置持久化在 `/workspace/.magpie`，
 * 通过 `/usr/local/bin/magpie` 包装脚本统一环境变量，确保 UI 托管服务与终端 CLI 共享同一配置目录。
 */
internal class MagpieInstaller(
    private val context: Context,
    private val distribution: LinuxDistribution,
    private val artifactDownloader: VerifiedArtifactDownloader = VerifiedArtifactDownloader(),
    private val releaseFetcher: suspend () -> Result<MagpieReleaseInfo> = { MagpieReleaseResolver.fetchLatest() },
) {
    private val rootfs: File = LinuxEnvironmentPaths.rootfsDir(context, distribution)

    fun status(): MagpieInstallStatus = readInstallStatus(rootfs)

    suspend fun installOrUpdate(
        onProgress: suspend (MagpieInstallProgress) -> Unit = {},
    ): MagpieInstallResult {
        installMutex.lock()
        return try {
            installLocked(onProgress)
        } finally {
            installMutex.unlock()
        }
    }

    suspend fun uninstall(): Boolean {
        installMutex.lock()
        return try {
            withContext(Dispatchers.IO) {
                uninstallLocked()
            }
        } finally {
            installMutex.unlock()
        }
    }

    private suspend fun installLocked(
        onProgress: suspend (MagpieInstallProgress) -> Unit,
    ): MagpieInstallResult = withContext(Dispatchers.IO) {
        onProgress(MagpieInstallProgress(MagpieInstallStage.CHECKING))
        val abis = Build.SUPPORTED_ABIS.toList()
        if (REQUIRED_ABI !in abis) {
            return@withContext MagpieInstallResult.UnsupportedAbi(abis.firstOrNull().orEmpty())
        }
        if (!AlpineEnvironmentPaths.commonToolsReady(rootfs.absolutePath)) {
            return@withContext MagpieInstallResult.EnvironmentNotReady
        }
        val availableBytes = rootfs.parentFile?.usableSpace ?: context.filesDir.usableSpace
        if (availableBytes < MIN_AVAILABLE_BYTES) {
            return@withContext MagpieInstallResult.InsufficientSpace(
                requiredBytes = MIN_AVAILABLE_BYTES,
                availableBytes = availableBytes,
            )
        }

        coroutineContext.ensureActive()
        onProgress(MagpieInstallProgress(MagpieInstallStage.RESOLVING))
        val release = releaseFetcher().getOrElse {
            return@withContext MagpieInstallResult.Failed(MagpieInstallStage.RESOLVING)
        }

        coroutineContext.ensureActive()
        val downloadTarget = File(AlpineEnvironmentPaths.artifactDir(context), release.artifact.fileName)
        onProgress(
            MagpieInstallProgress(
                stage = MagpieInstallStage.DOWNLOADING,
                totalBytes = release.artifact.sizeBytes,
                version = release.version,
            ),
        )
        val downloaded = try {
            artifactDownloader.download(release.artifact, downloadTarget) { downloadedBytes, totalBytes ->
                onProgress(
                    MagpieInstallProgress(
                        stage = MagpieInstallStage.DOWNLOADING,
                        downloadedBytes = downloadedBytes,
                        totalBytes = totalBytes,
                        version = release.version,
                    ),
                )
            }
        } catch (cancelled: CancellationException) {
            downloadTarget.delete()
            throw cancelled
        }
        if (!downloaded) {
            downloadTarget.delete()
            return@withContext MagpieInstallResult.Failed(MagpieInstallStage.DOWNLOADING)
        }

        try {
            coroutineContext.ensureActive()
            onProgress(MagpieInstallProgress(MagpieInstallStage.ACTIVATING, version = release.version))
            if (!activateBinary(downloadTarget)) {
                return@withContext MagpieInstallResult.Failed(MagpieInstallStage.ACTIVATING)
            }

            coroutineContext.ensureActive()
            onProgress(MagpieInstallProgress(MagpieInstallStage.VERIFYING, version = release.version))
            if (!verifyAndMark(release.version)) {
                rollbackBinary()
                return@withContext MagpieInstallResult.Failed(MagpieInstallStage.VERIFYING)
            }

            cleanupPrevious()
            onProgress(MagpieInstallProgress(MagpieInstallStage.COMPLETE, version = release.version))
            MagpieInstallResult.Installed(release.version)
        } finally {
            downloadTarget.delete()
        }
    }

    private suspend fun activateBinary(downloadedFile: File): Boolean {
        if (LinuxEnvironmentPaths.backendOf(rootfs.absolutePath) == LinuxExecutionBackend.PROOT) {
            return activateRootless(downloadedFile)
        }
        val magpieRoot = File(rootfs, "opt/eta/magpie")
        val currentDir = File(magpieRoot, "current")
        val installingDir = File(magpieRoot, "current.installing")
        val previousDir = File(magpieRoot, "previous")
        val cliWrapperFile = File(rootfs, "usr/local/bin/magpie")
        val serveWrapperFile = File(rootfs, "usr/local/bin/magpie-gateway-serve")
        val command = """
            ${AndroidBusyBox.discoveryScript()}
            [ -n "${'$'}eta_busybox" ] || exit 127
            "${'$'}eta_busybox" mkdir -p ${shellQuote(magpieRoot.absolutePath)} ${shellQuote(File(rootfs, "usr/local/bin").absolutePath)} || exit 70
            "${'$'}eta_busybox" rm -rf ${shellQuote(installingDir.absolutePath)} ${shellQuote(previousDir.absolutePath)}
            "${'$'}eta_busybox" mkdir -p ${shellQuote(installingDir.absolutePath)} || exit 71
            "${'$'}eta_busybox" cp ${shellQuote(downloadedFile.absolutePath)} ${shellQuote(File(installingDir, "magpie").absolutePath)} || exit 72
            "${'$'}eta_busybox" chmod 0755 ${shellQuote(File(installingDir, "magpie").absolutePath)} || exit 73
            if [ -d ${shellQuote(currentDir.absolutePath)} ]; then
              "${'$'}eta_busybox" mv ${shellQuote(currentDir.absolutePath)} ${shellQuote(previousDir.absolutePath)} || exit 74
            fi
            if ! "${'$'}eta_busybox" mv ${shellQuote(installingDir.absolutePath)} ${shellQuote(currentDir.absolutePath)}; then
              if [ -d ${shellQuote(previousDir.absolutePath)} ]; then
                "${'$'}eta_busybox" mv ${shellQuote(previousDir.absolutePath)} ${shellQuote(currentDir.absolutePath)} || true
              fi
              exit 75
            fi
            printf %s ${shellQuote(cliWrapperScript())} > ${shellQuote(cliWrapperFile.absolutePath)} || exit 76
            printf %s ${shellQuote(serveWrapperScript())} > ${shellQuote(serveWrapperFile.absolutePath)} || exit 76
            "${'$'}eta_busybox" chmod 0755 ${shellQuote(cliWrapperFile.absolutePath)} ${shellQuote(serveWrapperFile.absolutePath)} || exit 77
        """.trimIndent()
        val result = InstallerShellRunner.run(
            command = command,
            timeoutSeconds = 120,
            environment = TerminalEnvironment.ANDROID,
        )
        AndroidAgentLogger.info(
            "Magpie installer action=activate backend=chroot outcome=${if (result.exitCode == 0) "succeeded" else "failed"} " +
                "exitCode=${result.exitCode}",
        )
        return result.exitCode == 0
    }

    private fun activateRootless(downloadedFile: File): Boolean = try {
        val magpieRoot = File(rootfs, "opt/eta/magpie")
        val currentDir = File(magpieRoot, "current")
        val installingDir = File(magpieRoot, "current.installing")
        val previousDir = File(magpieRoot, "previous")
        installingDir.deleteRecursively()
        previousDir.deleteRecursively()
        check(installingDir.mkdirs())
        val targetBin = File(installingDir, "magpie")
        downloadedFile.copyTo(targetBin, overwrite = true)
        check(targetBin.setExecutable(true, false))
        if (currentDir.exists()) {
            check(currentDir.renameTo(previousDir))
        }
        if (!installingDir.renameTo(currentDir)) {
            if (previousDir.exists()) previousDir.renameTo(currentDir)
            error("rename_failed")
        }
        val localBin = File(rootfs, "usr/local/bin").apply { check(mkdirs() || isDirectory) }
        File(localBin, "magpie").apply {
            writeText(cliWrapperScript())
            check(setExecutable(true, false))
        }
        File(localBin, "magpie-gateway-serve").apply {
            writeText(serveWrapperScript())
            check(setExecutable(true, false))
        }
        true
    } catch (throwable: Throwable) {
        AndroidAgentLogger.warn(
            "Magpie installer action=activate backend=proot outcome=failed errorType=${throwable.safeLogType()}",
        )
        false
    }

    private suspend fun verifyAndMark(version: String): Boolean {
        val verifyResult = InstallerShellRunner.run(
            command = "$CLI_WRAPPER_PATH --version",
            timeoutSeconds = 20,
            environment = distribution.terminalEnvironment,
            linuxRootfsPath = rootfs.absolutePath,
        )
        val launchFailure = LinuxLaunchDiagnostics.extractFailureTag(verifyResult.exitCode, verifyResult.output)
        AndroidAgentLogger.info(
            "Magpie installer action=verify distribution=${distribution.wireName} " +
                "outcome=${if (verifyResult.exitCode == 0) "succeeded" else "failed"} " +
                "exitCode=${verifyResult.exitCode}" +
                (launchFailure?.let { " failure=$it" }.orEmpty()),
        )
        if (verifyResult.exitCode != 0) return false
        return writeMarker(version)
    }

    private suspend fun writeMarker(version: String): Boolean {
        val content = markerContent(version)
        val markerFile = File(rootfs, AlpineEnvironmentPaths.MAGPIE_MARKER)
        if (LinuxEnvironmentPaths.backendOf(rootfs.absolutePath) == LinuxExecutionBackend.PROOT) {
            return runCatching {
                markerFile.writeText(content)
                true
            }.getOrDefault(false)
        }
        val command = """
            ${AndroidBusyBox.discoveryScript()}
            [ -n "${'$'}eta_busybox" ] || exit 127
            printf %s ${shellQuote(content)} > ${shellQuote(markerFile.absolutePath)} || exit 78
            "${'$'}eta_busybox" chmod 0644 ${shellQuote(markerFile.absolutePath)} || exit 79
        """.trimIndent()
        return InstallerShellRunner.run(
            command = command,
            timeoutSeconds = 30,
            environment = TerminalEnvironment.ANDROID,
        ).exitCode == 0
    }

    private suspend fun rollbackBinary() {
        val magpieRoot = File(rootfs, "opt/eta/magpie")
        val currentDir = File(magpieRoot, "current")
        val previousDir = File(magpieRoot, "previous")
        if (LinuxEnvironmentPaths.backendOf(rootfs.absolutePath) == LinuxExecutionBackend.PROOT) {
            try {
                currentDir.deleteRecursively()
                if (previousDir.exists()) previousDir.renameTo(currentDir)
            } catch (_: Throwable) {
                // 回滚尽最大努力执行，避免掩盖原始安装失败。
            }
            return
        }
        val command = """
            ${AndroidBusyBox.discoveryScript()}
            [ -n "${'$'}eta_busybox" ] || exit 0
            "${'$'}eta_busybox" rm -rf ${shellQuote(currentDir.absolutePath)}
            if [ -d ${shellQuote(previousDir.absolutePath)} ]; then
              "${'$'}eta_busybox" mv ${shellQuote(previousDir.absolutePath)} ${shellQuote(currentDir.absolutePath)} || true
            fi
        """.trimIndent()
        InstallerShellRunner.run(
            command = command,
            timeoutSeconds = 30,
            environment = TerminalEnvironment.ANDROID,
        )
    }

    private suspend fun cleanupPrevious() {
        val previousDir = File(rootfs, "opt/eta/magpie/previous")
        if (LinuxEnvironmentPaths.backendOf(rootfs.absolutePath) == LinuxExecutionBackend.PROOT) {
            try {
                previousDir.deleteRecursively()
            } catch (_: Throwable) {
                // 旧版本清理失败不影响已验证生效的新版本。
            }
            return
        }
        val command = """
            ${AndroidBusyBox.discoveryScript()}
            [ -n "${'$'}eta_busybox" ] || exit 0
            "${'$'}eta_busybox" rm -rf ${shellQuote(previousDir.absolutePath)}
        """.trimIndent()
        InstallerShellRunner.run(
            command = command,
            timeoutSeconds = 30,
            environment = TerminalEnvironment.ANDROID,
        )
    }

    private suspend fun uninstallLocked(): Boolean {
        val magpieRoot = File(rootfs, "opt/eta/magpie")
        val cliWrapper = File(rootfs, "usr/local/bin/magpie")
        val serveWrapper = File(rootfs, "usr/local/bin/magpie-gateway-serve")
        val marker = File(rootfs, AlpineEnvironmentPaths.MAGPIE_MARKER)
        if (LinuxEnvironmentPaths.backendOf(rootfs.absolutePath) == LinuxExecutionBackend.PROOT) {
            return runCatching {
                magpieRoot.deleteRecursively()
                cliWrapper.delete()
                serveWrapper.delete()
                marker.delete()
                true
            }.getOrDefault(false)
        }
        val command = """
            ${AndroidBusyBox.discoveryScript()}
            [ -n "${'$'}eta_busybox" ] || exit 127
            "${'$'}eta_busybox" rm -rf ${shellQuote(magpieRoot.absolutePath)} \
              ${shellQuote(cliWrapper.absolutePath)} \
              ${shellQuote(serveWrapper.absolutePath)} \
              ${shellQuote(marker.absolutePath)}
        """.trimIndent()
        return InstallerShellRunner.run(
            command = command,
            timeoutSeconds = 60,
            environment = TerminalEnvironment.ANDROID,
        ).exitCode == 0
    }

    companion object {
        const val REQUIRED_ABI = "arm64-v8a"
        const val CONFIG_DIR_IN_LINUX = "/workspace/.magpie"
        const val WEB_KEY_FILE_IN_LINUX = "/workspace/.magpie/.web-key"
        const val CLI_WRAPPER_PATH = "/usr/local/bin/magpie"
        const val SERVE_WRAPPER_PATH = "/usr/local/bin/magpie-gateway-serve"
        const val GATEWAY_HOST = "127.0.0.1"
        const val GATEWAY_PORT = 3425
        const val WEB_PORT = 3430

        private const val MIN_AVAILABLE_BYTES = 250L * 1024L * 1024L
        private val installMutex = Mutex()

        internal fun readInstallStatus(rootfs: File): MagpieInstallStatus {
            val marker = File(rootfs, AlpineEnvironmentPaths.MAGPIE_MARKER)
            if (!marker.isFile) return MagpieInstallStatus(installed = false)
            return runCatching {
                var revisionOk = false
                var version: String? = null
                marker.useLines { lines ->
                    lines.forEach { raw ->
                        val line = raw.trim()
                        if (line == "profile=${AlpineEnvironmentPaths.MAGPIE_REVISION}") {
                            revisionOk = true
                        } else if (line.startsWith("version=")) {
                            version = line.removePrefix("version=").trim().takeIf { it.isNotBlank() }
                        }
                    }
                }
                MagpieInstallStatus(installed = revisionOk, version = if (revisionOk) version else null)
            }.getOrDefault(MagpieInstallStatus(installed = false))
        }

        internal fun markerContent(version: String): String =
            "profile=${AlpineEnvironmentPaths.MAGPIE_REVISION}\nversion=${version.trim()}\n"

        internal fun cliWrapperScript(): String = """
            #!/bin/sh
            export XDG_CONFIG_HOME=$CONFIG_DIR_IN_LINUX
            export MAGPIE_NO_KEYCHAIN=1
            exec /opt/eta/magpie/current/magpie "${'$'}@"
        """.trimIndent() + "\n"

        internal fun serveWrapperScript(): String = """
            #!/bin/sh
            export XDG_CONFIG_HOME=$CONFIG_DIR_IN_LINUX
            export MAGPIE_NO_KEYCHAIN=1
            export MAGPIE_ADDR=$GATEWAY_HOST:$GATEWAY_PORT
            if [ -r $WEB_KEY_FILE_IN_LINUX ]; then
              IFS= read -r MAGPIE_WEB_KEY < $WEB_KEY_FILE_IN_LINUX || true
              export MAGPIE_WEB_KEY
            fi
            exec /opt/eta/magpie/current/magpie serve --web=$GATEWAY_HOST:$WEB_PORT "${'$'}@"
        """.trimIndent() + "\n"
    }
}
