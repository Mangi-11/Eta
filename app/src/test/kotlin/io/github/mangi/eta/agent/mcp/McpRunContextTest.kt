package io.github.mangi.eta.agent.mcp

import android.app.Application
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.catalog.AgentToolGroups
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.model.McpDiscoveryTruncation
import io.github.mangi.eta.data.model.McpProtocolMode
import io.github.mangi.eta.data.model.McpServerSetting
import io.github.mangi.eta.data.model.McpToolDefinition
import io.github.mangi.eta.data.repository.McpServerRepository
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class McpRunContextTest {
    @Before
    fun setUp() {
        EtaDatabase.closeForTests()
        val context = RuntimeEnvironment.getApplication()
        context.deleteDatabase("eta.db")
        McpServerRepository.init(context)
        runBlocking {
            McpServerRepository.servers().forEach { McpServerRepository.delete(it.id) }
        }
    }

    @After
    fun tearDown() {
        runBlocking {
            runCatching { McpServerRepository.servers().forEach { McpServerRepository.delete(it.id) } }
        }
        EtaDatabase.closeForTests()
    }

    @Test
    fun loadRetainsAllActiveToolsAcrossFourServers() = runBlocking {
        val servers = storeLargeCatalog()
        McpServerRepository.add(servers.first().copy(id = "disabled", enabled = false), bearerToken = "")

        val snapshot = McpRunSnapshot.load()
        val expected = servers.flatMap { server -> server.activeTools.map { server.id to it.name } }

        assertEquals(96, snapshot.tools.size)
        assertEquals(expected, snapshot.tools.map { it.server.id to it.definition.name })
        assertEquals(96, snapshot.tools.map { it.modelName }.toSet().size)
        assertEquals("three", snapshot.tools[63].server.id)
        assertEquals("three", snapshot.tools[64].server.id)
        assertEquals("four", snapshot.tools[72].server.id)
        val groups = snapshot.deferredGroups()
        assertEquals(listOf("mcp:server_one", "mcp:server_two", "mcp:server_three", "mcp:server_four"), groups.map { it.id })
        servers.zip(groups).forEach { (server, group) ->
            assertEquals(24, group.toolNames.size)
            assertEquals(snapshot.tools.filter { it.server.id == server.id }
                .map { it.modelName }.toSet(), group.toolNames)
        }
        val lateTools = listOf(snapshot.tools[64], snapshot.tools[71], snapshot.tools[72], snapshot.tools.last())
        lateTools.forEach { tool -> assertEquals(tool, snapshot.resolve(tool.modelName)) }
        assertEquals(setOf("mcp:server_three", "mcp:server_four"), AgentToolGroups.deferredGroupsOf(lateTools.map { it.modelName }, groups))
        assertFalse(snapshot.tools.any { it.definition.name == "disabled_tool" || it.server.id == "disabled" })
    }

    @Test
    fun upfrontAndDeferredViewsKeepAllActiveMcpTools() = runBlocking {
        storeLargeCatalog()
        val snapshot = McpRunSnapshot.load()
        val allNames = snapshot.tools.map { it.modelName }
        fun JSONArray.names() = (0 until length()).map { getJSONObject(it).getJSONObject("function").getString("name") }

        val upfront = JSONArray().also(snapshot::appendModelTools)
        assertEquals(96, upfront.length())
        assertEquals(allNames, upfront.names())
        val withLocal = JSONArray().put(JSONObject().put("function", JSONObject().put("name", "local")))
        snapshot.appendModelTools(withLocal)
        assertEquals(listOf("local") + allNames, withLocal.names())

        val permitted = JSONArray().also { snapshot.appendTools(it, openedGroupIds = null) }
        assertEquals(96, permitted.length())
        assertEquals(allNames, permitted.names())
        val opened = snapshot.deferredGroups().mapTo(linkedSetOf()) { it.id }
        val progressive = JSONArray().also { snapshot.appendTools(it, opened) }
        assertEquals(96, progressive.length())
        assertEquals(allNames, progressive.names())
        val lateOnly = JSONArray().also { snapshot.appendTools(it, setOf("mcp:server_three", "mcp:four")) }
        assertEquals(allNames.drop(48), lateOnly.names())
        assertEquals(0, JSONArray().also { snapshot.appendTools(it, emptySet()) }.length())
    }

    @Test
    fun deferredGroupIdsUseShortSlugsAndResolveCollisionsIndependentlyOfOrder() {
        val github = "12345678-0000-4000-8000-000000000001"
        val nonAscii = "ABCDEF01-0000-4000-8000-000000000002"
        val hooknext = "33333300-0000-4000-8000-000000000003"
        val duplicate = "44444400-0000-4000-8000-000000000004"
        val collidingFirst = "55555500-0000-4000-8000-000000000005"
        val collidingSecond = "55555500-0000-4000-8000-000000000006"
        val long = "77777700-0000-4000-8000-000000000007"
        val definition = McpToolDefinition("lookup", inputSchemaJson = """{"type":"object"}""")
        val tools = listOf(
            github to "GitHub", nonAscii to "工具！", hooknext to " HookNext!! ", duplicate to "hooknext",
            collidingFirst to "Protohub", collidingSecond to "Protohub", long to "abcdefghijklmnopqrstuvwxyz",
            "---" to "!!!",
        ).map { (id, name) -> McpRunTool(id, McpServerSetting(id, name, "https://example.invalid/mcp"), definition, null) }
        val snapshot = McpRunSnapshot(tools)
        val expected = mapOf(
            github to "mcp:github", nonAscii to "mcp:abcdef01", hooknext to "mcp:hooknext_333333",
            duplicate to "mcp:hooknext_444444", collidingFirst to "mcp:$collidingFirst",
            collidingSecond to "mcp:$collidingSecond", long to "mcp:abcdefghijklmnopqrstuvwx", "---" to "mcp:server",
        )
        fun groupsByTool(snapshot: McpRunSnapshot) = snapshot.deferredGroups().associate { it.toolNames.single() to it.id }
        assertEquals(expected, groupsByTool(snapshot))
        assertEquals(expected, groupsByTool(McpRunSnapshot(tools.reversed())))
        val canonical = JSONArray().also { snapshot.appendTools(it, setOf("mcp:github")) }
        val legacy = JSONArray().also { snapshot.appendTools(it, setOf("mcp:$github")) }
        assertEquals(github, canonical.getJSONObject(0).getJSONObject("function").getString("name"))
        assertEquals(canonical.toString(), legacy.toString())
        assertEquals(canonical.toString(), JSONArray().also { snapshot.appendTools(it, setOf("GitHub")) }.toString())
        assertEquals(0, JSONArray().also { snapshot.appendTools(it, setOf("Protohub")) }.length())
    }

    @Test
    fun firstDiscoveryRunsEnabledServersInParallel() = runBlocking {
        val arrivals = CountDownLatch(2)
        val concurrent = AtomicBoolean(true)
        val handler: (HttpExchange) -> Unit = { exchange ->
            arrivals.countDown()
            if (!arrivals.await(3, TimeUnit.SECONDS)) concurrent.set(false)
            exchange.respondDiscovery("lookup")
        }
        val first = localServer(handler)
        val second = localServer(handler)
        try {
            for ((id, server) in listOf("first" to first, "second" to second)) {
                McpServerRepository.add(McpServerSetting(
                    id, id, server.url(), enabledToolNames = setOf("lookup"),
                ), bearerToken = "")
            }
            val snapshot = McpRunSnapshot.load()
            assertTrue(concurrent.get())
            assertEquals(listOf("first", "second"), snapshot.tools.map { it.server.id })
            assertEquals(listOf("mcp:first", "mcp:second"), snapshot.deferredGroups().map { it.id })
        } finally {
            first.stop(0)
            second.stop(0)
        }
    }

    @Test
    fun expiredCatalogRemainsFrozenWhileRefreshPreservesCurrentToolSelection() = runBlocking {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val service = localServer { exchange ->
            started.countDown()
            release.await(5, TimeUnit.SECONDS)
            exchange.respondDiscovery("cached", "new")
        }
        try {
            McpServerRepository.add(McpServerSetting(
                "cached", "cached", service.url(),
                tools = listOf(McpToolDefinition("cached", inputSchemaJson = """{"type":"object"}""")),
                enabledToolNames = setOf("cached"),
                lastProtocolVersion = McpProtocolMode.LATEST,
                toolsExpireAt = 0L,
            ), bearerToken = "")
            val cached = McpRunSnapshot.loadCached()
            assertEquals(listOf("cached"), cached.tools.map { it.definition.name })
            assertFalse(started.await(100, TimeUnit.MILLISECONDS))
            val snapshot = McpRunSnapshot.load()
            assertEquals(listOf("cached"), snapshot.tools.map { it.definition.name })
            assertEquals(snapshot.deferredGroups(), cached.deferredGroups())
            assertTrue(started.await(3, TimeUnit.SECONDS))
            McpServerRepository.setToolEnabled("cached", "cached", false)
            release.countDown()
            withTimeout(5_000) {
                while (McpServerRepository.serverById("cached")!!.tools.size != 2) delay(10)
            }
            assertTrue(McpServerRepository.serverById("cached")!!.activeTools.isEmpty())
            assertEquals(listOf("cached"), snapshot.tools.map { it.definition.name })
        } finally {
            release.countDown()
            service.stop(0)
        }
    }

    @Test
    fun discoveryUpdateStoresTruncationWithTheCurrentToolSelection() = runBlocking {
        val tool = McpToolDefinition("cached", inputSchemaJson = """{"type":"object"}""")
        val source = McpServerRepository.add(
            McpServerSetting("truncated", "Truncated", "https://example.invalid/mcp", tools = listOf(tool)),
            bearerToken = "",
        )
        McpServerRepository.setToolEnabled(source.id, tool.name, true)
        val discovery = source.copy(lastRefreshedAt = 1, toolsTruncationReason = McpDiscoveryTruncation.PAGE_LIMIT)
        val refreshed = checkNotNull(McpServerRepository.updateDiscovery(source, discovery, null))
        assertEquals(McpDiscoveryTruncation.PAGE_LIMIT, refreshed.toolsTruncationReason)
        assertEquals(McpDiscoveryTruncation.PAGE_LIMIT, McpServerRepository.serverById(source.id)?.toolsTruncationReason)
        assertEquals(listOf(tool), refreshed.activeTools)
    }

    @Test
    fun executorCallsLoadedToolsPast64OnStraddlingAndFourthServers() = runBlocking {
        val requestedMethods = ConcurrentLinkedQueue<String>()
        val requestedNames = ConcurrentLinkedQueue<String>()
        val server = localServer { exchange ->
            val request = JSONObject(exchange.requestBody.bufferedReader().use { it.readText() })
            requestedMethods.add(request.getString("method"))
            val name = request.getJSONObject("params").getString("name")
            requestedNames.add(name)
            exchange.respond(JSONObject().put("jsonrpc", "2.0").put("id", request.get("id"))
                .put("result", JSONObject().put("resultType", "complete").put("content", JSONArray()
                    .put(JSONObject().put("type", "text").put("text", "executed $name")))).toString())
        }
        try {
            storeLargeCatalog(server.url())
            val snapshot = McpRunSnapshot.load()
            assertEquals(96, snapshot.tools.size)
            val targets = listOf(snapshot.tools[64], snapshot.tools[71], snapshot.tools[72], snapshot.tools.last())
            val executor = McpToolExecutor(snapshot)
            try {
                targets.forEachIndexed { index, tool ->
                    assertTrue(executor.contains(tool.modelName))
                    val result = executor.execute(AgentModelClient.ToolCall("late-$index", tool.modelName, "{}"))
                    val payload = JSONObject(result.content)
                    assertTrue(payload.getBoolean("ok"))

                    assertEquals(tool.server.name, payload.getString("server"))
                    assertEquals(tool.definition.name, payload.getString("tool"))
                    assertEquals("executed ${tool.definition.name}", payload.getJSONArray("content").getString(0))
                }
                assertEquals(List(targets.size) { "tools/call" }, requestedMethods.toList())
                assertEquals(targets.map { it.definition.name }, requestedNames.toList())
            } finally {
                executor.close()
            }
        } finally {
            server.stop(0)
        }
    }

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

    private suspend fun storeLargeCatalog(url: String = "https://example.invalid/mcp"): List<McpServerSetting> =
        listOf("one", "two", "three", "four").map { id ->
            // Server three straddles tool 64; server four starts at tool 73.
            val active = (1..24).map { index ->
                McpToolDefinition("read_${id}_$index", inputSchemaJson = """{"type":"object"}""")
            }
            McpServerRepository.add(McpServerSetting(
                id = id,
                name = "Server $id",
                url = url,
                tools = active + McpToolDefinition("disabled_tool", inputSchemaJson = """{"type":"object"}"""),
                enabledToolNames = active.mapTo(linkedSetOf()) { it.name },
                lastProtocolVersion = McpProtocolMode.LATEST,
                toolsExpireAt = Long.MAX_VALUE,
            ), bearerToken = "")
        }

    private fun localServer(handler: (HttpExchange) -> Unit): HttpServer =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/mcp", handler)
            start()
        }

    private fun HttpServer.url(): String = "http://127.0.0.1:${address.port}/mcp"

    private fun HttpExchange.respondDiscovery(vararg names: String) {
        val request = JSONObject(requestBody.bufferedReader().use { it.readText() })
        val tools = JSONArray(names.map { name ->
            JSONObject().put("name", name).put("inputSchema", JSONObject().put("type", "object"))
        })
        respond(JSONObject().put("jsonrpc", "2.0").put("id", request.get("id"))
            .put("result", JSONObject().put("resultType", "complete").put("ttlMs", 30_000)
                .put("tools", tools)).toString())
    }

    private fun HttpExchange.respond(body: String) {
        responseHeaders.set("Content-Type", "application/json")
        val bytes = body.toByteArray()
        sendResponseHeaders(200, bytes.size.toLong())
        responseBody.use { it.write(bytes) }
    }
}
