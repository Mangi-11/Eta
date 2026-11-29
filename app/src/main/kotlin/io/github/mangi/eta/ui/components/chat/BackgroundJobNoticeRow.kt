package io.github.mangi.eta.ui.components.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import io.github.mangi.eta.ui.components.EtaMonospace
import io.github.mangi.eta.ui.components.StatusError
import io.github.mangi.eta.ui.components.iconForTool
import io.github.mangi.eta.ui.model.UserMessageUi
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun BackgroundJobNoticeInline(
    message: UserMessageUi,
    assistantOverlay: Boolean,
    compact: Boolean,
    modifier: Modifier = Modifier,
) {
    val notice = remember(message.content) { parseBackgroundJobNotice(message.content) }
    if (compact) {
        BackgroundJobNoticeRow(message, notice, modifier)
        return
    }

    Box(modifier = modifier.padding(horizontal = if (assistantOverlay) 16.dp else 20.dp, vertical = 2.dp)) {
        WorkTimelineNode(
            icon = iconForTool("terminal_job"),
            tone = if (notice.failed) WorkNodeTone.Failed else WorkNodeTone.Done,
            isLast = true,
            connectTop = false,
        ) {
            BackgroundJobNoticeRow(message, notice)
        }
    }
}

@Composable
internal fun BackgroundJobNoticeRow(
    message: UserMessageUi,
    notice: BackgroundJobNotice,
    modifier: Modifier = Modifier,
) {
    var expanded by rememberSaveable(message.id) { mutableStateOf(false) }
    val onExpandItem = LocalOnChatItemExpand.current
    val heading = stringResource(R.string.job_notice_heading)
    val title = notice.jobId?.let { "$heading · $it" } ?: heading
    val subtitle = buildList {
        notice.statusLabel?.let { add(it) }
        notice.exitCode?.let { add(stringResource(R.string.terminal_exit_code, it)) }
        notice.elapsed?.let { add(it) }
    }.joinToString(" · ")
    val hasDetail = notice.command != null || notice.detailText.isNotBlank()
    val colors = MiuixTheme.colorScheme
    val dark = colors.surface.luminance() < 0.5f

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = WorkRowHeight)
                .clip(RoundedCornerShape(10.dp))
                .then(
                    if (hasDetail) {
                        Modifier.clickable {
                            val nextExpanded = !expanded
                            if (nextExpanded) onExpandItem()
                            expanded = nextExpanded
                        }
                    } else {
                        Modifier
                    },
                )
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MiuixTheme.textStyles.body2.copy(fontSize = 13.5.sp),
                    color = colors.onSurface.copy(alpha = if (dark) 0.56f else 0.52f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle.isNotEmpty()) {
                    Text(
                        text = subtitle,
                        style = MiuixTheme.textStyles.footnote2.copy(fontFamily = EtaMonospace),
                        color = if (notice.failed) {
                            StatusError
                        } else {
                            colors.onSurfaceVariantSummary.copy(alpha = 0.72f)
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 1.dp),
                    )
                }
            }
            if (hasDetail) {
                ExpandChevron(
                    expanded = expanded,
                    contentDescription = stringResource(
                        if (expanded) R.string.tool_details_collapse else R.string.tool_details_expand,
                    ),
                    modifier = Modifier.padding(start = 6.dp, end = 4.dp),
                )
            }
        }

        AnimatedVisibility(
            visible = expanded && hasDetail,
            enter = ExpandDownEnter,
            exit = CollapseUpExit,
        ) {
            BackgroundJobNoticeDetail(notice)
        }
    }
}

@Composable
private fun BackgroundJobNoticeDetail(notice: BackgroundJobNotice) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 2.dp, bottom = 8.dp, end = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        notice.command?.let { ToolCommandBlock(command = it) }
        if (notice.detailText.isNotBlank()) {
            SelectionContainer {
                Text(
                    text = notice.detailText,
                    style = MiuixTheme.textStyles.footnote2.copy(fontFamily = EtaMonospace),
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .squircleSurface(
                            color = MiuixTheme.colorScheme.surfaceContainer,
                            cornerRadius = 10.dp,
                        )
                        .heightIn(max = 220.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                )
            }
        }
    }
}
