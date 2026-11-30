package io.github.mangi.eta.data.model

import kotlinx.serialization.Serializable

internal object McpProtocolMode {
    const val AUTO = "auto"
    const val LATEST = "2026-07-28"
    const val LEGACY = "2025-11-25"
}

internal object McpAuthorizationType {
    const val NONE = "none"
    const val BEARER = "bearer"
    const val OAUTH = "oauth"
}

/** MCP OAuth 2.1 credentials; plaintext exists only in memory, encrypted at rest by McpSecretStore. */
@Serializable
internal data class McpOAuthCredential(
    val accessToken: String,
    val refreshToken: String? = null,
    val tokenType: String = "Bearer",
    val expiresAtMillis: Long? = null,
    val scope: String? = null,
    val clientId: String? = null,
    val tokenEndpoint: String? = null,
) {
    val isExpired: Boolean
        get() {
            val expiresAt = expiresAtMillis ?: return false
            return System.currentTimeMillis() >= expiresAt - TOKEN_EXPIRY_SKEW_MS
        }

    companion object {
        const val TOKEN_EXPIRY_SKEW_MS = 60_000L
    }
}

/** Non-sensitive config discovered from RFC 9728 / RFC 8414 metadata, safe to store in plaintext. */
@Serializable
internal data class McpOAuthConfig(
    val resourceMetadataUrl: String? = null,
    val issuer: String? = null,
    val authorizationEndpoint: String? = null,
    val tokenEndpoint: String? = null,
    val registrationEndpoint: String? = null,
    val clientId: String? = null,
    val scope: String? = null,
    val resource: String? = null,
)

internal enum class McpDiscoveryTruncation(val wireValue: String) {
    TOOL_LIMIT("tool_limit"),
    PAGE_LIMIT("page_limit"),
    SIZE_LIMIT("size_limit"),
    CURSOR_LOOP("cursor_loop"),
    ;

    companion object {
        fun fromWireValue(value: String?): McpDiscoveryTruncation? =
            entries.firstOrNull { it.wireValue == value }
    }
}

@Serializable
internal data class McpToolDefinition(
    val name: String,
    val title: String = "",
    val description: String = "",
    val inputSchemaJson: String,
    val readOnlyHint: Boolean? = null,
    val destructiveHint: Boolean? = null,
    val idempotentHint: Boolean? = null,
    val openWorldHint: Boolean? = null,
)

@Serializable
internal data class McpServerSetting(
    val id: String,
    val name: String,
    val url: String,
    val enabled: Boolean = true,
    val protocolMode: String = McpProtocolMode.AUTO,
    val authorizationType: String = McpAuthorizationType.NONE,
    val tools: List<McpToolDefinition> = emptyList(),
    val enabledToolNames: Set<String> = emptySet(),
    val createdAt: Long = System.currentTimeMillis(),
    val sortOrder: Int = 0,
    val lastRefreshedAt: Long? = null,
    val lastProtocolVersion: String? = null,
    val toolsExpireAt: Long? = null,
    val toolsTruncationReason: McpDiscoveryTruncation? = null,
    val oauthConfigJson: String? = null,
) {
    val activeTools: List<McpToolDefinition>
        get() = if (!enabled) {
            emptyList()
        } else {
            tools.filter { it.name in enabledToolNames }
        }
}
