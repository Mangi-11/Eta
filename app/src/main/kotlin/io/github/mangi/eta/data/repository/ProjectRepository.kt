package io.github.mangi.eta.data.repository

import android.content.Context
import io.github.mangi.eta.agent.device.RootAccess
import io.github.mangi.eta.agent.terminal.LinuxExecutionBackend
import io.github.mangi.eta.agent.terminal.ShellProcessSupervisor
import io.github.mangi.eta.agent.terminal.TerminalEnvironment
import io.github.mangi.eta.agent.terminal.TerminalExecutionContext
import io.github.mangi.eta.agent.terminal.TerminalRuntime
import io.github.mangi.eta.agent.terminal.linux.SharedFolderMounts
import io.github.mangi.eta.agent.terminal.runOneShotShell
import io.github.mangi.eta.agent.terminal.shellQuote
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.model.Project
import io.github.mangi.eta.data.model.ProjectWorkingDirKind
import io.github.mangi.eta.data.model.toDomain
import java.io.File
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
        createWorkspaceDirIfMissing: Boolean = false,
        now: Long = System.currentTimeMillis(),
    ): Project = withContext(Dispatchers.IO) {
        val cleanName = name.trim().take(MAX_NAME_LENGTH)
        require(cleanName.isNotEmpty()) { "project_name_empty" }
        val (resolvedKind, resolvedPath) = normalizeWorkingDir(workingDirKind, workingDirPath)
        if (createWorkspaceDirIfMissing && resolvedKind == ProjectWorkingDirKind.WORKSPACE && resolvedPath != null) {
            ensureWorkspaceDirectory(context.applicationContext, resolvedPath)
        }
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
        createWorkspaceDirIfMissing: Boolean = false,
        now: Long = System.currentTimeMillis(),
    ): Project = withContext(Dispatchers.IO) {
        val cleanName = project.name.trim().take(MAX_NAME_LENGTH)
        require(cleanName.isNotEmpty()) { "project_name_empty" }
        val (resolvedKind, resolvedPath) = normalizeWorkingDir(project.workingDirKind, project.workingDirPath)
        if (createWorkspaceDirIfMissing && resolvedKind == ProjectWorkingDirKind.WORKSPACE && resolvedPath != null) {
            ensureWorkspaceDirectory(context.applicationContext, resolvedPath)
        }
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

    /** 列出工作区下已有的子目录（按字母序），兼容免 Root 私有目录与 Root chroot 工作区。 */
    suspend fun listWorkspaceSubdirectories(context: Context): List<String> = withContext(Dispatchers.IO) {
        val root = workspaceHostRoot(context.applicationContext)
        if (root.isDirectory && root.canRead()) {
            val canonicalRoot = runCatching { root.canonicalFile }.getOrElse { root }
            val direct = root.listFiles().orEmpty()
                .filter { it.isDirectory && !it.name.startsWith(".") }
                .sortedBy { it.name.lowercase(Locale.ROOT) }
                .mapNotNull { child ->
                    val canonicalChild = runCatching { child.canonicalFile }.getOrNull() ?: return@mapNotNull null
                    child.name.takeIf { canonicalChild.toPath().startsWith(canonicalRoot.toPath()) }
                }
            if (direct.isNotEmpty() || !RootAccess.isGranted) return@withContext direct
        }
        if (!RootAccess.isGranted) return@withContext emptyList()
        val supervisor = ShellProcessSupervisor()
        try {
            val result = runOneShotShell(
                processSupervisor = supervisor,
                identity = "root",
                command = "if [ -d ${shellQuote(root.absolutePath)} ]; then cd ${shellQuote(root.absolutePath)} && find . -mindepth 1 -maxdepth 1 -type d; fi",
                timeoutSeconds = 10,
                environment = TerminalEnvironment.ANDROID,
                maxOutputBytes = 64 * 1024,
            )
            if (result.exitCode != 0) return@withContext emptyList()
            result.output.decodeToString()
                .lineSequence()
                .map { it.removePrefix("./").trim() }
                .filter { it.isNotEmpty() && !it.startsWith(".") && '/' !in it }
                .distinct()
                .sortedBy { it.lowercase(Locale.ROOT) }
                .toList()
        } finally {
            supervisor.beginClosing()
        }
    }

    fun workspaceHostRoot(context: Context): File {
        val ctx = TerminalExecutionContext.capture(context.applicationContext)
        val path = if (
            ctx.linuxBackend == LinuxExecutionBackend.CHROOT &&
            !ctx.linuxRootfsPath.isNullOrBlank() &&
            RootAccess.isGranted
        ) {
            ctx.linuxHostWorkspacePath
        } else {
            ctx.androidWorkspacePath
        }
        return File(path)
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
            ProjectWorkingDirKind.ANDROID -> {
                val normalized = SharedFolderMounts.normalizeSourcePath(trimmed)
                    ?: throw IllegalArgumentException("invalid_android_path")
                ProjectWorkingDirKind.ANDROID to normalized
            }
        }
    }

    private fun ensureWorkspaceDirectory(context: Context, relativePath: String) {
        val root = workspaceHostRoot(context)
        val normalized = normalizeWorkspaceRelativePath(relativePath)
            ?: throw IllegalArgumentException("invalid_workspace_path")
        val targetPath = if (normalized == ".") root.absolutePath else "${root.absolutePath}/$normalized"
        val directTarget = File(targetPath)
        if (directTarget.isDirectory) return
        val createdDirectly = runCatching {
            if (!root.exists()) root.mkdirs()
            val canonicalRoot = root.canonicalFile
            val canonicalTarget = directTarget.canonicalFile
            require(canonicalTarget.toPath().startsWith(canonicalRoot.toPath())) {
                "workspace_path_escapes_root"
            }
            canonicalTarget.exists() || canonicalTarget.mkdirs()
        }.getOrDefault(false)
        if (createdDirectly) return
        if (!RootAccess.isGranted) return
        val supervisor = ShellProcessSupervisor()
        try {
            runOneShotShell(
                processSupervisor = supervisor,
                identity = "root",
                command = "mkdir -p ${shellQuote(targetPath)}",
                timeoutSeconds = 10,
                environment = TerminalEnvironment.ANDROID,
                maxOutputBytes = 4 * 1024,
            )
        } finally {
            supervisor.beginClosing()
        }
    }
}
