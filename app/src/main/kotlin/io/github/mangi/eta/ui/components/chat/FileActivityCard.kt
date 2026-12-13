package io.github.mangi.eta.ui.components.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.terminal.files.DiffLine
import io.github.mangi.eta.agent.terminal.files.DiffLineKind
import io.github.mangi.eta.agent.terminal.files.FileActivityPayload
import io.github.mangi.eta.ui.app.LocalAppearanceSettings
import io.github.mangi.eta.ui.components.ChoiceChip
import io.github.mangi.eta.ui.components.EtaMonospace
import io.github.mangi.eta.ui.components.StatusError
import io.github.mangi.eta.ui.components.StatusSuccess
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.Copy
import top.yukonga.miuix.kmp.icon.symbol.Document
import top.yukonga.miuix.kmp.icon.symbol.File
import top.yukonga.miuix.kmp.icon.symbol.Folder
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

private data class DiffVisualPalette(
    val addFg: Color,
    val addBg: Color,
    val addBar: Color,
    val removeFg: Color,
    val removeBg: Color,
    val removeBar: Color,
    val gutterFg: Color,
    val gapBg: Color,
)

@Composable
private fun rememberDiffPalette(): DiffVisualPalette {
    val colors = MiuixTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val addFg = if (isDark) Color(0xFF4CD97B) else Color(0xFF188038)
    val removeFg = StatusError
    return DiffVisualPalette(
        addFg = addFg,
        addBg = StatusSuccess.copy(alpha = if (isDark) 0.14f else 0.10f),
        addBar = StatusSuccess.copy(alpha = if (isDark) 0.85f else 0.72f),
        removeFg = removeFg,
        removeBg = removeFg.copy(alpha = if (isDark) 0.14f else 0.09f),
        removeBar = removeFg.copy(alpha = if (isDark) 0.85f else 0.72f),
        gutterFg = colors.onSurfaceVariantSummary.copy(alpha = 0.58f),
        gapBg = colors.surfaceVariant.copy(alpha = if (isDark) 0.55f else 0.48f),
    )
}

/** 折叠行右侧的紧凑徽标：展示 Diff 增删、行数、命中数或非零退出码。 */
@Composable
internal fun ToolRowTrailingBadge(
    badge: ToolRowBadgeUi,
    modifier: Modifier = Modifier,
) {
    val palette = rememberDiffPalette()
    val monoStyle = MiuixTheme.textStyles.footnote2.copy(
        fontFamily = EtaMonospace,
        fontSize = 11.5.sp,
        lineHeight = 15.sp,
        fontWeight = FontWeight.Medium,
        fontFeatureSettings = "tnum",
    )
    when (badge) {
        is ToolRowBadgeUi.DiffStat -> Row(
            modifier = modifier,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (badge.added > 0) {
                Text(
                    text = "+${badge.added}",
                    style = monoStyle,
                    color = palette.addFg,
                    maxLines = 1,
                )
            }
            if (badge.removed > 0) {
                Text(
                    text = "-${badge.removed}",
                    style = monoStyle,
                    color = palette.removeFg,
                    maxLines = 1,
                )
            }
        }
        is ToolRowBadgeUi.AddedCount -> Text(
            text = "+${badge.added}",
            style = monoStyle,
            color = palette.addFg,
            maxLines = 1,
            modifier = modifier,
        )
        is ToolRowBadgeUi.MutedText -> Text(
            text = badge.text,
            style = MiuixTheme.textStyles.footnote2.copy(
                fontSize = 11.5.sp,
                lineHeight = 15.sp,
                fontFeatureSettings = "tnum",
            ),
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.8f),
            maxLines = 1,
            modifier = modifier,
        )
        is ToolRowBadgeUi.ErrorPill -> Box(
            modifier = modifier
                .squircleSurface(
                    color = StatusError.copy(alpha = 0.10f),
                    cornerRadius = 6.dp,
                )
                .padding(horizontal = 6.dp, vertical = 2.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = badge.text,
                style = monoStyle.copy(fontSize = 11.sp, lineHeight = 14.sp),
                color = StatusError,
                maxLines = 1,
            )
        }
    }
}

/**
 * 聊天时间线内联展开的轻量文件卡片：
 * 固定采用「头 + 中间折叠 + 尾」有界预览，不内置纵向滚动，避免与聊天 LazyColumn 抢手势。
 */
@Composable
internal fun FileActivityInlineCard(
    payload: FileActivityPayload,
    failed: Boolean,
    failureSummary: String?,
    onOpenFull: () -> Unit,
    modifier: Modifier = Modifier,
) {
    @Suppress("DEPRECATION")
    val clipboardManager = LocalClipboardManager.current
    val copyText = remember(payload) { payload.plainCopyText() }
    var copied by remember(copyText) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_400L)
            copied = false
        }
    }

    val diffSlice = remember(payload.diffLines) {
        if (payload.diffLines.isNotEmpty()) sliceDiffForInline(payload.diffLines) else null
    }
    val textSlice = remember(payload.lines) {
        if (payload.lines.isNotEmpty()) sliceTextLinesForInline(payload.lines) else null
    }
    val grepSlice = remember(payload.grepGroups) {
        if (payload.grepGroups.isNotEmpty()) sliceGrepForInline(payload.grepGroups) else null
    }
    val entrySlice = remember(payload.entries) {
        if (payload.entries.isNotEmpty()) sliceEntriesForInline(payload.entries) else null
    }

    val hasLongContent = remember(payload) {
        payload.diffLines.any { it.text.length > LONG_LINE_FOOTER_THRESHOLD } ||
            payload.lines.any { it.text.length > LONG_LINE_FOOTER_THRESHOLD } ||
            payload.grepGroups.any { g -> g.matches.any { it.text.length > LONG_LINE_FOOTER_THRESHOLD } }
    }
    val showFullFooter = when {
        diffSlice != null -> diffSlice.hiddenLines > 0 || payload.truncated || hasLongContent || payload.diffLines.size > 6
        textSlice != null -> textSlice.hiddenLines > 0 || payload.truncated || hasLongContent || payload.lines.size > 6
        grepSlice != null -> grepSlice.hiddenMatches > 0 || payload.truncated || hasLongContent || payload.totalCount > 5
        entrySlice != null -> entrySlice.hiddenItems > 0 || payload.truncated || payload.entries.size > 6
        else -> false
    }

    val colors = MiuixTheme.colorScheme
    val headerLabel = remember(payload.path, payload.query) {
        when {
            payload.path.isNotBlank() -> compactDisplayPath(payload.path, maxChars = 44)
            payload.query.isNotBlank() -> payload.query
            else -> ""
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .squircleSurface(
                color = colors.surfaceContainer,
                cornerRadius = 12.dp,
            )
            .squircleBorder(
                width = 0.5.dp,
                color = colors.outline.copy(alpha = 0.45f),
                cornerRadius = 12.dp,
            ),
    ) {
        // 顶栏：精简路径 + 环境徽标 + 一键复制
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 3.dp, bottom = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (payload.environment.equals("linux", ignoreCase = true)) {
                Box(
                    modifier = Modifier
                        .squircleSurface(color = colors.surfaceVariant, cornerRadius = 5.dp)
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                ) {
                    Text(
                        text = "Linux",
                        style = MiuixTheme.textStyles.footnote2.copy(
                            fontFamily = EtaMonospace,
                            fontSize = 10.sp,
                            lineHeight = 13.sp,
                        ),
                        color = colors.onSurfaceVariantSummary,
                        maxLines = 1,
                    )
                }
            }
            Text(
                text = headerLabel.ifBlank { payload.tool },
                style = MiuixTheme.textStyles.footnote2.copy(
                    fontFamily = EtaMonospace,
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                ),
                color = colors.onSurfaceVariantSummary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (copyText.isNotBlank()) {
                IconButton(
                    onClick = {
                        @Suppress("DEPRECATION")
                        clipboardManager.setText(AnnotatedString(copyText))
                        copied = true
                    },
                    minWidth = 32.dp,
                    minHeight = 32.dp,
                ) {
                    Icon(
                        painter = rememberSymbolPainter(if (copied) MiuixIcons.Symbol.Ok else MiuixIcons.Symbol.Copy),
                        contentDescription = stringResource(
                            if (copied) R.string.copy_copied else R.string.file_activity_copy_content,
                        ),
                        modifier = Modifier.size(14.dp),
                        tint = if (copied) colors.primary else colors.onSurfaceVariantActions,
                    )
                }
            }
        }

        if (failed && !failureSummary.isNullOrBlank()) {
            HorizontalDivider(
                thickness = 0.5.dp,
                color = colors.outline.copy(alpha = 0.35f),
            )
            Text(
                text = failureSummary,
                style = MiuixTheme.textStyles.footnote2,
                color = StatusError,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(StatusError.copy(alpha = 0.07f))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }

        val hasBody = diffSlice != null ||
            textSlice != null ||
            grepSlice != null ||
            entrySlice != null ||
            payload.tool == "stat_file"

        if (hasBody) {
            HorizontalDivider(
                thickness = 0.5.dp,
                color = colors.outline.copy(alpha = 0.35f),
            )
            when {
                diffSlice != null -> DiffLinesBlock(
                    items = diffSlice.items,
                    wrapLines = false,
                )
                textSlice != null -> TextLinesBlock(
                    items = textSlice.items,
                    wrapLines = false,
                )
                grepSlice != null -> GrepResultBlock(
                    items = grepSlice.items,
                    query = payload.query,
                    wrapLines = false,
                )
                entrySlice != null -> FileEntriesBlock(items = entrySlice.items)
                payload.tool == "stat_file" -> StatMetadataBlock(payload = payload)
            }
        }

        if (showFullFooter) {
            HorizontalDivider(
                thickness = 0.5.dp,
                color = colors.outline.copy(alpha = 0.35f),
            )
            val footerLabel = when {
                diffSlice != null -> stringResource(R.string.file_activity_open_full_diff)
                grepSlice != null -> stringResource(R.string.file_activity_open_all_matches)
                entrySlice != null -> stringResource(R.string.file_activity_open_all_items)
                else -> stringResource(R.string.file_activity_open_full_content)
            }
            val footerMeta = when {
                diffSlice != null && diffSlice.hiddenLines > 0 ->
                    pluralStringResource(R.plurals.file_activity_fold_lines, diffSlice.hiddenLines, diffSlice.hiddenLines)
                textSlice != null && textSlice.hiddenLines > 0 ->
                    pluralStringResource(R.plurals.file_activity_fold_lines, textSlice.hiddenLines, textSlice.hiddenLines)
                grepSlice != null && grepSlice.hiddenMatches > 0 ->
                    pluralStringResource(R.plurals.file_activity_fold_matches, grepSlice.hiddenMatches, grepSlice.hiddenMatches)
                entrySlice != null && entrySlice.hiddenItems > 0 ->
                    pluralStringResource(R.plurals.file_activity_fold_items, entrySlice.hiddenItems, entrySlice.hiddenItems)
                payload.truncated -> stringResource(R.string.trace_res_truncated)
                else -> null
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 36.dp)
                    .clickable(onClick = onOpenFull)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = footerLabel,
                    style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.Medium),
                    color = colors.primary,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                if (footerMeta != null) {
                    Text(
                        text = footerMeta,
                        style = MiuixTheme.textStyles.footnote2.copy(fontFeatureSettings = "tnum"),
                        color = colors.onSurfaceVariantSummary.copy(alpha = 0.78f),
                        maxLines = 1,
                        modifier = Modifier.padding(end = 4.dp),
                    )
                }
                Icon(
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.ChevronForward),
                    contentDescription = null,
                    modifier = Modifier.size(13.dp),
                    tint = colors.primary,
                )
            }
        }
    }
}

/**
 * 原生毛玻璃全量文件检视抽屉：提供自动换行 / 横向滑动切换、完整路径、复制与纵向滚动。
 */
@Composable
internal fun FileActivitySheet(
    show: Boolean,
    payload: FileActivityPayload,
    title: String,
    onDismiss: () -> Unit,
) {
    GlassBottomSheet(
        show = show,
        backdrop = currentGlassOverlayBackdrop(),
        progressiveBlur = LocalAppearanceSettings.current.progressiveBlurEnabled,
        title = title,
        onDismissRequest = onDismiss,
    ) { innerPadding ->
        FileActivitySheetContent(
            payload = payload,
            contentPadding = innerPadding,
        )
    }
}

@Composable
private fun FileActivitySheetContent(
    payload: FileActivityPayload,
    contentPadding: PaddingValues,
) {
    val density = LocalDensity.current
    val maxSheetHeight = with(density) { LocalWindowInfo.current.containerSize.height.toDp() } * 0.78f
    val colors = MiuixTheme.colorScheme
    @Suppress("DEPRECATION")
    val clipboardManager = LocalClipboardManager.current
    val copyText = remember(payload) { payload.plainCopyText() }
    var copied by remember(copyText) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_400L)
            copied = false
        }
    }

    val supportsWrapToggle = payload.diffLines.isNotEmpty() ||
        payload.lines.isNotEmpty() ||
        payload.grepGroups.isNotEmpty()
    // Diff/源码默认横向滑动保留对齐，Grep 命中句默认自动换行方便阅读。
    var wrapLines by rememberSaveable(payload.tool, payload.path, payload.query) {
        mutableStateOf(payload.grepGroups.isNotEmpty())
    }

    val fullDiffItems = remember(payload.diffLines) {
        payload.diffLines.map(InlineDiffItem::Line)
    }
    val fullTextItems = remember(payload.lines) {
        expandTextLinesWithGaps(payload.lines)
    }
    val fullGrepItems = remember(payload.grepGroups) {
        buildList {
            payload.grepGroups.forEach { group ->
                add(InlineGrepItem.FileHeader(group.path, group.matches.size))
                group.matches.forEach { add(InlineGrepItem.Match(it.line, it.text)) }
            }
        }
    }
    val fullEntryItems = remember(payload.entries) {
        payload.entries.map(InlineEntryItem::Entry)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = maxSheetHeight)
            .padding(contentPadding)
            .navigationBarsPadding()
            .padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 顶部固定元信息与操作栏：滚动长文件时始终保持「换行切换」与「复制」触手可及。
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (payload.path.isNotBlank()) {
                SelectionContainer {
                    Text(
                        text = payload.path,
                        style = MiuixTheme.textStyles.footnote2.copy(
                            fontFamily = EtaMonospace,
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                        ),
                        color = colors.onSurfaceVariantSummary,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (supportsWrapToggle) {
                    ChoiceChip(
                        text = stringResource(
                            if (wrapLines) R.string.file_activity_wrap_on else R.string.file_activity_wrap_off,
                        ),
                        selected = wrapLines,
                        onClick = { wrapLines = !wrapLines },
                    )
                }
                if (payload.tool == "edit_file" && (payload.addedLines > 0 || payload.removedLines > 0)) {
                    ToolRowTrailingBadge(
                        badge = ToolRowBadgeUi.DiffStat(payload.addedLines, payload.removedLines),
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                if (copyText.isNotBlank()) {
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
                                clipboardManager.setText(AnnotatedString(copyText))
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
        }

        // 主内容区：纵向可滚动，内部按需开启统一横向滚动。
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(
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
                    ),
            ) {
                when {
                    fullDiffItems.isNotEmpty() -> DiffLinesBlock(
                        items = fullDiffItems,
                        wrapLines = wrapLines,
                        selectable = wrapLines,
                    )
                    fullTextItems.isNotEmpty() -> TextLinesBlock(
                        items = fullTextItems,
                        wrapLines = wrapLines,
                        selectable = wrapLines,
                    )
                    fullGrepItems.isNotEmpty() -> GrepResultBlock(
                        items = fullGrepItems,
                        query = payload.query,
                        wrapLines = wrapLines,
                    )
                    fullEntryItems.isNotEmpty() -> FileEntriesBlock(items = fullEntryItems)
                    else -> StatMetadataBlock(payload = payload)
                }
            }

            if (payload.truncated) {
                Text(
                    text = stringResource(R.string.file_activity_truncated_notice),
                    style = MiuixTheme.textStyles.footnote2,
                    color = colors.onSurfaceVariantSummary.copy(alpha = 0.78f),
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun DiffLinesBlock(
    items: List<InlineDiffItem>,
    wrapLines: Boolean,
    selectable: Boolean = false,
) {
    val palette = rememberDiffPalette()
    val gutterDigits = remember(items) {
        val maxNo = items.mapNotNull { item ->
            (item as? InlineDiffItem.Line)?.diffLine?.let { maxOf(it.oldLine ?: 0, it.newLine ?: 0) }
        }.maxOrNull() ?: 0
        maxNo.toString().length.coerceIn(2, 5)
    }

    val renderRows: @Composable () -> Unit = {
        items.forEach { item ->
            when (item) {
                is InlineDiffItem.Fold -> FoldDividerRow(
                    label = pluralStringResource(R.plurals.file_activity_fold_lines, item.hiddenLines, item.hiddenLines),
                    palette = palette,
                )
                is InlineDiffItem.Line -> {
                    val diffLine = item.diffLine
                    if (diffLine.kind == DiffLineKind.HUNK_GAP) {
                        FoldDividerRow(label = "", palette = palette)
                    } else {
                        DiffCodeRow(
                            line = diffLine,
                            gutterDigits = gutterDigits,
                            wrapLines = wrapLines,
                            palette = palette,
                        )
                    }
                }
            }
        }
    }

    CodeScrollContainer(wrapLines = wrapLines, selectable = selectable, content = renderRows)
}

@Composable
private fun DiffCodeRow(
    line: DiffLine,
    gutterDigits: Int,
    wrapLines: Boolean,
    palette: DiffVisualPalette,
) {
    val rowBg = when (line.kind) {
        DiffLineKind.ADD -> palette.addBg
        DiffLineKind.REMOVE -> palette.removeBg
        else -> Color.Transparent
    }
    val accentBar = when (line.kind) {
        DiffLineKind.ADD -> palette.addBar
        DiffLineKind.REMOVE -> palette.removeBar
        else -> Color.Transparent
    }
    val signChar = when (line.kind) {
        DiffLineKind.ADD -> "+"
        DiffLineKind.REMOVE -> "-"
        else -> " "
    }
    val signColor = when (line.kind) {
        DiffLineKind.ADD -> palette.addFg
        DiffLineKind.REMOVE -> palette.removeFg
        else -> Color.Transparent
    }
    val displayLineNo = when (line.kind) {
        DiffLineKind.REMOVE -> line.oldLine
        else -> line.newLine ?: line.oldLine
    }
    val lineNoText = displayLineNo?.toString()?.padStart(gutterDigits, ' ') ?: " ".repeat(gutterDigits)
    val expandedText = remember(line.text) { line.text.replace("\t", "  ") }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(rowBg)
            .then(
                if (accentBar != Color.Transparent) {
                    Modifier.drawBehind {
                        drawRect(color = accentBar, size = Size(2.5.dp.toPx(), size.height))
                    }
                } else {
                    Modifier
                },
            )
            .padding(start = 8.dp, end = 12.dp, top = 1.5.dp, bottom = 1.5.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = lineNoText,
            style = MiuixTheme.textStyles.footnote2.copy(
                fontFamily = EtaMonospace,
                fontSize = 10.5.sp,
                lineHeight = 17.sp,
                fontFeatureSettings = "tnum",
            ),
            color = palette.gutterFg,
            softWrap = false,
            maxLines = 1,
            modifier = Modifier.padding(end = 6.dp),
        )
        Text(
            text = signChar,
            style = MiuixTheme.textStyles.footnote2.copy(
                fontFamily = EtaMonospace,
                fontSize = 11.5.sp,
                lineHeight = 17.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            color = signColor,
            softWrap = false,
            maxLines = 1,
            modifier = Modifier.padding(end = 5.dp),
        )
        Text(
            text = expandedText.ifEmpty { " " },
            style = MiuixTheme.textStyles.footnote2.copy(
                fontFamily = EtaMonospace,
                fontSize = 11.5.sp,
                lineHeight = 17.sp,
            ),
            color = MiuixTheme.colorScheme.onSurface,
            softWrap = wrapLines,
            maxLines = if (wrapLines) Int.MAX_VALUE else 1,
            modifier = if (wrapLines) Modifier.weight(1f) else Modifier,
        )
    }
}

@Composable
private fun TextLinesBlock(
    items: List<InlineTextLineItem>,
    wrapLines: Boolean,
    selectable: Boolean = false,
) {
    val palette = rememberDiffPalette()
    val hasNumbers = remember(items) {
        items.any { (it as? InlineTextLineItem.Line)?.textLine?.lineNumber != null }
    }
    val gutterDigits = remember(items) {
        val maxNo = items.mapNotNull { (it as? InlineTextLineItem.Line)?.textLine?.lineNumber }.maxOrNull() ?: 0
        maxNo.toString().length.coerceIn(2, 5)
    }

    val renderRows: @Composable () -> Unit = {
        items.forEach { item ->
            when (item) {
                is InlineTextLineItem.Gap -> FoldDividerRow(
                    label = pluralStringResource(R.plurals.file_activity_fold_lines, item.hiddenLines, item.hiddenLines),
                    palette = palette,
                )
                is InlineTextLineItem.Line -> {
                    val line = item.textLine
                    val expandedText = remember(line.text) { line.text.replace("\t", "  ") }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 10.dp, end = 12.dp, top = 1.5.dp, bottom = 1.5.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        if (hasNumbers) {
                            val lineNoText = line.lineNumber?.toString()?.padStart(gutterDigits, ' ')
                                ?: " ".repeat(gutterDigits)
                            Text(
                                text = lineNoText,
                                style = MiuixTheme.textStyles.footnote2.copy(
                                    fontFamily = EtaMonospace,
                                    fontSize = 10.5.sp,
                                    lineHeight = 17.sp,
                                    fontFeatureSettings = "tnum",
                                ),
                                color = palette.gutterFg,
                                softWrap = false,
                                maxLines = 1,
                                modifier = Modifier.padding(end = 10.dp),
                            )
                        }
                        Text(
                            text = expandedText.ifEmpty { " " },
                            style = MiuixTheme.textStyles.footnote2.copy(
                                fontFamily = EtaMonospace,
                                fontSize = 11.5.sp,
                                lineHeight = 17.sp,
                            ),
                            color = MiuixTheme.colorScheme.onSurface,
                            softWrap = wrapLines,
                            maxLines = if (wrapLines) Int.MAX_VALUE else 1,
                            modifier = if (wrapLines) Modifier.weight(1f) else Modifier,
                        )
                    }
                }
            }
        }
    }

    CodeScrollContainer(wrapLines = wrapLines, selectable = selectable, content = renderRows)
}

@Composable
private fun CodeScrollContainer(
    wrapLines: Boolean,
    selectable: Boolean,
    content: @Composable () -> Unit,
) {
    if (wrapLines) {
        val inner: @Composable () -> Unit = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
            ) {
                content()
            }
        }
        if (selectable) SelectionContainer { inner() } else inner()
    } else {
        // 单一共享横向滚动容器，保证长行与短行的 Diff 底色始终对齐到 max(卡片宽度, 最宽代码行)。
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val minContentWidth = maxWidth
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(min = minContentWidth)
                        .width(IntrinsicSize.Max)
                        .padding(vertical = 4.dp),
                ) {
                    content()
                }
            }
        }
    }
}

@Composable
private fun FoldDividerRow(
    label: String,
    palette: DiffVisualPalette,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(palette.gapBg)
            .padding(horizontal = 12.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = if (label.isBlank()) "···" else "···  $label  ···",
            style = MiuixTheme.textStyles.footnote2.copy(
                fontFamily = EtaMonospace,
                fontSize = 10.5.sp,
                lineHeight = 14.sp,
                fontFeatureSettings = "tnum",
            ),
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.72f),
            softWrap = false,
            maxLines = 1,
        )
    }
}

@Composable
private fun GrepResultBlock(
    items: List<InlineGrepItem>,
    query: String,
    wrapLines: Boolean,
) {
    val colors = MiuixTheme.colorScheme
    val palette = rememberDiffPalette()
    val highlightBg = colors.primary.copy(alpha = if (colors.surface.luminance() < 0.5f) 0.22f else 0.14f)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
    ) {
        items.forEachIndexed { index, item ->
            when (item) {
                is InlineGrepItem.FileHeader -> {
                    val fileName = item.path.substringAfterLast('/').ifBlank { item.path }
                    val dirHint = shortParentDir(item.path)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                start = 12.dp,
                                end = 12.dp,
                                top = if (index == 0) 4.dp else 8.dp,
                                bottom = 3.dp,
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            painter = rememberSymbolPainter(MiuixIcons.Symbol.Document),
                            contentDescription = null,
                            modifier = Modifier.size(12.dp),
                            tint = colors.onSurfaceVariantActions,
                        )
                        Text(
                            text = fileName,
                            style = MiuixTheme.textStyles.footnote2.copy(
                                fontWeight = FontWeight.Medium,
                                fontSize = 11.5.sp,
                            ),
                            color = colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (dirHint.isNotBlank()) {
                            Text(
                                text = dirHint,
                                style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.5.sp),
                                color = colors.onSurfaceVariantSummary.copy(alpha = 0.7f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        } else {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                        Text(
                            text = pluralStringResource(
                                R.plurals.file_activity_badge_matches,
                                item.matchCount,
                                item.matchCount,
                            ),
                            style = MiuixTheme.textStyles.footnote2.copy(
                                fontSize = 10.5.sp,
                                fontFeatureSettings = "tnum",
                            ),
                            color = colors.onSurfaceVariantSummary.copy(alpha = 0.72f),
                            maxLines = 1,
                        )
                    }
                }
                is InlineGrepItem.Match -> {
                    val annotated = remember(item.text, query, colors.primary, highlightBg) {
                        highlightQueryText(
                            text = item.text.trim().replace("\t", "  "),
                            query = query,
                            highlightColor = colors.primary,
                            highlightBg = highlightBg,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 12.dp, top = 2.dp, bottom = 2.dp),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = ":${item.line}",
                            style = MiuixTheme.textStyles.footnote2.copy(
                                fontFamily = EtaMonospace,
                                fontSize = 10.5.sp,
                                lineHeight = 16.sp,
                                fontFeatureSettings = "tnum",
                            ),
                            color = colors.primary.copy(alpha = 0.82f),
                            maxLines = 1,
                        )
                        Text(
                            text = annotated,
                            style = MiuixTheme.textStyles.footnote2.copy(
                                fontFamily = EtaMonospace,
                                fontSize = 11.5.sp,
                                lineHeight = 16.sp,
                            ),
                            color = colors.onSurface,
                            maxLines = if (wrapLines) Int.MAX_VALUE else 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                is InlineGrepItem.Fold -> FoldDividerRow(
                    label = pluralStringResource(
                        R.plurals.file_activity_fold_matches,
                        item.hiddenMatches,
                        item.hiddenMatches,
                    ),
                    palette = palette,
                )
            }
        }
    }
}

@Composable
private fun FileEntriesBlock(items: List<InlineEntryItem>) {
    val colors = MiuixTheme.colorScheme
    val palette = rememberDiffPalette()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
    ) {
        items.forEach { item ->
            when (item) {
                is InlineEntryItem.Entry -> {
                    val entry = item.item
                    val isDir = entry.kind == "directory"
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            painter = rememberSymbolPainter(
                                if (isDir) MiuixIcons.Symbol.Folder else MiuixIcons.Symbol.File,
                            ),
                            contentDescription = null,
                            modifier = Modifier.size(13.dp),
                            tint = if (isDir) colors.primary.copy(alpha = 0.85f) else colors.onSurfaceVariantActions,
                        )
                        Text(
                            text = if (isDir && !entry.name.endsWith('/')) "${entry.name}/" else entry.name,
                            style = MiuixTheme.textStyles.footnote2.copy(
                                fontFamily = EtaMonospace,
                                fontSize = 11.5.sp,
                                lineHeight = 16.sp,
                            ),
                            color = colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        entry.sizeBytes?.let { bytes ->
                            Text(
                                text = FileActivityPayload.formatByteSize(bytes),
                                style = MiuixTheme.textStyles.footnote2.copy(
                                    fontFamily = EtaMonospace,
                                    fontSize = 10.5.sp,
                                    fontFeatureSettings = "tnum",
                                ),
                                color = colors.onSurfaceVariantSummary.copy(alpha = 0.72f),
                                maxLines = 1,
                            )
                        }
                    }
                }
                is InlineEntryItem.Fold -> FoldDividerRow(
                    label = pluralStringResource(
                        R.plurals.file_activity_fold_items,
                        item.hiddenItems,
                        item.hiddenItems,
                    ),
                    palette = palette,
                )
            }
        }
    }
}

@Composable
private fun StatMetadataBlock(payload: FileActivityPayload) {
    val colors = MiuixTheme.colorScheme
    val rows = buildList {
        if (payload.path.isNotBlank()) {
            add(stringResource(R.string.file_activity_meta_path) to payload.path)
        }
        val kindLabel = localizedFileKind(payload.fileKind)
        if (kindLabel.isNotBlank()) {
            add(stringResource(R.string.file_activity_meta_kind) to kindLabel)
        }
        payload.bytes?.let { bytes ->
            add(stringResource(R.string.file_activity_meta_size) to FileActivityPayload.formatByteSize(bytes))
        }
        if (payload.environment.isNotBlank()) {
            val envText = if (payload.environment.equals("linux", ignoreCase = true)) "Linux" else "Android"
            add(stringResource(R.string.file_activity_meta_env) to envText)
        }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        rows.forEach { (label, value) ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = label,
                    style = MiuixTheme.textStyles.footnote2,
                    color = colors.onSurfaceVariantSummary.copy(alpha = 0.78f),
                    modifier = Modifier.widthIn(min = 36.dp),
                    maxLines = 1,
                )
                Text(
                    text = value,
                    style = MiuixTheme.textStyles.footnote2.copy(
                        fontFamily = if (value.contains('/')) EtaMonospace else MiuixTheme.textStyles.footnote2.fontFamily,
                    ),
                    color = colors.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

private fun highlightQueryText(
    text: String,
    query: String,
    highlightColor: Color,
    highlightBg: Color,
): AnnotatedString {
    if (query.isBlank() || text.isBlank()) return AnnotatedString(text)
    return buildAnnotatedString {
        append(text)
        var startIndex = 0
        var matches = 0
        while (startIndex < text.length && matches < MAX_GREP_HIGHLIGHTS_PER_LINE) {
            val found = text.indexOf(query, startIndex = startIndex, ignoreCase = true)
            if (found < 0) break
            addStyle(
                style = SpanStyle(
                    color = highlightColor,
                    background = highlightBg,
                    fontWeight = FontWeight.SemiBold,
                ),
                start = found,
                end = found + query.length,
            )
            startIndex = found + query.length.coerceAtLeast(1)
            matches += 1
        }
    }
}

private const val LONG_LINE_FOOTER_THRESHOLD = 46
private const val MAX_GREP_HIGHLIGHTS_PER_LINE = 16
