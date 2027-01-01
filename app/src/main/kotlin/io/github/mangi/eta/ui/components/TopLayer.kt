package io.github.mangi.eta.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.ui.app.LocalTopLayer
import top.yukonga.miuix.kmp.window.LocalWindowComponentFrame
import top.yukonga.miuix.kmp.window.WindowComponentFrame

/**
 * 全窗口顶层承载器状态：将页内弹层提升到根宿主，避免被顶栏、导航容器或侧栏裁剪或遮挡。
 */
@Stable
internal class TopLayerState {
    val entries = mutableStateListOf<TopLayerEntry>()
}

@Stable
internal class TopLayerEntry {
    var content by mutableStateOf<@Composable BoxScope.() -> Unit>({})
    private var syncedToken by mutableStateOf<Any?>(null)
    private var lastRenderedToken: Any? = null

    fun recordRendered(token: Any) {
        // 读取 syncedToken 将宿主重组作用域订阅到当前条目；跨 SubcomposeLayout 时即使
        // ComposableLambda 的内部 scope 追踪在宿主 applyChanges 前失效，仍可稳定触发更新。
        if (syncedToken !== token || lastRenderedToken !== token) {
            lastRenderedToken = token
        }
    }

    fun syncContent(content: @Composable BoxScope.() -> Unit, token: Any) {
        this.content = content
        if (lastRenderedToken !== token) {
            syncedToken = token
        }
    }
}

/**
 * 将 [content] 提升到最近的 [TopLayerHost] 渲染；在独立测试等无顶层宿主的环境中回退为原地全尺寸容器。
 */
@Composable
internal inline fun TopLayer(crossinline content: @Composable BoxScope.() -> Unit) {
    val layer = LocalTopLayer.current
    val entry = rememberTopLayerEntry(layer)
    val renderToken = if (entry != null) Any() else null
    TopLayerRegistration(
        layer = layer,
        entry = entry,
        renderToken = renderToken,
        content = {
            if (entry != null && renderToken != null) {
                entry.recordRendered(renderToken)
            }
            content()
        },
    )
}

@Composable
internal fun rememberTopLayerEntry(layer: TopLayerState?): TopLayerEntry? =
    remember(layer) { if (layer != null) TopLayerEntry() else null }

@Composable
@NonRestartableComposable
internal fun TopLayerRegistration(
    layer: TopLayerState?,
    entry: TopLayerEntry?,
    renderToken: Any?,
    content: @Composable BoxScope.() -> Unit,
) {
    if (layer == null || entry == null || renderToken == null) {
        Box(modifier = Modifier.fillMaxSize(), content = content)
        return
    }
    SideEffect { entry.syncContent(content, renderToken) }
    DisposableEffect(layer, entry) {
        layer.entries += entry
        onDispose { layer.entries -= entry }
    }
}

@Composable
internal fun TopLayerHost(
    state: TopLayerState,
    modifier: Modifier = Modifier,
    onActiveOverlayChanged: (Boolean) -> Unit = {},
) {
    val currentOnActiveOverlayChanged by rememberUpdatedState(onActiveOverlayChanged)
    LaunchedEffect(state.entries.size) {
        if (state.entries.isEmpty()) {
            currentOnActiveOverlayChanged(false)
        }
    }
    // Miuix GlassPopupSurface 默认安全区仅包含 systemBars + displayCutout，不含软键盘（ime）。
    // 在顶层弹层宿主中将 ime 并入 LocalWindowComponentFrame，使所有浮层在键盘弹起时自动避让键盘。
    val existingFrame = LocalWindowComponentFrame.current
    val imeInsets = WindowInsets.ime
    val popupFrame = remember(existingFrame, imeInsets) {
        WindowComponentFrame(
            insets = existingFrame?.insets?.union(imeInsets) ?: imeInsets,
            topCornerRadius = existingFrame?.topCornerRadius ?: 0.dp,
            bottomCornerRadius = existingFrame?.bottomCornerRadius ?: 0.dp,
        )
    }
    CompositionLocalProvider(LocalWindowComponentFrame provides popupFrame) {
        Box(modifier = modifier.fillMaxSize()) {
            Box(
                modifier = Modifier.onSizeChanged { size ->
                    currentOnActiveOverlayChanged(size.width > 0 && size.height > 0)
                },
            ) {
                state.entries.forEach { entry ->
                    key(entry) { entry.content(this) }
                }
            }
        }
    }
}
