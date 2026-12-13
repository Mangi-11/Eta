package io.github.mangi.eta.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 可选中的胶囊标签：用于筛选与少量互斥/多选项。
 * 对齐 Miuix `GlassTabRowDefaults.primaryColors()` 的视觉语义：
 * 未选中为柔和半透灰底，选中为实心 `primary` 胶囊 + `onPrimary` 文字，
 * 在页面底、卡片与玻璃弹层上都能清晰辨识选中态并自动跟随 Monet 强调色。
 */
@Composable
internal fun ChoiceChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = MiuixTheme.colorScheme
    val isDark = colors.background.luminance() < 0.5f
    val container by animateColorAsState(
        targetValue = when {
            selected && !enabled -> colors.disabledPrimary
            selected -> colors.primary
            else -> colors.onSurface.copy(alpha = if (isDark) 0.09f else 0.059f)
        },
        animationSpec = tween(durationMillis = 160),
        label = "choice_chip_container",
    )
    val content by animateColorAsState(
        targetValue = when {
            !enabled && selected -> colors.disabledOnPrimary
            !enabled -> colors.disabledOnSecondaryVariant
            selected -> colors.onPrimary
            else -> colors.onSurfaceSecondary
        },
        animationSpec = tween(durationMillis = 160),
        label = "choice_chip_content",
    )
    Text(
        text = text,
        style = MiuixTheme.textStyles.footnote1,
        fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
        color = content,
        maxLines = 1,
        modifier = modifier
            .semantics { this.selected = selected }
            .squircleSurface(color = container, cornerRadius = 16.dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
    )
}
