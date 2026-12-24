package io.github.mangi.eta.agent.device

import java.util.UUID

/** 在固定命令执行前确认 Root，避免把命令自身的非零退出误判为授权撤销。 */
internal class RootCommandEnvelope(command: String, token: String = UUID.randomUUID().toString()) {
    private val marker = "ETA_ROOT_GRANTED_$token\n"
    val markerBytes: Int get() = marker.length
    private val quotedCommand = quote(command)
    // Android 应用数据隔离会让 App 派生出的 su 继承隔离 mount namespace，看不到其他应用的 /data/user/<id> 目录。
    // 仅当自身与 PID 1 处于不同 mount namespace 且存在 nsenter 时切换回全局命名空间，避免对已处于全局空间的 Root 产生额外开销。
    val script: String = "[ \"\$(id -u)\" = 0 ] || exit 77; " +
        "printf '%s\\n' ${quote(marker.trimEnd())} >&2; " +
        "s=\$(readlink /proc/self/ns/mnt 2>/dev/null); " +
        "i=\$(readlink /proc/1/ns/mnt 2>/dev/null); " +
        "if command -v nsenter >/dev/null 2>&1 && [ -n \"\$s\" ] && [ -n \"\$i\" ] && [ \"\$s\" != \"\$i\" ]; " +
        "then exec nsenter -m -t 1 -- /system/bin/sh -c $quotedCommand; " +
        "else exec /system/bin/sh -c $quotedCommand; fi"

    fun inspect(stderr: String): Output {
        val index = stderr.indexOf(marker)
        return if (index < 0) Output(granted = false, stderr = stderr) else {
            Output(granted = true, stderr = stderr.removeRange(index, index + marker.length))
        }
    }

    data class Output(val granted: Boolean, val stderr: String) {
        fun denied(completed: Boolean): Boolean = completed && !granted
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
