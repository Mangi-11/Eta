package io.github.mangi.eta.agent.model.catalog

import io.github.mangi.eta.agent.tool.AgentToolCapabilities
import io.github.mangi.eta.config.Prefs
import org.json.JSONArray

/** 声明模型可见的工具及其 JSON Schema；不包含任何执行逻辑。 */
internal object AgentToolCatalog {
    fun build(
        terminalTools: Boolean,
        browserTools: Boolean,
        deviceDirectTools: Boolean = true,
        deviceSensitiveReadTools: Boolean = false,
        deviceSensitiveActionTools: Boolean = false,
        skillGitHubDiscovery: Boolean = false,
        skillGitHubInstall: Boolean = false,
        memoryTools: Boolean = false,
        memoryWritable: Boolean = true,
        capabilities: AgentToolCapabilities = AgentToolCapabilities(rootAvailable = true),
        localWebSearch: Boolean = true,
        disabledTools: Set<String> = emptySet(),
        openVikingTools: Set<String> = emptySet(),
        stateToolAccess: AssistantStateToolAccess = AssistantStateToolAccess.NONE,
        readOnlyFileTools: Boolean = terminalTools,
        unattendedPatrol: Boolean = false,
    ): JSONArray =
        capabilities.project(JSONArray().also { tools ->
            val mutableTerminalTools = terminalTools && !unattendedPatrol
            AgentContextAppToolCatalog.appendTo(tools)
            AgentGestureToolCatalog.appendTo(tools)
            AgentTextSystemToolCatalog.appendTo(tools)
            AgentDeviceToolCatalog.appendTo(
                tools,
                directTools = deviceDirectTools,
                sensitiveReadTools = deviceSensitiveReadTools,
                sensitiveActionTools = deviceSensitiveActionTools,
                localPatrolTools = !unattendedPatrol || readOnlyFileTools,
            )
            if (browserTools) {
                AgentWebToolCatalog.appendTo(tools, includeSearch = localWebSearch)
                AgentBrowserToolCatalog.appendTo(tools)
            }
            AgentSkillToolCatalog.appendTo(
                tools,
                githubDiscovery = skillGitHubDiscovery,
                githubInstall = skillGitHubInstall && !unattendedPatrol,
            )
            if (memoryTools) AgentMemoryToolCatalog.appendTo(tools, writable = memoryWritable && !unattendedPatrol)
            if (stateToolAccess != AssistantStateToolAccess.NONE) {
                AgentStateToolCatalog.appendTo(tools,
                    writable = memoryWritable && !unattendedPatrol && stateToolAccess == AssistantStateToolAccess.WRITE)
            }
            if (memoryWritable) AgentOpenVikingToolCatalog.appendTo(tools,
                if (unattendedPatrol) openVikingTools.intersect(AgentOpenVikingToolCatalog.reads) else openVikingTools)
            if (readOnlyFileTools) AgentFileVisionToolCatalog.appendTo(tools)
            if (mutableTerminalTools) AgentTerminalToolCatalog.appendTo(tools)
            if (mutableTerminalTools || readOnlyFileTools) {
                AgentFileToolCatalog.appendTo(tools, includeWrites = mutableTerminalTools)
            }
        }).let { projected ->
            if (disabledTools.isEmpty()) {
                projected
            } else {
                JSONArray().also { filtered ->
                    for (index in 0 until projected.length()) {
                        val tool = projected.getJSONObject(index)
                        val name = tool.getJSONObject("function").getString("name")
                        if (Prefs.isToolEnabledInSet(name, disabledTools)) {
                            filtered.put(tool)
                        }
                    }
                }
            }
        }
}
