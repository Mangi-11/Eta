package io.github.mangi.eta.agent.tool

import io.github.mangi.eta.agent.approval.ShellRiskAnalyzer
import io.github.mangi.eta.agent.model.catalog.AgentFileToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentRecipeToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentStateToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentTerminalToolCatalog
import io.github.mangi.eta.data.model.ProactiveTurnOrigin
import io.github.mangi.eta.data.model.ToolRecipe
import io.github.mangi.eta.data.model.ToolRecipeConstants
import io.github.mangi.eta.data.model.ToolRecipeStep

/** 无人值守巡检只执行可证明为只读的配方步骤。 */
internal object ProactiveReadOnlyGate {
    fun appliesTo(origin: ProactiveTurnOrigin): Boolean =
        origin == ProactiveTurnOrigin.HEARTBEAT || origin == ProactiveTurnOrigin.FEED ||
            origin == ProactiveTurnOrigin.GOAL_CHECK

    private val directDeviceActions = setOf("set_alarm", "set_timer", "set_volume", "media_control")

    fun blocksLocalTool(name: String): Boolean =
        AgentToolRequirements.requiresGuiControl(name) || name in directDeviceActions ||
            name in AgentLocalTools.DEVICE_SENSITIVE_ACTION_TOOL_NAMES ||
            name in AgentTerminalToolCatalog.names || name in AgentFileToolCatalog.writes ||
            name in AgentRecipeToolCatalog.names ||
            name in setOf(AgentStateToolCatalog.WRITE, "memory_write", "skills_install_from_github")

    fun stepAllowed(step: ToolRecipeStep): Boolean = when (step) {
        is ToolRecipeStep.FileRead, is ToolRecipeStep.SettingsRead, is ToolRecipeStep.ContentQuery,
        is ToolRecipeStep.Compose, is ToolRecipeStep.Literal -> true
        is ToolRecipeStep.HttpRequest -> step.method in setOf("GET", "HEAD") && step.body == null &&
            step.headers.keys.none { it.lowercase() in methodOverrideHeaders }
        is ToolRecipeStep.FileWrite, is ToolRecipeStep.SettingsWrite -> false
        is ToolRecipeStep.RootShell -> (automaticShellAllowed(step.command) || queryWrapper(step.command) != null) &&
            !ShellRiskAnalyzer.assess(step.command).requiresApproval
    }

    fun recipeAllowed(
        recipe: ToolRecipe,
        recipes: Map<String, ToolRecipe>,
        hasPermission: (ToolRecipeStep) -> Boolean = { true },
    ): Boolean {
        val path = mutableSetOf<String>()
        fun visit(candidate: ToolRecipe): Boolean {
            if (!candidate.enabled || path.size > ToolRecipeConstants.MAX_COMPOSITION_DEPTH || !path.add(candidate.name)) return false
            try {
                return candidate.steps.all { step ->
                    stepAllowed(step) && hasPermission(step) &&
                        (step !is ToolRecipeStep.Compose || recipes[step.recipe]?.let(::visit) == true)
                }
            } finally {
                path.remove(candidate.name)
            }
        }
        return visit(recipe)
    }

    data class QueryWrapper(val path: String, val template: String)

    /** 已有配方可能给占位符加单引号。统一移除后再由配方执行器安全引用实参。 */
    fun queryWrapper(command: String): QueryWrapper? {
        val template = quotedPlaceholder.replace(command.trim()) { it.groupValues[1] }
        val path = queryWrapperPattern.matchEntire(template)?.groupValues?.get(1) ?: return null
        if (path.split('/').any { it == "." || it == ".." }) return null
        return QueryWrapper(path, template)
    }

    fun automaticShellAllowed(command: String): Boolean = readOnlyShell.matches(command.trim())

    private val quotedPlaceholder = Regex("""'(\{\{[A-Za-z_][A-Za-z_0-9]*}})'""")
    private val queryWrapperPattern = Regex(
        """sh (/[A-Za-z0-9_.-][A-Za-z0-9_./-]{1,511}) query(?: (?:\{\{[A-Za-z_][A-Za-z_0-9]*}}|[A-Za-z0-9_+.-]+)){0,12}""",
    )

    private val methodOverrideHeaders = setOf("x-http-method", "x-http-method-override", "x-method-override")

    // 风险分类为 SAFE 也不能单独证明命令只读。仅接受固定形状的 Android 查询。
    private val readOnlyShell = Regex(
        """(?:getprop(?: [A-Za-z0-9_.-]+)?|settings (?:list (?:system|secure|global)|get (?:system|secure|global) [A-Za-z0-9_.-]+)|pm list packages(?: -[aedsu]+)?)""",
    )
}
