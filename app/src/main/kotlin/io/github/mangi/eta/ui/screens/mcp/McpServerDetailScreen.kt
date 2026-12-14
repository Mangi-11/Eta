package io.github.mangi.eta.ui.screens.mcp

import android.widget.Toast
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.mcp.McpOAuthClientOverrides
import io.github.mangi.eta.agent.mcp.McpOAuthManager
import io.github.mangi.eta.agent.mcp.McpRunSnapshot
import io.github.mangi.eta.agent.mcp.McpServerManager
import io.github.mangi.eta.agent.runtime.AgentRunCancelledException
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.data.model.McpAuthorizationType
import io.github.mangi.eta.data.model.McpDiscoveryTruncation
import io.github.mangi.eta.data.model.McpOAuthCredential
import io.github.mangi.eta.data.model.McpToolDefinition
import io.github.mangi.eta.data.repository.McpServerRepository
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.FooterHint
import io.github.mangi.eta.ui.components.GlassSpinnerPreference
import io.github.mangi.eta.ui.components.ListEmptyState
import io.github.mangi.eta.ui.components.PreferenceGroupItem
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.SecretVisibilityToggleButton
import io.github.mangi.eta.ui.components.SecureTextField
import io.github.mangi.eta.ui.components.TopBarActionButton
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.glassOverlayTextFieldColors
import io.github.mangi.eta.ui.markdown.MarkdownTone
import io.github.mangi.eta.ui.markdown.StaticMarkdown
import io.github.mangi.eta.ui.screens.tools.GroupBatchTogglePill
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.BasicComponentDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.CollapseList
import top.yukonga.miuix.kmp.icon.symbol.ExpandList
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun McpServerDetailScreen(
    serverId: String,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val servers by McpServerRepository.serversFlow().collectAsStateWithLifecycle(initialValue = emptyList())
    val server = servers.firstOrNull { it.id == serverId }
    var working by remember { mutableStateOf(false) }
    var authorizing by remember { mutableStateOf(false) }
    var pendingAuthUrl by remember { mutableStateOf<String?>(null) }
    var oauthStatusError by remember { mutableStateOf<String?>(null) }
    var authController by remember { mutableStateOf<AgentRunController?>(null) }
    var oauthCredential by remember(serverId) { mutableStateOf<McpOAuthCredential?>(null) }
    var oauthRefreshTick by remember { mutableStateOf(0) }
    var showDelete by remember { mutableStateOf(false) }
    var showToken by remember { mutableStateOf(false) }
    var showOAuthOptions by remember { mutableStateOf(false) }
    val tokenState = remember { TextFieldState() }
    val oauthClientIdState = remember { TextFieldState() }
    val oauthClientSecretState = remember { TextFieldState() }
    val oauthScopeState = remember { TextFieldState() }

    DisposableEffect(Unit) {
        onDispose { authController?.cancel() }
    }

    LaunchedEffect(server?.id, server?.authorizationType, oauthRefreshTick) {
        val current = server
        oauthCredential = if (current != null && current.authorizationType == McpAuthorizationType.OAUTH) {
            withContext(Dispatchers.IO) { McpServerRepository.oauthCredential(current.id) }
        } else {
            null
        }
    }

    var optimisticServerEnabled by remember(server?.id, server?.enabled) {
        mutableStateOf(server?.enabled ?: true)
    }
    var optimisticEnabledTools by remember(server?.id, server?.enabledToolNames) {
        mutableStateOf(server?.enabledToolNames.orEmpty())
    }

    val onToggleServerEnabled: (Boolean) -> Unit = { enabled ->
        val current = server
        if (current != null) {
            val previous = optimisticServerEnabled
            optimisticServerEnabled = enabled
            scope.launch {
                runCatching {
                    withContext(Dispatchers.IO) {
                        McpServerRepository.update(current.copy(enabled = enabled))
                    }
                }.onFailure { failure ->
                    optimisticServerEnabled = previous
                    Toast.makeText(
                        context,
                        failure.message ?: resources.getString(R.string.settings_write_failed),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }

    val onToggleTool: (McpToolDefinition, Boolean) -> Unit = { tool, enabled ->
        val previous = optimisticEnabledTools
        optimisticEnabledTools = previous.toMutableSet().apply {
            if (enabled) add(tool.name) else remove(tool.name)
        }
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    McpServerRepository.setToolEnabled(serverId, tool.name, enabled)
                }
            }.onFailure { failure ->
                optimisticEnabledTools = previous
                Toast.makeText(
                    context,
                    failure.message ?: resources.getString(R.string.settings_write_failed),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    val onToggleAllTools: (Boolean) -> Unit = { enabled ->
        val current = server
        if (current != null) {
            val previous = optimisticEnabledTools
            optimisticEnabledTools = if (enabled) {
                current.tools.mapTo(linkedSetOf()) { it.name }
            } else {
                emptySet()
            }
            scope.launch {
                runCatching {
                    withContext(Dispatchers.IO) {
                        McpServerRepository.setAllToolsEnabled(serverId, enabled)
                    }
                }.onFailure { failure ->
                    optimisticEnabledTools = previous
                    Toast.makeText(
                        context,
                        failure.message ?: resources.getString(R.string.settings_write_failed),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }

    val onRefresh: () -> Unit = {
        scope.launch {
            working = true
            val result = withContext(Dispatchers.IO) {
                runCatching { McpServerManager.refresh(serverId) }
            }
            working = false
            oauthRefreshTick++
            Toast.makeText(
                context,
                result.fold(
                    onSuccess = {
                        val messageRes = if (it.toolsTruncationReason != null) {
                            R.string.mcp_refreshed_truncated
                        } else {
                            R.string.mcp_refreshed
                        }
                        resources.getString(messageRes, it.tools.size)
                    },
                    onFailure = { it.message ?: resources.getString(R.string.mcp_refresh_failed) },
                ),
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    val cancelOAuth: () -> Unit = {
        authController?.cancel()
        authController = null
        pendingAuthUrl = null
        authorizing = false
    }

    val onAuthorizeOAuth: () -> Unit = {
        val current = server
        if (current != null && !working && !authorizing) {
            scope.launch {
                authorizing = true
                pendingAuthUrl = null
                oauthStatusError = null
                val controller = AgentRunController()
                authController = controller
                val overrides = McpOAuthClientOverrides(
                    clientId = oauthCredential?.customClientId.orEmpty(),
                    clientSecret = oauthCredential?.customClientSecret.orEmpty(),
                    scope = oauthCredential?.customScope.orEmpty(),
                )
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val credential = McpOAuthManager.authorize(
                            serverUrl = current.url,
                            overrides = overrides,
                            controller = controller,
                        ) { authUrl ->
                            scope.launch {
                                if (!controller.isCancelled) {
                                    pendingAuthUrl = authUrl
                                    openMcpOAuthBrowser(context, authUrl)?.let { browserErr ->
                                        oauthStatusError = browserErr
                                    }
                                }
                            }
                        }
                        controller.throwIfCancelled()
                        val discovered = McpServerManager.discover(
                            current.copy(authorizationType = McpAuthorizationType.OAUTH),
                            credential.accessToken,
                        )
                        McpServerRepository.update(discovered, oauthCredential = credential)
                        discovered to credential
                    }
                }
                if (authController === controller) authController = null
                authorizing = false
                pendingAuthUrl = null
                result.onSuccess { (discovered, credential) ->
                    oauthCredential = credential
                    oauthStatusError = null
                    Toast.makeText(
                        context,
                        resources.getString(R.string.mcp_oauth_authorized_toast, discovered.tools.size),
                        Toast.LENGTH_SHORT,
                    ).show()
                }.onFailure { failure ->
                    if (failure !is AgentRunCancelledException) {
                        oauthStatusError = failure.message ?: resources.getString(R.string.mcp_connection_failed)
                    }
                }
            }
        }
    }

    val onClearOAuth: () -> Unit = {
        val current = server
        if (current != null && !working && !authorizing) {
            scope.launch {
                working = true
                val existing = oauthCredential
                val cleared = existing?.withoutTokens(needsReauth = false)
                withContext(Dispatchers.IO) {
                    if (cleared != null && (cleared.customClientId.isNotBlank() || cleared.customScope.isNotBlank())) {
                        McpServerRepository.saveOAuthCredential(current.id, cleared)
                    } else {
                        McpServerRepository.clearOAuthCredential(current.id)
                    }
                    McpOAuthManager.revokeBestEffort(existing)
                }
                oauthCredential = cleared?.takeIf { it.customClientId.isNotBlank() || it.customScope.isNotBlank() }
                oauthStatusError = null
                working = false
                Toast.makeText(context, resources.getString(R.string.mcp_oauth_cleared_toast), Toast.LENGTH_SHORT).show()
            }
        }
    }

    val onSwitchAuthMode: (String) -> Unit = { targetMode ->
        val current = server
        if (current != null && targetMode != current.authorizationType && !working && !authorizing) {
            when (targetMode) {
                McpAuthorizationType.BEARER -> {
                    tokenState.clearText()
                    showToken = true
                }
                McpAuthorizationType.NONE -> {
                    scope.launch {
                        val oldOAuth = oauthCredential
                        withContext(Dispatchers.IO) {
                            McpServerRepository.update(current.copy(authorizationType = McpAuthorizationType.NONE))
                            McpOAuthManager.revokeBestEffort(oldOAuth)
                        }
                        oauthCredential = null
                        oauthStatusError = null
                    }
                }
                McpAuthorizationType.OAUTH -> {
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            McpServerRepository.update(current.copy(authorizationType = McpAuthorizationType.OAUTH))
                        }
                        oauthStatusError = null
                        oauthRefreshTick++
                    }
                }
            }
        }
    }

    val saveToken: () -> Unit = {
        server?.let { current ->
            val token = tokenState.text.toString()
            val oldOAuth = oauthCredential
            scope.launch(Dispatchers.IO) {
                McpServerRepository.update(
                    current.copy(
                        authorizationType = if (token.isBlank()) {
                            McpAuthorizationType.NONE
                        } else {
                            McpAuthorizationType.BEARER
                        },
                    ),
                    bearerToken = token,
                )
                McpOAuthManager.revokeBestEffort(oldOAuth)
            }
            tokenState.clearText()
            showToken = false
        }
    }

    val openOAuthOptions: () -> Unit = {
        val current = oauthCredential
        oauthClientIdState.edit { replace(0, length, current?.customClientId.orEmpty()) }
        oauthClientSecretState.edit { replace(0, length, current?.customClientSecret.orEmpty()) }
        oauthScopeState.edit { replace(0, length, current?.customScope.orEmpty()) }
        showOAuthOptions = true
    }

    val saveOAuthOptions: () -> Unit = {
        val current = server
        if (current != null) {
            val updated = (oauthCredential ?: McpOAuthCredential()).copy(
                customClientId = oauthClientIdState.text.toString().trim(),
                customClientSecret = oauthClientSecretState.text.toString().trim(),
                customScope = oauthScopeState.text.toString().trim(),
            )
            scope.launch {
                withContext(Dispatchers.IO) {
                    McpServerRepository.saveOAuthCredential(current.id, updated)
                }
                oauthCredential = updated
                showOAuthOptions = false
            }
        }
    }

    ScaffoldPage(
        title = server?.name ?: stringResource(R.string.route_mcp_server_detail),
        onBack = onBack,
        actions = {
            TopBarActionButton(
                icon = MiuixIcons.Symbol.Refresh,
                contentDescription = stringResource(R.string.mcp_refresh_tools),
                enabled = server != null && !working && !authorizing,
                onClick = onRefresh,
            )
        },
        overlay = {
            val overlayBackdrop = currentGlassOverlayBackdrop()
            GlassDialog(
                show = showToken,
                backdrop = overlayBackdrop,
                title = stringResource(R.string.mcp_update_token),
                summary = stringResource(R.string.mcp_update_token_summary),
                onDismissRequest = { showToken = false },
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    var bearerVisible by remember(showToken) { mutableStateOf(false) }
                    SecureTextField(
                        state = tokenState,
                        label = stringResource(R.string.mcp_bearer_token),
                        colors = glassOverlayTextFieldColors(),
                        visible = bearerVisible,
                        trailingIcon = {
                            SecretVisibilityToggleButton(
                                visible = bearerVisible,
                                onToggle = { bearerVisible = !bearerVisible },
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    DialogActions(
                        confirmText = stringResource(R.string.action_save),
                        onCancel = { showToken = false },
                        onConfirm = saveToken,
                    )
                }
            }

            McpOAuthOptionsDialog(
                show = showOAuthOptions,
                backdrop = overlayBackdrop,
                clientIdState = oauthClientIdState,
                clientSecretState = oauthClientSecretState,
                scopeState = oauthScopeState,
                onDismiss = { showOAuthOptions = false },
                onSave = saveOAuthOptions,
            )

            GlassDialog(
                show = showDelete,
                backdrop = overlayBackdrop,
                title = stringResource(R.string.mcp_delete_server),
                summary = stringResource(R.string.mcp_delete_confirm, server?.name.orEmpty()),
                onDismissRequest = { showDelete = false },
            ) {
                DialogActions(
                    confirmText = stringResource(R.string.ui_delete_3755f5),
                    destructive = true,
                    onCancel = { showDelete = false },
                    onConfirm = {
                        val oldOAuth = oauthCredential
                        cancelOAuth()
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                McpServerRepository.delete(serverId)
                                McpOAuthManager.revokeBestEffort(oldOAuth)
                            }
                            onBack()
                        }
                    },
                )
            }
        },
    ) {
        if (server == null) {
            item(key = "missing") {
                ListEmptyState(title = stringResource(R.string.mcp_server_missing))
            }
            return@ScaffoldPage
        }
        item(key = "server") {
            val authModes = listOf(
                McpAuthorizationType.NONE,
                McpAuthorizationType.BEARER,
                McpAuthorizationType.OAUTH,
            )
            val authLabels = listOf(
                DropdownItem(text = stringResource(R.string.mcp_auth_mode_none)),
                DropdownItem(text = stringResource(R.string.mcp_auth_mode_bearer)),
                DropdownItem(text = stringResource(R.string.mcp_auth_mode_oauth)),
            )
            val selectedAuthIndex = authModes.indexOf(server.authorizationType).coerceAtLeast(0)
            SmallTitle(stringResource(R.string.mcp_server_settings))
            Card(
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 12.dp),
            ) {
                SwitchPreference(
                    title = stringResource(R.string.mcp_enable_server),
                    summary = server.url,
                    checked = optimisticServerEnabled,
                    onCheckedChange = onToggleServerEnabled,
                )
                GlassSpinnerPreference(
                    title = stringResource(R.string.mcp_auth_method),
                    items = authLabels,
                    selectedIndex = selectedAuthIndex,
                    enabled = !working && !authorizing,
                    onSelectedIndexChange = { index ->
                        authModes.getOrNull(index)?.let(onSwitchAuthMode)
                    },
                )
                when (server.authorizationType) {
                    McpAuthorizationType.BEARER -> {
                        ArrowPreference(
                            title = stringResource(R.string.mcp_update_token),
                            summary = stringResource(R.string.mcp_token_configured),
                            onClick = { showToken = true },
                        )
                    }
                    McpAuthorizationType.OAUTH -> {
                        McpOAuthAccountControls(
                            credential = oauthCredential,
                            authorizing = authorizing,
                            pendingAuthUrl = pendingAuthUrl,
                            statusError = oauthStatusError,
                            enabled = !working,
                            onAuthorize = onAuthorizeOAuth,
                            onClear = onClearOAuth,
                            onOpenBrowser = {
                                pendingAuthUrl?.let { url ->
                                    oauthStatusError = openMcpOAuthBrowser(context, url)
                                }
                            },
                            onCancel = cancelOAuth,
                        )
                        ArrowPreference(
                            title = stringResource(R.string.mcp_oauth_advanced_options),
                            summary = oauthCredential?.customClientId?.takeIf(String::isNotBlank)
                                ?: stringResource(R.string.mcp_oauth_advanced_summary),
                            enabled = !working && !authorizing,
                            onClick = openOAuthOptions,
                        )
                    }
                }
            }
        }

        val enabledCount = server.tools.count { it.name in optimisticEnabledTools }
        val activeRunTools = servers.sumOf { entry ->
            when {
                entry.id == server.id -> if (optimisticServerEnabled) enabledCount else 0
                entry.enabled -> entry.activeTools.size
                else -> 0
            }
        }
        val allEnabled = server.tools.isNotEmpty() && enabledCount == server.tools.size
        item(key = "tools-header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    SmallTitle(
                        stringResource(
                            R.string.ui_misc_mcp_tools_enabled_header,
                            stringResource(R.string.mcp_tools_count, server.tools.size),
                            enabledCount,
                        ),
                    )
                }
                if (server.tools.isNotEmpty()) {
                    GroupBatchTogglePill(
                        allEnabled = allEnabled,
                        onToggleAll = { onToggleAllTools(!allEnabled) },
                    )
                }
            }
            if (activeRunTools > McpRunSnapshot.DIRECT_TOOL_LIMIT) {
                FooterHint(
                    text = stringResource(
                        R.string.mcp_catalog_mode_hint,
                        activeRunTools,
                        McpRunSnapshot.DIRECT_TOOL_LIMIT,
                    ),
                )
            }
        }

        server.toolsTruncationReason?.let { reason ->
            item(key = "tools-truncated") {
                Card(
                    modifier = Modifier
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 12.dp),
                ) {
                    BasicComponent(
                        title = stringResource(R.string.mcp_tools_truncated_title, server.tools.size),
                        titleColor = BasicComponentDefaults.titleColor(color = MiuixTheme.colorScheme.error),
                        summary = stringResource(reason.summaryRes()),
                    )
                }
            }
        }

        if (server.tools.isEmpty()) {
            item(key = "tools-empty") {
                Card(
                    modifier = Modifier
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 12.dp),
                ) {
                    ListEmptyState(
                        title = stringResource(R.string.mcp_no_tools),
                        summary = stringResource(R.string.mcp_refresh_tools_hint),
                        icon = MiuixIcons.Symbol.Refresh,
                    )
                }
            }
        } else {
            itemsIndexed(
                items = server.tools,
                key = { _, tool -> "mcp-tool-${tool.name}" },
            ) { index, tool ->
                PreferenceGroupItem(
                    isFirst = index == 0,
                    isLast = index == server.tools.lastIndex,
                ) {
                    McpToolSwitchRow(
                        tool = tool,
                        checked = tool.name in optimisticEnabledTools,
                        onCheckedChange = { enabled -> onToggleTool(tool, enabled) },
                    )
                }
            }
        }

        item(key = "delete") {
            Card(
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .padding(top = 4.dp, bottom = 12.dp),
            ) {
                BasicComponent(
                    title = stringResource(R.string.mcp_delete_server),
                    titleColor = BasicComponentDefaults.titleColor(color = MiuixTheme.colorScheme.error),
                    summary = stringResource(R.string.mcp_delete_server_summary),
                    onClick = { showDelete = true },
                )
            }
        }
    }
}

/**
 * MCP 单个工具行：
 * - 顶行左侧展示工具名称，右侧固定放置开关（展开长说明时开关仍保持在顶行右侧，绝不被长文挤到底部）；
 * - 说明默认折叠为 1～2 行紧凑摘要，长说明提供「展开 / 收起」并按 Markdown 排版展示全文。
 */
@Composable
private fun McpToolSwitchRow(
    tool: McpToolDefinition,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val displayTitle = tool.title.ifBlank { tool.name }
    val showRawName = tool.title.isNotBlank() && tool.title != tool.name
    val fallbackSummary = if (tool.readOnlyHint == true) {
        stringResource(R.string.mcp_read_only_tool)
    } else {
        stringResource(R.string.mcp_may_modify_data)
    }
    val rawDescription = tool.description.trim()
    val collapsedPreview = remember(rawDescription, fallbackSummary) {
        if (rawDescription.isBlank()) fallbackSummary else collapseDescriptionPreview(rawDescription)
    }
    val isInherentlyMultiLine = remember(rawDescription) {
        rawDescription.count { it == '\n' } >= 2 || rawDescription.length > 90
    }
    var hasVisualOverflow by remember(collapsedPreview) { mutableStateOf(false) }
    var expanded by rememberSaveable(tool.name) { mutableStateOf(false) }
    val canExpand = rawDescription.isNotBlank() && (isInherentlyMultiLine || hasVisualOverflow || expanded)

    val headerInteraction = remember { MutableInteractionSource() }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize()
            .padding(horizontal = 16.dp, vertical = 13.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(
                    value = checked,
                    interactionSource = headerInteraction,
                    indication = null,
                    enabled = true,
                    role = Role.Switch,
                    onValueChange = onCheckedChange,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = displayTitle,
                    fontSize = MiuixTheme.textStyles.headline1.fontSize,
                    fontWeight = FontWeight.Medium,
                    color = MiuixTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (showRawName) {
                    val summaryColor = MiuixTheme.colorScheme.onSurfaceVariantSummary
                    Text(
                        text = tool.name,
                        style = MiuixTheme.textStyles.footnote1,
                        color = summaryColor.copy(alpha = summaryColor.alpha * 0.8f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
            )
        }

        Spacer(Modifier.height(4.dp))

        if (!expanded) {
            Text(
                text = collapsedPreview,
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { result ->
                    if (result.hasVisualOverflow != hasVisualOverflow) {
                        hasVisualOverflow = result.hasVisualOverflow
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (canExpand) {
                            Modifier.clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { expanded = true }
                        } else {
                            Modifier
                        },
                    ),
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.04f))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                StaticMarkdown(
                    content = rawDescription,
                    tone = MarkdownTone.Thinking,
                )
            }
        }

        if (canExpand) {
            Row(
                modifier = Modifier
                    .padding(top = 4.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(role = Role.Button) { expanded = !expanded }
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = stringResource(
                        if (expanded) R.string.ui_misc_collapse_description else R.string.ui_misc_expand_description,
                    ),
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
        }
    }
}

/**
 * 将可能带大量换行、标题井号与列表前缀的 MCP 工具原始说明收敛为紧凑的折叠态预览文本。
 */
internal fun collapseDescriptionPreview(raw: String): String =
    raw.lineSequence()
        .map { line ->
            line.trim()
                .removePrefix("### ")
                .removePrefix("## ")
                .removePrefix("# ")
                .removePrefix("- ")
                .removePrefix("* ")
                .trim()
        }
        .filter { it.isNotEmpty() }
        .joinToString(" · ")

private fun McpDiscoveryTruncation.summaryRes(): Int = when (this) {
    McpDiscoveryTruncation.TOOL_LIMIT -> R.string.mcp_tools_truncated_tool_limit
    McpDiscoveryTruncation.PAGE_LIMIT -> R.string.mcp_tools_truncated_page_limit
    McpDiscoveryTruncation.SIZE_LIMIT -> R.string.mcp_tools_truncated_size_limit
    McpDiscoveryTruncation.CURSOR_LOOP -> R.string.mcp_tools_truncated_cursor_loop
}
