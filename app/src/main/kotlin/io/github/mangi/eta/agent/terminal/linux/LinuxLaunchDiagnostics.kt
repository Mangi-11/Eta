package io.github.mangi.eta.agent.terminal.linux

/** Linux 启动前置检查与挂载阶段的受控诊断标记，供日志摘要和安装错误分类共用。 */
internal object LinuxLaunchDiagnostics {
    const val LAUNCH_SETUP_FAILED_EXIT_CODE = 125
    const val LAUNCH_PREREQUISITE_MISSING_EXIT_CODE = 127

    const val MOUNT_FAILED_PREFIX = "ETA_LINUX_MOUNT_FAILED:"
    const val BUSYBOX_MISSING_MARKER = "ETA_LINUX_BUSYBOX_MISSING"
    const val ENVIRONMENT_NOT_READY_MARKER = "ETA_LINUX_ENVIRONMENT_NOT_READY"
    const val PROOT_UNAVAILABLE_MARKER = "ETA_PROOT_UNAVAILABLE"

    const val STAGE_PROC_MKDIR = "proc_mkdir"
    const val STAGE_PROC_MOUNT = "proc_mount"
    const val STAGE_DEV_MKDIR = "dev_mkdir"
    const val STAGE_DEV_MOUNT = "dev_mount"
    const val STAGE_LOCAL_TMP_MKDIR = "local_tmp_mkdir"
    const val STAGE_LOCAL_TMP_MOUNT = "local_tmp_mount"
    const val STAGE_WORKSPACE_MKDIR = "workspace_mkdir"
    const val STAGE_WORKSPACE_MOUNT = "workspace_mount"
    const val STAGE_PROOT_WORKSPACE = "proot_workspace"

    private val ALLOWED_MOUNT_STAGES = setOf(
        STAGE_PROC_MKDIR,
        STAGE_PROC_MOUNT,
        STAGE_DEV_MKDIR,
        STAGE_DEV_MOUNT,
        STAGE_LOCAL_TMP_MKDIR,
        STAGE_LOCAL_TMP_MOUNT,
        STAGE_WORKSPACE_MKDIR,
        STAGE_WORKSPACE_MOUNT,
        STAGE_PROOT_WORKSPACE,
    )

    internal enum class LaunchFailureKind {
        MOUNT_SETUP,
        BUSYBOX_MISSING,
        ENVIRONMENT_NOT_READY,
        PROOT_UNAVAILABLE,
    }

    /** 只从白名单标记中提取受控失败分类，绝不把原始 stderr 或用户路径带入日志。 */
    fun extractFailureTag(exitCode: Int, output: String): String? {
        output.lineSequence().map(String::trim).forEach { line ->
            when {
                line.startsWith(MOUNT_FAILED_PREFIX) -> {
                    val stage = line.removePrefix(MOUNT_FAILED_PREFIX)
                    if (stage in ALLOWED_MOUNT_STAGES) return "mount_$stage"
                }
                line == BUSYBOX_MISSING_MARKER -> return "busybox_missing"
                line == ENVIRONMENT_NOT_READY_MARKER -> return "environment_not_ready"
                line == PROOT_UNAVAILABLE_MARKER -> return "proot_unavailable"
            }
        }
        return if (exitCode == LAUNCH_SETUP_FAILED_EXIT_CODE) "launch_setup_failed" else null
    }

    fun classifyLaunchFailure(exitCode: Int, output: String): LaunchFailureKind? {
        if (exitCode == LAUNCH_SETUP_FAILED_EXIT_CODE) {
            return LaunchFailureKind.MOUNT_SETUP
        }
        if (exitCode != LAUNCH_PREREQUISITE_MISSING_EXIT_CODE) return null
        return when (extractFailureTag(exitCode, output)) {
            "busybox_missing" -> LaunchFailureKind.BUSYBOX_MISSING
            "environment_not_ready" -> LaunchFailureKind.ENVIRONMENT_NOT_READY
            "proot_unavailable" -> LaunchFailureKind.PROOT_UNAVAILABLE
            else -> null
        }
    }
}
