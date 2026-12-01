package io.github.mangi.eta.agent.prompt

/** IDs are shared by the editor, persisted overrides, and request snapshots. */
internal enum class SystemPromptSegment(val id: String, val isDynamic: Boolean = false) {
    FULL("full"),
    BASE("base"),
    MODEL_IDENTITY("model_identity", isDynamic = true),
    CORE("core"),
    ROOT_ACCESS("root_access", isDynamic = true),
    GUI_SCREEN("gui_screen"),
    TERMINAL("terminal", isDynamic = true),
    TERMINAL_ENV("terminal_env", isDynamic = true),
    HOSTED_WEB_SEARCH("hosted_web_search"),
    WEB("web"),
    SUBAGENT("subagent"),
    MEMORY("memory"),
    MEMORY_SNAPSHOT("memory_snapshot", isDynamic = true),
    OPENVIKING("openviking"),
    SKILLS_CATALOG("skills_catalog", isDynamic = true),
    SKILLS("skills"),
    DEFERRED_TOOLS("deferred_tools", isDynamic = true),
    OPENVIKING_IDENTITY("openviking_identity", isDynamic = true),
    OPENVIKING_SOUL("openviking_soul", isDynamic = true),
    STATE_SOUL("state_soul", isDynamic = true),
    STATE_USER("state_user", isDynamic = true),
    STATE_HEARTBEAT("state_heartbeat", isDynamic = true);

    val assistantState: Boolean
        get() = this == STATE_SOUL || this == STATE_USER || this == STATE_HEARTBEAT

    val remotePersona: Boolean
        get() = this == OPENVIKING || this == OPENVIKING_IDENTITY || this == OPENVIKING_SOUL
}

internal data class SystemPromptDefault(val segment: SystemPromptSegment, val text: String) {
    fun updateOverride(overrides: Map<String, String>, value: String?): Map<String, String> =
        if (value == null) overrides - segment.id else overrides + (segment.id to value)
}
