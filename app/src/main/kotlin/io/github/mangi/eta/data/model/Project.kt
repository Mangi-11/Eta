package io.github.mangi.eta.data.model

import androidx.compose.runtime.Immutable
import io.github.mangi.eta.agent.terminal.TerminalRuntime
import io.github.mangi.eta.data.db.ProjectEntity

/**
 * 项目绑定的工作目录类型。
 *
 * - [NONE]：不绑定文件夹，适合学习、写作、长期调研等纯主题项目。
 * - [WORKSPACE]：Linux `/workspace` 下的相对路径（如 `"eta-demo"` 或 `"."`），旧版本创建的项目仍使用。
 * - [LINUX]：Linux 环境内的绝对目录（如 `/workspace/eta-demo` 或 `/root/code/app`）。
 * - [ANDROID]：Android 宿主绝对目录（如 `/storage/emulated/0/...` 或共享文件夹源目录）。
 */
internal enum class ProjectWorkingDirKind(val wireValue: String) {
    NONE("none"),
    WORKSPACE("workspace"),
    LINUX("linux"),
    ANDROID("android"),
    ;

    companion object {
        fun fromWire(raw: String?): ProjectWorkingDirKind =
            entries.firstOrNull { it.wireValue == raw?.trim()?.lowercase() } ?: NONE
    }
}

@Immutable
internal data class Project(
    val id: String,
    val name: String,
    val instructions: String = "",
    val workingDirKind: ProjectWorkingDirKind = ProjectWorkingDirKind.NONE,
    val workingDirPath: String? = null,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
) {
    val hasWorkingDirectory: Boolean
        get() = workingDirKind != ProjectWorkingDirKind.NONE && !workingDirPath.isNullOrBlank()

    /** 面向界面的精简目录标签，隐藏冗长的应用私有前缀。 */
    fun displayWorkingDirLabel(): String? {
        val raw = workingDirPath?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return when (workingDirKind) {
            ProjectWorkingDirKind.NONE -> null
            ProjectWorkingDirKind.WORKSPACE -> {
                val normalized = raw.trim('/')
                if (normalized.isEmpty() || normalized == ".") {
                    TerminalRuntime.LINUX_WORKSPACE_PATH
                } else {
                    "${TerminalRuntime.LINUX_WORKSPACE_PATH}/$normalized"
                }
            }
            ProjectWorkingDirKind.LINUX -> raw
            ProjectWorkingDirKind.ANDROID -> {
                raw.replaceFirst("/storage/emulated/0", "~/Storage")
            }
        }
    }

    fun toEntity(): ProjectEntity = ProjectEntity(
        id = id,
        name = name,
        instructions = instructions,
        workingDirKind = workingDirKind.wireValue,
        workingDirPath = workingDirPath?.takeIf { workingDirKind != ProjectWorkingDirKind.NONE && it.isNotBlank() },
        createdAt = createdAt,
        updatedAt = updatedAt,
    )
}

internal fun ProjectEntity.toDomain(): Project {
    val kind = ProjectWorkingDirKind.fromWire(workingDirKind)
    val path = workingDirPath?.trim()?.takeIf { kind != ProjectWorkingDirKind.NONE && it.isNotEmpty() }
    return Project(
        id = id,
        name = name,
        instructions = instructions,
        workingDirKind = if (path == null) ProjectWorkingDirKind.NONE else kind,
        workingDirPath = path,
        createdAt = createdAt,
        updatedAt = updatedAt,
    )
}
