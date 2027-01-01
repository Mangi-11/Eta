package io.github.mangi.eta.ui.screens.terminal

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.terminal.TerminalEnvironment
import io.github.mangi.eta.ui.state.displayName
import io.github.mangi.eta.ui.components.EtaMonospace
import io.github.mangi.eta.ui.components.StatusSuccess
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Close
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.squircle.squircleBackground
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Immutable
internal data class SessionDialogRow(
    val id: String,
    val environment: TerminalEnvironment,
    val subtitle: String,
    val active: Boolean,
    val running: Boolean,
    val alive: Boolean,
)

@Composable
internal fun SessionListDialog(
    show: Boolean,
    rows: List<SessionDialogRow>,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
    onRestart: (String) -> Unit,
    onClose: (String) -> Unit,
    onNew: () -> Unit,
) {
    GlassDialog(
        show = show,
        backdrop = currentGlassOverlayBackdrop(),
        title = stringResource(R.string.terminal_sessions),
        onDismissRequest = onDismiss,
    ) {
        if (rows.isEmpty()) {
            Text(
                text = stringResource(R.string.terminal_session_empty),
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 24.dp),
            )
        } else {
            LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                items(items = rows, key = { it.id }) { row ->
                    Box(modifier = Modifier.animateItem()) {
                        SessionRow(
                            row = row,
                            onSelect = { onSelect(row.id); onDismiss() },
                            onRestart = { onRestart(row.id) },
                            onClose = { onClose(row.id) },
                        )
                    }
                }
            }
        }
        GlassDialogButton(
            onClick = { onNew(); onDismiss() },
            role = GlassDialogButtonRole.Primary,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 16.dp),
        ) {
            Text(
                text = stringResource(R.string.terminal_new_session),
                style = MiuixTheme.textStyles.button,
            )
        }
    }
}

@Composable
private fun SessionRow(
    row: SessionDialogRow,
    onSelect: () -> Unit,
    onRestart: () -> Unit,
    onClose: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val rowBackground = when {
        row.active && isDark -> colors.surfaceContainerHighest
        row.active -> colors.surfaceContainer
        else -> colors.onSurface.copy(alpha = if (isDark) 0.05f else 0.04f)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .squircleBackground(rowBackground, 14.dp)
            .then(
                if (row.active) {
                    Modifier.squircleBorder(
                        width = 0.75.dp,
                        color = colors.onSurface.copy(alpha = if (isDark) 0.18f else 0.12f),
                        cornerRadius = 14.dp,
                    )
                } else {
                    Modifier
                },
            )
            .clickable(onClick = onSelect)
            .padding(start = 14.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(
            color = when {
                !row.alive -> colors.error
                row.running -> StatusSuccess
                else -> colors.onSurfaceVariantActions
            },
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = row.environment.displayName,
                    style = MiuixTheme.textStyles.body2,
                    fontWeight = if (row.active) FontWeight.SemiBold else FontWeight.Medium,
                    color = colors.onSurface,
                )
                Text(
                    text = if (row.active) {
                        stringResource(R.string.terminal_session_current) + " · " + sessionStateLabel(row)
                    } else {
                        sessionStateLabel(row)
                    },
                    style = MiuixTheme.textStyles.footnote2,
                    color = colors.onSurfaceVariantSummary,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
            if (row.subtitle.isNotEmpty()) {
                Text(
                    text = row.subtitle,
                    style = MiuixTheme.textStyles.footnote2.copy(fontFamily = EtaMonospace),
                    color = colors.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.StartEllipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        RowIconAction(
            icon = MiuixIcons.Symbol.Refresh,
            contentDescription = stringResource(R.string.terminal_restart_session),
            onClick = onRestart,
        )
        RowIconAction(
            icon = MiuixIcons.Symbol.Close,
            contentDescription = stringResource(R.string.terminal_close_session),
            onClick = onClose,
        )
    }
}

@Composable
private fun sessionStateLabel(row: SessionDialogRow): String = stringResource(
    when {
        !row.alive -> R.string.terminal_session_exited
        row.running -> R.string.terminal_daemon_running
        else -> R.string.terminal_session_idle
    },
)
