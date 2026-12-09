package io.github.mangi.eta.agent.mcp.server

import io.github.mangi.eta.agent.mcp.McpHttpClient
import io.github.mangi.eta.data.model.McpAuthorizationType
import io.github.mangi.eta.data.model.McpServerSetting
import io.github.mangi.eta.data.model.McpToolDefinition
import java.net.InetAddress
import java.net.Socket
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class McpServerDispatcherTest {
    private val token = "eta_test_token"
    private var lanEnabled = false
    private val calls = mutableListOf<Pair<String, JSONObject>>()

    private val backend = object : McpServerBackend {
        override val instructions = "test instructions"

        override fun tools(): JSONArray = JSONArray().put(
            JSONObject()
                .put("name", "device_status")
                .put("description", "Read device status")
                .put("inputSchema", JSONObject().put("type", "object")),
        )

        override fun callTool(name: String, arguments: JSONObject, clientName: String): JSONObject? {
            if (name != "device_status") return null
            calls += clientName to arguments
            return JSONObject()
                .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", "{\"ok\":true,\"battery\":80}")))
                .put("isError", false)
        }
    }
    private val dispatcher = McpServerDispatcher(backend, McpServerAccess({ token }, { lanEnabled }), "test")
    private lateinit var server: McpHttpServer
    private val http = OkHttpClient()
    private val url get() = "http://127.0.0.1:${server.port}/mcp"

    @Before
    fun start() {
        server = McpHttpServer(InetAddress.getByName("127.0.0.1"), 0, dispatcher::handle).start()
    }

    @After
    fun stop() {
        server.close()
    }

    @Test
    fun etaOwnClientDiscoversAndCallsToolsWithModernProtocol() {
        val setting = McpServerSetting(id = "self", name = "Eta", url = url, authorizationType = McpAuthorizationType.BEARER)
        val discovery = McpHttpClient(setting, token).use { it.discoverTools() }
        assertEquals("2026-07-28", discovery.protocolVersion)
        assertEquals(listOf("device_status"), discovery.tools.map { it.name })

        val tool = McpToolDefinition(name = "device_status", inputSchemaJson = "{\"type\":\"object\"}")
        val result = McpHttpClient(setting, token).use { it.callTool(tool, JSONObject().put("detail", true)) }
        assertEquals("complete", result.getString("resultType"))
        assertEquals(false, result.getBoolean("isError"))
        assertEquals("Eta", calls.single().first)
        assertEquals(true, calls.single().second.getBoolean("detail"))
    }

    @Test
    fun legacyClientsUseInitializeAndSessions() {
        val initialize = post(
            JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", "initialize").put(
                "params",
                JSONObject().put("protocolVersion", "2025-06-18")
                    .put("clientInfo", JSONObject().put("name", "LegacyAgent").put("version", "1"))
                    .put("capabilities", JSONObject()),
            ),
        )
        assertEquals(200, initialize.code)
        val sessionId = requireNotNull(initialize.headers["Mcp-Session-Id"])
        assertEquals("2025-06-18", initialize.json.getJSONObject("result").getString("protocolVersion"))
        assertEquals("test instructions", initialize.json.getJSONObject("result").getString("instructions"))

        val initialized = post(
            JSONObject().put("jsonrpc", "2.0").put("method", "notifications/initialized"),
            headers = mapOf("Mcp-Session-Id" to sessionId, "MCP-Protocol-Version" to "2025-06-18"),
        )
        assertEquals(202, initialized.code)

        val call = post(
            JSONObject().put("jsonrpc", "2.0").put("id", 2).put("method", "tools/call")
                .put("params", JSONObject().put("name", "device_status").put("arguments", JSONObject())),
            headers = mapOf("Mcp-Session-Id" to sessionId, "MCP-Protocol-Version" to "2025-06-18"),
        )
        assertEquals(200, call.code)
        assertEquals("LegacyAgent", calls.single().first)

        val unknownSession = post(
            JSONObject().put("jsonrpc", "2.0").put("id", 3).put("method", "tools/list"),
            headers = mapOf("Mcp-Session-Id" to "missing"),
        )
        assertEquals(404, unknownSession.code)
    }

    @Test
    fun modernRequestsValidateMirroredHeadersAndVersion() {
        val mismatch = post(modern("tools/list"), headers = modernHeaders("tools/call"))
        assertEquals(400, mismatch.code)
        assertEquals(-32020, mismatch.json.getJSONObject("error").getInt("code"))

        val nameMismatch = post(
            modern("tools/call", JSONObject().put("name", "device_status")),
            headers = modernHeaders("tools/call") + ("Mcp-Name" to "other"),
        )
        assertEquals(-32020, nameMismatch.json.getJSONObject("error").getInt("code"))

        val encodedName = post(
            modern("tools/call", JSONObject().put("name", "device_status")),
            headers = modernHeaders("tools/call") + ("Mcp-Name" to "=?base64?ZGV2aWNlX3N0YXR1cw==?="),
        )
        assertEquals(200, encodedName.code)

        val unsupported = post(
            modern("tools/list", version = "1900-01-01"),
            headers = mapOf("MCP-Protocol-Version" to "1900-01-01", "Mcp-Method" to "tools/list"),
        )
        assertEquals(400, unsupported.code)
        val error = unsupported.json.getJSONObject("error")
        assertEquals(-32022, error.getInt("code"))
        assertEquals("2026-07-28", error.getJSONObject("data").getJSONArray("supported").getString(0))

        val unknownMethod = post(modern("resources/list"), headers = modernHeaders("resources/list"))
        assertEquals(404, unknownMethod.code)
        assertEquals(-32601, unknownMethod.json.getJSONObject("error").getInt("code"))

        val unknownTool = post(
            modern("tools/call", JSONObject().put("name", "wifi_credentials")),
            headers = modernHeaders("tools/call") + ("Mcp-Name" to "wifi_credentials"),
        )
        assertEquals(-32602, unknownTool.json.getJSONObject("error").getInt("code"))

        val discover = post(modern("server/discover"), headers = modernHeaders("server/discover"))
        val result = discover.json.getJSONObject("result")
        assertEquals("complete", result.getString("resultType"))
        assertEquals("Eta", result.getJSONObject("_meta").getJSONObject("io.modelcontextprotocol/serverInfo").getString("name"))
    }

    @Test
    fun accessPolicyRejectsBrowsersForeignHostsAndBadTokens() {
        assertEquals(403, post(modern("tools/list"), headers = modernHeaders("tools/list") + ("Origin" to "https://evil.example")).code)
        assertEquals(401, post(modern("tools/list"), headers = modernHeaders("tools/list"), bearer = "wrong").code)
        assertEquals(401, post(modern("tools/list"), headers = modernHeaders("tools/list"), bearer = null).code)
        assertEquals(405, http.newCall(Request.Builder().url(url).get().header("Authorization", "Bearer $token").build()).execute().use { it.code })

        val rebinding = McpHttpRequest(
            method = "POST", target = "/mcp",
            headers = mapOf("host" to "attacker.example:8790", "authorization" to "Bearer $token"),
            body = ByteArray(0), remoteAddress = InetAddress.getByName("127.0.0.1"),
        )
        assertEquals(403, dispatcher.handle(rebinding).status)

        val lanRequest = McpHttpRequest(
            method = "POST", target = "/mcp",
            headers = mapOf("host" to "192.168.1.20:8790", "authorization" to "Bearer $token"),
            body = modern("tools/list").toString().toByteArray(),
            remoteAddress = InetAddress.getByName("192.168.1.5"),
        )
        assertEquals(403, dispatcher.handle(lanRequest).status)
        lanEnabled = true
        assertEquals(400, dispatcher.handle(lanRequest).status) // 已放行网络层，缺少 MCP 头部
        val publicRequest = McpHttpRequest(
            method = "POST", target = "/mcp", headers = lanRequest.headers, body = lanRequest.body,
            remoteAddress = InetAddress.getByName("8.8.8.8"),
        )
        assertEquals(403, dispatcher.handle(publicRequest).status)
    }

    @Test
    fun repeatedAuthFailuresAreRateLimited() {
        var now = 0L
        val access = McpServerAccess({ token }, { false }, clock = { now })
        val bad = McpHttpRequest(
            method = "POST", target = "/mcp",
            headers = mapOf("host" to "127.0.0.1", "authorization" to "Bearer nope"),
            body = ByteArray(0), remoteAddress = InetAddress.getByName("127.0.0.1"),
        )
        repeat(10) { access.check(bad) }
        val blocked = access.check(bad) as McpServerAccess.Decision.Denied
        assertEquals(429, blocked.status)
        now += 61_000
        assertEquals(401, (access.check(bad) as McpServerAccess.Decision.Denied).status)
    }

    @Test
    fun chunkedRequestBodiesAreAccepted() {
        val body = modern("tools/list").toString().toByteArray()
        Socket("127.0.0.1", server.port).use { socket ->
            val head = "POST /mcp HTTP/1.1\r\nHost: 127.0.0.1\r\nAuthorization: Bearer $token\r\n" +
                "MCP-Protocol-Version: 2026-07-28\r\nMcp-Method: tools/list\r\nContent-Type: application/json\r\n" +
                "Transfer-Encoding: chunked\r\nConnection: close\r\n\r\n"
            val output = socket.getOutputStream()
            output.write(head.toByteArray())
            output.write("${Integer.toHexString(body.size)}\r\n".toByteArray())
            output.write(body)
            output.write("\r\n0\r\n\r\n".toByteArray())
            output.flush()
            val response = socket.getInputStream().readBytes().toString(Charsets.UTF_8)
            assertTrue(response, response.startsWith("HTTP/1.1 200"))
            assertTrue(response.contains("device_status"))
        }
    }

    private class Reply(val code: Int, val headers: okhttp3.Headers, val json: JSONObject)

    private fun post(body: JSONObject, headers: Map<String, String> = emptyMap(), bearer: String? = token): Reply {
        val request = Request.Builder()
            .url(url)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .header("Accept", "application/json, text/event-stream")
            .apply {
                bearer?.let { header("Authorization", "Bearer $it") }
                headers.forEach { (name, value) -> header(name, value) }
            }
            .build()
        return http.newCall(request).execute().use { response ->
            val text = response.body.string()
            Reply(response.code, response.headers, if (text.isBlank()) JSONObject() else JSONObject(text))
        }
    }

    private fun modern(method: String, params: JSONObject = JSONObject(), version: String = "2026-07-28"): JSONObject =
        JSONObject().put("jsonrpc", "2.0").put("id", 7).put("method", method).put(
            "params",
            params.put(
                "_meta",
                JSONObject()
                    .put("io.modelcontextprotocol/protocolVersion", version)
                    .put("io.modelcontextprotocol/clientInfo", JSONObject().put("name", "Test").put("version", "1"))
                    .put("io.modelcontextprotocol/clientCapabilities", JSONObject()),
            ),
        )

    private fun modernHeaders(method: String): Map<String, String> =
        mapOf("MCP-Protocol-Version" to "2026-07-28", "Mcp-Method" to method)
}
