package io.github.mangi.eta.ui.components.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeClient
import io.github.mangi.eta.agent.subagent.SubagentActivitySnapshot
import io.github.mangi.eta.agent.subagent.SubagentSessionStore
import io.github.mangi.eta.agent.subagent.SubagentStepSnapshot
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.ui.app.LocalAppearanceSettings
import io.github.mangi.eta.ui.components.StatusError
import io.github.mangi.eta.ui.components.StatusSuccess
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.iconForTool
import io.github.mangi.eta.ui.markdown.MarkdownTone
import io.github.mangi.eta.ui.markdown.StaticMarkdown
import io.github.mangi.eta.ui.model.ToolActivityMessageUi
import io.github.mangi.eta.ui.model.ToolActivityStatusUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.MemoryFunction
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 聊天时间线中的 Subagent 节点行：保持内联极简与留白，点击呼出实时检视面板。
 */
@Composable
internal fun SubagentActivityRow(
    message: ToolActivityMessageUi,
    snapshot: SubagentActivitySnapshot,
    elapsedSeconds: Int?,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showInspector by rememberSaveable(message.id) { mutableStateOf(false) }
    val running = message.status == ToolActivityStatusUi.Running
    val queued = running && snapshot.status == SubagentActivitySnapshot.STATUS_QUEUED
    val cancelled = !running && (
        snapshot.status == SubagentActivitySnapshot.STATUS_CANCELLED ||
            (
                message.status == ToolActivityStatusUi.Unknown &&
                    snapshot.status != SubagentActivitySnapshot.STATUS_COMPLETED &&
                    snapshot.status != SubagentActivitySnapshot.STATUS_FAILED
                )
        )
    val failed = !running && !cancelled && (
        message.status == ToolActivityStatusUi.Failed ||
            snapshot.status == SubagentActivitySnapshot.STATUS_FAILED
        )

    var fullSnapshot by remember(message.id, snapshot.subagentId, snapshot.parentToolCallId) {
        mutableStateOf<SubagentActivitySnapshot?>(null)
    }
    LaunchedEffect(showInspector, running, snapshot.sessionScopeKey, snapshot.subagentId, snapshot.parentToolCallId) {
        if (showInspector && !running && snapshot.sessionScopeKey.isNotBlank() && snapshot.subagentId.isNotBlank()) {
            val loaded = SubagentSessionStore.loadFullSnapshot(
                context = context.applicationContext,
                sessionScopeKey = snapshot.sessionScopeKey,
                subagentId = snapshot.subagentId,
            )
            // 仅在持久化行对应当前这轮工具调用时回填完整步骤与汇报，防止后续 resume 覆盖更早轮次的检视卡。
            if (
                loaded != null &&
                (
                    snapshot.parentToolCallId.isBlank() ||
                        loaded.parentToolCallId.isBlank() ||
                        loaded.parentToolCallId == snapshot.parentToolCallId
                    )
            ) {
                fullSnapshot = loaded.copy(resumed = snapshot.resumed)
            }
        }
    }
    val activeSnapshot = if (!running && fullSnapshot != null) fullSnapshot!! else snapshot

    val badgeLabel = localizedSubagentBadge(activeSnapshot)
    val taskTitle = activeSnapshot.description.ifBlank { message.argumentsSummary.ifBlank { "Subagent" } }
    val subtitle = when {
        queued -> activeSnapshot.currentAction.takeIf { it.isNotBlank() }
            ?: stringResource(R.string.subagent_status_queued)
        running -> activeSnapshot.currentAction.takeIf { it.isNotBlank() }
            ?: if (activeSnapshot.toolStepCount > 0) {
                stringResource(R.string.subagent_steps_executed, activeSnapshot.toolStepCount)
            } else {
                stringResource(R.string.subagent_status_running)
            }
        cancelled -> if (activeSnapshot.toolStepCount > 0) {
            stringResource(R.string.subagent_stopped_with_tools, activeSnapshot.toolStepCount)
        } else {
            stringResource(R.string.subagent_status_stopped)
        }
        failed -> activeSnapshot.error?.lineSequence()?.firstOrNull()?.takeIf { it.isNotBlank() }
            ?: message.outcomeLine()
            ?: stringResource(R.string.subagent_status_incomplete)
        else -> when {
            activeSnapshot.toolStepCount > 0 -> stringResource(
                R.string.subagent_completed_with_tools,
                activeSnapshot.toolStepCount,
            )
            else -> message.outcomeLine() ?: stringResource(R.string.subagent_status_completed)
        }
    }

    val canStopSingle = running &&
        (activeSnapshot.parentToolCallId.isNotBlank() || activeSnapshot.subagentId.isNotBlank())

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = WorkRowHeight)
                .clip(RoundedCornerShape(10.dp))
                .clickable { showInspector = true }
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SubagentTypeBadge(type = badgeLabel, active = running)
                    Spacer(modifier = Modifier.width(6.dp))
                    ShimmerText(
                        text = taskTitle,
                        active = running && !queued,
                        style = MiuixTheme.textStyles.body2,
                        color = if (running) {
                            MiuixTheme.colorScheme.onSurface
                        } else {
                            MiuixTheme.colorScheme.onSurfaceVariantSummary
                        },
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        style = MiuixTheme.textStyles.footnote2,
                        color = if (failed && !running) {
                            StatusError
                        } else {
                            MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.75f)
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
            if (elapsedSeconds != null && elapsedSeconds >= 3) {
                Text(
                    text = stringResource(R.string.tool_elapsed_seconds, elapsedSeconds),
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.75f),
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
            Icon(
                painter = rememberSymbolPainter(MiuixIcons.Symbol.ChevronForward),
                contentDescription = stringResource(R.string.subagent_view_details),
                modifier = Modifier
                    .padding(start = 6.dp, end = 8.dp)
                    .size(14.dp),
                tint = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.6f),
            )
        }
    }

    GlassBottomSheet(
        show = showInspector,
        backdrop = currentGlassOverlayBackdrop(),
        progressiveBlur = LocalAppearanceSettings.current.progressiveBlurEnabled,
        title = taskTitle,
        onDismissRequest = { showInspector = false },
    ) { innerPadding ->
        SubagentInspectorContent(
            messageId = message.id,
            snapshot = activeSnapshot,
            badgeLabel = badgeLabel,
            running = running,
            queued = queued,
            cancelled = cancelled,
            failed = failed,
            onStopSubagent = if (canStopSingle) {
                {
                    val appContext = context.applicationContext
                    val runId = activeSnapshot.parentRunId
                    val toolCallId = activeSnapshot.parentToolCallId
                    val subagentId = activeSnapshot.subagentId
                    scope.launch(Dispatchers.IO) {
                        AgentRuntimeClient(appContext, AndroidAgentLogger).cancelSubagent(
                            runId = runId,
                            toolCallId = toolCallId,
                            subagentId = subagentId,
                        )
                    }
                }
            } else {
                null
            },
            contentPadding = innerPadding,
        )
    }
}

@Composable
private fun localizedSubagentBadge(snapshot: SubagentActivitySnapshot): String {
    val raw = snapshot.subagentType.trim()
    return when {
        (snapshot.forked && snapshot.readonly) || raw == "fork·ro" ->
            stringResource(R.string.subagent_mode_fork_readonly)
        snapshot.forked || raw == SubagentActivitySnapshot.MODE_FORK ->
            stringResource(R.string.subagent_mode_fork)
        snapshot.readonly || raw == SubagentActivitySnapshot.MODE_READONLY ->
            stringResource(R.string.subagent_mode_readonly)
        raw.isBlank() || raw == SubagentActivitySnapshot.DEFAULT_MODE_LABEL ->
            stringResource(R.string.subagent_mode_general)
        else -> raw
    }
}

@Composable
private fun SubagentTypeBadge(
    type: String,
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    val containerColor = if (active) {
        MiuixTheme.colorScheme.primary.copy(alpha = 0.12f)
    } else {
        MiuixTheme.colorScheme.surfaceContainer
    }
    val contentColor = if (active) {
        MiuixTheme.colorScheme.primary
    } else {
        MiuixTheme.colorScheme.onSurfaceVariantSummary
    }
    Box(
        modifier = modifier
            .squircleSurface(color = containerColor, cornerRadius = 6.dp)
            .padding(horizontal = 6.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = type,
            style = MiuixTheme.textStyles.footnote2.copy(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Medium,
            ),
            color = contentColor,
            maxLines = 1,
        )
    }
}

@Composable
private fun SubagentInspectorContent(
    messageId: String,
    snapshot: SubagentActivitySnapshot,
    badgeLabel: String,
    running: Boolean,
    queued: Boolean,
    cancelled: Boolean,
    failed: Boolean,
    onStopSubagent: (() -> Unit)?,
    contentPadding: PaddingValues,
) {
    val density = LocalDensity.current
    val maxSheetHeight = with(density) { LocalWindowInfo.current.containerSize.height.toDp() } * 0.76f
    // 使用稳定 messageId 作 key，避免启动瞬间 subagentId 从空变为 sub_1 时重置展开状态。
    var promptExpanded by rememberSaveable(messageId) { mutableStateOf(false) }
    var stopRequested by remember(messageId, running) { mutableStateOf(false) }
    val pulse = rememberDrawPhasePulse(active = running)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = maxSheetHeight)
            .verticalScroll(rememberScrollState())
            .padding(contentPadding)
            .navigationBarsPadding()
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // 顶部状态与元信息横条：留白克制，只展示关键身份、实时状态与单实例停止按钮
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .graphicsLayer { alpha = pulse?.value ?: 1f }
                    .clip(CircleShape)
                    .background(
                        when {
                            running -> MiuixTheme.colorScheme.primary
                            failed -> StatusError
                            cancelled -> MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.55f)
                            else -> StatusSuccess
                        },
                    ),
            )
            SubagentTypeBadge(type = badgeLabel, active = running)
            if (snapshot.subagentId.isNotBlank()) {
                Text(
                    text = snapshot.subagentId,
                    style = MiuixTheme.textStyles.footnote2.copy(fontFamily = FontFamily.Monospace),
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.75f),
                )
            }
            if (snapshot.model.isNotBlank()) {
                Text(
                    text = "· ${snapshot.model}",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.75f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            } else {
                Spacer(modifier = Modifier.weight(1f))
            }
            if (onStopSubagent != null) {
                TextButton(
                    text = stringResource(R.string.subagent_action_stop),
                    enabled = !stopRequested,
                    onClick = {
                        stopRequested = true
                        onStopSubagent()
                    },
                    minWidth = 0.dp,
                    minHeight = 28.dp,
                    cornerRadius = 14.dp,
                    insideMargin = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    colors = ButtonDefaults.textButtonColors(textColor = StatusError),
                    textStyle = MiuixTheme.textStyles.footnote1,
                )
            }
        }

        // 任务指令（Prompt）：浅色容器，长文本默认收起，点按展开
        if (snapshot.prompt.isNotBlank()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .squircleSurface(
                        color = MiuixTheme.colorScheme.surfaceContainer,
                        cornerRadius = 12.dp,
                    )
                    .clickable { promptExpanded = !promptExpanded }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(
                            if (snapshot.resumed) R.string.subagent_prompt_resumed_label else R.string.subagent_prompt_label,
                        ),
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.7f),
                        modifier = Modifier.weight(1f),
                    )
                    ExpandChevron(
                        expanded = promptExpanded,
                        contentDescription = null,
                    )
                }
                Text(
                    text = snapshot.prompt,
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = if (promptExpanded) Int.MAX_VALUE else 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // 内部执行时间线：沿用主聊天界面的 1dp 细线与圆点徽章
        if (snapshot.steps.isNotEmpty() || snapshot.omittedSteps > 0 || running) {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (snapshot.omittedSteps > 0) {
                    Text(
                        text = stringResource(R.string.subagent_omitted_steps, snapshot.omittedSteps),
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.65f),
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
                snapshot.steps.forEachIndexed { index, step ->
                    key(step.id) {
                        val isLastStep = index == snapshot.steps.lastIndex && !running
                        WorkTimelineNode(
                            icon = if (step.kind == SubagentStepSnapshot.KIND_THINKING) {
                                MiuixIcons.Symbol.MemoryFunction
                            } else {
                                iconForTool(step.toolName)
                            },
                            tone = when (step.status) {
                                SubagentStepSnapshot.STATUS_RUNNING -> WorkNodeTone.Running
                                SubagentStepSnapshot.STATUS_FAILED -> WorkNodeTone.Failed
                                else -> WorkNodeTone.Done
                            },
                            isLast = isLastStep,
                            connectTop = index > 0,
                        ) {
                            SubagentStepRow(step = step)
                        }
                    }
                }
                if (running && snapshot.steps.none { it.status == SubagentStepSnapshot.STATUS_RUNNING }) {
                    WorkTimelineNode(
                        icon = MiuixIcons.Symbol.MemoryFunction,
                        tone = WorkNodeTone.Running,
                        isLast = true,
                        connectTop = snapshot.steps.isNotEmpty(),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = WorkRowHeight)
                                .padding(vertical = 6.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            val fallbackStatus = if (queued) {
                                stringResource(R.string.subagent_status_queued)
                            } else {
                                stringResource(R.string.subagent_status_running)
                            }
                            ShimmerText(
                                text = snapshot.currentAction.ifBlank { fallbackStatus },
                                active = !queued,
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
        }

        // 失败或停止提示
        if (failed) {
            val error = snapshot.error?.takeIf { it.isNotBlank() }
                ?: stringResource(R.string.subagent_status_incomplete)
            Text(
                text = error,
                style = MiuixTheme.textStyles.footnote1,
                color = StatusError,
                modifier = Modifier
                    .fillMaxWidth()
                    .squircleSurface(
                        color = StatusError.copy(alpha = 0.08f),
                        cornerRadius = 12.dp,
                    )
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            )
        } else if (cancelled) {
            Text(
                text = snapshot.error?.takeIf { it.isNotBlank() }
                    ?: stringResource(R.string.subagent_status_stopped),
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier
                    .fillMaxWidth()
                    .squircleSurface(
                        color = MiuixTheme.colorScheme.surfaceContainer,
                        cornerRadius = 12.dp,
                    )
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            )
        }

        // 实时或最终汇报（Output）：采用 StaticMarkdown 支持结构化列表、代码块与表格展示
        if (snapshot.output.isNotBlank()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(
                        if (running) R.string.subagent_output_streaming_label else R.string.subagent_output_summary_label,
                    ),
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.7f),
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .squircleSurface(
                            color = MiuixTheme.colorScheme.surfaceContainer,
                            cornerRadius = 12.dp,
                        )
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    SelectionContainer {
                        StaticMarkdown(
                            content = snapshot.output,
                            tone = MarkdownTone.Answer,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }

        // 轻量用量摘要：单行克制展示，不打断主时间线阅读
        snapshot.usage?.let { usage ->
            val usageParts = buildList {
                if (usage.inputTokens > 0) {
                    add(stringResource(R.string.subagent_usage_input, formatExactTokenCount(usage.inputTokens)))
                }
                if (usage.cachedTokens > 0) {
                    add(stringResource(R.string.subagent_usage_cached, formatExactTokenCount(usage.cachedTokens)))
                }
                if (usage.outputTokens > 0) {
                    add(stringResource(R.string.subagent_usage_output, formatExactTokenCount(usage.outputTokens)))
                }
                if (usage.llmMs > 0L) {
                    add(formatStatDuration(usage.llmMs))
                }
            }
            if (usageParts.isNotEmpty()) {
                Text(
                    text = usageParts.joinToString(" · "),
                    style = MiuixTheme.textStyles.footnote2.copy(fontFamily = FontFamily.Monospace),
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.65f),
                )
            }
        }
    }
}

@Composable
private fun SubagentStepRow(
    step: SubagentStepSnapshot,
) {
    val hasDetail = step.detail.isNotBlank()
    var expanded by rememberSaveable(step.id) {
        mutableStateOf(step.kind == SubagentStepSnapshot.KIND_THINKING && step.status == SubagentStepSnapshot.STATUS_RUNNING)
    }
    val running = step.status == SubagentStepSnapshot.STATUS_RUNNING
    val failed = step.status == SubagentStepSnapshot.STATUS_FAILED

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = WorkRowHeight)
                .clip(RoundedCornerShape(8.dp))
                .then(if (hasDetail) Modifier.clickable { expanded = !expanded } else Modifier)
                .padding(vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ShimmerText(
                text = step.title.ifBlank { step.toolName.ifBlank { stringResource(R.string.subagent_step_fallback) } },
                active = running,
                style = MiuixTheme.textStyles.body2,
                color = when {
                    running -> MiuixTheme.colorScheme.onSurface
                    failed -> StatusError
                    else -> MiuixTheme.colorScheme.onSurfaceVariantSummary
                },
                modifier = Modifier.weight(1f),
            )
            if (hasDetail) {
                ExpandChevron(
                    expanded = expanded,
                    contentDescription = null,
                    modifier = Modifier.padding(start = 6.dp, end = 4.dp),
                )
            }
        }
        AnimatedVisibility(
            visible = expanded && hasDetail,
            enter = ExpandDownEnter,
            exit = CollapseUpExit,
        ) {
            SelectionContainer {
                Text(
                    text = step.detail,
                    style = if (step.kind == SubagentStepSnapshot.KIND_TOOL) {
                        MiuixTheme.textStyles.footnote2.copy(fontFamily = FontFamily.Monospace)
                    } else {
                        MiuixTheme.textStyles.footnote2
                    },
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.85f),
                    maxLines = 16,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 6.dp)
                        .squircleSurface(
                            color = MiuixTheme.colorScheme.surfaceContainer,
                            cornerRadius = 10.dp,
                        )
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }
    }
}
