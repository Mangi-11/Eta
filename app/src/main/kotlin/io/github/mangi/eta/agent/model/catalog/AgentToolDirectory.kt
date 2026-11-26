package io.github.mangi.eta.agent.model.catalog

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.agent.tool.AgentToolCapabilities
import org.json.JSONArray
import org.json.JSONObject

/**
 * 工具目录的唯一构建入口。
 *
 * 请求侧（[AgentModelClient]）与「当前生效提示词」预览共用这一份，
 * 避免两处各写一份 flag 导致"预览 19 个、实际发 34 个"这类对不上。
 */
internal object AgentToolDirectory {
    fun buildForRun(
        config: AgentModelClient.ModelConfig,
        capabilities: AgentToolCapabilities,
        memoryEnabled: Boolean,
        openVikingTools: Set<String>,
        additionalTools: JSONArray,
        recipesViaCall: Boolean,
        memoryWritable: Boolean = true,
        recipeTools: JSONArray = JSONArray(),
        recipesEnabled: Boolean = true,
        toolFilter: ((JSONArray) -> JSONArray)? = null,
        rewriteReply: Boolean = false,
    ): JSONArray = build(
        terminalTools = config.terminalTools,
        browserTools = config.browserTools,
        deviceDirectTools = config.deviceDirectTools,
        deviceSensitiveReadTools = config.deviceSensitiveReadTools,
        deviceSensitiveActionTools = config.deviceSensitiveActionTools,
        skillGitHubDiscovery = true,
        skillGitHubInstall = true,
        memoryTools = memoryEnabled,
        memoryWritable = memoryWritable,
        openVikingTools = openVikingTools,
        capabilities = capabilities,
        localWebSearch = !config.usesHostedWebSearch,
        additionalTools = additionalTools,
        recipeTools = recipeTools,
        recipesEnabled = recipesEnabled,
        recipesViaCall = recipesViaCall,
        toolFilter = toolFilter,
        rewriteReply = rewriteReply,
    )

    fun build(
        terminalTools: Boolean,
        browserTools: Boolean,
        deviceDirectTools: Boolean,
        deviceSensitiveReadTools: Boolean,
        deviceSensitiveActionTools: Boolean,
        skillGitHubDiscovery: Boolean,
        skillGitHubInstall: Boolean,
        memoryTools: Boolean,
        memoryWritable: Boolean,
        capabilities: AgentToolCapabilities,
        localWebSearch: Boolean,
        disabledTools: Set<String> = Prefs.disabledTools(),
        additionalTools: JSONArray? = null,
        restrictedToolNames: Set<String>? = null,
        rewriteReply: Boolean = false,
        recipeTools: JSONArray = JSONArray(),
        recipesEnabled: Boolean = memoryWritable,
        recipesViaCall: Boolean = false,
        toolFilter: ((JSONArray) -> JSONArray)? = null,
        openVikingTools: Set<String> = emptySet(),
    ): JSONArray {
        if (rewriteReply) return JSONArray()
        val tools = AgentToolCatalog.build(
            terminalTools = terminalTools,
            browserTools = browserTools,
            deviceDirectTools = deviceDirectTools,
            deviceSensitiveReadTools = deviceSensitiveReadTools,
            deviceSensitiveActionTools = deviceSensitiveActionTools,
            skillGitHubDiscovery = skillGitHubDiscovery,
            skillGitHubInstall = skillGitHubInstall,
            memoryTools = memoryTools,
            memoryWritable = memoryWritable,
            capabilities = capabilities,
            localWebSearch = localWebSearch,
            disabledTools = disabledTools,
            openVikingTools = openVikingTools,
        )
        if (recipesEnabled) {
            AgentRecipeToolCatalog.appendTo(tools, recipesViaCall)
            if (!recipesViaCall) schemas(recipeTools).values.forEach(tools::put)
        }
        additionalTools?.let { schemas(it).values.forEach(tools::put) }
        val permitted = JSONArray()
        schemas(tools).forEach { (name, schema) ->
            if (Prefs.isToolEnabledInSet(name, disabledTools) &&
                (restrictedToolNames == null || name in restrictedToolNames)) {
                permitted.put(schema)
            }
        }
        return toolFilter?.invoke(permitted) ?: permitted
    }

    fun schemas(tools: JSONArray): Map<String, JSONObject> = buildMap {
        for (index in 0 until tools.length()) {
            val schema = tools.getJSONObject(index)
            put(schema.getJSONObject("function").getString("name"), schema)
        }
    }
}
