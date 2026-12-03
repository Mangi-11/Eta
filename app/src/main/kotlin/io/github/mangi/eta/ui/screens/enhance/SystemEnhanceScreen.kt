package io.github.mangi.eta.ui.screens.enhance

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.device.PrivilegeMethod
import io.github.mangi.eta.agent.device.PrivilegePolicy
import io.github.mangi.eta.agent.device.PrivilegedApiAccess
import io.github.mangi.eta.agent.device.PrivilegedApiProvider
import io.github.mangi.eta.ui.app.ShellLimitationDialog
import io.github.mangi.eta.ui.components.GlassSpinnerPreference
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.model.AgentSystemEnhanceAction
import io.github.mangi.eta.ui.state.description
import io.github.mangi.eta.ui.state.rememberDeviceCapabilities
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.TextButton

@Composable
internal fun SystemEnhanceScreen(
    onAction: (AgentSystemEnhanceAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val capabilities = rememberDeviceCapabilities()
    val method by PrivilegePolicy.method.collectAsStateWithLifecycle()
    val api by PrivilegedApiAccess.state.collectAsStateWithLifecycle()
    val shellActive = when (method) {
        PrivilegeMethod.SHIZUKU -> api.provider == PrivilegedApiProvider.SHIZUKU
        PrivilegeMethod.DHIZUKU -> api.provider == PrivilegedApiProvider.DHIZUKU
        PrivilegeMethod.ROOT -> false
    }
    var showLimit by remember(method, shellActive) {
        mutableStateOf(shellActive && PrivilegePolicy.shouldShowShellLimitation())
    }
    val canRequestRoot = capabilities.root.suPresent && !capabilities.root.isGranted
    val rootButtonText = stringResource(
        if (canRequestRoot) R.string.capability_root_request else R.string.capability_root_refresh,
    )
    val onRootAction: () -> Unit = {
        onAction(
            if (canRequestRoot) AgentSystemEnhanceAction.RequestRoot else AgentSystemEnhanceAction.RefreshRoot,
        )
    }
    ShellLimitationDialog(showLimit) { showLimit = it }

    ScaffoldPage(
        title = stringResource(R.string.capability_enhancements),
        onBack = { onAction(AgentSystemEnhanceAction.NavigateBack) },
        modifier = modifier,
    ) {
        item(key = "access") {
            Card(
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .padding(top = 8.dp, bottom = 12.dp),
            ) {
                GlassSpinnerPreference(
                    title = stringResource(R.string.capability_privilege_method),
                    items = listOf(
                        DropdownItem("Root"),
                        DropdownItem("Shizuku"),
                        DropdownItem("Dhizuku"),
                    ),
                    selectedIndex = method.ordinal,
                    onSelectedIndexChange = { index ->
                        onAction(AgentSystemEnhanceAction.SelectPrivilege(PrivilegeMethod.entries[index]))
                    },
                )
                if (shellActive) {
                    BasicComponent(
                        title = stringResource(R.string.capability_shell_limit_title),
                        summary = stringResource(R.string.capability_shell_unavailable),
                        onClick = { showLimit = true },
                    )
                }
                BasicComponent(
                    title = "Root",
                    summary = capabilities.root.description(context),
                    endActions = {
                        TextButton(
                            text = rootButtonText,
                            enabled = !capabilities.root.isChecking,
                            minWidth = 0.dp,
                            minHeight = 32.dp,
                            insideMargin = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            onClick = onRootAction,
                        )
                    },
                )
                BasicComponent(
                    title = stringResource(R.string.capability_xposed_service),
                    summary = stringResource(
                        if (capabilities.xposedConnected) R.string.capability_xposed_connected
                        else R.string.capability_xposed_disconnected,
                    ),
                )
            }
        }
        item(key = "framework-help") {
            Card(
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 12.dp),
            ) {
                BasicComponent(
                    title = stringResource(R.string.capability_xposed_help),
                    summary = stringResource(R.string.capability_xposed_help_summary),
                )
            }
        }
        item(key = "root-features") {
            SmallTitle(stringResource(R.string.capability_root_features))
            Card(
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 12.dp),
            ) {
                BasicComponent(
                    title = stringResource(R.string.capability_root_device),
                    summary = stringResource(R.string.capability_root_device_summary),
                )
                BasicComponent(
                    title = stringResource(R.string.capability_root_data),
                    summary = stringResource(R.string.capability_root_data_summary),
                )
                BasicComponent(
                    title = stringResource(R.string.capability_root_linux),
                    summary = stringResource(R.string.capability_root_linux_summary),
                )
            }
        }
        item(key = "hook-features") {
            SmallTitle(stringResource(R.string.capability_system_features))
            Card(
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 12.dp),
            ) {
                BasicComponent(
                    title = stringResource(R.string.capability_hook_google),
                    summary = stringResource(R.string.capability_hook_google_summary),
                )
                BasicComponent(
                    title = stringResource(R.string.capability_hook_accessibility),
                    summary = stringResource(R.string.capability_hook_accessibility_summary),
                )
            }
        }
    }
}
