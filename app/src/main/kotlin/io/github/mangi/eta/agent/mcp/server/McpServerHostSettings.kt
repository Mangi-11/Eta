package io.github.mangi.eta.agent.mcp.server

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import io.github.mangi.eta.data.repository.McpSecretStore
import java.security.SecureRandom
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class McpServerHostSettings(
    val enabled: Boolean = false,
    val lanEnabled: Boolean = false,
    val port: Int = DEFAULT_PORT,
    val tiers: Set<McpExposureTier> = McpExposureTier.defaults,
    val allowRoot: Boolean = false,
    val confirmSensitive: Boolean = true,
) {
    companion object {
        const val DEFAULT_PORT = 8790
    }
}

/** 服务配置保存在 App 私有偏好；访问令牌复用 MCP 凭据的 Keystore 加密存储。 */
internal object McpServerHostSettingsRepository {
    private const val PREFS = "eta_mcp_server"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_LAN = "lan_enabled"
    private const val KEY_PORT = "port"
    private const val KEY_TIERS = "tiers"
    private const val KEY_ALLOW_ROOT = "allow_root"
    private const val KEY_CONFIRM = "confirm_sensitive"
    private const val TOKEN_ID = "__eta_mcp_server_host__"
    private const val TOKEN_BYTES = 32

    private val state = MutableStateFlow(McpServerHostSettings())
    val settings: StateFlow<McpServerHostSettings> = state.asStateFlow()

    @Volatile private var preferences: SharedPreferences? = null
    @Volatile private var cachedToken: String? = null

    fun init(context: Context) {
        if (preferences != null) return
        synchronized(this) {
            if (preferences != null) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            state.value = read(prefs)
            preferences = prefs
        }
    }

    fun update(context: Context, transform: (McpServerHostSettings) -> McpServerHostSettings): McpServerHostSettings {
        init(context)
        synchronized(this) {
            val next = transform(state.value)
            requireNotNull(preferences).edit()
                .putBoolean(KEY_ENABLED, next.enabled)
                .putBoolean(KEY_LAN, next.lanEnabled)
                .putInt(KEY_PORT, next.port)
                .putStringSet(KEY_TIERS, next.tiers.mapTo(mutableSetOf()) { it.wireValue })
                .putBoolean(KEY_ALLOW_ROOT, next.allowRoot)
                .putBoolean(KEY_CONFIRM, next.confirmSensitive)
                .apply()
            state.value = next
            return next
        }
    }

    /** 首次读取时生成 256 bit 随机令牌；之后从内存缓存返回，避免每个请求都解密 Keystore。 */
    fun token(context: Context): String {
        cachedToken?.let { return it }
        synchronized(this) {
            cachedToken?.let { return it }
            val store = McpSecretStore(context)
            val token = store.bearerToken(TOKEN_ID) ?: newToken().also { store.setBearerToken(TOKEN_ID, it) }
            cachedToken = token
            return token
        }
    }

    fun regenerateToken(context: Context): String = synchronized(this) {
        newToken().also {
            McpSecretStore(context).setBearerToken(TOKEN_ID, it)
            cachedToken = it
        }
    }

    fun cachedToken(): String? = cachedToken

    private fun newToken(): String {
        val bytes = ByteArray(TOKEN_BYTES).also(SecureRandom()::nextBytes)
        return "eta_" + Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    }

    private fun read(prefs: SharedPreferences): McpServerHostSettings {
        val defaults = McpServerHostSettings()
        val tiers = prefs.getStringSet(KEY_TIERS, null)
            ?.mapNotNullTo(linkedSetOf()) { McpExposureTier.fromWireValue(it) }
            ?: defaults.tiers
        return McpServerHostSettings(
            enabled = prefs.getBoolean(KEY_ENABLED, defaults.enabled),
            lanEnabled = prefs.getBoolean(KEY_LAN, defaults.lanEnabled),
            port = prefs.getInt(KEY_PORT, defaults.port).takeIf { it in 1..65535 } ?: defaults.port,
            tiers = tiers,
            allowRoot = prefs.getBoolean(KEY_ALLOW_ROOT, defaults.allowRoot),
            confirmSensitive = prefs.getBoolean(KEY_CONFIRM, defaults.confirmSensitive),
        )
    }
}
