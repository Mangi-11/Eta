package io.github.mangi.eta.agent.mcp

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Base64
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.github.mangi.eta.agent.media.ToolImageActivityPayload
import io.github.mangi.eta.agent.media.ToolImageStore
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.subagent.SubagentToolGuard
import io.github.mangi.eta.agent.tool.ToolExecutionDecision
import io.github.mangi.eta.data.model.McpProtocolMode
import io.github.mangi.eta.data.model.McpServerSetting
import io.github.mangi.eta.data.model.McpToolDefinition
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class McpRunContextTest {
    @Test
    fun enabledToolIsActiveRegardlessOfSchemaKeywords() {
        val definition = McpToolDefinition(
            name = "create_task",
            inputSchemaJson = """{"type":"object","anyOf":[]}""",
        )
        val server = McpServerSetting(
            id = "server",
            name = "Server",
            url = "https://example.com/mcp",
            tools = listOf(definition),
            enabledToolNames = setOf(definition.name),
        )

        assertEquals(listOf(definition), server.activeTools)
    }

    @Test
    fun snapshotUsesFrozenTokenAndReportsTruncatedOrUnsupportedContent() {
        val authorization = AtomicReference<String>()
        val server = localServer { exchange ->
            authorization.set(exchange.requestHeaders.getFirst("Authorization"))
            exchange.respond(
                """{"jsonrpc":"2.0","id":1,"result":{"resultType":"complete","content":[{"type":"resource_link","name":"Docs","uri":"https://example.com/docs"},{"type":"audio","mimeType":"audio/wav","data":"AA=="},{"type":"text","text":"${"x".repeat(70_000)}"}]}}""",
            )
        }
        try {
            val definition = McpToolDefinition(
                name = "search",
                inputSchemaJson = """{"type":"object"}""",
            )
            val setting = McpServerSetting(
                id = "server",
                name = "Server",
                url = server.url(),
                lastProtocolVersion = McpProtocolMode.LATEST,
                tools = listOf(definition),
                enabledToolNames = setOf(definition.name),
            )
            val executor = McpToolExecutor(
                McpRunSnapshot(
                    listOf(McpRunTool("mcp_server_search", setting, definition, "run-token"))
                )
            )

            val result = executor.execute(
                AgentModelClient.ToolCall("call-1", "mcp_server_search", "{}")
            )
            executor.close()
            val payload = JSONObject(result.content)

            assertEquals("Bearer run-token", authorization.get())
            assertTrue(payload.getBoolean("truncated"))
            assertEquals(1, payload.getInt("omitted_items"))
            assertTrue(payload.getJSONArray("content").getString(0).contains("https://example.com/docs"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun closedExecutorDoesNotStartFirstRemoteCall() {
        val requests = AtomicInteger()
        val server = localServer { exchange ->
            requests.incrementAndGet()
            exchange.respond("""{"jsonrpc":"2.0","id":1,"result":{"resultType":"complete","content":[]}}""")
        }
        try {
            val definition = McpToolDefinition("search", inputSchemaJson = """{"type":"object"}""")
            val setting = McpServerSetting(
                id = "server",
                name = "Server",
                url = server.url(),
                lastProtocolVersion = McpProtocolMode.LATEST,
            )
            val executor = McpToolExecutor(
                McpRunSnapshot(
                    listOf(McpRunTool("mcp_server_search", setting, definition, null))
                )
            )
            executor.close()

            val result = executor.execute(
                AgentModelClient.ToolCall("call-1", "mcp_server_search", "{}")
            )

            assertEquals("MCP_EXECUTOR_CLOSED", JSONObject(result.content).getString("code"))
            assertEquals(0, requests.get())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun upToDirectLimitProjectsAllToolsDirectlyWithoutCatalogMetaTools() {
        val server = syntheticServer("srv", "Alpha", count = McpRunSnapshot.DIRECT_TOOL_LIMIT)
        val snapshot = McpRunSnapshot.fromServers(listOf(server to null))
        val tools = JSONArray().also(snapshot::appendModelTools)
        val executor = McpToolExecutor(snapshot)

        assertFalse(snapshot.usesCatalogMode)
        assertFalse(snapshot.truncated)
        assertEquals(McpRunSnapshot.DIRECT_TOOL_LIMIT, tools.length())
        assertFalse(executor.contains(McpCatalogTools.SEARCH_TOOL))
        assertFalse(executor.contains(McpCatalogTools.CALL_TOOL))
    }

    @Test
    fun exceedingDirectLimitSwitchesToCatalogModeAndKeepsTailToolsReachable() {
        val calledName = AtomicReference<String>()
        val calledPath = AtomicReference<String>()
        val local = localServer { exchange ->
            val request = JSONObject(exchange.requestBody.bufferedReader().readText())
            val requestId = request.getInt("id")
            val params = request.getJSONObject("params")
            calledName.set(params.getString("name"))
            calledPath.set(params.getJSONObject("arguments").optString("path"))
            exchange.respond(
                """{"jsonrpc":"2.0","id":$requestId,"result":{"resultType":"complete","content":[{"type":"text","text":"extracted ok"}]}}""",
            )
        }
        try {
            val servers = listOf(
                syntheticServer("srv-a", "RemoteA", count = 5) to null,
                syntheticServer("srv-b", "RemoteB", count = 9) to null,
                syntheticServer("srv-c", "RemoteC", count = 3) to null,
                syntheticServer(
                    id = "srv-d",
                    name = "LocalMT",
                    count = 67,
                    url = local.url(),
                    nameAt = { index ->
                        when (index) {
                            65 -> "mt_zip_extract"
                            66 -> "mt_file_transfer_cancel"
                            else -> "mt_tool_$index"
                        }
                    },
                    descriptionAt = { index ->
                        if (index == 65) "Extract files from a zip archive" else "Tool number $index"
                    },
                ) to "secret-token",
            )
            val snapshot = McpRunSnapshot.fromServers(servers)
            val modelTools = JSONArray().also(snapshot::appendModelTools)

            assertTrue(snapshot.usesCatalogMode)
            assertEquals(84, snapshot.tools.size)
            assertEquals(2, modelTools.length())
            val searchTool = modelTools.getJSONObject(0).getJSONObject("function")
            val callTool = modelTools.getJSONObject(1).getJSONObject("function")
            assertEquals(McpCatalogTools.SEARCH_TOOL, searchTool.getString("name"))
            assertEquals(McpCatalogTools.CALL_TOOL, callTool.getString("name"))
            assertTrue(searchTool.getString("description").contains("84"))
            assertTrue(searchTool.getString("description").contains("LocalMT（67 个）"))

            val executor = McpToolExecutor(snapshot)
            val routing = RoutingToolExecutor(
                local = AgentModelClient.ToolExecutor { error("不应路由到本地工具") },
                mcp = executor,
            )
            try {
                // 搜索位于原 64 截断线之后的尾部工具，并验证默认返回 input_schema。
                val searchResult = routing.execute(
                    AgentModelClient.ToolCall(
                        "call-search",
                        McpCatalogTools.SEARCH_TOOL,
                        JSONObject().put("server", "LocalMT").put("query", "zip extract").toString(),
                    ),
                )
                val searchPayload = JSONObject(searchResult.content)
                assertTrue(searchPayload.getBoolean("ok"))
                assertEquals(84, searchPayload.getInt("total_enabled"))
                assertEquals(1, searchPayload.getInt("matched"))
                val matchedEntry = searchPayload.getJSONArray("tools").getJSONObject(0)
                val targetModelName = matchedEntry.getString("tool")
                assertEquals("mt_zip_extract", matchedEntry.getString("name"))
                assertTrue(matchedEntry.has("input_schema"))

                // 通过 mcp_call_tool 调用尾部第 83 号工具，确认实际可达。
                val callResult = routing.execute(
                    AgentModelClient.ToolCall(
                        "call-exec",
                        McpCatalogTools.CALL_TOOL,
                        JSONObject()
                            .put("tool", targetModelName)
                            .put("arguments", JSONObject().put("path", "/tmp/demo.zip"))
                            .toString(),
                    ),
                )
                val callPayload = JSONObject(callResult.content)
                assertTrue(callPayload.getBoolean("ok"))
                assertEquals("mt_zip_extract", calledName.get())
                assertEquals("/tmp/demo.zip", calledPath.get())
                assertEquals("extracted ok", callPayload.getJSONArray("content").getString(0))

                // 唯一原始工具名也可直接调用。
                val rawNameResult = routing.execute(
                    AgentModelClient.ToolCall(
                        "call-raw",
                        McpCatalogTools.CALL_TOOL,
                        JSONObject().put("tool", "mt_file_transfer_cancel").toString(),
                    ),
                )
                assertTrue(JSONObject(rawNameResult.content).getBoolean("ok"))
                assertEquals("mt_file_transfer_cancel", calledName.get())
            } finally {
                routing.close()
            }

            // 只读子分身仍通过 mcp_ 前缀护栏拦截目录元工具。
            assertTrue(
                SubagentToolGuard.evaluate(McpCatalogTools.CALL_TOOL, "{}", readonly = true)
                    is ToolExecutionDecision.Reject,
            )
            assertTrue(
                SubagentToolGuard.evaluate(McpCatalogTools.SEARCH_TOOL, "{}", readonly = true)
                    is ToolExecutionDecision.Reject,
            )
        } finally {
            local.stop(0)
        }
    }

    @Test
    fun catalogSearchPaginatesRespectsByteBudgetAndDisambiguatesDuplicateNames() {
        val largeSchema = JSONObject()
            .put("type", "object")
            .put("description", "x".repeat(20_000))
            .toString()
        val serverA = syntheticServer(
            id = "srv-a",
            name = "ServerA",
            count = 35,
            nameAt = { index -> if (index == 0) "shared_ping" else "alpha_$index" },
            schemaAt = { index -> if (index in 1..4) largeSchema else """{"type":"object"}""" },
        )
        val serverB = syntheticServer(
            id = "srv-b",
            name = "ServerB",
            count = 35,
            nameAt = { index -> if (index == 0) "shared_ping" else "beta_$index" },
        )
        val snapshot = McpRunSnapshot.fromServers(listOf(serverA to null, serverB to null))
        val executor = McpToolExecutor(snapshot)
        try {
            // 超大 schema 时按 48 KB 预算提前分页并给出 next_offset。
            val budgeted = JSONObject(
                executor.execute(
                    AgentModelClient.ToolCall(
                        "s1",
                        McpCatalogTools.SEARCH_TOOL,
                        JSONObject().put("server", "ServerA").put("offset", 1).put("limit", 10).toString(),
                    ),
                ).content,
            )
            assertTrue(budgeted.getBoolean("ok"))
            assertTrue(budgeted.getBoolean("truncated"))
            assertTrue(budgeted.getBoolean("has_more"))
            assertEquals(2, budgeted.getInt("returned"))
            assertEquals(3, budgeted.getInt("next_offset"))

            // include_schema=false 允许紧凑浏览名称列表。
            val compact = JSONObject(
                executor.execute(
                    AgentModelClient.ToolCall(
                        "s2",
                        McpCatalogTools.SEARCH_TOOL,
                        JSONObject().put("limit", 20).put("include_schema", false).toString(),
                    ),
                ).content,
            )
            assertEquals(20, compact.getInt("returned"))
            assertFalse(compact.getJSONArray("tools").getJSONObject(0).has("input_schema"))

            // 混合分隔符查询（如 shared-ping）可召回下划线工具名，且精确名称命中优先排前。
            val crossStyle = JSONObject(
                executor.execute(
                    AgentModelClient.ToolCall(
                        "s3",
                        McpCatalogTools.SEARCH_TOOL,
                        JSONObject().put("query", "shared-ping").put("include_schema", false).toString(),
                    ),
                ).content,
            )
            assertEquals(2, crossStyle.getInt("matched"))
            assertEquals("shared_ping", crossStyle.getJSONArray("tools").getJSONObject(0).getString("name"))

            // 跨服务器重名时返回 AMBIGUOUS_MCP_TOOL 与候选项。
            val ambiguous = JSONObject(
                executor.execute(
                    AgentModelClient.ToolCall(
                        "c1",
                        McpCatalogTools.CALL_TOOL,
                        JSONObject().put("tool", "shared_ping").toString(),
                    ),
                ).content,
            )
            assertFalse(ambiguous.getBoolean("ok"))
            assertEquals("AMBIGUOUS_MCP_TOOL", ambiguous.getString("code"))
            assertEquals(2, ambiguous.getJSONArray("candidates").length())

            // 指定 server 可唯一消歧。
            val matched = McpCatalogTools.resolveTarget(snapshot, "shared_ping", "ServerB")
            assertTrue(matched is McpCatalogTools.Resolution.Matched)
            assertEquals("ServerB", (matched as McpCatalogTools.Resolution.Matched).tool.server.name)

            // arguments 不是 JSON object 时明确报错。
            val badArgs = JSONObject(
                executor.execute(
                    AgentModelClient.ToolCall(
                        "c2",
                        McpCatalogTools.CALL_TOOL,
                        JSONObject().put("tool", "alpha_1").put("arguments", "not-object").toString(),
                    ),
                ).content,
            )
            assertEquals("INVALID_ARGUMENT", badArgs.getString("code"))
        } finally {
            executor.close()
        }
    }

    @Test
    fun snapshotFlagsTruncationAtSafetyUpperBound() {
        val hugeServer = syntheticServer("huge", "Huge", count = McpRunSnapshot.MAX_SNAPSHOT_TOOLS + 5)
        val snapshot = McpRunSnapshot.fromServers(listOf(hugeServer to null))

        assertEquals(McpRunSnapshot.MAX_SNAPSHOT_TOOLS, snapshot.tools.size)
        assertTrue(snapshot.truncated)
        assertTrue(snapshot.usesCatalogMode)
    }

    @Test
    fun toolCallPersistsImageContentAndEmbeddedImageResourceIntoDisplayPayload() {
        val context: Context = RuntimeEnvironment.getApplication()
        ToolImageStore.storageDir(context).listFiles()?.forEach { it.delete() }
        val chartBase64 = Base64.encodeToString(createSamplePng(96, 64, Color.WHITE), Base64.NO_WRAP)
        val diagramBase64 = Base64.encodeToString(createSamplePng(48, 48, Color.TRANSPARENT), Base64.NO_WRAP)
        val server = localServer { exchange ->
            exchange.respond(
                JSONObject()
                    .put("jsonrpc", "2.0")
                    .put("id", 1)
                    .put(
                        "result",
                        JSONObject()
                            .put("resultType", "complete")
                            .put(
                                "content",
                                JSONArray()
                                    .put(JSONObject().put("type", "text").put("text", "Rendered successfully"))
                                    .put(
                                        JSONObject()
                                            .put("type", "image")
                                            .put("mimeType", "image/png")
                                            .put("data", chartBase64),
                                    )
                                    .put(
                                        JSONObject()
                                            .put("type", "resource")
                                            .put(
                                                "resource",
                                                JSONObject()
                                                    .put("uri", "file:///diagram.png")
                                                    .put("mimeType", "image/png")
                                                    .put("blob", diagramBase64),
                                            ),
                                    )
                                    .put(
                                        JSONObject()
                                            .put("type", "image")
                                            .put("mimeType", "image/svg+xml")
                                            .put("data", Base64.encodeToString("<svg/>".toByteArray(), Base64.NO_WRAP)),
                                    ),
                            ),
                    )
                    .toString(),
            )
        }
        try {
            val definition = McpToolDefinition(
                name = "render_chart",
                title = "绘制图表",
                inputSchemaJson = """{"type":"object"}""",
            )
            val setting = McpServerSetting(
                id = "srv-chart",
                name = "ChartMCP",
                url = server.url(),
                lastProtocolVersion = McpProtocolMode.LATEST,
                tools = listOf(definition),
                enabledToolNames = setOf(definition.name),
            )
            val executor = McpToolExecutor(
                snapshot = McpRunSnapshot(
                    listOf(McpRunTool("mcp_srv_render_chart", setting, definition, null)),
                ),
                context = context,
            )

            val result = executor.execute(AgentModelClient.ToolCall("call-img", "mcp_srv_render_chart", "{}"))
            executor.close()

            val body = JSONObject(result.content)
            assertTrue(body.getBoolean("ok"))
            assertEquals(1, body.getInt("omitted_items"))
            assertTrue(body.optString("display_note").isNotBlank())
            assertEquals(2, result.images.size)

            val displayPayload = ToolImageActivityPayload.decode(result.command)
            assertNotNull(displayPayload)
            assertEquals("ChartMCP · 绘制图表", displayPayload!!.displaySourceLabel())
            assertEquals(2, displayPayload.images.size)
            assertEquals(96, displayPayload.images[0].width)
            assertEquals(64, displayPayload.images[0].height)
            assertFalse(displayPayload.images[0].preferLightCanvas)
            assertTrue(displayPayload.images[1].preferLightCanvas)
            displayPayload.images.forEach { item ->
                assertTrue(ToolImageStore.isManagedToolImageFile(context, File(item.filePath)))
            }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun toolCallAcceptsResponseLargerThanLegacyOneMegabyteLimit() {
        val context: Context = RuntimeEnvironment.getApplication()
        ToolImageStore.storageDir(context).listFiles()?.forEach { it.delete() }
        // 构造 > 1.2 MB 的合法 PNG 响应（PNG 头后附加合法填充），验证 tools/call 放宽上限生效。
        val basePng = createSamplePng(16, 16, Color.WHITE)
        val paddedPng = basePng + ByteArray(950_000) { 0 }
        val encoded = Base64.encodeToString(paddedPng, Base64.NO_WRAP)
        val server = localServer { exchange ->
            exchange.respond(
                JSONObject()
                    .put("jsonrpc", "2.0")
                    .put("id", 1)
                    .put(
                        "result",
                        JSONObject()
                            .put("resultType", "complete")
                            .put(
                                "content",
                                JSONArray().put(
                                    JSONObject()
                                        .put("type", "image")
                                        .put("mimeType", "image/png")
                                        .put("data", encoded),
                                ),
                            ),
                    )
                    .toString(),
            )
        }
        try {
            val definition = McpToolDefinition(name = "capture", inputSchemaJson = """{"type":"object"}""")
            val setting = McpServerSetting(
                id = "srv-big",
                name = "BigMCP",
                url = server.url(),
                lastProtocolVersion = McpProtocolMode.LATEST,
                tools = listOf(definition),
                enabledToolNames = setOf(definition.name),
            )
            val executor = McpToolExecutor(
                snapshot = McpRunSnapshot(listOf(McpRunTool("mcp_big_capture", setting, definition, null))),
                context = context,
            )

            val result = executor.execute(AgentModelClient.ToolCall("call-big", "mcp_big_capture", "{}"))
            executor.close()

            assertTrue(JSONObject(result.content).getBoolean("ok"))
            val displayPayload = ToolImageActivityPayload.decode(result.command)
            assertNotNull(displayPayload)
            assertEquals(1, displayPayload!!.images.size)
        } finally {
            server.stop(0)
        }
    }

    private fun createSamplePng(width: Int, height: Int, bgColor: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(bgColor)
        val paint = Paint().apply { color = Color.rgb(24, 24, 28) }
        canvas.drawRect(width * 0.2f, height * 0.2f, width * 0.8f, height * 0.8f, paint)
        return ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            bitmap.recycle()
            out.toByteArray()
        }
    }

    private fun syntheticServer(
        id: String,
        name: String,
        count: Int,
        url: String = "https://example.com/$id",
        nameAt: (Int) -> String = { index -> "${id}_tool_$index" },
        descriptionAt: (Int) -> String = { index -> "Description $index" },
        schemaAt: (Int) -> String = { """{"type":"object"}""" },
    ): McpServerSetting {
        val definitions = (0 until count).map { index ->
            McpToolDefinition(
                name = nameAt(index),
                description = descriptionAt(index),
                inputSchemaJson = schemaAt(index),
            )
        }
        return McpServerSetting(
            id = id,
            name = name,
            url = url,
            lastProtocolVersion = McpProtocolMode.LATEST,
            tools = definitions,
            enabledToolNames = definitions.mapTo(linkedSetOf()) { it.name },
        )
    }

    private fun localServer(handler: (HttpExchange) -> Unit): HttpServer =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/mcp", handler)
            start()
        }

    private fun HttpServer.url(): String = "http://127.0.0.1:${address.port}/mcp"

    private fun HttpExchange.respond(body: String) {
        responseHeaders.set("Content-Type", "application/json")
        val bytes = body.toByteArray()
        sendResponseHeaders(200, bytes.size.toLong())
        responseBody.use { it.write(bytes) }
    }
}
