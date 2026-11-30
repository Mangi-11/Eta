package io.github.mangi.eta.agent.mcp

import io.github.mangi.eta.R
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.data.model.McpServerSetting
import io.github.mangi.eta.data.repository.McpServerRepository

internal object McpServerManager {
    /** Backwards-compatible entry point for a fixed bearer token. */
    fun discover(
        server: McpServerSetting,
        bearerToken: String?,
    ): McpServerSetting = discover(server) { bearerToken }

    /** Discover tools using a live token provider (bearer or OAuth access token). */
    fun discover(
        server: McpServerSetting,
        tokenProvider: () -> String?,
    ): McpServerSetting = McpHttpClient(server, tokenProvider).use { client ->
        val discovery = client.discoverTools()
        discovery.truncation?.let { reason ->
            AndroidAgentLogger.warn(
                "MCP tool discovery truncated: serverId=${server.id}, " +
                    "imported=${discovery.tools.size}, reason=${reason.wireValue}",
            )
        }
        val availableNames = discovery.tools.mapTo(mutableSetOf()) { it.name }
        val refreshedAt = System.currentTimeMillis()
        server.copy(
            tools = discovery.tools,
            enabledToolNames = server.enabledToolNames.intersect(availableNames),
            lastRefreshedAt = refreshedAt,
            lastProtocolVersion = discovery.protocolVersion,
            toolsExpireAt = discovery.cacheTtlMs?.let { ttl ->
                if (ttl > Long.MAX_VALUE - refreshedAt) Long.MAX_VALUE else refreshedAt + ttl
            },
            toolsTruncationReason = discovery.truncation,
        )
    }

    /**
     * Refresh a stored server. OAuth tokens are refreshed transparently when expired;
     * interactive re-authorization is required when no refresh token is available.
     */
    suspend fun refresh(
        serverId: String,
        controller: AgentRunController = AgentRunController(),
    ): McpServerSetting {
        val server = requireNotNull(McpServerRepository.serverById(serverId)) {
            AppStrings.get(R.string.mcp_err_server_not_found, "MCP 服务器不存在")
        }
        if (server.authorizationType == io.github.mangi.eta.data.model.McpAuthorizationType.OAUTH &&
            !McpServerRepository.refreshOAuthIfNeeded(server, controller)
        ) {
            throw McpOAuthRequiredException(null)
        }
        val refreshed = discover(server) { McpServerRepository.effectiveToken(server) }
        McpServerRepository.update(refreshed)
        return refreshed
    }
}
