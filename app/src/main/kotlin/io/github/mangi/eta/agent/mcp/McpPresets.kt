package io.github.mangi.eta.agent.mcp

/**
 * Well-known remote MCP endpoints offered as quick-fill presets in the Add server dialog.
 * No credentials are stored here; these servers use OAuth browser sign-in.
 */
internal object McpPresets {
    data class Preset(val name: String, val url: String)

    val all: List<Preset> = listOf(
        Preset("Linear", "https://mcp.linear.app/mcp"),
        Preset("Composio", "https://connect.composio.dev/mcp"),
    )
}
