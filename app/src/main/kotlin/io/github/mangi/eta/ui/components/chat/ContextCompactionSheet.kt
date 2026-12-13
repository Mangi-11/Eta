package io.github.mangi.eta.ui.components.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.ui.app.LocalAppearanceSettings
import io.github.mangi.eta.ui.components.EtaMonospace
import io.github.mangi.eta.ui.components.StatusError
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.markdown.MarkdownTone
import io.github.mangi.eta.ui.markdown.StaticMarkdown
import io.github.mangi.eta.ui.model.SystemNoticeMessageUi
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.Compress
import top.yukonga.miuix.kmp.icon.symbol.Copy
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Immutable
internal data class CompactionHistoryEntry(
    val archiveId: String,
    val summaryText: String,
    val coveredUserTurns: Int?,
)

@Immutable
internal data class CompactionHistoryIndex(
    val byArchiveId: Map<String, CompactionHistoryEntry> = emptyMap(),
    val latestFallback: CompactionHistoryEntry? = null,
) {
    fun resolve(archiveId: String): CompactionHistoryEntry? = when {
        archiveId.isNotBlank() -> byArchiveId[archiveId]
        else -> latestFallback
    }

    companion object {
        val Empty = CompactionHistoryIndex()
    }
}

/**
 * 兼容升级前已压缩的历史会话：从当前会话的 `history` 中反查对应的摘要正文，
 * 避免老记录在未落库 `summaryText` 时点开看不到内容。
 */
internal val LocalCompactionHistorySummaries = staticCompositionLocalOf { CompactionHistoryIndex.Empty }

internal fun extractCompactionHistoryIndex(
    history: List<AgentModelClient.ConversationMessage>,
): CompactionHistoryIndex {
    if (history.isEmpty()) return CompactionHistoryIndex.Empty
    val byArchiveId = linkedMapOf<String, CompactionHistoryEntry>()
    var latest: CompactionHistoryEntry? = null
    history.forEach { message ->
        val isSummary = message.contextSummary ||
            message.compactedUserTurns > 0 ||
            message.compactionArchiveId.isNotBlank() ||
            message.content.startsWith(COMPACTION_HEADER_PREFIX)
        if (!isSummary) return@forEach
        val cleaned = stripCompactionMachineHeader(message.content)
        if (cleaned.isBlank()) return@forEach
        val entry = CompactionHistoryEntry(
            archiveId = message.compactionArchiveId,
            summaryText = cleaned,
            coveredUserTurns = message.compactedUserTurns.takeIf { it > 0 },
        )
        if (entry.archiveId.isNotBlank()) {
            byArchiveId[entry.archiveId] = entry
        }
        latest = entry
    }
    return CompactionHistoryIndex(byArchiveId = byArchiveId, latestFallback = latest)
}

/** 剥离注入给模型阅读的内部归档指令头，让面板中直接展示清晰可读的摘要正文。 */
internal fun stripCompactionMachineHeader(content: String): String {
    val trimmed = content.trim()
    if (!trimmed.startsWith(COMPACTION_HEADER_PREFIX)) return trimmed
    val headerEnd = trimmed.indexOf("]\n")
    return if (headerEnd >= 0) trimmed.substring(headerEnd + 2).trim() else trimmed
}

internal fun isCompactionFailureDetail(detail: String?): Boolean {
    val text = detail?.trim().orEmpty()
    if (text.isEmpty()) return false
    return text.startsWith("上下文压缩失败") ||
        text.startsWith("上下文压缩已中断") ||
        text.startsWith("上下文压缩已停止") ||
        text == AppStrings.get(R.string.ui_misc_compaction_failed, "上下文压缩失败") ||
        text == AppStrings.get(R.string.ui_misc_compaction_interrupted, "上下文压缩已中断") ||
        text == AppStrings.get(R.string.ui_misc_compaction_stopped, "上下文压缩已停止")
}

/**
 * 上下文压缩时间线胶囊：
 * - 运行中展示图标脉冲，不可点击；
 * - 失败态展示轻量错误着色；
 * - 完成后保持精炼单行并附带右箭头，点击弹出 GlassBottomSheet 查看完整压缩摘要。
 */
@Composable
internal fun ContextCompactionMarker(
    message: SystemNoticeMessageUi,
    modifier: Modifier = Modifier,
) {
    val historyIndex = LocalCompactionHistorySummaries.current
    val fallbackEntry = remember(historyIndex, message.summaryText, message.archiveId) {
        if (message.summaryText.isNullOrBlank()) historyIndex.resolve(message.archiveId) else null
    }
    val resolvedSummary = remember(message.summaryText, fallbackEntry) {
        message.summaryText?.takeIf(String::isNotBlank) ?: fallbackEntry?.summaryText
    }
    val resolvedCoveredTurns = message.coveredUserTurns ?: fallbackEntry?.coveredUserTurns
    val failed = !message.running && isCompactionFailureDetail(message.detail)
    val hasMetrics = message.archiveId.isNotBlank() ||
        message.tokensBefore != null ||
        message.usage != null ||
        resolvedCoveredTurns != null
    val canInspect = !message.running && !failed && (resolvedSummary != null || hasMetrics)
    var showSheet by rememberSaveable(message.id) { mutableStateOf(false) }

    val pulseAlpha = rememberActivePulse(active = message.running, label = "compaction_pulse")
    val colors = MiuixTheme.colorScheme
    val pillShape = RoundedCornerShape(percent = 50)
    val containerColor = if (failed) StatusError.copy(alpha = 0.08f) else colors.surfaceContainer
    val borderColor = if (failed) StatusError.copy(alpha = 0.28f) else colors.outline.copy(alpha = 0.45f)
    val iconTint = when {
        message.running -> colors.primary
        failed -> StatusError
        else -> colors.onSurfaceVariantSummary
    }
    val textColor = if (failed) StatusError else colors.onSurfaceVariantSummary

    val pillLabel = when {
        message.running -> message.detail?.takeIf(String::isNotBlank)
            ?: stringResource(R.string.context_compaction)
        failed -> message.detail?.takeIf(String::isNotBlank)
            ?: stringResource(R.string.ui_misc_compaction_failed)
        else -> buildList {
            add(stringResource(R.string.compaction_marker_done))
            when {
                resolvedCoveredTurns != null && resolvedCoveredTurns > 0 ->
                    add(
                        pluralStringResource(
                            R.plurals.compaction_covered_turns_short,
                            resolvedCoveredTurns,
                            resolvedCoveredTurns,
                        ),
                    )
                message.archiveId.isNotBlank() -> add(message.archiveId)
            }
        }.joinToString(" · ")
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .clip(pillShape)
                .background(containerColor)
                .border(0.5.dp, borderColor, pillShape)
                .then(if (canInspect) Modifier.clickable { showSheet = true } else Modifier)
                .padding(
                    start = 12.dp,
                    end = if (canInspect) 8.dp else 12.dp,
                    top = 6.dp,
                    bottom = 6.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = rememberSymbolPainter(MiuixIcons.Symbol.Compress),
                contentDescription = null,
                modifier = Modifier
                    .size(12.5.dp)
                    .graphicsLayer(alpha = if (message.running) pulseAlpha else 1f),
                tint = iconTint,
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = pillLabel,
                style = MiuixTheme.textStyles.footnote1.copy(fontFeatureSettings = "tnum"),
                color = textColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (canInspect) {
                Spacer(modifier = Modifier.width(4.dp))
                Icon(
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.ChevronForward),
                    contentDescription = stringResource(R.string.compaction_view_summary_desc),
                    modifier = Modifier.size(13.dp),
                    tint = colors.onSurfaceVariantActions,
                )
            }
        }
    }

    if (canInspect) {
        ContextCompactionSheet(
            show = showSheet,
            message = message,
            summaryText = resolvedSummary,
            coveredUserTurns = resolvedCoveredTurns,
            onDismiss = { showSheet = false },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ContextCompactionSheet(
    show: Boolean,
    message: SystemNoticeMessageUi,
    summaryText: String?,
    coveredUserTurns: Int?,
    onDismiss: () -> Unit,
) {
    GlassBottomSheet(
        show = show,
        backdrop = currentGlassOverlayBackdrop(),
        progressiveBlur = LocalAppearanceSettings.current.progressiveBlurEnabled,
        title = stringResource(R.string.compaction_sheet_title),
        onDismissRequest = onDismiss,
    ) { innerPadding ->
        val density = LocalDensity.current
        val maxSheetHeight = with(density) { LocalWindowInfo.current.containerSize.height.toDp() } * 0.78f
        val colors = MiuixTheme.colorScheme
        @Suppress("DEPRECATION")
        val clipboardManager = LocalClipboardManager.current
        val copyContent = summaryText?.trim().orEmpty()
        var copied by remember(copyContent) { mutableStateOf(false) }
        LaunchedEffect(copied) {
            if (copied) {
                delay(1_400L)
                copied = false
            }
        }

        val metaParts = buildList {
            if (coveredUserTurns != null && coveredUserTurns > 0) {
                add(
                    pluralStringResource(
                        R.plurals.compaction_sheet_covered_turns,
                        coveredUserTurns,
                        coveredUserTurns,
                    ),
                )
            }
            message.tokensBefore?.takeIf { it > 0 }?.let { before ->
                add(stringResource(R.string.compaction_sheet_tokens_before, formatExactTokenCount(before)))
            }
            message.usage?.outputTokens?.takeIf { it > 0 }?.let { out ->
                add(stringResource(R.string.compaction_sheet_summary_tokens, formatExactTokenCount(out)))
            }
            message.usage?.llmMs?.takeIf { it > 0L }?.let { ms ->
                add(formatStatDuration(ms))
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxSheetHeight)
                .padding(innerPadding)
                .navigationBarsPadding()
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 顶部固定元信息与一键复制：滚动长摘要时操作按钮始终可达。
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FlowRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (message.archiveId.isNotBlank()) {
                        Box(
                            modifier = Modifier
                                .squircleSurface(
                                    color = colors.surfaceContainer,
                                    cornerRadius = 6.dp,
                                )
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = message.archiveId,
                                style = MiuixTheme.textStyles.footnote2.copy(
                                    fontFamily = EtaMonospace,
                                    fontWeight = FontWeight.Medium,
                                ),
                                color = colors.onSurfaceVariantSummary,
                                maxLines = 1,
                            )
                        }
                    }
                    if (metaParts.isNotEmpty()) {
                        Text(
                            text = metaParts.joinToString(" · "),
                            style = MiuixTheme.textStyles.footnote2.copy(
                                fontFeatureSettings = "tnum",
                                lineHeight = 18.sp,
                            ),
                            color = colors.onSurfaceVariantSummary,
                        )
                    }
                }
                if (copyContent.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .squircleSurface(
                                color = colors.onSurface.copy(
                                    alpha = if (colors.surface.luminance() < 0.5f) 0.09f else 0.059f,
                                ),
                                cornerRadius = 16.dp,
                            )
                            .clickable {
                                @Suppress("DEPRECATION")
                                clipboardManager.setText(AnnotatedString(copyContent))
                                copied = true
                            }
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            painter = rememberSymbolPainter(if (copied) MiuixIcons.Symbol.Ok else MiuixIcons.Symbol.Copy),
                            contentDescription = null,
                            modifier = Modifier.size(13.dp),
                            tint = if (copied) colors.primary else colors.onSurfaceSecondary,
                        )
                        Text(
                            text = stringResource(if (copied) R.string.copy_copied else R.string.ui_copy_4edd1d),
                            style = MiuixTheme.textStyles.footnote1,
                            color = if (copied) colors.primary else colors.onSurfaceSecondary,
                            maxLines = 1,
                        )
                    }
                }
            }

            // 摘要正文卡片：使用 StaticMarkdown 完整排版标题、列表与关键线索，支持长按选择。
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .squircleSurface(
                            color = colors.surfaceContainer,
                            cornerRadius = 14.dp,
                        )
                        .squircleBorder(
                            width = 0.5.dp,
                            color = colors.outline.copy(alpha = 0.45f),
                            cornerRadius = 14.dp,
                        )
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    if (copyContent.isNotEmpty()) {
                        SelectionContainer {
                            StaticMarkdown(
                                content = copyContent,
                                tone = MarkdownTone.Answer,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    } else {
                        Text(
                            text = stringResource(R.string.compaction_sheet_empty_legacy),
                            style = MiuixTheme.textStyles.body2,
                            color = colors.onSurfaceVariantSummary,
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.compaction_sheet_footer_note),
                    style = MiuixTheme.textStyles.footnote2,
                    color = colors.onSurfaceVariantSummary.copy(alpha = 0.78f),
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }
    }
}

private const val COMPACTION_HEADER_PREFIX = "[Eta 上下文摘要"
