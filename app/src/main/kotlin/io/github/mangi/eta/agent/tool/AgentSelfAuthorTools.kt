package io.github.mangi.eta.agent.tool

import io.github.mangi.eta.agent.model.catalog.AgentRecipeToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentToolGroupCatalog
import io.github.mangi.eta.data.model.ToolRecipe
import io.github.mangi.eta.data.model.ToolRecipeConstants
import io.github.mangi.eta.data.model.ToolRecipeParser
import io.github.mangi.eta.data.model.ToolRecipeStep
import io.github.mangi.eta.data.model.ToolRecipeTemplate
import io.github.mangi.eta.data.repository.AgentToolRecipeRepository
import org.json.JSONArray
import org.json.JSONObject

/** Model-facing authoring and inventory tools for declarative recipes. */
internal class AgentSelfAuthorTools(
    private val store: AgentToolRecipeRepository,
    private val rootAvailable: () -> Boolean = { false },
    private val recipeGroupsDeferred: Boolean = false,
) {
    companion object {
        const val AUTHOR_TOOL = AgentRecipeToolCatalog.AUTHOR_TOOL
        const val LIST_TOOLS = AgentRecipeToolCatalog.LIST_RECIPES

        private const val MAX_CANDIDATES = 10
    }

    fun execute(name: String, args: JSONObject): String? = when (name) {
        AgentRecipeToolCatalog.DELETE_RECIPE -> delete(args)
        AUTHOR_TOOL -> author(args)
        LIST_TOOLS -> list(args)
        else -> null
    }

    /**
     * 列出配方。
     *
     * @param args 可选 `name` 过滤
     */
    private fun list(args: JSONObject): String {
        val filter = args.optString("name").trim()
        val all = store.all()
        val rootNeeding = store.rootDependentRecipes(all)
        val groupIds = RecipeRunSnapshot.groupIds(all.map(ToolRecipe::group))
        val grouped = if (args.has("group")) {
            val raw = args.opt("group") as? String
                ?: return error("INVALID_RECIPE_GROUP", "group 必须是分组名称或 group_id")
            val trimmed = raw.trim()
            if (trimmed.startsWith(ToolRecipeConstants.GROUP_PREFIX)) {
                all.filter { groupIds[it.group] == trimmed }
            } else {
                val group = ToolRecipeParser.normalizeGroup(raw)
                    ?: return error("INVALID_RECIPE_GROUP", "group 必须是分组名称或 group_id")
                all.filter { it.group == group }
            }
        } else all
        val matched = grouped.filter { filter.isEmpty() || it.name.equals(filter, ignoreCase = true) }
        if (filter.isNotEmpty() && matched.isEmpty()) {
            val candidates = store.candidates(filter).filter { it in grouped }
            if (candidates.isNotEmpty()) return ambiguous(filter, candidates)
            return error("RECIPE_NOT_FOUND", "没有名为「$filter」的配方")
        }
        return JSONObject()
            .put("ok", true)
            .put("action", "list")
            .put("count", matched.size)
            .put("total", all.size)
            .put("recipes", JSONArray(matched.map { ToolRecipeSummary.of(it, rootNeeding, groupIds.getValue(it.group)) }))
            .put(
                "note",
                if (recipeGroupsDeferred) {
                    "可直接调用已公开的 recipe_<name>；按需加载的配方请先用 tools_use_group 打开 group_id，再用 tool_call 调用。"
                } else {
                    "可直接调用已公开的 recipe_<name>。"
                },
            )
            .toString()
    }

    /**
     * 新建 / 更新 / 删除 / 启停配方。
     *
     * @param args.action create / update / delete / enable / disable
     */
    private fun author(args: JSONObject): String {
        val action = args.optString("action").trim().lowercase()
        return when (action) {
            "create" -> create(args)
            "update" -> update(args)
            "delete" -> delete(args)
            "enable" -> setEnabled(args, true)
            "disable" -> setEnabled(args, false)
            else -> error(
                "INVALID_ARGUMENT",
                "action 必须是 create / update / delete / enable / disable",
            )
        }
    }

    private fun create(args: JSONObject): String {
        val name = args.optString("name").trim()
        if (name.isBlank()) {
            return error("INVALID_ARGUMENT", "create 需要提供 name")
        }
        if (store.exists(name)) {
            val candidates = store.candidates(name)
            return ambiguous(name, candidates)
        }
        return persist(args, isCreate = true)
    }

    private fun update(args: JSONObject): String {
        val name = args.optString("name").trim()
        if (name.isBlank()) {
            return error("INVALID_ARGUMENT", "update 需要提供 name")
        }
        val existing = store.find(name)
            ?: return error("RECIPE_NOT_FOUND", "没有名为「$name」的配方；先用 list 看看有哪些")
        return persist(args, isCreate = false, existing = existing)
    }

    private fun delete(args: JSONObject): String {
        val name = args.optString("name").trim()
        if (name.isBlank()) {
            return error("INVALID_ARGUMENT", "delete 需要提供 name")
        }
        if (!store.exists(name)) {
            return error("RECIPE_NOT_FOUND", "没有名为「$name」的配方")
        }
        // 删除前先看谁在组合它，避免留下悬空引用。
        val dependents = store.all().filter { it.name != name && name in it.composedRecipes }
        val removed = store.delete(name)
        if (!removed) {
            return error("RECIPE_DELETE_FAILED", "删除失败：$name")
        }
        return JSONObject()
            .put("ok", true)
            .put("action", "delete")
            .put("name", name)
            .put("removed_from_model", true)
            .apply {
                if (dependents.isNotEmpty()) {
                    put(
                        "warning",
                        "这些配方组合了「$name」，现在会失败，请更新它们：${dependents.joinToString(", ")}",
                    )
                }
            }
            .put("note", "该配方已从下一轮的模型工具列表中移除")
            .toString()
    }

    private fun setEnabled(args: JSONObject, enabled: Boolean): String {
        val name = args.optString("name").trim()
        if (name.isBlank()) {
            return error("INVALID_ARGUMENT", "${if (enabled) "enable" else "disable"} 需要提供 name")
        }
        if (!store.exists(name)) {
            return error("RECIPE_NOT_FOUND", "没有名为「$name」的配方")
        }
        val updated = store.setEnabled(name, enabled)
            ?: return error("RECIPE_SAVE_FAILED", "更新失败：$name")
        return JSONObject()
            .put("ok", true)
            .put("action", if (enabled) "enable" else "disable")
            .put("name", updated.name)
            .put("enabled", updated.enabled)
            .put(
                "note",
                if (enabled) {
                    "配方已启用，下次运行将按工具加载设置公开。"
                } else {
                    "该配方已从下一轮的模型工具列表中移除"
                },
            )
            .toString()
    }

    /**
     * 校验并保存配方。
     *
     * 这里做三件模型看不到但很关键的事：
     * 1. 组合环检测
     * 2. 组合目标的 Root 需求推导（用于无 Root 时对模型隐藏）
     * 3. 参数占位符与 schema 的一致性检查（避免模型写了永远填不上的模板）
     */
    private fun persist(args: JSONObject, isCreate: Boolean, existing: ToolRecipe? = null): String {
        val rawDefinition = args.optJSONObject("recipe")
            ?: return error(
                "INVALID_ARGUMENT",
                "需要提供 recipe 对象，含 name / description / parameters / steps",
            )
        val definition = JSONObject(rawDefinition.toString()).apply {
            if (!has("group")) {
                put("group", if (args.has("group")) args.get("group") else existing?.group ?: ToolRecipeConstants.DEFAULT_GROUP)
            }
        }
        val existingNames = store.all().mapTo(hashSetOf()) { it.name }

        when (val parsed = ToolRecipeParser.parse(
            raw = definition,
            existingNames = existingNames,
            nowMillis = System.currentTimeMillis(),
        )) {
            is ToolRecipeParser.ParseResult.Invalid -> return error(parsed.code, parsed.message)
            is ToolRecipeParser.ParseResult.Ok -> {
                val recipe = parsed.value
                if (recipe.name != args.optString("name").trim()) {
                    return error("INVALID_RECIPE_NAME", "name 与 recipe.name 必须一致")
                }

                // 占位符必须在 parameters 里声明，否则模板永远填不上。
                val declared = recipe.parameters.optJSONObject("properties")?.keys()?.asSequence()?.toSet()
                    ?: emptySet()
                val used = recipe.steps.flatMap { step ->
                    when (step) {
                        is ToolRecipeStep.HttpRequest -> ToolRecipeTemplate.placeholders(step.url) +
                            ToolRecipeTemplate.placeholders(step.body.orEmpty()) +
                            step.headers.values.flatMap { ToolRecipeTemplate.placeholders(it) }
                        is ToolRecipeStep.RootShell -> ToolRecipeTemplate.placeholders(step.command)
                        is ToolRecipeStep.SettingsRead -> ToolRecipeTemplate.placeholders(step.key)
                        is ToolRecipeStep.SettingsWrite -> ToolRecipeTemplate.placeholders(step.key) +
                            ToolRecipeTemplate.placeholders(step.value)
                        is ToolRecipeStep.FileRead -> ToolRecipeTemplate.placeholders(step.path)
                        is ToolRecipeStep.FileWrite -> ToolRecipeTemplate.placeholders(step.path) +
                            ToolRecipeTemplate.placeholders(step.content)
                        is ToolRecipeStep.ContentQuery -> ToolRecipeTemplate.placeholders(step.uri) +
                            ToolRecipeTemplate.placeholders(step.projection.orEmpty()) +
                            ToolRecipeTemplate.placeholders(step.selection.orEmpty())
                        is ToolRecipeStep.Compose -> emptySet()
                        is ToolRecipeStep.Literal -> ToolRecipeTemplate.placeholders(step.text)
                    }
                }.toSet()
                val undeclared = used - declared
                if (undeclared.isNotEmpty()) {
                    return error(
                        "RECIPE_UNDECLARED_PARAMETER",
                        "步骤里用到这些占位符，但 parameters 没声明：${undeclared.joinToString(", ")}；" +
                            "请把它们加进 parameters.properties",
                    )
                }

                val saved = when (val result = store.saveAuthored(recipe, existing)) {
                    is AgentToolRecipeRepository.SaveResult.Failed -> return error(result.code, result.message)
                    is AgentToolRecipeRepository.SaveResult.Ok -> result.recipe
                }
                val all = store.all()
                val needsRoot = saved.name in store.rootDependentRecipes(all)
                val groupId = RecipeRunSnapshot.groupIds(all.map(ToolRecipe::group)).getValue(saved.group)

                return JSONObject()
                    .put("ok", true)
                    .put("action", if (isCreate) "create" else "update")
                    .put("name", saved.name)
                    .put("tool_name", saved.modelToolName)
                    .put("group", saved.group)
                    .put("group_id", groupId)
                    .put("version", saved.version)
                    .put("requires_root", needsRoot)
                    .put("enabled", saved.enabled)
                    .put("parameters", saved.parameters)
                    .put("call_via", AgentToolGroupCatalog.CALL)
                    .put(
                        "note",
                        when {
                            needsRoot && !rootAvailable() -> "已保存。该配方需要 Root 授权。"
                            !saved.enabled -> "已保存。该配方目前处于停用状态。"
                            else -> "已保存。下一轮起用 tool_call 调用：name=${saved.modelToolName}，arguments 按 parameters 填写。"
                        },
                    )
                    .toString()
            }
        }
    }

    /** 名字命中多个时返回候选，让模型自己选，不替它猜。 */
    private fun ambiguous(name: String, candidates: List<ToolRecipe>): String {
        val items = JSONArray()
        candidates.take(MAX_CANDIDATES).forEach { recipe ->
            items.put(
                JSONObject()
                    .put("name", recipe.name)
                    .put("tool_name", recipe.modelToolName)
                    .put("description", recipe.description)
                    .put("enabled", recipe.enabled),
            )
        }
        return JSONObject()
            .put("ok", false)
            .put("code", "RECIPE_AMBIGUOUS")
            .put("message", "「$name」匹配到多个配方或已存在；用下面的确切 name 再调一次，不要重复同样的调用")
            .put("candidates", items)
            .toString()
    }

    private fun error(code: String, message: String): String =
        JSONObject()
            .put("ok", false)
            .put("code", code)
            .put("message", message)
            .toString()
}
