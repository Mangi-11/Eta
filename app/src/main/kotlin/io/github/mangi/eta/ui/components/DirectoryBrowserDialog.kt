package io.github.mangi.eta.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.terminal.TerminalDirectoryBrowser
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassTextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Folder
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 目录浏览弹窗的快捷入口，例如工作区、共享文件夹或手机存储。 */
internal data class DirectoryShortcut(val label: String, val path: String)

/**
 * 应用内目录选择弹窗：逐级浏览子目录，可直接输入路径跳转，确认当前所在目录。
 * 目录列举由调用方提供，以便按目标环境（Linux 或 Android）解释路径。
 */
@Composable
internal fun DirectoryBrowserDialog(
    show: Boolean,
    title: String,
    initialPath: String,
    shortcuts: List<DirectoryShortcut>,
    list: suspend (String) -> TerminalDirectoryBrowser.Listing,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
    extraAction: (@Composable () -> Unit)? = null,
) {
    GlassDialog(
        show = show,
        backdrop = currentGlassOverlayBackdrop(),
        title = title,
        onDismissRequest = onDismiss,
    ) {
        // 每次打开都从调用方给定的位置重新开始，不沿用上次关闭时的浏览状态。
        key(show, initialPath) {
            DirectoryBrowserBody(
                initialPath = initialPath,
                shortcuts = shortcuts,
                list = list,
                onDismiss = onDismiss,
                onSelect = onSelect,
                extraAction = extraAction,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DirectoryBrowserBody(
    initialPath: String,
    shortcuts: List<DirectoryShortcut>,
    list: suspend (String) -> TerminalDirectoryBrowser.Listing,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
    extraAction: (@Composable () -> Unit)?,
) {
    val start = remember(initialPath) { TerminalDirectoryBrowser.normalizeDirectory(initialPath) ?: "/" }
    var path by remember { mutableStateOf(start) }
    val pathInput = rememberTextFieldState(start)
    var listing by remember { mutableStateOf<TerminalDirectoryBrowser.Listing?>(null) }

    fun navigateTo(target: String) {
        val normalized = TerminalDirectoryBrowser.normalizeDirectory(target) ?: return
        path = normalized
        pathInput.setTextAndPlaceCursorAtEnd(normalized)
    }

    LaunchedEffect(path) {
        listing = null
        listing = list(path)
    }

    val colors = MiuixTheme.colorScheme
    val current = listing
    Column {
        GlassTextField(
            state = pathInput,
            lineLimits = TextFieldLineLimits.SingleLine,
            label = stringResource(R.string.shared_folders_path_label),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
            onKeyboardAction = { navigateTo(pathInput.text.toString()) },
            textStyle = MiuixTheme.textStyles.main.copy(fontFamily = EtaMonospace),
            modifier = Modifier.fillMaxWidth(),
        )
        if (shortcuts.isNotEmpty() || extraAction != null) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(top = 8.dp),
            ) {
                shortcuts.forEach { shortcut ->
                    ChoiceChip(
                        text = shortcut.label,
                        selected = path == shortcut.path,
                        onClick = { navigateTo(shortcut.path) },
                    )
                }
                extraAction?.invoke()
            }
        }
        if (current is TerminalDirectoryBrowser.Listing.Failure) {
            Text(
                text = stringResource(current.reason.messageRes()),
                style = MiuixTheme.textStyles.footnote1,
                color = colors.error,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 280.dp)
                .padding(top = 8.dp),
        ) {
            TerminalDirectoryBrowser.parentOf(path)?.let { parent ->
                item(key = "..") { DirectoryRow(label = "../", onClick = { navigateTo(parent) }) }
            }
            when (current) {
                null -> item(key = "loading") {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        InfiniteProgressIndicator(size = 20.dp)
                    }
                }
                is TerminalDirectoryBrowser.Listing.Failure -> Unit
                is TerminalDirectoryBrowser.Listing.Success -> if (current.directories.isEmpty()) {
                    item(key = "empty") {
                        Text(
                            text = stringResource(R.string.shared_folders_picker_no_subfolders),
                            style = MiuixTheme.textStyles.footnote1,
                            color = colors.onSurfaceVariantSummary,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 12.dp),
                        )
                    }
                } else {
                    items(current.directories, key = { it }) { name ->
                        DirectoryRow(label = name, onClick = { navigateTo(path.trimEnd('/') + "/" + name) })
                    }
                }
            }
        }
        DialogActions(
            confirmText = stringResource(R.string.directory_browser_select),
            onCancel = onDismiss,
            onConfirm = { onSelect(path) },
            confirmEnabled = current is TerminalDirectoryBrowser.Listing.Success,
            modifier = Modifier.padding(top = 12.dp),
        )
    }
}

@Composable
private fun DirectoryRow(label: String, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 6.dp),
    ) {
        Icon(
            painter = rememberSymbolPainter(MiuixIcons.Symbol.Folder),
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = MiuixTheme.colorScheme.primary,
        )
        Text(
            text = label,
            style = MiuixTheme.textStyles.body2.copy(fontFamily = EtaMonospace),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun TerminalDirectoryBrowser.Reason.messageRes(): Int = when (this) {
    TerminalDirectoryBrowser.Reason.LINUX_NOT_READY -> R.string.directory_browser_linux_not_ready
    TerminalDirectoryBrowser.Reason.ROOT_REQUIRED -> R.string.directory_browser_root_required
    TerminalDirectoryBrowser.Reason.UNREADABLE -> R.string.shared_folders_browse_unavailable
}
