package io.github.mangi.eta.agent.model.catalog

import io.github.mangi.eta.agent.terminal.files.FileToolSearch
import org.json.JSONArray
import org.json.JSONObject

internal object AgentFileToolCatalog {
    val names = setOf("read_file", "write_file", "edit_file", "stat_file", "list_directory", "glob_files", "grep_files")

    fun appendTo(tools: JSONArray) {
        tools.put(
            tool(
                "read_file",
                "Read a UTF-8 text file with optional line or byte pagination. Use returned next_offset_bytes or next_line to continue; use read_image for images.",
                properties()
                    .put("path", path())
                    .put("offset_bytes", integer("Byte offset (default 0; use prior next_offset_bytes to continue).", 0))
                    .put("max_bytes", integer("Max bytes per call (default 50000, max 65536).", 4, 65_536))
                    .put("start_line", integer("Optional 1-indexed start line (leave offset_bytes unset/0).", 1))
                    .put("max_lines", integer("Max lines to return (default 2000, max 2000; also byte-capped).", 1, 2_000)),
                listOf("path"),
            ),
        )
        tools.put(
            tool(
                "write_file",
                "Create, overwrite, or append a UTF-8 file (creates parent directories automatically). Prefer edit_file for targeted edits.",
                properties()
                    .put("path", path())
                    .put("content", JSONObject().put("type", "string").put("description", "UTF-8 text content to write."))
                    .put("append", JSONObject().put("type", "boolean").put("default", false)),
                listOf("path", "content"),
            ),
        )
        val editItem = JSONObject()
            .put("type", "object")
            .put(
                "properties",
                JSONObject()
                    .put("old_text", JSONObject().put("type", "string").put("minLength", 1).put("description", "Exact text to replace (must match uniquely in the original file)."))
                    .put("new_text", JSONObject().put("type", "string").put("description", "Replacement text (empty string deletes the match).")),
            )
            .put("required", JSONArray(listOf("old_text", "new_text")))
            .put("additionalProperties", false)
        tools.put(
            tool(
                "edit_file",
                "Make targeted exact-text replacements in a UTF-8 file. Pass edits for one or multiple disjoint edits against the original file in a single call, or old_text/new_text for a single edit (with optional replace_all=true). Fails without modifying the file if any match is missing, ambiguous, or overlapping.",
                properties()
                    .put("path", path())
                    .put(
                        "edits",
                        JSONObject()
                            .put("type", "array")
                            .put("minItems", 1)
                            .put("items", editItem)
                            .put("description", "One or more non-overlapping replacements matched against the original file. Merge nearby changes into one edit."),
                    )
                    .put("old_text", JSONObject().put("type", "string").put("minLength", 1).put("description", "Single-edit shorthand: exact text to match."))
                    .put("new_text", JSONObject().put("type", "string").put("description", "Single-edit shorthand: replacement text (empty string deletes)."))
                    .put("replace_all", JSONObject().put("type", "boolean").put("default", false).put("description", "Single-edit shorthand: replace all occurrences of old_text.")),
                listOf("path"),
            ),
        )
        tools.put(
            tool(
                "stat_file",
                "Get canonical path, kind, and size of a file or directory without reading content.",
                properties().put("path", path()),
                listOf("path"),
            ),
        )
        tools.put(
            tool(
                "list_directory",
                "List direct directory entries with pagination. Pass next_offset for subsequent pages until has_more=false.",
                properties()
                    .put("path", path())
                    .put("show_hidden", JSONObject().put("type", "boolean").put("default", false))
                    .put("limit", integer("Raw entries per page (default 80).", 1, 200))
                    .put("offset", integer("Pagination offset (default 0; use next_offset).", 0)),
                emptyList(),
            ),
        )
        tools.put(
            tool(
                "glob_files",
                "Recursively match files by glob pattern (*, ?, **), skipping hidden dirs and symlinked dirs by default. Pass returned cursor unchanged to continue.",
                properties()
                    .put("path", path())
                    .put("pattern", text("Pattern relative to search dir, e.g. **/*.json.", 500).put("minLength", 1))
                    .put("limit", integer("Max entries (default 80).", 1, 200))
                    .put("cursor", text("Opaque cursor from prior call (keep other args unchanged).", FileToolSearch.MAX_CURSOR_CHARS))
                    .put("include_hidden", JSONObject().put("type", "boolean").put("default", false)),
                listOf("pattern"),
            ),
        )
        tools.put(
            tool(
                "grep_files",
                "Search literal text in UTF-8 files (case-sensitive by default; no external rg required). Bounded scan with cursor pagination; skips binaries and unreadable files.",
                properties()
                    .put("path", path())
                    .put("query", text("Literal text to search (not regex).", 500).put("minLength", 1))
                    .put("glob", text("File glob relative to dir (default **/*).", 500))
                    .put("limit", integer("Max matches (default 50).", 1, 200))
                    .put("cursor", text("Opaque cursor from prior call (keep other args unchanged).", FileToolSearch.MAX_CURSOR_CHARS))
                    .put("case_sensitive", JSONObject().put("type", "boolean").put("default", true))
                    .put("include_hidden", JSONObject().put("type", "boolean").put("default", false)),
                listOf("query"),
            ),
        )
    }

    private fun properties(): JSONObject = JSONObject()
        .put(
            "environment",
            JSONObject().put("type", "string").put("enum", JSONArray(listOf("android", "linux")))
                .put("description", "Target environment (default android; pass linux for Linux paths)."),
        )
        .put(
            "identity",
            JSONObject().put("type", "string").put("enum", JSONArray(listOf("user", "root")))
                .put("description", "Optional host identity (android defaults to root if granted, else user)."),
        )
        .put("cwd", text("Optional working directory (default environment workspace).", 4096))

    private fun path(): JSONObject = text("Absolute or cwd-relative filesystem path (content URIs not supported).", 4096)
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
