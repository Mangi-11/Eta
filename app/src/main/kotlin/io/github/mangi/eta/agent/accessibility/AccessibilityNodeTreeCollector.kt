package io.github.mangi.eta.agent.accessibility

import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import io.github.mangi.eta.agent.accessibility.AccessibilityScrollHeuristics.hasScrollCapability

internal data class NodeTraversalState(
    val maxVisitedNodes: Int,
    val activePath: MutableSet<AccessibilityNodeInfo> = hashSetOf(),
    var visitedNodes: Int = 0,
    var truncated: Boolean = false,
)

/**
 * 负责无障碍 UI 节点树的广度查找、广度分层收集及节点文本/边界辅助读取。
 */
internal object AccessibilityNodeTreeCollector {

    internal const val MAX_NODE_TEXT_CHARS = 360
    internal const val MAX_NODE_DESC_CHARS = 240
    private const val MAX_UI_TREE_DEPTH = 24
    private const val MAX_FOCUS_SEARCH_NODES = 512
    private const val MAX_ATOM_SUBTREE_DEPTH = 6
    private const val MAX_ATOM_SUBTREE_NODES = 32

    internal sealed interface AtomInspection {
        data object NotAtomic : AtomInspection
        data class Atomic(val aggregatedText: String) : AtomInspection
    }

    private data class TraversalFrame(
        val node: AccessibilityNodeInfo,
        val depth: Int,
        val clickableAncestor: AgentAccessibilityService.NodeActionTarget?,
        val longClickableAncestor: AgentAccessibilityService.NodeActionTarget?,
        val scrollableAncestor: AgentAccessibilityService.NodeActionTarget?,
    )

    /**
     * 判定可交互容器是否为「原子交互单元」（如筛选芯片、菜单项、纯展示列表卡片）：
     * 子树规模有界且不包含其他独立可交互控件时，将可见子孙的文本与描述去重聚合到当前节点，
     * 避免空壳容器占满名额，也避免把一张卡片拆成十几个碎片节点。
     */
    internal fun inspectAtomContainer(
        root: AccessibilityNodeInfo,
        ensureActive: () -> Unit,
    ): AtomInspection {
        if (root.childCount <= 0) return AtomInspection.NotAtomic
        val parts = linkedSetOf<String>()
        fun addText(raw: String) {
            val trimmed = raw.trim()
            if (trimmed.isNotEmpty()) parts += trimmed
        }
        addText(root.realText())
        addText(root.contentDescription?.toString().orEmpty())

        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        val visited = hashSetOf(root)
        var inspected = 0
        for (i in 0 until root.childCount) {
            ensureActive()
            val child = runCatching { root.getChild(i) }.getOrNull() ?: continue
            queue.addLast(child to 1)
        }
        while (queue.isNotEmpty()) {
            ensureActive()
            val (current, depth) = queue.removeFirst()
            if (!visited.add(current)) continue
            if (++inspected > MAX_ATOM_SUBTREE_NODES || depth > MAX_ATOM_SUBTREE_DEPTH) {
                return AtomInspection.NotAtomic
            }
            if (!current.isVisibleToUser) continue
            val isIndependentInteractive = current.isEnabled && (
                current.isClickable ||
                    current.isLongClickable ||
                    current.isEditable ||
                    current.isCheckable ||
                    current.hasScrollCapability()
                )
            if (isIndependentInteractive) return AtomInspection.NotAtomic
            addText(current.realText())
            addText(current.contentDescription?.toString().orEmpty())
            for (i in 0 until current.childCount) {
                ensureActive()
                val child = runCatching { current.getChild(i) }.getOrNull() ?: continue
                queue.addLast(child to depth + 1)
            }
        }
        val combined = buildString {
            for (part in parts) {
                if (isNotEmpty()) append(" · ")
                append(part)
                if (length >= MAX_NODE_TEXT_CHARS) break
            }
        }.take(MAX_NODE_TEXT_CHARS)
        return AtomInspection.Atomic(combined)
    }

    fun findNode(
        node: AccessibilityNodeInfo,
        ensureActive: () -> Unit,
        predicate: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo? {
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        val visited = hashSetOf<AccessibilityNodeInfo>()
        queue.addLast(node to 0)
        while (queue.isNotEmpty() && visited.size < MAX_FOCUS_SEARCH_NODES) {
            ensureActive()
            val (current, depth) = queue.removeFirst()
            if (!visited.add(current)) continue
            if (predicate(current)) return current
            if (depth >= MAX_UI_TREE_DEPTH) continue
            for (childIndex in 0 until current.childCount) {
                ensureActive()
                val child = runCatching { current.getChild(childIndex) }.getOrNull() ?: continue
                queue.addLast(child to depth + 1)
            }
        }
        return null
    }

    /**
     * 按广度优先（BFS）收集可见节点：
     * 顶栏、搜索栏、Tab 栏与底部导航通常位于视图树浅层，BFS 可确保它们优先进入节点预算，
     * 避免被先序 DFS 中排在前面的长列表项吃光名额而截断。
     */
    fun collectNodes(
        node: AccessibilityNodeInfo,
        out: MutableList<AgentAccessibilityService.IndexedNode>,
        maxNodes: Int,
        depth: Int,
        traversal: NodeTraversalState,
        ensureActive: () -> Unit,
        screenBounds: Rect? = null,
        clickableAncestor: AgentAccessibilityService.NodeActionTarget? = null,
        longClickableAncestor: AgentAccessibilityService.NodeActionTarget? = null,
        scrollableAncestor: AgentAccessibilityService.NodeActionTarget? = null,
    ) {
        val queue = ArrayDeque<TraversalFrame>()
        queue.addLast(
            TraversalFrame(
                node = node,
                depth = depth,
                clickableAncestor = clickableAncestor,
                longClickableAncestor = longClickableAncestor,
                scrollableAncestor = scrollableAncestor,
            ),
        )
        while (queue.isNotEmpty()) {
            ensureActive()
            if (out.size >= maxNodes || traversal.visitedNodes >= traversal.maxVisitedNodes) {
                traversal.truncated = true
                return
            }
            val frame = queue.removeFirst()
            if (frame.depth > MAX_UI_TREE_DEPTH) {
                traversal.truncated = true
                continue
            }
            if (!traversal.activePath.add(frame.node)) {
                continue
            }
            traversal.visitedNodes++

            val current = frame.node
            // 不可见父节点的后代不会成为可操作目标，尽早裁掉这类大分支。
            val visible = current.isVisibleToUser
            if (frame.depth > 0 && !visible) continue

            val bounds = current.boundsInScreenRect()
            val text = current.realText().take(MAX_NODE_TEXT_CHARS)
            val hint = current.hintText?.toString().orEmpty().take(60)
            val desc = current.contentDescription?.toString().orEmpty().take(MAX_NODE_DESC_CHARS)
            val clickable = current.isClickable
            val longClickable = current.isLongClickable
            val focused = current.isFocused
            val editable = current.isEditable
            val password = current.isPassword
            val enabled = current.isEnabled
            val clickTarget = if (clickable && enabled) {
                AgentAccessibilityService.NodeActionTarget.capture(current)
            } else {
                frame.clickableAncestor
            }
            val longClickTarget = if (longClickable && enabled) {
                AgentAccessibilityService.NodeActionTarget.capture(current)
            } else {
                frame.longClickableAncestor
            }
            val hasScrollCapability = enabled && current.hasScrollCapability()
            val scrollTarget = if (hasScrollCapability) {
                AgentAccessibilityService.NodeActionTarget.capture(current)
            } else {
                frame.scrollableAncestor
            }
            val onScreen = screenBounds == null || Rect.intersects(bounds, screenBounds)
            val atomCandidate = visible &&
                onScreen &&
                enabled &&
                (clickable || longClickable) &&
                !editable &&
                !hasScrollCapability &&
                current.childCount > 0
            val atomInspection = if (atomCandidate) {
                inspectAtomContainer(current, ensureActive)
            } else {
                AtomInspection.NotAtomic
            }
            val isAtomic = atomInspection is AtomInspection.Atomic
            val aggregatedText = (atomInspection as? AtomInspection.Atomic)?.aggregatedText
            val finalText = if (aggregatedText != null && aggregatedText.isNotBlank()) aggregatedText else text
            val finalDesc = if (aggregatedText != null && aggregatedText.isNotBlank()) "" else desc
            val hasOwnSemantics = finalText.isNotBlank() ||
                finalDesc.isNotBlank() ||
                hint.isNotBlank() ||
                editable ||
                focused ||
                current.isCheckable
            // 无自身语义且含独立交互子控件的非滚动外层布局壳不占名额，继续展开子树并透传 clickTarget；
            // 纯图标原子按钮（isAtomic 且无字）仍保留作为可点击入口。
            val skipEmptyWrapper = !isAtomic &&
                !hasOwnSemantics &&
                !hasScrollCapability &&
                current.childCount > 0
            val useful = !skipEmptyWrapper && (
                hasOwnSemantics ||
                    clickable ||
                    longClickable ||
                    hasScrollCapability
                )
            // 动画滑出或 ViewPager 预加载的屏外节点不应占用名额，也不应暴露屏外坐标误导模型；
            // 但不剪枝其子树，避免某些容器 bounds 异常时漏掉屏内子控件。
            if (visible && onScreen && bounds.width() > 2 && bounds.height() > 2 && useful) {
                out += AgentAccessibilityService.IndexedNode(
                    index = out.size,
                    node = current,
                    uniqueId = current.uniqueId.orEmpty(),
                    windowId = current.windowId,
                    text = finalText,
                    desc = finalDesc,
                    className = current.className?.toString().orEmpty(),
                    packageName = current.packageName?.toString().orEmpty(),
                    viewId = current.viewIdResourceName.orEmpty(),
                    bounds = Rect(bounds),
                    clickable = clickable,
                    longClickable = longClickable,
                    scrollable = scrollTarget != null,
                    focused = focused,
                    editable = editable,
                    password = password,
                    enabled = enabled,
                    checked = current.isCheckable.takeIf { it }?.let {
                        if (Build.VERSION.SDK_INT >= 36) {
                            current.checked == AccessibilityNodeInfo.CHECKED_STATE_TRUE
                        } else {
                            @Suppress("DEPRECATION")
                            current.isChecked
                        }
                    },
                    selected = current.isSelected,
                    hint = hint,
                    clickTarget = clickTarget,
                    longClickTarget = longClickTarget,
                    scrollTarget = scrollTarget,
                    aggregatedText = isAtomic && aggregatedText?.isNotBlank() == true,
                )
                if (out.size >= maxNodes) {
                    if (queue.isNotEmpty() || (!isAtomic && current.childCount > 0)) {
                        traversal.truncated = true
                    }
                    return
                }
            }
            if (isAtomic) continue
            if (frame.depth >= MAX_UI_TREE_DEPTH) {
                if (current.childCount > 0) traversal.truncated = true
                continue
            }
            for (index in 0 until current.childCount) {
                ensureActive()
                val child = runCatching { current.getChild(index) }.getOrNull() ?: continue
                queue.addLast(
                    TraversalFrame(
                        node = child,
                        depth = frame.depth + 1,
                        clickableAncestor = clickTarget,
                        longClickableAncestor = longClickTarget,
                        scrollableAncestor = scrollTarget,
                    ),
                )
            }
        }
    }
}

internal fun AccessibilityNodeInfo.boundsInScreenRect(): Rect =
    Rect().also { getBoundsInScreen(it) }

/**
 * 输入框的真实内容。空框显示提示文字时 text 返回的是提示语，若当作已有内容，
 * 追加输入会把提示拼进结果，清空后读回校验也会误报失败。
 */
internal fun AccessibilityNodeInfo.realText(): String =
    if (isShowingHintText) "" else text?.toString().orEmpty()

/**
 * 校验 ACTION_SET_TEXT 后的预期文本是否已经生效：
 * 兼容两类定制搜索框行为——未及时清除 isShowingHintText 标志位，或将当前输入值拼入 contentDescription（如 "搜索, 关键词"）。
 */
internal fun AccessibilityNodeInfo.matchesAppliedText(expectedText: String): Boolean {
    if (expectedText.isEmpty()) return realText().isEmpty()
    val real = realText()
    if (real == expectedText) return true
    val rawText = text?.toString().orEmpty()
    val hint = hintText?.toString().orEmpty()
    if (rawText == expectedText && rawText != hint) return true
    // 兼容定制搜索框：isShowingHintText 脏标志位下 realText() 为空（即使 rawText 仍保留旧 hint）但 desc 已更新，
    // 或复合搜索框把前缀提示与当前输入拼在同一文本中（如 "搜索, 关键词"）。
    val desc = contentDescription?.toString().orEmpty()
    if (real.isEmpty() && desc.contains(expectedText)) return true
    if (real.endsWith(expectedText) && real.length <= expectedText.length + 6) return true
    return false
}

internal fun AccessibilityNodeInfo.isUsableInputTarget(): Boolean =
    isEditable && isEnabled && isVisibleToUser

internal fun AccessibilityNodeInfo.incrementalTextValidationError(): AgentAccessibilityService.NodeActionResult? {
    val currentText = text
    if (isPassword || currentText == null) {
        return AgentAccessibilityService.NodeActionResult.failure(
            "TEXT_CONTENT_UNAVAILABLE",
            "当前输入框不允许可靠读取已有文本；请用 replace_text 提供完整值",
        )
    }
    if (
        !TextEditPlanner.canSafelyReconstruct(
            password = false,
            textAvailable = true,
            textLength = currentText.length,
            selectionStart = textSelectionStart,
            selectionEnd = textSelectionEnd,
        )
    ) {
        return AgentAccessibilityService.NodeActionResult.failure(
            "TEXT_SELECTION_UNAVAILABLE",
            "当前输入框未提供可靠光标或选区；请用 replace_text 提供完整值",
        )
    }
    return null
}
