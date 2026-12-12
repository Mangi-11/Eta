package io.github.mangi.eta.ui.screens.projects

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.terminal.linux.SharedFolderMounts
import io.github.mangi.eta.data.model.Project
import io.github.mangi.eta.data.model.ProjectWorkingDirKind
import io.github.mangi.eta.data.repository.ProjectRepository
import io.github.mangi.eta.ui.app.LocalAppearanceSettings
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.glass.GlassTextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Folder
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal data class ProjectEditorDraft(
    val name: String,
    val workingDirKind: ProjectWorkingDirKind,
    val workingDirPath: String?,
    val createDirIfMissing: Boolean,
)

@Composable
internal fun ProjectEditorSheet(
    show: Boolean,
    editingProject: Project?,
    onDismiss: () -> Unit,
    onSave: (ProjectEditorDraft) -> Unit,
) {
    val sheetTitle = stringResource(
        if (editingProject == null) R.string.project_create else R.string.project_edit,
    )
    val saveFailedMessage = stringResource(R.string.project_save_failed)
    GlassBottomSheet(
        show = show,
        backdrop = currentGlassOverlayBackdrop(),
        progressiveBlur = LocalAppearanceSettings.current.progressiveBlurEnabled,
        title = sheetTitle,
        onDismissRequest = onDismiss,
    ) { innerPadding ->
        if (!show) return@GlassBottomSheet
        val nameState = remember(editingProject?.id) { TextFieldState(editingProject?.name.orEmpty()) }
        val initialChoice = remember(editingProject?.id) {
            when (editingProject?.workingDirKind) {
                ProjectWorkingDirKind.WORKSPACE, ProjectWorkingDirKind.LINUX -> WorkingDirChoice.Linux
                ProjectWorkingDirKind.ANDROID -> WorkingDirChoice.Android
                else -> WorkingDirChoice.None
            }
        }
        var workingDirExpanded by remember(editingProject?.id) {
            mutableStateOf(initialChoice != WorkingDirChoice.None)
        }
        var workingDirChoice by remember(editingProject?.id) { mutableStateOf(initialChoice) }
        val linuxPathState = remember(editingProject?.id) {
            TextFieldState(editingProject?.let(ProjectRepository::linuxPathOf).orEmpty())
        }
        val androidPathState = remember(editingProject?.id) {
            TextFieldState(
                if (editingProject?.workingDirKind == ProjectWorkingDirKind.ANDROID) {
                    editingProject.workingDirPath.orEmpty()
                } else {
                    ""
                },
            )
        }
        var validationError by remember { mutableStateOf<String?>(null) }

        val colors = MiuixTheme.colorScheme
        val nameText = nameState.text.toString().trim()
        val canSave = nameText.isNotEmpty()

        // GlassBottomSheet 默认已处理 IME 窗口避让，内容区不再叠加 imePadding 防止顶破状态栏。
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(innerPadding)
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // 1. 项目名称
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FieldSectionLabel(text = stringResource(R.string.project_name_label))
                GlassTextField(
                    state = nameState,
                    label = stringResource(R.string.project_name_placeholder),
                    useLabelAsPlaceholder = true,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    leadingIcon = {
                        Icon(
                            painter = rememberSymbolPainter(MiuixIcons.Symbol.Folder),
                            contentDescription = null,
                            modifier = Modifier
                                .padding(start = 14.dp, end = 6.dp)
                                .size(20.dp),
                            tint = colors.onSurfaceVariantSummary,
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            // 2. 工作目录（可选，纯主题项目零干扰）
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FieldSectionLabel(text = stringResource(R.string.project_working_dir_label))
                ProjectWorkingDirSection(
                    expanded = workingDirExpanded,
                    choice = workingDirChoice,
                    projectName = nameText,
                    linuxPathState = linuxPathState,
                    androidPathState = androidPathState,
                    onExpandedChange = { workingDirExpanded = it },
                    onChoiceChange = { workingDirChoice = it },
                    onEdited = { validationError = null },
                )
            }

            if (validationError != null) {
                Text(
                    text = validationError.orEmpty(),
                    style = MiuixTheme.textStyles.footnote1,
                    color = colors.error,
                )
            }

            Spacer(Modifier.height(4.dp))

            // 底部取消 / 保存操作栏
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                TextButton(
                    text = stringResource(R.string.action_cancel),
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    text = stringResource(
                        if (editingProject == null) R.string.project_create_confirm else R.string.action_save,
                    ),
                    onClick = {
                        val draft = buildValidatedDraft(
                            name = nameText,
                            expanded = workingDirExpanded,
                            choice = workingDirChoice,
                            linuxPath = linuxPathState.text.toString(),
                            androidPath = androidPathState.text.toString(),
                        )
                        if (draft == null) {
                            validationError = saveFailedMessage
                            return@TextButton
                        }
                        onSave(draft)
                    },
                    enabled = canSave,
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

private fun buildValidatedDraft(
    name: String,
    expanded: Boolean,
    choice: WorkingDirChoice,
    linuxPath: String,
    androidPath: String,
): ProjectEditorDraft? {
    if (name.isBlank()) return null
    val none = ProjectEditorDraft(
        name = name,
        workingDirKind = ProjectWorkingDirKind.NONE,
        workingDirPath = null,
        createDirIfMissing = false,
    )
    if (!expanded) return none
    return when (choice) {
        WorkingDirChoice.None -> none
        WorkingDirChoice.Linux -> {
            if (linuxPath.isBlank()) return none
            val normalized = ProjectRepository.normalizeLinuxPath(linuxPath) ?: return null
            ProjectEditorDraft(
                name = name,
                workingDirKind = ProjectWorkingDirKind.LINUX,
                workingDirPath = normalized,
                createDirIfMissing = true,
            )
        }
        WorkingDirChoice.Android -> {
            if (androidPath.isBlank()) return none
            val normalized = SharedFolderMounts.normalizeSourcePath(androidPath) ?: return null
            ProjectEditorDraft(
                name = name,
                workingDirKind = ProjectWorkingDirKind.ANDROID,
                workingDirPath = normalized,
                createDirIfMissing = false,
            )
        }
    }
}

@Composable
private fun FieldSectionLabel(text: String) {
    Text(
        text = text,
        style = MiuixTheme.textStyles.footnote1.copy(
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
        ),
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        modifier = Modifier.padding(horizontal = 2.dp),
    )
}
