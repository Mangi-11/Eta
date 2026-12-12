package io.github.mangi.eta.data.repository

import android.content.Context
import io.github.mangi.eta.agent.terminal.TerminalDirectoryBrowser
import io.github.mangi.eta.agent.terminal.TerminalExecutionContext
import io.github.mangi.eta.agent.terminal.TerminalRuntime
import io.github.mangi.eta.agent.terminal.linux.SharedFolderMounts
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.model.Project
import io.github.mangi.eta.data.model.ProjectWorkingDirKind
import io.github.mangi.eta.data.model.toDomain
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 项目持久化与工作区目录校验仓库。
 *
 * 删除项目永远不会删除磁盘上的任何物理目录或文件。
 */
internal object ProjectRepository {
    const val MAX_NAME_LENGTH = 80
    const val MAX_INSTRUCTIONS_LENGTH = 16_000
    private val INVALID_SEGMENT_CHARS = Regex("[\\u0000\\r\\n]")

    suspend fun list(context: Context): List<Project> = withContext(Dispatchers.IO) {
        EtaDatabase.get(context.applicationContext).projectDao().projects().map { it.toDomain() }
    }

    suspend fun get(context: Context, projectId: String): Project? = withContext(Dispatchers.IO) {
        EtaDatabase.get(context.applicationContext).projectDao().projectById(projectId)?.toDomain()
    }

    suspend fun create(
        context: Context,
        name: String,
        instructions: String = "",
        workingDirKind: ProjectWorkingDirKind = ProjectWorkingDirKind.NONE,
        workingDirPath: String? = null,
        createDirIfMissing: Boolean = false,
        now: Long = System.currentTimeMillis(),
    ): Project = withContext(Dispatchers.IO) {
        val cleanName = name.trim().take(MAX_NAME_LENGTH)
        require(cleanName.isNotEmpty()) { "project_name_empty" }
        val (resolvedKind, resolvedPath) = normalizeWorkingDir(workingDirKind, workingDirPath)
        if (createDirIfMissing) ensureLinuxDirectory(context.applicationContext, resolvedKind, resolvedPath)
        val project = Project(
            id = "proj-" + UUID.randomUUID().toString(),
            name = cleanName,
            instructions = instructions.trim().take(MAX_INSTRUCTIONS_LENGTH),
            workingDirKind = resolvedKind,
            workingDirPath = resolvedPath,
            createdAt = now,
            updatedAt = now,
        )
        EtaDatabase.get(context.applicationContext).projectDao().upsert(project.toEntity())
        project
    }

    suspend fun update(
        context: Context,
        project: Project,
        createDirIfMissing: Boolean = false,
        now: Long = System.currentTimeMillis(),
    ): Project = withContext(Dispatchers.IO) {
        val cleanName = project.name.trim().take(MAX_NAME_LENGTH)
        require(cleanName.isNotEmpty()) { "project_name_empty" }
        val (resolvedKind, resolvedPath) = normalizeWorkingDir(project.workingDirKind, project.workingDirPath)
        if (createDirIfMissing) ensureLinuxDirectory(context.applicationContext, resolvedKind, resolvedPath)
        val updated = project.copy(
            name = cleanName,
            instructions = project.instructions.trim().take(MAX_INSTRUCTIONS_LENGTH),
            workingDirKind = resolvedKind,
            workingDirPath = resolvedPath,
            updatedAt = now,
        )
        EtaDatabase.get(context.applicationContext).projectDao().upsert(updated.toEntity())
        updated
    }

    suspend fun deleteAndDetach(context: Context, projectId: String) = withContext(Dispatchers.IO) {
        EtaDatabase.get(context.applicationContext).projectDao().deleteAndDetach(projectId)
    }

    suspend fun touch(context: Context, projectId: String, now: Long = System.currentTimeMillis()) =
        withContext(Dispatchers.IO) {
            EtaDatabase.get(context.applicationContext).projectDao().touch(projectId, now)
        }

    /** 规范化工作区相对路径；拒绝绝对路径、空字符与父目录穿越。 */
    fun normalizeWorkspaceRelativePath(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || INVALID_SEGMENT_CHARS.containsMatchIn(trimmed)) return null
        val stripped = when {
            trimmed == TerminalRuntime.LINUX_WORKSPACE_PATH ||
                trimmed == "${TerminalRuntime.LINUX_WORKSPACE_PATH}/" -> "."
            trimmed.startsWith("${TerminalRuntime.LINUX_WORKSPACE_PATH}/") ->
                trimmed.removePrefix("${TerminalRuntime.LINUX_WORKSPACE_PATH}/")
            trimmed.startsWith("/") -> return null
            else -> trimmed
        }
        val segments = mutableListOf<String>()
        for (part in stripped.split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> return null
                else -> segments += part
            }
        }
        return if (segments.isEmpty()) "." else segments.joinToString("/")
    }

    /** 将任意项目名转为适合做工作区目录名的短 slug。 */
    fun suggestWorkspaceSlug(name: String): String {
        val raw = name.trim().lowercase(Locale.ROOT)
        val ascii = buildString {
            var lastDash = false
            for (ch in raw) {
                when {
                    ch in 'a'..'z' || ch in '0'..'9' || ch == '_' -> {
                        append(ch)
                        lastDash = false
                    }
                    ch == '-' || ch == ' ' || ch == '.' || ch == '/' -> {
                        if (isNotEmpty() && !lastDash) {
                            append('-')
                            lastDash = true
                        }
                    }
                }
            }
        }.trim('-').take(40)
        return ascii.ifBlank { "project-" + UUID.randomUUID().toString().take(6) }
    }

    /** 规范化 Linux 绝对目录；拒绝相对路径、根目录与控制字符。 */
    fun normalizeLinuxPath(raw: String): String? {
        if ('\u0000' in raw) return null
        return SharedFolderMounts.normalizeSourcePath(raw)
    }

    /** 项目目录在 Linux 中的绝对路径；Android 目录不在此列。 */
    fun linuxPathOf(project: Project): String? = linuxPathOf(project.workingDirKind, project.workingDirPath)

    private fun linuxPathOf(kind: ProjectWorkingDirKind, rawPath: String?): String? {
        val raw = rawPath ?: return null
        return when (kind) {
            ProjectWorkingDirKind.WORKSPACE -> normalizeWorkspaceRelativePath(raw)?.let { relative ->
                if (relative == ".") TerminalRuntime.LINUX_WORKSPACE_PATH else "${TerminalRuntime.LINUX_WORKSPACE_PATH}/$relative"
            }
            ProjectWorkingDirKind.LINUX -> normalizeLinuxPath(raw)
            ProjectWorkingDirKind.NONE, ProjectWorkingDirKind.ANDROID -> null
        }
    }

    private fun normalizeWorkingDir(
        kind: ProjectWorkingDirKind,
        rawPath: String?,
    ): Pair<ProjectWorkingDirKind, String?> {
        val trimmed = rawPath?.trim().orEmpty()
        if (kind == ProjectWorkingDirKind.NONE || trimmed.isEmpty()) {
            return ProjectWorkingDirKind.NONE to null
        }
        return when (kind) {
            ProjectWorkingDirKind.NONE -> ProjectWorkingDirKind.NONE to null
            ProjectWorkingDirKind.WORKSPACE -> {
                val normalized = normalizeWorkspaceRelativePath(trimmed)
                    ?: throw IllegalArgumentException("invalid_workspace_path")
                ProjectWorkingDirKind.WORKSPACE to normalized
            }
            ProjectWorkingDirKind.LINUX -> {
                val normalized = normalizeLinuxPath(trimmed)
                    ?: throw IllegalArgumentException("invalid_linux_path")
                ProjectWorkingDirKind.LINUX to normalized
            }
            ProjectWorkingDirKind.ANDROID -> {
                val normalized = SharedFolderMounts.normalizeSourcePath(trimmed)
                    ?: throw IllegalArgumentException("invalid_android_path")
                ProjectWorkingDirKind.ANDROID to normalized
            }
        }
    }

    /** 新建项目时按需创建 Linux 目录；Android 目录由用户选择已有文件夹，不代为创建。 */
    private fun ensureLinuxDirectory(context: Context, kind: ProjectWorkingDirKind, path: String?) {
        val linuxPath = linuxPathOf(kind, path) ?: return
        val executionContext = TerminalExecutionContext.capture(context)
        TerminalDirectoryBrowser(executionContext).use { browser ->
            browser.ensureDirectory(executionContext.linuxEnvironment, linuxPath)
        }
    }
}
