package io.github.mangi.eta.ui.state.composer

import io.github.mangi.eta.ui.model.ComposerBreadcrumb
import io.github.mangi.eta.ui.model.ComposerCallbacks
import io.github.mangi.eta.ui.model.ComposerDismissedHit
import io.github.mangi.eta.ui.model.ComposerEditorSnapshot
import io.github.mangi.eta.ui.model.ComposerInlineToken
import io.github.mangi.eta.ui.model.ComposerItemPayload
import io.github.mangi.eta.ui.model.ComposerPopupPage
import io.github.mangi.eta.ui.model.ComposerPopupStatus
import io.github.mangi.eta.ui.model.ComposerPopupUiState
import io.github.mangi.eta.ui.model.ComposerSuggestionGroup
import io.github.mangi.eta.ui.model.ComposerSuggestionItem
import io.github.mangi.eta.ui.model.ComposerTextEditCommand
import io.github.mangi.eta.ui.model.ComposerTokenDeletePolicy
import io.github.mangi.eta.ui.model.ComposerTriggerGuard
import io.github.mangi.eta.ui.model.ComposerTriggerHit
import io.github.mangi.eta.ui.model.ComposerTriggerKind
import io.github.mangi.eta.ui.model.ComposerUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Composer 自动补全与内联胶囊核心控制器：
 * - 单调递增 `generation` 丢弃过期异步结果；
 * - SWR（Stale-While-Revalidate）同源收窄时保留旧候选防闪烁，首次空载超 180ms 才显骨架；
 * - 异步 IO 源 20ms 防抖 + `Job` 取消防竞态；
 * - 首组防抢焦（靠前分组未就绪前，晚到快分组不抢占默认高亮）；
 * - 空查询每组上限 3 条、目录钻取上限 6 条、筛选态扁平上限 12 条；
 * - 支持 MCP 服务器工具原地二级页与 `@` 目录连续下钻 + 顶部面包屑。
 */
internal class ComposerAutocompleteController(
    private val scope: CoroutineScope,
    private val registry: ComposerSuggestionRegistry,
    private val queryContextProvider: () -> ComposerQueryContext,
    private val onExecuteBuiltinCommand: (commandId: String) -> Unit = {},
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val ioDebounceMs: Long = DEFAULT_IO_DEBOUNCE_MS,
    private val skeletonDelayMs: Long = DEFAULT_SKELETON_DELAY_MS,
    private val onStateChanged: (ComposerUiState) -> Unit = {},
) {
    private val _state = MutableStateFlow(ComposerUiState())
    val state: StateFlow<ComposerUiState> = _state.asStateFlow()

    private var latestSnapshot = ComposerEditorSnapshot(text = "", selectionStart = 0, selectionEnd = 0)
    private var expectedPostEditText: String? = null
    private var dismissedHit: ComposerDismissedHit? = null
    private var generationCounter = 0L
    private var editVersionCounter = 0L
    private var queryJob: Job? = null
    private var skeletonJob: Job? = null

    val callbacks: ComposerCallbacks = ComposerCallbacks(
        onEditorSnapshotChanged = ::onEditorSnapshotChanged,
        onSelectSuggestion = ::onSelectSuggestion,
        onDrillItem = ::onDrillItem,
        onNavigateBreadcrumb = ::onNavigateBreadcrumb,
        onNavigateBackSubpage = ::onNavigateBackSubpage,
        onDismissPopup = ::dismissPopup,
        onTriggerShortcut = ::onTriggerShortcut,
        onMoveHighlight = ::moveHighlight,
        onConfirmHighlighted = ::confirmHighlighted,
        onTextEditConsumed = ::onTextEditConsumed,
        onSyncInlineTokens = ::onSyncInlineTokens,
        onClearArmedToken = ::clearArmedToken,
    )

    /** 切换会话、新建对话或发送清空草稿时重置全部编辑期状态。 */
    fun reset(
        initialTokens: List<ComposerInlineToken> = emptyList(),
        initialText: String = "",
    ) {
        cancelQueries()
        dismissedHit = null
        expectedPostEditText = null
        latestSnapshot = ComposerEditorSnapshot(
            text = initialText,
            selectionStart = initialText.length,
            selectionEnd = initialText.length,
        )
        val reconciled = ComposerInlineTokenTracker.reconcile(initialTokens, initialText)
        publish(
            ComposerUiState(
                popup = ComposerPopupUiState(),
                inlineTokens = reconciled,
                armedTokenId = null,
                draftRev = _state.value.draftRev + 1,
                ghostArgumentHint = ComposerInlineTokenTracker.resolveGhostArgumentHint(
                    text = initialText,
                    tokens = reconciled,
                    isComposing = false,
                ),
                pendingTextEdit = null,
            ),
        )
    }

    /** 由 BTF2 `InputTransformation` 同步更新内联 Token 与两步预删高亮态。 */
    fun onSyncInlineTokens(
        tokens: List<ComposerInlineToken>,
        armedTokenId: String?,
    ) {
        val current = _state.value
        if (current.inlineTokens == tokens && current.armedTokenId == armedTokenId) return
        publish(
            current.copy(
                inlineTokens = tokens,
                armedTokenId = armedTokenId,
                draftRev = current.draftRev + 1,
                ghostArgumentHint = ComposerInlineTokenTracker.resolveGhostArgumentHint(
                    text = latestSnapshot.text,
                    tokens = tokens,
                    isComposing = latestSnapshot.isComposing,
                ),
            ),
        )
    }

    fun clearArmedToken() {
        val current = _state.value
        if (current.armedTokenId == null) return
        publish(current.copy(armedTokenId = null))
    }

    /** 编辑器文本、光标或 IME 组合区变化时调用（驱动触发检测与 SWR 补全）。 */
    fun onEditorSnapshotChanged(snapshot: ComposerEditorSnapshot) {
        latestSnapshot = snapshot
        var current = _state.value
        val pendingEdit = current.pendingTextEdit
        if (pendingEdit != null) {
            val expected = expectedPostEditText
            if (expected != null && snapshot.text == expected) {
                expectedPostEditText = null
                current = current.copy(pendingTextEdit = null)
                publish(current)
            } else {
                // 待下发文本改写尚未落地，跳过破坏性 reconcile 与查询，防止旧快照把刚插入的胶囊清空。
                return
            }
        }
        val reconciledTokens = ComposerInlineTokenTracker.reconcile(current.inlineTokens, snapshot.text)
        val ghostHint = ComposerInlineTokenTracker.resolveGhostArgumentHint(
            text = snapshot.text,
            tokens = reconciledTokens,
            isComposing = snapshot.isComposing,
        )
        val nextArmed = current.armedTokenId?.takeIf { armedId ->
            !snapshot.isComposing &&
                snapshot.isSelectionCollapsed &&
                reconciledTokens.any { it.id == armedId && snapshot.selectionEnd == it.end }
        }

        val queryContext = queryContextProvider()
        val guard = resolveGuard(reconciledTokens)
        val hit = ComposerTriggerDetector.detect(
            text = snapshot.text,
            cursor = snapshot.selectionStart,
            selectionEnd = snapshot.selectionEnd,
            guard = guard,
            inlineTokens = reconciledTokens,
            dismissed = dismissedHit,
        )

        if (dismissedHit != null && hit != null && !ComposerTriggerDetector.isDismissed(hit, dismissedHit)) {
            dismissedHit = null
        } else if (dismissedHit != null && hit == null) {
            val rawWithoutDismiss = ComposerTriggerDetector.detect(
                text = snapshot.text,
                cursor = snapshot.selectionStart,
                selectionEnd = snapshot.selectionEnd,
                guard = guard,
                inlineTokens = reconciledTokens,
                dismissed = null,
            )
            if (rawWithoutDismiss == null || !ComposerTriggerDetector.isDismissed(rawWithoutDismiss, dismissedHit)) {
                dismissedHit = null
            }
        }

        val syncedState = current.copy(
            inlineTokens = reconciledTokens,
            armedTokenId = nextArmed,
            ghostArgumentHint = ghostHint,
        )

        if (hit == null) {
            cancelQueries()
            if (syncedState.popup.isVisible || syncedState != current) {
                publish(syncedState.copy(popup = ComposerPopupUiState()))
            }
            return
        }

        val existingPage = syncedState.popup.page
        val nextPage = when {
            existingPage is ComposerPopupPage.McpTools && hit.kind != ComposerTriggerKind.AT ->
                ComposerPopupPage.Root
            existingPage is ComposerPopupPage.McpTools && hit.query != syncedState.popup.query ->
                ComposerPopupPage.Root
            existingPage is ComposerPopupPage.DirectoryBrowse && hit.kind != ComposerTriggerKind.AT ->
                ComposerPopupPage.Root
            existingPage is ComposerPopupPage.DirectoryBrowse && hit.query.isEmpty() ->
                ComposerPopupPage.Root
            else -> existingPage
        }

        if (nextPage is ComposerPopupPage.McpTools) {
            publish(syncedState.copy(popup = syncedState.popup.copy(activeHit = hit)))
            return
        }

        startQuery(
            baseState = syncedState,
            hit = hit,
            page = nextPage,
            context = queryContext,
        )
    }

    /** `+` 菜单或长按 `+` 单手触发 `/` 或 `@`。 */
    fun onTriggerShortcut(kind: ComposerTriggerKind) {
        dismissedHit = null
        val snapshot = latestSnapshot
        val text = snapshot.text
        val start = snapshot.selectionStart.coerceIn(0, text.length)
        val end = snapshot.selectionEnd.coerceIn(start, text.length)
        val triggerChar = if (kind == ComposerTriggerKind.SLASH) "/" else "@"

        val needsLeadingSpace = start > 0 && !text[start - 1].isWhitespace() &&
            text[start - 1] !in setOf('(', '[', '{', '（', '【', '，', '。', '、')
        val insertion = if (needsLeadingSpace) " $triggerChar" else triggerChar
        emitTextEdit(
            replaceStart = start,
            replaceEnd = end,
            replacement = insertion,
        )
    }

    /** 点选候选项：按类型执行即时动作或落成内联胶囊。 */
    fun onSelectSuggestion(item: ComposerSuggestionItem) {
        if (!item.enabled) return
        val current = _state.value
        val activeHit = current.popup.activeHit
        val context = queryContextProvider()

        when (val payload = item.payload) {
            is ComposerItemPayload.BuiltinCommand -> {
                closePopupSilently()
                clearActiveHitText(activeHit)
                onExecuteBuiltinCommand(payload.commandId)
            }

            is ComposerItemPayload.Skill -> {
                insertInlineTokenForHit(
                    hit = activeHit,
                    displayText = "/${payload.skillId}",
                    triggerKind = ComposerTriggerKind.SLASH,
                    useMonospace = true,
                    deletePolicy = ComposerTokenDeletePolicy.ARMED_TWO_STEP,
                    payload = payload,
                    argumentHint = "输入任务说明，或直接发送",
                )
            }

            is ComposerItemPayload.McpRef -> {
                val displayText = McpSuggestionSupport.formatInlineMcpDisplayText(
                    serverName = payload.serverName,
                    toolName = payload.toolName,
                )
                insertInlineTokenForHit(
                    hit = activeHit,
                    displayText = displayText,
                    triggerKind = ComposerTriggerKind.AT,
                    useMonospace = true,
                    deletePolicy = ComposerTokenDeletePolicy.ARMED_TWO_STEP,
                    payload = payload,
                )
            }

            is ComposerItemPayload.FileRef -> {
                val root = context.workspaceRoot
                val label = if (root != null) {
                    val rel = WorkspaceFileReferenceProvider.relativeDisplayPath(root.rootPath, payload.absolutePath)
                    if (payload.isDirectory && !rel.endsWith('/')) "$rel/" else rel
                } else {
                    if (payload.isDirectory) "${payload.displayName}/" else payload.displayName
                }
                val formatted = if (' ' in label) "@\"$label\"" else "@$label"
                insertInlineTokenForHit(
                    hit = activeHit,
                    displayText = formatted,
                    triggerKind = ComposerTriggerKind.AT,
                    useMonospace = true,
                    deletePolicy = ComposerTokenDeletePolicy.ARMED_TWO_STEP,
                    payload = payload,
                )
            }

            is ComposerItemPayload.MindVaultRef -> {
                val isBrief = payload.volume == "brief" && !payload.slug.isNullOrBlank()
                val displayText = if (isBrief) "@简报:${payload.displayLabel}" else "@${payload.displayLabel}"
                insertInlineTokenForHit(
                    hit = activeHit,
                    displayText = displayText,
                    triggerKind = ComposerTriggerKind.AT,
                    useMonospace = false,
                    deletePolicy = if (isBrief) {
                        ComposerTokenDeletePolicy.ARMED_TWO_STEP
                    } else {
                        ComposerTokenDeletePolicy.ATOMIC_ONE_STEP
                    },
                    payload = payload,
                )
            }

            is ComposerItemPayload.ConversationRef -> {
                val cleanTitle = payload.title.replace(Regex("\\s+"), " ").trim().take(24)
                insertInlineTokenForHit(
                    hit = activeHit,
                    displayText = "@$cleanTitle",
                    triggerKind = ComposerTriggerKind.AT,
                    useMonospace = false,
                    deletePolicy = ComposerTokenDeletePolicy.ARMED_TWO_STEP,
                    payload = payload,
                )
            }
        }
    }

    /** 统一下钻入口：MCP 服务器行滑入工具列表二级页，目录行连续下钻并更新面包屑。 */
    fun onDrillItem(item: ComposerSuggestionItem) {
        when (val payload = item.payload) {
            is ComposerItemPayload.McpRef -> openMcpToolsSubpage(payload.serverId, payload.serverName)
            else -> drillDirectory(item)
        }
    }

    private fun openMcpToolsSubpage(
        serverId: String,
        serverName: String,
    ) {
        val current = _state.value
        val activeHit = current.popup.activeHit ?: return
        cancelQueries()
        val gen = ++generationCounter
        val subpage = ComposerPopupPage.McpTools(serverId = serverId, serverName = serverName)
        publish(
            current.copy(
                popup = ComposerPopupUiState(
                    status = ComposerPopupStatus.LOADING,
                    triggerKind = activeHit.kind,
                    activeHit = activeHit,
                    query = activeHit.query,
                    isFiltered = false,
                    groups = emptyList(),
                    highlightedItemId = null,
                    isRefreshing = true,
                    showSkeleton = false,
                    page = subpage,
                    generation = gen,
                ),
            ),
        )
        queryJob = scope.launch {
            try {
                val server = withContext(ioDispatcher) { registry.loadMcpServer(serverId) }
                if (gen != generationCounter) return@launch
                val activeKeys = _state.value.inlineTokens.mapTo(mutableSetOf()) {
                    ComposerInlineTokenTracker.dedupeKey(it.payload)
                }
                val toolItems = server?.let { McpSuggestionSupport.buildToolItems(it, activeKeys) }.orEmpty()
                val groups = if (toolItems.isEmpty()) {
                    emptyList()
                } else {
                    listOf(
                        ComposerSuggestionGroup(
                            id = "mcp_tools:$serverId",
                            title = "",
                            order = 0,
                            items = toolItems,
                        ),
                    )
                }
                publish(
                    _state.value.copy(
                        popup = ComposerPopupUiState(
                            status = if (groups.isEmpty()) ComposerPopupStatus.EMPTY else ComposerPopupStatus.READY,
                            triggerKind = activeHit.kind,
                            activeHit = activeHit,
                            query = activeHit.query,
                            isFiltered = false,
                            groups = groups,
                            highlightedItemId = toolItems.firstOrNull()?.id,
                            isRefreshing = false,
                            showSkeleton = false,
                            page = subpage,
                            generation = gen,
                        ),
                    ),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                if (gen != generationCounter) return@launch
                publish(
                    _state.value.copy(
                        popup = _state.value.popup.copy(
                            status = ComposerPopupStatus.EMPTY,
                            isRefreshing = false,
                            showSkeleton = false,
                        ),
                    ),
                )
            }
        }
    }

    private fun drillDirectory(item: ComposerSuggestionItem) {
        val targetPath = item.drillPath ?: return
        val current = _state.value
        val hit = current.popup.activeHit ?: return
        val context = queryContextProvider()
        val root = context.workspaceRoot ?: return
        val breadcrumbs = WorkspaceFileReferenceProvider.buildBreadcrumbs(root, targetPath)
        val relPath = WorkspaceFileReferenceProvider.relativeDisplayPath(root.rootPath, targetPath)
            .trimEnd('/') + "/"
        val replacement = if (' ' in relPath) "@\"$relPath" else "@$relPath"
        val replaceEnd = resolveClearTailEnd(hit)

        val nextPage = ComposerPopupPage.DirectoryBrowse(
            rootLabel = root.label,
            currentPath = targetPath,
            breadcrumbs = breadcrumbs,
        )
        publish(
            current.copy(
                popup = current.popup.copy(page = nextPage, isRefreshing = true),
            ),
        )
        emitTextEdit(
            replaceStart = hit.triggerStart,
            replaceEnd = replaceEnd,
            replacement = replacement,
        )
    }

    /** 点击顶部面包屑任一节点回退目录。 */
    fun onNavigateBreadcrumb(breadcrumb: ComposerBreadcrumb) {
        val current = _state.value
        val hit = current.popup.activeHit ?: return
        val context = queryContextProvider()
        val root = context.workspaceRoot ?: return
        val normalizedRoot = root.rootPath.trimEnd('/')
        val normalizedTarget = breadcrumb.path.trimEnd('/')
        val replaceEnd = resolveClearTailEnd(hit)

        if (normalizedTarget == normalizedRoot || normalizedTarget.isEmpty()) {
            publish(current.copy(popup = current.popup.copy(page = ComposerPopupPage.Root, isRefreshing = true)))
            emitTextEdit(
                replaceStart = hit.triggerStart,
                replaceEnd = replaceEnd,
                replacement = "@",
            )
        } else {
            val breadcrumbs = WorkspaceFileReferenceProvider.buildBreadcrumbs(root, normalizedTarget)
            val relPath = WorkspaceFileReferenceProvider.relativeDisplayPath(root.rootPath, normalizedTarget)
                .trimEnd('/') + "/"
            val replacement = if (' ' in relPath) "@\"$relPath" else "@$relPath"
            val nextPage = ComposerPopupPage.DirectoryBrowse(
                rootLabel = root.label,
                currentPath = normalizedTarget,
                breadcrumbs = breadcrumbs,
            )
            publish(current.copy(popup = current.popup.copy(page = nextPage, isRefreshing = true)))
            emitTextEdit(
                replaceStart = hit.triggerStart,
                replaceEnd = replaceEnd,
                replacement = replacement,
            )
        }
    }

    /** 从 MCP 工具二级页或目录钻取页返回上一级。 */
    fun onNavigateBackSubpage() {
        val current = _state.value
        val hit = current.popup.activeHit
        when (val page = current.popup.page) {
            is ComposerPopupPage.McpTools -> {
                if (hit == null) {
                    dismissPopup()
                } else {
                    startQuery(
                        baseState = current,
                        hit = hit,
                        page = ComposerPopupPage.Root,
                        context = queryContextProvider(),
                    )
                }
            }
            is ComposerPopupPage.DirectoryBrowse -> {
                val parentBreadcrumb = page.breadcrumbs.dropLast(1).lastOrNull()
                if (parentBreadcrumb != null) {
                    onNavigateBreadcrumb(parentBreadcrumb)
                } else {
                    dismissPopup()
                }
            }
            ComposerPopupPage.Root -> dismissPopup()
        }
    }

    /** 用户按系统返回 / Esc / 点击外部关闭面板，记录 `DismissedHit` 防止同一 token 重弹。 */
    fun dismissPopup() {
        cancelQueries()
        val current = _state.value
        current.popup.activeHit?.let { hit ->
            dismissedHit = ComposerTriggerDetector.toDismissedHit(hit)
        }
        if (current.popup.isVisible) {
            publish(current.copy(popup = ComposerPopupUiState()))
        }
    }

    /** 外接键盘上下方向键移动高亮项。 */
    fun moveHighlight(delta: Int) {
        val popup = _state.value.popup
        if (!popup.isVisible) return
        val enabledItems = popup.flattenedItems.filter { it.enabled }
        if (enabledItems.isEmpty()) return
        val currentIdx = enabledItems.indexOfFirst { it.id == popup.highlightedItemId }
        val nextIdx = if (currentIdx < 0) {
            0
        } else {
            (currentIdx + delta).mod(enabledItems.size)
        }
        publish(
            _state.value.copy(
                popup = popup.copy(highlightedItemId = enabledItems[nextIdx].id),
            ),
        )
    }

    /** 外接键盘 Enter / Tab 确认当前高亮项；若 SWR 正在等待首组更新则安全吞掉防止误选。 */
    fun confirmHighlighted(): Boolean {
        val popup = _state.value.popup
        if (!popup.isVisible) return false
        if (popup.isRefreshing && popup.highlightedItemId == null) return true
        val target = popup.flattenedItems.firstOrNull { it.id == popup.highlightedItemId && it.enabled }
            ?: popup.flattenedItems.firstOrNull { it.enabled }
            ?: return false
        onSelectSuggestion(target)
        return true
    }

    fun onTextEditConsumed(version: Long) {
        val current = _state.value
        if (current.pendingTextEdit?.version == version) {
            expectedPostEditText = null
            publish(current.copy(pendingTextEdit = null))
        }
    }

    private fun startQuery(
        baseState: ComposerUiState,
        hit: ComposerTriggerHit,
        page: ComposerPopupPage,
        context: ComposerQueryContext,
    ) {
        cancelQueries()
        val gen = ++generationCounter
        val isDrillMode = page is ComposerPopupPage.DirectoryBrowse
        val effectiveContext = context.copy(
            activeInlineTokenKeys = baseState.inlineTokens.mapTo(mutableSetOf()) {
                ComposerInlineTokenTracker.dedupeKey(it.payload)
            },
            drillDirectoryPath = (page as? ComposerPopupPage.DirectoryBrowse)?.currentPath,
        )

        val providers = registry.providersFor(hit.kind).let { all ->
            if (isDrillMode) all.filter { it.id == "workspace_files" } else all
        }
        if (providers.isEmpty()) {
            publish(baseState.copy(popup = ComposerPopupUiState()))
            return
        }

        val isFiltered = !isDrillMode && hit.query.isNotBlank()
        val canKeepStale = baseState.popup.isVisible &&
            baseState.popup.triggerKind == hit.kind &&
            baseState.popup.groups.isNotEmpty()

        val initialPopup = if (canKeepStale) {
            baseState.popup.copy(
                activeHit = hit,
                query = hit.query,
                isFiltered = isFiltered,
                isRefreshing = true,
                showSkeleton = false,
                page = page,
                generation = gen,
            )
        } else {
            ComposerPopupUiState(
                status = ComposerPopupStatus.LOADING,
                triggerKind = hit.kind,
                activeHit = hit,
                query = hit.query,
                isFiltered = isFiltered,
                groups = emptyList(),
                highlightedItemId = null,
                isRefreshing = true,
                showSkeleton = false,
                page = page,
                generation = gen,
            )
        }
        publish(baseState.copy(popup = initialPopup))

        val syncProviders = providers.filterNot { it.isAsyncIo }
        val asyncProviders = providers.filter { it.isAsyncIo }
        val resultsByProviderId = LinkedHashMap<String, List<ScoredComposerSuggestion>>()
        val pendingOrders = providers.mapTo(mutableSetOf()) { it.order }

        if (!canKeepStale && asyncProviders.isNotEmpty()) {
            skeletonJob = scope.launch {
                delay(skeletonDelayMs)
                val latest = _state.value.popup
                if (latest.generation == gen && latest.isRefreshing && latest.groups.isEmpty()) {
                    publish(_state.value.copy(popup = latest.copy(showSkeleton = true)))
                }
            }
        }

        queryJob = scope.launch {
            try {
                for (provider in syncProviders) {
                    val items = provider.suggest(hit.query, effectiveContext)
                    if (gen != generationCounter) return@launch
                    resultsByProviderId[provider.id] = items
                    pendingOrders -= provider.order
                }
                if (syncProviders.isNotEmpty() && asyncProviders.isNotEmpty()) {
                    publishQuerySnapshot(
                        gen = gen,
                        hit = hit,
                        page = page,
                        isFiltered = isFiltered,
                        isDrillMode = isDrillMode,
                        providers = providers,
                        resultsByProviderId = resultsByProviderId,
                        pendingOrders = pendingOrders,
                        finished = false,
                    )
                }

                if (asyncProviders.isNotEmpty()) {
                    if (ioDebounceMs > 0L) delay(ioDebounceMs)
                    for (provider in asyncProviders) {
                        val items = withContext(ioDispatcher) {
                            provider.suggest(hit.query, effectiveContext)
                        }
                        if (gen != generationCounter) return@launch
                        resultsByProviderId[provider.id] = items
                        pendingOrders -= provider.order
                    }
                }

                if (gen != generationCounter) return@launch
                skeletonJob?.cancel()
                publishQuerySnapshot(
                    gen = gen,
                    hit = hit,
                    page = page,
                    isFiltered = isFiltered,
                    isDrillMode = isDrillMode,
                    providers = providers,
                    resultsByProviderId = resultsByProviderId,
                    pendingOrders = emptySet(),
                    finished = true,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                if (gen != generationCounter) return@launch
                skeletonJob?.cancel()
                publishQuerySnapshot(
                    gen = gen,
                    hit = hit,
                    page = page,
                    isFiltered = isFiltered,
                    isDrillMode = isDrillMode,
                    providers = providers,
                    resultsByProviderId = resultsByProviderId,
                    pendingOrders = emptySet(),
                    finished = true,
                )
            }
        }
    }

    private fun publishQuerySnapshot(
        gen: Long,
        hit: ComposerTriggerHit,
        page: ComposerPopupPage,
        isFiltered: Boolean,
        isDrillMode: Boolean,
        providers: List<ComposerSuggestionProvider>,
        resultsByProviderId: Map<String, List<ScoredComposerSuggestion>>,
        pendingOrders: Set<Int>,
        finished: Boolean,
    ) {
        val groups: List<ComposerSuggestionGroup> = if (isFiltered) {
            val merged = providers
                .flatMap { provider -> resultsByProviderId[provider.id].orEmpty() }
                .sortedByDescending { it.score }
                .take(MAX_FILTERED_ITEMS)
                .map { it.item }
            if (merged.isEmpty()) {
                emptyList()
            } else {
                listOf(
                    ComposerSuggestionGroup(
                        id = "filtered",
                        title = "",
                        order = 0,
                        items = merged,
                    ),
                )
            }
        } else {
            val perGroupCap = if (isDrillMode) MAX_DRILL_ITEMS else MAX_EMPTY_GROUP_ITEMS
            providers.mapNotNull { provider ->
                val raw = resultsByProviderId[provider.id].orEmpty()
                if (raw.isEmpty()) return@mapNotNull null
                ComposerSuggestionGroup(
                    id = provider.id,
                    title = if (isDrillMode) "" else provider.groupTitle,
                    order = provider.order,
                    items = raw.take(perGroupCap).map { it.item },
                )
            }
        }

        val current = _state.value
        if (!finished && groups.isEmpty() && current.popup.groups.isNotEmpty()) {
            return
        }

        val minPendingOrder = pendingOrders.minOrNull()
        val firstGroup = groups.firstOrNull()
        val canLockFirstHighlight = finished ||
            minPendingOrder == null ||
            (firstGroup != null && firstGroup.order < minPendingOrder)

        val allItems = groups.flatMap { it.items }
        val prevHighlight = current.popup.highlightedItemId
        val nextHighlight = when {
            allItems.isEmpty() -> null
            prevHighlight != null && allItems.any { it.id == prevHighlight && it.enabled } -> prevHighlight
            canLockFirstHighlight -> allItems.firstOrNull { it.enabled }?.id
            else -> null
        }

        val status = when {
            groups.isNotEmpty() -> ComposerPopupStatus.READY
            finished -> ComposerPopupStatus.EMPTY
            else -> ComposerPopupStatus.LOADING
        }

        publish(
            current.copy(
                popup = ComposerPopupUiState(
                    status = status,
                    triggerKind = hit.kind,
                    activeHit = hit,
                    query = hit.query,
                    isFiltered = isFiltered,
                    groups = groups,
                    highlightedItemId = nextHighlight,
                    isRefreshing = !finished,
                    showSkeleton = false,
                    page = page,
                    generation = gen,
                ),
            ),
        )
    }

    private fun insertInlineTokenForHit(
        hit: ComposerTriggerHit?,
        displayText: String,
        triggerKind: ComposerTriggerKind,
        useMonospace: Boolean,
        deletePolicy: ComposerTokenDeletePolicy,
        payload: ComposerItemPayload,
        argumentHint: String? = null,
    ) {
        cancelQueries()
        dismissedHit = null
        val current = _state.value
        val replaceStart = hit?.triggerStart ?: latestSnapshot.selectionStart
        val replaceEnd = if (hit != null) resolveClearTailEnd(hit) else latestSnapshot.selectionEnd
        val trailingSuffix = " "
        val updatedTokens = ComposerInlineTokenTracker.insertToken(
            tokens = current.inlineTokens,
            replaceStart = replaceStart,
            replaceEnd = replaceEnd,
            displayText = displayText,
            trailingSuffix = trailingSuffix,
            triggerKind = triggerKind,
            useMonospace = useMonospace,
            deletePolicy = deletePolicy,
            payload = payload,
            argumentHint = argumentHint,
        )
        val cmd = ComposerTextEditCommand(
            version = ++editVersionCounter,
            replaceStart = replaceStart,
            replaceEnd = replaceEnd,
            replacement = displayText + trailingSuffix,
        )
        expectedPostEditText = computeExpectedText(latestSnapshot.text, cmd)
        publish(
            current.copy(
                popup = ComposerPopupUiState(),
                inlineTokens = updatedTokens,
                armedTokenId = null,
                draftRev = current.draftRev + 1,
                ghostArgumentHint = argumentHint,
                pendingTextEdit = cmd,
            ),
        )
    }

    private fun clearActiveHitText(hit: ComposerTriggerHit?) {
        if (hit == null) return
        val replaceEnd = resolveClearTailEnd(hit)
        emitTextEdit(
            replaceStart = hit.triggerStart,
            replaceEnd = replaceEnd,
            replacement = "",
        )
    }

    private fun resolveClearTailEnd(hit: ComposerTriggerHit): Int {
        val textLen = latestSnapshot.text.length
        val compEnd = latestSnapshot.compositionEnd ?: hit.end
        return maxOf(hit.end, compEnd).coerceIn(hit.triggerStart, textLen)
    }

    private fun emitTextEdit(
        replaceStart: Int,
        replaceEnd: Int,
        replacement: String,
    ) {
        val current = _state.value
        val cmd = ComposerTextEditCommand(
            version = ++editVersionCounter,
            replaceStart = replaceStart,
            replaceEnd = replaceEnd,
            replacement = replacement,
        )
        expectedPostEditText = computeExpectedText(latestSnapshot.text, cmd)
        publish(current.copy(pendingTextEdit = cmd))
    }

    private fun computeExpectedText(baseText: String, cmd: ComposerTextEditCommand): String {
        if (cmd.clearAll) return ""
        val safeStart = cmd.replaceStart.coerceIn(0, baseText.length)
        val safeEnd = cmd.replaceEnd.coerceIn(safeStart, baseText.length)
        return buildString(baseText.length - (safeEnd - safeStart) + cmd.replacement.length) {
            append(baseText, 0, safeStart)
            append(cmd.replacement)
            append(baseText, safeEnd, baseText.length)
        }
    }

    private fun closePopupSilently() {
        cancelQueries()
        dismissedHit = null
        val current = _state.value
        if (current.popup.isVisible) {
            publish(current.copy(popup = ComposerPopupUiState()))
        }
    }

    private fun resolveGuard(tokens: List<ComposerInlineToken>): ComposerTriggerGuard {
        val hasLeadingSlashClaim = tokens.any {
            it.triggerKind == ComposerTriggerKind.SLASH && it.start == 0
        }
        return if (hasLeadingSlashClaim) ComposerTriggerGuard.CLAIMED else ComposerTriggerGuard.PLAIN
    }

    private fun cancelQueries() {
        queryJob?.cancel()
        queryJob = null
        skeletonJob?.cancel()
        skeletonJob = null
    }

    private fun publish(next: ComposerUiState) {
        _state.value = next
        onStateChanged(next)
    }

    companion object {
        const val MAX_EMPTY_GROUP_ITEMS = 3
        const val MAX_DRILL_ITEMS = 6
        const val MAX_FILTERED_ITEMS = 12
        const val DEFAULT_IO_DEBOUNCE_MS = 20L
        const val DEFAULT_SKELETON_DELAY_MS = 180L
    }
}
