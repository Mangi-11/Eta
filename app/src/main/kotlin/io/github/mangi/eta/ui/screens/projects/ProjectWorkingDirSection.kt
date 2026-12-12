package io.github.mangi.eta.ui.screens.projects

import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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
import io.github.mangi.eta.agent.terminal.TerminalDirectoryBrowser
import io.github.mangi.eta.agent.terminal.TerminalEnvironment
import io.github.mangi.eta.agent.terminal.TerminalExecutionContext
import io.github.mangi.eta.agent.terminal.TerminalRuntime
import io.github.mangi.eta.agent.terminal.androidPathOf
import io.github.mangi.eta.agent.terminal.isLinux
import io.github.mangi.eta.agent.terminal.isLinuxPrivatePath
import io.github.mangi.eta.agent.terminal.linux.SharedFolderMount
import io.github.mangi.eta.agent.terminal.linux.SharedFolderMounts
import io.github.mangi.eta.agent.terminal.linuxPathOf
import io.github.mangi.eta.data.repository.ProjectRepository
import io.github.mangi.eta.ui.components.ChoiceChip
import io.github.mangi.eta.ui.components.DirectoryBrowserDialog
import io.github.mangi.eta.ui.components.DirectoryShortcut
import io.github.mangi.eta.ui.components.EtaMonospace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassTextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.AddFolder
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.Folder
import top.yukonga.miuix.kmp.icon.symbol.Remove2
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal enum class WorkingDirChoice {
    None,
    Linux,
    Android,
}

/**
 * 项目工作目录：Linux 目录优先（代码、Git 与构建都在 Linux 中进行），Android 目录用于手机存储等宿主文件夹。
 * 两侧都实时显示另一环境中的对应路径；Android 目录在 Linux 中不可见时可就地添加为共享文件夹。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProjectWorkingDirSection(
    expanded: Boolean,
    choice: WorkingDirChoice,
    projectName: String,
    linuxPathState: TextFieldState,
    androidPathState: TextFieldState,
    onExpandedChange: (Boolean) -> Unit,
    onChoiceChange: (WorkingDirChoice) -> Unit,
    onEdited: () -> Unit,
) {
    val context = LocalContext.current
    var executionContext by remember { mutableStateOf(TerminalExecutionContext.capture(context)) }
    val browser = remember(executionContext) { TerminalDirectoryBrowser(executionContext) }
    DisposableEffect(browser) { onDispose { browser.close() } }
    var browsing by remember { mutableStateOf<TerminalEnvironment?>(null) }
    var mountError by remember { mutableStateOf<String?>(null) }

    val colors = MiuixTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val subtleBg = if (isDark) colors.surfaceContainerHigh.copy(alpha = 0.7f) else colors.surfaceContainer

    fun selectLinux() {
        onChoiceChange(WorkingDirChoice.Linux)
        if (linuxPathState.text.isBlank()) {
            linuxPathState.setTextAndPlaceCursorAtEnd(
                "${TerminalRuntime.LINUX_WORKSPACE_PATH}/${ProjectRepository.suggestWorkspaceSlug(projectName)}",
            )
        }
        onEdited()
    }

    val folderPickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let(::resolveTreeUriToLocalPath)?.let { resolved ->
            androidPathState.setTextAndPlaceCursorAtEnd(resolved)
            onEdited()
        }
    }

    if (!expanded) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .squircleSurface(color = subtleBg, cornerRadius = 14.dp)
                .clip(RoundedCornerShape(14.dp))
                .clickable(role = Role.Button) {
                    onExpandedChange(true)
                    if (choice == WorkingDirChoice.None) {
                        if (executionContext.linuxReady) selectLinux() else onChoiceChange(WorkingDirChoice.Android)
                    }
                }
                .padding(horizontal = 14.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = rememberSymbolPainter(MiuixIcons.Symbol.AddFolder),
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = colors.onSurfaceVariantSummary,
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = stringResource(R.string.project_working_dir_add),
                style = MiuixTheme.textStyles.body1.copy(fontSize = 15.sp),
                color = colors.onSurfaceVariantSummary,
                modifier = Modifier.weight(1f),
            )
            Icon(
                painter = rememberSymbolPainter(MiuixIcons.Symbol.ChevronForward),
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = colors.onSurfaceVariantSummary.copy(alpha = 0.6f),
            )
        }
        Text(
            text = stringResource(R.string.project_working_dir_hint),
            style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.sp, lineHeight = 17.sp),
            color = colors.onSurfaceVariantSummary.copy(alpha = 0.82f),
            modifier = Modifier.padding(horizontal = 2.dp),
        )
        return
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .squircleSurface(color = subtleBg, cornerRadius = 16.dp)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(if (isDark) colors.surface.copy(alpha = 0.55f) else Color.Black.copy(alpha = 0.045f))
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            DirectoryModeSegment(
                label = stringResource(R.string.project_working_dir_linux),
                selected = choice == WorkingDirChoice.Linux,
                onClick = ::selectLinux,
                modifier = Modifier.weight(1f),
            )
            DirectoryModeSegment(
                label = stringResource(R.string.project_working_dir_android),
                selected = choice == WorkingDirChoice.Android,
                onClick = {
                    onChoiceChange(WorkingDirChoice.Android)
                    onEdited()
                },
                modifier = Modifier.weight(1f),
            )
        }

        when (choice) {
            WorkingDirChoice.None -> Unit
            WorkingDirChoice.Linux -> {
                PathField(
                    state = linuxPathState,
                    placeholder = stringResource(R.string.project_working_dir_linux_placeholder),
                    browseDescription = stringResource(R.string.project_working_dir_browse_linux),
                    onBrowse = { browsing = executionContext.linuxEnvironment },
                )
                val linuxPath = ProjectRepository.normalizeLinuxPath(linuxPathState.text.toString())
                val androidMapped = linuxPath?.let(executionContext::androidPathOf)
                when {
                    linuxPath == null -> Unit
                    executionContext.isLinuxPrivatePath(linuxPath) ->
                        PreviewText(stringResource(R.string.project_working_dir_linux_only))
                    androidMapped != null ->
                        PreviewText(stringResource(R.string.project_working_dir_android_preview, androidMapped), highlighted = true)
                }
                PreviewText(stringResource(R.string.project_working_dir_create_hint))
                if (!executionContext.linuxReady) {
                    PreviewText(stringResource(R.string.project_working_dir_linux_not_ready), warning = true)
                }
            }
            WorkingDirChoice.Android -> {
                PathField(
                    state = androidPathState,
                    placeholder = stringResource(R.string.project_working_dir_android_placeholder),
                    browseDescription = stringResource(R.string.project_working_dir_browse_android),
                    onBrowse = { browsing = TerminalEnvironment.ANDROID },
                )
                val androidRaw = androidPathState.text.toString().trim()
                val androidPath = SharedFolderMounts.normalizeSourcePath(androidRaw)
                val linuxMapped = androidPath?.let(executionContext::linuxPathOf)
                when {
                    androidRaw.isEmpty() -> PreviewText(stringResource(R.string.project_working_dir_android_example))
                    linuxMapped != null ->
                        PreviewText(stringResource(R.string.project_working_dir_linux_preview, linuxMapped), highlighted = true)
                    androidPath != null -> {
                        PreviewText(stringResource(R.string.project_working_dir_not_in_linux))
                        if (TerminalRuntime.rootAvailable || Environment.isExternalStorageManager()) {
                            ChoiceChip(
                                text = stringResource(R.string.project_working_dir_add_mount),
                                selected = false,
                                onClick = {
                                    mountError = addSharedFolder(context, androidPath)
                                    if (mountError == null) executionContext = TerminalExecutionContext.capture(context)
                                },
                            )
                        } else {
                            PreviewText(stringResource(R.string.project_working_dir_mount_permission_hint))
                        }
                    }
                }
                mountError?.let { PreviewText(it, warning = true) }
                if (executionContext.sharedMounts.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.project_working_dir_shared_mounts),
                        style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.sp),
                        color = colors.onSurfaceVariantSummary,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        executionContext.sharedMounts.forEach { mount: SharedFolderMount ->
                            ChoiceChip(
                                text = mount.name,
                                selected = androidPath == SharedFolderMounts.normalizeSourcePath(mount.sourcePath),
                                onClick = {
                                    androidPathState.setTextAndPlaceCursorAtEnd(mount.sourcePath)
                                    mountError = null
                                    onEdited()
                                },
                            )
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable(role = Role.Button) {
                    onChoiceChange(WorkingDirChoice.None)
                    onExpandedChange(false)
                    onEdited()
                }
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = rememberSymbolPainter(MiuixIcons.Symbol.Remove2),
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = colors.onSurfaceVariantSummary,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = stringResource(R.string.project_working_dir_clear),
                style = MiuixTheme.textStyles.footnote1.copy(fontSize = 13.sp),
                color = colors.onSurfaceVariantSummary,
            )
        }
    }

    val browsingEnvironment = browsing
    val linuxBrowsing = browsingEnvironment?.isLinux == true
    DirectoryBrowserDialog(
        show = browsingEnvironment != null,
        title = stringResource(
            if (linuxBrowsing) R.string.project_working_dir_browse_linux else R.string.project_working_dir_browse_android,
        ),
        initialPath = if (linuxBrowsing) {
            ProjectRepository.normalizeLinuxPath(linuxPathState.text.toString()) ?: TerminalRuntime.LINUX_WORKSPACE_PATH
        } else {
            SharedFolderMounts.normalizeSourcePath(androidPathState.text.toString())
                ?: executionContext.androidWorkspaceFor(executionContext.identityFor(TerminalEnvironment.ANDROID, TerminalRuntime.rootAvailable))
        },
        shortcuts = if (linuxBrowsing) linuxShortcuts(executionContext) else androidShortcuts(executionContext),
        list = { path ->
            val environment = browsingEnvironment ?: TerminalEnvironment.ANDROID
            withContext(Dispatchers.IO) { browser.list(environment, path) }
        },
        onDismiss = { browsing = null },
        onSelect = { path ->
            if (linuxBrowsing) linuxPathState.setTextAndPlaceCursorAtEnd(path) else androidPathState.setTextAndPlaceCursorAtEnd(path)
            browsing = null
            mountError = null
            onEdited()
        },
        extraAction = if (linuxBrowsing) {
            null
        } else {
            {
                ChoiceChip(
                    text = stringResource(R.string.directory_shortcut_system_picker),
                    selected = false,
                    onClick = {
                        browsing = null
                        folderPickerLauncher.launch(null)
                    },
                )
            }
        },
    )
}

@Composable
private fun linuxShortcuts(executionContext: TerminalExecutionContext): List<DirectoryShortcut> = buildList {
    add(DirectoryShortcut(stringResource(R.string.directory_shortcut_workspace), executionContext.linuxWorkspacePath))
    add(DirectoryShortcut(stringResource(R.string.directory_shortcut_home), LINUX_HOME))
    executionContext.sharedMounts.forEach { mount ->
        add(DirectoryShortcut(mount.name, "${SharedFolderMounts.LINUX_MOUNTS_ROOT}/${mount.name}"))
    }
    executionContext.linuxPathOf(SHARED_STORAGE)?.let { add(DirectoryShortcut(stringResource(R.string.directory_shortcut_storage), it)) }
    add(DirectoryShortcut(stringResource(R.string.directory_shortcut_root), "/"))
}

@Composable
private fun androidShortcuts(executionContext: TerminalExecutionContext): List<DirectoryShortcut> = buildList {
    val identity = executionContext.identityFor(TerminalEnvironment.ANDROID, TerminalRuntime.rootAvailable)
    add(DirectoryShortcut(stringResource(R.string.directory_shortcut_workspace), executionContext.androidWorkspaceFor(identity)))
    add(DirectoryShortcut(stringResource(R.string.directory_shortcut_storage), SHARED_STORAGE))
    executionContext.sharedMounts.forEach { mount -> add(DirectoryShortcut(mount.name, mount.sourcePath)) }
}

/** 返回失败原因文案；成功时返回 null。 */
private fun addSharedFolder(context: android.content.Context, androidPath: String): String? {
    val existing = SharedFolderMounts.current()
    val error = SharedFolderMounts.validateSource(
        androidPath,
        existing,
        SharedFolderMounts.environmentForbiddenRoots(context.applicationContext),
    )
    val message = when {
        error == SharedFolderMounts.SourceError.FORBIDDEN_ROOT -> R.string.shared_folders_error_path_forbidden
        error == SharedFolderMounts.SourceError.DUPLICATE -> R.string.shared_folders_error_path_duplicate
        error != null -> R.string.shared_folders_error_path_invalid
        existing.size >= SharedFolderMounts.MAX_MOUNTS ->
            return context.getString(R.string.shared_folders_error_limit, SharedFolderMounts.MAX_MOUNTS)
        else -> null
    }
    if (message != null) return context.getString(message)
    val mount = SharedFolderMount(name = SharedFolderMounts.uniqueName(androidPath, existing), sourcePath = androidPath)
    return if (SharedFolderMounts.save(existing + mount)) null else context.getString(R.string.shared_folders_error_save)
}

@Composable
private fun PathField(
    state: TextFieldState,
    placeholder: String,
    browseDescription: String,
    onBrowse: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        GlassTextField(
            state = state,
            label = placeholder,
            useLabelAsPlaceholder = true,
            lineLimits = TextFieldLineLimits.SingleLine,
            textStyle = MiuixTheme.textStyles.main.copy(fontFamily = EtaMonospace),
            modifier = Modifier.weight(1f),
        )
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(CircleShape)
                .background(colors.primary.copy(alpha = 0.12f))
                .clickable(role = Role.Button, onClick = onBrowse),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = rememberSymbolPainter(MiuixIcons.Symbol.Folder),
                contentDescription = browseDescription,
                modifier = Modifier.size(20.dp),
                tint = colors.primary,
            )
        }
    }
}

@Composable
private fun PreviewText(text: String, highlighted: Boolean = false, warning: Boolean = false) {
    val colors = MiuixTheme.colorScheme
    Text(
        text = text,
        style = MiuixTheme.textStyles.footnote1.copy(
            fontFamily = if (highlighted) EtaMonospace else null,
            fontSize = 12.sp,
            lineHeight = 17.sp,
        ),
        color = when {
            warning -> colors.error
            highlighted -> colors.primary
            else -> colors.onSurfaceVariantSummary
        },
        maxLines = if (highlighted) 1 else 3,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun DirectoryModeSegment(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MiuixTheme.colorScheme
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(9.dp))
            .background(if (selected) colors.surface else Color.Transparent)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote1.copy(
                fontSize = 12.5.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = if (selected) colors.primary else colors.onSurfaceVariantSummary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

/** 将 SAF OpenDocumentTree 返回的主外部存储 URI 映射为真实本地路径。 */
private fun resolveTreeUriToLocalPath(uri: Uri): String? {
    if (uri.authority != "com.android.externalstorage.documents") return null
    val docId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull() ?: return null
    val parts = docId.split(':', limit = 2)
    if (parts.size != 2) return null
    val relative = parts[1].trimStart('/')
    val base = if (parts[0].equals("primary", ignoreCase = true)) SHARED_STORAGE else "/storage/${parts[0]}"
    return if (relative.isEmpty()) base else "$base/$relative"
}

private const val SHARED_STORAGE = "/storage/emulated/0"
private const val LINUX_HOME = "/root"
