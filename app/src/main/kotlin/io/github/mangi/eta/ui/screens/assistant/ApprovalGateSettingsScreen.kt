package io.github.mangi.eta.ui.screens.assistant

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.approval.ApprovalGrant
import io.github.mangi.eta.agent.approval.ApprovalRequest
import io.github.mangi.eta.data.model.ApprovalGateScope
import io.github.mangi.eta.ui.components.FooterHint
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.chat.AssistantBadge
import io.github.mangi.eta.agent.approval.labelRes
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun ApprovalGateSettingsScreen(
    pending: ApprovalRequest?, grants: List<ApprovalGrant>, onRevoke: (String) -> Unit,
    onClearGrants: () -> Unit, onBack: () -> Unit,
) {
    val settings = assistantSettings()
    val update = rememberAssistantSettingsUpdate()
    var clear by remember { mutableStateOf(false) }
    ScaffoldPage(title = stringResource(R.string.route_approval_gate_settings), onBack = onBack) {
        item(key = "approval_settings") {
            AssistantCard {
                SwitchPreference(title = stringResource(R.string.assistant_approval_enabled), checked = settings.approvalGateEnabled,
                    onCheckedChange = { value -> update { it.copy(approvalGateEnabled = value) } })
                GlassDropdownPreference(title = stringResource(R.string.assistant_approval_scope),
                    items = listOf(stringResource(R.string.assistant_approval_all), stringResource(R.string.assistant_approval_proactive)),
                    selectedIndex = settings.approvalGateScope.ordinal, enabled = settings.approvalGateEnabled,
                    backdrop = currentGlassOverlayBackdrop(),
                    onSelectedIndexChange = { index -> update { it.copy(approvalGateScope = ApprovalGateScope.entries[index]) } })
            }
            if (pending != null) AssistantCard {
                BasicComponent(title = stringResource(R.string.assistant_approval_pending),
                    summary = stringResource(R.string.assistant_approval_tool, pending.toolName))
            }
        }
        item(key = "grants") {
            SmallTitle(stringResource(R.string.assistant_approval_grants))
            if (grants.isEmpty()) FooterHint(text = stringResource(R.string.assistant_approval_none))
            AssistantCard {
                ArrowPreference(title = stringResource(R.string.assistant_approval_clear), enabled = grants.isNotEmpty(),
                    onClick = { clear = true })
            }
        }
        items(grants.sortedByDescending { it.grantedAt }, key = { it.key }) { grant ->
            AssistantCard {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    AssistantBadge(stringResource(grant.riskClass.labelRes))
                    Text(grant.label, style = MiuixTheme.textStyles.body2)
                    grant.target?.let { AssistantMetadata(stringResource(R.string.assistant_approval_target, it)) }
                    AssistantMetadata(stringResource(R.string.assistant_approval_granted, assistantDateTime(grant.grantedAt)))
                }
                ArrowPreference(title = stringResource(R.string.assistant_approval_revoke), onClick = { onRevoke(grant.key) })
            }
        }
    }
    AssistantConfirm(clear, stringResource(R.string.assistant_approval_clear),
        stringResource(R.string.assistant_approval_clear_summary), { clear = false }) {
        clear = false
        onClearGrants()
    }
}
