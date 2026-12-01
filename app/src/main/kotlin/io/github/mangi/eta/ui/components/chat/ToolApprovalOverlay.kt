package io.github.mangi.eta.ui.components.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.approval.ApprovalDecision
import io.github.mangi.eta.agent.approval.ApprovalRequest
import io.github.mangi.eta.agent.approval.labelRes
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun ToolApprovalOverlay(
    request: ApprovalRequest?, queuedCount: Int, resolving: Boolean, failed: Boolean,
    onDecision: (String, ApprovalDecision) -> Unit, onOpenBrowser: (String) -> Unit,
) {
    var retained by remember { mutableStateOf<ApprovalRequest?>(null) }
    if (request != null) retained = request
    val display = request ?: retained ?: return
    val assessment = display.assessment
    val title = stringResource(if (assessment.requiresHumanHandoff) R.string.assistant_approval_handoff
        else assessment.riskClass.labelRes)
    GlassBottomSheet(show = request != null, backdrop = currentGlassOverlayBackdrop(), progressiveBlur = false,
        title = title, allowDismiss = false, onDismissRequest = {}) { _ ->
        Column(Modifier.fillMaxWidth().heightIn(max = 580.dp).verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            AssistantBadge(stringResource(assessment.riskClass.labelRes), emphasized = assessment.warnings.isNotEmpty())
            if (queuedCount > 0) AssistantBadge(stringResource(R.string.assistant_approval_queue, queuedCount))
            Text(stringResource(R.string.assistant_approval_tool, display.toolName))
            if (assessment.reason.isNotBlank()) Text(assessment.reason)
            assessment.target?.takeIf(String::isNotBlank)?.let { Text(stringResource(R.string.assistant_approval_target, it)) }
            if (display.argumentsPreview.isNotBlank()) {
                Text(stringResource(R.string.assistant_approval_arguments), style = MiuixTheme.textStyles.body2)
                Text(display.argumentsPreview, style = MiuixTheme.textStyles.body2)
            }
            if (assessment.warnings.isNotEmpty()) {
                val color = MiuixTheme.colorScheme.error
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                    .background(color.copy(alpha = 0.12f)).padding(12.dp)) {
                    Text(stringResource(R.string.assistant_approval_warning), color = color)
                    assessment.warnings.forEach { Text(it, color = color) }
                }
            }
            if (failed) Text(stringResource(R.string.assistant_approval_decision_failed), color = MiuixTheme.colorScheme.error)
            val enabled = request?.id == display.id && !resolving
            Card {
                if (assessment.requiresHumanHandoff) {
                    Text(assessment.handoffHint ?: stringResource(R.string.assistant_approval_handoff_hint),
                        modifier = Modifier.padding(12.dp))
                    display.handoffSessionKey?.let { key ->
                        ArrowPreference(title = stringResource(R.string.assistant_approval_open_browser),
                            enabled = enabled, onClick = { onOpenBrowser(key) })
                    }
                    ArrowPreference(title = stringResource(R.string.assistant_approval_handoff_done), enabled = enabled,
                        onClick = { onDecision(display.id, ApprovalDecision.HANDOFF_COMPLETED) })
                    ArrowPreference(title = stringResource(R.string.action_cancel), enabled = enabled,
                        onClick = { onDecision(display.id, ApprovalDecision.HANDOFF_CANCELLED) })
                } else {
                    ArrowPreference(title = stringResource(R.string.assistant_approval_deny), enabled = enabled,
                        onClick = { onDecision(display.id, ApprovalDecision.DENY) })
                    ArrowPreference(title = stringResource(R.string.assistant_approval_once), enabled = enabled,
                        onClick = { onDecision(display.id, ApprovalDecision.ALLOW_ONCE) })
                    if (display.canGrantConversation) {
                        ArrowPreference(title = stringResource(R.string.assistant_approval_conversation), enabled = enabled,
                            onClick = { onDecision(display.id, ApprovalDecision.ALLOW_CONVERSATION) })
                    }
                    if (display.canGrantAlways && !assessment.target.isNullOrBlank()) {
                        ArrowPreference(title = stringResource(R.string.assistant_approval_always),
                            summary = stringResource(R.string.assistant_approval_always_target, assessment.target),
                            enabled = enabled, onClick = { onDecision(display.id, ApprovalDecision.ALLOW_ALWAYS) })
                    }
                }
            }
        }
    }
}
