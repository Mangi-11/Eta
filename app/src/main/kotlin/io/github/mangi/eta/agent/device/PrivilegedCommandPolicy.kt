package io.github.mangi.eta.agent.device

/** shell UID 能执行的固定系统命令。含 root 标记或未知命令一律不放行。 */
internal object PrivilegedCommandPolicy {
    private val shellCommands = setOf(
        "settings", "cmd", "pm", "am", "appops", "dumpsys", "input",
        "screencap", "uiautomator", "logcat", "ps", "wm", "svc", "getprop", "cat", "rm",
    )
    // Dhizuku 的进程是 untrusted_app，不是 shell；这些系统命令在设备上实测返回 255。
    private val deviceOwnerCommands = emptySet<String>()
    private val rootMarkers = listOf(
        "app_process", "chroot", "unshare", "nsenter", " mount",
        "/data/data", "/data/user", "/data/system", "/data/misc", "/data/adb",
    )

    fun allowsShell(command: String): Boolean = allows(command, shellCommands)

    fun allowsDeviceOwner(command: String): Boolean = allows(command, deviceOwnerCommands)

    private fun allows(command: String, commands: Set<String>): Boolean {
        val trimmed = command.trim()
        if (trimmed.isEmpty() || rootMarkers.any { marker -> marker in trimmed }) return false
        if (hasShellSyntax(trimmed)) return false
        val token = trimmed.substringBefore(' ').substringAfterLast('/')
        return token in commands
    }

    private fun hasShellSyntax(command: String): Boolean {
        val operators = charArrayOf(';', '|', '`', '&', '>', '<', '\n')
        return operators.any { operator -> operator in command } || "$(" in command
    }
}
