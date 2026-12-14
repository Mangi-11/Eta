package io.github.mangi.eta.agent.mcp

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.github.mangi.eta.agent.auth.LoopbackAuthorizationReceiver
import io.github.mangi.eta.agent.auth.ProviderAuthException
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.data.model.McpAuthorizationType
import io.github.mangi.eta.data.model.McpProtocolMode
import io.github.mangi.eta.data.model.McpServerSetting
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URL
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class McpOAuthClientTest {
    @Test
    fun fullDiscoveryDcrPkceAuthorizationCallRefreshAndRevokeFlow() {
        val registeredRedirectUri = AtomicReference<String>()
        val issuedChallenge = AtomicReference<String>()
        val revokedToken = AtomicReference<String>()
        val activeAccessToken = AtomicReference("tok_initial_1")
        val callbackExecutor = Executors.newSingleThreadExecutor()

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val baseUrl = "http://127.0.0.1:${server.address.port}"
        val mcpUrl = "$baseUrl/backend/api/v1/mcp"
        val prmUrl = "$baseUrl/.well-known/oauth-protected-resource/backend/api/v1/mcp"

        server.createContext("/backend/api/v1/mcp") { exchange ->
            val auth = exchange.requestHeaders.getFirst("Authorization")
            if (auth != "Bearer ${activeAccessToken.get()}") {
                exchange.responseHeaders.set("WWW-Authenticate", """Bearer resource_metadata="$prmUrl"""")
                exchange.respondText(401, "no bearer token")
                return@createContext
            }
            val body = JSONObject(exchange.requestBody.bufferedReader().readText())
            val id = body.getInt("id")
            when (body.getString("method")) {
                "tools/list" -> exchange.respondJson(
                    200,
                    JSONObject()
                        .put("jsonrpc", "2.0")
                        .put("id", id)
                        .put(
                            "result",
                            JSONObject()
                                .put("resultType", "complete")
                                .put(
                                    "tools",
                                    JSONArray().put(
                                        JSONObject()
                                            .put("name", "list_notebooks")
                                            .put("description", "List notebooks")
                                            .put("inputSchema", JSONObject().put("type", "object")),
                                    ),
                                ),
                        ),
                )
                else -> exchange.respondJson(200, JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", JSONObject()))
            }
        }
        server.createContext("/.well-known/oauth-protected-resource/backend/api/v1/mcp") { exchange ->
            exchange.respondJson(
                200,
                JSONObject()
                    .put("authorization_servers", JSONArray().put(baseUrl))
                    .put("bearer_methods_supported", JSONArray().put("header"))
                    .put("resource", mcpUrl)
                    .put("scopes_supported", JSONArray().put("notes:read").put("notes:create").put("notes:organize")),
            )
        }
        server.createContext("/.well-known/oauth-authorization-server") { exchange ->
            exchange.respondJson(
                200,
                JSONObject()
                    .put("issuer", baseUrl)
                    .put("authorization_endpoint", "$baseUrl/backend/oauth/authorize")
                    .put("token_endpoint", "$baseUrl/backend/oauth/token")
                    .put("registration_endpoint", "$baseUrl/backend/oauth/register")
                    .put("revocation_endpoint", "$baseUrl/backend/oauth/revoke")
                    .put("code_challenge_methods_supported", JSONArray().put("S256"))
                    .put("authorization_response_iss_parameter_supported", true)
                    .put("grant_types_supported", JSONArray().put("authorization_code").put("refresh_token"))
                    .put("response_types_supported", JSONArray().put("code"))
                    .put("token_endpoint_auth_methods_supported", JSONArray().put("none")),
            )
        }
        server.createContext("/backend/oauth/register") { exchange ->
            val body = JSONObject(exchange.requestBody.bufferedReader().readText())
            assertEquals("Eta", body.getString("client_name"))
            assertEquals("none", body.getString("token_endpoint_auth_method"))
            val redirectUri = body.getJSONArray("redirect_uris").getString(0)
            assertTrue(redirectUri.startsWith("http://127.0.0.1:"))
            registeredRedirectUri.set(redirectUri)
            exchange.respondJson(
                201,
                JSONObject()
                    .put("client_id", "dyn_client_oppo_note")
                    .put("token_endpoint_auth_method", "none"),
            )
        }
        server.createContext("/backend/oauth/token") { exchange ->
            val form = parseForm(exchange.requestBody.bufferedReader().readText())
            assertEquals("dyn_client_oppo_note", form["client_id"])
            assertEquals(mcpUrl, form["resource"])
            when (form["grant_type"]) {
                "authorization_code" -> {
                    assertEquals("auth_code_123", form["code"])
                    assertEquals(registeredRedirectUri.get(), form["redirect_uri"])
                    val verifier = requireNotNull(form["code_verifier"])
                    val computed = Base64.getUrlEncoder().withoutPadding().encodeToString(
                        MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)),
                    )
                    assertEquals(issuedChallenge.get(), computed)
                    exchange.respondJson(
                        200,
                        JSONObject()
                            .put("access_token", "tok_initial_1")
                            .put("refresh_token", "ref_initial_1")
                            .put("token_type", "Bearer")
                            .put("expires_in", 3600)
                            .put("scope", "notes:read notes:create notes:organize"),
                    )
                }
                "refresh_token" -> {
                    assertEquals("ref_initial_1", form["refresh_token"])
                    activeAccessToken.set("tok_refreshed_2")
                    exchange.respondJson(
                        200,
                        JSONObject()
                            .put("access_token", "tok_refreshed_2")
                            .put("refresh_token", "ref_rotated_2")
                            .put("token_type", "Bearer")
                            .put("expires_in", 3600),
                    )
                }
                else -> exchange.respondJson(400, JSONObject().put("error", "unsupported_grant_type"))
            }
        }
        server.createContext("/backend/oauth/revoke") { exchange ->
            val form = parseForm(exchange.requestBody.bufferedReader().readText())
            revokedToken.set(form["token"])
            exchange.respondJson(200, JSONObject())
        }
        server.start()

        try {
            val client = McpOAuthClient()
            val controller = AgentRunController()
            val credential = client.authorize(
                serverUrl = mcpUrl,
                controller = controller,
            ) { authUrl ->
                val parsed = authUrl.toHttpUrl()
                assertEquals("code", parsed.queryParameter("response_type"))
                assertEquals("dyn_client_oppo_note", parsed.queryParameter("client_id"))
                assertEquals("S256", parsed.queryParameter("code_challenge_method"))
                assertEquals(mcpUrl, parsed.queryParameter("resource"))
                assertEquals("notes:read notes:create notes:organize", parsed.queryParameter("scope"))
                issuedChallenge.set(parsed.queryParameter("code_challenge"))
                val redirect = requireNotNull(parsed.queryParameter("redirect_uri"))
                val state = requireNotNull(parsed.queryParameter("state"))
                val callbackUrl = redirect.toHttpUrl().newBuilder()
                    .addQueryParameter("code", "auth_code_123")
                    .addQueryParameter("state", state)
                    .addQueryParameter("iss", baseUrl)
                    .build()
                    .toString()
                callbackExecutor.execute {
                    val conn = URL(callbackUrl).openConnection() as HttpURLConnection
                    conn.connectTimeout = 3_000
                    conn.readTimeout = 3_000
                    val code = conn.responseCode
                    conn.disconnect()
                    if (code != 200) controller.cancel()
                }
            }

            assertTrue(credential.isAuthorized)
            assertEquals("tok_initial_1", credential.accessToken)
            assertEquals("ref_initial_1", credential.refreshToken)
            assertEquals("dyn_client_oppo_note", credential.clientId)
            assertEquals(mcpUrl, credential.resource)
            assertEquals("notes:read notes:create notes:organize", credential.scope)

            // 模拟 access_token 在服务端失效后，McpHttpClient 收到 401 自动调用 refresh 回调重试一次成功。
            activeAccessToken.set("tok_refreshed_2")
            val refreshedCalled = AtomicBoolean(false)
            val setting = McpServerSetting(
                id = "oppo-note",
                name = "OPPO 笔记",
                url = mcpUrl,
                protocolMode = McpProtocolMode.AUTO,
                authorizationType = McpAuthorizationType.OAUTH,
            )
            var latestCredential = credential
            val discovery = McpHttpClient(
                server = setting,
                bearerToken = credential.accessToken,
                onUnauthorizedRefresh = { rejected ->
                    assertEquals("tok_initial_1", rejected)
                    refreshedCalled.set(true)
                    latestCredential = client.refresh(latestCredential)
                    latestCredential.accessToken
                },
            ).use { it.discoverTools() }

            assertTrue(refreshedCalled.get())
            assertEquals("tok_refreshed_2", latestCredential.accessToken)
            assertEquals("ref_rotated_2", latestCredential.refreshToken)
            assertEquals(listOf("list_notebooks"), discovery.tools.map { it.name })

            assertTrue(client.revoke(latestCredential))
            assertEquals("ref_rotated_2", revokedToken.get())
        } finally {
            callbackExecutor.shutdownNow()
            server.stop(0)
        }
    }

    @Test
    fun preRegisteredConfidentialClientUsesBasicAuthAndSkipsDcr() {
        val authHeader = AtomicReference<String>()
        val dcrHit = AtomicBoolean(false)
        val callbackExecutor = Executors.newSingleThreadExecutor()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val baseUrl = "http://127.0.0.1:${server.address.port}"
        val mcpUrl = "$baseUrl/mcp"

        server.createContext("/.well-known/oauth-authorization-server") { exchange ->
            exchange.respondJson(
                200,
                JSONObject()
                    .put("issuer", baseUrl)
                    .put("authorization_endpoint", "$baseUrl/authorize")
                    .put("token_endpoint", "$baseUrl/token")
                    .put("registration_endpoint", "$baseUrl/register")
                    .put("code_challenge_methods_supported", JSONArray().put("S256"))
                    .put("token_endpoint_auth_methods_supported", JSONArray().put("client_secret_basic")),
            )
        }
        server.createContext("/register") { exchange ->
            dcrHit.set(true)
            exchange.respondJson(500, JSONObject())
        }
        server.createContext("/token") { exchange ->
            authHeader.set(exchange.requestHeaders.getFirst("Authorization"))
            exchange.respondJson(
                200,
                JSONObject()
                    .put("access_token", "tok_basic")
                    .put("token_type", "Bearer"),
            )
        }
        server.start()

        try {
            val client = McpOAuthClient()
            val controller = AgentRunController()
            val credential = client.authorize(
                serverUrl = mcpUrl,
                overrides = McpOAuthClientOverrides(
                    clientId = "pre_client",
                    clientSecret = "pre_secret",
                    scope = "custom:read",
                ),
                controller = controller,
            ) { authUrl ->
                val parsed = authUrl.toHttpUrl()
                assertEquals("pre_client", parsed.queryParameter("client_id"))
                assertEquals("custom:read", parsed.queryParameter("scope"))
                val callback = requireNotNull(parsed.queryParameter("redirect_uri")).toHttpUrl().newBuilder()
                    .addQueryParameter("code", "code_basic")
                    .addQueryParameter("state", requireNotNull(parsed.queryParameter("state")))
                    .build()
                    .toString()
                callbackExecutor.execute {
                    val conn = URL(callback).openConnection() as HttpURLConnection
                    val code = conn.responseCode
                    conn.disconnect()
                    if (code != 200) controller.cancel()
                }
            }

            assertFalse(dcrHit.get())
            val expectedBasic = "Basic " + Base64.getEncoder()
                .encodeToString("pre_client:pre_secret".toByteArray(Charsets.UTF_8))
            assertEquals(expectedBasic, authHeader.get())
            assertEquals("tok_basic", credential.accessToken)
            assertEquals("client_secret_basic", credential.tokenEndpointAuthMethod)
            assertNull(credential.expiresAt)
        } finally {
            callbackExecutor.shutdownNow()
            server.stop(0)
        }
    }

    @Test
    fun discoveryUrlsAndSecurityChecksFollowMcpSpec() {
        assertEquals(
            listOf(
                "https://auth.example.com/.well-known/oauth-authorization-server/tenant1",
                "https://auth.example.com/.well-known/openid-configuration/tenant1",
                "https://auth.example.com/tenant1/.well-known/openid-configuration",
            ),
            McpOAuthClient.authorizationServerMetadataUrls("https://auth.example.com/tenant1"),
        )
        assertEquals(
            listOf(
                "https://ainotes-h5.coloros.com/.well-known/oauth-protected-resource/backend/api/v1/mcp",
                "https://ainotes-h5.coloros.com/.well-known/oauth-protected-resource",
            ),
            McpOAuthClient.protectedResourceMetadataUrls(
                "https://ainotes-h5.coloros.com/backend/api/v1/mcp",
                null,
            ),
        )

        assertNull(McpOAuthClient.validateOAuthUrl("http://remote.example.com/oauth/token"))
        assertNotNull(McpOAuthClient.validateOAuthUrl("https://remote.example.com/oauth/token"))
        assertNotNull(McpOAuthClient.validateOAuthUrl("http://127.0.0.1:8080/oauth/token"))

        val parsed = McpOAuthClient.parseBearerChallenge(
            listOf(
                """Bearer resource_metadata="https://ainotes-h5.coloros.com/.well-known/oauth-protected-resource/backend/api/v1/mcp", scope="notes:read notes:create", error="insufficient_scope"""",
            ),
        )
        assertNotNull(parsed)
        assertEquals(
            "https://ainotes-h5.coloros.com/.well-known/oauth-protected-resource/backend/api/v1/mcp",
            parsed?.resourceMetadataUrl,
        )
        assertEquals("notes:read notes:create", parsed?.scope)
        assertEquals("insufficient_scope", parsed?.error)
    }

    @Test
    fun rejectsServerWithoutPkceS256Support() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val baseUrl = "http://127.0.0.1:${server.address.port}"
        server.createContext("/.well-known/oauth-authorization-server") { exchange ->
            exchange.respondJson(
                200,
                JSONObject()
                    .put("issuer", baseUrl)
                    .put("authorization_endpoint", "$baseUrl/authorize")
                    .put("token_endpoint", "$baseUrl/token")
                    .put("code_challenge_methods_supported", JSONArray().put("plain")),
            )
        }
        server.start()

        try {
            McpOAuthClient().discoverMetadata("$baseUrl/mcp")
            fail("不支持 S256 的授权服务器必须被拒绝")
        } catch (error: McpOAuthException) {
            assertEquals("mcp_oauth_pkce_unsupported", error.code)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun loopbackReceiverEnforcesRequiredIssuerForRfc9207() {
        LoopbackAuthorizationReceiver(
            port = 0,
            expectedIssuer = "https://ainotes-h5.coloros.com",
            requireIssuer = true,
        ).use { receiver ->
            try {
                receiver.validateCallback("/auth/callback?code=abc&state=s1", "s1")
                fail("声明支持 iss 时缺失 iss 必须被拒绝")
            } catch (error: ProviderAuthException) {
                assertEquals("oauth_callback_invalid", error.code)
            }
            try {
                receiver.validateCallback("/auth/callback?code=abc&state=s1&iss=https://evil.example", "s1")
                fail("iss 不匹配必须被拒绝")
            } catch (error: ProviderAuthException) {
                assertEquals("oauth_callback_invalid", error.code)
            }
            assertEquals(
                "abc",
                receiver.validateCallback(
                    "/auth/callback?code=abc&state=s1&iss=https%3A%2F%2Fainotes-h5.coloros.com",
                    "s1",
                ),
            )
        }
    }

    private fun parseForm(body: String): Map<String, String> = body
        .split('&')
        .filter(String::isNotBlank)
        .associate { pair ->
            val key = URLDecoder.decode(pair.substringBefore('='), Charsets.UTF_8.name())
            val value = URLDecoder.decode(pair.substringAfter('=', ""), Charsets.UTF_8.name())
            key to value
        }

    private fun HttpExchange.respondJson(status: Int, json: JSONObject) {
        responseHeaders.set("Content-Type", "application/json; charset=utf-8")
        val bytes = json.toString().toByteArray(Charsets.UTF_8)
        sendResponseHeaders(status, bytes.size.toLong())
        responseBody.use { it.write(bytes) }
    }

    private fun HttpExchange.respondText(status: Int, text: String) {
        responseHeaders.set("Content-Type", "text/plain; charset=utf-8")
        val bytes = text.toByteArray(Charsets.UTF_8)
        sendResponseHeaders(status, bytes.size.toLong())
        responseBody.use { it.write(bytes) }
    }
}
