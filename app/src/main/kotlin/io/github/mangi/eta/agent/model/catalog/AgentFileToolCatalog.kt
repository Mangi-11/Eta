package io.github.mangi.eta.agent.model.catalog

import io.github.mangi.eta.agent.terminal.files.FileToolSearch
import org.json.JSONArray
import org.json.JSONObject

internal object AgentFileToolCatalog {
    val names = setOf("read_file", "write_file", "edit_file", "stat_file", "list_directory", "glob_files", "grep_files")

    fun appendTo(tools: JSONArray) {
        tools.put(tool("read_file", "Read a UTF-8 text file. Pass returned next_offset_bytes with expected_revision to continue reading. Supports start_line; use media tools for binaries.", properties()
            .put("path", path())
            .put("offset_bytes", integer("Byte offset (default 0; use prior next_offset_bytes to continue).", 0))
            .put("max_bytes", integer("Per-call byte budget (default and cap 16000).", 4, 262144))
            .put("start_line", integer("Optional 1-indexed start line (leave offset_bytes unset/0; check start_line_reached).", 1))
            .put("max_lines", integer("Max lines to return (default 200; also byte-capped).", 1, 2000))
            .put("expected_revision", revision()), listOf("path")))
        tools.put(tool("write_file", "Create, overwrite, or append a UTF-8 file (creates parent directories). Prefer edit_file for targeted changes. expected_revision guards against concurrent updates.", properties()
            .put("path", path()).put("content", text("Full or appended UTF-8 content (max 512 KiB).", 524288))
            .put("append", JSONObject().put("type", "boolean").put("default", false))
            .put("expected_revision", revision()), listOf("path", "content")))
        tools.put(tool("edit_file", "Replace exact old_text in a UTF-8 file (up to 512 KiB). Must match uniquely unless replace_all=true; fails without writing on zero or ambiguous matches.", properties()
            .put("path", path()).put("old_text", text("Exact existing text to match (non-empty).", 524288).put("minLength", 1))
            .put("new_text", text("Replacement text (empty string deletes the match).", 524288))
            .put("replace_all", JSONObject().put("type", "boolean").put("default", false))
            .put("expected_revision", revision()), listOf("path", "old_text", "new_text")))
        tools.put(tool("stat_file", "Get canonical path, kind, size, and revision of a file or directory without reading content.", properties()
            .put("path", path()), listOf("path")))
        tools.put(tool("list_directory", "List direct directory entries with pagination. Pass the same path, next_offset, and expected_revision for subsequent pages until has_more=false.", properties()
            .put("path", path()).put("show_hidden", JSONObject().put("type", "boolean").put("default", false))
            .put("limit", integer("Raw entries per page (default 80).", 1, 200))
            .put("offset", integer("Pagination offset (default 0; use next_offset).", 0))
            .put("expected_revision", revision()), emptyList()))
        tools.put(tool("glob_files", "Recursively match files by glob pattern (*, ?, **), skipping hidden dirs and symlinked dirs by default. Pass returned cursor unchanged to continue; partial=true means incomplete scan.", properties()
            .put("path", path()).put("pattern", text("Pattern relative to search dir, e.g. **/*.json.", 500).put("minLength", 1))
            .put("limit", integer("Max entries (default 80).", 1, 200))
            .put("cursor", text("Opaque cursor from prior call (keep other args unchanged).", FileToolSearch.MAX_CURSOR_CHARS))
            .put("include_hidden", JSONObject().put("type", "boolean").put("default", false)), listOf("pattern")))
        tools.put(tool("grep_files", "Search literal text in UTF-8 files (case-sensitive by default; no external rg required). Bounded scan with cursor pagination; skips binaries and unreadable files.", properties()
            .put("path", path()).put("query", text("Literal text to search (not regex).", 500).put("minLength", 1))
            .put("glob", text("File glob relative to dir (default **/*).", 500))
            .put("limit", integer("Max matches (default 50).", 1, 200))
            .put("cursor", text("Opaque cursor from prior call (keep other args unchanged).", FileToolSearch.MAX_CURSOR_CHARS))
            .put("case_sensitive", JSONObject().put("type", "boolean").put("default", true))
            .put("include_hidden", JSONObject().put("type", "boolean").put("default", false)), listOf("query")))
    }

    private fun properties(): JSONObject = JSONObject()
        .put("environment", JSONObject().put("type", "string").put("enum", JSONArray(listOf("android", "linux")))
            .put("description", "Target environment (default android; pass linux for Linux paths)."))
        .put("identity", JSONObject().put("type", "string").put("enum", JSONArray(listOf("user", "root")))
            .put("description", "Optional host identity (android defaults to root if granted, else user)."))
        .put("cwd", text("Optional working directory (default environment workspace).", 4096))

    private fun path(): JSONObject = text("Absolute or cwd-relative filesystem path (content URIs not supported).", 4096)
    private fun revision(): JSONObject = text("Prior revision (do not mix across environments or identities).", 256)
    private fun text(description: String, max: Int): JSONObject = JSONObject().put("type", "string").put("description", description).put("maxLength", max)
    private fun integer(description: String, minimum: Int, maximum: Int? = null): JSONObject =
        JSONObject().put("type", "integer").put("description", description).put("minimum", minimum)
            .also { if (maximum != null) it.put("maximum", maximum) }

    private fun tool(name: String, description: String, properties: JSONObject, required: List<String>): JSONObject {
        val schema = JSONObject().put("type", "object").put("properties", properties)
            .put("additionalProperties", false).put("required", JSONArray(required))
        return AgentToolSchema.function(name, description, schema)
    }
}
