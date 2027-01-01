package io.github.mangi.eta.agent.model.catalog

import org.json.JSONArray
import org.json.JSONObject

/** 公开网页搜索与静态正文读取不改变共享浏览器会话。 */
internal object AgentWebToolCatalog {
    fun appendTo(tools: JSONArray, includeSearch: Boolean = true) {
        if (includeSearch) tools.put(AgentToolSchema.function(
            name = "web_search",
            description = "Search public web pages, returning titles, URLs, and snippets. Supports site:, -site:, and quoted phrases. Use fetch_url for full page text, and report rate limits or verification blocks honestly.",
            parameters = JSONObject()
                .put("type", "object")
                .put("properties", JSONObject()
                    .put("query", text("Search query or keywords.", 2_000))
                    .put("max_results", integer("Maximum results to return (default 5).", 1, 10).put("default", 5)))
                .put("required", JSONArray().put("query"))
                .put("additionalProperties", false),
        ))
        tools.put(AgentToolSchema.function(
            name = "fetch_url",
            description = "Fetch static HTTP(S) page text without running JS or inheriting browser cookies. Pass url on the first call; for subsequent pages pass only document_id and next_offset_chars (re-pass url if the cache expires). Use browser_use for login or interactive pages.",
            parameters = JSONObject()
                .put("type", "object")
                .put("properties", JSONObject()
                    .put("url", text("HTTP(S) URL for the initial fetch (mutually exclusive with document_id).", 8_192))
                    .put("document_id", text("Cached document ID returned earlier in this run (mutually exclusive with url).", 128))
                    .put("offset_chars", integer("Starting character offset (default 0; use next_offset_chars for pagination).", 0, Int.MAX_VALUE).put("default", 0))
                    .put("max_chars", integer("Maximum characters to return per page (default 16000, max 32000).", 256, 32_000).put("default", 16_000)))
                .put("additionalProperties", false),
        ))
    }

    private fun text(description: String, maxLength: Int): JSONObject =
        JSONObject().put("type", "string").put("minLength", 1).put("maxLength", maxLength)
            .put("description", description)

    private fun integer(description: String, minimum: Int, maximum: Int): JSONObject =
        JSONObject().put("type", "integer").put("minimum", minimum).put("maximum", maximum)
            .put("description", description)
}
