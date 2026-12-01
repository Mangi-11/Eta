package io.github.mangi.eta.ui.screens.tools

import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.R
import io.github.mangi.eta.data.model.ToolRecipe
import io.github.mangi.eta.data.model.ToolRecipeParser
import io.github.mangi.eta.data.model.ToolRecipeShareFormat
import io.github.mangi.eta.data.repository.AgentToolRecipeRepository
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.ListEmptyState
import io.github.mangi.eta.ui.components.PreferenceGroupItem
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.SettingsTextField
import io.github.mangi.eta.ui.components.TopBarActionButton
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.glass.Add
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun ToolRecipesScreen(onEdit: (String) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val catalogFlow = remember(context) {
        flow {
            val repository = AgentToolRecipeRepository.get(context)
            repository.changes.collect {
                val groups = repository.grouped()
                emit(RecipeCatalog(groups, repository.rootDependentRecipes(groups.values.flatten())))
            }
        }.flowOn(Dispatchers.IO)
    }
    val catalog by catalogFlow.collectAsStateWithLifecycle(initialValue = null)
    var working by remember { mutableStateOf(false) }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !working) {
            working = true
            scope.launch {
                try {
                    val result = withContext(Dispatchers.IO) {
                        runCatching {
                            val raw = checkNotNull(context.contentResolver.openInputStream(uri)).use {
                                val byteLimit = ToolRecipeShareFormat.MAX_PAYLOAD_CHARS * 4
                                val bytes = it.readNBytes(byteLimit + 1)
                                require(bytes.size <= byteLimit)
                                bytes.toString(Charsets.UTF_8)
                            }
                            AgentToolRecipeRepository.get(context).importShared(raw)
                        }
                    }
                    recipeToast(
                        context,
                        result.fold(
                            onSuccess = { context.getString(R.string.recipe_imported, it) },
                            onFailure = { context.getString(R.string.recipe_import_failed) },
                        ),
                    )
                } finally {
                    working = false
                }
            }
        }
    }

    val groups = catalog?.groups.orEmpty()
    val recipes = groups.values.flatten()
    val enabledCount = recipes.count(ToolRecipe::enabled)
    val rootDependent = catalog?.rootDependent.orEmpty()
    var selected by rememberSaveable { mutableStateOf(ALL_GROUP_FILTER) }
    val selectedGroup = groups.keys.firstOrNull { recipeFilterId(it) == selected }
    val defaultLabel = stringResource(R.string.recipe_group_default)
    val allLabel = stringResource(R.string.ui_misc_filter_all)
    val filters = buildList {
        add(ALL_GROUP_FILTER to "$allLabel $enabledCount/${recipes.size}")
        groups.forEach { (name, items) ->
            add(recipeFilterId(name) to "${name.ifEmpty { defaultLabel }} ${items.count(ToolRecipe::enabled)}/${items.size}")
        }
    }
    var groupEdit by remember { mutableStateOf<GroupEdit?>(null) }
    var groupName by remember { mutableStateOf("") }
    var initialRecipe by remember { mutableStateOf<String?>(null) }
    fun changeRecipes(change: AgentToolRecipeRepository.() -> Boolean, onSuccess: () -> Unit = {}) {
        if (working) return
        working = true
        scope.launch {
            try {
                val success = withContext(Dispatchers.IO) {
                    runCatching { AgentToolRecipeRepository.get(context).change() }.getOrDefault(false)
                }
                if (success) onSuccess()
                else recipeToast(context, context.getString(R.string.recipe_save_failed))
            } finally {
                working = false
            }
        }
    }
    ScaffoldPage(
        title = stringResource(R.string.route_tool_recipes),
        onBack = onBack,
        actions = {
            TopBarActionButton(
                icon = Icons.Rounded.FileOpen,
                contentDescription = stringResource(R.string.recipe_import),
                enabled = !working,
                onClick = { importer.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
            )
            TopBarActionButton(
                icon = MiuixIcons.Glass.Add,
                contentDescription = stringResource(R.string.recipe_group_create),
                enabled = !working && recipes.isNotEmpty(),
                onClick = {
                    groupName = ""
                    initialRecipe = (selectedGroup?.let(groups::get) ?: recipes).firstOrNull()?.name
                    groupEdit = GroupEdit()
                },
            )
        },
        overlay = {
            val edit = groupEdit
            if (edit != null) {
                val normalized = ToolRecipeParser.normalizeGroup(groupName)
                val recipeIndex = recipes.indexOfFirst { it.name == initialRecipe }
                val canSave = normalized != null && normalized.isNotEmpty() && normalized !in groups &&
                    (edit.from != null || recipeIndex >= 0)
                GlassDialog(
                    show = true,
                    backdrop = currentGlassOverlayBackdrop(),
                    title = stringResource(if (edit.from == null) R.string.recipe_group_create else R.string.recipe_group_rename),
                    summary = if (edit.from == null) stringResource(R.string.recipe_group_create_summary) else null,
                    onDismissRequest = { groupEdit = null },
                ) {
                    SettingsTextField(
                        label = stringResource(R.string.recipe_group_name),
                        value = groupName,
                        inputTransformation = null,
                        onChange = { groupName = it },
                    )
                    if (normalized == null) Text(stringResource(R.string.recipe_group_invalid), color = MiuixTheme.colorScheme.error)
                    if (edit.from == null && recipeIndex >= 0) {
                        GlassDropdownPreference(
                            backdrop = currentGlassOverlayBackdrop(),
                            title = stringResource(R.string.recipe_group_first_tool),
                            items = recipes.map(ToolRecipe::name),
                            selectedIndex = recipeIndex,
                            onSelectedIndexChange = { initialRecipe = recipes[it].name },
                        )
                    }
                    DialogActions(
                        confirmText = stringResource(R.string.action_save),
                        confirmEnabled = canSave && !working,
                        onCancel = { groupEdit = null },
                        onConfirm = {
                            val target = checkNotNull(normalized)
                            val recipeName = initialRecipe
                            groupEdit = null
                            changeRecipes(
                                change = {
                                    if (edit.from != null) renameGroup(edit.from, target)
                                    else recipeName != null && setRecipeGroup(recipeName, target) is AgentToolRecipeRepository.SaveResult.Ok
                                },
                                onSuccess = { selected = recipeFilterId(target) },
                            )
                        },
                    )
                }
            }
        },
    ) {
        if (catalog == null) return@ScaffoldPage
        if (recipes.isEmpty()) {
            item(key = "recipe-empty") {
                ListEmptyState(
                    title = stringResource(R.string.recipe_empty_title),
                    summary = stringResource(R.string.recipe_empty_summary),
                )
            }
            return@ScaffoldPage
        }
        item(key = "recipe-filters") {
            ToolCategoryFilterStrip(filters, selectedGroup?.let(::recipeFilterId) ?: ALL_GROUP_FILTER) { selected = it }
        }
        if (selectedGroup == null && groups.size > 1) {
            item(key = "recipe-toggle-all") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(end = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f)) { SmallTitle(allLabel) }
                    GroupBatchTogglePill(
                        allEnabled = enabledCount == recipes.size,
                        enabled = !working,
                        onToggleAll = { changeRecipes({ setAllEnabled(enabledCount != recipes.size) }) },
                    )
                }
            }
        }
        groups.forEach { (name, groupRecipes) ->
            if (selectedGroup != null && name != selectedGroup) return@forEach
            val count = groupRecipes.count(ToolRecipe::enabled)
            item(key = "recipe-group:$name") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(end = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f)) {
                        SmallTitle("${name.ifEmpty { defaultLabel }} · $count/${groupRecipes.size}")
                    }
                    if (name.isNotEmpty()) {
                        IconButton(
                            enabled = !working,
                            onClick = {
                                groupName = name
                                groupEdit = GroupEdit(from = name)
                            },
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Edit,
                                contentDescription = stringResource(R.string.recipe_group_rename),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                    GroupBatchTogglePill(
                        allEnabled = count == groupRecipes.size,
                        enabled = !working,
                        onToggleAll = { changeRecipes({ setGroupEnabled(name, count != groupRecipes.size) }) },
                    )
                }
            }
            itemsIndexed(groupRecipes, key = { _, recipe -> "recipe:${recipe.name}" }) { index, recipe ->
                PreferenceGroupItem(isFirst = index == 0, isLast = index == groupRecipes.lastIndex) {
                    ToolSwitchRowContent(
                        toolId = recipe.modelToolName,
                        title = recipe.name,
                        description = recipe.description,
                        badge = if (recipe.name in rootDependent) stringResource(R.string.recipe_state_root) else null,
                        checked = recipe.enabled,
                        onCheckedChange = { enabled -> changeRecipes({ setEnabled(recipe.name, enabled) != null }) },
                        onClick = { onEdit(recipe.name) },
                        role = Role.Button,
                        detailIcon = Icons.Rounded.Edit,
                        detailLabel = stringResource(R.string.recipe_edit_title, recipe.name),
                        onDetailClick = { onEdit(recipe.name) },
                        enabled = !working,
                    )
                }
            }
        }
    }
}

private data class RecipeCatalog(val groups: Map<String, List<ToolRecipe>>, val rootDependent: Set<String>)
private data class GroupEdit(val from: String? = null)

private fun recipeFilterId(group: String) = "group:$group"

internal fun recipeToast(context: Context, message: String) {
    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
}
