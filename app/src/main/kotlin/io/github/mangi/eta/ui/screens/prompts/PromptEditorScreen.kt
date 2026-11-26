package io.github.mangi.eta.ui.screens.prompts

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Compare
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Save
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.model.AgentTokenEstimator
import io.github.mangi.eta.agent.model.SYSTEM_PROMPT_SEPARATOR
import io.github.mangi.eta.agent.prompt.PromptConflict
import io.github.mangi.eta.agent.prompt.PromptConflictAnalyzer
import io.github.mangi.eta.agent.prompt.PromptCustomization
import io.github.mangi.eta.agent.prompt.PromptCustomizationStore
import io.github.mangi.eta.agent.prompt.PromptPreset
import io.github.mangi.eta.agent.prompt.PromptPresetRepository
import io.github.mangi.eta.agent.prompt.SystemPromptDefault
import io.github.mangi.eta.agent.prompt.SystemPromptSegment
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.FooterHint
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.SettingsTextField
import io.github.mangi.eta.ui.components.TopBarActionButton
import io.github.mangi.eta.ui.components.chat.ExpandChevron
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.layout.horizontalCutoutPadding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun PromptEditorScreen(
    onBack: () -> Unit,
    presetMode: Boolean = false,
    presetName: String? = null,
    builtinPreset: Boolean = false,
) {
    val context = LocalContext.current.applicationContext
    var initial by remember(context, presetMode, presetName, builtinPreset) { mutableStateOf<PromptEditorInitial?>(null) }
    LaunchedEffect(context, presetMode, presetName, builtinPreset) {
        initial = withContext(Dispatchers.IO) {
            PromptEditorInitial(
                profile = PromptCustomizationStore.load(),
                preset = presetName?.let { PromptPresetRepository.find(context, it, builtinPreset) },
            )
        }
    }
    val loaded = initial
    if (loaded == null) {
        PromptLoadingPage(
            title = stringResource(
                if (presetMode) R.string.prompt_preset_editor_title else R.string.prompt_studio_editor_title,
            ),
            onBack = onBack,
        )
    } else {
        key(presetMode, presetName, builtinPreset) {
            PromptEditor(onBack, presetMode, loaded)
        }
    }
}

private data class PromptEditorInitial(val profile: PromptCustomization, val preset: PromptPreset?)

@Composable
private fun PromptEditor(
    onBack: () -> Unit,
    presetMode: Boolean,
    initial: PromptEditorInitial,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val profile = initial.profile
    val existing = initial.preset
    val template = remember(profile, existing) {
        existing?.let { PromptCustomization(enabled = it.enabled, segmentOverrides = it.segmentOverrides) } ?: profile
    }
    val initialName = if (existing?.builtin == true) {
        stringResource(R.string.prompt_preset_copy_name, existing.name)
    } else existing?.name.orEmpty()
    val initialDescription = existing?.description.orEmpty()
    var saved by remember(template) { mutableStateOf(template) }
    var enabled by remember(template) { mutableStateOf(template.enabled) }
    var overrides by remember(template) { mutableStateOf(template.segmentOverrides) }
    var name by remember(initialName) { mutableStateOf(initialName) }
    var description by remember(initialDescription) { mutableStateOf(initialDescription) }
    var saving by remember { mutableStateOf(false) }
    var showExit by remember { mutableStateOf(false) }
    var showSaveAs by remember { mutableStateOf(false) }
    var saveAsName by remember { mutableStateOf("") }
    var saveAsDescription by remember { mutableStateOf("") }
    var showReset by remember { mutableStateOf(false) }
    var fullEditor by remember(template) { mutableStateOf(SystemPromptSegment.FULL.id in template.segmentOverrides) }
    var roleplayPreview by remember { mutableStateOf(false) }
    var showDiff by remember { mutableStateOf(false) }
    val defaults = rememberPromptEditorSegments(roleplayPreview)
    val draft = saved.copy(enabled = enabled, segmentOverrides = overrides)
    val activeIds = remember(defaults) {
        defaults.mapTo(mutableSetOf()) { it.segment.id }.apply { add(SystemPromptSegment.FULL.id) }
    }
    val activeDraft = remember(draft, activeIds) {
        draft.copy(segmentOverrides = draft.segmentOverrides.filterKeys(activeIds::contains))
    }
    val fullText = draft.overrideFor(SystemPromptSegment.FULL)
    val editableSegments = remember(defaults, fullEditor) {
        defaults.filter { !fullEditor || it.segment.remotePersona }
    }
    val fullSource = if (fullEditor && fullText == null) {
        key(defaults, draft) {
            rememberPromptAnalysis<String?>(null, defaults, draft) {
                defaults.asSequence().filterNot { it.segment.remotePersona }
                    .map { draft.overrideFor(it.segment) ?: it.text }
                    .filter(String::isNotBlank).joinToString(SYSTEM_PROMPT_SEPARATOR)
            }
        }
    } else null
    val analysis = rememberPromptAnalysis(
        PromptEditorAnalysis(),
        defaults, saved, draft, showDiff,
        debounceMillis = PROMPT_EDIT_DEBOUNCE_MILLIS,
    ) { analyzeDraft(defaults, saved, draft, activeDraft, showDiff) }
    val conflicts = analysis.conflicts
    val dirty = draft != saved || (presetMode && (name != initialName || description != initialDescription))

    fun runSave(action: suspend () -> Unit) {
        if (saving) return
        saving = true
        scope.launch {
            try {
                action()
            } finally {
                saving = false
            }
        }
    }

    fun saveCurrent(exit: Boolean) = runSave {
        val next = saved.edit(enabled = enabled, segmentOverrides = overrides)
        if (withContext(Dispatchers.IO) { PromptCustomizationStore.save(next) }) {
            saved = next
            overrides = next.segmentOverrides
            toast(context, context.getString(R.string.prompt_studio_saved, next.version))
            if (exit) onBack()
        } else {
            toast(context, context.getString(R.string.prompt_studio_save_failed))
        }
    }

    fun restoreDefaults() = runSave {
        val next = saved.resetToDefault()
        if (withContext(Dispatchers.IO) { PromptCustomizationStore.save(next) }) {
            saved = next
            overrides = next.segmentOverrides
            enabled = next.enabled
            fullEditor = false
            toast(context, context.getString(R.string.prompt_preset_reset_done, next.version))
        } else {
            toast(context, context.getString(R.string.prompt_studio_save_failed))
        }
    }

    fun savePreset(presetName: String, presetDescription: String, saveAs: Boolean = false) {
        val cleanName = presetName.trim()
        if (cleanName.isEmpty()) {
            toast(context, context.getString(R.string.prompt_preset_editor_need_name))
            return
        }
        val preset = (existing ?: PromptPreset.fromCustomization(draft, cleanName)).copy(
            name = cleanName,
            description = presetDescription,
            enabled = draft.enabled,
            segmentOverrides = draft.segmentOverrides,
            builtin = false,
        )
        val previousName = existing?.takeUnless { it.builtin }?.name
        runSave {
            if (withContext(Dispatchers.IO) { PromptPresetRepository.upsert(preset, previousName) }) {
                toast(context, context.getString(R.string.prompt_preset_editor_saved, cleanName))
                if (saveAs) showSaveAs = false else onBack()
            } else {
                toast(context, context.getString(R.string.prompt_studio_save_failed))
            }
        }
    }

    fun requestExit() {
        if (saving) return
        if (dirty) showExit = true else onBack()
    }

    BackHandler(enabled = dirty || saving, onBack = ::requestExit)

    fun applyPreset() = runSave {
        val next = withContext(Dispatchers.IO) {
            PromptCustomizationStore.load().edit(enabled = draft.enabled, segmentOverrides = draft.segmentOverrides)
                .takeIf { PromptCustomizationStore.save(it) }
        }
        val message = if (next == null) context.getString(R.string.prompt_studio_save_failed)
            else context.getString(R.string.prompt_studio_saved, next.version)
        toast(context, message)
    }

    ScaffoldPage(
        title = stringResource(
            when {
                !presetMode -> R.string.prompt_studio_editor_title
                existing == null -> R.string.prompt_preset_editor_new
                else -> R.string.prompt_preset_editor_title
            },
        ),
        onBack = ::requestExit,
        modifier = Modifier.imePadding(),
        bottomBar = {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .horizontalCutoutPadding()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(4.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    TopBarActionButton(
                        icon = Icons.Rounded.Save,
                        contentDescription = stringResource(
                            if (presetMode) R.string.prompt_preset_editor_save else R.string.prompt_studio_save,
                        ),
                        enabled = !saving && (presetMode || dirty),
                        onClick = { if (presetMode) savePreset(name, description) else saveCurrent(exit = false) },
                    )
                    if (presetMode) {
                        TopBarActionButton(
                            icon = Icons.Rounded.PlayArrow,
                            contentDescription = stringResource(R.string.prompt_preset_apply_here),
                            enabled = !saving,
                            onClick = { applyPreset() },
                        )
                    } else {
                        TopBarActionButton(
                            icon = Icons.Rounded.Bookmark,
                            contentDescription = stringResource(R.string.prompt_preset_save_as),
                            enabled = !saving,
                            onClick = {
                                saveAsName = ""
                                saveAsDescription = ""
                                showSaveAs = true
                            },
                        )
                        TopBarActionButton(
                            icon = Icons.Rounded.RestartAlt,
                            contentDescription = stringResource(R.string.prompt_preset_reset),
                            enabled = !saving && (dirty || saved.enabled || saved.segmentOverrides.isNotEmpty() ||
                                saved.history.isNotEmpty() || saved.version != 0),
                            onClick = { showReset = true },
                        )
                    }
                }
            }
        },
        overlay = {
            val backdrop = currentGlassOverlayBackdrop()
            GlassDialog(
                show = showExit,
                backdrop = backdrop,
                title = stringResource(R.string.prompt_studio_unsaved_title),
                onDismissRequest = { showExit = false },
            ) {
                BasicComponent(
                    title = stringResource(R.string.prompt_studio_discard_exit),
                    onClick = onBack,
                )
                DialogActions(
                    confirmText = stringResource(R.string.prompt_studio_save_exit),
                    onCancel = { showExit = false },
                    onConfirm = {
                        if (!presetMode || name.isNotBlank()) showExit = false
                        if (presetMode) savePreset(name, description) else saveCurrent(exit = true)
                    },
                )
            }
            GlassDialog(
                show = showSaveAs,
                backdrop = backdrop,
                title = stringResource(R.string.prompt_preset_save_as),
                onDismissRequest = { if (!saving) showSaveAs = false },
            ) {
                PresetFields(saveAsName, { saveAsName = it }, saveAsDescription, { saveAsDescription = it })
                DialogActions(
                    modifier = Modifier.padding(top = 12.dp),
                    confirmText = stringResource(R.string.prompt_preset_editor_save),
                    confirmEnabled = !saving && saveAsName.isNotBlank(),
                    cancelEnabled = !saving,
                    onConfirm = { savePreset(saveAsName, saveAsDescription, saveAs = true) },
                    onCancel = { showSaveAs = false },
                )
            }
            GlassDialog(
                show = showReset,
                backdrop = backdrop,
                title = stringResource(R.string.prompt_preset_reset),
                summary = stringResource(R.string.prompt_editor_reset_hint),
                onDismissRequest = { showReset = false },
            ) {
                DialogActions(
                    confirmText = stringResource(R.string.prompt_preset_reset),
                    destructive = true,
                    onConfirm = {
                        showReset = false
                        restoreDefaults()
                    },
                    onCancel = { showReset = false },
                )
            }
        },
    ) {
        item(key = "enable") {
            Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                SwitchPreference(
                    title = stringResource(R.string.prompt_studio_enable),
                    summary = customizationStateText(activeDraft),
                    checked = enabled,
                    enabled = !saving,
                    onCheckedChange = { enabled = it },
                )
            }
        }

        if (presetMode) {
            item(key = "meta_title") {
                SmallTitle(stringResource(R.string.prompt_preset_editor_meta_group))
            }
            item(key = "meta") {
                Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    Column(Modifier.padding(16.dp)) {
                        PresetFields(name, { name = it }, description, { description = it })
                    }
                }
            }
        }

        if (existing?.builtin == true) {
            item(key = "preset-copy-hint") {
                FooterHint(stringResource(R.string.prompt_preset_editor_copy_hint))
            }
        }

        item(key = "appearance") {
            Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                GlassDropdownPreference(
                    backdrop = currentGlassOverlayBackdrop(),
                    title = stringResource(R.string.prompt_editor_mode),
                    items = listOf(stringResource(R.string.prompt_editor_segments), stringResource(R.string.prompt_segment_full)),
                    selectedIndex = if (fullEditor) 1 else 0,
                    enabled = !saving,
                    onSelectedIndexChange = { index ->
                        fullEditor = index == 1
                        if (!fullEditor) overrides = overrides - SystemPromptSegment.FULL.id
                    },
                )
                GlassDropdownPreference(
                    backdrop = currentGlassOverlayBackdrop(),
                    title = stringResource(R.string.prompt_editor_preview),
                    items = listOf(stringResource(R.string.prompt_editor_chat), stringResource(R.string.prompt_editor_roleplay)),
                    selectedIndex = if (roleplayPreview) 1 else 0,
                    onSelectedIndexChange = { roleplayPreview = it == 1 },
                )
            }
        }

        item(key = "content_title") {
            SmallTitle(stringResource(R.string.prompt_studio_content_group))
            Text(
                text = stringResource(
                    R.string.prompt_editor_content_summary,
                    analysis.segments,
                    analysis.characters,
                    analysis.tokens,
                ),
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(start = 28.dp, end = 28.dp, bottom = 8.dp),
            )
        }
        if (fullEditor) {
            item(key = "full-prompt") {
                Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    PromptTextField(
                        label = stringResource(R.string.prompt_segment_full),
                        subtitle = stringResource(R.string.prompt_editor_full_hint),
                        value = fullText ?: fullSource.orEmpty(),
                        editable = enabled && !saving && defaults.isNotEmpty() && (fullText != null || fullSource != null),
                        hasOverride = SystemPromptSegment.FULL.id in overrides,
                        onValueChange = { text -> overrides = overrides + (SystemPromptSegment.FULL.id to text) },
                        onReset = { overrides = overrides - SystemPromptSegment.FULL.id },
                    )
                }
            }
        }
        items(editableSegments, key = { "segment-${it.segment.id}" }) { definition ->
            val segment = definition.segment
            Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                PromptTextField(
                    label = editableSegmentLabel(segment),
                    subtitle = if (segment.isDynamic) stringResource(R.string.prompt_field_dynamic_hint) else null,
                    value = draft.overrideFor(segment) ?: definition.text,
                    editable = enabled && !saving,
                    hasOverride = segment.id in overrides,
                    onValueChange = { text ->
                        overrides = definition.updateOverride(overrides, text)
                    },
                    onReset = { overrides = definition.updateOverride(overrides, null) },
                )
            }
        }

        item(key = "diff") {
            Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                BasicComponent(
                    endActions = { ExpandChevron(showDiff, contentDescription = null) },
                    title = stringResource(if (showDiff) R.string.prompt_edit_diff_hide else R.string.prompt_edit_diff_show),
                    summary = stringResource(R.string.prompt_edit_diff_hint),
                    startAction = { PromptPreferenceIcon(Icons.Rounded.Compare) },
                    onClick = { showDiff = !showDiff },
                )
            }
        }
        if (showDiff) {
            analysis.diff?.let { diff ->
                item(key = "diff-body") { EditDiffCard(diff) }
            }
        }

        item(key = "conflict_title") {
            SmallTitle(stringResource(R.string.prompt_studio_conflict_group, conflicts.size))
        }
        item(key = "conflicts") {
            Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                if (conflicts.isEmpty()) {
                    Text(
                        stringResource(R.string.prompt_studio_conflict_none),
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(16.dp),
                    )
                }
                conflicts.forEach { conflict ->
                    ConflictRow(conflict)
                }
            }
        }
    }
}

private data class PromptEditorAnalysis(
    val segments: Int = 0,
    val characters: Int = 0,
    val tokens: Int = 0,
    val conflicts: List<PromptConflict> = emptyList(),
    val diff: PromptEditDiff? = null,
)

private fun analyzeDraft(
    defaults: List<SystemPromptDefault>,
    saved: PromptCustomization,
    draft: PromptCustomization,
    activeDraft: PromptCustomization,
    showDiff: Boolean,
): PromptEditorAnalysis {
    val full = draft.overrideFor(SystemPromptSegment.FULL)
    val segments = buildList {
        if (full != null && full.isNotBlank()) add(full)
        defaults.forEach { definition ->
            if (full == null || definition.segment.remotePersona) {
                val text = draft.overrideFor(definition.segment) ?: definition.text
                if (text.isNotBlank()) add(text)
            }
        }
    }
    val prompt = segments.joinToString(SYSTEM_PROMPT_SEPARATOR)
    return PromptEditorAnalysis(
        segments = segments.size,
        characters = prompt.length,
        tokens = AgentTokenEstimator.text(prompt),
        conflicts = PromptConflictAnalyzer.analyze(activeDraft),
        diff = if (showDiff) PromptEditDiff.of(defaults, saved, draft) else null,
    )
}

@Composable
private fun PresetFields(
    name: String,
    onNameChange: (String) -> Unit,
    description: String,
    onDescriptionChange: (String) -> Unit,
) {
    SettingsTextField(
        value = name,
        onChange = onNameChange,
        label = stringResource(R.string.prompt_preset_editor_name),
        singleLine = true,
    )
    Spacer(Modifier.height(8.dp))
    SettingsTextField(
        value = description,
        onChange = onDescriptionChange,
        label = stringResource(R.string.prompt_preset_editor_description),
        singleLine = false,
    )
}
