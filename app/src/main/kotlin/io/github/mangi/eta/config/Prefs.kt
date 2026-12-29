package io.github.mangi.eta.config

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import io.github.libxposed.service.XposedService
import io.github.mangi.eta.agent.context.PersonalSearchTools
import io.github.mangi.eta.agent.model.catalog.AgentFileToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentPhoneToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentTerminalToolCatalog
import io.github.mangi.eta.agent.tool.AgentConsolidatedTools
import io.github.mangi.eta.data.model.ReasoningEffort
import org.json.JSONArray

/**
 * 模块配置中枢。
 *
 * - Hook 进程（system_server / SystemUI / Google / 识屏与系统记忆等）在模块加载时调用
 *   [attachRemote]，缓存框架提供的只读 [SharedPreferences]；之后所有拦截回调用 [isEnabled]
 *   读取当前进程持有的 remote preferences。
 * - Eta Runtime 自己消费的开关保存在 App 私有配置中，不依赖 Xposed Service。
 * - Hook 消费的开关通过 [remotePreferencesForUi] 写入 RemotePreferences；
 *   XposedService 未就绪时不提供本地假 fallback。
 *
 * 基于 libxposed API 102 的 [io.github.libxposed.api.XposedInterface.getRemotePreferences]
 * 与 service 102 的 [XposedService.getRemotePreferences]，两端共用同一 group。
 */
internal object Prefs {

    /** 远程配置组名，UI 写入与 Hook 读取必须一致。 */
    const val GROUP = "eta_prefs"

    private const val LOCAL_AGENT_GROUP = "eta_agent_preferences"

    /** 所有功能开关 key。默认值按功能风险独立定义。 */
    object Keys {
        const val POWER_KEY_ASSISTANT_TARGET = "power_key_assistant_target"
        // 兼容旧版布尔协议；新 UI 不再写入，缺少三态配置时 true 仍表示 Gemini。
        const val POWER_KEY_TAKEOVER = "power_key_takeover"
        const val ASSISTANT_AUTO_CONFIG = "assistant_auto_config"
        const val GESTURE_BAR_CIRCLE_TO_SEARCH = "gesture_bar_circle_to_search"
        const val DOUBLE_FINGER_CIRCLE_TO_SEARCH = "double_finger_circle_to_search"
        const val AGENT_TERMINAL_TOOLS = "agent_terminal_tools"
        const val AGENT_BROWSER_TOOLS = "agent_browser_tools"
        const val AGENT_DEVICE_DIRECT_TOOLS = "agent_device_direct_tools"
        const val AGENT_DEVICE_SENSITIVE_READ_TOOLS = "agent_device_sensitive_read_tools"
        const val AGENT_DEVICE_SENSITIVE_ACTION_TOOLS = "agent_device_sensitive_action_tools"
        const val AGENT_DEFAULT_REASONING_EFFORT = "agent_default_reasoning_effort"
        const val AGENT_AUTO_COMPACTION_ENABLED = "agent_auto_compaction_enabled"
        const val AGENT_SUBAGENT_ENABLED = "agent_subagent_enabled"
        const val AGENT_VIRTUAL_DISPLAY_ENABLED = "agent_virtual_display_enabled"
        const val AGENT_KEEP_SCREEN_ON_ENABLED = "agent_keep_screen_on_enabled"
        const val AGENT_MIND_ENABLED = "agent_mind_enabled"
        const val AGENT_MIND_MULTI_SOURCE_ENABLED = "agent_mind_multi_source_enabled"
        const val AGENT_MIND_PROACTIVE_NOTIFICATIONS_ENABLED = "agent_mind_proactive_notifications_enabled"
        const val AGENT_MIND_EXCLUDED_PACKAGES_JSON = "agent_mind_excluded_packages_json"
        const val AGENT_RUNTIME_CONFIG_JSON = "agent_runtime_config_json"
        const val AGENT_DISABLED_TOOLS_JSON = "agent_disabled_tools_json"

        /** 全部布尔开关及其默认值。 */
        val BOOLEAN_DEFAULTS: Map<String, Boolean> = mapOf(
            POWER_KEY_TAKEOVER to false,
            ASSISTANT_AUTO_CONFIG to false,
            GESTURE_BAR_CIRCLE_TO_SEARCH to true,
            DOUBLE_FINGER_CIRCLE_TO_SEARCH to false,
            AGENT_TERMINAL_TOOLS to true,
            AGENT_BROWSER_TOOLS to true,
            AGENT_DEVICE_DIRECT_TOOLS to true,
            AGENT_DEVICE_SENSITIVE_READ_TOOLS to true,
            AGENT_DEVICE_SENSITIVE_ACTION_TOOLS to true,
            AGENT_AUTO_COMPACTION_ENABLED to true,
            AGENT_SUBAGENT_ENABLED to true,
            AGENT_VIRTUAL_DISPLAY_ENABLED to true,
            AGENT_KEEP_SCREEN_ON_ENABLED to true,
            AGENT_MIND_ENABLED to true,
            AGENT_MIND_MULTI_SOURCE_ENABLED to true,
            AGENT_MIND_PROACTIVE_NOTIFICATIONS_ENABLED to true,
        )

        /** 由 Eta Runtime 最终裁决、不要求 Xposed 框架在线的开关。 */
        val LOCAL_AGENT_KEYS: Set<String> = setOf(
            AGENT_TERMINAL_TOOLS,
            AGENT_BROWSER_TOOLS,
            AGENT_DEVICE_DIRECT_TOOLS,
            AGENT_DEVICE_SENSITIVE_READ_TOOLS,
            AGENT_DEVICE_SENSITIVE_ACTION_TOOLS,
            AGENT_AUTO_COMPACTION_ENABLED,
            AGENT_SUBAGENT_ENABLED,
            AGENT_VIRTUAL_DISPLAY_ENABLED,
            AGENT_KEEP_SCREEN_ON_ENABLED,
            AGENT_MIND_ENABLED,
            AGENT_MIND_MULTI_SOURCE_ENABLED,
            AGENT_MIND_PROACTIVE_NOTIFICATIONS_ENABLED,
        )
    }

    /** Hook 进程缓存的只读 remote preferences，由 ModuleMain 在 onModuleLoaded 注入。 */
    @Volatile
    private var remote: SharedPreferences? = null

    /** system_server 进程内经直连控制广播更新的实时助理配置覆写，用于兜底远端推送失步。 */
    @Volatile
    private var livePowerAssistantTarget: PowerAssistantTarget? = null

    @Volatile
    private var liveAssistantAutoConfig: Boolean? = null

    @Volatile
    private var lastLiveAssistantSyncUptimeMs: Long = 0L

    @Volatile
    private var localAgent: SharedPreferences? = null

    /** App 进程调用：初始化不依赖 Xposed Service 的 Agent 配置。 */
    fun initLocal(context: Context) {
        if (localAgent == null) {
            synchronized(this) {
                if (localAgent == null) {
                    localAgent = context.applicationContext.getSharedPreferences(
                        LOCAL_AGENT_GROUP,
                        Context.MODE_PRIVATE,
                    ).also {
                        migrateLegacyGroupSwitchesIfNeeded(it)
                        migrateLegacyThinkingSwitchIfNeeded(it)
                    }
                }
            }
        }
    }

    /** Hook 进程调用：缓存框架提供的只读 SharedPreferences。 */
    fun attachRemote(prefs: SharedPreferences?) {
        remote = prefs
        livePowerAssistantTarget = null
        liveAssistantAutoConfig = null
        lastLiveAssistantSyncUptimeMs = 0L
    }

    /**
     * system_server 收到经认证的直连同步广播后即时生效，
     * 避免热更新或框架推送异常导致电源键热路径与默认助理校正继续读到旧快照。
     */
    fun applyLiveAssistantSelection(
        target: PowerAssistantTarget,
        autoConfig: Boolean,
        nowUptimeMs: Long = SystemClock.uptimeMillis(),
    ) {
        livePowerAssistantTarget = target
        liveAssistantAutoConfig = autoConfig
        lastLiveAssistantSyncUptimeMs = nowUptimeMs
    }

    /**
     * 当 RemotePreferences 自身仍能正常回调时，在防乱序窗口之外放开对应键的实时覆写，
     * 保持双通道长期一致，同时避免延迟到达的旧 oneway 推送覆盖较新的直连切换。
     */
    fun onRemoteAssistantPreferenceChanged(
        key: String?,
        nowUptimeMs: Long = SystemClock.uptimeMillis(),
    ): Boolean {
        val lastSync = lastLiveAssistantSyncUptimeMs
        if (lastSync > 0L && nowUptimeMs - lastSync in 0L until LIVE_ASSISTANT_OVERRIDE_GRACE_MS) {
            return false
        }
        when (key) {
            Keys.POWER_KEY_ASSISTANT_TARGET -> livePowerAssistantTarget = null
            Keys.ASSISTANT_AUTO_CONFIG -> liveAssistantAutoConfig = null
            null -> {
                livePowerAssistantTarget = null
                liveAssistantAutoConfig = null
            }
        }
        return true
    }

    /** Hook 进程监听框架下发的配置变化；listener 必须由调用方在进程生命周期内强引用。 */
    fun registerRemoteListener(listener: SharedPreferences.OnSharedPreferenceChangeListener): Boolean {
        val preferences = remote ?: return false
        preferences.registerOnSharedPreferenceChangeListener(listener)
        return true
    }

    /**
     * 读取布尔开关。remote 不可用（框架未注入或调用失败）时回退各功能自己的默认值；
     * 默认值与设置页展示保持一致。
     */
    fun isEnabled(key: String): Boolean {
        if (key == Keys.ASSISTANT_AUTO_CONFIG) {
            liveAssistantAutoConfig?.let { return it }
        }
        val default = Keys.BOOLEAN_DEFAULTS[key] ?: true
        val preferences = if (key in Keys.LOCAL_AGENT_KEYS) localAgent ?: remote else remote
        return preferences?.getBoolean(key, default) ?: default
    }

    fun getString(key: String): String {
        return remote?.getString(key, "") ?: ""
    }

    fun defaultReasoningEffort(
        preferences: SharedPreferences? = localAgent ?: remote,
    ): ReasoningEffort {
        val raw = runCatching {
            preferences?.getString(Keys.AGENT_DEFAULT_REASONING_EFFORT, null)
        }.getOrNull()
        return ReasoningEffort.fromWireValue(raw) ?: ReasoningEffort.DEFAULT
    }

    fun powerAssistantTarget(): PowerAssistantTarget =
        livePowerAssistantTarget ?: powerAssistantTarget(remote)

    fun powerAssistantTarget(preferences: SharedPreferences?): PowerAssistantTarget {
        val persistedValue = runCatching {
            preferences?.getString(Keys.POWER_KEY_ASSISTANT_TARGET, null)
        }.getOrNull()
        val legacyDefault = Keys.BOOLEAN_DEFAULTS.getValue(Keys.POWER_KEY_TAKEOVER)
        val legacyTakeover = runCatching {
            preferences?.getBoolean(Keys.POWER_KEY_TAKEOVER, legacyDefault)
        }.getOrNull() ?: legacyDefault
        return PowerAssistantTarget.resolve(persistedValue, legacyTakeover)
    }

    @Volatile
    private var cachedRemoteService: XposedService? = null

    @Volatile
    private var cachedRemotePrefs: SharedPreferences? = null

    /**
     * 仅从进程内缓存读取已绑定服务的 RemotePreferences，避免 UI 首帧在主线程触发同步 Binder。
     */
    fun cachedRemotePreferencesForUi(service: XposedService?): SharedPreferences? {
        if (service == null) return null
        return cachedRemotePrefs?.takeIf { cachedRemoteService === service }
    }

    /**
     * UI 进程获取可写的 RemotePreferences。
     *
     * [XposedService.getRemotePreferences] 的 commit 会同步等待 binder 提交到 LSPosed
     * 数据库，失败返回 false；service 未就绪时返回 null，让 UI 保持不可写。
     */
    fun remotePreferencesForUi(service: XposedService?): SharedPreferences? {
        if (service == null) {
            cachedRemoteService = null
            cachedRemotePrefs = null
            return null
        }
        cachedRemotePrefs?.takeIf { cachedRemoteService === service }?.let { return it }
        return runCatching { service.getRemotePreferences(GROUP) }
            .getOrNull()
            ?.also { resolved ->
                cachedRemoteService = service
                cachedRemotePrefs = resolved
            }
    }

    /** Eta 设置页与 Runtime 使用的本地 Agent 配置，不依赖 LSPosed。 */
    fun localAgentPreferences(): SharedPreferences? = localAgent

    /**
     * 首次升级优先把已有 RemotePreferences 值迁入本地；之后本地值是事实源，并在框架
     * 可用时回写远端，让仍在目标进程中组装请求的 Hook 入口拿到一致的初始配置。
     */
    fun reconcileAgentPreferences(service: XposedService?) {
        val local = localAgent ?: return
        val remotePreferences = remotePreferencesForUi(service) ?: return
        val localEditor = local.edit()
        val remoteEditor = remotePreferences.edit()
        var updateLocal = false
        var updateRemote = false

        Keys.LOCAL_AGENT_KEYS.forEach { key ->
            val default = Keys.BOOLEAN_DEFAULTS.getValue(key)
            when {
                local.contains(key) -> {
                    remoteEditor.putBoolean(key, local.getBoolean(key, default))
                    updateRemote = true
                }
                remotePreferences.contains(key) -> {
                    localEditor.putBoolean(key, remotePreferences.getBoolean(key, default))
                    updateLocal = true
                }
            }
        }
        when {
            local.contains(Keys.AGENT_DEFAULT_REASONING_EFFORT) -> {
                remoteEditor.putString(
                    Keys.AGENT_DEFAULT_REASONING_EFFORT,
                    local.getString(Keys.AGENT_DEFAULT_REASONING_EFFORT, ReasoningEffort.DEFAULT.wireValue),
                )
                updateRemote = true
            }
            remotePreferences.contains(Keys.AGENT_DEFAULT_REASONING_EFFORT) -> {
                localEditor.putString(
                    Keys.AGENT_DEFAULT_REASONING_EFFORT,
                    remotePreferences.getString(
                        Keys.AGENT_DEFAULT_REASONING_EFFORT,
                        ReasoningEffort.DEFAULT.wireValue,
                    ),
                )
                updateLocal = true
            }
            remotePreferences.contains(LEGACY_AGENT_THINKING_ENABLED) &&
                !remotePreferences.getBoolean(LEGACY_AGENT_THINKING_ENABLED, true) -> {
                localEditor.putString(Keys.AGENT_DEFAULT_REASONING_EFFORT, ReasoningEffort.OFF.wireValue)
                remoteEditor.putString(Keys.AGENT_DEFAULT_REASONING_EFFORT, ReasoningEffort.OFF.wireValue)
                updateLocal = true
                updateRemote = true
            }
        }
        if (remotePreferences.contains(LEGACY_AGENT_THINKING_ENABLED)) {
            remoteEditor.remove(LEGACY_AGENT_THINKING_ENABLED)
            updateRemote = true
        }
        when {
            local.contains(Keys.AGENT_DISABLED_TOOLS_JSON) -> {
                remoteEditor.putString(
                    Keys.AGENT_DISABLED_TOOLS_JSON,
                    local.getString(Keys.AGENT_DISABLED_TOOLS_JSON, "[]"),
                )
                updateRemote = true
            }
            remotePreferences.contains(Keys.AGENT_DISABLED_TOOLS_JSON) -> {
                localEditor.putString(
                    Keys.AGENT_DISABLED_TOOLS_JSON,
                    remotePreferences.getString(Keys.AGENT_DISABLED_TOOLS_JSON, "[]"),
                )
                updateLocal = true
            }
        }
        when {
            local.contains(Keys.AGENT_MIND_EXCLUDED_PACKAGES_JSON) -> {
                remoteEditor.putString(
                    Keys.AGENT_MIND_EXCLUDED_PACKAGES_JSON,
                    local.getString(Keys.AGENT_MIND_EXCLUDED_PACKAGES_JSON, "[]"),
                )
                updateRemote = true
            }
            remotePreferences.contains(Keys.AGENT_MIND_EXCLUDED_PACKAGES_JSON) -> {
                localEditor.putString(
                    Keys.AGENT_MIND_EXCLUDED_PACKAGES_JSON,
                    remotePreferences.getString(Keys.AGENT_MIND_EXCLUDED_PACKAGES_JSON, "[]"),
                )
                updateLocal = true
            }
        }
        if (updateLocal) localEditor.commit()
        if (updateRemote) runCatching { remoteEditor.commit() }
    }

    fun isMindEnabled(): Boolean = isEnabled(Keys.AGENT_MIND_ENABLED)

    fun isMindMultiSourceEnabled(): Boolean = isEnabled(Keys.AGENT_MIND_MULTI_SOURCE_ENABLED)

    fun isMindProactiveNotificationsEnabled(): Boolean =
        isEnabled(Keys.AGENT_MIND_PROACTIVE_NOTIFICATIONS_ENABLED)

    fun mindExcludedPackages(
        preferences: SharedPreferences? = localAgent ?: remote,
    ): Set<String> {
        val prefs = preferences ?: return DEFAULT_MIND_EXCLUDED_PACKAGES
        if (!prefs.contains(Keys.AGENT_MIND_EXCLUDED_PACKAGES_JSON)) {
            return DEFAULT_MIND_EXCLUDED_PACKAGES
        }
        val raw = runCatching {
            prefs.getString(Keys.AGENT_MIND_EXCLUDED_PACKAGES_JSON, null)
        }.getOrNull() ?: return DEFAULT_MIND_EXCLUDED_PACKAGES
        return runCatching {
            val array = JSONArray(raw)
            buildSet(array.length()) {
                for (index in 0 until array.length()) {
                    val pkg = array.optString(index).trim()
                    if (pkg.isNotEmpty()) add(pkg)
                }
            }
        }.getOrDefault(DEFAULT_MIND_EXCLUDED_PACKAGES)
    }

    fun syncMindPreferences(
        enabled: Boolean,
        multiSourceEnabled: Boolean,
        proactiveNotificationsEnabled: Boolean,
        excludedPackages: Set<String>,
    ) {
        val local = localAgent ?: return
        local.edit()
            .putBoolean(Keys.AGENT_MIND_ENABLED, enabled)
            .putBoolean(Keys.AGENT_MIND_MULTI_SOURCE_ENABLED, multiSourceEnabled)
            .putBoolean(Keys.AGENT_MIND_PROACTIVE_NOTIFICATIONS_ENABLED, proactiveNotificationsEnabled)
            .putString(
                Keys.AGENT_MIND_EXCLUDED_PACKAGES_JSON,
                JSONArray(excludedPackages.sorted()).toString(),
            )
            .apply()
    }

    /** 将运行时工具名映射为工具列表中的主开关标识，确保同一能力的不同动作变体受同一开关约束。 */
    fun canonicalToolSwitchId(toolName: String): String = when (toolName) {
        "tap" -> "tap_area"
        "long_press_element" -> "long_press"
        "scroll_element" -> "scroll"
        "input_text", "replace_text", "clear_text", "paste_text" -> "type_text"
        "wait", "wait_for_package" -> "wait_for_text"
        "browser_read", "browser_interact", "browser_screenshot" -> "browser_use"
        "search_coloros_notes" -> AgentConsolidatedTools.parentOf("search_notes")?.name ?: "search_notes"
        "search_coloros_memories" -> AgentConsolidatedTools.parentOf("search_system_memories")?.name ?: "search_system_memories"
        else -> {
            val canonical = PersonalSearchTools.canonical(toolName)
            AgentConsolidatedTools.parentOf(canonical)?.name ?: canonical
        }
    }

    fun disabledTools(preferences: SharedPreferences? = localAgent ?: remote): Set<String> {
        val raw = runCatching {
            preferences?.getString(Keys.AGENT_DISABLED_TOOLS_JSON, null)
        }.getOrNull().orEmpty()
        if (raw.isBlank()) return emptySet()
        return runCatching {
            val array = JSONArray(raw)
            buildSet(array.length()) {
                for (index in 0 until array.length()) {
                    val item = array.optString(index).trim()
                    if (item.isNotEmpty()) add(item)
                }
            }
        }.getOrDefault(emptySet())
    }

    fun isToolEnabledInSet(toolName: String, disabled: Set<String>): Boolean {
        if (disabled.isEmpty()) return true
        val canonical = canonicalToolSwitchId(toolName)
        if (toolName in disabled || canonical in disabled) return false
        val legacyChildren = AgentConsolidatedTools.legacyToolNamesFor(canonical)
        if (legacyChildren.isNotEmpty() && legacyChildren.all { it in disabled }) return false
        return true
    }

    fun isToolEnabled(
        toolName: String,
        preferences: SharedPreferences? = localAgent ?: remote,
    ): Boolean = isToolEnabledInSet(toolName, disabledTools(preferences))

    fun applyToolToggle(
        current: Set<String>,
        toolNames: Collection<String>,
        enabled: Boolean,
    ): Set<String> = current.toMutableSet().apply {
        toolNames.forEach { rawName ->
            val canonical = canonicalToolSwitchId(rawName)
            if (enabled) {
                remove(rawName)
                remove(canonical)
                removeAll(AgentConsolidatedTools.legacyToolNamesFor(canonical))
            } else {
                add(canonical)
            }
        }
    }

    fun setToolEnabled(
        toolName: String,
        enabled: Boolean,
        service: XposedService? = null,
    ): Boolean = setToolsEnabled(listOf(toolName), enabled, service)

    fun setToolsEnabled(
        toolNames: Collection<String>,
        enabled: Boolean,
        service: XposedService? = null,
    ): Boolean {
        val local = localAgent ?: return false
        val updated = applyToolToggle(disabledTools(local), toolNames, enabled)
        val encoded = JSONArray(updated.sorted()).toString()
        val editor = local.edit().putString(Keys.AGENT_DISABLED_TOOLS_JSON, encoded)
        LEGACY_TOOL_GROUP_KEYS.forEach { key ->
            if (local.contains(key) && !local.getBoolean(key, true)) {
                editor.putBoolean(key, true)
            }
        }
        val committed = runCatching { editor.commit() }.getOrDefault(false)
        if (committed && service != null) {
            reconcileAgentPreferences(service)
        }
        return committed
    }

    private fun migrateLegacyGroupSwitchesIfNeeded(local: SharedPreferences) {
        if (local.contains(Keys.AGENT_DISABLED_TOOLS_JSON)) return
        val disabledLegacyGroups = LEGACY_TOOL_GROUP_KEYS.filter { key ->
            local.contains(key) && !local.getBoolean(key, true)
        }
        if (disabledLegacyGroups.isEmpty()) return
        val migratedDisabled = linkedSetOf<String>()
        if (Keys.AGENT_BROWSER_TOOLS in disabledLegacyGroups) {
            migratedDisabled += listOf("web_search", "fetch_url", "browser_use")
        }
        if (Keys.AGENT_TERMINAL_TOOLS in disabledLegacyGroups) {
            migratedDisabled += AgentTerminalToolCatalog.names
            migratedDisabled += AgentFileToolCatalog.names
            migratedDisabled += "read_image"
            migratedDisabled += "show_image"
        }
        if (Keys.AGENT_DEVICE_DIRECT_TOOLS in disabledLegacyGroups) {
            migratedDisabled += AgentPhoneToolCatalog.direct
            migratedDisabled += listOf(
                "set_alarm", "set_timer", "device_status", "inspect_app",
                "network_info", "top_memory_apps", "top_storage_apps",
                "media_control", "set_volume",
            )
        }
        if (Keys.AGENT_DEVICE_SENSITIVE_READ_TOOLS in disabledLegacyGroups) {
            migratedDisabled += PersonalSearchTools.names
            migratedDisabled += AgentPhoneToolCatalog.reads
            migratedDisabled += listOf(
                "read_personal_item", "summarize_bills", "get_setting", "wifi_credentials",
                "recent_notifications", "search_notification_history", "recent_app_activity",
                "app_usage_summary", "get_current_location", "get_device_environment",
                "list_alarms", "list_active_timers", "search_clipboard_history",
                "get_health_summary", "read_sms_code", "get_logcat", "search_media",
                "search_audio", "search_recordings", "search_files", "search_calendar_events",
                "search_contacts", "search_call_history", "search_messages", "search_downloads",
                "search_notes", "search_coloros_recordings", "search_recording_summaries",
                "search_system_memories", "search_saved_places", "search_personal_orders",
                "search_qq_chat_images", "search_wechat_chat_images",
            )
        }
        if (Keys.AGENT_DEVICE_SENSITIVE_ACTION_TOOLS in disabledLegacyGroups) {
            migratedDisabled += AgentPhoneToolCatalog.writes
            migratedDisabled += listOf("set_setting", "set_device_state", "app_state_control")
        }
        val editor = local.edit()
            .putString(Keys.AGENT_DISABLED_TOOLS_JSON, JSONArray(migratedDisabled.sorted()).toString())
        disabledLegacyGroups.forEach { key -> editor.putBoolean(key, true) }
        editor.commit()
    }

    /** 旧版「默认启用思考」开关关闭时一次性迁为默认思考强度 Off，避免升级后静默重新开启。 */
    private fun migrateLegacyThinkingSwitchIfNeeded(local: SharedPreferences) {
        if (!local.contains(LEGACY_AGENT_THINKING_ENABLED)) return
        val editor = local.edit().remove(LEGACY_AGENT_THINKING_ENABLED)
        if (!local.getBoolean(LEGACY_AGENT_THINKING_ENABLED, true)) {
            editor.putString(Keys.AGENT_DEFAULT_REASONING_EFFORT, ReasoningEffort.OFF.wireValue)
        }
        editor.commit()
    }

    private const val LEGACY_AGENT_THINKING_ENABLED = "agent_thinking_enabled"
    private const val LIVE_ASSISTANT_OVERRIDE_GRACE_MS = 2_000L

    private val LEGACY_TOOL_GROUP_KEYS = listOf(
        Keys.AGENT_TERMINAL_TOOLS,
        Keys.AGENT_BROWSER_TOOLS,
        Keys.AGENT_DEVICE_DIRECT_TOOLS,
        Keys.AGENT_DEVICE_SENSITIVE_READ_TOOLS,
        Keys.AGENT_DEVICE_SENSITIVE_ACTION_TOOLS,
    )

    val DEFAULT_MIND_EXCLUDED_PACKAGES: Set<String> =
        io.github.mangi.eta.data.mind.MindSettings.DEFAULT_EXCLUDED_PACKAGES
}
