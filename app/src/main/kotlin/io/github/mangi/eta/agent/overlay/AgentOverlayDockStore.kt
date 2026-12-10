package io.github.mangi.eta.agent.overlay

import android.content.Context
import android.content.SharedPreferences
import io.github.mangi.eta.config.Prefs

/**
 * 持久化用户手动拖拽后的浮窗停靠位置偏好。
 *
 * - 仅保存在本地私有配置中，不进入跨进程 RemotePreferences 协议；
 * - 若用户以 [OverlayAnchor.EdgePeek] 结束会话，下次新任务启动时恢复为同侧同高度的 [OverlayAnchor.SideMini]，
 *   既保留用户的侧边顺手位置，又避免新任务刚启动时完全半隐导致用户误以为浮窗未出现。
 */
internal class AgentOverlayDockStore(
    private val preferencesProvider: () -> SharedPreferences?,
) {
    constructor(context: Context) : this(
        preferencesProvider = {
            Prefs.initLocal(context)
            Prefs.localAgentPreferences()
        },
    )

    data class Snapshot(
        val anchor: OverlayAnchor,
        val userCustomized: Boolean,
    )

    fun load(): Snapshot {
        val prefs = preferencesProvider() ?: return Snapshot(OverlayAnchor.TopCenter, userCustomized = false)
        val customized = prefs.getBoolean(KEY_CUSTOMIZED, false)
        if (!customized) {
            return Snapshot(OverlayAnchor.TopCenter, userCustomized = false)
        }
        val mode = prefs.getString(KEY_MODE, MODE_TOP_CENTER)
        if (mode != MODE_SIDE_MINI) {
            return Snapshot(OverlayAnchor.TopCenter, userCustomized = true)
        }
        val edgeRaw = prefs.getString(KEY_EDGE, OverlayDockEdge.RIGHT.name)
        val edge = OverlayDockEdge.entries.firstOrNull { it.name == edgeRaw } ?: OverlayDockEdge.RIGHT
        val fraction = prefs.getFloat(
            KEY_VERTICAL_FRACTION,
            AgentOverlayDockGeometry.DEFAULT_SIDE_VERTICAL_FRACTION,
        ).takeIf { it.isFinite() }?.coerceIn(0f, 1f)
            ?: AgentOverlayDockGeometry.DEFAULT_SIDE_VERTICAL_FRACTION
        return Snapshot(
            anchor = OverlayAnchor.SideMini(edge = edge, verticalFraction = fraction),
            userCustomized = true,
        )
    }

    fun saveUserAnchor(anchor: OverlayAnchor) {
        val prefs = preferencesProvider() ?: return
        val editor = prefs.edit().putBoolean(KEY_CUSTOMIZED, true)
        when (anchor) {
            OverlayAnchor.TopCenter -> {
                editor.putString(KEY_MODE, MODE_TOP_CENTER)
            }
            is OverlayAnchor.SideMini -> {
                editor
                    .putString(KEY_MODE, MODE_SIDE_MINI)
                    .putString(KEY_EDGE, anchor.edge.name)
                    .putFloat(KEY_VERTICAL_FRACTION, anchor.verticalFraction.coerceIn(0f, 1f))
            }
            is OverlayAnchor.EdgePeek -> {
                editor
                    .putString(KEY_MODE, MODE_SIDE_MINI)
                    .putString(KEY_EDGE, anchor.edge.name)
                    .putFloat(KEY_VERTICAL_FRACTION, anchor.verticalFraction.coerceIn(0f, 1f))
            }
        }
        editor.apply()
    }

    companion object {
        private const val KEY_CUSTOMIZED = "agent_overlay_dock_customized"
        private const val KEY_MODE = "agent_overlay_dock_mode"
        private const val KEY_EDGE = "agent_overlay_dock_edge"
        private const val KEY_VERTICAL_FRACTION = "agent_overlay_dock_vertical_fraction"

        private const val MODE_TOP_CENTER = "top_center"
        private const val MODE_SIDE_MINI = "side_mini"
    }
}
