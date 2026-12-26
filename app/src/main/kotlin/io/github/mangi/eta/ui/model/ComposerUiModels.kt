package io.github.mangi.eta.ui.model

import androidx.compose.runtime.Immutable

/** 输入区触发符类型：仅保留 `/` 命令与 `@` 上下文引用双符号。 */
enum class ComposerTriggerKind {
    SLASH,
    AT,
}

/** 触发器三档守卫：普通态双活、命令声明态抑制 `/` 保留 `@`、冻结态全禁。 */
enum class ComposerTriggerGuard {
    PLAIN,
    CLAIMED,
    FROZEN,
}

/** 光标处识别到的有效触发片段。 */
@Immutable
data class ComposerTriggerHit(
    val kind: ComposerTriggerKind,
    val triggerStart: Int,
    val queryStart: Int,
    val end: Int,
    val rawTrigger: Char,
    val query: String,
    val quoted: Boolean = false,
    val isLeading: Boolean = false,
)

/** 用户显式关闭菜单时的静默快照；未离开同一 token 前不再重复弹出。 */
@Immutable
data class ComposerDismissedHit(
    val kind: ComposerTriggerKind,
    val query: String,
    val quoted: Boolean,
    val start: Int,
    val end: Int,
)

/** 候选项语义图标键，由 UI 层映射至 `MiuixIcons.Symbol.*`。 */
enum class ComposerItemIcon {
    COMPACT,
    STOP,
    TERMINAL,
    BROWSER,
    EXPORT,
    MCP,
    SKILL,
    FOLDER,
    FILE,
    MEMORY,
    FOCUS,
    RAPPORT,
    BRIEF,
    CHAT,
}

/** 候选项语义分类。 */
enum class ComposerItemKind {
    COMMAND_IMMEDIATE,
    COMMAND_WITH_ARGS,
    SKILL,
    MCP_SERVER,
    MCP_TOOL,
    FILE,
    DIRECTORY,
    MIND_MEMORY,
    MIND_FOCUS,
    MIND_RAPPORT,
    MIND_BRIEF,
    CONVERSATION,
}

/** 候选项承载的结构化业务载荷。 */
@Immutable
sealed interface ComposerItemPayload {
    @Immutable
    data class BuiltinCommand(
        val commandId: String,
        val argumentHint: String? = null,
    ) : ComposerItemPayload

    @Immutable
    data class Skill(
        val skillId: String,
        val skillName: String,
        val description: String = "",
        val source: String = "user",
    ) : ComposerItemPayload

    @Immutable
    data class McpRef(
        val serverId: String,
        val serverName: String,
        val toolName: String? = null,
    ) : ComposerItemPayload

    @Immutable
    data class FileRef(
        val displayName: String,
        val absolutePath: String,
        val isDirectory: Boolean,
    ) : ComposerItemPayload

    @Immutable
    data class MindVaultRef(
        val volume: String,
        val slug: String? = null,
        val displayLabel: String,
    ) : ComposerItemPayload

    @Immutable
    data class ConversationRef(
        val conversationId: String,
        val title: String,
    ) : ComposerItemPayload
}

/** 候选面板单行条目。 */
@Immutable
data class ComposerSuggestionItem(
    val id: String,
    val kind: ComposerItemKind,
    val icon: ComposerItemIcon,
    val title: String,
    val subtitle: String? = null,
    val sourceTag: String? = null,
    val useMonospaceTitle: Boolean = false,
    val matchRanges: List<IntRange> = emptyList(),
    val enabled: Boolean = true,
    val selected: Boolean = false,
    val drillable: Boolean = false,
    val drillPath: String? = null,
    val payload: ComposerItemPayload,
)

/** 候选面板语义分组（空查询态按分组展示；键入筛选态可合并为扁平单组）。 */
@Immutable
data class ComposerSuggestionGroup(
    val id: String,
    val title: String,
    val order: Int,
    val items: List<ComposerSuggestionItem>,
)

/** `@` 目录连续下钻的顶部面包屑节点。 */
@Immutable
data class ComposerBreadcrumb(
    val label: String,
    val path: String,
)

/** 候选面板当前承载的子页形态。 */
@Immutable
sealed interface ComposerPopupPage {
    @Immutable
    data object Root : ComposerPopupPage

    @Immutable
    data class McpTools(
        val serverId: String,
        val serverName: String,
    ) : ComposerPopupPage

    @Immutable
    data class DirectoryBrowse(
        val rootLabel: String,
        val currentPath: String,
        val breadcrumbs: List<ComposerBreadcrumb>,
    ) : ComposerPopupPage
}

/** 候选面板可见与加载状态。 */
enum class ComposerPopupStatus {
    HIDDEN,
    LOADING,
    READY,
    EMPTY,
}

/** 内联 Token 退格删除策略：轻量一键删 vs 高成本两步柔和确认。 */
enum class ComposerTokenDeletePolicy {
    ATOMIC_ONE_STEP,
    ARMED_TWO_STEP,
}

/** 输入框内已确认的结构化内联胶囊 Token（坐标对齐 `TextFieldState.text` 字符区间 `[start, end)`）。 */
@Immutable
data class ComposerInlineToken(
    val id: String,
    val start: Int,
    val end: Int,
    val displayText: String,
    val triggerKind: ComposerTriggerKind,
    val useMonospace: Boolean = false,
    val deletePolicy: ComposerTokenDeletePolicy = ComposerTokenDeletePolicy.ATOMIC_ONE_STEP,
    val payload: ComposerItemPayload,
    val argumentHint: String? = null,
)

/** 控制器向 BTF2 `TextFieldState` 下发的一次性原子文本改写指令。 */
@Immutable
data class ComposerTextEditCommand(
    val version: Long,
    val replaceStart: Int,
    val replaceEnd: Int,
    val replacement: String,
    val cursorAfter: Int = replaceStart + replacement.length,
    val clearAll: Boolean = false,
)

/** 候选面板完整只读快照。 */
@Immutable
data class ComposerPopupUiState(
    val status: ComposerPopupStatus = ComposerPopupStatus.HIDDEN,
    val triggerKind: ComposerTriggerKind? = null,
    val activeHit: ComposerTriggerHit? = null,
    val query: String = "",
    val isFiltered: Boolean = false,
    val groups: List<ComposerSuggestionGroup> = emptyList(),
    val highlightedItemId: String? = null,
    val isRefreshing: Boolean = false,
    val showSkeleton: Boolean = false,
    val page: ComposerPopupPage = ComposerPopupPage.Root,
    val generation: Long = 0L,
) {
    val isVisible: Boolean
        get() = status != ComposerPopupStatus.HIDDEN && triggerKind != null

    val flattenedItems: List<ComposerSuggestionItem>
        get() = groups.flatMap { it.items }
}

/** 聊天输入区组合态（候选面板 + 内联胶囊 + 预删态 + 一次性文本指令 + 弱提示）。 */
@Immutable
data class ComposerUiState(
    val popup: ComposerPopupUiState = ComposerPopupUiState(),
    val inlineTokens: List<ComposerInlineToken> = emptyList(),
    val armedTokenId: String? = null,
    val draftRev: Long = 0L,
    val ghostArgumentHint: String? = null,
    val pendingTextEdit: ComposerTextEditCommand? = null,
) {
    val isPopupVisible: Boolean
        get() = popup.isVisible

    val claimedCommandToken: ComposerInlineToken?
        get() = inlineTokens.firstOrNull {
            it.triggerKind == ComposerTriggerKind.SLASH && it.start == 0
        }
}

/** BTF2 `InputTransformation` 对单次文本变更同步计算后的裁决结果。 */
@Immutable
data class ComposerInputTransformDecision(
    val tokens: List<ComposerInlineToken>,
    val armedTokenId: String?,
    val revertBufferChange: Boolean = false,
    val expandDeleteRange: IntRange? = null,
    val draftRevDelta: Int = 1,
)

/** 编辑器快照输入，由 `snapshotFlow { Triple(text, selection, composition) }` 推送给控制器。 */
@Immutable
data class ComposerEditorSnapshot(
    val text: String,
    val selectionStart: Int,
    val selectionEnd: Int,
    val compositionStart: Int? = null,
    val compositionEnd: Int? = null,
) {
    val isSelectionCollapsed: Boolean get() = selectionStart == selectionEnd
    val isComposing: Boolean get() = compositionStart != null && compositionEnd != null
}

/** 发送后用户气泡中用于折叠展示的显式 Skill 胶囊摘要。 */
@Immutable
data class ComposerSentSkillPillUi(
    val skillId: String,
    val skillName: String,
    val description: String = "",
    val source: String = "user",
)

/** 发送后用户气泡中内联 `@` 引用的轻量高亮区间。 */
@Immutable
data class ComposerSentMentionHighlightUi(
    val start: Int,
    val end: Int,
    val label: String,
)

/** UI 层与 Composer 控制器之间的全部交互回调（保持 `ui/components/` 无业务状态）。 */
@Immutable
data class ComposerCallbacks(
    val onEditorSnapshotChanged: (ComposerEditorSnapshot) -> Unit = {},
    val onSelectSuggestion: (ComposerSuggestionItem) -> Unit = {},
    val onDrillItem: (ComposerSuggestionItem) -> Unit = {},
    val onNavigateBreadcrumb: (ComposerBreadcrumb) -> Unit = {},
    val onNavigateBackSubpage: () -> Unit = {},
    val onDismissPopup: () -> Unit = {},
    val onTriggerShortcut: (ComposerTriggerKind) -> Unit = {},
    val onMoveHighlight: (delta: Int) -> Unit = {},
    val onConfirmHighlighted: () -> Boolean = { false },
    val onTextEditConsumed: (version: Long) -> Unit = {},
    val onSyncInlineTokens: (tokens: List<ComposerInlineToken>, armedTokenId: String?) -> Unit = { _, _ -> },
    val onClearArmedToken: () -> Unit = {},
) {
    companion object {
        val Empty = ComposerCallbacks()
    }
}
