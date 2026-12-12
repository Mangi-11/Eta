package io.github.mangi.eta.agent.terminal

import io.github.mangi.eta.agent.terminal.linux.SharedFolderMounts

/*
 * Android 宿主路径与 Linux 路径的双向换算，是两个环境间路径对应关系的唯一来源。
 * 匹配优先级：共享文件夹 → 工作区 → 共享存储（chroot 另含 /sdcard 与 /data/local/tmp）→ rootfs 内部路径。
 * 只做词法换算，不访问磁盘，也不解析符号链接。
 */

private const val SHARED_STORAGE = "/storage/emulated/0"
private const val SDCARD = "/sdcard"
private const val LOCAL_TMP = "/data/local/tmp"
private val MOUNTS_DIR = SharedFolderMounts.LINUX_MOUNTS_ROOT.removePrefix("${TerminalRuntime.LINUX_WORKSPACE_PATH}/")
private val LINUX_PSEUDO_ROOTS = listOf("/proc", "/sys", "/dev")

/** Android 路径在 Linux 中的可见位置；不可见时返回 null（需配置共享文件夹）。 */
internal fun TerminalExecutionContext.linuxPathOf(androidPath: String): String? {
    val path = SharedFolderMounts.normalizeSourcePath(androidPath) ?: return null
    sharedMounts
        .mapNotNull { mount -> SharedFolderMounts.normalizeSourcePath(mount.sourcePath)?.let { it to mount.name } }
        .filter { (source, _) -> path.isWithin(source) }
        .maxByOrNull { (source, _) -> source.length }
        ?.let { (source, name) -> return "${SharedFolderMounts.LINUX_MOUNTS_ROOT}/$name${path.removePrefix(source)}" }
    val hostWorkspace = SharedFolderMounts.normalizeSourcePath(linuxHostWorkspacePath)
    if (hostWorkspace != null && path.isWithin(hostWorkspace)) {
        val suffix = path.removePrefix(hostWorkspace)
        // 宿主侧 mounts 子目录只是 chroot 挂载点，真实内容在各共享文件夹的源目录。
        if (suffix.removePrefix("/").isWithin(MOUNTS_DIR)) return null
        return linuxWorkspacePath + suffix
    }
    val chroot = linuxBackend == LinuxExecutionBackend.CHROOT
    return when {
        path.isWithin(SHARED_STORAGE) -> path.takeIf { sharedStorageVisible }
        path.isWithin(SDCARD) -> if (chroot) path else (SHARED_STORAGE + path.removePrefix(SDCARD)).takeIf { sharedStorageVisible }
        chroot && !linuxRootfsPath.isNullOrBlank() && path.isWithin(LOCAL_TMP) -> path
        else -> null
    }
}

/**
 * Linux 路径对应的 Android 宿主路径。rootfs 内部路径（如 /root）换算为 rootfs 宿主目录，
 * chroot 下需 Root 身份访问；未配置的共享文件夹与伪文件系统返回 null。
 */
internal fun TerminalExecutionContext.androidPathOf(linuxPath: String): String? {
    val path = SharedFolderMounts.normalizeSourcePath(linuxPath) ?: return null
    if (path.isWithin(SharedFolderMounts.LINUX_MOUNTS_ROOT)) {
        val rest = path.removePrefix(SharedFolderMounts.LINUX_MOUNTS_ROOT).removePrefix("/")
        val name = rest.substringBefore('/').takeIf { it.isNotEmpty() } ?: return null
        val source = sharedMounts.firstOrNull { it.name == name }
            ?.let { SharedFolderMounts.normalizeSourcePath(it.sourcePath) }
            ?: return null
        return source + rest.removePrefix(name)
    }
    if (path.isWithin(linuxWorkspacePath)) {
        val hostWorkspace = SharedFolderMounts.normalizeSourcePath(linuxHostWorkspacePath) ?: return null
        return hostWorkspace + path.removePrefix(linuxWorkspacePath)
    }
    val chroot = linuxBackend == LinuxExecutionBackend.CHROOT
    if (path.isWithin(SHARED_STORAGE) && sharedStorageVisible) return path
    if (chroot && (path.isWithin(SDCARD) || path.isWithin(LOCAL_TMP))) return path
    if (LINUX_PSEUDO_ROOTS.any(path::isWithin)) return null
    val rootfs = linuxRootfsPath?.takeIf { it.isNotBlank() } ?: return null
    return SharedFolderMounts.normalizeSourcePath(rootfs + path)
}

/** Linux 路径是否位于 rootfs 内部，即在 Android 侧没有共享入口、只能经 rootfs 宿主目录访问。 */
internal fun TerminalExecutionContext.isLinuxPrivatePath(linuxPath: String): Boolean {
    val path = SharedFolderMounts.normalizeSourcePath(linuxPath) ?: return false
    val androidPath = androidPathOf(path) ?: return false
    val rootfs = linuxRootfsPath?.let(SharedFolderMounts::normalizeSourcePath) ?: return false
    return androidPath.isWithin(rootfs)
}

private fun String.isWithin(base: String): Boolean = this == base || startsWith("$base/")
