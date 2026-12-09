package io.github.mangi.eta.agent.mcp.server

import io.github.mangi.eta.data.model.McpProtocolMode
import java.util.Base64
import java.util.LinkedHashMap
import java.util.UUID
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/** Eta MCP 服务的工具来源；实现负责分级裁剪、执行与结果转换。 */
internal interface McpServerBackend {
    val instructions: String

    /** MCP Tool 对象数组，顺序必须稳定。 */
    fun tools(): JSONArray

    /** 返回 CallToolResult（content / structuredContent / isError）；未知或未开放的工具返回 null。 */
    fun callTool(name: String, arguments: JSONObject, clientName: String): JSONObject?
}

/**
 * JSON-RPC 分发，同时服务两代协议：
 * - 2026-07-28：无状态，每个请求在 `_meta` 携带版本，校验镜像头部；
 * - 2025-03-26 ~ 2025-11-25：`initialize` 握手后以 `Mcp-Session-Id` 维持会话。
 */
internal class McpServerDispatcher(
    private val backend: McpServerBackend,
    private val access: McpServerAccess,
    private val serverVersion: String,
) {
    /** 旧版协议会话 ID → 客户端名称，按访问顺序淘汰。 */
    private val legacySessions = object : LinkedHashMap<String, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > MAX_LEGACY_SESSIONS
    }

    fun handle(request: McpHttpRequest): McpHttpResponse {
        if (request.path != ENDPOINT_PATH) return McpHttpResponse(404)
        when (val decision = access.check(request)) {
            McpServerAccess.Decision.Allowed -> Unit
            is McpServerAccess.Decision.Denied -> return httpError(
                decision.status, JSONObject.NULL, INVALID_REQUEST, decision.message, headers = decision.headers,
            )
        }
        return when (request.method) {
            "POST" -> post(request)
            "DELETE" -> {
                val sessionId = request.header(HEADER_SESSION_ID)
                val removed = sessionId != null && synchronized(legacySessions) { legacySessions.remove(sessionId) } != null
                if (removed) McpHttpResponse(200) else McpHttpResponse(405, headers = mapOf("Allow" to "POST"))
            }
            else -> McpHttpResponse(405, headers = mapOf("Allow" to "POST"))
        }
    }

    private fun post(request: McpHttpRequest): McpHttpResponse {
        val parsed = try {
            JSONTokener(request.body.toString(Charsets.UTF_8)).nextValue()
        } catch (_: JSONException) {
            return httpError(400, JSONObject.NULL, PARSE_ERROR, "Parse error")
        }
        val message = parsed as? JSONObject
            ?: return httpError(400, JSONObject.NULL, INVALID_REQUEST, "Batch and non-object messages are not supported")
        val id: Any = if (message.has("id")) message.get("id") else JSONObject.NULL
        val isNotification = !message.has("id")
        val method = message.optString("method")
        if (method.isBlank() || message.optString("jsonrpc") != "2.0") {
            return httpError(400, id, INVALID_REQUEST, "Invalid JSON-RPC request")
        }
        val params = message.optJSONObject("params") ?: JSONObject()
        val modernVersion = params.optJSONObject("_meta")?.optString(META_PROTOCOL_VERSION)?.takeIf { it.isNotBlank() }
        return when {
            method == "initialize" -> initializeLegacy(id, params)
            modernVersion != null -> modern(request, id, isNotification, method, params, modernVersion)
            else -> legacy(request, id, isNotification, method, params)
        }
    }

    private fun modern(
        request: McpHttpRequest,
        id: Any,
        isNotification: Boolean,
        method: String,
        params: JSONObject,
        version: String,
    ): McpHttpResponse {
        val headerVersion = request.header(HEADER_PROTOCOL_VERSION)
            ?: return headerMismatch(id, "Missing MCP-Protocol-Version header")
        if (headerVersion != version) {
            return headerMismatch(id, "MCP-Protocol-Version header does not match _meta protocolVersion")
        }
        if (version != MODERN_VERSION) {
            return httpError(
                400, id, UNSUPPORTED_PROTOCOL_VERSION, "Unsupported protocol version",
                data = JSONObject().put("supported", JSONArray(SUPPORTED_VERSIONS)).put("requested", version),
            )
        }
        val headerMethod = request.header(HEADER_METHOD) ?: return headerMismatch(id, "Missing Mcp-Method header")
        if (headerMethod != method) return headerMismatch(id, "Mcp-Method header does not match body method")
        if (method == "tools/call") {
            val bodyName = params.optString("name")
            val headerName = request.header(HEADER_NAME)?.let { decodeHeaderValue(it) }
                ?: return headerMismatch(id, "Missing or malformed Mcp-Name header")
            if (headerName != bodyName) return headerMismatch(id, "Mcp-Name header does not match body value")
        }
        if (isNotification) return McpHttpResponse(202)
        val clientName = params.optJSONObject("_meta")?.optJSONObject(META_CLIENT_INFO)?.optString("name").orEmpty()
        val result = when (method) {
            "server/discover" -> JSONObject()
                .put("supportedVersions", JSONArray(SUPPORTED_VERSIONS))
                .put("capabilities", capabilities())
                .put("instructions", backend.instructions)
                .put("ttlMs", DISCOVER_TTL_MS)
                .put("cacheScope", "private")
            "tools/list" -> JSONObject()
                .put("tools", backend.tools())
                .put("ttlMs", TOOLS_TTL_MS)
                .put("cacheScope", "private")
            "tools/call" -> return callTool(id, params, clientName, modern = true)
            else -> return httpError(404, id, METHOD_NOT_FOUND, "Method not found: $method")
        }
        return success(id, decorateModern(result))
    }

    private fun legacy(
        request: McpHttpRequest,
        id: Any,
        isNotification: Boolean,
        method: String,
        params: JSONObject,
    ): McpHttpResponse {
        val sessionId = request.header(HEADER_SESSION_ID)
        val clientName = sessionId?.let { synchronized(legacySessions) { legacySessions[it] } }
        if (sessionId != null && clientName == null) return httpError(404, id, INVALID_REQUEST, "Session not found")
        val headerVersion = request.header(HEADER_PROTOCOL_VERSION)
        if (headerVersion != null && headerVersion !in LEGACY_VERSIONS) {
            return httpError(
                400, id, INVALID_REQUEST, "Unsupported protocol version",
                data = JSONObject().put("supported", JSONArray(SUPPORTED_VERSIONS)).put("requested", headerVersion),
            )
        }
        if (isNotification) return McpHttpResponse(202)
        val sessionHeaders = sessionId?.let { mapOf(HEADER_SESSION_ID_CANONICAL to it) }.orEmpty()
        val result = when (method) {
            "ping" -> JSONObject()
            "tools/list" -> JSONObject().put("tools", backend.tools())
            "tools/call" -> return callTool(id, params, clientName.orEmpty(), modern = false, headers = sessionHeaders)
            else -> return httpError(200, id, METHOD_NOT_FOUND, "Method not found: $method", headers = sessionHeaders)
        }
        return success(id, result, sessionHeaders)
    }

    private fun initializeLegacy(id: Any, params: JSONObject): McpHttpResponse {
        val requested = params.optString("protocolVersion")
        val negotiated = if (requested in LEGACY_VERSIONS) requested else LEGACY_VERSIONS.first()
        val clientName = params.optJSONObject("clientInfo")?.optString("name").orEmpty()
        val sessionId = UUID.randomUUID().toString()
        synchronized(legacySessions) { legacySessions[sessionId] = clientName }
        val result = JSONObject()
            .put("protocolVersion", negotiated)
            .put("capabilities", capabilities())
            .put("serverInfo", serverInfo())
            .put("instructions", backend.instructions)
        return success(id, result, mapOf(HEADER_SESSION_ID_CANONICAL to sessionId))
    }

    private fun callTool(
        id: Any,
        params: JSONObject,
        clientName: String,
        modern: Boolean,
        headers: Map<String, String> = emptyMap(),
    ): McpHttpResponse {
        val name = params.optString("name")
        if (name.isBlank()) return httpError(200, id, INVALID_PARAMS, "Missing tool name", headers = headers)
        val arguments = when (val raw = params.opt("arguments")) {
            null, JSONObject.NULL -> JSONObject()
            is JSONObject -> raw
            else -> return httpError(200, id, INVALID_PARAMS, "Tool arguments must be an object", headers = headers)
        }
        val result = backend.callTool(name, arguments, clientName)
            ?: return httpError(200, id, INVALID_PARAMS, "Unknown tool: $name", headers = headers)
        return success(id, if (modern) decorateModern(result) else result, headers)
    }

    private fun capabilities(): JSONObject = JSONObject().put("tools", JSONObject().put("listChanged", false))

    private fun serverInfo(): JSONObject = JSONObject().put("name", SERVER_NAME).put("version", serverVersion)

    private fun decorateModern(result: JSONObject): JSONObject = result
        .put("resultType", "complete")
        .put(
            "_meta",
            (result.optJSONObject("_meta") ?: JSONObject()).put(META_SERVER_INFO, serverInfo()),
        )

    private fun success(id: Any, result: JSONObject, headers: Map<String, String> = emptyMap()): McpHttpResponse =
        McpHttpResponse(
            status = 200,
            body = JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result).toString(),
            headers = headers,
        )

    private fun headerMismatch(id: Any, message: String): McpHttpResponse =
        httpError(400, id, HEADER_MISMATCH, message)

    private fun httpError(
        status: Int,
        id: Any,
        code: Int,
        message: String,
        data: JSONObject? = null,
        headers: Map<String, String> = emptyMap(),
    ): McpHttpResponse {
        val error = JSONObject().put("code", code).put("message", message)
        data?.let { error.put("data", it) }
        return McpHttpResponse(
            status = status,
            body = JSONObject().put("jsonrpc", "2.0").put("id", id).put("error", error).toString(),
            headers = headers,
        )
    }

    companion object {
        const val ENDPOINT_PATH = "/mcp"
        const val SERVER_NAME = "Eta"
        val MODERN_VERSION: String = McpProtocolMode.LATEST
        /** 只支持 Streamable HTTP 时代的旧版本；2024-11-05 的 HTTP+SSE 传输不实现。 */
        val LEGACY_VERSIONS = listOf(McpProtocolMode.LEGACY, "2025-06-18", "2025-03-26")
        val SUPPORTED_VERSIONS = listOf(MODERN_VERSION) + LEGACY_VERSIONS

        private const val HEADER_PROTOCOL_VERSION = "mcp-protocol-version"
        private const val HEADER_METHOD = "mcp-method"
        private const val HEADER_NAME = "mcp-name"
        private const val HEADER_SESSION_ID = "mcp-session-id"
        private const val HEADER_SESSION_ID_CANONICAL = "Mcp-Session-Id"
        private const val META_PROTOCOL_VERSION = "io.modelcontextprotocol/protocolVersion"
        private const val META_CLIENT_INFO = "io.modelcontextprotocol/clientInfo"
        private const val META_SERVER_INFO = "io.modelcontextprotocol/serverInfo"

        private const val PARSE_ERROR = -32700
        private const val INVALID_REQUEST = -32600
        private const val METHOD_NOT_FOUND = -32601
        private const val INVALID_PARAMS = -32602
        private const val HEADER_MISMATCH = -32020
        private const val UNSUPPORTED_PROTOCOL_VERSION = -32022

        private const val TOOLS_TTL_MS = 30_000L
        private const val DISCOVER_TTL_MS = 300_000L
        private const val MAX_LEGACY_SESSIONS = 64
        private const val BASE64_PREFIX = "=?base64?"
        private const val BASE64_SUFFIX = "?="

        /** 解码 `=?base64?...?=` 哨兵格式；格式非法时返回 null。 */
        fun decodeHeaderValue(value: String): String? {
            if (!(value.startsWith(BASE64_PREFIX) && value.endsWith(BASE64_SUFFIX))) return value
            val encoded = value.substring(BASE64_PREFIX.length, value.length - BASE64_SUFFIX.length)
            return runCatching { String(Base64.getDecoder().decode(encoded), Charsets.UTF_8) }.getOrNull()
        }
    }
}
