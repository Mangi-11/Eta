package io.github.mangi.eta.agent.device

import java.util.UUID

/** 在固定命令执行前确认 UID 0 并写入一次性授权标记，区分 su 拒绝与业务命令自身的非零退出。 */
internal class RootCommandEnvelope(command: String, token: String = UUID.randomUUID().toString()) {
    private val marker = "ETA_ROOT_GRANTED_$token\n"
    val markerBytes: Int get() = marker.length
    val script: String = "[ \"\$(id -u)\" = 0 ] || exit 77; " +
        "printf '%s\\n' ${quote(marker.trimEnd())} >&2; " +
        "exec /system/bin/sh -c ${quote(command)}"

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
