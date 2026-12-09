package io.github.mangi.eta.agent.device

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class PrivilegeMethod { ROOT, SHIZUKU, DHIZUKU }

/** 用户选择的授权方式。Root 才是 uid 0；Shizuku 与 Dhizuku 只表示 shell。 */
internal object PrivilegePolicy {
    private const val PREFERENCES = "eta_privilege_method"
    private const val METHOD = "method"
    private const val LIMIT_DISMISSED = "shell_limit_dismissed"
    private const val LIMIT_LAST_SHOWN = "shell_limit_last_shown"
    const val LIMIT_INTERVAL_MS = 12 * 60 * 60 * 1000L

    private val mutableMethod = MutableStateFlow(PrivilegeMethod.ROOT)
    val method: StateFlow<PrivilegeMethod> = mutableMethod.asStateFlow()
    private var preferences: android.content.SharedPreferences? = null

    fun initialize(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        preferences = prefs
        mutableMethod.value = methodOf(prefs.getString(METHOD, PrivilegeMethod.ROOT.name))
    }

    fun select(context: Context, method: PrivilegeMethod) {
        val prefs = preferences(context)
        prefs.edit().putString(METHOD, method.name).apply()
        mutableMethod.value = method
        when (method) {
            PrivilegeMethod.ROOT -> RootAccess.request(context)
            PrivilegeMethod.SHIZUKU -> PrivilegedApiAccess.requestShizuku(context)
            PrivilegeMethod.DHIZUKU -> PrivilegedApiAccess.requestDhizuku(context)
        }
    }

    fun useSu(): Boolean = mutableMethod.value == PrivilegeMethod.ROOT && RootAccess.isGranted

    fun useShell(): Boolean =
        mutableMethod.value == PrivilegeMethod.SHIZUKU &&
            PrivilegedApiAccess.state.value.provider == PrivilegedApiProvider.SHIZUKU

    fun useDeviceOwner(): Boolean =
        mutableMethod.value == PrivilegeMethod.DHIZUKU &&
            PrivilegedApiAccess.state.value.provider == PrivilegedApiProvider.DHIZUKU

    fun shouldShowShellLimitation(nowMs: Long = System.currentTimeMillis()): Boolean {
        val prefs = preferences ?: return false
        if (!(useShell() || useDeviceOwner()) || prefs.getBoolean(LIMIT_DISMISSED, false)) return false
        return nowMs - prefs.getLong(LIMIT_LAST_SHOWN, 0L) >= LIMIT_INTERVAL_MS
    }

    fun markShellLimitationShown(nowMs: Long = System.currentTimeMillis()) {
        preferences?.edit()?.putLong(LIMIT_LAST_SHOWN, nowMs)?.apply()
    }

    fun dismissShellLimitation() {
        preferences?.edit()?.putBoolean(LIMIT_DISMISSED, true)?.apply()
    }

    private fun preferences(context: Context) = preferences ?: context.applicationContext
        .getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        .also { preferences = it }

    private fun methodOf(value: String?): PrivilegeMethod =
        PrivilegeMethod.entries.firstOrNull { it.name == value } ?: PrivilegeMethod.ROOT
}

internal fun shouldShowShellLimitation(
    shellActive: Boolean,
    dismissed: Boolean,
    elapsedSinceShownMs: Long,
    intervalMs: Long = PrivilegePolicy.LIMIT_INTERVAL_MS,
): Boolean = shellActive && !dismissed && elapsedSinceShownMs >= intervalMs

internal fun privilegedCommandAllowed(
    command: String,
    shell: Boolean,
    deviceOwner: Boolean,
): Boolean = when {
    shell -> PrivilegedCommandPolicy.allowsShell(command)
    deviceOwner -> PrivilegedCommandPolicy.allowsDeviceOwner(command)
    else -> false
}
