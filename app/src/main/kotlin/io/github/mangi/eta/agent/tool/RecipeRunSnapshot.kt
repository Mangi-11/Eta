package io.github.mangi.eta.agent.tool

import io.github.mangi.eta.agent.model.catalog.AgentToolGroup
import io.github.mangi.eta.agent.model.catalog.AgentToolGroups
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.data.model.ToolRecipe
import io.github.mangi.eta.data.model.ToolRecipeConstants
import io.github.mangi.eta.data.repository.AgentToolRecipeRepository
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** A run's recipe directory. Only successful in-run authoring uses a fresh lookup. */
internal class RecipeRunSnapshot private constructor(
    eligible: List<ToolRecipe>,
    allGroups: Collection<String>,
) : AgentModelClient.DynamicToolGroupProjection {
    private val byName = eligible.associateBy(ToolRecipe::modelToolName)
    private val visible = eligible.sortedWith(compareByDescending<ToolRecipe> { it.updatedAtMillis }.thenBy { it.name })
        .take(ToolRecipeConstants.MAX_VISIBLE_RECIPES)
    private val visibleSchemas = visible.associate { it.modelToolName to it.toSchema() }
    private val groups = groupIds(allGroups).entries.mapNotNull { (name, id) ->
        val recipes = visible.filter { it.group == name }
        if (recipes.isEmpty()) return@mapNotNull null
        val display = name.ifEmpty { "默认分组" }
        val label = "自建工具组「$display」"
        val toolNames = recipes.mapTo(linkedSetOf(), ToolRecipe::modelToolName)
        AgentToolGroup(
            id = id,
            label = label,
            summary = AgentToolGroups.recipeSummary(label, toolNames),
            toolNames = toolNames,
            aliases = if (name.isEmpty()) emptySet() else setOf(name, "$GROUP_PREFIX$name") - id,
        )
    }

    override fun deferredGroups(): List<AgentToolGroup> = groups

    override fun appendTools(destination: JSONArray, openedGroupIds: Set<String>?) {
        val allowed = openedGroupIds?.flatMapTo(hashSetOf()) { group ->
            AgentToolGroups.resolveGroup(group, groups)?.toolNames.orEmpty()
        }
        visibleSchemas.forEach { (name, schema) ->
            if (allowed == null || name in allowed) destination.put(schema)
        }
    }

    fun schema(name: String): JSONObject? = byName[name]?.toSchema()

    companion object {
        private const val GROUP_PREFIX = ToolRecipeConstants.GROUP_PREFIX
        private const val DEFAULT_ID = ToolRecipeConstants.DEFAULT_GROUP_ID
        private val nonSlugChars = Regex("[^a-z0-9]+")
        val EMPTY = RecipeRunSnapshot(emptyList(), emptyList())

        fun load(
            store: AgentToolRecipeRepository,
            rootAvailable: Boolean,
            recipeAllowed: (ToolRecipe, Map<String, ToolRecipe>) -> Boolean = { _, _ -> true },
            toolEnabled: (String) -> Boolean = { Prefs.isToolEnabled(it) },
        ): RecipeRunSnapshot {
            val all = store.all()
            val byName = all.associateBy(ToolRecipe::name)
            return RecipeRunSnapshot(
                store.visibleRecipes(all, rootAvailable, toolEnabled).filter { recipeAllowed(it, byName) },
                all.map(ToolRecipe::group),
            )
        }

        /** Allocate IDs from all stored groups so permission changes leave the IDs stable. */
        fun groupIds(groups: Collection<String>): Map<String, String> {
            val bases = groups.toSortedSet().associateWith { group ->
                if (group == ToolRecipeConstants.DEFAULT_GROUP) DEFAULT_ID else
                    group.lowercase().replace(nonSlugChars, "_").trim('_').take(24).trimEnd('_')
                        .takeIf(String::isNotEmpty)?.let { "$GROUP_PREFIX$it" }
            }
            val counts = bases.values.groupingBy { it }.eachCount()
            val used = mutableSetOf(DEFAULT_ID)
            return bases.mapValues { (group, base) ->
                if (group == ToolRecipeConstants.DEFAULT_GROUP) DEFAULT_ID
                else if (base != null && counts[base] == 1 && used.add(base)) base
                else {
                    val digest = MessageDigest.getInstance("SHA-256").digest(group.toByteArray(Charsets.UTF_8))
                        .joinToString("") { "%02x".format(it) }
                    val stem = base ?: "${GROUP_PREFIX}group"
                    val id = "${stem}__${digest.take(8)}"
                    if (used.add(id)) id else generateSequence(2) { it + 1 }
                        .map { "${id}_$it" }.first(used::add)
                }
            }
        }
    }
}
