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

/** 单个 MCP 服务器的 OAuth 2.1 加密凭据快照；仅保存于 Android Keystore 密文存储中。 */
@Serializable
internal data class McpOAuthCredential(
    val accessToken: String = "",
    val refreshToken: String = "",
    val expiresAt: Long? = null,
    val scope: String = "",
    val clientId: String = "",
    val clientSecret: String = "",
    val tokenEndpointAuthMethod: String = "none",
    val issuer: String = "",
    val authorizationEndpoint: String = "",
    val tokenEndpoint: String = "",
    val revocationEndpoint: String? = null,
    val resource: String = "",
    val customClientId: String = "",
    val customClientSecret: String = "",
    val customScope: String = "",
    val needsReauthorization: Boolean = false,
) {
    val isAuthorized: Boolean
        get() = !needsReauthorization && accessToken.isNotBlank()

    fun isExpiredOrExpiring(nowMillis: Long, marginMillis: Long = 60_000L): Boolean {
        val expiry = expiresAt ?: return false
        return expiry <= nowMillis + marginMillis
    }

    fun withoutTokens(needsReauth: Boolean = true): McpOAuthCredential = copy(
        accessToken = "",
        refreshToken = "",
        expiresAt = null,
        needsReauthorization = needsReauth,
    )

    override fun toString(): String =
        "McpOAuthCredential(authorized=$isAuthorized, hasRefresh=${refreshToken.isNotBlank()}, " +
            "needsReauthorization=$needsReauthorization)"
}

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
) {
    val activeTools: List<McpToolDefinition>
        get() = if (!enabled) {
            emptyList()
        } else {
            tools.filter { it.name in enabledToolNames }
        }
}
