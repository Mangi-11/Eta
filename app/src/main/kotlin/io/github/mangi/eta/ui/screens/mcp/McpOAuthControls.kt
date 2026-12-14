package io.github.mangi.eta.ui.screens.mcp

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import io.github.mangi.eta.data.model.McpAuthorizationType
import io.github.mangi.eta.data.model.McpOAuthCredential
import io.github.mangi.eta.ui.components.ChoiceChip
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.SecretVisibilityToggleButton
import io.github.mangi.eta.ui.components.SecureTextField
import io.github.mangi.eta.ui.components.glassOverlayTextFieldColors
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassTextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.CollapseList
import top.yukonga.miuix.kmp.icon.symbol.ExpandList
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val OAuthAsciiKeyboardOptions = KeyboardOptions(
    autoCorrectEnabled = false,
    keyboardType = KeyboardType.Ascii,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun McpAuthModeSelector(
    selectedMode: String,
    enabled: Boolean,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val options = listOf(
        McpAuthorizationType.NONE to stringResource(R.string.mcp_auth_mode_none),
        McpAuthorizationType.BEARER to stringResource(R.string.mcp_auth_mode_bearer),
        McpAuthorizationType.OAUTH to stringResource(R.string.mcp_auth_mode_oauth),
    )
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        options.forEach { (mode, label) ->
            ChoiceChip(
                text = label,
                selected = selectedMode == mode,
                enabled = enabled,
                onClick = { onSelect(mode) },
            )
        }
    }
}

@Composable
internal fun McpOAuthAdvancedFields(
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    clientIdState: TextFieldState,
    clientSecretState: TextFieldState,
    scopeState: TextFieldState,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize(),
    ) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .clickable(enabled = enabled, role = Role.Button, onClick = onToggleExpanded)
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = stringResource(R.string.mcp_oauth_advanced_options),
                style = MiuixTheme.textStyles.footnote1.copy(
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                ),
                color = MiuixTheme.colorScheme.primary,
            )
            Icon(
                painter = rememberSymbolPainter(
                    if (expanded) MiuixIcons.Symbol.CollapseList else MiuixIcons.Symbol.ExpandList,
                ),
                contentDescription = null,
                modifier = Modifier.size(15.dp),
                tint = MiuixTheme.colorScheme.primary,
            )
        }
        if (expanded) {
            Text(
                text = stringResource(R.string.mcp_oauth_advanced_summary),
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            McpOAuthOverrideInputs(
                clientIdState = clientIdState,
                clientSecretState = clientSecretState,
                scopeState = scopeState,
                enabled = enabled,
            )
        }
    }
}

@Composable
private fun McpOAuthOverrideInputs(
    clientIdState: TextFieldState,
    clientSecretState: TextFieldState,
    scopeState: TextFieldState,
    enabled: Boolean,
) {
    var secretVisible by remember { mutableStateOf(false) }
    GlassTextField(
        state = clientIdState,
        lineLimits = TextFieldLineLimits.SingleLine,
        label = stringResource(R.string.mcp_oauth_client_id_optional),
        keyboardOptions = OAuthAsciiKeyboardOptions,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
    )
    SecureTextField(
        state = clientSecretState,
        label = stringResource(R.string.mcp_oauth_client_secret_optional),
        colors = glassOverlayTextFieldColors(),
        keyboardOptions = OAuthAsciiKeyboardOptions,
        enabled = enabled,
        visible = secretVisible,
        trailingIcon = {
            SecretVisibilityToggleButton(
                visible = secretVisible,
                enabled = enabled,
                onToggle = { secretVisible = !secretVisible },
            )
        },
        modifier = Modifier.fillMaxWidth(),
    )
    GlassTextField(
        state = scopeState,
        lineLimits = TextFieldLineLimits.SingleLine,
        label = stringResource(R.string.mcp_oauth_scope_optional),
        keyboardOptions = OAuthAsciiKeyboardOptions,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
internal fun McpOAuthAccountControls(
    credential: McpOAuthCredential?,
    authorizing: Boolean,
    pendingAuthUrl: String?,
    statusError: String?,
    enabled: Boolean,
    onAuthorize: () -> Unit,
    onClear: () -> Unit,
    onOpenBrowser: () -> Unit,
    onCancel: () -> Unit,
) {
    val authorized = credential?.isAuthorized == true
    val needsReauth = credential?.needsReauthorization == true
    val summary = statusError ?: when {
        authorizing -> stringResource(
            if (pendingAuthUrl != null) R.string.mcp_oauth_waiting_browser else R.string.mcp_oauth_discovering,
        )
        authorized -> {
            val scope = credential.scope.orEmpty().trim()
            if (scope.isNotEmpty()) {
                stringResource(R.string.mcp_oauth_status_authorized_scope, scope)
            } else {
                stringResource(R.string.mcp_oauth_status_authorized)
            }
        }
        needsReauth -> stringResource(R.string.mcp_oauth_status_reauth)
        else -> stringResource(R.string.mcp_oauth_status_unauthorized)
    }

    BasicComponent(
        title = stringResource(R.string.mcp_oauth_status_title),
        summary = summary,
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (authorizing) {
            TextButton(
                text = stringResource(R.string.action_cancel),
                onClick = onCancel,
                modifier = Modifier.weight(1f),
            )
            if (pendingAuthUrl != null) {
                TextButton(
                    text = stringResource(R.string.mcp_oauth_open_browser),
                    onClick = onOpenBrowser,
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    modifier = Modifier.weight(1f),
                )
            }
        } else if (authorized) {
            TextButton(
                text = stringResource(R.string.mcp_oauth_action_clear),
                enabled = enabled,
                onClick = onClear,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                text = stringResource(R.string.mcp_oauth_action_reauthorize),
                enabled = enabled,
                onClick = onAuthorize,
                modifier = Modifier.weight(1f),
            )
        } else {
            TextButton(
                text = stringResource(
                    if (needsReauth) R.string.mcp_oauth_action_reauthorize else R.string.mcp_oauth_action_authorize,
                ),
                enabled = enabled,
                onClick = onAuthorize,
                colors = ButtonDefaults.textButtonColorsPrimary(),
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
internal fun McpOAuthOptionsDialog(
    show: Boolean,
    backdrop: Backdrop?,
    clientIdState: TextFieldState,
    clientSecretState: TextFieldState,
    scopeState: TextFieldState,
    onDismiss: () -> Unit,
    onSave: () -> Unit,
) {
    GlassDialog(
        show = show,
        backdrop = backdrop,
        title = stringResource(R.string.mcp_oauth_advanced_options),
        summary = stringResource(R.string.mcp_oauth_advanced_summary),
        onDismissRequest = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            McpOAuthOverrideInputs(
                clientIdState = clientIdState,
                clientSecretState = clientSecretState,
                scopeState = scopeState,
                enabled = true,
            )
            DialogActions(
                modifier = Modifier.padding(top = 4.dp),
                confirmText = stringResource(R.string.action_save),
                onCancel = onDismiss,
                onConfirm = onSave,
            )
        }
    }
}

internal fun openMcpOAuthBrowser(context: Context, url: String): String? = try {
    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    null
} catch (_: ActivityNotFoundException) {
    context.getString(R.string.provider_i18n_no_browser)
} catch (_: SecurityException) {
    context.getString(R.string.provider_i18n_cannot_open_browser)
}
