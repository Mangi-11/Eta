package io.github.mangi.eta.ui.screens.prompts

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.prompt.PromptCustomization
import io.github.mangi.eta.agent.prompt.PromptCustomizationStore
import io.github.mangi.eta.agent.prompt.PromptPreset
import io.github.mangi.eta.agent.prompt.PromptPresetCodec
import io.github.mangi.eta.agent.prompt.PromptPresetRepository
import io.github.mangi.eta.ui.components.ListEmptyState
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.StatusRunning
import io.github.mangi.eta.ui.components.StatusWarning
import io.github.mangi.eta.ui.components.chat.ExpandChevron
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.BasicComponentDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 预设页：内置预设一键套用、导入 zip/JSON 包、导出当前或某一份预设、一键恢复系统默认。
 *
 * 导入不做"半份套用"：解析失败直接报错；成功则应用并留档，随时可删。
 */
@Composable
internal fun PromptPresetsScreen(
    onBack: () -> Unit,
    onEditPreset: (String?, Boolean) -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val updates by PromptPresetRepository.updates.collectAsStateWithLifecycle()
    val profile = rememberSavedPromptCustomization()
    val imported = rememberPromptFileData(emptyList(), refreshKey = updates, load = PromptPresetRepository::imported)
    val builtins = rememberPromptFileData(emptyList(), context.applicationContext) { PromptPresetRepository.builtins(context) }
    var expanded by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var confirmReset by remember { mutableStateOf(false) }
    var pendingExport by remember { mutableStateOf<PromptPreset?>(null) }
    val scope = rememberCoroutineScope()
    val writes = remember { Mutex() }

    fun persist(edit: (PromptCustomization) -> PromptCustomization, message: (PromptCustomization) -> String) {
        scope.launch {
            writes.withLock {
                val next = withContext(Dispatchers.IO) {
                    edit(PromptCustomizationStore.load()).takeIf { PromptCustomizationStore.save(it) }
                }
                toast(context, next?.let(message) ?: resources.getString(R.string.prompt_studio_save_failed))
            }
        }
    }

    fun applyPreset(preset: PromptPreset) {
        persist(
            edit = { PromptPresetRepository.applyPreset(it, preset) },
            message = { resources.getString(R.string.prompt_preset_applied, preset.name, it.version) },
        )
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri ->
        val preset = pendingExport
        pendingExport = null
        if (uri == null || preset == null) return@rememberLauncherForActivityResult
        scope.launch {
            when (val result = withContext(Dispatchers.IO) { PromptPresetCodec.write(context, uri, preset) }) {
                is PromptPresetCodec.Result.Ok -> toast(context, resources.getString(R.string.prompt_preset_exported))
                is PromptPresetCodec.Result.Failure -> toast(context, result.reason)
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            when (val result = withContext(Dispatchers.IO) { PromptPresetCodec.read(context, uri) }) {
                is PromptPresetCodec.Result.Ok -> {
                    val preset = result.value
                    writes.withLock {
                        val next = withContext(Dispatchers.IO) { PromptPresetRepository.importAndApply(preset) }
                        if (next != null) {
                            toast(context, resources.getString(R.string.prompt_preset_applied, preset.name, next.version))
                        } else {
                            toast(context, resources.getString(R.string.prompt_studio_save_failed))
                        }
                    }
                }
                is PromptPresetCodec.Result.Failure -> toast(context, result.reason)
            }
        }
    }

    fun export(preset: PromptPreset) {
        pendingExport = preset
        exportLauncher.launch(exportFileName(preset.name))
    }

    ScaffoldPage(
        title = stringResource(R.string.prompt_preset_title),
        onBack = onBack,
    ) {
        item(key = "actions") {
            Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                BasicComponent(
                    title = stringResource(R.string.prompt_preset_import),
                    summary = stringResource(R.string.prompt_preset_import_hint),
                    startAction = {
                        PromptPreferenceIcon(icon = Icons.Rounded.FileOpen)
                    },
                    onClick = { importLauncher.launch(arrayOf("application/zip", "application/json", "*/*")) },
                )
                ArrowPreference(
                    title = stringResource(R.string.prompt_preset_new),
                    summary = stringResource(R.string.prompt_preset_new_summary),
                    onClick = { onEditPreset(null, false) },
                )
                BasicComponent(
                    title = stringResource(R.string.prompt_preset_export_current),
                    summary = profile?.let {
                        stringResource(
                            R.string.prompt_preset_chars,
                            it.segmentOverrides.values.sumOf(String::length),
                            stringResource(R.string.prompt_studio_version_current, it.version, it.revision),
                        )
                    },
                    enabled = profile != null,
                    startAction = {
                        PromptPreferenceIcon(icon = Icons.Rounded.IosShare)
                    },
                    onClick = {
                        if (profile != null) export(
                            PromptPreset.fromCustomization(
                                profile,
                                name = resources.getString(R.string.prompt_preset_current_name),
                            ),
                        )
                    },
                )
                BasicComponent(
                    title = stringResource(
                        if (confirmReset) R.string.prompt_preset_reset_confirm
                        else R.string.prompt_preset_reset,
                    ),
                    startAction = {
                        PromptPreferenceIcon(icon = Icons.Rounded.RestartAlt)
                    },
                    onClick = {
                        if (!confirmReset) {
                            confirmReset = true
                        } else {
                            confirmReset = false
                            persist(
                                edit = { it.resetToDefault() },
                                message = { resources.getString(R.string.prompt_preset_reset_done, it.version) },
                            )
                        }
                    },
                )
            }
        }

        item(key = "builtin_title") {
            SmallTitle(stringResource(R.string.prompt_preset_group_builtin))
        }
        items(builtins, key = { "builtin-${it.name}" }) { preset ->
            val key = true to preset.name
            PresetCard(
                preset = preset,
                expanded = expanded == key,
                onToggle = { expanded = if (expanded == key) null else key },
                onApply = { applyPreset(preset) },
                onExport = { export(preset) },
                onDelete = null,
                onEdit = { onEditPreset(preset.name, preset.builtin) },
            )
        }

        item(key = "imported_title") {
            SmallTitle(stringResource(R.string.prompt_preset_group_imported, imported.size))
        }
        if (imported.isEmpty()) {
            item(key = "imported-empty") {
                ListEmptyState(title = stringResource(R.string.prompt_preset_imported_empty))
            }
        }
        items(imported, key = { "imported-${it.name}" }) { preset ->
            val key = false to preset.name
            PresetCard(
                preset = preset,
                expanded = expanded == key,
                onToggle = { expanded = if (expanded == key) null else key },
                onApply = { applyPreset(preset) },
                onExport = { export(preset) },
                onDelete = {
                    scope.launch {
                        writes.withLock {
                            val deleted = withContext(Dispatchers.IO) { PromptPresetRepository.removeImported(preset.name) }
                            if (deleted && expanded == key) expanded = null
                            toast(
                                context,
                                if (deleted) resources.getString(R.string.prompt_preset_deleted, preset.name)
                                else resources.getString(R.string.prompt_studio_save_failed),
                            )
                        }
                    }
                },
                onEdit = { onEditPreset(preset.name, preset.builtin) },
            )
        }
    }
}

@Composable
private fun PresetCard(
    preset: PromptPreset,
    expanded: Boolean,
    onToggle: () -> Unit,
    onApply: () -> Unit,
    onExport: () -> Unit,
    onDelete: (() -> Unit)?,
    onEdit: () -> Unit,
) {
    Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
        BasicComponent(
            endActions = { ExpandChevron(expanded, contentDescription = null) },
            title = preset.name,
            summary = preset.description.ifBlank {
                stringResource(
                    R.string.prompt_studio_state_content,
                    preset.segmentOverrides.size,
                    preset.segmentOverrides.values.sumOf(String::length),
                )
            },
            startAction = {
                PromptPreferenceIcon(
                    icon = if (preset.builtin) Icons.Rounded.Inventory2 else Icons.Rounded.Bookmark,
                    tint = if (preset.builtin) StatusRunning else StatusWarning,
                )
            },
            onClick = onToggle,
        )
        if (expanded) {
            if (preset.description.isNotBlank()) {
                Text(
                    text = stringResource(
                        R.string.prompt_studio_state_content,
                        preset.segmentOverrides.size,
                        preset.segmentOverrides.values.sumOf(String::length),
                    ),
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            BasicComponent(title = stringResource(R.string.prompt_preset_edit), onClick = onEdit)
            BasicComponent(title = stringResource(R.string.prompt_preset_apply), onClick = onApply)
            BasicComponent(title = stringResource(R.string.prompt_preset_export), onClick = onExport)
            if (onDelete != null) {
                BasicComponent(
                    titleColor = BasicComponentDefaults.titleColor(color = MiuixTheme.colorScheme.error),
                    title = stringResource(R.string.prompt_preset_delete),
                    onClick = onDelete,
                )
            }
        }
    }
}

private fun exportFileName(name: String): String {
    val safe = name.replace(Regex("[\\\\/:*?\"<>|\\s]+"), "-").take(40).ifBlank { "preset" }
    val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.getDefault()).format(Date())
    return "Eta提示词-" + safe + "-" + stamp + ".zip"
}
