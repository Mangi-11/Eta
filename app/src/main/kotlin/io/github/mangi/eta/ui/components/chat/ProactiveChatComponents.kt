package io.github.mangi.eta.ui.components.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import io.github.mangi.eta.data.mind.PendingActionProposal
import io.github.mangi.eta.ui.app.LocalAppearanceSettings
import io.github.mangi.eta.ui.components.StatusError
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.markdown.MarkdownTone
import io.github.mangi.eta.ui.markdown.StaticMarkdown
import io.github.mangi.eta.ui.model.MindBriefReaderUi
import io.github.mangi.eta.ui.model.MindBriefSummaryUi
import io.github.mangi.eta.ui.model.ProactiveConversationLeadUi
import io.github.mangi.eta.ui.model.ProactiveDispatchUi
import io.github.mangi.eta.ui.model.ProactiveHomeCallbacks
import io.github.mangi.eta.ui.model.ProactivePendingActionUi
import io.github.mangi.eta.ui.model.QuietDeskFocusOverviewUi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.glass.glassPress
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Ai
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Copy
import top.yukonga.miuix.kmp.icon.symbol.Document
import top.yukonga.miuix.kmp.icon.symbol.Download
import top.yukonga.miuix.kmp.icon.symbol.Info
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * Agent 先开口会话顶部的轻量溯源胶囊：
 * 保持与 [ContextCompactionMarker] 同频的克制单行密度，点开查看触发缘由与关联研究简报。
 */
@Composable
internal fun ProactiveOriginMarker(
    lead: ProactiveConversationLeadUi,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MiuixTheme.colorScheme
    val pillShape = RoundedCornerShape(percent = 50)
    val label = lead.originSummary.trim().ifEmpty {
        stringResource(R.string.mind_proactive_origin_fallback)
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
                .background(colors.surfaceContainer)
                .border(0.5.dp, colors.outline.copy(alpha = 0.45f), pillShape)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = rememberSymbolPainter(MiuixIcons.Symbol.Ai),
                contentDescription = null,
                modifier = Modifier.size(13.dp),
                tint = colors.primary.copy(alpha = 0.88f),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                style = MiuixTheme.textStyles.footnote1,
                color = colors.onSurfaceVariantSummary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(modifier = Modifier.width(4.dp))
            Icon(
                painter = rememberSymbolPainter(MiuixIcons.Symbol.ChevronForward),
                contentDescription = null,
                modifier = Modifier.size(13.dp),
                tint = colors.onSurfaceVariantActions,
            )
        }
    }
}

/**
 * Agent 先开口会话首条回复下方的内联操作区：
 * 按需承载待拍板动作卡片、研究简报入口与「不用盯这事了」负反馈，不弹任何有用/无用调查问卷。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProactiveLeadActionBlock(
    lead: ProactiveConversationLeadUi,
    callbacks: ProactiveHomeCallbacks,
    onOpenBrief: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val briefSlug = lead.briefSlug?.takeIf { it.isNotBlank() }
    val dispatchId = lead.dispatchId?.takeIf { it.isNotBlank() }
    val pendingAction = lead.pendingAction
    if (briefSlug == null && dispatchId == null && pendingAction == null) return

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (pendingAction != null) {
            PendingActionProposalStrip(
                proposal = pendingAction,
                onApprove = {
                    if (dispatchId != null) callbacks.onApprovePendingAction(dispatchId)
                },
                onReject = {
                    if (dispatchId != null) callbacks.onRejectPendingAction(dispatchId)
                },
            )
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (briefSlug != null) {
                ProactiveActionChip(
                    icon = MiuixIcons.Symbol.Document,
                    label = stringResource(R.string.mind_proactive_action_view_brief),
                    emphasized = false,
                    onClick = { onOpenBrief(briefSlug) },
                )
            }
            if (dispatchId != null) {
                if (!lead.isDismissed) {
                    ProactiveActionChip(
                        icon = MiuixIcons.Symbol.Close1,
                        label = stringResource(R.string.mind_proactive_action_stop_tracking),
                        emphasized = false,
                        muted = true,
                        onClick = { callbacks.onMuteDispatchTopic(dispatchId) },
                    )
                } else {
                    Box(
                        modifier = Modifier.padding(vertical = 6.dp, horizontal = 2.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(
                            text = stringResource(R.string.mind_proactive_action_stopped_feedback),
                            style = MiuixTheme.textStyles.footnote2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.75f),
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PendingActionProposalStrip(
    proposal: ProactivePendingActionUi,
    onApprove: () -> Unit,
    onReject: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val isFailed = proposal.status == PendingActionProposal.STATUS_FAILED
    val containerColor = when {
        proposal.isPending -> colors.primary.copy(alpha = if (isDark) 0.11f else 0.06f)
        isFailed -> StatusError.copy(alpha = 0.07f)
        else -> colors.surfaceContainer
    }
    val borderColor = when {
        proposal.isPending -> colors.primary.copy(alpha = if (isDark) 0.28f else 0.18f)
        isFailed -> StatusError.copy(alpha = 0.24f)
        else -> colors.outline.copy(alpha = 0.42f)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .squircleSurface(color = containerColor, cornerRadius = 14.dp)
            .squircleBorder(width = 0.5.dp, color = borderColor, cornerRadius = 14.dp)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = proposal.title,
            style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.Medium),
            color = colors.onSurface,
        )
        if (proposal.summary.isNotBlank()) {
            Text(
                text = proposal.summary,
                style = MiuixTheme.textStyles.footnote1.copy(lineHeight = 18.sp),
                color = colors.onSurfaceVariantSummary,
            )
        }
        if (proposal.isPending) {
            Spacer(modifier = Modifier.height(2.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val interactionSource = remember { MutableInteractionSource() }
                Row(
                    modifier = Modifier
                        .glassPress(interactionSource, enabled = !proposal.isBusy)
                        .squircleSurface(
                            color = colors.primary.copy(alpha = if (isDark) 0.22f else 0.13f),
                            cornerRadius = 11.dp,
                        )
                        .squircleBorder(
                            width = 0.5.dp,
                            color = colors.primary.copy(alpha = 0.34f),
                            cornerRadius = 11.dp,
                        )
                        .clickable(
                            interactionSource = interactionSource,
                            indication = null,
                            enabled = !proposal.isBusy,
                            role = Role.Button,
                            onClick = onApprove,
                        )
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (proposal.isBusy) {
                        InfiniteProgressIndicator(size = 12.dp)
                    } else {
                        Icon(
                            painter = rememberSymbolPainter(MiuixIcons.Symbol.Ok),
                            contentDescription = null,
                            modifier = Modifier.size(13.dp),
                            tint = colors.primary,
                        )
                    }
                    Text(
                        text = if (proposal.isBusy) {
                            stringResource(R.string.mind_proactive_pending_running)
                        } else {
                            stringResource(R.string.mind_proactive_action_approve_format, proposal.title)
                        },
                        style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.Medium),
                        color = colors.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (!proposal.isBusy) {
                    ProactiveActionChip(
                        icon = MiuixIcons.Symbol.Close1,
                        label = stringResource(R.string.mind_proactive_action_reject),
                        emphasized = false,
                        muted = true,
                        onClick = onReject,
                    )
                }
            }
        } else {
            val statusText = proposal.resultMessage?.takeIf { it.isNotBlank() } ?: when (proposal.status) {
                PendingActionProposal.STATUS_APPROVED,
                PendingActionProposal.STATUS_EXECUTED,
                -> stringResource(R.string.mind_proactive_pending_executed)
                PendingActionProposal.STATUS_REJECTED -> stringResource(R.string.mind_proactive_pending_rejected)
                PendingActionProposal.STATUS_EXPIRED -> stringResource(R.string.mind_proactive_pending_expired)
                PendingActionProposal.STATUS_FAILED -> stringResource(R.string.mind_proactive_pending_failed)
                else -> proposal.status
            }
            val statusTint = when {
                isFailed -> StatusError
                proposal.status == PendingActionProposal.STATUS_EXECUTED ||
                    proposal.status == PendingActionProposal.STATUS_APPROVED -> colors.primary
                else -> colors.onSurfaceVariantSummary
            }
            val statusIcon = when (proposal.status) {
                PendingActionProposal.STATUS_APPROVED,
                PendingActionProposal.STATUS_EXECUTED,
                -> MiuixIcons.Symbol.Ok
                PendingActionProposal.STATUS_REJECTED -> MiuixIcons.Symbol.Close1
                else -> MiuixIcons.Symbol.Info
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier.padding(top = 2.dp),
            ) {
                Icon(
                    painter = rememberSymbolPainter(statusIcon),
                    contentDescription = null,
                    modifier = Modifier.size(13.dp),
                    tint = statusTint,
                )
                Text(
                    text = statusText,
                    style = MiuixTheme.textStyles.footnote1,
                    color = statusTint,
                )
            }
        }
    }
}

@Composable
private fun ProactiveActionChip(
    icon: VariableSymbol,
    label: String,
    emphasized: Boolean,
    muted: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val ink = colors.onSurface.copy(alpha = 1f)
    val fill = when {
        emphasized -> colors.primary.copy(alpha = if (isDark) 0.18f else 0.11f)
        else -> ink.copy(alpha = if (isDark) 0.06f else 0.035f)
    }
    val border = when {
        emphasized -> colors.primary.copy(alpha = 0.30f)
        else -> ink.copy(alpha = if (isDark) 0.11f else 0.07f)
    }
    val contentColor = when {
        emphasized -> colors.primary
        muted -> colors.onSurfaceVariantSummary
        else -> colors.onSurface.copy(alpha = 0.88f)
    }
    val interactionSource = remember { MutableInteractionSource() }

    Row(
        modifier = Modifier
            .glassPress(interactionSource)
            .squircleSurface(color = fill, cornerRadius = 11.dp)
            .squircleBorder(width = 0.5.dp, color = border, cornerRadius = 11.dp)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 11.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(
            painter = rememberSymbolPainter(icon),
            contentDescription = null,
            modifier = Modifier.size(13.dp),
            tint = contentColor,
        )
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote1.copy(
                fontWeight = if (emphasized) FontWeight.Medium else FontWeight.Normal,
            ),
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 首页空状态「桌角留笺 (Quiet Desk)」：
 * 最多展示 2 张轻量留笺，点击进入 Agent 先开口会话，右上角 `×` 静默忽略并记录主题负反馈。
 */
@Composable
internal fun QuietDeskNoteList(
    dispatches: List<ProactiveDispatchUi>,
    compact: Boolean,
    onOpenDispatch: (String) -> Unit,
    onDismissDispatch: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val visibleNotes = remember(dispatches) { dispatches.take(2) }
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 10.dp),
    ) {
        visibleNotes.forEach { item ->
            QuietDeskNoteCard(
                item = item,
                compact = compact,
                onOpen = { onOpenDispatch(item.id) },
                onDismiss = { onDismissDispatch(item.id) },
            )
        }
    }
}

@Composable
private fun QuietDeskNoteCard(
    item: ProactiveDispatchUi,
    compact: Boolean,
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val ink = colors.onSurface.copy(alpha = 1f)
    val fill = ink.copy(alpha = if (isDark) 0.055f else 0.028f)
    val border = ink.copy(alpha = if (isDark) 0.10f else 0.065f)
    val interactionSource = remember { MutableInteractionSource() }
    val dismissDesc = stringResource(R.string.mind_inbox_dismiss_desc)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .glassPress(interactionSource)
            .squircleSurface(color = fill, cornerRadius = 15.dp)
            .squircleBorder(width = 0.5.dp, color = border, cornerRadius = 15.dp)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onOpen,
            )
            .padding(
                start = 14.dp,
                end = 8.dp,
                top = if (compact) 10.dp else 12.dp,
                bottom = if (compact) 10.dp else 12.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(5.dp)
                .clip(CircleShape)
                .background(colors.primary),
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = item.title,
                style = MiuixTheme.textStyles.body2.copy(
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                ),
                color = colors.onSurface.copy(alpha = 0.92f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (item.preview.isNotBlank()) {
                Text(
                    text = item.preview,
                    style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.5.sp),
                    color = colors.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(modifier = Modifier.width(6.dp))
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .clickable(
                    role = Role.Button,
                    onClickLabel = dismissDesc,
                    onClick = onDismiss,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = rememberSymbolPainter(MiuixIcons.Symbol.Close1),
                contentDescription = dismissDesc,
                modifier = Modifier.size(13.dp),
                tint = colors.onSurfaceVariantActions,
            )
        }
    }
}

/** 无未读留笺但存在活跃关注课题时，在空态问候语下方展示的轻量静案状态胶囊。 */
@Composable
internal fun QuietDeskFocusSubtitle(
    activeCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (activeCount <= 0) return
    val colors = MiuixTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val ink = colors.onSurface.copy(alpha = 1f)
    val fill = ink.copy(alpha = if (isDark) 0.05f else 0.032f)
    val border = ink.copy(alpha = if (isDark) 0.095f else 0.065f)
    val interactionSource = remember { MutableInteractionSource() }

    Row(
        modifier = modifier
            .glassPress(interactionSource)
            .clip(CircleShape)
            .background(fill)
            .border(0.5.dp, border, CircleShape)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(start = 12.dp, end = 9.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(5.dp)
                .clip(CircleShape)
                .background(colors.primary.copy(alpha = 0.85f)),
        )
        Spacer(modifier = Modifier.width(7.dp))
        Text(
            text = stringResource(R.string.mind_quiet_desk_focus_line, activeCount),
            style = MiuixTheme.textStyles.footnote1.copy(fontSize = 13.sp),
            color = colors.onSurfaceVariantSummary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.width(3.dp))
        Icon(
            painter = rememberSymbolPainter(MiuixIcons.Symbol.ChevronForward),
            contentDescription = null,
            modifier = Modifier.size(11.dp),
            tint = colors.onSurfaceVariantActions.copy(alpha = 0.72f),
        )
    }
}

/** 溯源缘由与关联研究简报阅读抽屉。 */
@Composable
internal fun ProactiveOriginAndBriefSheet(
    show: Boolean,
    originSummary: String,
    briefSlug: String?,
    loadBrief: suspend (String) -> MindBriefReaderUi?,
    exportBrief: suspend (String) -> String?,
    onDismiss: () -> Unit,
) {
    var loadedBrief by remember(show, briefSlug) { mutableStateOf<MindBriefReaderUi?>(null) }
    var isLoadingBrief by remember(show, briefSlug) { mutableStateOf(!briefSlug.isNullOrBlank()) }
    var exportedSlug by remember(show, briefSlug) { mutableStateOf<String?>(null) }
    var exportFailed by remember(show, briefSlug) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(show, briefSlug) {
        if (!show || briefSlug.isNullOrBlank()) {
            isLoadingBrief = false
            return@LaunchedEffect
        }
        isLoadingBrief = true
        loadedBrief = loadBrief(briefSlug)
        isLoadingBrief = false
    }

    val copyText = loadedBrief?.content?.trim()?.takeIf { it.isNotEmpty() }
        ?: originSummary.trim()

    GlassBottomSheet(
        show = show,
        backdrop = currentGlassOverlayBackdrop(),
        progressiveBlur = LocalAppearanceSettings.current.progressiveBlurEnabled,
        title = loadedBrief?.title?.takeIf { it.isNotBlank() && originSummary.isBlank() }
            ?: stringResource(
                if (originSummary.isNotBlank()) {
                    R.string.mind_proactive_origin_sheet_title
                } else {
                    R.string.mind_brief_sheet_title
                },
            ),
        headerBottomContent = {
            BriefSheetHeaderActions(
                copyContent = copyText,
                canExport = loadedBrief != null,
                exportedSlug = exportedSlug,
                exportFailed = exportFailed,
                onExport = {
                    val slug = loadedBrief?.slug ?: return@BriefSheetHeaderActions
                    scope.launch {
                        val result = exportBrief(slug)
                        if (result != null) {
                            exportedSlug = result
                            exportFailed = false
                        } else {
                            exportFailed = true
                        }
                    }
                },
            )
        },
        onDismissRequest = onDismiss,
    ) { innerPadding ->
        val density = LocalDensity.current
        val maxSheetHeight = with(density) { LocalWindowInfo.current.containerSize.height.toDp() } * 0.78f
        val colors = MiuixTheme.colorScheme

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxSheetHeight)
                .verticalScroll(rememberScrollState())
                .padding(innerPadding)
                .navigationBarsPadding()
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (originSummary.isNotBlank()) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 13.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.mind_proactive_origin_section),
                            style = MiuixTheme.textStyles.footnote2.copy(fontWeight = FontWeight.Medium),
                            color = colors.onSurfaceVariantSummary,
                        )
                        Text(
                            text = originSummary,
                            style = MiuixTheme.textStyles.body2.copy(lineHeight = 20.sp),
                            color = colors.onSurface,
                        )
                    }
                }
            }

            if (!briefSlug.isNullOrBlank()) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                    ) {
                        when {
                            isLoadingBrief -> Row(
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
    }
}

@Composable
private fun BriefSheetHeaderActions(
    copyContent: String,
    canExport: Boolean,
    exportedSlug: String?,
    exportFailed: Boolean,
    onExport: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    @Suppress("DEPRECATION")
    val clipboardManager = LocalClipboardManager.current
    var copied by remember(copyContent) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_400L)
            copied = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Spacer(modifier = Modifier.weight(1f))
            if (canExport) {
                val exported = exportedSlug != null
                Row(
                    modifier = Modifier
                        .squircleSurface(
                            color = colors.onSurface.copy(alpha = if (isDark) 0.09f else 0.059f),
                            cornerRadius = 16.dp,
                        )
                        .clickable(enabled = !exported, onClick = onExport)
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        painter = rememberSymbolPainter(
                            if (exported) MiuixIcons.Symbol.Ok else MiuixIcons.Symbol.Download,
                        ),
                        contentDescription = null,
                        modifier = Modifier.size(13.dp),
                        tint = if (exported) colors.primary else colors.onSurfaceSecondary,
                    )
                    Text(
                        text = stringResource(R.string.mind_brief_export_workspace),
                        style = MiuixTheme.textStyles.footnote1,
                        color = if (exported) colors.primary else colors.onSurfaceSecondary,
                        maxLines = 1,
                    )
                }
            }
            if (copyContent.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .squircleSurface(
                            color = colors.onSurface.copy(alpha = if (isDark) 0.09f else 0.059f),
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
        if (exportedSlug != null) {
            Text(
                text = stringResource(R.string.mind_brief_exported_hint, exportedSlug),
                style = MiuixTheme.textStyles.footnote2,
                color = colors.primary,
            )
        } else if (exportFailed) {
            Text(
                text = stringResource(R.string.mind_brief_export_failed),
                style = MiuixTheme.textStyles.footnote2,
                color = StatusError,
            )
        }
    }
}

/** 首页空态点击「正在替你留心 N 项关注课题」弹出的活跃关注与简报概览抽屉。 */
@Composable
internal fun QuietDeskFocusOverviewSheet(
    show: Boolean,
    overview: QuietDeskFocusOverviewUi,
    onSelectBrief: (MindBriefSummaryUi) -> Unit,
    onDismiss: () -> Unit,
) {
    GlassBottomSheet(
        show = show,
        backdrop = currentGlassOverlayBackdrop(),
        progressiveBlur = LocalAppearanceSettings.current.progressiveBlurEnabled,
        title = stringResource(R.string.mind_quiet_desk_sheet_title),
        onDismissRequest = onDismiss,
    ) { innerPadding ->
        val density = LocalDensity.current
        val maxSheetHeight = with(density) { LocalWindowInfo.current.containerSize.height.toDp() } * 0.72f
        val colors = MiuixTheme.colorScheme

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
            if (overview.activeItems.isEmpty() && overview.recentBriefs.isEmpty()) {
                Text(
                    text = stringResource(R.string.mind_quiet_desk_sheet_empty),
                    style = MiuixTheme.textStyles.body2,
                    color = colors.onSurfaceVariantSummary,
                )
            } else {
                if (overview.activeItems.isNotEmpty()) {
                    SmallTitle(
                        text = stringResource(R.string.mind_quiet_desk_sheet_topics),
                        insideMargin = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                    )
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 13.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            overview.activeItems.forEach { topic ->
                                Row(
                                    verticalAlignment = Alignment.Top,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .padding(top = 8.dp)
                                            .size(4.5.dp)
                                            .clip(CircleShape)
                                            .background(colors.primary.copy(alpha = 0.65f)),
                                    )
                                    Text(
                                        text = topic,
                                        style = MiuixTheme.textStyles.body2.copy(lineHeight = 20.sp),
                                        color = colors.onSurface,
                                    )
                                }
                            }
                        }
                    }
                }

                if (overview.recentBriefs.isNotEmpty()) {
                    SmallTitle(
                        text = stringResource(R.string.mind_quiet_desk_sheet_briefs),
                        insideMargin = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                    )
                    Card(modifier = Modifier.fillMaxWidth()) {
                        overview.recentBriefs.forEach { brief ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelectBrief(brief) }
                                    .padding(horizontal = 16.dp, vertical = 13.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Icon(
                                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Document),
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                    tint = colors.primary,
                                )
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = brief.title,
                                        style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.Medium),
                                        color = colors.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (brief.summary.isNotBlank()) {
                                        Text(
                                            text = brief.summary,
                                            style = MiuixTheme.textStyles.footnote2,
                                            color = colors.onSurfaceVariantSummary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                Icon(
                                    painter = rememberSymbolPainter(MiuixIcons.Symbol.ChevronForward),
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp),
                                    tint = colors.onSurfaceVariantActions,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
