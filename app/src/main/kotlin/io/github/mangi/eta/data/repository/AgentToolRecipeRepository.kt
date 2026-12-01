package io.github.mangi.eta.data.repository

import io.github.mangi.eta.data.model.ToolRecipe
import io.github.mangi.eta.data.model.ToolRecipeConstants
import io.github.mangi.eta.data.model.ToolRecipeParser
import io.github.mangi.eta.data.model.ToolRecipePaths
import io.github.mangi.eta.data.model.ToolRecipeReservedNames
import io.github.mangi.eta.data.model.ToolRecipeShareFormat
import io.github.mangi.eta.data.model.ToolRecipeStep
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject

/**
 * 配方存储与运行时注册表。
 *
 * 配方以 JSON 文件落盘在 `filesDir/tool_recipes/<name>.json`，因此：
 * - 设备重启、App 更新后仍然存在（自进化成果不丢失）
 * - 用户可以直接查看、编辑、删除（可审计）
 * - 不需要数据库迁移
 *
 * 运行开始时读取目录快照，运行中保存的配方可单独查找。
 */
internal class AgentToolRecipeRepository(
    private val rootDir: File,
) {
    private val lock = ReentrantReadWriteLock()
    private var cache: Map<String, ToolRecipe>? = null
    private val revision = MutableStateFlow(0L)
    val changes = revision.asStateFlow()

    private val recipesDir: File get() = rootDir

    private fun invalidateLocked() {
        cache = null
        revision.update { it + 1 }
    }

    /** 全部配方（含未启用）。 */
    fun all(): List<ToolRecipe> = lock.read { cache?.values?.toList() }
        ?: lock.write { loadLocked().values.toList() }

    fun grouped(): Map<String, List<ToolRecipe>> = all().groupBy(ToolRecipe::group).toSortedMap()

    fun setGroupEnabled(group: String, enabled: Boolean): Boolean {
        val normalized = ToolRecipeParser.normalizeGroup(group) ?: return false
        return updateAll { recipe ->
            if (recipe.group == normalized) recipe.copy(enabled = enabled) else recipe
        }
    }

    fun setAllEnabled(enabled: Boolean): Boolean = updateAll { it.copy(enabled = enabled) }

    fun setRecipeGroup(name: String, group: String): SaveResult = lock.write {
        val normalized = ToolRecipeParser.normalizeGroup(group) ?: return invalidGroup()
        val current = loadLocked()[name] ?: return SaveResult.Failed("RECIPE_NOT_FOUND", "配方「$name」已不存在")
        if (current.group == normalized) return SaveResult.Ok(current)
        persistLocked(current.copy(group = normalized), current)
    }

    /** Rename a populated group. An existing destination group receives its recipes. */
    fun renameGroup(oldGroup: String, newGroup: String): Boolean {
        val previous = ToolRecipeParser.normalizeGroup(oldGroup) ?: return false
        val target = ToolRecipeParser.normalizeGroup(newGroup) ?: return false
        return updateAll { recipe ->
            if (recipe.group == previous) recipe.copy(group = target) else recipe
        }
    }

    private fun updateAll(update: (ToolRecipe) -> ToolRecipe): Boolean = lock.write {
        val existing = loadLocked().values
        val updated = existing.map { recipe ->
            val changed = update(recipe)
            if (changed == recipe) recipe else revision(changed, recipe)
        }
        updated == existing.toList() || runCatching { replaceLocked(updated) }.isSuccess
    }

    /** 按名字取配方。 */
    fun find(name: String): ToolRecipe? = all().firstOrNull { it.name == name }

    /** 名字是否已存在（大小写不敏感，避免模型侧近似重名）。 */
    fun exists(name: String): Boolean = all().any { it.name.equals(name, ignoreCase = true) }

    /** 名字模糊匹配到的候选（用于歧义时给模型列表而不是猜）。 */
    fun candidates(like: String): List<ToolRecipe> {
        val needle = like.trim().lowercase()
        if (needle.isBlank()) return emptyList()
        return all().filter {
            it.name.lowercase() == needle ||
                it.name.lowercase().contains(needle) ||
                it.description.lowercase().contains(needle)
        }
    }

    /**
     * 保存一份配方。同名覆盖视为「更新」，版本号递增。
     *
     * @return 保存结果：成功返回配方，失败返回错误码与原因。
     */
    fun save(recipe: ToolRecipe): SaveResult = lock.write {
        persistLocked(recipe, previous = loadLocked()[recipe.name])
    }

    fun saveAuthored(recipe: ToolRecipe, expected: ToolRecipe?): SaveResult = lock.write {
        val all = loadLocked()
        val current = all[recipe.name]
        if (expected == null && current != null) {
            return SaveResult.Failed("RECIPE_NAME_TAKEN", "已有同名配方「${recipe.name}」")
        }
        if (expected != null && current?.version != expected.version) {
            return SaveResult.Failed("RECIPE_CHANGED", "配方已更新，请重新读取后再修改")
        }
        val missing = recipe.composedRecipes - all.keys
        if (missing.isNotEmpty()) {
            return SaveResult.Failed("RECIPE_NOT_FOUND", "组合配方不存在：${missing.joinToString()}")
        }
        val prospective = all.values.filterNot { it.name == recipe.name } + recipe
        detectCycle(prospective)?.let { cycle ->
            return SaveResult.Failed("RECIPE_CYCLE", "组合关系成环：${cycle.joinToString(" → ")}")
        }
        persistLocked(recipe.copy(enabled = current?.enabled ?: recipe.enabled), current)
    }

    fun edit(name: String, newName: String, description: String, group: String?): SaveResult = lock.write {
        val current = loadLocked()[name] ?: return SaveResult.Failed("RECIPE_NOT_FOUND", "配方「$name」已不存在")
        rename(name, current.copy(name = newName, description = description, group = group ?: current.group))
    }

    /** 改名与所有 compose 引用一起提交。 */
    fun rename(from: String, updated: ToolRecipe): SaveResult = lock.write {
        val all = loadLocked()
        val current = all[from] ?: return SaveResult.Failed("RECIPE_NOT_FOUND", "配方「$from」已不存在")
        val group = ToolRecipeParser.normalizeGroup(updated.group) ?: return invalidGroup()
        val to = updated.name
        if (to == from) return persistLocked(updated, previous = current)
        if (!ToolRecipeConstants.TOOL_NAME_PATTERN.matches(to)) {
            return SaveResult.Failed("INVALID_RECIPE_NAME", "配方名必须是 3 到 40 位小写字母、数字或下划线，且以字母开头")
        }
        if (to in ToolRecipeReservedNames.RESERVED) {
            return SaveResult.Failed("RESERVED_RECIPE_NAME", "配方名「$to」与内置能力冲突")
        }
        if (to in all) return SaveResult.Failed("RECIPE_NAME_TAKEN", "已有同名配方「$to」")
        val renamed = revision(updated.copy(group = group), current)
        val rewired = all.values.filterNot { it.name == from }.map { recipe ->
            if (from !in recipe.composedRecipes) recipe else revision(recipe.copy(
                steps = recipe.steps.map { step ->
                    if (step is ToolRecipeStep.Compose && step.recipe == from) step.copy(recipe = to) else step
                },
            ), recipe)
        }
        runCatching { replaceLocked(rewired + renamed) }.fold(
            onSuccess = { SaveResult.Ok(renamed) },
            onFailure = { SaveResult.Failed("RECIPE_SAVE_FAILED", "配方写入磁盘失败：$to") },
        )
    }

    private fun revision(recipe: ToolRecipe, previous: ToolRecipe?): ToolRecipe = recipe.copy(
        version = (previous?.version ?: 0) + 1,
        createdAtMillis = previous?.createdAtMillis ?: recipe.createdAtMillis,
        updatedAtMillis = System.currentTimeMillis(),
    )

    private fun persistLocked(
        recipe: ToolRecipe,
        previous: ToolRecipe?,
    ): SaveResult {
        if (previous == null && loadLocked().size >= ToolRecipeConstants.MAX_STORED_RECIPES) {
            return SaveResult.Failed(
                "RECIPE_LIMIT_REACHED",
                "设备上已有 ${ToolRecipeConstants.MAX_STORED_RECIPES} 份配方；" +
                    "先停用或删除用不上的，再创建新的，不要反复尝试",
            )
        }
        val group = ToolRecipeParser.normalizeGroup(recipe.group) ?: return invalidGroup()
        val toPersist = revision(recipe.copy(group = group), previous)
        val file = fileFor(toPersist.name)
        val payload = serialize(toPersist)
        val temp = File(recipesDir, "${toPersist.name}.json.tmp")
        val written = runCatching {
            recipesDir.mkdirs()
            try {
                temp.writeText(payload.toString())
                try {
                    Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
            } finally {
                temp.delete()
            }
        }.isSuccess
        if (!written) {
            return SaveResult.Failed("RECIPE_SAVE_FAILED", "配方写入磁盘失败：${toPersist.name}")
        }
        invalidateLocked()
        return SaveResult.Ok(toPersist)
    }

    /** 删除配方。 */
    fun delete(name: String): Boolean {
        lock.write {
            val file = fileFor(name)
            val removed = !file.exists() || file.delete()
            invalidateLocked()
            return removed
        }
    }

    /** 启用或停用配方。 */
    fun setEnabled(name: String, enabled: Boolean): ToolRecipe? = lock.write {
        val current = loadLocked()[name] ?: return null
        when (val result = persistLocked(current.copy(enabled = enabled), current)) {
            is SaveResult.Ok -> result.recipe
            is SaveResult.Failed -> null
        }
    }

    /** 分享导入在同一份目录快照上检查重名、组合依赖和环。 */
    fun importShared(raw: String): Int = lock.write {
        val imported = ToolRecipeShareFormat.decode(raw)
        val existing = loadLocked()
        val duplicate = imported.firstOrNull { it.name in existing }
        require(duplicate == null) { "已有同名配方「${duplicate?.name}」" }
        val combined = existing.values + imported
        require(combined.size <= ToolRecipeConstants.MAX_STORED_RECIPES) { "配方数量超过上限" }
        val names = combined.mapTo(hashSetOf()) { it.name }
        val missing = imported.flatMap { it.composedRecipes }.filterNot { it in names }.distinct()
        require(missing.isEmpty()) { "组合配方不存在：${missing.joinToString()}" }
        require(detectCycle(combined) == null) { "组合配方存在循环" }
        replaceLocked(combined)
        imported.size
    }

    fun backupEntries(): List<String> = all().map { serialize(it).toString() }

    fun decodeBackup(entries: List<String>): List<ToolRecipe> {
        require(entries.size <= ToolRecipeConstants.MAX_STORED_RECIPES) { "配方数量超过上限" }
        val names = mutableSetOf<String>()
        val recipes = entries.map { entry ->
            val raw = JSONObject(entry)
            val parsed = ToolRecipeParser.parse(raw)
            require(parsed is ToolRecipeParser.ParseResult.Ok) { "备份中有无效配方" }
            require(names.add(parsed.value.name)) { "备份中有同名配方：${parsed.value.name}" }
            storedMetadata(parsed.value, raw)
        }
        require(detectCycle(recipes) == null) { "备份中的组合配方存在循环" }
        return recipes
    }

    fun restoreBackup(recipes: List<ToolRecipe>) = lock.write { replaceLocked(recipes) }

    private fun replaceLocked(recipes: List<ToolRecipe>) {
        val parent = checkNotNull(recipesDir.parentFile)
        Files.createDirectories(parent.toPath())
        val staging = Files.createTempDirectory(parent.toPath(), "tool-recipes-").toFile()
        val previous = File(staging, "previous")
        val replacement = File(staging, "replacement")
        try {
            check(replacement.mkdir())
            recipes.forEach { recipe ->
                File(replacement, "${recipe.name}.json").writeText(serialize(recipe).toString())
            }
            if (recipesDir.exists()) check(recipesDir.renameTo(previous))
            if (!replacement.renameTo(recipesDir)) {
                if (previous.exists()) check(previous.renameTo(recipesDir))
                error("配方目录写入失败")
            }
            invalidateLocked()
        } finally {
            if (recipesDir.exists() || !previous.exists()) staging.deleteRecursively()
        }
    }

    /**
     * 把已启用的配方投影成模型可见的 function schema。
     *
     * 无 Root 时，需要 Root 的配方不会出现在列表里——沿用 Eta 现有的
     * 「无 Root 就对模型隐藏」范式，避免模型必然失败地调用。
     */
    fun visibleRecipes(
        recipes: List<ToolRecipe>,
        rootAvailable: Boolean,
        toolEnabled: (String) -> Boolean,
    ): List<ToolRecipe> {
        val rootNeeding = if (rootAvailable) emptySet() else rootDependentRecipes(recipes)
        return recipes.filter { it.enabled && it.name !in rootNeeding && toolEnabled(it.modelToolName) }
    }

    /**
     * 计算「组合链上需要 Root」的配方名集合。
     *
     * 若 A 组合了 B，而 B 里有 root_shell，则 A 也需要 Root。
     * 组合图可能有环，按可达性做带访问集的遍历。
     */
    fun rootDependentRecipes(recipes: List<ToolRecipe>): Set<String> {
        val byName = recipes.associateBy { it.name }
        val directRoot = recipes.filter { it.requiresRoot }.map { it.name }.toSet()
        // 自身含 root_shell 的配方也在集合内；再沿组合链把上游一并纳入。
        val result = directRoot.toMutableSet()
        recipes.forEach { recipe ->
            val visited = mutableSetOf<String>()
            val stack = ArrayDeque<String>()
            stack.addAll(recipe.composedRecipes)
            while (stack.isNotEmpty()) {
                val current = stack.removeLast()
                if (!visited.add(current)) continue
                if (current in directRoot) {
                    result += recipe.name
                    break
                }
                byName[current]?.composedRecipes?.forEach { stack.addLast(it) }
            }
        }
        return result
    }

    /**
     * 校验组合链是否成环。
     *
     * @return 成环时返回涉及的配方名链，否则返回 null。
     */
    fun detectCycle(recipes: List<ToolRecipe>): List<String>? {
        val byName = recipes.associateBy { it.name }
        recipes.forEach { recipe ->
            val path = mutableListOf<String>()
            val onPath = mutableSetOf<String>()
            if (findCycle(recipe.name, byName, path, onPath)) return path.toList()
        }
        return null
    }

    private fun findCycle(
        name: String,
        byName: Map<String, ToolRecipe>,
        path: MutableList<String>,
        onPath: MutableSet<String>,
    ): Boolean {
        if (onPath.contains(name)) return true
        val recipe = byName[name] ?: return false
        onPath.add(name)
        path.add(name)
        recipe.composedRecipes.forEach { composed ->
            if (findCycle(composed, byName, path, onPath)) return true
        }
        path.removeAt(path.size - 1)
        onPath.remove(name)
        return false
    }

    private fun loadLocked(): Map<String, ToolRecipe> {
        cache?.let { return it }
        val loaded = linkedMapOf<String, ToolRecipe>()
        val dir = recipesDir
        if (dir.exists() && dir.isDirectory) {
            dir.listFiles { file -> file.isFile && file.name.endsWith(".json") }
                ?.sortedBy { it.name }
                ?.forEach { file ->
                    val parsed = runCatching { parseStored(file) }.getOrNull()
                    if (parsed != null) loaded[parsed.name] = parsed
                }
        }
        cache = loaded
        return loaded
    }

    private fun parseStored(file: File): ToolRecipe? {
        val raw = JSONObject(file.readText())
        val parsed = ToolRecipeParser.parse(raw) as? ToolRecipeParser.ParseResult.Ok ?: return null
        return storedMetadata(parsed.value, raw).takeIf { file.name == "${it.name}.json" }
    }

    private fun storedMetadata(recipe: ToolRecipe, raw: JSONObject): ToolRecipe = recipe.copy(
        enabled = raw.optBoolean("enabled", true),
        version = raw.optInt("version", 1),
        createdAtMillis = raw.optLong("created_at_ms", 0L),
        updatedAtMillis = raw.optLong("updated_at_ms", 0L),
    )

    private fun serialize(recipe: ToolRecipe): JSONObject = ToolRecipeShareFormat.entryOf(recipe)
        .put("enabled", recipe.enabled)
        .put("version", recipe.version)
        .put("created_at_ms", recipe.createdAtMillis)
        .put("updated_at_ms", recipe.updatedAtMillis)

    private fun invalidGroup(): SaveResult.Failed =
        SaveResult.Failed("INVALID_RECIPE_GROUP", "分组名最多 40 字符，只能使用字母、数字、空格、下划线和连字符")

    private fun fileFor(name: String): File = File(recipesDir, "$name.json")

    companion object {
        @Volatile
        private var instance: AgentToolRecipeRepository? = null

        /**
         * 进程级唯一实例。
         *
         * 管理页与 agent 运行期必须共用同一份缓存：否则用户在设置页停用/删除配方后，
         * agent 那一侧仍拿着自己的旧缓存，模型会继续看到已被用户收回的工具。
         *
         * @param context 任意 Context，内部只用 applicationContext 取 filesDir。
         */
        fun get(context: android.content.Context): AgentToolRecipeRepository =
            instance ?: synchronized(this) {
                instance ?: AgentToolRecipeRepository(
                    ToolRecipePaths.directory(context.applicationContext),
                ).also { instance = it }
            }

    }

    /** 保存结果。 */
    sealed interface SaveResult {
        data class Ok(val recipe: ToolRecipe) : SaveResult
        data class Failed(val code: String, val message: String) : SaveResult
    }
}
