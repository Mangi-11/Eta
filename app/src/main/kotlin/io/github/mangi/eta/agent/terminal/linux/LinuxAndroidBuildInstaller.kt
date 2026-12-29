package io.github.mangi.eta.agent.terminal.linux

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import io.github.mangi.eta.agent.terminal.LinuxDistribution
import io.github.mangi.eta.agent.terminal.LinuxExecutionBackend
import io.github.mangi.eta.agent.terminal.TerminalEnvironment
import io.github.mangi.eta.agent.terminal.shellQuote
import io.github.mangi.eta.agent.terminal.terminalEnvironment
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import java.io.File
import java.nio.file.Files
import java.nio.file.Paths
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

internal enum class AndroidBuildInstallStage {
    CHECKING,
    DOWNLOADING,
    INSTALLING_JAVA,
    ACTIVATING,
    INSTALLING_SDK,
    VERIFYING,
    COMPLETE,
}

internal data class AndroidBuildInstallProgress(
    val stage: AndroidBuildInstallStage,
    val artifactName: String? = null,
    val downloadedBytes: Long = 0,
    val totalBytes: Long = 0,
)

internal sealed interface AndroidBuildInstallResult {
    data object AlreadyReady : AndroidBuildInstallResult
    data object UnsupportedDistribution : AndroidBuildInstallResult
    data class UnsupportedAbi(val abi: String) : AndroidBuildInstallResult
    data object EnvironmentNotReady : AndroidBuildInstallResult
    data class InsufficientSpace(val requiredBytes: Long, val availableBytes: Long) : AndroidBuildInstallResult
    data object Installed : AndroidBuildInstallResult
    data class Failed(val stage: AndroidBuildInstallStage) : AndroidBuildInstallResult
}

internal fun linuxAndroidBuildReady(rootfs: File): Boolean {
    val marker = File(rootfs, AlpineEnvironmentPaths.ANDROID_BUILD_MARKER)
    if (!marker.isFile) return false
    return marker.useLines { lines ->
        lines.any { line -> line.trim() == "profile=${AlpineEnvironmentPaths.ANDROID_BUILD_REVISION}" }
    }
}

/**
 * 为 Debian ARM64 环境安装 OpenJDK 25、官方 Android CLI 与最小 Android SDK，
 * 并写入面向手机构建的环境变量与 Gradle 默认参数（不依赖旧版 AGP 补丁）。
 */
internal class LinuxAndroidBuildInstaller(
    private val context: Context,
    private val distribution: LinuxDistribution,
    private val artifactDownloader: VerifiedArtifactDownloader = VerifiedArtifactDownloader(),
) {
    private val rootfs = LinuxEnvironmentPaths.rootfsDir(context, distribution)

    fun isReady(): Boolean = distribution == LinuxDistribution.DEBIAN && linuxAndroidBuildReady(rootfs)

    suspend fun install(
        onProgress: suspend (AndroidBuildInstallProgress) -> Unit = {},
    ): AndroidBuildInstallResult {
        installMutex.lock()
        return try {
            installLocked(onProgress)
        } finally {
            installMutex.unlock()
        }
    }

    private suspend fun installLocked(
        onProgress: suspend (AndroidBuildInstallProgress) -> Unit,
    ): AndroidBuildInstallResult = withContext(Dispatchers.IO) {
        if (distribution != LinuxDistribution.DEBIAN) {
            return@withContext AndroidBuildInstallResult.UnsupportedDistribution
        }
        val abis = Build.SUPPORTED_ABIS.toList()
        val artifacts = artifactsFor(distribution, abis)
            ?: return@withContext AndroidBuildInstallResult.UnsupportedAbi(
                abis.firstOrNull().orEmpty().ifBlank { "unknown" },
            )
        if (isReady()) return@withContext AndroidBuildInstallResult.AlreadyReady
        onProgress(AndroidBuildInstallProgress(AndroidBuildInstallStage.CHECKING))
        if (!LinuxEnvironmentPaths.rootfsReady(rootfs.absolutePath) ||
            !File(rootfs, AlpineEnvironmentPaths.COMMON_TOOLS_MARKER).isFile
        ) {
            return@withContext AndroidBuildInstallResult.EnvironmentNotReady
        }
        val availableBytes = rootfs.parentFile?.usableSpace ?: context.filesDir.usableSpace
        if (availableBytes < MIN_AVAILABLE_BYTES) {
            return@withContext AndroidBuildInstallResult.InsufficientSpace(
                requiredBytes = MIN_AVAILABLE_BYTES,
                availableBytes = availableBytes,
            )
        }

        val downloadedArtifacts = linkedMapOf<VerifiedArtifact, File>()
        for (artifact in artifacts) {
            coroutineContext.ensureActive()
            val target = File(AlpineEnvironmentPaths.artifactDir(context), artifact.fileName)
            onProgress(
                AndroidBuildInstallProgress(
                    stage = AndroidBuildInstallStage.DOWNLOADING,
                    artifactName = artifact.id,
                    totalBytes = artifact.sizeBytes,
                ),
            )
            val downloaded = artifactDownloader.download(artifact, target) { downloadedBytes, totalBytes ->
                onProgress(
                    AndroidBuildInstallProgress(
                        stage = AndroidBuildInstallStage.DOWNLOADING,
                        artifactName = artifact.id,
                        downloadedBytes = downloadedBytes,
                        totalBytes = totalBytes,
                    ),
                )
            }
            if (!downloaded) {
                return@withContext AndroidBuildInstallResult.Failed(AndroidBuildInstallStage.DOWNLOADING)
            }
            downloadedArtifacts[artifact] = target
        }

        coroutineContext.ensureActive()
        onProgress(AndroidBuildInstallProgress(AndroidBuildInstallStage.INSTALLING_JAVA))
        if (!installJava(rootfs)) {
            return@withContext AndroidBuildInstallResult.Failed(AndroidBuildInstallStage.INSTALLING_JAVA)
        }

        coroutineContext.ensureActive()
        onProgress(AndroidBuildInstallProgress(AndroidBuildInstallStage.ACTIVATING))
        val staging = AlpineEnvironmentPaths.profileStagingDir(context, PROFILE_ID)
        if (!prepareStaging(staging, downloadedArtifacts) || !activateStaging(rootfs, staging)) {
            staging.deleteRecursively()
            return@withContext AndroidBuildInstallResult.Failed(AndroidBuildInstallStage.ACTIVATING)
        }

        coroutineContext.ensureActive()
        onProgress(AndroidBuildInstallProgress(AndroidBuildInstallStage.INSTALLING_SDK))
        if (!installSdkAndConfigure(rootfs)) {
            rollback(rootfs)
            return@withContext AndroidBuildInstallResult.Failed(AndroidBuildInstallStage.INSTALLING_SDK)
        }

        coroutineContext.ensureActive()
        onProgress(AndroidBuildInstallProgress(AndroidBuildInstallStage.VERIFYING))
        if (!verifyAndMark(rootfs)) {
            rollback(rootfs)
            return@withContext AndroidBuildInstallResult.Failed(AndroidBuildInstallStage.VERIFYING)
        }

        cleanupAfterSuccess(rootfs, downloadedArtifacts.values)
        onProgress(AndroidBuildInstallProgress(AndroidBuildInstallStage.COMPLETE))
        AndroidBuildInstallResult.Installed
    }

    private fun prepareStaging(
        staging: File,
        artifacts: Map<VerifiedArtifact, File>,
    ): Boolean = try {
        staging.deleteRecursively()
        val binDir = File(staging, "bin").apply { check(mkdirs()) }
        artifacts.getValue(ANDROID_CLI_LAUNCHER_ARTIFACT)
            .copyTo(File(binDir, "android-launcher"), overwrite = true)
        File(binDir, "android").writeText(ANDROID_CLI_WRAPPER)
        artifacts.getValue(ANDROID_CLI_RUNTIME_ARTIFACT)
            .copyTo(File(staging, "android-cli"), overwrite = true)
        true
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (throwable: Throwable) {
        AndroidAgentLogger.warn(
            "Android build profile action=prepare outcome=failed errorType=${throwable.safeLogType()}",
        )
        staging.deleteRecursively()
        false
    }

    private suspend fun installJava(rootfs: File): Boolean {
        val result = InstallerShellRunner.run(
            command = linuxApkJavaInstallCommand(LinuxDistribution.DEBIAN),
            timeoutSeconds = INSTALL_TIMEOUT_SECONDS,
            environment = LinuxDistribution.DEBIAN.terminalEnvironment,
            linuxRootfsPath = rootfs.absolutePath,
        )
        val launchFailure = LinuxLaunchDiagnostics.extractFailureTag(result.exitCode, result.output)
        AndroidAgentLogger.info(
            "Android build profile action=install_java " +
                "outcome=${if (result.exitCode == 0) "succeeded" else "failed"} " +
                "exitCode=${result.exitCode} outputChars=${result.output.length}" +
                (launchFailure?.let { " failure=$it" }.orEmpty()),
        )
        return result.exitCode == 0
    }

    private suspend fun activateStaging(rootfs: File, staging: File): Boolean {
        if (LinuxEnvironmentPaths.backendOf(rootfs.absolutePath) == LinuxExecutionBackend.PROOT) {
            return activateRootless(rootfs, staging)
        }
        val profileRoot = File(rootfs, "opt/eta/android-build")
        val current = File(profileRoot, "current")
        val installing = File(profileRoot, "current.installing")
        val previous = File(profileRoot, "previous")
        val cliCacheBin = File(rootfs, "root/.android/bin")
        val cliCacheBinary = File(cliCacheBin, "android-cli")
        val localBin = File(rootfs, "usr/local/bin")
        val command = """
            ${AndroidBusyBox.discoveryScript()}
            [ -n "${'$'}eta_busybox" ] || exit 127
            "${'$'}eta_busybox" mkdir -p ${shellQuote(profileRoot.absolutePath)} ${shellQuote(cliCacheBin.absolutePath)} ${shellQuote(localBin.absolutePath)} || exit 70
            "${'$'}eta_busybox" rm -rf ${shellQuote(installing.absolutePath)} ${shellQuote(previous.absolutePath)}
            "${'$'}eta_busybox" mv ${shellQuote(staging.absolutePath)} ${shellQuote(installing.absolutePath)} || exit 71
            "${'$'}eta_busybox" chmod 0755 \
              ${shellQuote(File(installing, "bin/android-launcher").absolutePath)} \
              ${shellQuote(File(installing, "bin/android").absolutePath)} \
              ${shellQuote(File(installing, "android-cli").absolutePath)} || exit 72
            "${'$'}eta_busybox" mv ${shellQuote(File(installing, "android-cli").absolutePath)} \
              ${shellQuote(cliCacheBinary.absolutePath)} || exit 73
            eta_link_commands() {
              "${'$'}eta_busybox" rm -f ${shellQuote(File(localBin, "android").absolutePath)}
              "${'$'}eta_busybox" ln -s ../../../opt/eta/android-build/current/bin/android \
                ${shellQuote(File(localBin, "android").absolutePath)} || return 1
            }
            eta_restore_previous() {
              "${'$'}eta_busybox" rm -rf ${shellQuote(current.absolutePath)}
              if [ -d ${shellQuote(previous.absolutePath)} ]; then
                "${'$'}eta_busybox" mv ${shellQuote(previous.absolutePath)} ${shellQuote(current.absolutePath)}
                eta_link_commands || true
              else
                "${'$'}eta_busybox" rm -f ${shellQuote(File(localBin, "android").absolutePath)}
              fi
            }
            if [ -d ${shellQuote(current.absolutePath)} ]; then
              "${'$'}eta_busybox" mv ${shellQuote(current.absolutePath)} ${shellQuote(previous.absolutePath)} || exit 74
            fi
            "${'$'}eta_busybox" mv ${shellQuote(installing.absolutePath)} ${shellQuote(current.absolutePath)} || {
              eta_restore_previous
              exit 75
            }
            eta_link_commands || {
              eta_restore_previous
              exit 76
            }
            "${'$'}eta_busybox" rm -f ${shellQuote(File(rootfs, AlpineEnvironmentPaths.ANDROID_BUILD_MARKER).absolutePath)}
        """.trimIndent()
        val result = InstallerShellRunner.run(
            command = command,
            timeoutSeconds = 60,
            environment = TerminalEnvironment.ANDROID,
        )
        AndroidAgentLogger.info(
            "Android build profile action=activate " +
                "outcome=${if (result.exitCode == 0) "succeeded" else "failed"} exitCode=${result.exitCode}",
        )
        return result.exitCode == 0
    }

    private fun activateRootless(rootfs: File, staging: File): Boolean {
        val profileRoot = File(rootfs, "opt/eta/android-build").apply { mkdirs() }
        val current = File(profileRoot, "current")
        val previous = File(profileRoot, "previous")
        val cliCacheBin = File(rootfs, "root/.android/bin").apply { mkdirs() }
        val cliCacheBinary = File(cliCacheBin, "android-cli")
        val localBin = File(rootfs, "usr/local/bin").apply { mkdirs() }
        if (previous.exists() && !previous.deleteRecursively()) return false
        if (current.exists() && !current.renameTo(previous)) return false
        try {
            val stagedCli = File(staging, "android-cli")
            check(stagedCli.setExecutable(true, false))
            if (cliCacheBinary.exists()) check(cliCacheBinary.delete())
            if (!stagedCli.renameTo(cliCacheBinary)) {
                stagedCli.copyTo(cliCacheBinary, overwrite = true)
                stagedCli.delete()
            }
            check(cliCacheBinary.setExecutable(true, false))
            if (!staging.renameTo(current)) throw java.io.IOException("无法激活 Android 构建工具目录")
            listOf("bin/android-launcher", "bin/android").forEach {
                if (!File(current, it).setExecutable(true, false)) throw java.io.IOException("无法设置工具权限")
            }
            val linkPath = File(localBin, "android").toPath()
            Files.deleteIfExists(linkPath)
            Files.createSymbolicLink(linkPath, Paths.get("../../../opt/eta/android-build/current/bin/android"))
            File(rootfs, AlpineEnvironmentPaths.ANDROID_BUILD_MARKER).delete()
            return true
        } catch (_: Throwable) {
            current.deleteRecursively()
            if (previous.exists()) {
                previous.renameTo(current)
            } else {
                Files.deleteIfExists(File(localBin, "android").toPath())
            }
            return false
        }
    }

    private suspend fun installSdkAndConfigure(rootfs: File): Boolean {
        val command = installSdkAndConfigureCommand(readDeviceTotalMemoryBytes())
        val result = InstallerShellRunner.run(
            command = command,
            timeoutSeconds = INSTALL_TIMEOUT_SECONDS,
            environment = LinuxDistribution.DEBIAN.terminalEnvironment,
            linuxRootfsPath = rootfs.absolutePath,
        )
        val launchFailure = LinuxLaunchDiagnostics.extractFailureTag(result.exitCode, result.output)
        AndroidAgentLogger.info(
            "Android build profile action=install_sdk " +
                "outcome=${if (result.exitCode == 0) "succeeded" else "failed"} " +
                "exitCode=${result.exitCode} outputChars=${result.output.length}" +
                (launchFailure?.let { " failure=$it" }.orEmpty()),
        )
        return result.exitCode == 0
    }

    private suspend fun verifyAndMark(rootfs: File): Boolean {
        val result = InstallerShellRunner.run(
            command = verifyAndMarkCommand(),
            timeoutSeconds = 120,
            environment = LinuxDistribution.DEBIAN.terminalEnvironment,
            linuxRootfsPath = rootfs.absolutePath,
        )
        AndroidAgentLogger.info(
            "Android build profile action=verify " +
                "outcome=${if (result.exitCode == 0) "succeeded" else "failed"} " +
                "exitCode=${result.exitCode} outputChars=${result.output.length}",
        )
        return result.exitCode == 0
    }

    private suspend fun rollback(rootfs: File) {
        val profileRoot = File(rootfs, "opt/eta/android-build")
        val current = File(profileRoot, "current")
        val previous = File(profileRoot, "previous")
        val localAndroid = File(rootfs, "usr/local/bin/android")
        if (LinuxEnvironmentPaths.backendOf(rootfs.absolutePath) == LinuxExecutionBackend.PROOT) {
            current.deleteRecursively()
            File(rootfs, AlpineEnvironmentPaths.ANDROID_BUILD_MARKER).delete()
            if (previous.exists()) {
                previous.renameTo(current)
            } else {
                Files.deleteIfExists(localAndroid.toPath())
            }
            return
        }
        val command = """
            ${AndroidBusyBox.discoveryScript()}
            [ -n "${'$'}eta_busybox" ] || exit 127
            "${'$'}eta_busybox" rm -rf ${shellQuote(current.absolutePath)}
            "${'$'}eta_busybox" rm -f ${shellQuote(File(rootfs, AlpineEnvironmentPaths.ANDROID_BUILD_MARKER).absolutePath)}
            if [ -d ${shellQuote(previous.absolutePath)} ]; then
              "${'$'}eta_busybox" mv ${shellQuote(previous.absolutePath)} ${shellQuote(current.absolutePath)}
            else
              "${'$'}eta_busybox" rm -f ${shellQuote(localAndroid.absolutePath)}
            fi
        """.trimIndent()
        InstallerShellRunner.run(command, 30, TerminalEnvironment.ANDROID)
    }

    private suspend fun cleanupAfterSuccess(rootfs: File, artifacts: Collection<File>) {
        artifacts.forEach(File::delete)
        val previous = File(rootfs, "opt/eta/android-build/previous")
        if (LinuxEnvironmentPaths.backendOf(rootfs.absolutePath) == LinuxExecutionBackend.PROOT) {
            previous.deleteRecursively()
            return
        }
        val command = """
            ${AndroidBusyBox.discoveryScript()}
            [ -n "${'$'}eta_busybox" ] || exit 127
            "${'$'}eta_busybox" rm -rf ${shellQuote(previous.absolutePath)}
        """.trimIndent()
        InstallerShellRunner.run(command, 30, TerminalEnvironment.ANDROID)
    }

    private fun readDeviceTotalMemoryBytes(): Long {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return DEFAULT_TOTAL_MEMORY_BYTES
        val info = ActivityManager.MemoryInfo()
        manager.getMemoryInfo(info)
        return info.totalMem.takeIf { it > 0L } ?: DEFAULT_TOTAL_MEMORY_BYTES
    }

    companion object {
        private const val PROFILE_ID = "android-build"
        private const val INSTALL_TIMEOUT_SECONDS = 900L
        private const val DEFAULT_TOTAL_MEMORY_BYTES = 8L * 1024L * 1024L * 1024L
        private const val FOURTEEN_GIB = 14L * 1024L * 1024L * 1024L
        private const val TEN_GIB = 10L * 1024L * 1024L * 1024L

        internal const val ANDROID_CLI_VERSION = "1.1.17205650"
        internal const val DEFAULT_SDK_PLATFORM = "platforms/android-37.2"
        internal const val DEFAULT_SDK_PLATFORM_DIR = "android-37.2"
        internal const val DEFAULT_BUILD_TOOLS = "build-tools/36.0.0"
        internal const val DEFAULT_BUILD_TOOLS_DIR = "36.0.0"
        internal const val ANDROID_SDK_ROOT = "/root/Android/Sdk"
        internal const val JAVA_25_HOME = "/usr/lib/jvm/java-25-openjdk-arm64"
        internal const val MIN_AVAILABLE_BYTES = 1536L * 1024L * 1024L

        internal const val GRADLE_MANAGED_START = "# >>> eta-android-build >>>"
        internal const val GRADLE_MANAGED_END = "# <<< eta-android-build <<<"

        private val installMutex = Mutex()

        internal val ANDROID_CLI_LAUNCHER_ARTIFACT = VerifiedArtifact(
            id = "android-cli-launcher",
            version = ANDROID_CLI_VERSION,
            fileName = "android-cli-launcher-$ANDROID_CLI_VERSION-linux_arm64",
            url = "https://dl.google.com/android/cli/$ANDROID_CLI_VERSION/linux_arm64/android",
            sha256 = "5445dc858cd1f92ffb6c1dfed8e24c99f60784f8fb9fd94992b7b93681b9149b",
            sizeBytes = 5_546_048L,
        )

        internal val ANDROID_CLI_RUNTIME_ARTIFACT = VerifiedArtifact(
            id = "android-cli",
            version = ANDROID_CLI_VERSION,
            fileName = "android-cli-$ANDROID_CLI_VERSION-linux_arm64",
            url = "https://dl.google.com/android/cli/$ANDROID_CLI_VERSION/linux_arm64/android-cli",
            sha256 = "689c8f9ea8ea8d98bd62840ae5e18268aa332ba8219b0156514828d293ae185a",
            sizeBytes = 65_230_776L,
        )

        internal val ARTIFACTS = listOf(
            ANDROID_CLI_LAUNCHER_ARTIFACT,
            ANDROID_CLI_RUNTIME_ARTIFACT,
        )

        internal fun artifactsFor(
            distribution: LinuxDistribution,
            abis: List<String>,
        ): List<VerifiedArtifact>? {
            if (distribution != LinuxDistribution.DEBIAN) return null
            if ("arm64-v8a" !in abis) return null
            return ARTIFACTS
        }

        internal val ANDROID_ENV_PROFILE_SCRIPT = """
            export ANDROID_HOME="${'$'}{ANDROID_HOME:-$ANDROID_SDK_ROOT}"
            export ANDROID_SDK_ROOT="${'$'}{ANDROID_SDK_ROOT:-${'$'}ANDROID_HOME}"
            export JAVA_HOME="${'$'}{JAVA_HOME:-$JAVA_25_HOME}"
            export GRADLE_OPTS="${'$'}{GRADLE_OPTS:--Djava.net.preferIPv4Stack=true}"
        """.trimIndent() + "\n"

        internal val ANDROID_CLI_WRAPPER = """
            #!/bin/sh
            export ANDROID_HOME="${'$'}{ANDROID_HOME:-$ANDROID_SDK_ROOT}"
            export ANDROID_SDK_ROOT="${'$'}{ANDROID_SDK_ROOT:-${'$'}ANDROID_HOME}"
            export JAVA_HOME="${'$'}{JAVA_HOME:-$JAVA_25_HOME}"
            export GRADLE_OPTS="${'$'}{GRADLE_OPTS:--Djava.net.preferIPv4Stack=true}"
            exec /opt/eta/android-build/current/bin/android-launcher "${'$'}@"
        """.trimIndent() + "\n"

        /**
         * 生成受 Eta 管理的 Gradle 全局配置块：
         * - 复用本地 Debian OpenJDK 25，跳过 Foojay 远程下载；
         * - 强制 IPv4 避免移动网络下 Java 双栈握手超时；
         * - 关闭 vfs.watch 与自动下载 x86_64 NDK；
         * - 按设备物理内存自动分档堆上限与并发度。
         */
        internal fun gradlePropertiesBlock(totalMemoryBytes: Long): String {
            val memoryLines = when {
                totalMemoryBytes >= FOURTEEN_GIB -> listOf(
                    "org.gradle.jvmargs=-Xmx3g -XX:MaxMetaspaceSize=768m -Dfile.encoding=UTF-8 -Djava.net.preferIPv4Stack=true",
                    "kotlin.daemon.jvmargs=-Xmx3g",
                    "org.gradle.workers.max=4",
                )
                totalMemoryBytes >= TEN_GIB -> listOf(
                    "org.gradle.jvmargs=-Xmx4g -XX:MaxMetaspaceSize=768m -Dfile.encoding=UTF-8 -Djava.net.preferIPv4Stack=true",
                    "kotlin.compiler.execution.strategy=in-process",
                    "org.gradle.workers.max=2",
                )
                else -> listOf(
                    "org.gradle.jvmargs=-Xmx2g -XX:MaxMetaspaceSize=512m -Dfile.encoding=UTF-8 -Djava.net.preferIPv4Stack=true",
                    "kotlin.compiler.execution.strategy=in-process",
                    "org.gradle.workers.max=2",
                )
            }
            return buildString {
                appendLine(GRADLE_MANAGED_START)
                appendLine("org.gradle.java.installations.paths=$JAVA_25_HOME")
                appendLine("org.gradle.java.installations.auto-download=false")
                appendLine("org.gradle.vfs.watch=false")
                appendLine("android.builder.sdkDownload=false")
                appendLine("android.sync.suppressAgpWarnings=MISSING_SDK_PACKAGE")
                appendLine("systemProp.java.net.preferIPv4Stack=true")
                memoryLines.forEach(::appendLine)
                append(GRADLE_MANAGED_END)
            }
        }

        internal fun gradlePropertiesUpsertScript(
            propertiesPath: String,
            block: String,
        ): String {
            val quotedPath = shellQuote(propertiesPath)
            val quotedTemp = shellQuote("$propertiesPath.eta.tmp")
            return buildString {
                appendLine("eta_props=$quotedPath")
                appendLine("eta_tmp=$quotedTemp")
                appendLine("mkdir -p \"$(dirname \"\$eta_props\")\" || exit 77")
                appendLine("if [ -f \"\$eta_props\" ]; then")
                appendLine("  awk -v start=${shellQuote(GRADLE_MANAGED_START)} -v end=${shellQuote(GRADLE_MANAGED_END)} '")
                appendLine("    \$0 == start { skip = 1; next }")
                appendLine("    \$0 == end { skip = 0; next }")
                appendLine("    !skip {")
                appendLine("      if (\$0 == \"\") { blank = blank \"\\n\"; next }")
                appendLine("      if (printed) printf \"%s\", blank")
                appendLine("      blank = \"\"")
                appendLine("      print")
                appendLine("      printed = 1")
                appendLine("    }")
                appendLine("  ' \"\$eta_props\" > \"\$eta_tmp\" || exit 78")
                appendLine("else")
                appendLine("  : > \"\$eta_tmp\" || exit 78")
                appendLine("fi")
                appendLine("if [ -s \"\$eta_tmp\" ]; then")
                appendLine("  printf '\\n' >> \"\$eta_tmp\" || exit 78")
                appendLine("fi")
                appendLine("cat >> \"\$eta_tmp\" <<'ETA_GRADLE_PROPS_EOF'")
                appendLine(block.trimEnd())
                appendLine("ETA_GRADLE_PROPS_EOF")
                appendLine("mv \"\$eta_tmp\" \"\$eta_props\" || exit 79")
                append("chmod 0644 \"\$eta_props\" || exit 79")
            }
        }

        internal fun installSdkAndConfigureCommand(totalMemoryBytes: Long): String {
            val gradleBlock = gradlePropertiesBlock(totalMemoryBytes)
            val gradleUpsert = gradlePropertiesUpsertScript("/root/.gradle/gradle.properties", gradleBlock)
            return buildString {
                appendLine("set -e")
                appendLine("mkdir -p /etc/profile.d /root/.gradle $ANDROID_SDK_ROOT")
                appendLine("cat > /etc/profile.d/eta-android.sh <<'ETA_ANDROID_PROFILE_EOF'")
                appendLine(ANDROID_ENV_PROFILE_SCRIPT.trimEnd())
                appendLine("ETA_ANDROID_PROFILE_EOF")
                appendLine("chmod 0644 /etc/profile.d/eta-android.sh")
                appendLine("if [ ! -f /root/.bashrc ] || ! grep -Fq '/etc/profile.d/eta-android.sh' /root/.bashrc; then")
                appendLine("  printf '\\n[ -r /etc/profile.d/eta-android.sh ] && . /etc/profile.d/eta-android.sh\\n' >> /root/.bashrc")
                appendLine("fi")
                appendLine(gradleUpsert)
                appendLine(". /etc/profile.d/eta-android.sh")
                appendLine("eta_sdk_missing=\"\"")
                appendLine("if [ ! -f $ANDROID_SDK_ROOT/platforms/$DEFAULT_SDK_PLATFORM_DIR/android.jar ]; then")
                appendLine("  eta_sdk_missing=\"\$eta_sdk_missing $DEFAULT_SDK_PLATFORM\"")
                appendLine("fi")
                appendLine("if [ ! -f $ANDROID_SDK_ROOT/build-tools/$DEFAULT_BUILD_TOOLS_DIR/source.properties ]; then")
                appendLine("  eta_sdk_missing=\"\$eta_sdk_missing $DEFAULT_BUILD_TOOLS\"")
                appendLine("fi")
                appendLine("if [ -n \"\$eta_sdk_missing\" ]; then")
                appendLine("  (yes 2>/dev/null || true) | /usr/local/bin/android --no-metrics sdk install \$eta_sdk_missing")
                append("fi")
            }
        }

        internal fun verifyAndMarkCommand(): String = """
            rm -f /${AlpineEnvironmentPaths.ANDROID_BUILD_MARKER}
            [ -r /etc/profile.d/eta-android.sh ] || exit 80
            . /etc/profile.d/eta-android.sh
            java -version >/dev/null 2>&1 || exit 81
            javac -version >/dev/null 2>&1 || exit 82
            /usr/local/bin/android --no-metrics info >/dev/null 2>&1 || exit 83
            [ -f $ANDROID_SDK_ROOT/platforms/$DEFAULT_SDK_PLATFORM_DIR/android.jar ] || exit 84
            [ -f $ANDROID_SDK_ROOT/build-tools/$DEFAULT_BUILD_TOOLS_DIR/source.properties ] || exit 85
            cat > /${AlpineEnvironmentPaths.ANDROID_BUILD_MARKER} <<'ETA_ANDROID_BUILD_EOF'
            profile=${AlpineEnvironmentPaths.ANDROID_BUILD_REVISION}
            cli=$ANDROID_CLI_VERSION
            platform=$DEFAULT_SDK_PLATFORM_DIR
            build_tools=$DEFAULT_BUILD_TOOLS_DIR
            ETA_ANDROID_BUILD_EOF
            chmod 0644 /${AlpineEnvironmentPaths.ANDROID_BUILD_MARKER} || exit 86
        """.trimIndent()
    }
}
