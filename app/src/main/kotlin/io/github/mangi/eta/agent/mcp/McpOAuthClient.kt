package io.github.mangi.eta.agent.mcp

import io.github.mangi.eta.R
import io.github.mangi.eta.agent.auth.LoopbackAuthorizationReceiver
import io.github.mangi.eta.agent.auth.OAuthHttpClient
import io.github.mangi.eta.agent.auth.OAuthHttpResponse
import io.github.mangi.eta.agent.auth.ProviderAuthException
import io.github.mangi.eta.agent.model.provider.AgentHttpClient
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.data.model.McpOAuthConfig
import io.github.mangi.eta.data.model.McpOAuthCredential
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * Generic MCP OAuth 2.1 support: RFC 9728 protected-resource metadata, RFC 8414
 * authorization-server metadata, PKCE S256 and optional Dynamic Client Registration.
 *
 * All metadata endpoints must be HTTPS; the only HTTP URL allowed is the loopback
 * redirect URI used to receive the authorization code.
 */
internal class McpOAuthClient(
    private val http: OAuthHttpClient = OAuthHttpClient(),
    private val callbackPort: Int = DEFAULT_CALLBACK_PORT,
) {
    /** Probe metadata from the WWW-Authenticate challenge and/or the resource URL. */
    fun discover(
        resourceUrl: String,
        wwwAuthenticateResourceMetadataUrl: String?,
        controller: AgentRunController,
    ): McpOAuthConfig {
        val resource = requireHttps(resourceUrl, R.string.mcp_err_oauth_unsafe_endpoint)
        controller.throwIfCancelled()
        val metadataUrl = wwwAuthenticateResourceMetadataUrl
            ?.takeIf { it.isNotBlank() }
            ?.let { requireHttps(it, R.string.mcp_err_oauth_unsafe_endpoint) }
            ?: wellKnownProtectedResource(resource)
        controller.throwIfCancelled()
        val protectedResource = getJson(metadataUrl, controller)
        val issuerValues = stringArray(protectedResource, "authorization_servers")
        val resourceValue = protectedResource.optString("resource").takeIf { it.isNotBlank() }
        val fallbackIssuer = issuerFromMetadataUrl(metadataUrl)
        val errors = mutableListOf<String>()
        val candidates = (issuerValues + listOfNotNull(fallbackIssuer)).distinct()
        candidates.forEach { rawIssuer ->
            if (errors.isNotEmpty()) return@forEach
            val issuer = runCatching { requireHttps(rawIssuer, R.string.mcp_err_oauth_unsafe_endpoint) }
                .getOrElse { errors += it.message.orEmpty(); return@forEach }
            controller.throwIfCancelled()
            val asMetadata = fetchAuthorizationServerMetadata(issuer, controller) ?: return@forEach
            val authorizationEndpoint = asMetadata.optString("authorization_endpoint").takeIf { it.isNotBlank() }
            val tokenEndpoint = asMetadata.optString("token_endpoint").takeIf { it.isNotBlank() }
            if (authorizationEndpoint.isNullOrBlank() || tokenEndpoint.isNullOrBlank()) {
                errors += AppStrings.get(
                    R.string.mcp_err_oauth_metadata_incomplete,
                    "授权服务未公布Authorization/token地址",
                )
                return@forEach
            }
            val validated = runCatching {
                Pair(
                    requireHttps(authorizationEndpoint, R.string.mcp_err_oauth_unsafe_endpoint),
                    requireHttps(tokenEndpoint, R.string.mcp_err_oauth_unsafe_endpoint),
                )
            }.getOrElse { errors += it.message.orEmpty(); return@forEach }
            val registrationEndpoint = asMetadata.optString("registration_endpoint")
                .takeIf { it.isNotBlank() }
                ?.let { endpoint ->
                    runCatching { requireHttps(endpoint, R.string.mcp_err_oauth_unsafe_endpoint) }
                        .getOrNull()
                }
            return McpOAuthConfig(
                resourceMetadataUrl = metadataUrl,
                issuer = asMetadata.optString("issuer").takeIf { it.isNotBlank() } ?: issuer,
                authorizationEndpoint = validated.first,
                tokenEndpoint = validated.second,
                registrationEndpoint = registrationEndpoint,
                scope = scopesSupported(asMetadata),
                resource = resourceValue ?: resource,
            )
        }
        if (errors.isNotEmpty()) throw ProviderAuthException("oauth_invalid_response", errors.first())
        throw ProviderAuthException(
            "oauth_invalid_response",
            AppStrings.get(R.string.mcp_err_oauth_metadata_incomplete, "授权服务未公布Authorization/token地址"),
        )
    }

    /**
     * Dynamic Client Registration. Returns null when the AS has no registration endpoint and
     * no public client id is configured; the caller must then show a clear error.
     */
    fun registerIfNeeded(
        config: McpOAuthConfig,
        controller: AgentRunController,
    ): McpOAuthConfig? {
        if (!config.clientId.isNullOrBlank()) return config
        val endpoint = config.registrationEndpoint
            ?: return null
        controller.throwIfCancelled()
        val body = JSONObject()
            .put("redirect_uris", JSONArray().put(redirectUri()))
            .put("client_name", "Eta MCP")
            .put("token_endpoint_auth_method", "none")
            .put("grant_types", JSONArray().put("authorization_code").put("refresh_token"))
            .put("response_types", JSONArray().put("code"))
        val response = postJson(endpoint, body, controller)
        if (!response.successful) {
            throw ProviderAuthException(
                "oauth_client_rejected",
                AppStrings.get(R.string.mcp_err_oauth_registration_failed, "动态客户端注册失败，请重试或手动配置 client id"),
            )
        }
        val clientId = response.json.optString("client_id")
            .takeIf { it.isNotBlank() && it.length <= 8_192 }
            ?: throw ProviderAuthException(
                "oauth_invalid_response",
                AppStrings.get(R.string.mcp_err_oauth_metadata_incomplete, "授权服务未公布Authorization/token地址"),
            )
        return config.copy(clientId = clientId)
    }

    /** Run the browser authorization flow, returning an encrypted-at-rest credential. */
    fun authorize(
        config: McpOAuthConfig,
        controller: AgentRunController,
        onPrompt: (String) -> Unit,
    ): McpOAuthCredential {
        val clientId = config.clientId?.takeIf { it.isNotBlank() }
            ?: throw ProviderAuthException(
                "oauth_client_rejected",
                AppStrings.get(R.string.mcp_err_oauth_no_client, "此服务不支持自动注册，请配置公开 client id 后重试"),
            )
        val state = randomValue()
        val verifier = randomValue()
        val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(
            MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)),
        )
        val receiver = try {
            LoopbackAuthorizationReceiver(callbackPort)
        } catch (_: java.io.IOException) {
            throw ProviderAuthException(
                "oauth_callback_unavailable",
                AppStrings.get(R.string.auth_err_callback_unavailable, "无法接收登录回调，请重试"),
            )
        }
        return receiver.use {
            val authorizationUrl = requireHttps(config.authorizationEndpoint.orEmpty(), R.string.mcp_err_oauth_unsafe_endpoint)
                .toHttpUrlOrNull()?.newBuilder()
                ?.addQueryParameter("response_type", "code")
                ?.addQueryParameter("client_id", clientId)
                ?.addQueryParameter("redirect_uri", receiver.redirectUri)
                ?.addQueryParameter("code_challenge", challenge)
                ?.addQueryParameter("code_challenge_method", "S256")
                ?.addQueryParameter("state", state)
                ?.apply { config.scope?.takeIf { it.isNotBlank() }?.let { addQueryParameter("scope", it) } }
                ?.apply { config.resource?.takeIf { it.isNotBlank() }?.let { addQueryParameter("resource", it) } }
                ?.build()?.toString()
                ?: throw ProviderAuthException(
                    "oauth_invalid_response",
                    AppStrings.get(R.string.mcp_err_oauth_metadata_incomplete, "授权服务未公布Authorization/token地址"),
                )
            controller.throwIfCancelled()
            onPrompt(authorizationUrl)
            val code = receiver.awaitCode(state, controller)
            controller.throwIfCancelled()
            val form = mutableMapOf(
                "grant_type" to "authorization_code",
                "code" to code,
                "code_verifier" to verifier,
                "redirect_uri" to receiver.redirectUri,
                "client_id" to clientId,
            )
            config.resource?.takeIf { it.isNotBlank() }?.let { form["resource"] = it }
            val response = http.post(config.tokenEndpoint.orEmpty(), form, controller)
            credentialFromTokenResponse(response, config, clientId, previous = null)
        }
    }

    /** Refresh-token grant; keeps the previous refresh token when the AS does not rotate it. */
    fun refresh(
        credential: McpOAuthCredential,
        config: McpOAuthConfig,
        controller: AgentRunController,
    ): McpOAuthCredential {
        val refreshToken = credential.refreshToken?.takeIf { it.isNotBlank() }
            ?: throw ProviderAuthException(
                "oauth_session_expired",
                AppStrings.get(R.string.auth_err_session_expired, "登录已失效，请重新登录"),
            )
        val clientId = credential.clientId ?: config.clientId
        require(!clientId.isNullOrBlank()) {
            AppStrings.get(R.string.mcp_err_oauth_no_client, "此服务不支持自动注册，请配置公开 client id 后重试")
        }
        val form = mutableMapOf(
            "grant_type" to "refresh_token",
            "refresh_token" to refreshToken,
            "client_id" to clientId,
        )
        config.resource?.takeIf { it.isNotBlank() }?.let { form["resource"] = it }
        val endpoint = credential.tokenEndpoint ?: config.tokenEndpoint
        require(!endpoint.isNullOrBlank()) {
            AppStrings.get(R.string.mcp_err_oauth_metadata_incomplete, "授权服务未公布Authorization/token地址")
        }
        controller.throwIfCancelled()
        val response = http.post(endpoint, form, controller)
        return credentialFromTokenResponse(response, config, clientId, previous = credential)
    }

    private fun credentialFromTokenResponse(
        response: OAuthHttpResponse,
        config: McpOAuthConfig,
        clientId: String,
        previous: McpOAuthCredential?,
    ): McpOAuthCredential {
        if (!response.successful) {
            if (response.errorCode in TERMINAL_REFRESH_ERRORS) {
                throw ProviderAuthException(
                    "oauth_session_expired",
                    AppStrings.get(R.string.auth_err_session_expired, "登录已失效，请重新登录"),
                )
            }
            if (response.errorCode == "invalid_client") {
                throw ProviderAuthException(
                    "oauth_client_rejected",
                    AppStrings.get(R.string.auth_err_client_rejected, "授权服务未接受此客户端"),
                )
            }
            throw ProviderAuthException(
                "oauth_request_failed",
                AppStrings.get(R.string.auth_err_request_failed, "授权请求失败（HTTP %1\$d），请稍后重试", response.status),
            )
        }
        val json = response.json
        val accessToken = json.optString("access_token").takeIf { it.isNotBlank() }
            ?: throw ProviderAuthException(
                "oauth_invalid_response",
                AppStrings.get(R.string.auth_err_incomplete_response, "授权服务返回的数据不完整"),
            )
        val expiresIn = json.optLong("expires_in", -1L)
        require(expiresIn in 1..31_536_000L) {
            AppStrings.get(R.string.auth_err_invalid_response, "授权服务返回的数据无效")
        }
        return McpOAuthCredential(
            accessToken = accessToken,
            refreshToken = json.optString("refresh_token").takeIf { it.isNotBlank() }
                ?: previous?.refreshToken,
            tokenType = json.optString("token_type").takeIf { it.isNotBlank() } ?: "Bearer",
            expiresAtMillis = System.currentTimeMillis() + expiresIn * 1_000L,
            scope = json.optString("scope").takeIf { it.isNotBlank() } ?: config.scope,
            clientId = clientId,
            tokenEndpoint = config.tokenEndpoint,
        )
    }

    private fun fetchAuthorizationServerMetadata(
        issuer: String,
        controller: AgentRunController,
    ): JSONObject? {
        val candidates = listOf(
            "$issuer/.well-known/oauth-authorization-server",
            "$issuer/.well-known/openid-configuration",
        )
        candidates.forEach { candidate ->
            controller.throwIfCancelled()
            val url = runCatching { requireHttps(candidate, R.string.mcp_err_oauth_unsafe_endpoint) }
                .getOrNull() ?: return@forEach
            val response = http.get(url, controller)
            if (!response.successful) return@forEach
            if (response.json.optString("authorization_endpoint").isNotBlank() &&
                response.json.optString("token_endpoint").isNotBlank()
            ) {
                return response.json
            }
            // RFC 8414 path for issuers with a path component.
            val path = url.toHttpUrlOrNull()?.encodedPath?.takeIf { it != "/" } ?: return@forEach
            val inserted = url.replace(path, "/.well-known/oauth-authorization-server$path")
            controller.throwIfCancelled()
            val insertedResponse = http.get(requireHttps(inserted, R.string.mcp_err_oauth_unsafe_endpoint), controller)
            if (insertedResponse.successful &&
                insertedResponse.json.optString("authorization_endpoint").isNotBlank() &&
                insertedResponse.json.optString("token_endpoint").isNotBlank()
            ) {
                return insertedResponse.json
            }
        }
        return null
    }

    private fun getJson(url: String, controller: AgentRunController): JSONObject {
        val response = http.get(url, controller)
        if (!response.successful) {
            throw ProviderAuthException(
                "oauth_invalid_response",
                AppStrings.get(R.string.mcp_err_oauth_metadata_failed, "无法读取 MCP 授权元数据"),
            )
        }
        return response.json
    }

    private fun postJson(url: String, body: JSONObject, controller: AgentRunController): OAuthHttpResponse {
        val request = Request.Builder()
            .url(url)
            .post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", "application/json")
            .header("Content-Type", "application/json")
            .header("User-Agent", "Eta")
            .build()
        val call = AgentHttpClient.client.newCall(request)
        val binding = controller.register(call::cancel)
        try {
            controller.throwIfCancelled()
            return call.execute().use { response ->
                controller.throwIfCancelled()
                val source = response.body?.source()
                source?.request(MAX_REGISTRATION_BYTES + 1L)
                val text = source?.readUtf8(MAX_REGISTRATION_BYTES.toLong()).orEmpty()
                val parsed = runCatching { if (text.isBlank()) JSONObject() else JSONObject(text) }
                    .getOrElse {
                        throw ProviderAuthException(
                            "oauth_invalid_response",
                            AppStrings.get(R.string.auth_err_invalid_http_response, "授权服务返回了无效响应（HTTP %1\$d）", response.code),
                        )
                    }
                OAuthHttpResponse(response.code, parsed)
            }
        } catch (_: IOException) {
            controller.throwIfCancelled()
            throw ProviderAuthException(
                "oauth_network_error",
                AppStrings.get(R.string.auth_err_network, "无法连接授权服务，请检查网络后重试"),
            )
        } finally {
            binding.close()
        }
    }

    private fun wellKnownProtectedResource(resourceUrl: String): String {
        val url = requireNotNull(resourceUrl.toHttpUrlOrNull()) {
            throw ProviderAuthException(
                "oauth_invalid_response",
                AppStrings.get(R.string.mcp_err_invalid_url, "MCP 地址无效"),
            )
        }
        require(url.isHttps) {
            throw ProviderAuthException(
                "oauth_invalid_response",
                AppStrings.get(R.string.mcp_err_oauth_unsafe_endpoint, "OAuth 端点必须使用 HTTPS"),
            )
        }
        val origin = url.scheme + "://" + url.host + (if (url.port == 443) "" else ":${url.port}")
        return "$origin/.well-known/oauth-protected-resource${url.encodedPath.trimEnd('/')}"
    }

    private fun requireHttps(raw: String, errorRes: Int): String {
        val url = raw.toHttpUrlOrNull()
        require(url != null && url.isHttps && url.username.isEmpty() && url.password.isEmpty()) {
            throw ProviderAuthException(
                "oauth_invalid_response",
                AppStrings.get(errorRes, "OAuth 端点必须使用 HTTPS"),
            )
        }
        return raw
    }

    private fun issuerFromMetadataUrl(metadataUrl: String): String? {
        val url = metadataUrl.toHttpUrlOrNull() ?: return null
        val path = url.encodedPath
        val marker = "/.well-known/oauth-protected-resource"
        val index = path.indexOf(marker)
        if (index < 0) return null
        val issuerPath = path.substringBefore(marker).trimEnd('/')
        val origin = url.scheme + "://" + url.host + (if (url.port == 443) "" else ":${url.port}")
        return origin + issuerPath
    }

    private fun stringArray(json: JSONObject, key: String): List<String> {
        val array = json.optJSONArray(key) ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            array.optString(index).takeIf { it.isNotBlank() && it.length <= 8_192 }
        }
    }

    private fun scopesSupported(json: JSONObject): String? {
        val array = json.optJSONArray("scopes_supported") ?: return null
        val scopes = (0 until array.length()).mapNotNull { index ->
            array.optString(index).takeIf { it.isNotBlank() }
        }
        return scopes.takeIf { it.isNotEmpty() }?.joinToString(" ")
    }

    private fun randomValue(): String = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(ByteArray(RANDOM_BYTES).also { SecureRandom().nextBytes(it) })

    private fun redirectUri(): String = "http://127.0.0.1:$callbackPort/auth/callback"

    internal companion object {
        /** Distinct from CodexOAuth.CALLBACK_PORT (1455) to avoid concurrent sign-in collisions. */
        const val DEFAULT_CALLBACK_PORT = 1467
        private const val RANDOM_BYTES = 32
        private const val MAX_REGISTRATION_BYTES = 262_144
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val TERMINAL_REFRESH_ERRORS = setOf(
            "invalid_grant", "invalid_refresh_token", "token_expired", "refresh_token_expired",
            "refresh_token_invalidated", "refresh_token_reused",
        )
    }
}
