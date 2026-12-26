package io.github.mangi.eta.ui.components.chat.composer

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.delete
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.ui.components.EtaMonospace
import io.github.mangi.eta.ui.model.ComposerCallbacks
import io.github.mangi.eta.ui.model.ComposerEditorSnapshot
import io.github.mangi.eta.ui.model.ComposerInlineToken
import io.github.mangi.eta.ui.model.ComposerUiState
import io.github.mangi.eta.ui.state.composer.ComposerInlineTokenTracker
import kotlinx.coroutines.flow.distinctUntilChanged
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

private class ComposerTokenLiveMirror(
    var tokens: List<ComposerInlineToken>,
    var armedTokenId: String?,
)

/**
 * BTF2 `InputTransformation`：基于 `TextFieldBuffer.changes` 拦截纯删除区间，实现轻量 Token 一键原子删除
 * 与高成本引用两步柔和确认（首按回滚并高亮 `armedTokenId`，再按整块删除），兼容各类安卓软键盘 IME，
 * 不依赖硬件 `Key.Backspace` 事件也不注入零宽字符。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun rememberComposerInputTransformation(
    textFieldState: TextFieldState,
    tokens: List<ComposerInlineToken>,
    armedTokenId: String?,
    onSyncInlineTokens: (List<ComposerInlineToken>, String?) -> Unit,
): InputTransformation {
    val mirror = remember { ComposerTokenLiveMirror(tokens, armedTokenId) }
    val currentOnSync by rememberUpdatedState(onSyncInlineTokens)
    SideEffect {
        mirror.tokens = tokens
        mirror.armedTokenId = armedTokenId
    }

    return remember(textFieldState) {
        InputTransformation {
            val currentTokens = mirror.tokens
            if (currentTokens.isEmpty()) return@InputTransformation
            val changeList = changes
            if (changeList.changeCount == 0) return@InputTransformation

            val isComposing = textFieldState.composition != null
            if (changeList.changeCount == 1) {
                val origRange = changeList.getOriginalRange(0)
                val newRange = changeList.getRange(0)
                val decision = ComposerInlineTokenTracker.evaluateInputChange(
                    tokens = currentTokens,
                    armedTokenId = mirror.armedTokenId,
                    origStart = origRange.min,
                    origEnd = origRange.max,
                    newStart = newRange.min,
                    newEnd = newRange.max,
                    newText = asCharSequence().toString(),
                    isComposing = isComposing,
                )
                if (decision.revertBufferChange) {
                    revertAllChanges()
                    mirror.tokens = decision.tokens
                    mirror.armedTokenId = decision.armedTokenId
                    currentOnSync(decision.tokens, decision.armedTokenId)
                    return@InputTransformation
                }
                val expandRange = decision.expandDeleteRange
                if (expandRange != null) {
                    val remaining = ComposerInlineTokenTracker.remainingBufferDeleteBounds(
                        expandOriginalRange = expandRange,
                        origStart = origRange.min,
                        origEnd = origRange.max,
                        currentBufferLength = length,
                    )
                    if (remaining != null) {
                        delete(remaining.first, remaining.second)
                    }
                    mirror.tokens = decision.tokens
                    mirror.armedTokenId = decision.armedTokenId
                    currentOnSync(decision.tokens, decision.armedTokenId)
                    return@InputTransformation
                }
                if (decision.tokens != currentTokens || decision.armedTokenId != mirror.armedTokenId) {
                    mirror.tokens = decision.tokens
                    mirror.armedTokenId = decision.armedTokenId
                    currentOnSync(decision.tokens, decision.armedTokenId)
                }
            } else {
                val reconciled = ComposerInlineTokenTracker.reconcile(
                    tokens = currentTokens,
                    text = asCharSequence().toString(),
                )
                if (reconciled != currentTokens || mirror.armedTokenId != null) {
                    mirror.tokens = reconciled
                    mirror.armedTokenId = null
                    currentOnSync(reconciled, null)
                }
            }
        }
    }
}

/**
 * BTF2 `OutputTransformation`：零侵入底层纯文本，为已确认的 `/` 命令与 `@` 引用着色并按需应用 `EtaMonospace`。
 * 当某 Token 处于两步预删高亮态（[armedTokenId]）时，前景色切为 `onPrimary` 以配合实心底板清晰示警。
 */
@Composable
internal fun rememberComposerOutputTransformation(
    tokens: List<ComposerInlineToken>,
    armedTokenId: String?,
): OutputTransformation {
    val colors = MiuixTheme.colorScheme
    val primaryColor = colors.primary
    val onPrimaryColor = colors.onPrimary

    return remember(primaryColor, onPrimaryColor, tokens, armedTokenId) {
        OutputTransformation {
            if (tokens.isEmpty() || length == 0) return@OutputTransformation
            val bufferChars = asCharSequence()
            for (token in tokens) {
                if (token.start < 0 || token.end > length || token.start >= token.end) continue
                if (!bufferChars.regionMatches(token.start, token.displayText, 0, token.displayText.length)) {
                    continue
                }
                val isArmed = token.id == armedTokenId
                addStyle(
                    spanStyle = SpanStyle(
                        color = if (isArmed) onPrimaryColor else primaryColor,
                        fontWeight = FontWeight.Medium,
                        fontFamily = if (token.useMonospace) EtaMonospace else null,
                    ),
                    start = token.start,
                    end = token.end,
                )
            }
        }
    }
}

/**
 * 在 `BasicTextField` 背景绘制阶段，依据 [textLayoutResultProvider] 为每个有效内联 Token 绘制 `6.dp`
 * 圆角半透强调色胶囊底板（常态柔光描边，`armedTokenId` 切为实心强调色底板），并随多行滚动同步偏移。
 */
internal fun Modifier.drawComposerInlineTokenPills(
    textLayoutResultProvider: () -> TextLayoutResult?,
    scrollState: ScrollState,
    tokens: List<ComposerInlineToken>,
    armedTokenId: String?,
    primaryColor: Color,
    isDark: Boolean,
): Modifier = drawBehind {
    if (tokens.isEmpty()) return@drawBehind
    val layoutResult = textLayoutResultProvider() ?: return@drawBehind
    val laidOutText = layoutResult.layoutInput.text
    if (laidOutText.isEmpty()) return@drawBehind

    val cornerPx = 6.dp.toPx()
    val horizontalPadPx = 2.5.dp.toPx()
    val verticalInsetPx = 1.dp.toPx()
    val strokeWidthPx = 0.5.dp.toPx()
    val scrollOffsetY = scrollState.value.toFloat()

    val normalFill = primaryColor.copy(alpha = if (isDark) 0.18f else 0.10f)
    val normalBorder = primaryColor.copy(alpha = if (isDark) 0.30f else 0.24f)

    clipRect(left = 0f, top = 0f, right = size.width, bottom = size.height) {
        for (token in tokens) {
            if (token.start < 0 || token.end > laidOutText.length || token.start >= token.end) continue
            if (!laidOutText.regionMatches(token.start, token.displayText, 0, token.displayText.length)) {
                continue
            }
            val startLine = layoutResult.getLineForOffset(token.start)
            val endLine = layoutResult.getLineForOffset((token.end - 1).coerceAtLeast(token.start))
            val isArmed = token.id == armedTokenId

            for (line in startLine..endLine) {
                val segStart = if (line == startLine) token.start else layoutResult.getLineStart(line)
                val segEndExclusive = if (line == endLine) {
                    token.end
                } else {
                    layoutResult.getLineEnd(line, visibleEnd = true).coerceAtLeast(segStart + 1)
                }
                if (segEndExclusive <= segStart || segEndExclusive > laidOutText.length) continue

                val firstBox = layoutResult.getBoundingBox(segStart)
                val lastBox = layoutResult.getBoundingBox((segEndExclusive - 1).coerceAtLeast(segStart))
                val left = (minOf(firstBox.left, lastBox.left) - horizontalPadPx).coerceAtLeast(0f)
                val right = (maxOf(firstBox.right, lastBox.right) + horizontalPadPx).coerceAtMost(size.width)
                val top = layoutResult.getLineTop(line) - scrollOffsetY + verticalInsetPx
                val bottom = layoutResult.getLineBottom(line) - scrollOffsetY - verticalInsetPx
                if (right <= left || bottom <= top || bottom < 0f || top > size.height) continue

                val topLeft = Offset(left, top)
                val pillSize = Size(right - left, bottom - top)
                val corner = CornerRadius(cornerPx, cornerPx)
                drawRoundRect(
                    color = if (isArmed) primaryColor else normalFill,
                    topLeft = topLeft,
                    size = pillSize,
                    cornerRadius = corner,
                )
                if (!isArmed) {
                    drawRoundRect(
                        color = normalBorder,
                        topLeft = topLeft,
                        size = pillSize,
                        cornerRadius = corner,
                        style = Stroke(width = strokeWidthPx),
                    )
                }
            }
        }
    }
}

/**
 * 已声明带参命令后的行尾弱色 Ghost 参数提示：
 * 依据首行命令 Token 的排版右缘精确定位，组合态或键入参数时自动以 `80ms` 平滑隐去，绝不干扰光标与选区。
 */
@Composable
internal fun ComposerGhostArgumentHint(
    hint: String?,
    leadingCommandToken: ComposerInlineToken?,
    textLayoutResult: TextLayoutResult?,
    scrollState: ScrollState,
    textStyle: TextStyle,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val placement = remember(hint, leadingCommandToken, textLayoutResult, scrollState.value, density) {
        if (hint.isNullOrBlank() || leadingCommandToken == null || textLayoutResult == null) {
            null
        } else {
            val textLength = textLayoutResult.layoutInput.text.length
            val anchorIndex = (leadingCommandToken.end - 1).coerceIn(0, (textLength - 1).coerceAtLeast(0))
            if (textLength == 0 || leadingCommandToken.end > textLength) {
                null
            } else {
                val box = textLayoutResult.getBoundingBox(anchorIndex)
                val line = textLayoutResult.getLineForOffset(anchorIndex)
                val startPad = with(density) { (box.right + 8.dp.toPx()).coerceAtLeast(0f).toDp() }
                val topPad = with(density) { (textLayoutResult.getLineTop(line) - scrollState.value).coerceAtLeast(0f).toDp() }
                val availableRightPx = textLayoutResult.size.width - (box.right + with(density) { 8.dp.toPx() })
                if (availableRightPx < with(density) { 24.dp.toPx() }) {
                    null
                } else {
                    startPad to topPad
                }
            }
        }
    }

    AnimatedVisibility(
        visible = !hint.isNullOrBlank() && placement != null,
        enter = fadeIn(tween(durationMillis = 80)),
        exit = fadeOut(tween(durationMillis = 80)),
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (placement != null) {
                    Modifier.padding(start = placement.first, top = placement.second)
                } else {
                    Modifier
                },
            ),
    ) {
        Text(
            text = hint.orEmpty(),
            style = textStyle,
            color = MiuixTheme.colorScheme.onSurfaceVariantActions,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 隔离重组的 BTF2 状态桥：
 * 1. 通过 `snapshotFlow` 监听 `(text, selection, composition)`，避免逐字输入触发整个输入栏或消息流重组；
 * 2. 消费控制器下发的一次性原子文本改写指令（点选命令/引用/下钻时自动清掉未上屏拼音尾段并落位光标）。
 */
@Composable
internal fun ComposerTextFieldSyncEffect(
    textFieldState: TextFieldState,
    composerState: ComposerUiState,
    callbacks: ComposerCallbacks,
) {
    val currentCallbacks by rememberUpdatedState(callbacks)
    val currentArmedTokenId by rememberUpdatedState(composerState.armedTokenId)

    LaunchedEffect(textFieldState) {
        snapshotFlow {
            val selection = textFieldState.selection
            val composition = textFieldState.composition
            ComposerEditorSnapshot(
                text = textFieldState.text.toString(),
                selectionStart = selection.min,
                selectionEnd = selection.max,
                compositionStart = composition?.min,
                compositionEnd = composition?.max,
            )
        }
            .distinctUntilChanged()
            .collect { snapshot ->
                currentCallbacks.onEditorSnapshotChanged(snapshot)
            }
    }

    // 当光标被用户点离当前预删态 Token 时自动解除高亮，避免残留选中态。
    LaunchedEffect(textFieldState, composerState.inlineTokens) {
        snapshotFlow { textFieldState.selection }
            .distinctUntilChanged()
            .collect { selection ->
                val armedId = currentArmedTokenId ?: return@collect
                val armedToken = composerState.inlineTokens.firstOrNull { it.id == armedId }
                if (armedToken == null || !selection.collapsed || selection.end != armedToken.end) {
                    currentCallbacks.onClearArmedToken()
                }
            }
    }

    val pendingEdit = composerState.pendingTextEdit
    LaunchedEffect(pendingEdit?.version) {
        val edit = pendingEdit ?: return@LaunchedEffect
        if (edit.clearAll) {
            textFieldState.clearText()
        } else {
            textFieldState.edit {
                val safeStart = edit.replaceStart.coerceIn(0, length)
                val safeEnd = edit.replaceEnd.coerceIn(safeStart, length)
                replace(safeStart, safeEnd, edit.replacement)
                val safeCursor = edit.cursorAfter.coerceIn(0, length)
                selection = TextRange(safeCursor)
            }
        }
        currentCallbacks.onTextEditConsumed(edit.version)
    }
}

/**
 * 外接物理键盘导航支持：仅在浮层可见且非 IME 组合态时拦截方向键、`Tab`、`Enter` 与 `Esc`，
 * 绝不接管 `Key.Backspace`。
 */
internal fun Modifier.composerHardwareKeyHandler(
    isPopupVisible: Boolean,
    isComposing: () -> Boolean,
    callbacks: ComposerCallbacks,
): Modifier = onPreviewKeyEvent { event ->
    if (!isPopupVisible || event.type != KeyEventType.KeyDown || isComposing()) {
        return@onPreviewKeyEvent false
    }
    when (event.key) {
        Key.DirectionUp -> {
            callbacks.onMoveHighlight(-1)
            true
        }
        Key.DirectionDown -> {
            callbacks.onMoveHighlight(1)
            true
        }
        Key.Tab, Key.Enter -> {
            callbacks.onConfirmHighlighted()
        }
        Key.Escape -> {
            callbacks.onDismissPopup()
            true
        }
        else -> false
    }
}
