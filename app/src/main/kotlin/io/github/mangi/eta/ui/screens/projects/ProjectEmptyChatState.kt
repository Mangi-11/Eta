package io.github.mangi.eta.ui.screens.projects

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.project.ProjectInstructionLoader
import io.github.mangi.eta.agent.project.ProjectWorkingDirResolver
import io.github.mangi.eta.agent.terminal.TerminalExecutionContext
import io.github.mangi.eta.data.model.Project
import io.github.mangi.eta.ui.components.EtaMonospace
import io.github.mangi.eta.ui.layout.horizontalCutoutPadding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Computer
import top.yukonga.miuix.kmp.icon.symbol.Folder
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val ProjectEmptyMaxContentWidth = 620.dp
private val ProjectEmptyCompactHeightThreshold = 420.dp

/**
 * 项目内新建空白对话时的极简欢迎态：替代通用推荐卡片，清晰反馈当前项目与可选工作目录。
 */
@Composable
internal fun ProjectEmptyChatState(
    project: Project,
    onEditProject: () -> Unit,
    onOpenWorkspaceFiles: () -> Unit,
    onOpenTerminal: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val colors = MiuixTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val chipBg = if (isDark) colors.surfaceContainerHigh.copy(alpha = 0.65f) else colors.surfaceContainer
    val workingDirLabel = project.displayWorkingDirLabel()
    var detectedGuideFile by remember(project.id, project.workingDirKind, project.workingDirPath) {
        mutableStateOf<String?>(null)
    }

    LaunchedEffect(project.id, project.workingDirKind, project.workingDirPath) {
        if (!project.hasWorkingDirectory) {
            detectedGuideFile = null
            return@LaunchedEffect
        }
        detectedGuideFile = withContext(Dispatchers.IO) {
            runCatching {
                val base = TerminalExecutionContext.capture(context)
                val resolved = ProjectWorkingDirResolver.resolve(project, base)
                ProjectInstructionLoader.detectGuideFileName(
                    directory = resolved?.readableHostDir,
                    rootFallbackPath = resolved?.androidCwd,
                )
            }.getOrNull()
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .horizontalCutoutPadding(),
    ) {
        val isCompactHeight = maxHeight < ProjectEmptyCompactHeightThreshold
        Box(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight)
                .padding(
                    horizontal = 28.dp,
                    vertical = if (isCompactHeight) 12.dp else 20.dp,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .widthIn(max = ProjectEmptyMaxContentWidth)
                    .fillMaxWidth(),
            ) {
                Box(
                    modifier = Modifier
                        .size(if (isCompactHeight) 42.dp else 48.dp)
                        .squircleSurface(
                            color = chipBg,
                            cornerRadius = if (isCompactHeight) 13.dp else 15.dp,
                        )
                        .clip(CircleShape)
                        .clickable(role = Role.Button, onClick = onEditProject),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = rememberSymbolPainter(MiuixIcons.Symbol.Folder),
                        contentDescription = null,
                        modifier = Modifier.size(if (isCompactHeight) 21.dp else 24.dp),
                        tint = colors.primary,
                    )
                }
                Spacer(Modifier.height(if (isCompactHeight) 8.dp else 14.dp))
                Text(
                    text = project.name,
                    style = MiuixTheme.textStyles.title3.copy(
                        fontSize = 19.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )

                if (workingDirLabel != null) {
                    Spacer(Modifier.height(if (isCompactHeight) 4.dp else 8.dp))
                    Text(
                        text = workingDirLabel,
                        style = MiuixTheme.textStyles.footnote1.copy(
                            fontFamily = EtaMonospace,
                            fontSize = 12.5.sp,
                        ),
                        color = colors.onSurfaceVariantSummary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                    if (detectedGuideFile != null) {
                        Spacer(Modifier.height(if (isCompactHeight) 6.dp else 8.dp))
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(colors.primary.copy(alpha = 0.11f))
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.project_hub_guide_detected, detectedGuideFile.orEmpty()),
                                style = MiuixTheme.textStyles.footnote1.copy(
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium,
                                ),
                                color = colors.primary,
                                maxLines = 1,
                            )
                        }
                    }
                    Spacer(Modifier.height(if (isCompactHeight) 10.dp else 16.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ProjectEmptyActionChip(
                            icon = {
                                Icon(
                                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Folder),
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp),
                                    tint = colors.onSurfaceVariantSummary,
                                )
                            },
                            label = stringResource(R.string.project_hub_open_files),
                            background = chipBg,
                            onClick = onOpenWorkspaceFiles,
                        )
                        ProjectEmptyActionChip(
                            icon = {
                                Icon(
                                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Computer),
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp),
                                    tint = colors.onSurfaceVariantSummary,
                                )
                            },
                            label = stringResource(R.string.project_hub_open_terminal),
                            background = chipBg,
                            onClick = onOpenTerminal,
                        )
                    }
                } else {
                    Spacer(Modifier.height(if (isCompactHeight) 4.dp else 6.dp))
                    Text(
                        text = stringResource(R.string.project_empty_topic_hint),
                        style = MiuixTheme.textStyles.body2.copy(fontSize = 13.5.sp, lineHeight = 19.sp),
                        color = colors.onSurfaceVariantSummary,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

@Composable
private fun ProjectEmptyActionChip(
    icon: @Composable () -> Unit,
    label: String,
    background: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(background)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon()
        Spacer(Modifier.width(6.dp))
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote1.copy(
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = MiuixTheme.colorScheme.onSurface,
        )
    }
}
