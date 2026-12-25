package io.github.mangi.eta.ui.screens.memory

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import io.github.mangi.eta.data.mind.MindSettings
import io.github.mangi.eta.data.mind.MindVolume
import io.github.mangi.eta.ui.app.LocalAppearanceSettings
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.EtaMonospace
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.glassOverlayFieldBackgroundColor
import io.github.mangi.eta.ui.components.rememberDraftTextFieldState
import io.github.mangi.eta.ui.markdown.MarkdownTone
import io.github.mangi.eta.ui.markdown.StaticMarkdown
import io.github.mangi.eta.ui.model.MindBriefReaderUi
import io.github.mangi.eta.ui.model.MindBriefSummaryUi
import io.github.mangi.eta.ui.model.MindHistoryEntryUi
import io.github.mangi.eta.ui.model.MindStructuredItemUi
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassTextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Copy
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.icon.symbol.Download
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.icon.symbol.RotateLeft
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun MindItemEditorDialog(
    show: Boolean,
    sessionKey: Int = 0,
    title: String,
    initialText: String,
    backdrop: Backdrop?,
    onRequestForget: (() -> Unit)? = null,
    onDismiss: () -> Unit,
    onDismissFinished: (() -> Unit)? = null,
    onConfirm: (String) -> Unit,
) {
    var draft by remember(sessionKey) { mutableStateOf(initialText) }
    val draftFieldState = rememberDraftTextFieldState(draft) { draft = it }

    GlassDialog(
        show = show,
        backdrop = backdrop,
        title = title,
        onDismissRequest = onDismiss,
        onDismissFinished = onDismissFinished,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            GlassTextField(
                state = draftFieldState,
                label = stringResource(R.string.mind_item_input_hint),
                useLabelAsPlaceholder = true,
                lineLimits = TextFieldLineLimits.MultiLine(
                    minHeightInLines = 2,
                    maxHeightInLines = 6,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            if (onRequestForget != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(role = Role.Button, onClick = onRequestForget)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            painter = rememberSymbolPainter(MiuixIcons.Symbol.Delete),
                            contentDescription = null,
                            modifier = Modifier.size(13.dp),
                            tint = MiuixTheme.colorScheme.error,
                        )
                        Text(
                            text = stringResource(R.string.mind_item_forget_action),
                            style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.Medium),
                            color = MiuixTheme.colorScheme.error,
                        )
                    }
                }
            }
            DialogActions(
                confirmText = stringResource(R.string.memory_save),
                confirmEnabled = draft.trim().isNotEmpty(),
                onCancel = onDismiss,
                onConfirm = { onConfirm(draft.trim()) },
            )
        }
    }
}

@Composable
internal fun MindForgetItemDialog(
    item: MindStructuredItemUi?,
    backdrop: Backdrop?,
    onDismiss: () -> Unit,
    onConfirm: (MindStructuredItemUi) -> Unit,
) {
    var retainedItem by remember { mutableStateOf(item) }
    if (item != null) retainedItem = item
    val target = item ?: retainedItem

    GlassDialog(
        show = item != null,
        backdrop = backdrop,
        title = stringResource(R.string.mind_item_forget_title),
        summary = stringResource(R.string.mind_item_forget_summary),
        onDismissRequest = onDismiss,
        onDismissFinished = { if (item == null) retainedItem = null },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (target != null && target.text.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .squircleSurface(
                            color = glassOverlayFieldBackgroundColor(),
                            cornerRadius = 14.dp,
                        )
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                ) {
                    Text(
                        text = target.text,
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurface,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            DialogActions(
                confirmText = stringResource(R.string.mind_item_forget_action),
                destructive = true,
                confirmEnabled = target != null,
                onCancel = onDismiss,
                onConfirm = { if (target != null) onConfirm(target) },
            )
        }
    }
}

@Composable
internal fun MindConflictDialog(
    show: Boolean,
    volumeLabel: String,
    backdrop: Backdrop?,
    onKeepDraft: () -> Unit,
    onReloadLatest: () -> Unit,
) {
    GlassDialog(
        show = show,
        backdrop = backdrop,
        title = stringResource(R.string.mind_conflict_title),
        summary = stringResource(R.string.mind_conflict_summary, volumeLabel),
        onDismissRequest = onKeepDraft,
    ) {
        DialogActions(
            cancelText = stringResource(R.string.mind_conflict_keep_draft),
            confirmText = stringResource(R.string.mind_conflict_reload),
            onCancel = onKeepDraft,
            onConfirm = onReloadLatest,
        )
    }
}

@Composable
internal fun MindBriefDetailSheet(
    briefSummary: MindBriefSummaryUi?,
    readBrief: suspend (String) -> MindBriefReaderUi?,
    onExportBrief: (String) -> Unit,
    onDeleteBrief: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val show = briefSummary != null
    var retainedSummary by remember { mutableStateOf(briefSummary) }
    if (briefSummary != null) retainedSummary = briefSummary
    val activeSummary = briefSummary ?: retainedSummary
    var loadedBrief by remember(activeSummary?.slug, show) { mutableStateOf<MindBriefReaderUi?>(null) }
    var isLoading by remember(activeSummary?.slug, show) { mutableStateOf(show) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(show, activeSummary?.slug) {
        val slug = activeSummary?.slug
        if (!show || slug.isNullOrBlank()) {
            isLoading = false
            return@LaunchedEffect
        }
        isLoading = true
        loadedBrief = readBrief(slug)
        isLoading = false
    }

    val colors = MiuixTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    @Suppress("DEPRECATION")
    val clipboardManager = LocalClipboardManager.current
    val copyText = loadedBrief?.content?.trim().orEmpty()
    var copied by remember(copyText) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_400L)
            copied = false
        }
    }

    GlassBottomSheet(
        show = show,
        backdrop = currentGlassOverlayBackdrop(),
        progressiveBlur = LocalAppearanceSettings.current.progressiveBlurEnabled,
        title = loadedBrief?.title?.takeIf { it.isNotBlank() }
            ?: activeSummary?.title
            ?: stringResource(R.string.mind_brief_sheet_title),
        headerBottomContent = {
            val slug = activeSummary?.slug
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!slug.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .squircleSurface(color = colors.surfaceContainer, cornerRadius = 6.dp)
                            .padding(horizontal = 7.dp, vertical = 3.dp),
                    ) {
                        Text(
                            text = "$slug.md",
                            style = MiuixTheme.textStyles.footnote2.copy(fontFamily = EtaMonospace),
                            color = colors.onSurfaceVariantSummary,
                            maxLines = 1,
                        )
                    }
                }
                Spacer(modifier = Modifier.weight(1f))
                if (!slug.isNullOrBlank() && loadedBrief != null) {
                    HeaderActionPill(
                        icon = MiuixIcons.Symbol.Download,
                        label = stringResource(R.string.mind_brief_export_workspace),
                        isDark = isDark,
                        highlighted = false,
                        onClick = { onExportBrief(slug) },
                    )
                }
                if (copyText.isNotEmpty()) {
                    HeaderActionPill(
                        icon = if (copied) MiuixIcons.Symbol.Ok else MiuixIcons.Symbol.Copy,
                        label = stringResource(if (copied) R.string.copy_copied else R.string.ui_copy_4edd1d),
                        isDark = isDark,
                        highlighted = copied,
                        onClick = {
                            @Suppress("DEPRECATION")
                            clipboardManager.setText(AnnotatedString(copyText))
                            copied = true
                        },
                    )
                }
                if (!slug.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .squircleSurface(
                                color = colors.onSurface.copy(alpha = if (isDark) 0.09f else 0.059f),
                                cornerRadius = 16.dp,
                            )
                            .clickable { showDeleteConfirm = true }
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = rememberSymbolPainter(MiuixIcons.Symbol.Delete),
                            contentDescription = stringResource(R.string.action_delete),
                            modifier = Modifier.size(14.dp),
                            tint = colors.error,
                        )
                    }
                }
            }
        },
        onDismissRequest = onDismiss,
    ) { innerPadding ->
        val density = LocalDensity.current
        val maxSheetHeight = with(density) { LocalWindowInfo.current.containerSize.height.toDp() } * 0.78f

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxSheetHeight)
                .verticalScroll(rememberScrollState())
                .padding(innerPadding)
                .navigationBarsPadding()
                .padding(bottom = 24.dp),
        ) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                ) {
                    when {
                        isLoading -> Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            InfiniteProgressIndicator(size = 16.dp)
                            Text(
                                text = stringResource(R.string.mind_brief_loading),
                                style = MiuixTheme.textStyles.body2,
                                color = colors.onSurfaceVariantSummary,
                            )
                        }
                        loadedBrief != null -> SelectionContainer {
                            StaticMarkdown(
                                content = loadedBrief!!.content,
                                tone = MarkdownTone.Answer,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        else -> Text(
                            text = stringResource(R.string.mind_brief_not_found),
                            style = MiuixTheme.textStyles.body2,
                            color = colors.onSurfaceVariantSummary,
                        )
                    }
                }
            }
        }
    }

    GlassDialog(
        show = showDeleteConfirm && activeSummary != null,
        backdrop = currentGlassOverlayBackdrop(),
        title = stringResource(R.string.mind_brief_delete_title),
        summary = activeSummary?.let {
            stringResource(R.string.mind_brief_delete_summary, it.title)
        },
        onDismissRequest = { showDeleteConfirm = false },
    ) {
        DialogActions(
            confirmText = stringResource(R.string.action_delete),
            destructive = true,
            onCancel = { showDeleteConfirm = false },
            onConfirm = {
                val slug = activeSummary?.slug
                showDeleteConfirm = false
                onDismiss()
                if (!slug.isNullOrBlank()) onDeleteBrief(slug)
            },
        )
    }
}

@Composable
private fun HeaderActionPill(
    icon: top.yukonga.miuix.kmp.symbol.VariableSymbol,
    label: String,
    isDark: Boolean,
    highlighted: Boolean,
    onClick: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    Row(
        modifier = Modifier
            .squircleSurface(
                color = colors.onSurface.copy(alpha = if (isDark) 0.09f else 0.059f),
                cornerRadius = 16.dp,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(
            painter = rememberSymbolPainter(icon),
            contentDescription = null,
            modifier = Modifier.size(13.dp),
            tint = if (highlighted) colors.primary else colors.onSurfaceSecondary,
        )
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote1,
            color = if (highlighted) colors.primary else colors.onSurfaceSecondary,
            maxLines = 1,
        )
    }
}

@Composable
internal fun MindHistorySheet(
    show: Boolean,
    volume: MindVolume,
    volumeLabel: String,
    entries: List<MindHistoryEntryUi>,
    readHistoryContent: suspend (MindVolume, String) -> String?,
    onRollback: (MindVolume, String) -> Unit,
    onDismiss: () -> Unit,
) {
    var selectedSnapshotId by remember(show, volume) { mutableStateOf<String?>(null) }
    var previewContent by remember(show, volume) { mutableStateOf<String?>(null) }
    var loadingPreview by remember(show, volume) { mutableStateOf(false) }

    LaunchedEffect(show, volume, selectedSnapshotId) {
        val snapId = selectedSnapshotId
        if (!show || snapId == null) {
            previewContent = null
            loadingPreview = false
            return@LaunchedEffect
        }
        loadingPreview = true
        previewContent = readHistoryContent(volume, snapId)
        loadingPreview = false
    }

    GlassBottomSheet(
        show = show,
        backdrop = currentGlassOverlayBackdrop(),
        progressiveBlur = LocalAppearanceSettings.current.progressiveBlurEnabled,
        title = stringResource(R.string.mind_history_sheet_title, volumeLabel),
        onDismissRequest = onDismiss,
    ) { innerPadding ->
        val density = LocalDensity.current
        val maxSheetHeight = with(density) { LocalWindowInfo.current.containerSize.height.toDp() } * 0.78f
        val colors = MiuixTheme.colorScheme
        val isDark = colors.surface.luminance() < 0.5f

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxSheetHeight)
                .verticalScroll(rememberScrollState())
                .padding(innerPadding)
                .navigationBarsPadding()
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (entries.isEmpty()) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 22.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(R.string.mind_history_empty),
                            style = MiuixTheme.textStyles.body2,
                            color = colors.onSurfaceVariantSummary,
                        )
                    }
                }
            } else {
                Card(modifier = Modifier.fillMaxWidth()) {
                    entries.forEach { entry ->
                        val isExpanded = selectedSnapshotId == entry.snapshotId
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (isExpanded) {
                                        selectedSnapshotId = null
                                        previewContent = null
                                        loadingPreview = false
                                    } else {
                                        previewContent = null
                                        loadingPreview = true
                                        selectedSnapshotId = entry.snapshotId
                                    }
                                }
                                .padding(horizontal = 16.dp, vertical = 13.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = formatHistoryTimestamp(entry.createdAtMs),
                                        style = MiuixTheme.textStyles.body2.copy(
                                            fontWeight = FontWeight.Medium,
                                            fontFeatureSettings = "tnum",
                                        ),
                                        color = colors.onSurface,
                                    )
                                    val meta = "${historyReasonLabel(entry.reason)} · " + stringResource(
                                        R.string.mind_history_meta_lines,
                                        entry.lineCount,
                                        formatStudioBytes(entry.byteSize),
                                    )
                                    Text(
                                        text = meta,
                                        style = MiuixTheme.textStyles.footnote2,
                                        color = colors.onSurfaceVariantSummary,
                                    )
                                }
                                Row(
                                    modifier = Modifier
                                        .squircleSurface(
                                            color = colors.primary.copy(alpha = if (isDark) 0.18f else 0.10f),
                                            cornerRadius = 12.dp,
                                        )
                                        .clickable {
                                            onRollback(volume, entry.snapshotId)
                                            onDismiss()
                                        }
                                        .padding(horizontal = 11.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        painter = rememberSymbolPainter(MiuixIcons.Symbol.RotateLeft),
                                        contentDescription = null,
                                        modifier = Modifier.size(13.dp),
                                        tint = colors.primary,
                                    )
                                    Text(
                                        text = stringResource(R.string.mind_history_rollback_action),
                                        style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.Medium),
                                        color = colors.primary,
                                    )
                                }
                            }
                            AnimatedVisibility(visible = isExpanded) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 10.dp)
                                        .squircleSurface(
                                            color = glassOverlayFieldBackgroundColor(),
                                            cornerRadius = 12.dp,
                                        )
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                ) {
                                    when {
                                        loadingPreview -> InfiniteProgressIndicator(size = 16.dp)
                                        !previewContent.isNullOrBlank() -> Text(
                                            text = previewContent!!,
                                            style = MiuixTheme.textStyles.footnote1.copy(
                                                fontFamily = EtaMonospace,
                                                lineHeight = 18.sp,
                                            ),
                                            color = colors.onSurface.copy(alpha = 0.88f),
                                            maxLines = 18,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        else -> Text(
                                            text = stringResource(R.string.mind_section_empty_hint),
                                            style = MiuixTheme.textStyles.footnote1,
                                            color = colors.onSurfaceVariantSummary,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Text(
                text = stringResource(R.string.mind_history_sheet_subtitle),
                style = MiuixTheme.textStyles.footnote2,
                color = colors.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 12.dp),
            )
        }
    }
}

@Composable
internal fun MindScopeSettingsSheet(
    show: Boolean,
    memoryEnabled: Boolean,
    mindSettings: MindSettings,
    onSetMemoryEnabled: (Boolean) -> Unit,
    onSetMindEnabled: (Boolean) -> Unit,
    onSetMultiSourceEnabled: (Boolean) -> Unit,
    onSetProactiveNotificationsEnabled: (Boolean) -> Unit,
    onUpdateExcludedPackages: (Set<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val initialPackagesText = remember(show, mindSettings.excludedPackages) {
        mindSettings.excludedPackages.sorted().joinToString("\n")
    }
    var excludedDraft by remember(show, initialPackagesText) { mutableStateOf(initialPackagesText) }
    val excludedFieldState = rememberDraftTextFieldState(excludedDraft) { excludedDraft = it }

    GlassBottomSheet(
        show = show,
        backdrop = currentGlassOverlayBackdrop(),
        progressiveBlur = LocalAppearanceSettings.current.progressiveBlurEnabled,
        title = stringResource(R.string.mind_scope_sheet_title),
        onDismissRequest = onDismiss,
    ) { innerPadding ->
        val density = LocalDensity.current
        val maxSheetHeight = with(density) { LocalWindowInfo.current.containerSize.height.toDp() } * 0.78f

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxSheetHeight)
                .verticalScroll(rememberScrollState())
                .padding(innerPadding)
                .navigationBarsPadding()
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Card(modifier = Modifier.fillMaxWidth()) {
                SwitchPreference(
                    title = stringResource(R.string.mind_scope_master_title),
                    summary = stringResource(R.string.mind_scope_master_summary),
                    checked = mindSettings.enabled,
                    onCheckedChange = onSetMindEnabled,
                )
                SwitchPreference(
                    title = stringResource(R.string.mind_scope_memory_title),
                    summary = stringResource(R.string.mind_scope_memory_summary),
                    checked = memoryEnabled,
                    onCheckedChange = onSetMemoryEnabled,
                )
                SwitchPreference(
                    title = stringResource(R.string.mind_scope_multisource_title),
                    summary = stringResource(R.string.mind_scope_multisource_summary),
                    checked = mindSettings.multiSourceDigestEnabled,
                    enabled = mindSettings.enabled,
                    onCheckedChange = onSetMultiSourceEnabled,
                )
                SwitchPreference(
                    title = stringResource(R.string.mind_scope_notifications_title),
                    summary = stringResource(R.string.mind_scope_notifications_summary),
                    checked = mindSettings.proactiveNotificationsEnabled,
                    enabled = mindSettings.enabled,
                    onCheckedChange = onSetProactiveNotificationsEnabled,
                )
            }

            SmallTitle(
                text = stringResource(R.string.mind_scope_excluded_title),
                insideMargin = PaddingValues(start = 16.dp, top = 6.dp, end = 16.dp, bottom = 2.dp),
            )
            GlassTextField(
                state = excludedFieldState,
                label = stringResource(R.string.mind_scope_excluded_placeholder),
                useLabelAsPlaceholder = true,
                textStyle = MiuixTheme.textStyles.body2.copy(
                    fontFamily = EtaMonospace,
                    lineHeight = 20.sp,
                ),
                lineLimits = TextFieldLineLimits.MultiLine(
                    minHeightInLines = 3,
                    maxHeightInLines = 7,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = stringResource(R.string.mind_scope_excluded_summary),
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 12.dp),
            )
            AnimatedVisibility(visible = excludedDraft != initialPackagesText) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(
                        text = stringResource(R.string.mind_scope_excluded_save),
                        onClick = {
                            val parsed = excludedDraft
                                .split('\n', ',', '，', ';', ' ')
                                .map { it.trim() }
                                .filter { it.isNotEmpty() }
                                .toSet()
                            excludedDraft = parsed.sorted().joinToString("\n")
                            onUpdateExcludedPackages(parsed)
                        },
                        minHeight = 36.dp,
                        insideMargin = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                    )
                }
            }
        }
    }
}

@Composable
private fun historyReasonLabel(reason: String): String = when {
    reason.contains("manual", ignoreCase = true) -> stringResource(R.string.mind_history_reason_manual)
    reason.contains("pulse", ignoreCase = true) ||
        reason.contains("consolidat", ignoreCase = true) -> stringResource(R.string.mind_history_reason_pulse)
    reason.contains("rollback", ignoreCase = true) -> stringResource(R.string.mind_history_reason_rollback)
    reason.contains("forget", ignoreCase = true) ||
        reason.contains("delete", ignoreCase = true) -> stringResource(R.string.mind_history_reason_forget)
    else -> stringResource(R.string.mind_history_reason_update)
}

private fun formatHistoryTimestamp(epochMs: Long): String {
    if (epochMs <= 0L) return "—"
    return runCatching {
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(epochMs))
    }.getOrDefault("—")
}

internal fun formatStudioBytes(bytes: Int): String = when {
    bytes < 1_024 -> "$bytes B"
    bytes < 1_024 * 1_024 -> "%.1f KiB".format(bytes / 1_024.0)
    bytes % (1_024 * 1_024) == 0 -> "${bytes / (1_024 * 1_024)} MiB"
    else -> "%.2f MiB".format(bytes / (1_024.0 * 1_024.0))
}
