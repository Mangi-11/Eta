package io.github.mangi.eta.ui.screens.terminal

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.terminal.TerminalKey
import io.github.mangi.eta.agent.terminal.TerminalModifiers
import io.github.mangi.eta.ui.components.EtaMonospace
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.CollapseList
import top.yukonga.miuix.kmp.icon.symbol.ExpandList
import top.yukonga.miuix.kmp.icon.symbol.Keyboard
import top.yukonga.miuix.kmp.icon.symbol.Paste
import top.yukonga.miuix.kmp.icon.symbol.Reset
import top.yukonga.miuix.kmp.squircle.squircleBackground
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal enum class StickyModifier { OFF, ONCE, LOCKED }

/**
 * 键条上的 Ctrl/Alt：轻点只作用于下一次按键，长按锁定直到再次轻点。
 * 软键盘、键条与硬件键盘的输入都从这里取修饰，三条路径的组合键行为一致。
 */
@Stable
internal class ConsoleModifierKeys {
    var ctrl by mutableStateOf(StickyModifier.OFF)
        private set
    var alt by mutableStateOf(StickyModifier.OFF)
        private set

    val hasActive: Boolean
        get() = ctrl != StickyModifier.OFF || alt != StickyModifier.OFF

    fun tapCtrl() {
        ctrl = if (ctrl == StickyModifier.OFF) StickyModifier.ONCE else StickyModifier.OFF
    }

    fun tapAlt() {
        alt = if (alt == StickyModifier.OFF) StickyModifier.ONCE else StickyModifier.OFF
    }

    fun lockCtrl() {
        ctrl = StickyModifier.LOCKED
    }

    fun lockAlt() {
        alt = StickyModifier.LOCKED
    }

    /** 合并本次按键自带的修饰并消耗一次性修饰；锁定的修饰保持。 */
    fun consume(base: TerminalModifiers = TerminalModifiers.NONE): TerminalModifiers {
        val merged = base.copy(
            ctrl = base.ctrl || ctrl != StickyModifier.OFF,
            alt = base.alt || alt != StickyModifier.OFF,
        )
        if (ctrl == StickyModifier.ONCE) ctrl = StickyModifier.OFF
        if (alt == StickyModifier.ONCE) alt = StickyModifier.OFF
        return merged
    }
}

private sealed interface BarKey {
    data class Special(
        val key: TerminalKey,
        val label: String? = null,
        val icon: VariableSymbol? = null,
        val iconRotation: Float = 0f,
        val repeatable: Boolean = false,
    ) : BarKey

    data class Symbol(val text: String) : BarKey
    data object Ctrl : BarKey
    data object Alt : BarKey
    data object Paste : BarKey
}

/** 常用键在前，首屏覆盖 TUI 导航所需的 Esc、Tab、修饰键、方向键与回车。 */
private val BAR_KEYS: List<BarKey> = listOf(
    BarKey.Special(TerminalKey.ESCAPE, label = "Esc"),
    BarKey.Special(TerminalKey.TAB, label = "Tab"),
    BarKey.Ctrl,
    BarKey.Alt,
    BarKey.Special(TerminalKey.LEFT, icon = MiuixIcons.Symbol.CollapseList, iconRotation = -90f, repeatable = true),
    BarKey.Special(TerminalKey.UP, icon = MiuixIcons.Symbol.CollapseList, repeatable = true),
    BarKey.Special(TerminalKey.DOWN, icon = MiuixIcons.Symbol.CollapseList, iconRotation = 180f, repeatable = true),
    BarKey.Special(TerminalKey.RIGHT, icon = MiuixIcons.Symbol.CollapseList, iconRotation = 90f, repeatable = true),
    BarKey.Special(TerminalKey.ENTER, icon = MiuixIcons.Symbol.Reset),
    BarKey.Special(TerminalKey.HOME, label = "Home"),
    BarKey.Special(TerminalKey.END, label = "End"),
    BarKey.Special(TerminalKey.PAGE_UP, label = "PgUp", repeatable = true),
    BarKey.Special(TerminalKey.PAGE_DOWN, label = "PgDn", repeatable = true),
    BarKey.Symbol("/"),
    BarKey.Symbol("|"),
    BarKey.Symbol("-"),
    BarKey.Symbol("~"),
    BarKey.Paste,
)

private val KEY_HEIGHT = 36.dp
private val KEY_MIN_WIDTH = 36.dp
private val KEY_CORNER = 10.dp
private val SCROLL_INDICATOR_TRACK_WIDTH = 44.dp
private val SCROLL_INDICATOR_HEIGHT = 2.5.dp
private const val REPEAT_DELAY_MS = 320L
private const val REPEAT_INTERVAL_MS = 55L

@Composable
internal fun ConsoleKeyBar(
    modifierKeys: ConsoleModifierKeys,
    keyboardVisible: Boolean,
    onKey: (TerminalKey) -> Unit,
    onText: (String) -> Unit,
    onPaste: () -> Unit,
    onToggleKeyboard: () -> Unit,
    modifier: Modifier = Modifier,
    onBeforeModifierChange: () -> Unit = {},
) {
    val listState = rememberLazyListState()
    val colors = MiuixTheme.colorScheme
    val fadeColor = colors.surface
    val indicatorColor = colors.onSurface
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 3.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            LazyRow(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .fadingHorizontalEdges(
                        showStart = { listState.canScrollBackward },
                        showEnd = { listState.canScrollForward },
                        color = fadeColor,
                    ),
                contentPadding = PaddingValues(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                items(BAR_KEYS) { key ->
                    when (key) {
                        is BarKey.Special -> KeyCap(
                            label = key.label,
                            icon = key.icon,
                            iconRotation = key.iconRotation,
                            contentDescription = key.key.description(),
                            repeatable = key.repeatable,
                            onPress = { onKey(key.key) },
                        )
                        is BarKey.Symbol -> KeyCap(
                            label = key.text,
                            monospace = true,
                            contentDescription = key.text,
                            onPress = { onText(key.text) },
                        )
                        BarKey.Ctrl -> KeyCap(
                            label = "Ctrl",
                            sticky = modifierKeys.ctrl,
                            contentDescription = "Ctrl",
                            onPress = {
                                onBeforeModifierChange()
                                modifierKeys.tapCtrl()
                            },
                            onLongPress = {
                                onBeforeModifierChange()
                                modifierKeys.lockCtrl()
                            },
                        )
                        BarKey.Alt -> KeyCap(
                            label = "Alt",
                            sticky = modifierKeys.alt,
                            contentDescription = "Alt",
                            onPress = {
                                onBeforeModifierChange()
                                modifierKeys.tapAlt()
                            },
                            onLongPress = {
                                onBeforeModifierChange()
                                modifierKeys.lockAlt()
                            },
                        )
                        BarKey.Paste -> KeyCap(
                            icon = MiuixIcons.Symbol.Paste,
                            contentDescription = stringResource(R.string.terminal_key_paste),
                            onPress = onPaste,
                        )
                    }
                }
            }
            // 仅在绘制阶段读取滚动信息，零额外重组，直观提示键条可左右滑动及当前位置。
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
                    .height(SCROLL_INDICATOR_HEIGHT)
                    .drawBehind {
                        val indicator = computeKeyBarScrollIndicator(listState) ?: return@drawBehind
                        val trackWidth = SCROLL_INDICATOR_TRACK_WIDTH.toPx().coerceAtMost(size.width)
                        val trackHeight = size.height
                        val trackLeft = (size.width - trackWidth) * 0.5f
                        val radius = CornerRadius(trackHeight * 0.5f, trackHeight * 0.5f)
                        drawRoundRect(
                            color = indicatorColor.copy(alpha = 0.12f),
                            topLeft = Offset(trackLeft, 0f),
                            size = Size(trackWidth, trackHeight),
                            cornerRadius = radius,
                        )
                        val thumbWidth = (trackWidth * indicator.thumbFraction).coerceIn(trackHeight * 3f, trackWidth)
                        val thumbLeft = trackLeft + (trackWidth - thumbWidth) * indicator.progress
                        drawRoundRect(
                            color = indicatorColor.copy(alpha = 0.36f),
                            topLeft = Offset(thumbLeft, 0f),
                            size = Size(thumbWidth, trackHeight),
                            cornerRadius = radius,
                        )
                    },
            )
        }
        Box(
            modifier = Modifier
                .padding(top = 8.dp, start = 2.dp, end = 2.dp)
                .width(0.5.dp)
                .height(20.dp)
                .background(MiuixTheme.colorScheme.dividerLine),
        )
        KeyCap(
            icon = if (keyboardVisible) MiuixIcons.Symbol.ExpandList else MiuixIcons.Symbol.Keyboard,
            contentDescription = stringResource(
                if (keyboardVisible) R.string.terminal_keyboard_hide else R.string.terminal_keyboard_show,
            ),
            subtle = true,
            animateIconChange = true,
            animateIconSlideUp = !keyboardVisible,
            onPress = onToggleKeyboard,
            modifier = Modifier.padding(start = 5.dp, end = 8.dp),
        )
    }
}

@Composable
private fun KeyCap(
    contentDescription: String,
    onPress: () -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    icon: VariableSymbol? = null,
    iconRotation: Float = 0f,
    monospace: Boolean = false,
    sticky: StickyModifier = StickyModifier.OFF,
    subtle: Boolean = false,
    animateIconChange: Boolean = false,
    animateIconSlideUp: Boolean = false,
    repeatable: Boolean = false,
    onLongPress: (() -> Unit)? = null,
) {
    val colors = MiuixTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val currentOnPress by rememberUpdatedState(onPress)
    val currentOnLongPress by rememberUpdatedState(onLongPress)
    var pressed by remember { mutableStateOf(false) }

    val idle = if (subtle) Color.Transparent else colors.surfaceContainer
    val background by animateColorAsState(
        targetValue = when {
            sticky == StickyModifier.LOCKED -> colors.primary
            sticky == StickyModifier.ONCE -> colors.primary.copy(alpha = 0.16f)
            pressed -> colors.surfaceContainerHighest
            else -> idle
        },
        animationSpec = tween(if (pressed) 45 else 130),
        label = "keyBackground",
    )
    val content by animateColorAsState(
        targetValue = when (sticky) {
            StickyModifier.LOCKED -> colors.onPrimary
            StickyModifier.ONCE -> colors.primary
            StickyModifier.OFF -> if (subtle) colors.onSurfaceVariantSummary else colors.onSurface
        },
        animationSpec = tween(120),
        label = "keyContent",
    )
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.92f else 1f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 620f),
        label = "keyPressScale",
    )

    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .height(KEY_HEIGHT)
            .widthIn(min = KEY_MIN_WIDTH)
            .squircleBackground(background, KEY_CORNER)
            .semantics {
                role = Role.Button
                this.contentDescription = contentDescription
            }
            .pointerInput(repeatable, onLongPress != null) {
                detectTapGestures(
                    onPress = {
                        pressed = true
                        // 可连发键不在按下瞬间触发，避免横滑键条经过方向键时误移光标；
                        // 短按抬起发送一次，按住超过阈值后持续连发，被横向滚动接管时立即取消。
                        var didRepeat = false
                        val repeater = if (repeatable) {
                            scope.launch {
                                delay(REPEAT_DELAY_MS)
                                didRepeat = true
                                haptic.performHapticFeedback(HapticFeedbackType.VirtualKey)
                                while (true) {
                                    currentOnPress()
                                    delay(REPEAT_INTERVAL_MS)
                                }
                            }
                        } else {
                            null
                        }
                        val released = tryAwaitRelease()
                        repeater?.cancel()
                        pressed = false
                        if (repeatable && released && !didRepeat) {
                            haptic.performHapticFeedback(HapticFeedbackType.VirtualKey)
                            currentOnPress()
                        }
                    },
                    onTap = {
                        if (!repeatable) {
                            haptic.performHapticFeedback(HapticFeedbackType.VirtualKey)
                            currentOnPress()
                        }
                    },
                    onLongPress = currentOnLongPress?.let { longPress ->
                        {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            longPress()
                        }
                    },
                )
            }
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        when {
            icon != null && animateIconChange -> AnimatedContent(
                targetState = icon,
                transitionSpec = {
                    val direction = if (animateIconSlideUp) 1 else -1
                    (fadeIn(tween(150)) + slideInVertically(tween(160)) { it / 3 * direction })
                        .togetherWith(fadeOut(tween(100)) + slideOutVertically(tween(120)) { -it / 3 * direction })
                },
                label = "keyCapIcon",
            ) { currentIcon ->
                Icon(
                    painter = rememberSymbolPainter(currentIcon),
                    contentDescription = null,
                    tint = content,
                    modifier = Modifier
                        .size(20.dp)
                        .rotate(iconRotation),
                )
            }
            icon != null -> Icon(
                painter = rememberSymbolPainter(icon),
                contentDescription = null,
                tint = content,
                modifier = Modifier
                    .size(20.dp)
                    .rotate(iconRotation),
            )
            label != null -> Text(
                text = label,
                style = MiuixTheme.textStyles.footnote1.let {
                    if (monospace) it.copy(fontFamily = EtaMonospace) else it
                },
                fontWeight = FontWeight.Medium,
                color = content,
                maxLines = 1,
            )
        }
    }
}

private data class KeyBarScrollIndicator(
    val progress: Float,
    val thumbFraction: Float,
)

private fun computeKeyBarScrollIndicator(listState: LazyListState): KeyBarScrollIndicator? {
    val canBack = listState.canScrollBackward
    val canForward = listState.canScrollForward
    if (!canBack && !canForward) return null
    val layoutInfo = listState.layoutInfo
    val visibleItems = layoutInfo.visibleItemsInfo
    if (visibleItems.isEmpty() || layoutInfo.totalItemsCount <= 0) return null
    val viewportWidth = (layoutInfo.viewportEndOffset - layoutInfo.viewportStartOffset).toFloat()
    if (viewportWidth <= 0f) return null
    val spacing = layoutInfo.mainAxisItemSpacing.toFloat()
    val avgItemSize = visibleItems.sumOf { it.size }.toFloat() / visibleItems.size
    val stride = (avgItemSize + spacing).coerceAtLeast(1f)
    val estimatedTotal = (
        stride * layoutInfo.totalItemsCount -
            spacing +
            layoutInfo.beforeContentPadding +
            layoutInfo.afterContentPadding
        ).coerceAtLeast(viewportWidth)
    val maxScroll = (estimatedTotal - viewportWidth).coerceAtLeast(1f)
    val first = visibleItems.first()
    val scrolled = (first.index * stride - first.offset + layoutInfo.beforeContentPadding)
        .coerceIn(0f, maxScroll)
    val progress = when {
        !canBack -> 0f
        !canForward -> 1f
        else -> (scrolled / maxScroll).coerceIn(0f, 1f)
    }
    val thumbFraction = (viewportWidth / estimatedTotal).coerceIn(0.22f, 0.85f)
    return KeyBarScrollIndicator(progress = progress, thumbFraction = thumbFraction)
}

/** 可向左或向右继续滚动时在对应边缘柔和淡出；滚动状态只在绘制阶段读取。 */
private fun Modifier.fadingHorizontalEdges(
    showStart: () -> Boolean,
    showEnd: () -> Boolean,
    color: Color,
): Modifier = drawWithContent {
    drawContent()
    val fadeWidth = 24.dp.toPx().coerceAtMost(size.width * 0.25f)
    if (showStart()) {
        drawRect(
            brush = Brush.horizontalGradient(
                colors = listOf(color, Color.Transparent),
                startX = 0f,
                endX = fadeWidth,
            ),
            topLeft = Offset.Zero,
            size = Size(fadeWidth, size.height),
        )
    }
    if (showEnd()) {
        drawRect(
            brush = Brush.horizontalGradient(
                colors = listOf(Color.Transparent, color),
                startX = size.width - fadeWidth,
                endX = size.width,
            ),
            topLeft = Offset(size.width - fadeWidth, 0f),
            size = Size(fadeWidth, size.height),
        )
    }
}

@Composable
private fun TerminalKey.description(): String = when (this) {
    TerminalKey.LEFT -> stringResource(R.string.terminal_key_left)
    TerminalKey.UP -> stringResource(R.string.terminal_key_up)
    TerminalKey.DOWN -> stringResource(R.string.terminal_key_down)
    TerminalKey.RIGHT -> stringResource(R.string.terminal_key_right)
    TerminalKey.ENTER -> stringResource(R.string.terminal_key_enter)
    else -> name.lowercase().replaceFirstChar { it.uppercase() }
}
