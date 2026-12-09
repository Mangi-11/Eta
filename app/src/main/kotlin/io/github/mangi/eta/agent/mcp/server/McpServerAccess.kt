package io.github.mangi.eta.agent.mcp.server

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** 网络来源、Host、令牌与失败限速的统一判定；不触碰 Android API，便于单测。 */
internal class McpServerAccess(
    private val token: () -> String?,
    private val lanEnabled: () -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    sealed interface Decision {
        data object Allowed : Decision
        data class Denied(val status: Int, val message: String, val headers: Map<String, String> = emptyMap()) : Decision
    }

    private class FailureWindow(var startedAt: Long, var count: Int, var blockedUntil: Long = 0)

    private val failures = ConcurrentHashMap<String, FailureWindow>()

    fun check(request: McpHttpRequest): Decision {
        val remote = request.remoteAddress
        if (!remote.isLoopbackAddress && !(lanEnabled() && isPrivateNetwork(remote))) {
            return Decision.Denied(403, "Remote address not allowed")
        }
        // 浏览器发起的请求都会带 Origin；MCP 客户端不需要它。一律拒绝可阻断 DNS rebinding 与网页跨站调用。
        if (request.header("origin") != null) return Decision.Denied(403, "Origin not allowed")
        if (!lanEnabled() && !isLoopbackHost(request.header("host"))) {
            return Decision.Denied(403, "Host not allowed")
        }
        val key = remote.hostAddress.orEmpty()
        val now = clock()
        failures[key]?.let { window ->
            if (window.blockedUntil > now) {
                val retryAfter = ((window.blockedUntil - now + 999) / 1000).coerceAtLeast(1)
                return Decision.Denied(429, "Too many failed attempts", mapOf("Retry-After" to retryAfter.toString()))
            }
        }
        val expected = token()?.takeIf { it.isNotBlank() }
            ?: return Decision.Denied(503, "Server token unavailable")
        val presented = request.header("authorization")
            ?.takeIf { it.regionMatches(0, BEARER_PREFIX, 0, BEARER_PREFIX.length, ignoreCase = true) }
            ?.substring(BEARER_PREFIX.length)
            ?.trim()
            .orEmpty()
        if (!MessageDigest.isEqual(presented.toByteArray(), expected.toByteArray())) {
            recordFailure(key, now)
            return Decision.Denied(401, "Invalid or missing bearer token", mapOf("WWW-Authenticate" to "Bearer"))
        }
        failures.remove(key)
        return Decision.Allowed
    }

    private fun recordFailure(key: String, now: Long) {
        if (failures.size > MAX_TRACKED_ADDRESSES) failures.clear()
        val window = failures.getOrPut(key) { FailureWindow(now, 0) }
        synchronized(window) {
            if (now - window.startedAt > FAILURE_WINDOW_MS) {
                window.startedAt = now
                window.count = 0
            }
            window.count++
            if (window.count >= MAX_FAILURES) {
                window.blockedUntil = now + BLOCK_MS
                window.count = 0
                window.startedAt = now
            }
        }
    }

    companion object {
        private const val BEARER_PREFIX = "Bearer "
        private const val FAILURE_WINDOW_MS = 60_000L
        private const val MAX_FAILURES = 10
        private const val BLOCK_MS = 60_000L
        private const val MAX_TRACKED_ADDRESSES = 1024

        fun isPrivateNetwork(address: InetAddress): Boolean {
            if (address.isLoopbackAddress || address.isSiteLocalAddress || address.isLinkLocalAddress) return true
            val bytes = address.address
            return when (address) {
                // 100.64.0.0/10：运营商级 NAT，也是 Tailscale 等组网工具的地址段
                is Inet4Address -> (bytes[0].toInt() and 0xff) == 100 && (bytes[1].toInt() and 0xc0) == 64
                // fc00::/7：IPv6 唯一本地地址
                is Inet6Address -> (bytes[0].toInt() and 0xfe) == 0xfc
                else -> false
            }
        }

        fun isLoopbackHost(host: String?): Boolean {
            val name = host?.trim()?.lowercase() ?: return false
            val hostname = if (name.startsWith("[")) name.substringBefore(']') + "]" else name.substringBefore(':')
            return hostname == "127.0.0.1" || hostname == "localhost" || hostname == "[::1]"
        }
    }
}
