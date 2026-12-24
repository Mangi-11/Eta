package io.github.mangi.eta.ui.components.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import io.github.mangi.eta.ui.components.rememberDrawPhasePulse
import io.github.mangi.eta.ui.model.ModelRetryInfoUi
import io.github.mangi.eta.ui.model.SystemNoticeMessageUi
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.ceil

/**
 * 工作过程时间线内的重试节点：
 * - 进行中：单行倒计时 + 轻高光，不加卡片外壳、不显示复制按钮；
 * - 已恢复：收束为“重试 N 次后恢复”的静默过去式；
 * - 未恢复 / 历史记录：同样保持单行次要文本，点击可按需展开原因与退避细节。
 */
@Composable
internal fun ModelRetryInlineRow(
    message: SystemNoticeMessageUi,
    modifier: Modifier = Modifier,
) {
    ModelRetryRowBody(
        message = message,
        showLeadingIcon = false,
        modifier = modifier,
    )
}

/** 重试记录前后没有其他思考/工具步骤时直接独立渲染，与工作过程标题保持同一几何对齐。 */
@Composable
internal fun ModelRetryStandaloneRow(
    message: SystemNoticeMessageUi,
    assistantOverlay: Boolean = false,
    modifier: Modifier = Modifier,
) {
    ModelRetryRowBody(
        message = message,
        showLeadingIcon = true,
        modifier = modifier.padding(horizontal = if (assistantOverlay) 16.dp else 20.dp, vertical = 2.dp),
    )
}

@Composable
private fun ModelRetryRowBody(
    message: SystemNoticeMessageUi,
    showLeadingIcon: Boolean,
    modifier: Modifier = Modifier,
) {
    val label = rememberModelRetryStatusText(message)
    val metaLine = rememberModelRetryMetaText(message)
    val canExpand = metaLine != null && !message.running
    var expanded by rememberSaveable(message.id) { mutableStateOf(false) }
    val onExpandItem = LocalOnChatItemExpand.current
    val colors = MiuixTheme.colorScheme
    val pulse = rememberDrawPhasePulse(active = showLeadingIcon && message.running)

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = WorkRowHeight)
                .clip(RoundedCornerShape(8.dp))
                .then(
                    if (canExpand) {
                        Modifier.clickable {
                            val next = !expanded
                            if (next) onExpandItem()
                            expanded = next
                        }
                    } else {
                        Modifier
                    },
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (showLeadingIcon) {
                Box(modifier = Modifier.width(WorkGutterWidth), contentAlignment = Alignment.Center) {
                    Icon(
                        painter = rememberSymbolPainter(MiuixIcons.Symbol.Refresh),
                        contentDescription = null,
                        modifier = Modifier
                            .size(13.5.dp)
                            .graphicsLayer { alpha = pulse?.value ?: 1f },
                        tint = if (message.running) colors.primary else colors.onSurfaceVariantActions,
                    )
                }
                Spacer(modifier = Modifier.width(WorkGutterGap))
            }
            ShimmerText(
                text = label,
                active = message.running,
                style = MiuixTheme.textStyles.body2.copy(fontSize = 13.sp),
                color = colors.onSurfaceVariantSummary,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (canExpand) {
                ExpandChevron(
                    expanded = expanded,
                    contentDescription = null,
                    modifier = Modifier.padding(start = 4.dp, end = 4.dp),
                )
            }
        }
        AnimatedVisibility(
            visible = canExpand && expanded,
            enter = ExpandDownEnter,
            exit = CollapseUpExit,
        ) {
            Text(
                text = metaLine.orEmpty(),
                style = MiuixTheme.textStyles.body2.copy(fontSize = 12.sp, lineHeight = 17.sp),
                color = colors.onSurfaceVariantSummary.copy(alpha = 0.78f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(
                    start = if (showLeadingIcon) WorkGutterWidth + WorkGutterGap else 0.dp,
                    bottom = 4.dp,
                ),
            )
        }
    }
}

/** 工作过程标题、时间线节点与语音浮层共用的单行重试文案。 */
@Composable
internal fun rememberModelRetryStatusText(message: SystemNoticeMessageUi): String {
    val info = message.retryInfo ?: return stringResource(R.string.system_notice_model_retry)
    if (!message.running) {
        return pluralStringResource(
            if (info.recovered) R.plurals.work_retry_recovered else R.plurals.work_retry_unrecovered,
            info.attempt,
            info.attempt,
        )
    }
    val remainingSeconds = rememberRetryCountdownSeconds(message.id, info)
    val reasonLabel = retryReasonLabel(info.reasonCode)
    return if (remainingSeconds > 0) {
        stringResource(
            R.string.work_retry_countdown,
            reasonLabel,
            remainingSeconds,
            info.attempt,
            info.maxAttempts,
        )
    } else {
        stringResource(
            R.string.work_retry_now,
            reasonLabel,
            info.attempt,
            info.maxAttempts,
        )
    }
}

@Composable
private fun rememberRetryCountdownSeconds(messageId: String, info: ModelRetryInfoUi): Int {
    val initialRemaining = remember(messageId, info.attempt, info.delayMs, info.scheduledAtEpochMs) {
        computeRemainingSeconds(info, nowEpochMs = System.currentTimeMillis())
    }
    var remaining by remember(messageId, info.attempt, info.delayMs, info.scheduledAtEpochMs) {
        mutableIntStateOf(initialRemaining)
    }
    LaunchedEffect(messageId, info.attempt, info.delayMs, info.scheduledAtEpochMs) {
        val anchorEpochMs = info.scheduledAtEpochMs.takeIf { it > 0L } ?: System.currentTimeMillis()
        while (true) {
            val next = computeRemainingSeconds(
                info.copy(scheduledAtEpochMs = anchorEpochMs),
                nowEpochMs = System.currentTimeMillis(),
            )
            remaining = next
            if (next <= 0) break
            delay(500L)
        }
    }
    return remaining
}

private fun computeRemainingSeconds(info: ModelRetryInfoUi, nowEpochMs: Long): Int {
    if (info.delayMs <= 0) return 0
    val remainingMs = if (info.scheduledAtEpochMs > 0L) {
        info.scheduledAtEpochMs + info.delayMs - nowEpochMs
    } else {
        info.delayMs.toLong()
    }
    return if (remainingMs <= 0L) 0 else ceil(remainingMs / 1_000.0).toInt()
}

@Composable
private fun rememberModelRetryMetaText(message: SystemNoticeMessageUi): String? {
    val info = message.retryInfo ?: return message.detail?.takeIf(String::isNotBlank)
    val reasonLabel = retryReasonLabel(info.reasonCode)
    val rawCode = info.reasonCode.takeIf(String::isNotBlank)
    val parts = buildList {
        add(if (rawCode != null) "$reasonLabel ($rawCode)" else reasonLabel)
        if (info.maxAttempts > 0) {
            add(stringResource(R.string.work_retry_meta_attempt, info.attempt, info.maxAttempts))
        }
        val backoffSeconds = (info.delayMs / 1_000).coerceAtLeast(0)
        if (backoffSeconds > 0) {
            add(stringResource(R.string.work_retry_meta_backoff, backoffSeconds))
        }
    }
    return parts.joinToString(" · ").takeIf(String::isNotBlank)
}

@Composable
private fun retryReasonLabel(reasonCode: String): String {
    val normalized = reasonCode.trim().uppercase()
    return stringResource(
        when {
            normalized == "MODEL_TIMEOUT" || normalized in TIMEOUT_CODES -> R.string.work_retry_reason_timeout
            normalized == "HTTP_429" -> R.string.work_retry_reason_rate_limit
            normalized == "HTTP_503" || normalized == "HTTP_529" -> R.string.work_retry_reason_overloaded
            normalized == "HTTP_500" || normalized == "HTTP_502" -> R.string.work_retry_reason_server
            else -> R.string.work_retry_reason_connection
        },
    )
}

private val TIMEOUT_CODES = setOf("HTTP_408", "HTTP_504", "HTTP_524")
