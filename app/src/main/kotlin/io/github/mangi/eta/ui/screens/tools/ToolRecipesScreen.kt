package io.github.mangi.eta.ui.screens.tools

import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.R
import io.github.mangi.eta.data.model.ToolRecipe
import io.github.mangi.eta.data.model.ToolRecipeShareFormat
import io.github.mangi.eta.data.repository.AgentToolRecipeRepository
import io.github.mangi.eta.ui.components.ListEmptyState
import io.github.mangi.eta.ui.components.ScaffoldPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference

@Composable
internal fun ToolRecipesScreen(onEdit: (String) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val catalogFlow = remember(context) {
        flow {
            val repository = AgentToolRecipeRepository.get(context)
            repository.changes.collect {
                val recipes = repository.all()
                emit(RecipeCatalog(recipes, repository.rootDependentRecipes(recipes)))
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

    ScaffoldPage(title = stringResource(R.string.route_tool_recipes), onBack = onBack) {
        item(key = "recipe-import") {
            Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                ArrowPreference(
                    title = stringResource(R.string.recipe_import),
                    summary = stringResource(R.string.recipe_import_summary),
                    enabled = !working,
                    onClick = { importer.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
                )
            }
        }
        val recipes = catalog?.recipes.orEmpty()
        val rootDependent = catalog?.rootDependent.orEmpty()
        if (catalog != null && recipes.isEmpty()) {
            item(key = "recipe-empty") {
                ListEmptyState(
                    title = stringResource(R.string.recipe_empty_title),
                    summary = stringResource(R.string.recipe_empty_summary),
                )
            }
        }
        items(recipes, key = { "recipe-${it.name}" }) { recipe ->
            Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                ArrowPreference(
                    title = recipe.name,
                    summary = recipe.description,
                    onClick = { onEdit(recipe.name) },
                )
                SwitchPreference(
                    title = stringResource(R.string.recipe_enable),
                    summary = if (recipe.name in rootDependent) stringResource(R.string.recipe_state_root) else null,
                    checked = recipe.enabled,
                    enabled = !working,
                    onCheckedChange = { enabled ->
                        if (!working) {
                            working = true
                            scope.launch {
                                try {
                                    val updated = withContext(Dispatchers.IO) {
                                        AgentToolRecipeRepository.get(context).setEnabled(recipe.name, enabled)
                                    }
                                    if (updated == null) recipeToast(context, context.getString(R.string.recipe_toggle_failed))
                                } finally {
                                    working = false
                                }
                            }
                        }
                    },
                )
            }
        }
    }
}

private data class RecipeCatalog(val recipes: List<ToolRecipe>, val rootDependent: Set<String>)

internal fun recipeToast(context: Context, message: String) {
    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
}
