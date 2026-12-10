package io.github.mangi.eta.ui.screens.enhance

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.ui.state.description
import io.github.mangi.eta.ui.state.rememberDeviceCapabilities
import io.github.mangi.eta.ui.components.FooterHint
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.model.AgentSystemEnhanceAction
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.TextButton

@Composable
fun SystemEnhanceScreen(
    onAction: (AgentSystemEnhanceAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val capabilities = rememberDeviceCapabilities()
    val canRequestRoot = capabilities.root.suPresent && !capabilities.root.isGranted
    val rootButtonText = stringResource(
        if (canRequestRoot) R.string.capability_root_request else R.string.capability_root_refresh,
    )
    val onRootAction: () -> Unit = {
        onAction(
            if (canRequestRoot) AgentSystemEnhanceAction.RequestRoot else AgentSystemEnhanceAction.RefreshRoot,
        )
    }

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
                    title = stringResource(R.string.capability_hook_breeno_memory),
                    summary = stringResource(R.string.capability_hook_breeno_memory_summary),
                )
                BasicComponent(
                    title = stringResource(R.string.capability_hook_accessibility),
                    summary = stringResource(R.string.capability_hook_accessibility_summary),
                )
                BasicComponent(
                    title = stringResource(R.string.capability_hook_virtual_display),
                    summary = stringResource(R.string.capability_hook_virtual_display_summary),
                )
            }
            FooterHint(
                text = stringResource(R.string.capability_xposed_help_summary),
                modifier = Modifier.padding(horizontal = 12.dp),
            )
        }
    }
}
