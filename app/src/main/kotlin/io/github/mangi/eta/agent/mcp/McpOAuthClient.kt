package io.github.mangi.eta.agent.mcp

import io.github.mangi.eta.R
import io.github.mangi.eta.agent.auth.LoopbackAuthorizationReceiver
import io.github.mangi.eta.agent.auth.OAuthHttpClient
import io.github.mangi.eta.agent.auth.OAuthHttpResponse
import io.github.mangi.eta.agent.auth.ProviderAuthException
import io.github.mangi.eta.agent.model.provider.AgentHttpClient
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.data.model.McpOAuthCredential
import java.io.IOException
import java.net.InetAddress
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

internal class McpOAuthException(
    val code: String,
    message: String,
    val requiresReauthorization: Boolean = false,
) : IOException(message)

internal data class McpOAuthClientOverrides(
    val clientId: String = "",
    val clientSecret: String = "",
    val scope: String = "",
)

internal data class McpBearerChallenge(
    val resourceMetadataUrl: String? = null,
    val scope: String? = null,
    val error: String? = null,
    val errorDescription: String? = null,
)

internal data class McpOAuthMetadata(
    val resource: String,
    val issuer: String,
    val authorizationEndpoint: String,
    val tokenEndpoint: String,
    val registrationEndpoint: String? = null,
    val revocationEndpoint: String? = null,
    val tokenEndpointAuthMethods: List<String> = emptyList(),
    val issParameterSupported: Boolean = false,
    val defaultScope: String = "",
)

/**
 * MCP OAuth 2.1 客户端实现（RFC 9728 / RFC 8414 / OIDC Discovery / RFC 7591 DCR /
 * PKCE S256 / RFC 8707 Resource Indicators / RFC 9207 iss / RFC 7009 Revocation）。
 */
internal class McpOAuthClient(
    private val http: OAuthHttpClient = OAuthHttpClient(),
    private val probeHttp: OkHttpClient = AgentHttpClient.client,
    private val callbackReceiverFactory: (expectedIssuer: String, requireIssuer: Boolean) -> LoopbackAuthorizationReceiver =
        { issuer, requireIssuer ->
            LoopbackAuthorizationReceiver(
                port = 0,
                expectedIssuer = issuer,
                requireIssuer = requireIssuer,
            )
        },
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    fun discoverMetadata(
        serverUrl: String,
        initialChallenge: McpBearerChallenge? = null,
        controller: AgentRunController = AgentRunController(),
    ): McpOAuthMetadata {
        val canonicalResource = canonicalResourceUrl(serverUrl)
        val challenge = initialChallenge ?: probeChallenge(canonicalResource, controller)
        val prm = fetchProtectedResourceMetadata(canonicalResource, challenge?.resourceMetadataUrl, controller)
        val resource = prm?.resource ?: canonicalResource
        val issuerUrl = prm?.authorizationServers?.firstOrNull()
            ?: canonicalResource.toHttpUrlOrNull()?.let { "${it.scheme}://${it.host}${explicitPortSuffix(it)}" }
            ?: throw McpOAuthException(
                "mcp_oauth_discovery_failed",
                AppStrings.get(R.string.mcp_oauth_err_discovery_failed, "无法发现此 MCP 服务器的 OAuth 授权配置"),
            )
        val asMetadata = fetchAuthorizationServerMetadata(issuerUrl, controller)
            ?: throw McpOAuthException(
                "mcp_oauth_discovery_failed",
                AppStrings.get(R.string.mcp_oauth_err_discovery_failed, "无法发现此 MCP 服务器的 OAuth 授权配置"),
            )
        val scope = challenge?.scope?.takeIf(String::isNotBlank)
            ?: prm?.scopesSupported?.takeIf(List<String>::isNotEmpty)?.joinToString(" ")
            ?: asMetadata.scopesSupported.takeIf(List<String>::isNotEmpty)?.joinToString(" ")
            ?: ""
        return McpOAuthMetadata(
            resource = resource,
            issuer = asMetadata.issuer,
            authorizationEndpoint = asMetadata.authorizationEndpoint,
            tokenEndpoint = asMetadata.tokenEndpoint,
            registrationEndpoint = asMetadata.registrationEndpoint,
            revocationEndpoint = asMetadata.revocationEndpoint,
            tokenEndpointAuthMethods = asMetadata.tokenEndpointAuthMethods,
            issParameterSupported = asMetadata.issParameterSupported,
            defaultScope = scope,
        )
    }

    fun authorize(
        serverUrl: String,
        overrides: McpOAuthClientOverrides = McpOAuthClientOverrides(),
        initialChallenge: McpBearerChallenge? = null,
        controller: AgentRunController,
        onAuthorizationUrl: (String) -> Unit,
    ): McpOAuthCredential {
        val metadata = discoverMetadata(serverUrl, initialChallenge, controller)
        val receiver = try {
            callbackReceiverFactory(metadata.issuer, metadata.issParameterSupported)
        } catch (_: IOException) {
            throw McpOAuthException(
                "mcp_oauth_callback_unavailable",
                AppStrings.get(R.string.auth_err_callback_unavailable, "无法接收登录回调，请重试"),
            )
        }
        return receiver.use { loopback ->
            val client = resolveClient(metadata, overrides, loopback.redirectUri, controller)
            val state = randomBase64Url()
            val codeVerifier = randomBase64Url()
            val codeChallenge = sha256Base64Url(codeVerifier)
            val scope = overrides.scope.trim().ifEmpty { metadata.defaultScope }

            val authUrl = metadata.authorizationEndpoint.toHttpUrlOrNull()?.newBuilder()
                ?.addQueryParameter("response_type", "code")
                ?.addQueryParameter("client_id", client.clientId)
                ?.addQueryParameter("redirect_uri", loopback.redirectUri)
                ?.addQueryParameter("state", state)
                ?.addQueryParameter("code_challenge", codeChallenge)
                ?.addQueryParameter("code_challenge_method", "S256")
                ?.addQueryParameter("resource", metadata.resource)
                ?.apply {
                    if (scope.isNotBlank()) addQueryParameter("scope", scope)
                }
                ?.build()
                ?.toString()
                ?: throw McpOAuthException(
                    "mcp_oauth_invalid_metadata",
                    AppStrings.get(R.string.mcp_oauth_err_invalid_metadata, "OAuth 授权元数据无效"),
                )

            controller.throwIfCancelled()
            onAuthorizationUrl(authUrl)
            val code = try {
                loopback.awaitCode(state, controller)
            } catch (error: ProviderAuthException) {
                throw McpOAuthException(
                    error.code,
                    error.message ?: AppStrings.get(R.string.mcp_connection_failed, "无法连接 MCP 服务器"),
                )
            }

            val tokenForm = linkedMapOf(
                "grant_type" to "authorization_code",
                "code" to code,
                "redirect_uri" to loopback.redirectUri,
                "code_verifier" to codeVerifier,
                "resource" to metadata.resource,
            )
            val response = postTokenRequest(
                endpoint = metadata.tokenEndpoint,
                form = tokenForm,
                clientId = client.clientId,
                clientSecret = client.clientSecret,
                authMethod = client.tokenEndpointAuthMethod,
                controller = controller,
            )
            requireTokenSuccess(response, refreshing = false)
            parseCredential(
                json = response.json,
                metadata = metadata,
                client = client,
                overrides = overrides,
                fallbackScope = scope,
                previous = null,
            )
        }
    }

    fun refresh(
        credential: McpOAuthCredential,
        controller: AgentRunController = AgentRunController(),
    ): McpOAuthCredential {
        if (credential.refreshToken.isBlank() || credential.tokenEndpoint.isBlank() || credential.clientId.isBlank()) {
            throw McpOAuthException(
                "mcp_oauth_reauth_required",
                AppStrings.get(R.string.mcp_oauth_err_reauth_required, "MCP OAuth 授权已失效，请重新授权"),
                requiresReauthorization = true,
            )
        }
        val safeTokenEndpoint = validateOAuthUrl(credential.tokenEndpoint)
            ?: throw McpOAuthException(
                "mcp_oauth_invalid_metadata",
                AppStrings.get(R.string.mcp_oauth_err_invalid_metadata, "OAuth 授权元数据无效"),
                requiresReauthorization = true,
            )
        val form = linkedMapOf(
            "grant_type" to "refresh_token",
            "refresh_token" to credential.refreshToken,
        )
        if (credential.resource.isNotBlank()) form["resource"] = credential.resource
        val response = postTokenRequest(
            endpoint = safeTokenEndpoint,
            form = form,
            clientId = credential.clientId,
            clientSecret = credential.clientSecret,
            authMethod = credential.tokenEndpointAuthMethod,
            controller = controller,
        )
        requireTokenSuccess(response, refreshing = true)
        val metadata = McpOAuthMetadata(
            resource = credential.resource,
            issuer = credential.issuer,
            authorizationEndpoint = credential.authorizationEndpoint,
            tokenEndpoint = safeTokenEndpoint,
            revocationEndpoint = credential.revocationEndpoint,
            defaultScope = credential.scope,
        )
        val client = RegisteredClient(
            clientId = credential.clientId,
            clientSecret = credential.clientSecret,
            tokenEndpointAuthMethod = credential.tokenEndpointAuthMethod,
        )
        val overrides = McpOAuthClientOverrides(
            clientId = credential.customClientId,
            clientSecret = credential.customClientSecret,
            scope = credential.customScope,
        )
        return parseCredential(
            json = response.json,
            metadata = metadata,
            client = client,
            overrides = overrides,
            fallbackScope = credential.scope,
            previous = credential,
        )
    }

    fun revoke(
        credential: McpOAuthCredential,
        controller: AgentRunController = AgentRunController(),
    ): Boolean {
        val endpoint = credential.revocationEndpoint?.let(::validateOAuthUrl) ?: return true
        val token = credential.refreshToken.ifBlank { credential.accessToken }
        if (token.isBlank() || credential.clientId.isBlank()) return true
        val form = linkedMapOf(
            "token" to token,
            "token_type_hint" to if (credential.refreshToken.isNotBlank()) "refresh_token" else "access_token",
        )
        return runCatching {
            postTokenRequest(
                endpoint = endpoint,
                form = form,
                clientId = credential.clientId,
                clientSecret = credential.clientSecret,
                authMethod = credential.tokenEndpointAuthMethod,
                controller = controller,
            ).successful
        }.getOrDefault(false)
    }

    private fun resolveClient(
        metadata: McpOAuthMetadata,
        overrides: McpOAuthClientOverrides,
        redirectUri: String,
        controller: AgentRunController,
    ): RegisteredClient {
        val manualClientId = overrides.clientId.trim()
        val manualSecret = overrides.clientSecret.trim()
        if (manualClientId.isNotEmpty()) {
            val authMethod = chooseTokenAuthMethod(
                hasSecret = manualSecret.isNotEmpty(),
                supported = metadata.tokenEndpointAuthMethods,
            )
            return RegisteredClient(manualClientId, manualSecret, authMethod)
        }
        val registrationEndpoint = metadata.registrationEndpoint ?: throw McpOAuthException(
            "mcp_oauth_registration_unsupported",
            AppStrings.get(
                R.string.mcp_oauth_err_registration_unsupported,
                "此服务器不支持动态客户端注册，请在高级选项中填写预注册的 Client ID",
            ),
        )
        val preferredAuth = if (metadata.tokenEndpointAuthMethods.isEmpty() || "none" in metadata.tokenEndpointAuthMethods) {
            "none"
        } else {
            metadata.tokenEndpointAuthMethods.first()
        }
        val requestBody = JSONObject()
            .put("client_name", "Eta")
            .put("redirect_uris", JSONArray().put(redirectUri))
            .put("grant_types", JSONArray().put("authorization_code").put("refresh_token"))
            .put("response_types", JSONArray().put("code"))
            .put("token_endpoint_auth_method", preferredAuth)
        val response = try {
            http.postJson(registrationEndpoint, requestBody, controller)
        } catch (error: ProviderAuthException) {
            throw McpOAuthException(
                error.code,
                error.message ?: AppStrings.get(R.string.mcp_connection_failed, "无法连接 MCP 服务器"),
            )
        }
        if (!response.successful) {
            throw McpOAuthException(
                "mcp_oauth_registration_failed",
                AppStrings.get(
                    R.string.mcp_oauth_err_registration_failed,
                    "动态注册 OAuth 客户端失败（HTTP %1\$d）",
                    response.status,
                ),
            )
        }
        val clientId = response.json.optString("client_id").trim().takeIf { it.isNotEmpty() && it.length <= 2_048 }
            ?: throw McpOAuthException(
                "mcp_oauth_registration_failed",
                AppStrings.get(R.string.mcp_oauth_err_invalid_metadata, "OAuth 授权元数据无效"),
            )
        val clientSecret = response.json.optString("client_secret").takeIf { it.isNotBlank() && it != "null" }.orEmpty()
        val declaredMethod = response.json.optString("token_endpoint_auth_method")
            .takeIf { it.isNotBlank() && it != "null" }
        val effectiveMethod = declaredMethod ?: chooseTokenAuthMethod(
            hasSecret = clientSecret.isNotEmpty(),
            supported = metadata.tokenEndpointAuthMethods,
        )
        return RegisteredClient(clientId, clientSecret, effectiveMethod)
    }

    private fun postTokenRequest(
        endpoint: String,
        form: MutableMap<String, String>,
        clientId: String,
        clientSecret: String,
        authMethod: String,
        controller: AgentRunController,
    ): OAuthHttpResponse {
        val headers = mutableMapOf<String, String>()
        when {
            authMethod == "client_secret_basic" && clientSecret.isNotEmpty() -> {
                val encoded = Base64.getEncoder().encodeToString("$clientId:$clientSecret".toByteArray(Charsets.UTF_8))
                headers["Authorization"] = "Basic $encoded"
            }
            clientSecret.isNotEmpty() -> {
                form["client_id"] = clientId
                form["client_secret"] = clientSecret
            }
            else -> {
                form["client_id"] = clientId
            }
        }
        return try {
            http.post(endpoint, form, controller, headers)
        } catch (error: ProviderAuthException) {
            throw McpOAuthException(
                error.code,
                error.message ?: AppStrings.get(R.string.mcp_connection_failed, "无法连接 MCP 服务器"),
            )
        }
    }

    private fun requireTokenSuccess(response: OAuthHttpResponse, refreshing: Boolean) {
        if (response.successful) return
        if (response.errorCode in TERMINAL_OAUTH_ERRORS) {
            throw McpOAuthException(
                "mcp_oauth_reauth_required",
                AppStrings.get(R.string.mcp_oauth_err_reauth_required, "MCP OAuth 授权已失效，请重新授权"),
                requiresReauthorization = true,
            )
        }
        throw McpOAuthException(
            if (refreshing) "mcp_oauth_refresh_failed" else "mcp_oauth_token_exchange_failed",
            AppStrings.get(R.string.auth_err_request_failed, "授权请求失败（HTTP %1\$d），请稍后重试", response.status),
        )
    }

    private fun parseCredential(
        json: JSONObject,
        metadata: McpOAuthMetadata,
        client: RegisteredClient,
        overrides: McpOAuthClientOverrides,
        fallbackScope: String,
        previous: McpOAuthCredential?,
    ): McpOAuthCredential {
        val accessToken = json.optString("access_token")
            .takeIf { it.isNotBlank() && it != "null" && it.length <= 65_536 }
            ?: throw McpOAuthException(
                "mcp_oauth_invalid_token",
                AppStrings.get(R.string.auth_err_incomplete_response, "授权服务返回的数据不完整"),
            )
        val tokenType = json.optString("token_type").takeIf { it.isNotBlank() && it != "null" }
        if (tokenType != null && !tokenType.equals("Bearer", ignoreCase = true)) {
            throw McpOAuthException(
                "mcp_oauth_invalid_token",
                AppStrings.get(R.string.auth_err_invalid_response, "授权服务返回的数据无效"),
            )
        }
        val expiresAt = if (json.has("expires_in") && !json.isNull("expires_in")) {
            val seconds = json.optLong("expires_in", -1L)
            if (seconds in 1L..31_536_000L) nowMillis() + seconds * 1_000L else null
        } else {
            null
        }
        val refreshToken = json.optString("refresh_token")
            .takeIf { it.isNotBlank() && it != "null" && it.length <= 65_536 }
            ?: previous?.refreshToken.orEmpty()
        val scope = json.optString("scope")
            .takeIf { it.isNotBlank() && it != "null" }
            ?: previous?.scope?.takeIf(String::isNotBlank)
            ?: fallbackScope
        return McpOAuthCredential(
            accessToken = accessToken,
            refreshToken = refreshToken,
            expiresAt = expiresAt,
            scope = scope,
            clientId = client.clientId,
            clientSecret = client.clientSecret,
            tokenEndpointAuthMethod = client.tokenEndpointAuthMethod,
            issuer = metadata.issuer,
            authorizationEndpoint = metadata.authorizationEndpoint,
            tokenEndpoint = metadata.tokenEndpoint,
            revocationEndpoint = metadata.revocationEndpoint,
            resource = metadata.resource,
            customClientId = overrides.clientId.trim(),
            customClientSecret = overrides.clientSecret.trim(),
            customScope = overrides.scope.trim(),
            needsReauthorization = false,
        )
    }

    private fun probeChallenge(serverUrl: String, controller: AgentRunController): McpBearerChallenge? {
        val body = JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", 1)
            .put("method", "tools/list")
            .put("params", JSONObject())
            .toString()
            .toRequestBody(JSON_MEDIA_TYPE)
        val request = Request.Builder()
            .url(serverUrl)
            .post(body)
            .header("Accept", "application/json, text/event-stream")
            .header(McpHttpClient.HEADER_PROTOCOL_VERSION, "2026-07-28")
            .build()
        val call = probeHttp.newCall(request)
        val binding = controller.register(call::cancel)
        return try {
            controller.throwIfCancelled()
            call.execute().use { response ->
                if (response.code == 401 || response.code == 403) {
                    parseBearerChallenge(response.headers("WWW-Authenticate"))
                } else {
                    null
                }
            }
        } catch (_: IOException) {
            controller.throwIfCancelled()
            null
        } finally {
            binding.close()
        }
    }

    private fun fetchProtectedResourceMetadata(
        serverUrl: String,
        headerMetadataUrl: String?,
        controller: AgentRunController,
    ): ProtectedResourceMetadata? {
        for (candidate in protectedResourceMetadataUrls(serverUrl, headerMetadataUrl)) {
            val response = try {
                http.get(candidate, controller)
            } catch (_: ProviderAuthException) {
                controller.throwIfCancelled()
                continue
            }
            if (!response.successful) continue
            val json = response.json
            val servers = json.optJSONArray("authorization_servers").stringList()
                .mapNotNull(::validateOAuthUrl)
            if (servers.isEmpty()) continue
            val resource = json.optString("resource").takeIf(String::isNotBlank)?.let(::validateOAuthUrl)
            val scopes = json.optJSONArray("scopes_supported").stringList()
            return ProtectedResourceMetadata(
                resource = resource,
                authorizationServers = servers,
                scopesSupported = scopes,
            )
        }
        return null
    }

    private fun fetchAuthorizationServerMetadata(
        issuerUrl: String,
        controller: AgentRunController,
    ): AuthorizationServerMetadata? {
        for (candidate in authorizationServerMetadataUrls(issuerUrl)) {
            val response = try {
                http.get(candidate, controller)
            } catch (_: ProviderAuthException) {
                controller.throwIfCancelled()
                continue
            }
            if (!response.successful) continue
            val json = response.json
            val authorizationEndpoint = validateOAuthUrl(json.optString("authorization_endpoint")) ?: continue
            val tokenEndpoint = validateOAuthUrl(json.optString("token_endpoint")) ?: continue
            val pkceMethods = json.optJSONArray("code_challenge_methods_supported").stringList()
            if ("S256" !in pkceMethods) {
                throw McpOAuthException(
                    "mcp_oauth_pkce_unsupported",
                    AppStrings.get(R.string.mcp_oauth_err_pkce_unsupported, "该 OAuth 授权服务不支持必需的 PKCE S256 校验"),
                )
            }
            val issuer = json.optString("issuer").takeIf(String::isNotBlank)?.let(::validateOAuthUrl) ?: issuerUrl
            return AuthorizationServerMetadata(
                issuer = issuer,
                authorizationEndpoint = authorizationEndpoint,
                tokenEndpoint = tokenEndpoint,
                registrationEndpoint = json.optString("registration_endpoint")
                    .takeIf(String::isNotBlank)?.let(::validateOAuthUrl),
                revocationEndpoint = json.optString("revocation_endpoint")
                    .takeIf(String::isNotBlank)?.let(::validateOAuthUrl),
                scopesSupported = json.optJSONArray("scopes_supported").stringList(),
                tokenEndpointAuthMethods = json.optJSONArray("token_endpoint_auth_methods_supported").stringList(),
                issParameterSupported = json.optBoolean("authorization_response_iss_parameter_supported", false),
            )
        }
        return null
    }

    private data class ProtectedResourceMetadata(
        val resource: String?,
        val authorizationServers: List<String>,
        val scopesSupported: List<String>,
    )

    private data class AuthorizationServerMetadata(
        val issuer: String,
        val authorizationEndpoint: String,
        val tokenEndpoint: String,
        val registrationEndpoint: String?,
        val revocationEndpoint: String?,
        val scopesSupported: List<String>,
        val tokenEndpointAuthMethods: List<String>,
        val issParameterSupported: Boolean,
    )

    private data class RegisteredClient(
        val clientId: String,
        val clientSecret: String,
        val tokenEndpointAuthMethod: String,
    )

    internal companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val TERMINAL_OAUTH_ERRORS = setOf(
            "invalid_grant",
            "invalid_client",
            "unauthorized_client",
            "invalid_refresh_token",
            "token_expired",
            "refresh_token_expired",
        )

        /** 解析 RFC 6750 / RFC 9728 WWW-Authenticate Bearer 挑战中的关键参数。 */
        internal fun parseBearerChallenge(headers: List<String>): McpBearerChallenge? {
            for (header in headers) {
                val bearerStart = findBearerChallengeStart(header) ?: continue
                val params = parseAuthParams(header.substring(bearerStart))
                return McpBearerChallenge(
                    resourceMetadataUrl = params["resource_metadata"]?.let(::validateOAuthUrl),
                    scope = params["scope"]?.trim()?.takeIf(String::isNotEmpty),
                    error = params["error"]?.trim()?.takeIf(String::isNotEmpty),
                    errorDescription = params["error_description"]?.trim()?.takeIf(String::isNotEmpty),
                )
            }
            return null
        }

        internal fun protectedResourceMetadataUrls(serverUrl: String, headerUrl: String?): List<String> = buildList {
            headerUrl?.let(::validateOAuthUrl)?.let(::add)
            val parsed = serverUrl.toHttpUrlOrNull() ?: return@buildList
            val origin = "${parsed.scheme}://${parsed.host}${explicitPortSuffix(parsed)}"
            val path = parsed.encodedPath.trimEnd('/')
            if (path.isNotEmpty() && path != "/") {
                validateOAuthUrl("$origin/.well-known/oauth-protected-resource$path")?.let(::add)
            }
            validateOAuthUrl("$origin/.well-known/oauth-protected-resource")?.let(::add)
        }.distinct()

        /** 按 MCP 规范严格顺序构造 RFC 8414 与 OIDC Discovery 元数据探测 URL。 */
        internal fun authorizationServerMetadataUrls(issuerUrl: String): List<String> = buildList {
            val parsed = issuerUrl.toHttpUrlOrNull() ?: return@buildList
            val origin = "${parsed.scheme}://${parsed.host}${explicitPortSuffix(parsed)}"
            val path = parsed.encodedPath.trimEnd('/')
            if (path.isNotEmpty() && path != "/") {
                validateOAuthUrl("$origin/.well-known/oauth-authorization-server$path")?.let(::add)
                validateOAuthUrl("$origin/.well-known/openid-configuration$path")?.let(::add)
                validateOAuthUrl("$origin$path/.well-known/openid-configuration")?.let(::add)
            } else {
                validateOAuthUrl("$origin/.well-known/oauth-authorization-server")?.let(::add)
                validateOAuthUrl("$origin/.well-known/openid-configuration")?.let(::add)
            }
        }.distinct()

        internal fun canonicalResourceUrl(rawUrl: String): String {
            val trimmed = rawUrl.trim()
            validateMcpEndpoint(trimmed)
            return trimmed.substringBefore('#')
        }

        internal fun validateOAuthUrl(raw: String): String? {
            val trimmed = raw.trim()
            val url = trimmed.toHttpUrlOrNull() ?: return null
            if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.fragment != null) return null
            val allowed = url.isHttps || (url.scheme == "http" && isLoopbackHost(url.host))
            // 保留原始字面值，避免 HttpUrl.toString() 为根路径 issuer 自动补尾斜杠而破坏 RFC 9207 iss 精确比对。
            return if (allowed) trimmed else null
        }

        private fun isLoopbackHost(host: String): Boolean {
            if (host.equals("localhost", ignoreCase = true)) return true
            return runCatching { InetAddress.getByName(host).isLoopbackAddress }.getOrDefault(false)
        }

        private fun explicitPortSuffix(url: HttpUrl): String {
            val isDefault = (url.scheme == "https" && url.port == 443) || (url.scheme == "http" && url.port == 80)
            return if (isDefault) "" else ":${url.port}"
        }

        private fun chooseTokenAuthMethod(hasSecret: Boolean, supported: List<String>): String = when {
            !hasSecret -> "none"
            supported.isEmpty() || "client_secret_basic" in supported -> "client_secret_basic"
            "client_secret_post" in supported -> "client_secret_post"
            else -> supported.first()
        }

        private fun findBearerChallengeStart(header: String): Int? {
            val regex = Regex("""(?i)(?:^|[,\s])Bearer(?:\s+|$)""")
            val match = regex.find(header) ?: return null
            return match.range.last + 1
        }

        private fun parseAuthParams(segment: String): Map<String, String> {
            val result = linkedMapOf<String, String>()
            var index = 0
            while (index < segment.length) {
                while (index < segment.length && (segment[index] == ' ' || segment[index] == '\t' || segment[index] == ',')) {
                    index++
                }
                if (index >= segment.length) break
                val keyStart = index
                while (index < segment.length && segment[index] != '=' && segment[index] != ' ' && segment[index] != ',') {
                    index++
                }
                val key = segment.substring(keyStart, index).lowercase()
                if (index >= segment.length || segment[index] != '=') {
                    // 遇到下一个无等号的 auth-scheme（如 Basic），停止解析当前 Bearer 挑战。
                    break
                }
                index++ // skip '='
                if (index >= segment.length) break
                val value = if (segment[index] == '"') {
                    index++
                    val sb = StringBuilder()
                    while (index < segment.length && segment[index] != '"') {
                        if (segment[index] == '\\' && index + 1 < segment.length) {
                            index++
                        }
                        sb.append(segment[index])
                        index++
                    }
                    if (index < segment.length && segment[index] == '"') index++
                    sb.toString()
                } else {
                    val valueStart = index
                    while (index < segment.length && segment[index] != ',' && segment[index] != ' ' && segment[index] != '\t') {
                        index++
                    }
                    segment.substring(valueStart, index)
                }
                if (key.isNotEmpty()) result[key] = value
            }
            return result
        }

        private fun JSONArray?.stringList(): List<String> {
            if (this == null) return emptyList()
            return buildList {
                for (index in 0 until length()) {
                    val item = optString(index).trim()
                    if (item.isNotEmpty() && item != "null") add(item)
                }
            }
        }

        private fun randomBase64Url(): String = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) })

        private fun sha256Base64Url(value: String): String = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.US_ASCII)))
    }
}
