package io.github.mangi.eta.ui.screens.terminal

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.terminal.TerminalEnvironment
import io.github.mangi.eta.ui.state.displayName
import io.github.mangi.eta.ui.components.StatusSuccess
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Computer
import top.yukonga.miuix.kmp.icon.symbol.DigitalStatistics
import top.yukonga.miuix.kmp.icon.symbol.Layers
import top.yukonga.miuix.kmp.icon.symbol.ListView
import top.yukonga.miuix.kmp.squircle.squircleBackground
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 终端两种视图互相切换的目标；工具栏只显示目标模式的图标，避免文字按钮挤占空间。 */
internal enum class TerminalModeTarget { CONSOLE, BLOCKS }

/**
 * 块式终端与控制台共用的工具栏：左侧环境分段切换，右侧会话、守护任务与视图切换图标。
 * 页面标题与返回由应用壳层持有，这里不重复标题。
 */
@Composable
internal fun TerminalToolbar(
    environment: TerminalEnvironment,
    linuxEnvironment: TerminalEnvironment,
    onSwitchEnvironment: (TerminalEnvironment) -> Unit,
    sessionCount: Int,
    daemonRunning: Boolean,
    onOpenSessions: () -> Unit,
    onOpenTasks: () -> Unit,
    modeTarget: TerminalModeTarget?,
    onSwitchMode: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(52.dp)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        EnvironmentSegments(
            options = listOf(TerminalEnvironment.ANDROID, linuxEnvironment),
            selected = environment,
            onSelect = onSwitchEnvironment,
        )
        Spacer(modifier = Modifier.weight(1f))
        Row(
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ToolbarIcon(
                icon = MiuixIcons.Symbol.Layers,
                contentDescription = stringResource(R.string.terminal_sessions),
                badge = sessionCount.takeIf { it > 1 }?.toString(),
                onClick = onOpenSessions,
            )
            ToolbarIcon(
                icon = MiuixIcons.Symbol.DigitalStatistics,
                contentDescription = stringResource(R.string.terminal_daemon_tasks),
                dot = daemonRunning,
                onClick = onOpenTasks,
            )
            if (modeTarget != null) {
                ToolbarIcon(
                    icon = if (modeTarget == TerminalModeTarget.CONSOLE) MiuixIcons.Symbol.Computer else MiuixIcons.Symbol.ListView,
                    contentDescription = stringResource(
                        if (modeTarget == TerminalModeTarget.CONSOLE) R.string.terminal_console_mode else R.string.terminal_block_mode,
                    ),
                    onClick = onSwitchMode,
                )
            }
        }
    }
}

@Composable
private fun EnvironmentSegments(
    options: List<TerminalEnvironment>,
    selected: TerminalEnvironment,
    onSelect: (TerminalEnvironment) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val selectedIndex = options.indexOf(selected).coerceAtLeast(0)
    val animatedIndex by animateFloatAsState(
        targetValue = selectedIndex.toFloat(),
        animationSpec = spring(dampingRatio = 0.84f, stiffness = 460f),
        label = "segmentIndicatorIndex",
    )
    Layout(
        modifier = Modifier
            .squircleBackground(colors.surfaceContainer, 12.dp)
            .padding(3.dp),
        content = {
            // 0 号子项为弹性滑块胶囊，后续依次为各环境选项。
            Box(modifier = Modifier.squircleBackground(colors.surface, 9.dp))
            options.forEach { option ->
                val isSelected = option == selected
                val textColor by animateColorAsState(
                    targetValue = if (isSelected) colors.onSurface else colors.onSurfaceVariantSummary,
                    animationSpec = tween(160),
                    label = "segmentTextColor",
                )
                Box(
                    modifier = Modifier
                        .semantics {
                            role = Role.Tab
                            this.selected = isSelected
                        }
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { onSelect(option) },
                        )
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = option.displayName,
                        style = MiuixTheme.textStyles.footnote1,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        color = textColor,
                    )
                }
            }
        },
    ) { measurables, constraints ->
        val gapPx = 2.dp.roundToPx()
        val tabConstraints = constraints.copy(minWidth = 0, minHeight = 0)
        val tabPlaceables = measurables.drop(1).map { it.measure(tabConstraints) }
        val height = tabPlaceables.maxOfOrNull { it.height } ?: 0
        val offsets = IntArray(tabPlaceables.size)
        var cursorX = 0
        tabPlaceables.forEachIndexed { index, placeable ->
            offsets[index] = cursorX
            cursorX += placeable.width + if (index < tabPlaceables.lastIndex) gapPx else 0
        }
        val totalWidth = cursorX

        val indicatorX: Int
        val indicatorWidth: Int
        if (tabPlaceables.isEmpty()) {
            indicatorX = 0
            indicatorWidth = 0
        } else {
            val clamped = animatedIndex.coerceIn(0f, tabPlaceables.lastIndex.toFloat())
            val lower = clamped.toInt()
            val upper = (lower + 1).coerceAtMost(tabPlaceables.lastIndex)
            val fraction = clamped - lower
            indicatorX = (offsets[lower] + (offsets[upper] - offsets[lower]) * fraction).roundToInt()
            indicatorWidth = (
                tabPlaceables[lower].width +
                    (tabPlaceables[upper].width - tabPlaceables[lower].width) * fraction
                ).roundToInt()
        }
        val indicatorPlaceable = measurables[0].measure(
            Constraints.fixed(indicatorWidth.coerceAtLeast(0), height.coerceAtLeast(0)),
        )
        layout(totalWidth, height) {
            indicatorPlaceable.placeRelative(indicatorX, 0)
            tabPlaceables.forEachIndexed { index, placeable ->
                placeable.placeRelative(offsets[index], (height - placeable.height) / 2)
            }
        }
    }
}

@Composable
private fun ToolbarIcon(
    icon: VariableSymbol,
    contentDescription: String,
    onClick: () -> Unit,
    badge: String? = null,
    dot: Boolean = false,
) {
    var lastBadge by remember { mutableStateOf("") }
    if (badge != null) lastBadge = badge
    IconButton(onClick = onClick, minWidth = 40.dp, minHeight = 40.dp) {
        Box {
            AnimatedContent(
                targetState = icon,
                transitionSpec = {
                    (fadeIn(tween(150)) + scaleIn(initialScale = 0.84f, animationSpec = tween(160)))
                        .togetherWith(fadeOut(tween(100)) + scaleOut(targetScale = 0.84f, animationSpec = tween(100)))
                },
                label = "toolbarIcon",
            ) { currentIcon ->
                Icon(
                    painter = rememberSymbolPainter(currentIcon),
                    contentDescription = contentDescription,
                    modifier = Modifier.size(20.dp),
                    tint = MiuixTheme.colorScheme.onSurfaceVariantActions,
                )
            }
            AnimatedVisibility(
                visible = badge != null,
                enter = fadeIn(tween(140)) + scaleIn(initialScale = 0.72f, animationSpec = spring(dampingRatio = 0.75f, stiffness = 500f)),
                exit = fadeOut(tween(100)) + scaleOut(targetScale = 0.72f, animationSpec = tween(100)),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 6.dp, y = (-4).dp),
            ) {
                Box(
                    modifier = Modifier
                        .squircleBackground(MiuixTheme.colorScheme.primary, 6.dp)
                        .padding(horizontal = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = lastBadge,
                        style = MiuixTheme.textStyles.footnote2,
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.onPrimary,
                    )
                }
            }
            AnimatedVisibility(
                visible = badge == null && dot,
                enter = fadeIn(tween(140)) + scaleIn(initialScale = 0.5f, animationSpec = spring(dampingRatio = 0.75f, stiffness = 500f)),
                exit = fadeOut(tween(100)) + scaleOut(targetScale = 0.5f, animationSpec = tween(100)),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 2.dp, y = (-1).dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .background(StatusSuccess, CircleShape),
                )
            }
        }
    }
}

/** 行内状态圆点：运行中为成功色，空闲为次要色，已退出为错误色。 */
@Composable
internal fun StatusDot(color: Color, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(7.dp)
            .background(color, CircleShape),
    )
}

/** 列表行尾的紧凑图标操作。 */
@Composable
internal fun RowIconAction(
    icon: VariableSymbol,
    contentDescription: String,
    onClick: () -> Unit,
    tint: Color = MiuixTheme.colorScheme.onSurfaceVariantActions,
) {
    IconButton(onClick = onClick, minWidth = 36.dp, minHeight = 36.dp) {
        Icon(
            painter = rememberSymbolPainter(icon),
            contentDescription = contentDescription,
            modifier = Modifier.size(19.dp),
            tint = tint,
        )
    }
}

