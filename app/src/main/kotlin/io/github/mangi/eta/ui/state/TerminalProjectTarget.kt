package io.github.mangi.eta.ui.state

import android.content.Context
import androidx.compose.runtime.Immutable
import io.github.mangi.eta.agent.project.ProjectWorkingDirResolver
import io.github.mangi.eta.agent.terminal.TerminalEnvironment
import io.github.mangi.eta.agent.terminal.TerminalExecutionContext
import io.github.mangi.eta.agent.terminal.isLinux
import io.github.mangi.eta.data.model.Project

/** 从项目对话进入终端时的目标：新会话在对应环境的项目目录启动，再次进入时复用该项目的会话。 */
@Immutable
internal data class TerminalProjectTarget(
    val projectId: String,
    val androidCwd: String?,
    val linuxCwd: String?,
) {
    fun cwdFor(environment: TerminalEnvironment): String? = if (environment.isLinux) linuxCwd else androidCwd

    companion object {
        fun of(context: Context, project: Project): TerminalProjectTarget? {
            val dir = ProjectWorkingDirResolver.resolve(project, TerminalExecutionContext.capture(context)) ?: return null
            return TerminalProjectTarget(
                projectId = project.id,
                // rootfs 内部目录在 Android 侧只能经宿主 rootfs 路径访问，Android 会话仍从默认工作区开始。
                androidCwd = dir.androidCwd.takeUnless { dir.linuxPrivate },
                linuxCwd = dir.linuxCwd,
            )
        }
    }
}
