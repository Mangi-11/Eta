package io.github.mangi.eta.ui.components.browser

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.browser.BrowserActionReceipt
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.GlobalVpn
import top.yukonga.miuix.kmp.icon.symbol.Lock
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 聊天流 `browser_use` 工具详情内的横向操作回执胶片带。
 *
 * 按时间顺序展示本次浏览器会话的关键操作缩略图与点击落点标示；
 * 含敏感输入框的操作自动替换为隐私保护占位，绝不泄露输入画面。
 */
@Composable
internal fun BrowserReceiptStrip(
    receipts: List<BrowserActionReceipt>,
    onOpenBrowser: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (receipts.isEmpty()) return
    val colors = MiuixTheme.colorScheme
    val accent = colors.primary

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.browser_stage_receipt_strip),
                style = MiuixTheme.textStyles.footnote2,
                fontWeight = FontWeight.Medium,
                color = colors.onSurfaceVariantSummary,
            )
            Text(
                text = "${receipts.size}",
                style = MiuixTheme.textStyles.footnote2,
                color = colors.onSurfaceVariantSummary,
            )
        }
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(end = 4.dp),
        ) {
            items(items = receipts, key = { it.id }) { receipt ->
                Column(
                    modifier = Modifier
                        .width(118.dp)
                        .squircleSurface(color = colors.surfaceContainer, cornerRadius = 10.dp)
                        .squircleBorder(
                            width = 0.5.dp,
                            color = colors.outline.copy(alpha = 0.35f),
                            cornerRadius = 10.dp,
                        )
                        .clickable(onClick = onOpenBrowser)
                        .padding(5.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(68.dp)
                            .clip(RoundedCornerShape(7.dp))
                            .background(colors.surfaceContainerHigh),
                        contentAlignment = Alignment.Center,
                    ) {
                        val thumb = receipt.thumbnail
                        if (thumb != null && !receipt.sensitiveSkipped) {
                            Image(
                                bitmap = thumb,
                                contentDescription = receipt.label,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                            receipt.focusPoint?.let { pt ->
                                Canvas(modifier = Modifier.fillMaxSize()) {
                                    val c = Offset(pt.x * size.width, pt.y * size.height)
                                    drawCircle(color = accent.copy(alpha = 0.28f), radius = 8.dp.toPx(), center = c)
                                    drawCircle(
                                        color = accent,
                                        radius = 8.dp.toPx(),
                                        center = c,
                                        style = Stroke(width = 1.4.dp.toPx()),
                                    )
                                    drawCircle(color = accent, radius = 2.4.dp.toPx(), center = c)
                                }
                            }
                        } else {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Icon(
                                    painter = rememberSymbolPainter(
                                        if (receipt.sensitiveSkipped) MiuixIcons.Symbol.Lock else MiuixIcons.Symbol.GlobalVpn,
                                    ),
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                    tint = colors.onSurfaceVariantSummary,
                                )
                                if (receipt.sensitiveSkipped) {
                                    Text(
                                        text = stringResource(R.string.browser_stage_sensitive_hidden),
                                        fontSize = 9.5.sp,
                                        color = colors.onSurfaceVariantSummary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                    Text(
                        text = receipt.label,
                        fontSize = 10.5.sp,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
