package io.github.mangi.eta.ui.state.composer

import io.github.mangi.eta.data.model.McpServerSetting
import io.github.mangi.eta.data.model.McpToolDefinition
import io.github.mangi.eta.ui.model.ComposerEditorSnapshot
import io.github.mangi.eta.ui.model.ComposerItemIcon
import io.github.mangi.eta.ui.model.ComposerItemKind
import io.github.mangi.eta.ui.model.ComposerItemPayload
import io.github.mangi.eta.ui.model.ComposerPopupPage
import io.github.mangi.eta.ui.model.ComposerPopupStatus
import io.github.mangi.eta.ui.model.ComposerSuggestionItem
import io.github.mangi.eta.ui.model.ComposerTriggerKind
import io.github.mangi.eta.ui.model.ConversationModeUi
import io.github.mangi.eta.ui.model.ConversationSummaryUi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposerAutocompleteControllerTest {

    @Test
    fun dropsStaleGenerationAndKeepsSwrItemsWhileRefreshing() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val firstGate = CompletableDeferred<Unit>()
        val secondGate = CompletableDeferred<Unit>()

        val slowProvider = object : ComposerSuggestionProvider {
            override val id = "slow"
            override val trigger = ComposerTriggerKind.AT
            override val groupTitle = "文件"
            override val order = 1
            override val isAsyncIo = true

            override suspend fun suggest(query: String, context: ComposerQueryContext): List<ScoredComposerSuggestion> {
                if (query == "a") {
                    firstGate.await()
                    return listOf(fakeFile("a_old.kt"))
                }
                if (query == "ab") {
                    secondGate.await()
                    return listOf(fakeFile("ab_new.kt"))
                }
                return emptyList()
            }
        }

        val controller = ComposerAutocompleteController(
            scope = scope,
            registry = ComposerSuggestionRegistry(listOf(slowProvider)),
            queryContextProvider = { ComposerQueryContext() },
            ioDispatcher = Dispatchers.Unconfined,
            ioDebounceMs = 0L,
            skeletonDelayMs = 5_000L,
        )

        // 先发起 query="a" 并完成，填充首屏数据。
        controller.onEditorSnapshotChanged(ComposerEditorSnapshot("@a", 2, 2))
        firstGate.complete(Unit)
        delay(20)
        assertEquals(listOf("file:/w/a_old.kt"), controller.state.value.popup.flattenedItems.map { it.id })

        // 再收窄为 "@ab"：在 secondGate 未放行前，SWR 保留旧项防闪烁且标记 isRefreshing=true。
        controller.onEditorSnapshotChanged(ComposerEditorSnapshot("@ab", 3, 3))
        assertTrue(controller.state.value.popup.isRefreshing)
        assertEquals(listOf("file:/w/a_old.kt"), controller.state.value.popup.flattenedItems.map { it.id })

        secondGate.complete(Unit)
        delay(20)
        assertFalse(controller.state.value.popup.isRefreshing)
        assertEquals(listOf("file:/w/ab_new.kt"), controller.state.value.popup.flattenedItems.map { it.id })

        scope.cancel()
    }

    @Test
    fun slashExcludesMcpAndAtOrdersFilesConversationsMcpMindWithProjectAffinity() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val githubServer = McpServerSetting(
            id = "srv-gh",
            name = "GitHub",
            url = "https://mcp.example.com",
            enabled = true,
            tools = listOf(
                McpToolDefinition(name = "search_code", description = "搜索仓库代码", inputSchemaJson = "{}"),
                McpToolDefinition(name = "create_issue", description = "创建议题", inputSchemaJson = "{}"),
                McpToolDefinition(name = "disabled_tool", description = "未启用", inputSchemaJson = "{}"),
            ),
            enabledToolNames = setOf("search_code", "create_issue"),
        )
        val servers = listOf(githubServer)
        val root = ComposerWorkspaceRoot(label = "工作区", rootPath = "/w")
        val otherProjConv = ConversationSummaryUi(
            id = "conv-other-proj",
            title = "其他项目讨论",
            preview = "别处",
            timeLabel = "1分钟前",
            mode = ConversationModeUi.Chat,
            projectId = "proj-b",
            projectName = "Beta 项目",
        )
        val noProjConv = ConversationSummaryUi(
            id = "conv-no-proj",
            title = "无项目闲聊",
            preview = "闲聊",
            timeLabel = "5分钟前",
            mode = ConversationModeUi.Chat,
            projectId = null,
        )
        val sameProjConv = ConversationSummaryUi(
            id = "conv-same-proj",
            title = "同项目迭代",
            preview = "本项",
            timeLabel = "10分钟前",
            mode = ConversationModeUi.Chat,
            projectId = "proj-a",
            projectName = "Alpha 项目",
        )
        val controller = ComposerAutocompleteController(
            scope = scope,
            registry = ComposerSuggestionRegistry(
                providers = listOf(
                    BuiltinSlashCommandProvider(),
                    WorkspaceFileReferenceProvider(
                        resolveRoot = { root },
                        listDirectory = { listOf(ComposerDirectoryEntry("README.md", "/w/README.md", false)) },
                    ),
                    ConversationReferenceProvider(),
                    McpReferenceProvider { servers },
                    MindVaultReferenceProvider { emptyList() },
                ),
                loadEnabledMcpServers = { servers },
            ),
            queryContextProvider = {
                ComposerQueryContext(
                    hasMessages = false,
                    canCompactContext = true,
                    currentConversationId = "conv-1",
                    currentProjectId = "proj-a",
                    conversations = listOf(otherProjConv, noProjConv, sameProjConv),
                    workspaceRoot = root,
                )
            },
            ioDispatcher = Dispatchers.Unconfined,
            ioDebounceMs = 0L,
        )

        // 1. `/` 仅含动作指令（不含 /mcp、/new、/think、/model、空会话 /export），绝不出现 MCP 分组。
        controller.onEditorSnapshotChanged(ComposerEditorSnapshot("/", 1, 1))
        delay(20)
        assertEquals(ComposerPopupStatus.READY, controller.state.value.popup.status)
        assertEquals(listOf("builtin_commands"), controller.state.value.popup.groups.map { it.id })
        val builtinIds = controller.state.value.popup.flattenedItems.map { it.id }
        assertEquals(3, builtinIds.size)
        assertFalse(builtinIds.any { it in setOf("cmd:mcp", "cmd:new", "cmd:think", "cmd:model", "cmd:export") })

        // 2. `@` 严格排序：工作区文件 (0) -> 近期会话 (1) -> MCP (2) -> 记忆与简报 (3)，无设备锚点。
        controller.onEditorSnapshotChanged(ComposerEditorSnapshot("@", 1, 1))
        delay(20)
        assertEquals(
            listOf("workspace_files", "conversations", "mcp_references", "mind_vault"),
            controller.state.value.popup.groups.map { it.id },
        )

        // 3. 历史会话按同项目亲和度排序：同项目 > 无项目 > 其他项目；同项目不重复显示自己项目名，跨项目展示对方项目名。
        val convGroup = controller.state.value.popup.groups.first { it.id == "conversations" }
        assertEquals(
            listOf("chat:conv-same-proj", "chat:conv-no-proj", "chat:conv-other-proj"),
            convGroup.items.map { it.id },
        )
        assertNull(convGroup.items[0].subtitle)
        assertNull(convGroup.items[1].subtitle)
        assertEquals("Beta 项目", convGroup.items[2].subtitle)

        val mcpGroup = controller.state.value.popup.groups.first { it.id == "mcp_references" }
        val ghItem = mcpGroup.items.single()
        assertTrue(ghItem.drillable)
        assertEquals("GitHub", ghItem.title)

        // 4. 点击右侧箭头原地切入 MCP 工具二级页，仅展示已启用工具。
        controller.onDrillItem(ghItem)
        delay(20)
        val mcpPage = controller.state.value.popup.page as ComposerPopupPage.McpTools
        assertEquals("srv-gh", mcpPage.serverId)
        assertEquals(listOf("search_code", "create_issue"), controller.state.value.popup.flattenedItems.map { it.title })

        // 5. 点选具体工具落为标准 `@` 引用胶囊（无 `/` 声明态 Ghost 提示）。
        val searchTool = controller.state.value.popup.flattenedItems.first { it.title == "search_code" }
        controller.onSelectSuggestion(searchTool)
        assertFalse(controller.state.value.popup.isVisible)
        assertEquals("@MCP:GitHub/search_code ", controller.state.value.pendingTextEdit?.replacement)
        assertNull(controller.state.value.ghostArgumentHint)
        val token = controller.state.value.inlineTokens.single()
        assertEquals(ComposerTriggerKind.AT, token.triggerKind)
        val payload = token.payload as ComposerItemPayload.McpRef
        assertEquals("srv-gh", payload.serverId)
        assertEquals("search_code", payload.toolName)

        scope.cancel()
    }

    @Test
    fun drillsDirectoryWithBreadcrumbsAndRespectsDismissedHit() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val root = ComposerWorkspaceRoot(label = "工作区", rootPath = "/w")
        val fs = mapOf(
            "/w" to listOf(
                ComposerDirectoryEntry("src", "/w/src", isDirectory = true),
                ComposerDirectoryEntry("README.md", "/w/README.md", isDirectory = false),
            ),
            "/w/src" to (1..8).map { idx ->
                ComposerDirectoryEntry("File$idx.kt", "/w/src/File$idx.kt", isDirectory = false)
            },
        )
        val fileProvider = WorkspaceFileReferenceProvider(
            resolveRoot = { root },
            listDirectory = { path -> fs[path].orEmpty() },
        )
        val controller = ComposerAutocompleteController(
            scope = scope,
            registry = ComposerSuggestionRegistry(listOf(fileProvider)),
            queryContextProvider = { ComposerQueryContext(workspaceRoot = root) },
            ioDispatcher = Dispatchers.Unconfined,
            ioDebounceMs = 0L,
        )

        controller.onEditorSnapshotChanged(ComposerEditorSnapshot("@", 1, 1))
        delay(20)
        val srcDir = controller.state.value.popup.flattenedItems.first { it.id == "file:/w/src" }
        assertTrue(srcDir.drillable)

        controller.onDrillItem(srcDir)
        val drillPage = controller.state.value.popup.page as ComposerPopupPage.DirectoryBrowse
        assertEquals("/w/src", drillPage.currentPath)
        assertEquals(listOf("工作区", "src"), drillPage.breadcrumbs.map { it.label })
        assertEquals("@src/", controller.state.value.pendingTextEdit?.replacement)

        // 编辑器应用 `@src/` 后，钻取模式上限为 6 条。
        controller.onEditorSnapshotChanged(ComposerEditorSnapshot("@src/", 5, 5))
        delay(20)
        assertEquals(6, controller.state.value.popup.flattenedItems.size)

        // 显式关闭后，同一快照不再重弹。
        controller.dismissPopup()
        assertFalse(controller.state.value.popup.isVisible)
        controller.onEditorSnapshotChanged(ComposerEditorSnapshot("@src/", 5, 5))
        assertFalse(controller.state.value.popup.isVisible)
        assertNull(controller.state.value.popup.activeHit)

        scope.cancel()
    }

    @Test
    fun preservesInsertedInlineTokenWhenStaleSnapshotArrivesBeforePendingEditLands() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = ComposerAutocompleteController(
            scope = scope,
            registry = ComposerSuggestionRegistry(listOf(MindVaultReferenceProvider { emptyList() })),
            queryContextProvider = { ComposerQueryContext() },
            ioDispatcher = Dispatchers.Unconfined,
            ioDebounceMs = 0L,
        )

        controller.onEditorSnapshotChanged(ComposerEditorSnapshot("看看 @记", 5, 5))
        delay(20)
        val memItem = controller.state.value.popup.flattenedItems.first { it.id == "mind:memory:" }
        controller.onSelectSuggestion(memItem)

        val pendingVersion = controller.state.value.pendingTextEdit!!.version
        assertEquals(1, controller.state.value.inlineTokens.size)
        assertEquals("@长期记忆", controller.state.value.inlineTokens.single().displayText)

        // 模拟 IME 在 LaunchedEffect 应用文本前发出一次旧文本快照（如提交组合区/失焦）。
        controller.onEditorSnapshotChanged(ComposerEditorSnapshot("看看 @记", 5, 5))
        assertEquals(
            "pendingTextEdit 未落地前旧快照不得误删新插入胶囊",
            1,
            controller.state.value.inlineTokens.size,
        )

        // 文本正式落地并消费指令后，新快照校验通过且胶囊完整保留。
        controller.onTextEditConsumed(pendingVersion)
        controller.onEditorSnapshotChanged(ComposerEditorSnapshot("看看 @长期记忆 ", 9, 9))
        assertEquals(1, controller.state.value.inlineTokens.size)
        assertEquals(3, controller.state.value.inlineTokens.single().start)
        assertEquals(8, controller.state.value.inlineTokens.single().end)

        scope.cancel()
    }

    @Test
    fun findsConversationByExactIdInMemoryAndFallsBackToDatabaseForOlderSessions() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val recentConv = ConversationSummaryUi(
            id = "conv-recent-1234",
            title = "近期讨论",
            preview = "最新一条预览",
            timeLabel = "刚刚",
            mode = ConversationModeUi.Chat,
        )
        val archivedOldConv = ConversationSummaryUi(
            id = "conv-old-9f8e7d6c",
            title = "上个月的架构评审",
            preview = "",
            timeLabel = "",
            mode = ConversationModeUi.Chat,
        )
        var queriedDbId: String? = null
        val provider = ConversationReferenceProvider(
            findConversationById = { queryId ->
                queriedDbId = queryId
                if (archivedOldConv.id.startsWith(queryId, ignoreCase = true)) archivedOldConv else null
            },
        )
        val controller = ComposerAutocompleteController(
            scope = scope,
            registry = ComposerSuggestionRegistry(listOf(provider)),
            queryContextProvider = {
                ComposerQueryContext(
                    currentConversationId = "conv-current",
                    conversations = listOf(recentConv),
                )
            },
            ioDispatcher = Dispatchers.Unconfined,
            ioDebounceMs = 0L,
        )

        // 1. 内存按 `session:` 前缀 + ID 精准命中，副文显示简短 ID 核对提示，不触发 DB 回查。
        controller.onEditorSnapshotChanged(ComposerEditorSnapshot("@session:conv-recent-1234", 25, 25))
        delay(20)
        val memItem = controller.state.value.popup.flattenedItems.single()
        assertEquals("近期讨论", memItem.title)
        assertEquals("ID: conv-recent-1234", memItem.subtitle)
        assertNull(queriedDbId)

        // 2. 粘贴不在内存近期列表中的老会话 ID（支持前缀），自动回查 DB 命中。
        controller.onEditorSnapshotChanged(ComposerEditorSnapshot("@conv-old-9f8e", 14, 14))
        delay(20)
        assertEquals("conv-old-9f8e", queriedDbId)
        val dbItem = controller.state.value.popup.flattenedItems.single()
        assertEquals("上个月的架构评审", dbItem.title)
        assertEquals("ID: conv-old-9f8e7d6c", dbItem.subtitle)
        val payload = dbItem.payload as ComposerItemPayload.ConversationRef
        assertEquals("conv-old-9f8e7d6c", payload.conversationId)

        scope.cancel()
    }

    @Test
    fun hidesNonMessageSlashCommandsWhileEditingHistoryMessage() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = ComposerAutocompleteController(
            scope = scope,
            registry = ComposerSuggestionRegistry(listOf(BuiltinSlashCommandProvider())),
            queryContextProvider = { ComposerQueryContext(isEditingMessage = true) },
            ioDispatcher = Dispatchers.Unconfined,
            ioDebounceMs = 0L,
        )

        controller.onEditorSnapshotChanged(ComposerEditorSnapshot("/", 1, 1))
        assertTrue(controller.state.value.popup.flattenedItems.isEmpty())
        scope.cancel()
    }

    private fun fakeFile(name: String): ScoredComposerSuggestion = ScoredComposerSuggestion(
        item = ComposerSuggestionItem(
            id = "file:/w/$name",
            kind = ComposerItemKind.FILE,
            icon = ComposerItemIcon.FILE,
            title = name,
            useMonospaceTitle = true,
            payload = ComposerItemPayload.FileRef(name, "/w/$name", false),
        ),
        score = 800,
    )
}
