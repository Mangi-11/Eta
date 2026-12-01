package io.github.mangi.eta.ui.screens.tools

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.R
import io.github.mangi.eta.data.model.ToolRecipe
import io.github.mangi.eta.data.model.ToolRecipeConstants
import io.github.mangi.eta.data.model.ToolRecipeExport
import io.github.mangi.eta.data.model.ToolRecipeParser
import io.github.mangi.eta.data.model.ToolRecipeShareFormat
import io.github.mangi.eta.data.repository.AgentToolRecipeRepository
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.ListEmptyState
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.SettingsTextField
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.BasicComponentDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun ToolRecipeEditScreen(name: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val recordFlow = remember(context, name) {
        flow {
            val repository = AgentToolRecipeRepository.get(context)
            repository.changes.collect {
                val all = repository.all()
                val record = all.firstOrNull { it.name == name }?.let { recipe ->
                    EditableRecipe(
                        parametersJson = recipe.parameters.toString(2),
                        parameterCount = recipe.parameters.optJSONObject("properties")?.length() ?: 0,
                        stepsJson = ToolRecipeExport.stepsOf(recipe).toString(2),
                        stepCount = recipe.steps.size,
                        description = recipe.description,
                        group = recipe.group,
                    )
                }
                emit(RecipeLoad(record, all.map(ToolRecipe::group).toSortedSet().toList()))
            }
        }.flowOn(Dispatchers.IO)
    }
    val load by recordFlow.collectAsStateWithLifecycle(initialValue = null)
    val record = load?.recipe
    var draftName by rememberSaveable(name) { mutableStateOf(name) }
    var draftDescription by rememberSaveable(name) { mutableStateOf<String?>(null) }
    var draftGroup by rememberSaveable(name) { mutableStateOf<String?>(null) }
    LaunchedEffect(record) {
        if (record != null && draftDescription == null) draftDescription = record.description
    }
    var showDelete by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }

    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null && !working) {
            working = true
            scope.launch {
                try {
                    val saved = withContext(Dispatchers.IO) {
                        runCatching {
                            val payload = recipeSharePayload(context, name)
                            checkNotNull(context.contentResolver.openOutputStream(uri)).use { it.write(payload.toByteArray()) }
                        }.isSuccess
                    }
                    recipeToast(context, if (saved) context.getString(R.string.recipe_exported, name)
                    else context.getString(R.string.recipe_export_failed))
                } finally {
                    working = false
                }
            }
        }
    }

    ScaffoldPage(
        title = stringResource(R.string.recipe_edit_title, name),
        onBack = onBack,
        modifier = Modifier.imePadding(),
        overlay = {
            GlassDialog(
                show = showDelete,
                backdrop = currentGlassOverlayBackdrop(),
                title = stringResource(R.string.recipe_delete_title),
                summary = stringResource(R.string.recipe_delete_confirm, name),
                onDismissRequest = { showDelete = false },
            ) {
                DialogActions(
                    confirmText = stringResource(R.string.action_delete),
                    onCancel = { showDelete = false },
                    onConfirm = {
                        showDelete = false
                        working = true
                        scope.launch {
                            try {
                                val deleted = withContext(Dispatchers.IO) {
                                    AgentToolRecipeRepository.get(context).delete(name)
                                }
                                if (deleted) onBack()
                                else recipeToast(context, context.getString(R.string.recipe_delete_failed))
                            } finally {
                                working = false
                            }
                        }
                    },
                    destructive = true,
                )
            }
        },
    ) {
        if (record == null) {
            if (load != null) {
                item(key = "recipe-missing") {
                    ListEmptyState(title = stringResource(R.string.recipe_not_found))
                }
            }
            return@ScaffoldPage
        }
        val group = draftGroup ?: record.group
        val validGroup = ToolRecipeParser.normalizeGroup(group) != null
        val groupOptions = (listOf(ToolRecipeConstants.DEFAULT_GROUP) + load?.groups.orEmpty() + group).distinct()
        item(key = "recipe-details") {
            val defaultGroupLabel = stringResource(R.string.recipe_group_default)
            Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingsTextField(
                        label = stringResource(R.string.recipe_name),
                        value = draftName,
                        enabled = !working,
                        onChange = { draftName = it },
                    )
                    SettingsTextField(
                        label = stringResource(R.string.recipe_description),
                        value = draftDescription ?: record.description,
                        enabled = !working,
                        singleLine = false,
                        onChange = { draftDescription = it },
                    )
                }
                GlassDropdownPreference(
                    backdrop = currentGlassOverlayBackdrop(),
                    title = stringResource(R.string.recipe_group_select),
                    items = groupOptions.map { it.ifBlank { defaultGroupLabel } },
                    selectedIndex = groupOptions.indexOf(group),
                    enabled = !working,
                    onSelectedIndexChange = { draftGroup = groupOptions[it] },
                )
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    SettingsTextField(
                        label = stringResource(R.string.recipe_group_name),
                        value = group,
                        inputTransformation = null,
                        enabled = !working,
                        onChange = { draftGroup = it },
                    )
                    if (!validGroup) Text(stringResource(R.string.recipe_group_invalid), color = MiuixTheme.colorScheme.error)
                }
                BasicComponent(
                    title = stringResource(R.string.recipe_model_name),
                    summary = ToolRecipeConstants.TOOL_PREFIX + draftName.trim(),
                )
                BasicComponent(
                    title = stringResource(R.string.action_save),
                    enabled = !working && draftName.isNotBlank() && (draftDescription ?: record.description).isNotBlank() && validGroup,
                    onClick = {
                        val targetName = draftName.trim()
                        val description = (draftDescription ?: record.description).trim()
                        val targetGroup = draftGroup
                        working = true
                        scope.launch {
                            try {
                                val result = withContext(Dispatchers.IO) {
                                    AgentToolRecipeRepository.get(context).edit(name, targetName, description, targetGroup)
                                }
                                when (result) {
                                    is AgentToolRecipeRepository.SaveResult.Ok -> {
                                        recipeToast(context, context.getString(R.string.recipe_saved, result.recipe.name))
                                        onBack()
                                    }
                                    is AgentToolRecipeRepository.SaveResult.Failed -> {
                                        val message = when (result.code) {
                                            "INVALID_RECIPE_NAME" -> R.string.recipe_invalid_name
                                            "RESERVED_RECIPE_NAME", "RECIPE_NAME_TAKEN" -> R.string.recipe_name_unavailable
                                            "RECIPE_NOT_FOUND" -> R.string.recipe_not_found
                                            else -> R.string.recipe_save_failed
                                        }
                                        recipeToast(context, context.getString(message))
                                    }
                                }
                            } finally {
                                working = false
                            }
                        }
                    },
                )
            }
        }
        item(key = "recipe-parameters") {
            RecipeJsonSection(stringResource(R.string.recipe_params_section, record.parameterCount), record.parametersJson)
        }
        item(key = "recipe-steps") {
            RecipeJsonSection(stringResource(R.string.recipe_steps_section, record.stepCount), record.stepsJson)
        }
        item(key = "recipe-actions") {
            Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                BasicComponent(
                    title = stringResource(R.string.recipe_share_one),
                    enabled = !working,
                    onClick = {
                        working = true
                        scope.launch {
                            try {
                                val payload = withContext(Dispatchers.IO) { runCatching { recipeSharePayload(context, name) } }
                                val shared = payload.mapCatching {
                                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, it)
                                    context.startActivity(Intent.createChooser(send, null))
                                }.isSuccess
                                if (!shared) recipeToast(context, context.getString(R.string.recipe_export_failed))
                            } finally {
                                working = false
                            }
                        }
                    },
                )
                BasicComponent(
                    title = stringResource(R.string.recipe_export),
                    enabled = !working,
                    onClick = { exporter.launch("$name.${ToolRecipeShareFormat.FILE_SUFFIX}") },
                )
                BasicComponent(
                    title = stringResource(R.string.recipe_delete_one),
                    titleColor = BasicComponentDefaults.titleColor(color = MiuixTheme.colorScheme.error),
                    enabled = !working,
                    onClick = { showDelete = true },
                )
            }
        }
    }
}

private data class RecipeLoad(val recipe: EditableRecipe?, val groups: List<String>)

private data class EditableRecipe(
    val parametersJson: String,
    val parameterCount: Int,
    val stepsJson: String,
    val stepCount: Int,
    val description: String,
    val group: String,
)

private fun recipeSharePayload(context: Context, name: String): String {
    val all = AgentToolRecipeRepository.get(context).all().associateBy { it.name }
    val included = linkedMapOf<String, ToolRecipe>()
    val pending = ArrayDeque(listOf(name))
    while (pending.isNotEmpty()) {
        val dependency = pending.removeFirst()
        if (dependency in included) continue
        val recipe = all.getValue(dependency)
        included[dependency] = recipe
        pending.addAll(recipe.composedRecipes)
    }
    return ToolRecipeShareFormat.encode(included.values.toList())
}

@Composable
private fun RecipeJsonSection(title: String, json: String) {
    SmallTitle(title)
    Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
        SelectionContainer(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(json, style = MiuixTheme.textStyles.footnote1.copy(fontFamily = FontFamily.Monospace))
        }
    }
}
