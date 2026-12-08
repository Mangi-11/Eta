package io.github.mangi.eta.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.symbol.toImageVector

/**
 * 为仅接受 [ImageVector] 的外部组件（如 `GlassPopupItem`）缓存 [VariableSymbol] 的矢量快照，
 * 避免在重组阶段重复解析符号轮廓。
 */
@Composable
internal fun rememberSymbolVector(
    symbol: VariableSymbol,
    weight: Float = symbol.defaultWeight,
    defaultSize: Dp = 24.dp,
): ImageVector = remember(symbol, weight, defaultSize) {
    symbol.toImageVector(weight = weight, defaultSize = defaultSize)
}
