package io.github.mangi.eta.ui.state.composer

import android.content.Context
import io.github.mangi.eta.agent.project.ProjectWorkingDirResolver
import io.github.mangi.eta.agent.skill.SkillCompatibilityChecker
import io.github.mangi.eta.agent.skill.SkillIndexEntry
import io.github.mangi.eta.agent.skill.SkillRuntime
import io.github.mangi.eta.agent.terminal.TerminalExecutionContext
import io.github.mangi.eta.agent.terminal.TerminalPrivateStorage
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.mind.MindBriefSummary
import io.github.mangi.eta.data.mind.MindVaultRepository
import io.github.mangi.eta.data.model.McpServerSetting
import io.github.mangi.eta.data.model.Project
import io.github.mangi.eta.data.repository.McpServerRepository
import io.github.mangi.eta.ui.model.ComposerBreadcrumb
import io.github.mangi.eta.ui.model.ComposerItemIcon
import io.github.mangi.eta.ui.model.ComposerItemKind
import io.github.mangi.eta.ui.model.ComposerItemPayload
import io.github.mangi.eta.ui.model.ComposerSuggestionItem
import io.github.mangi.eta.ui.model.ComposerTriggerKind
import io.github.mangi.eta.ui.model.ConversationModeUi
import io.github.mangi.eta.ui.model.ConversationSummaryUi
import io.github.mangi.eta.ui.state.WorkspaceFileStore
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 内置斜杠指令稳定标识。 */
internal object ComposerBuiltinCommandIds {
    const val COMPACT = "compact"
    const val STOP = "stop"
    const val TERMINAL = "terminal"
    const val BROWSER = "browser"
    const val EXPORT = "export"
}

/** 目录浏览轻量条目（隔离 Android/IO 细节，便于纯 JVM 单测注入）。 */
internal data class ComposerDirectoryEntry(
    val name: String,
    val absolutePath: String,
    val isDirectory: Boolean,
)

/** 工作区/项目根目录解析快照。 */
internal data class ComposerWorkspaceRoot(
    val label: String,
    val rootPath: String,
)

/** 单次补全查询所需的全量轻量上下文快照。 */
internal data class ComposerQueryContext(
    val isStreaming: Boolean = false,
    val isEditingMessage: Boolean = false,
    val isRoleplay: Boolean = false,
    val hasMessages: Boolean = false,
    val canCompactContext: Boolean = false,
    val currentConversationId: String? = null,
    val currentProjectId: String? = null,
    val conversations: List<ConversationSummaryUi> = emptyList(),
    val attachedFilePaths: Set<String> = emptySet(),
    val activeInlineTokenKeys: Set<String> = emptySet(),
    val workspaceRoot: ComposerWorkspaceRoot? = null,
    val drillDirectoryPath: String? = null,
)

/** 带统一匹配分数的候选项，供注册表跨源排序。 */
internal data class ScoredComposerSuggestion(
    val item: ComposerSuggestionItem,
    val score: Int,
)

/** 补全源统一契约。 */
internal interface ComposerSuggestionProvider {
    val id: String
    val trigger: ComposerTriggerKind
    val groupTitle: String
    val order: Int
    val isAsyncIo: Boolean get() = false

    suspend fun suggest(
        query: String,
        context: ComposerQueryContext,
    ): List<ScoredComposerSuggestion>
}

/** 补全源注册表：按触发类型与顺序聚合全部 `/` 与 `@` Provider。 */
internal class ComposerSuggestionRegistry(
    providers: List<ComposerSuggestionProvider>,
    private val loadEnabledMcpServers: suspend () -> List<McpServerSetting> = { emptyList() },
) {
    private val byTrigger: Map<ComposerTriggerKind, List<ComposerSuggestionProvider>> =
        providers.groupBy { it.trigger }.mapValues { (_, list) -> list.sortedBy { it.order } }

    fun providersFor(trigger: ComposerTriggerKind): List<ComposerSuggestionProvider> =
        byTrigger[trigger].orEmpty()

    /** 供 MCP 工具原地二级页按服务器 ID 异步读取已启用工具列表。 */
    suspend fun loadMcpServer(serverId: String): McpServerSetting? =
        loadEnabledMcpServers().firstOrNull { it.id == serverId && it.activeTools.isNotEmpty() }

    companion object {
        fun createDefault(
            appContext: Context,
            currentProjectProvider: () -> Project?,
        ): ComposerSuggestionRegistry {
            val workspaceStore = WorkspaceFileStore(appContext)
            val skillLoader: suspend () -> List<SkillIndexEntry> = {
                withContext(Dispatchers.IO) {
                    runCatching {
                        SkillRuntime.createIndexService(appContext)
                            .listInstalledSkills()
                            .filter { SkillCompatibilityChecker.evaluate(it).available }
                    }.getOrDefault(emptyList())
                }
            }
            val mcpLoader: suspend () -> List<McpServerSetting> = {
                withContext(Dispatchers.IO) {
                    runCatching {
                        McpServerRepository.enabledServers()
                            .filter { it.activeTools.isNotEmpty() }
                    }.getOrDefault(emptyList())
                }
            }
            val briefsLoader: suspend () -> List<MindBriefSummary> = {
                withContext(Dispatchers.IO) {
                    runCatching {
                        MindVaultRepository.listBriefs(appContext, limit = 24)
                    }.getOrDefault(emptyList())
                }
            }
            val rootResolver: () -> ComposerWorkspaceRoot = {
                resolveWorkspaceRoot(appContext, currentProjectProvider())
            }
            val directoryLister: suspend (String) -> List<ComposerDirectoryEntry> = { dirPath ->
                listDirectoryEntries(appContext, workspaceStore, dirPath)
            }
            return ComposerSuggestionRegistry(
                providers = listOf(
                    BuiltinSlashCommandProvider(),
                    SkillSlashCommandProvider(loadSkills = skillLoader),
                    WorkspaceFileReferenceProvider(
                        resolveRoot = rootResolver,
                        listDirectory = directoryLister,
                    ),
                    ConversationReferenceProvider(
                        findConversationById = { queryId ->
                            lookupConversationById(appContext, queryId)
                        },
                    ),
                    McpReferenceProvider(loadEnabledServers = mcpLoader),
                    MindVaultReferenceProvider(loadBriefs = briefsLoader),
                ),
                loadEnabledMcpServers = mcpLoader,
            )
        }

        private suspend fun lookupConversationById(
            appContext: Context,
            rawIdQuery: String,
        ): ConversationSummaryUi? = withContext(Dispatchers.IO) {
            val queryId = rawIdQuery.trim()
            if (queryId.length < 4 || queryId.any(Char::isWhitespace)) return@withContext null
            runCatching {
                val dao = EtaDatabase.get(appContext).conversationDao()
                val exact = dao.conversationMetadataRow(queryId)
                if (exact != null) {
                    return@runCatching ConversationSummaryUi(
                        id = exact.id,
                        title = exact.title.ifBlank { exact.id },
                        preview = "",
                        timeLabel = "",
                        updatedAtMillis = exact.updatedAt,
                        mode = ConversationModeUi.Chat,
                        isPinned = exact.isPinned,
                        projectId = exact.projectId,
                    )
                }
                val prefixHit = dao.conversationIdentities()
                    .asSequence()
                    .filter { it.id.startsWith(queryId, ignoreCase = true) }
                    .maxByOrNull { it.updatedAt }
                    ?: return@runCatching null
                ConversationSummaryUi(
                    id = prefixHit.id,
                    title = prefixHit.title.ifBlank { prefixHit.id },
                    preview = "",
                    timeLabel = "",
                    updatedAtMillis = prefixHit.updatedAt,
                    mode = ConversationModeUi.Chat,
                    isPinned = prefixHit.isPinned,
                    projectId = prefixHit.projectId,
                )
            }.getOrNull()
        }

        internal fun resolveWorkspaceRoot(
            appContext: Context,
            project: Project?,
        ): ComposerWorkspaceRoot {
            if (project != null) {
                val execContext = runCatching { TerminalExecutionContext.capture(appContext) }.getOrNull()
                val resolved = execContext?.let { ProjectWorkingDirResolver.resolve(project, it) }
                val projectHostPath = resolved?.readableHostDir?.absolutePath
                    ?: resolved?.androidCwd?.takeIf { File(it).isDirectory }
                if (!projectHostPath.isNullOrBlank()) {
                    return ComposerWorkspaceRoot(
                        label = project.name.ifBlank { "项目目录" },
                        rootPath = projectHostPath,
                    )
                }
            }
            val defaultWorkspace = TerminalPrivateStorage.workspace(appContext.filesDir).canonicalFile
            return ComposerWorkspaceRoot(
                label = "工作区",
                rootPath = defaultWorkspace.absolutePath,
            )
        }

        private suspend fun listDirectoryEntries(
            appContext: Context,
            workspaceStore: WorkspaceFileStore,
            dirPath: String,
        ): List<ComposerDirectoryEntry> = withContext(Dispatchers.IO) {
            val defaultRoot = TerminalPrivateStorage.workspace(appContext.filesDir).canonicalFile
            val targetDir = File(dirPath).canonicalFile
            val inDefaultWorkspace = targetDir.toPath().startsWith(defaultRoot.toPath())
            if (inDefaultWorkspace) {
                val relative = runCatching { targetDir.relativeTo(defaultRoot).path }.getOrDefault("")
                val entries = runCatching { workspaceStore.list(relative) }.getOrNull()
                if (entries != null) {
                    return@withContext entries.map { entry ->
                        ComposerDirectoryEntry(
                            name = entry.name,
                            absolutePath = File(defaultRoot, entry.path).canonicalPath,
                            isDirectory = entry.directory,
                        )
                    }
                }
            }
            if (!targetDir.isDirectory || !targetDir.canRead()) return@withContext emptyList()
            targetDir.listFiles()
                .orEmpty()
                .filter { !it.name.startsWith('.') && (it.isDirectory || it.isFile) }
                .sortedWith(compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase() })
                .take(80)
                .map { file ->
                    ComposerDirectoryEntry(
                        name = file.name,
                        absolutePath = file.canonicalPath,
                        isDirectory = file.isDirectory,
                    )
                }
        }
    }
}

// =====================================================================================
// `/` 内置指令 Provider（零 IO 即时返回）
// =====================================================================================

internal class BuiltinSlashCommandProvider : ComposerSuggestionProvider {
    override val id: String = "builtin_commands"
    override val trigger: ComposerTriggerKind = ComposerTriggerKind.SLASH
    override val groupTitle: String = "常用指令"
    override val order: Int = 0
    override val isAsyncIo: Boolean = false

    private data class CommandSpec(
        val id: String,
        val title: String,
        val subtitle: String?,
        val icon: ComposerItemIcon,
        val kind: ComposerItemKind,
        val aliases: List<String>,
        val enabled: Boolean = true,
        val basePriority: Int = 0,
    )

    override suspend fun suggest(
        query: String,
        context: ComposerQueryContext,
    ): List<ScoredComposerSuggestion> {
        // 编辑已有消息时屏蔽非消息类控制指令，避免误跳转页面。
        if (context.isEditingMessage) return emptyList()

        val trimmed = query.trim()
        val specs = buildList {
            if (context.isStreaming) {
                add(
                    CommandSpec(
                        id = ComposerBuiltinCommandIds.STOP,
                        title = "/stop",
                        subtitle = "立即停止当前回复",
                        icon = ComposerItemIcon.STOP,
                        kind = ComposerItemKind.COMMAND_IMMEDIATE,
                        aliases = listOf("停止", "取消", "中断", "stop"),
                        basePriority = 40,
                    ),
                )
            }
            add(
                CommandSpec(
                    id = ComposerBuiltinCommandIds.COMPACT,
                    title = "/compact",
                    subtitle = if (context.canCompactContext) "摘要压缩当前上下文" else "当前暂无可压缩的历史",
                    icon = ComposerItemIcon.COMPACT,
                    kind = ComposerItemKind.COMMAND_IMMEDIATE,
                    aliases = listOf("压缩", "总结", "整理上下文", "compact"),
                    enabled = context.canCompactContext && !context.isStreaming,
                    basePriority = 30,
                ),
            )
            add(
                CommandSpec(
                    id = ComposerBuiltinCommandIds.TERMINAL,
                    title = "/terminal",
                    subtitle = "打开内置终端",
                    icon = ComposerItemIcon.TERMINAL,
                    kind = ComposerItemKind.COMMAND_IMMEDIATE,
                    aliases = listOf("终端", "控制台", "shell", "terminal"),
                    basePriority = 16,
                ),
            )
            add(
                CommandSpec(
                    id = ComposerBuiltinCommandIds.BROWSER,
                    title = "/browser",
                    subtitle = "打开内置浏览器",
                    icon = ComposerItemIcon.BROWSER,
                    kind = ComposerItemKind.COMMAND_IMMEDIATE,
                    aliases = listOf("浏览器", "网页", "browser"),
                    basePriority = 12,
                ),
            )
            if (context.hasMessages && !context.currentConversationId.isNullOrBlank()) {
                add(
                    CommandSpec(
                        id = ComposerBuiltinCommandIds.EXPORT,
                        title = "/export",
                        subtitle = "导出当前对话为 Markdown",
                        icon = ComposerItemIcon.EXPORT,
                        kind = ComposerItemKind.COMMAND_IMMEDIATE,
                        aliases = listOf("导出", "markdown", "export"),
                        basePriority = 8,
                    ),
                )
            }
        }

        return specs.mapNotNull { spec ->
            val match = ComposerFuzzyMatcher.match(
                query = trimmed,
                title = spec.title,
                aliases = spec.aliases,
                penalty = if (spec.enabled) 0 else 80,
            ) ?: return@mapNotNull null
            ScoredComposerSuggestion(
                item = ComposerSuggestionItem(
                    id = "cmd:${spec.id}",
                    kind = spec.kind,
                    icon = spec.icon,
                    title = spec.title,
                    subtitle = spec.subtitle,
                    useMonospaceTitle = true,
                    matchRanges = match.titleRanges,
                    enabled = spec.enabled,
                    payload = ComposerItemPayload.BuiltinCommand(commandId = spec.id),
                ),
                score = match.score + spec.basePriority,
            )
        }.sortedByDescending { it.score }
    }
}

// =====================================================================================
// `/` 已启用 Skills Provider
// =====================================================================================

internal class SkillSlashCommandProvider(
    private val loadSkills: suspend () -> List<SkillIndexEntry>,
) : ComposerSuggestionProvider {
    override val id: String = "skills"
    override val trigger: ComposerTriggerKind = ComposerTriggerKind.SLASH
    override val groupTitle: String = "技能"
    override val order: Int = 1
    override val isAsyncIo: Boolean = true

    override suspend fun suggest(
        query: String,
        context: ComposerQueryContext,
    ): List<ScoredComposerSuggestion> {
        val trimmed = query.trimStart()
        val skills = loadSkills()
        return skills.mapNotNull { skill ->
            val match = ComposerFuzzyMatcher.matchSkill(
                query = trimmed,
                skillId = skill.id,
                skillName = skill.name,
            ) ?: return@mapNotNull null
            val displayTitle = "/${skill.id}"
            val shiftedRanges = if (trimmed.isNotEmpty()) {
                val bare = skill.name.ifBlank { skill.id }
                if (bare.equals(skill.id, ignoreCase = true)) {
                    match.titleRanges.map { (it.first + 1)..(it.last + 1) }
                        .filter { it.last < displayTitle.length }
                } else {
                    emptyList()
                }
            } else {
                emptyList()
            }
            val desc = skill.description
                .replace(Regex("\\s+"), " ")
                .trim()
                .takeIf { it.isNotEmpty() }
            ScoredComposerSuggestion(
                item = ComposerSuggestionItem(
                    id = "skill:${skill.id}",
                    kind = ComposerItemKind.SKILL,
                    icon = ComposerItemIcon.SKILL,
                    title = displayTitle,
                    subtitle = desc,
                    sourceTag = if (skill.source == "builtin") "内置" else "技能",
                    useMonospaceTitle = true,
                    matchRanges = shiftedRanges,
                    selected = "skill:${skill.id}" in context.activeInlineTokenKeys,
                    payload = ComposerItemPayload.Skill(
                        skillId = skill.id,
                        skillName = skill.name.ifBlank { skill.id },
                        description = desc.orEmpty(),
                        source = skill.source,
                    ),
                ),
                score = match.score,
            )
        }.sortedByDescending { it.score }
    }
}

// =====================================================================================
// `@` MCP 服务器及工具 Provider（单一归属 `@`，支持原地工具下钻）
// =====================================================================================

internal class McpReferenceProvider(
    private val loadEnabledServers: suspend () -> List<McpServerSetting>,
) : ComposerSuggestionProvider {
    override val id: String = "mcp_references"
    override val trigger: ComposerTriggerKind = ComposerTriggerKind.AT
    override val groupTitle: String = "MCP"
    override val order: Int = 2
    override val isAsyncIo: Boolean = true

    override suspend fun suggest(
        query: String,
        context: ComposerQueryContext,
    ): List<ScoredComposerSuggestion> {
        if (!context.drillDirectoryPath.isNullOrBlank()) return emptyList()
        return suggestMcpServers(
            query = query,
            servers = loadEnabledServers(),
            activeInlineTokenKeys = context.activeInlineTokenKeys,
        )
    }
}

internal object McpSuggestionSupport {
    fun buildToolItems(
        server: McpServerSetting,
        activeInlineTokenKeys: Set<String>,
    ): List<ComposerSuggestionItem> {
        val serverName = server.name.ifBlank { server.id }
        return server.activeTools.map { tool ->
            val tokenKey = "mcp:${server.id}:${tool.name}"
            val desc = tool.description
                .replace(Regex("\\s+"), " ")
                .trim()
                .ifBlank { tool.title.trim() }
                .takeIf { it.isNotEmpty() }
            ComposerSuggestionItem(
                id = "mcp_tool:${server.id}:${tool.name}",
                kind = ComposerItemKind.MCP_TOOL,
                icon = ComposerItemIcon.MCP,
                title = tool.name,
                subtitle = desc,
                useMonospaceTitle = true,
                selected = tokenKey in activeInlineTokenKeys,
                payload = ComposerItemPayload.McpRef(
                    serverId = server.id,
                    serverName = serverName,
                    toolName = tool.name,
                ),
            )
        }
    }

    fun formatInlineMcpDisplayText(
        serverName: String,
        toolName: String? = null,
    ): String {
        val safeServer = serverName.trim().replace(Regex("\\s+"), "-").ifEmpty { "server" }
        val safeTool = toolName?.trim()?.replace(Regex("\\s+"), "-")?.takeIf { it.isNotEmpty() }
        return if (safeTool != null) "@MCP:$safeServer/$safeTool" else "@MCP:$safeServer"
    }
}

private fun suggestMcpServers(
    query: String,
    servers: List<McpServerSetting>,
    activeInlineTokenKeys: Set<String>,
): List<ScoredComposerSuggestion> {
    val trimmed = query.trim().removePrefix("mcp:").removePrefix("MCP:").trim()
    val activeServers = servers.filter { it.enabled && it.activeTools.isNotEmpty() }
    if (activeServers.isEmpty()) return emptyList()

    return activeServers.mapNotNull { server ->
        val activeTools = server.activeTools
        val serverName = server.name.ifBlank { server.id }
        val aliases = buildList {
            add("mcp")
            add("mcp:$serverName")
            add(server.id)
            add("服务")
            activeTools.take(8).forEach { tool ->
                add(tool.name)
                if (tool.title.isNotBlank()) add(tool.title)
            }
        }
        val match = ComposerFuzzyMatcher.match(
            query = trimmed,
            title = serverName,
            aliases = aliases,
        ) ?: return@mapNotNull null

        val previewTools = activeTools.take(3).joinToString("、") { it.name }
        val subtitle = "${activeTools.size} 个工具 · $previewTools"
        val tokenKey = "mcp:${server.id}:"
        ScoredComposerSuggestion(
            item = ComposerSuggestionItem(
                id = "at_mcp:${server.id}",
                kind = ComposerItemKind.MCP_SERVER,
                icon = ComposerItemIcon.MCP,
                title = serverName,
                subtitle = subtitle,
                sourceTag = "MCP",
                useMonospaceTitle = false,
                matchRanges = match.titleRanges,
                selected = tokenKey in activeInlineTokenKeys,
                drillable = true,
                payload = ComposerItemPayload.McpRef(
                    serverId = server.id,
                    serverName = serverName,
                    toolName = null,
                ),
            ),
            score = match.score + 12,
        )
    }.sortedByDescending { it.score }
}

// =====================================================================================
// `@` 工作区 / 项目文件与目录 Provider（支持连续下钻与面包屑）
// =====================================================================================

internal class WorkspaceFileReferenceProvider(
    private val resolveRoot: () -> ComposerWorkspaceRoot,
    private val listDirectory: suspend (String) -> List<ComposerDirectoryEntry>,
) : ComposerSuggestionProvider {
    override val id: String = "workspace_files"
    override val trigger: ComposerTriggerKind = ComposerTriggerKind.AT
    override val groupTitle: String = "工作区文件"
    override val order: Int = 0
    override val isAsyncIo: Boolean = true

    override suspend fun suggest(
        query: String,
        context: ComposerQueryContext,
    ): List<ScoredComposerSuggestion> {
        val root = context.workspaceRoot ?: resolveRoot()
        val drillDir = context.drillDirectoryPath?.takeIf { it.isNotBlank() }

        val (targetDir, nameFilter) = resolveTargetDirAndFilter(
            rootPath = root.rootPath,
            drillDirectoryPath = drillDir,
            rawQuery = query,
        )
        val entries = listDirectory(targetDir)
        if (entries.isEmpty()) return emptyList()

        return entries.mapNotNull { entry ->
            val displayName = if (entry.isDirectory) "${entry.name}/" else entry.name
            val match = ComposerFuzzyMatcher.match(
                query = nameFilter,
                title = displayName,
                aliases = listOf(entry.name),
            ) ?: return@mapNotNull null
            val alreadyAttached = entry.absolutePath in context.attachedFilePaths ||
                "file:${entry.absolutePath}" in context.activeInlineTokenKeys
            val dirBonus = if (entry.isDirectory) 10 else 0
            ScoredComposerSuggestion(
                item = ComposerSuggestionItem(
                    id = "file:${entry.absolutePath}",
                    kind = if (entry.isDirectory) ComposerItemKind.DIRECTORY else ComposerItemKind.FILE,
                    icon = if (entry.isDirectory) ComposerItemIcon.FOLDER else ComposerItemIcon.FILE,
                    title = displayName,
                    subtitle = null,
                    useMonospaceTitle = true,
                    matchRanges = match.titleRanges,
                    selected = alreadyAttached,
                    drillable = entry.isDirectory,
                    drillPath = if (entry.isDirectory) entry.absolutePath else null,
                    payload = ComposerItemPayload.FileRef(
                        displayName = entry.name,
                        absolutePath = entry.absolutePath,
                        isDirectory = entry.isDirectory,
                    ),
                ),
                score = match.score + dirBonus,
            )
        }.sortedWith(
            compareByDescending<ScoredComposerSuggestion> { it.score }
                .thenByDescending { it.item.drillable }
                .thenBy { it.item.title.lowercase() },
        )
    }

    companion object {
        fun buildBreadcrumbs(
            root: ComposerWorkspaceRoot,
            currentPath: String,
        ): List<ComposerBreadcrumb> {
            val normalizedRoot = root.rootPath.trimEnd('/')
            val normalizedCurrent = currentPath.trimEnd('/')
            val result = mutableListOf(ComposerBreadcrumb(label = root.label, path = normalizedRoot.ifEmpty { "/" }))
            if (normalizedCurrent == normalizedRoot || !normalizedCurrent.startsWith("$normalizedRoot/")) {
                return result
            }
            val relative = normalizedCurrent.removePrefix("$normalizedRoot/")
            var acc = normalizedRoot
            for (segment in relative.split('/').filter { it.isNotBlank() }) {
                acc = "$acc/$segment"
                result += ComposerBreadcrumb(label = segment, path = acc)
            }
            return result
        }

        fun relativeDisplayPath(
            rootPath: String,
            targetPath: String,
        ): String {
            val normalizedRoot = rootPath.trimEnd('/')
            val normalizedTarget = targetPath.trimEnd('/')
            return if (normalizedTarget.startsWith("$normalizedRoot/")) {
                normalizedTarget.removePrefix("$normalizedRoot/")
            } else {
                File(normalizedTarget).name.ifBlank { normalizedTarget }
            }
        }

        private fun resolveTargetDirAndFilter(
            rootPath: String,
            drillDirectoryPath: String?,
            rawQuery: String,
        ): Pair<String, String> {
            val trimmed = rawQuery.trim()
            if (!drillDirectoryPath.isNullOrBlank()) {
                val relPrefix = relativeDisplayPath(rootPath, drillDirectoryPath).trimEnd('/')
                val filter = when {
                    trimmed.isEmpty() -> ""
                    relPrefix.isNotEmpty() && trimmed.startsWith("$relPrefix/") ->
                        trimmed.removePrefix("$relPrefix/").substringAfterLast('/')
                    '/' in trimmed -> trimmed.substringAfterLast('/')
                    else -> trimmed
                }
                return drillDirectoryPath to filter
            }
            if ('/' !in trimmed) return rootPath to trimmed
            val parentRel = trimmed.substringBeforeLast('/').trim('/')
            val leafFilter = trimmed.substringAfterLast('/')
            if (parentRel.isEmpty() || ".." in parentRel.split('/')) {
                return rootPath to leafFilter
            }
            val candidate = File(rootPath, parentRel)
            return if (candidate.isDirectory) {
                candidate.path to leafFilter
            } else {
                rootPath to trimmed
            }
        }
    }
}

// =====================================================================================
// `@` 三卷心智书房与探索简报 Provider
// =====================================================================================

internal class MindVaultReferenceProvider(
    private val loadBriefs: suspend () -> List<MindBriefSummary>,
) : ComposerSuggestionProvider {
    override val id: String = "mind_vault"
    override val trigger: ComposerTriggerKind = ComposerTriggerKind.AT
    override val groupTitle: String = "记忆与简报"
    override val order: Int = 3
    override val isAsyncIo: Boolean = true

    override suspend fun suggest(
        query: String,
        context: ComposerQueryContext,
    ): List<ScoredComposerSuggestion> {
        if (!context.drillDirectoryPath.isNullOrBlank()) return emptyList()

        val volumes = listOf(
            Triple("memory", "长期记忆", listOf("memory", "mem", "记忆", "长期记忆")),
            Triple("focus", "正在跟进", listOf("focus", "关注", "跟进", "近期动态", "待办")),
            Triple("rapport", "提醒偏好", listOf("rapport", "偏好", "风格", "提醒偏好")),
        )
        val volumeResults = volumes.mapNotNull { (volume, label, aliases) ->
            val match = ComposerFuzzyMatcher.match(query = query, title = label, aliases = aliases)
                ?: return@mapNotNull null
            val key = "mind:$volume:"
            val (icon, kind, subtitle) = when (volume) {
                "memory" -> Triple(ComposerItemIcon.MEMORY, ComposerItemKind.MIND_MEMORY, "引用 MEMORY.md 长期画像")
                "focus" -> Triple(ComposerItemIcon.FOCUS, ComposerItemKind.MIND_FOCUS, "引用 FOCUS.md 正在跟进事项")
                else -> Triple(ComposerItemIcon.RAPPORT, ComposerItemKind.MIND_RAPPORT, "引用 RAPPORT.md 沟通与提醒偏好")
            }
            ScoredComposerSuggestion(
                item = ComposerSuggestionItem(
                    id = key,
                    kind = kind,
                    icon = icon,
                    title = label,
                    subtitle = subtitle,
                    matchRanges = match.titleRanges,
                    selected = key in context.activeInlineTokenKeys,
                    payload = ComposerItemPayload.MindVaultRef(
                        volume = volume,
                        slug = null,
                        displayLabel = label,
                    ),
                ),
                score = match.score + 16,
            )
        }

        val briefs = loadBriefs()
        val briefResults = briefs.mapNotNull { brief ->
            val match = ComposerFuzzyMatcher.match(
                query = query,
                title = brief.title.ifBlank { brief.slug },
                aliases = listOf(brief.slug, "brief:${brief.slug}", "简报"),
            ) ?: return@mapNotNull null
            val key = "mind:brief:${brief.slug}"
            ScoredComposerSuggestion(
                item = ComposerSuggestionItem(
                    id = key,
                    kind = ComposerItemKind.MIND_BRIEF,
                    icon = ComposerItemIcon.BRIEF,
                    title = brief.title.ifBlank { brief.slug },
                    subtitle = brief.summary.takeIf { it.isNotBlank() },
                    sourceTag = "简报",
                    matchRanges = match.titleRanges,
                    selected = key in context.activeInlineTokenKeys,
                    payload = ComposerItemPayload.MindVaultRef(
                        volume = "brief",
                        slug = brief.slug,
                        displayLabel = brief.title.ifBlank { brief.slug },
                    ),
                ),
                score = match.score + 8,
            )
        }

        return (volumeResults + briefResults).sortedByDescending { it.score }
    }
}

// =====================================================================================
// `@` 历史会话 Provider（内存列表 + Room 会话 ID 精确/前缀回查；发送后由 Runtime 从 Room 实读完整多轮历史）
// =====================================================================================

internal class ConversationReferenceProvider(
    private val findConversationById: suspend (String) -> ConversationSummaryUi? = { null },
) : ComposerSuggestionProvider {
    override val id: String = "conversations"
    override val trigger: ComposerTriggerKind = ComposerTriggerKind.AT
    override val groupTitle: String = "近期会话"
    override val order: Int = 1
    override val isAsyncIo: Boolean = true

    override suspend fun suggest(
        query: String,
        context: ComposerQueryContext,
    ): List<ScoredComposerSuggestion> {
        if (!context.drillDirectoryPath.isNullOrBlank()) return emptyList()

        val trimmed = query.trim()
        val hasExplicitPrefix = trimmed.startsWith("session:", ignoreCase = true) ||
            trimmed.startsWith("chat:", ignoreCase = true)
        val effectiveQuery = if (hasExplicitPrefix) trimmed.substringAfter(':').trim() else trimmed
        val currentProjectId = context.currentProjectId?.takeIf { it.isNotBlank() }

        val pool = context.conversations
            .asSequence()
            .filter { it.id != context.currentConversationId && (it.title.isNotBlank() || it.id.isNotBlank()) }
            .let { seq -> if (effectiveQuery.isEmpty()) seq.take(40) else seq }

        val results = mutableListOf<ScoredComposerSuggestion>()
        val seenIds = mutableSetOf<String>()
        var hasExactIdHit = false

        pool.forEachIndexed { index, conversation ->
            val displayTitle = conversation.title.ifBlank { conversation.id }
            val aliases = listOfNotNull(
                conversation.id,
                "session:${conversation.id}",
                "chat:${conversation.id}",
                conversation.projectName,
                conversation.characterName,
            )
            val match = ComposerFuzzyMatcher.match(
                query = effectiveQuery,
                title = displayTitle,
                aliases = aliases,
            ) ?: return@forEachIndexed

            val isExactId = effectiveQuery.isNotEmpty() && conversation.id.equals(effectiveQuery, ignoreCase = true)
            val isIdMatch = effectiveQuery.isNotEmpty() &&
                (isExactId || conversation.id.contains(effectiveQuery, ignoreCase = true))
            if (isExactId) hasExactIdHit = true

            val convProjectId = conversation.projectId?.takeIf { it.isNotBlank() }
            val isSameProject = currentProjectId != null && convProjectId == currentProjectId
            val isCrossProject = convProjectId != null && convProjectId != currentProjectId

            // 同项目亲和度排序：同项目 (+200) > 无项目 (+60) > 其他项目 (+0)；精确 ID 命中始终置顶 (+500)。
            val affinityBonus = when {
                isSameProject -> 200
                convProjectId == null -> 60
                else -> 0
            }
            val recencyBonus = (40 - index).coerceAtLeast(0)
            val idBonus = when {
                isExactId -> 500
                isIdMatch -> 60
                else -> 0
            }

            // 副文克制：命中 ID 展示简短 ID；跨项目展示对方项目名（同项目不重复显示自己项目名）；其余保持简洁。
            val subtitle = when {
                isIdMatch || hasExplicitPrefix -> "ID: ${abbreviateConversationId(conversation.id)}"
                isCrossProject && !conversation.projectName.isNullOrBlank() -> conversation.projectName
                else -> null
            }

            val key = "chat:${conversation.id}"
            seenIds += conversation.id
            results += ScoredComposerSuggestion(
                item = ComposerSuggestionItem(
                    id = key,
                    kind = ComposerItemKind.CONVERSATION,
                    icon = ComposerItemIcon.CHAT,
                    title = displayTitle,
                    subtitle = subtitle,
                    sourceTag = conversation.timeLabel.takeIf { it.isNotBlank() },
                    matchRanges = match.titleRanges,
                    selected = key in context.activeInlineTokenKeys,
                    payload = ComposerItemPayload.ConversationRef(
                        conversationId = conversation.id,
                        title = displayTitle,
                    ),
                ),
                score = match.score + affinityBonus + recencyBonus + idBonus,
            )
        }

        // 未在内存精确命中时，对较长非空白 ID 片段做 Room 精确/前缀回查（覆盖不在近期列表中的老会话）。
        if (!hasExactIdHit && effectiveQuery.length >= 4 && !effectiveQuery.any(Char::isWhitespace)) {
            val dbHit = findConversationById(effectiveQuery)
            if (dbHit != null && dbHit.id != context.currentConversationId && dbHit.id !in seenIds) {
                val displayTitle = dbHit.title.ifBlank { dbHit.id }
                val isExact = dbHit.id.equals(effectiveQuery, ignoreCase = true)
                val key = "chat:${dbHit.id}"
                results += ScoredComposerSuggestion(
                    item = ComposerSuggestionItem(
                        id = key,
                        kind = ComposerItemKind.CONVERSATION,
                        icon = ComposerItemIcon.CHAT,
                        title = displayTitle,
                        subtitle = "ID: ${abbreviateConversationId(dbHit.id)}",
                        sourceTag = dbHit.timeLabel.takeIf { it.isNotBlank() } ?: "历史会话",
                        matchRanges = emptyList(),
                        selected = key in context.activeInlineTokenKeys,
                        payload = ComposerItemPayload.ConversationRef(
                            conversationId = dbHit.id,
                            title = displayTitle,
                        ),
                    ),
                    score = if (isExact) 1_600 else 1_100,
                )
            }
        }

        return results.sortedByDescending { it.score }
    }

    companion object {
        internal fun abbreviateConversationId(id: String): String =
            if (id.length <= 24) id else "${id.take(14)}…${id.takeLast(6)}"
    }
}
