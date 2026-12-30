package io.github.mangi.eta.ui.screens.projects

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import io.github.mangi.eta.ui.app.LocalAppearanceSettings
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.model.ProjectSummaryUi
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.AddFolder
import top.yukonga.miuix.kmp.icon.symbol.Folder
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.icon.symbol.RemoveCircle
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun MoveToProjectSheet(
    show: Boolean,
    projects: List<ProjectSummaryUi>,
    currentProjectId: String?,
    canRemoveFromProject: Boolean,
    onDismiss: () -> Unit,
    onSelectProject: (String) -> Unit,
    onRemoveFromProject: () -> Unit,
    onCreateProjectAndMove: () -> Unit,
) {
    GlassBottomSheet(
        show = show,
        backdrop = currentGlassOverlayBackdrop(),
        progressiveBlur = LocalAppearanceSettings.current.progressiveBlurEnabled,
        title = stringResource(R.string.project_move_sheet_title),
        onDismissRequest = onDismiss,
    ) { innerPadding ->
        if (!show) return@GlassBottomSheet
        val colors = MiuixTheme.colorScheme
        // verticalScroll 置于 innerPadding 之前，使列表滚动时平滑进入 GlassBottomSheet 顶栏渐进模糊带背后。
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(innerPadding)
                .navigationBarsPadding()
                .padding(horizontal = 12.dp)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            MoveSheetActionRow(
                icon = {
                    Icon(
                        painter = rememberSymbolPainter(MiuixIcons.Symbol.AddFolder),
                        contentDescription = null,
                        modifier = Modifier.size(21.dp),
                        tint = colors.primary,
                    )
                },
                title = stringResource(R.string.project_move_sheet_create_new),
                titleColor = colors.primary,
                onClick = onCreateProjectAndMove,
            )

            if (canRemoveFromProject) {
                MoveSheetActionRow(
                    icon = {
                        Icon(
                            painter = rememberSymbolPainter(MiuixIcons.Symbol.RemoveCircle),
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                            tint = colors.onSurfaceVariantSummary,
                        )
                    },
                    title = stringResource(R.string.project_move_sheet_remove),
                    titleColor = colors.onSurface,
                    onClick = onRemoveFromProject,
                )
            }

            if (projects.isNotEmpty()) {
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    thickness = 0.5.dp,
                )
                projects.forEach { project ->
                    val isCurrent = project.id == currentProjectId
                    MoveSheetActionRow(
                        icon = {
                            Icon(
                                painter = rememberSymbolPainter(MiuixIcons.Symbol.Folder),
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                                tint = if (isCurrent) colors.primary else colors.onSurface.copy(alpha = 0.82f),
                            )
                        },
                        title = project.name,
                        subtitle = project.workingDirLabel ?: if (project.conversationCount > 0) {
                            pluralStringResource(
                                R.plurals.project_conversation_count,
                                project.conversationCount,
                                project.conversationCount,
                            )
                        } else null,
                        titleColor = if (isCurrent) colors.primary else colors.onSurface,
                        trailing = if (isCurrent) {
                            {
                                Icon(
                                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Ok),
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                    tint = colors.primary,
                                )
                            }
                        } else null,
                        onClick = { onSelectProject(project.id) },
                    )
                }
            } else {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.project_move_sheet_empty),
                    style = MiuixTheme.textStyles.body2.copy(fontSize = 13.5.sp),
                    color = colors.onSurfaceVariantSummary,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
        }
    }
}

@Composable
private fun MoveSheetActionRow(
    icon: @Composable () -> Unit,
    title: String,
    titleColor: androidx.compose.ui.graphics.Color,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(13.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon()
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MiuixTheme.textStyles.body1.copy(
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.Medium,
                ),
                color = titleColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.sp),
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(8.dp))
            trailing()
        }
    }
}
