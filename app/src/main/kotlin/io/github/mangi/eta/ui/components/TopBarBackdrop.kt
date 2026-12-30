package io.github.mangi.eta.ui.components

import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import io.github.mangi.eta.ui.app.LocalAppearanceSettings
import io.github.mangi.eta.ui.layout.BottomBarBackdropLayout
import io.github.mangi.eta.ui.layout.TopBarBackdropLayout
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.blur.ProgressiveBlur
import top.yukonga.miuix.kmp.blur.progressiveTextureBlur
import top.yukonga.miuix.kmp.glass.GlassTopAppBarDefaults
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported

@Composable
internal fun progressiveTopBarBackdrop(backdrop: Backdrop?): Backdrop? =
    backdrop.takeIf { LocalAppearanceSettings.current.progressiveBlurEnabled && isRuntimeShaderSupported() }

@Composable
internal fun TopBarBackdrop(
    progressiveBackdrop: Backdrop?,
    backgroundColor: Color,
    fallbackBrush: Brush,
    modifier: Modifier = Modifier,
    captureModifier: Modifier = Modifier,
    backdropAlpha: (() -> Float)? = null,
    content: @Composable () -> Unit,
) {
    val alphaModifier = if (backdropAlpha != null) {
        Modifier.graphicsLayer { alpha = backdropAlpha().coerceIn(0f, 1f) }
    } else {
        Modifier
    }
    val background = if (progressiveBackdrop != null) {
        val scrimBrush = remember(backgroundColor) {
            Brush.verticalGradient(
                0f to backgroundColor.copy(alpha = 0.56f),
                0.25f to backgroundColor.copy(alpha = 0.48f),
                0.5f to backgroundColor.copy(alpha = 0.34f),
                0.75f to backgroundColor.copy(alpha = 0.16f),
                0.9f to backgroundColor.copy(alpha = 0.05f),
                1f to Color.Transparent,
            )
        }
        captureModifier
            .then(alphaModifier)
            .progressiveTextureBlur(
                backdrop = progressiveBackdrop,
                shape = RectangleShape,
                gradient = ProgressiveBlur.Top,
                blurRadius = GlassTopAppBarDefaults.ProgressiveBlurRadius.value,
            )
            .drawWithContent {
                drawContent()
                drawRect(brush = scrimBrush)
            }
    } else {
        alphaModifier.background(fallbackBrush)
    }
    TopBarBackdropLayout(
        modifier = modifier,
        backgroundHeight = { height ->
            if (progressiveBackdrop != null) height + GlassTopAppBarDefaults.ProgressiveBlurOverhang.roundToPx()
            else height + GlassTopAppBarDefaults.BandOverhang.roundToPx()
        },
        backgroundModifier = background,
        content = content,
    )
}

@Composable
internal fun BottomBarBackdrop(
    progressiveBackdrop: Backdrop?,
    backgroundColor: Color,
    fallbackBrush: Brush,
    modifier: Modifier = Modifier,
    captureModifier: Modifier = Modifier,
    backdropAlpha: (() -> Float)? = null,
    content: @Composable () -> Unit,
) {
    val alphaModifier = if (backdropAlpha != null) {
        Modifier.graphicsLayer { alpha = backdropAlpha().coerceIn(0f, 1f) }
    } else {
        Modifier
    }
    val background = if (progressiveBackdrop != null) {
        val scrimBrush = remember(backgroundColor) {
            Brush.verticalGradient(
                0f to Color.Transparent,
                0.1f to backgroundColor.copy(alpha = 0.05f),
                0.25f to backgroundColor.copy(alpha = 0.16f),
                0.5f to backgroundColor.copy(alpha = 0.34f),
                0.75f to backgroundColor.copy(alpha = 0.48f),
                1f to backgroundColor.copy(alpha = 0.56f),
            )
        }
        captureModifier
            .then(alphaModifier)
            .progressiveTextureBlur(
                backdrop = progressiveBackdrop,
                shape = RectangleShape,
                gradient = ProgressiveBlur.Bottom,
                blurRadius = GlassTopAppBarDefaults.ProgressiveBlurRadius.value,
            )
            .drawWithContent {
                drawContent()
                drawRect(brush = scrimBrush)
            }
    } else {
        alphaModifier.background(fallbackBrush)
    }
    BottomBarBackdropLayout(
        modifier = modifier,
        backgroundHeight = { height ->
            if (progressiveBackdrop != null) height + GlassTopAppBarDefaults.ProgressiveBlurOverhang.roundToPx()
            else height + GlassTopAppBarDefaults.BandOverhang.roundToPx()
        },
        backgroundModifier = background,
        content = content,
    )
}
