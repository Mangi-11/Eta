package io.github.mangi.eta.agent.terminal

import android.content.Context
import java.io.File
import org.json.JSONObject
import io.github.mangi.eta.agent.terminal.linux.AlpineEnvironmentPaths
import io.github.mangi.eta.agent.terminal.linux.LinuxEnvironmentPaths
import io.github.mangi.eta.agent.terminal.linux.LinuxPackageProfiles
import io.github.mangi.eta.agent.terminal.linux.SharedFolderMount
import io.github.mangi.eta.agent.terminal.linux.SharedFolderMounts
import io.github.mangi.eta.agent.terminal.linux.linuxAndroidBuildReady
import io.github.mangi.eta.agent.terminal.linux.linuxApkAnalysisReady
import io.github.mangi.eta.agent.terminal.linux.linuxPackageProfileReady
import io.github.mangi.eta.data.repository.LinuxEnvironmentSettingsRepository

/** 同一次运行固定目录和 Linux 环境；Android 默认身份根据已确认的授权选择。 */
internal data class TerminalExecutionContext(
    val linuxEnvironment: TerminalEnvironment,
    val linuxRootfsPath: String?,
    val userWorkspacePath: String = TerminalRuntime.userWorkspacePath,
    val sharedMounts: List<SharedFolderMount> = emptyList(),
    val projectAndroidCwd: String? = null,
    val projectLinuxCwd: String? = null,
    /** 所有文件访问权限；null 表示按当前系统授权实时判断，只在换算 PRoot 共享存储路径时读取。 */
    val publicStorageGranted: Boolean? = null,
) {
    init {
        require(linuxEnvironment.isLinux)
    }

    val linuxBackend: LinuxExecutionBackend
        get() = LinuxEnvironmentPaths.backendOf(linuxRootfsPath)

    val linuxIdentity: String
        get() = if (linuxBackend == LinuxExecutionBackend.PROOT) "user" else "root"

    val linuxWorkspacePath: String
        get() = TerminalRuntime.LINUX_WORKSPACE_PATH

    /** Linux 中能否看到宿主共享存储：chroot 始终挂载，PRoot 仅在授予所有文件访问权限后挂载。 */
    val sharedStorageVisible: Boolean
        get() = linuxBackend == LinuxExecutionBackend.CHROOT || (publicStorageGranted ?: TerminalRuntime.publicStorageGranted)

    val effectiveLinuxCwd: String
        get() = projectLinuxCwd?.takeIf { it.isNotBlank() } ?: linuxWorkspacePath

    /** Linux /workspace 绑定的宿主物理目录：chroot 为 Root 工作区，PRoot 或未配置 Linux 时为 App 私有工作区。 */
    val linuxHostWorkspacePath: String
        get() = if (linuxBackend == LinuxExecutionBackend.CHROOT && !linuxRootfsPath.isNullOrBlank()) {
            TerminalRuntime.ROOT_WORKSPACE_PATH
        } else {
            userWorkspacePath
        }

    /**
     * Android Shell 的默认工作区。Root 身份与 Linux /workspace 共用同一物理目录，
     * 两个环境始终看到同一份文件；App 身份无权访问 Root 工作区，只能使用私有工作区。
     */
    fun androidWorkspaceFor(identity: String): String =
        if (identity == "root") linuxHostWorkspacePath else userWorkspacePath

    fun androidCwdFor(identity: String): String =
        projectAndroidCwd?.takeIf { it.isNotBlank() } ?: androidWorkspaceFor(identity)

    val linuxReady: Boolean
        get() = LinuxEnvironmentPaths.rootfsReady(linuxRootfsPath)

    val linuxCommonToolsReady: Boolean
        get() = AlpineEnvironmentPaths.commonToolsReady(linuxRootfsPath)

    val linuxInstalledProfiles: List<String>
        get() {
            if (!linuxReady || linuxRootfsPath.isNullOrBlank()) return emptyList()
            val rootfs = File(linuxRootfsPath)
            return buildList {
                LinuxPackageProfiles.ALL.forEach { profile ->
                    if (linuxPackageProfileReady(rootfs, profile)) add(profile.id)
                }
                if (linuxApkAnalysisReady(rootfs)) add(APK_ANALYSIS_PROFILE_ID)
                if (linuxEnvironment == TerminalEnvironment.DEBIAN && linuxAndroidBuildReady(rootfs)) {
                    add(ANDROID_BUILD_PROFILE_ID)
                }
            }
        }

    fun identityFor(environment: TerminalEnvironment, rootAvailable: Boolean): String =
        if (environment.isLinux) linuxIdentity else if (rootAvailable) "root" else "user"

    fun description(rootAvailable: Boolean): String = buildString {
        val androidIdentity = identityFor(TerminalEnvironment.ANDROID, rootAvailable)
        val androidCwd = androidCwdFor(androidIdentity)
        val profiles = linuxInstalledProfiles.ifEmpty { listOf("none") }.joinToString("/")
        appendLine("<execution_context>")
        append("linux: ")
            .append(linuxEnvironment.wireName)
            .append(" (backend=").append(linuxBackend.wireName)
            .append(", identity=").append(linuxIdentity)
            .append(", ready=").append(linuxReady)
            .append(", common_tools=").append(linuxCommonToolsReady)
            .append(", profiles=").append(profiles)
            .append(", cwd=").append(JSONObject.quote(effectiveLinuxCwd))
            .also { if (!projectLinuxCwd.isNullOrBlank()) it.append(" [project]") }
            .appendLine(")")
        append("android (default): identity=")
            .append(androidIdentity)
            .append(", cwd=").append(JSONObject.quote(androidCwd))
            .also { if (!projectAndroidCwd.isNullOrBlank()) it.append(" [project]") }
            .appendLine()
        append("workspace_bind: Linux ")
            .append(JSONObject.quote(linuxWorkspacePath))
            .append(" <-> Android ")
            .append(JSONObject.quote(linuxHostWorkspacePath))
        if (linuxHostWorkspacePath != userWorkspacePath) {
            append(" (Android Root; identity=user uses private ")
                .append(JSONObject.quote(userWorkspacePath))
                .append(")")
        }
        appendLine()
        if (sharedMounts.isEmpty()) {
            appendLine("shared_mounts: none")
        } else {
            append("shared_mounts: ")
            appendLine(
                sharedMounts.joinToString(", ") { mount ->
                    "${JSONObject.quote("${SharedFolderMounts.LINUX_MOUNTS_ROOT}/${mount.name}")} <-> ${JSONObject.quote(mount.sourcePath)}"
                },
            )
        }
        if (linuxBackend == LinuxExecutionBackend.CHROOT) {
            appendLine("host_storage_in_linux: \"/storage/emulated/0\" (symlink \"/sdcard\") and \"/data/local/tmp\" mounted at same paths")
        } else {
            appendLine("host_storage_in_linux: \"/storage/emulated/0\" mounted at same path when all-files permission is granted")
        }
        append("</execution_context>")
    }

    companion object {
        private const val APK_ANALYSIS_PROFILE_ID = "apk_analysis"
        private const val ANDROID_BUILD_PROFILE_ID = "android_build"

        fun capture(context: Context): TerminalExecutionContext {
            val appContext = context.applicationContext
            val environment = LinuxEnvironmentSettingsRepository.current(appContext).terminalEnvironment
            return TerminalExecutionContext(
                linuxEnvironment = environment,
                linuxRootfsPath = LinuxEnvironmentPaths.rootfsDir(
                    appContext,
                    checkNotNull(environment.linuxDistribution),
                ).absolutePath,
                sharedMounts = SharedFolderMounts.current(),
            )
        }
    }
}
