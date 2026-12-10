package io.github.mangi.eta.ui.components

import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import io.github.mangi.eta.ui.app.LocalAppearanceSettings
import io.github.mangi.eta.ui.app.LocalHorizontalCutoutSides
import io.github.mangi.eta.ui.layout.horizontalCutoutPadding
import io.github.mangi.eta.ui.layout.rememberIsWideScreen
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.glass.GlassTopAppBar
import top.yukonga.miuix.kmp.glass.GlassTopAppBarDefaults
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 自适应 OS4 玻璃顶栏：宽屏固定小标题，手机使用可折叠大标题；
 * 支持 `RuntimeShader` 时直接使用 OS4 渐进模糊，否则回落纯色底；传入 [isContentScrolled] 时与列表位置严格同步。
 */
@Composable
fun AdaptiveTopAppBar(
    title: String,
    modifier: Modifier = Modifier,
    backdrop: Backdrop? = null,
    progressiveBlur: Boolean = isRuntimeShaderSupported() && LocalAppearanceSettings.current.progressiveBlurEnabled,
    expandable: Boolean = !rememberIsWideScreen(),
    subtitle: String = "",
    scrollBehavior: ScrollBehavior? = null,
    isContentScrolled: Boolean? = null,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    bottomContent: @Composable () -> Unit = {},
) {
    val surfaceColor = MiuixTheme.colorScheme.surface
    val bandBrush = remember(surfaceColor) { GlassTopAppBarDefaults.bandBrush(surfaceColor) }
    val horizontalCutoutSides = LocalHorizontalCutoutSides.current
    val overrideHorizontalInsets = horizontalCutoutSides != WindowInsetsSides.Horizontal
    val barContentModifier = if (overrideHorizontalInsets) Modifier.horizontalCutoutPadding() else Modifier
    if (isContentScrolled != null) {
        GlassTopAppBar(
            title = title,
            isContentScrolled = isContentScrolled,
            modifier = modifier,
            contentModifier = barContentModifier,
            expandable = expandable,
            progressiveBlur = progressiveBlur,
            backdrop = backdrop,
            subtitle = subtitle,
            scrollBehavior = scrollBehavior,
            bandBrush = bandBrush,
            defaultWindowInsetsPadding = !overrideHorizontalInsets,
            navigationIcon = navigationIcon,
            actions = actions,
            bottomContent = bottomContent,
        )
    } else {
        GlassTopAppBar(
            title = title,
            modifier = modifier,
            contentModifier = barContentModifier,
            expandable = expandable,
            progressiveBlur = progressiveBlur,
            backdrop = backdrop,
            subtitle = subtitle,
            scrollBehavior = scrollBehavior,
            bandBrush = bandBrush,
            defaultWindowInsetsPadding = !overrideHorizontalInsets,
            navigationIcon = navigationIcon,
            actions = actions,
            bottomContent = bottomContent,
        )
    }
}
