package io.github.mangi.eta.data.repository

import android.os.PowerManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import io.github.mangi.eta.data.model.ProactiveRunStatus
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

/** 实际登记到系统的助理排程，以及设备通知权限。 */
internal data class AssistantScheduleHealth(
    val nextHeartbeatAt: Long?,
    val nextFeedAt: Long?,
    val nextGoalCheckAt: Long?,
    val lastHeartbeatAt: Long?,
    val lastHeartbeatStatus: ProactiveRunStatus?,
    val exactAlarmsAllowed: Boolean,
    val notificationsAllowed: Boolean,
    val notificationListenerGranted: Boolean,
    val notificationListenerConnected: Boolean,
    val ignoringBatteryOptimizations: Boolean,
)

internal object AssistantScheduleRepository {
    private val listenerConnection = MutableStateFlow(false)
    var notificationListenerConnected: Boolean
        get() = listenerConnection.value
        set(connected) { listenerConnection.value = connected }

    fun preferences(context: Context): SharedPreferences =
        context.getSharedPreferences("eta_proactive_alarm", Context.MODE_PRIVATE)

    fun snapshot(context: Context): AssistantScheduleHealth {
        val prefs = preferences(context)
        fun time(key: String) = prefs.getLong(key, 0L).takeIf { it > 0 }
        val alarm = context.getSystemService(AlarmManager::class.java)
        val notifications = context.getSystemService(NotificationManager::class.java)
        val listenerGranted = context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)
        return AssistantScheduleHealth(
            nextHeartbeatAt = time("heartbeat_wake_at"),
            nextFeedAt = time("feed_wake_at"),
            nextGoalCheckAt = time("goal_at"),
            lastHeartbeatAt = time("heartbeat_last_at"),
            lastHeartbeatStatus = ProactiveRunStatus.entries.firstOrNull {
                it.wireValue == prefs.getString("heartbeat_last_status", null)
            },
            exactAlarmsAllowed = alarm != null && (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarm.canScheduleExactAlarms()),
            notificationsAllowed = notifications?.areNotificationsEnabled() == true,
            notificationListenerGranted = listenerGranted,
            notificationListenerConnected = listenerGranted && notificationListenerConnected,
            ignoringBatteryOptimizations = runCatching {
                context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true
            }.getOrDefault(false),
        )
    }

    fun observe(context: Context) = combine(preferenceChanges(context), listenerConnection) { _, _ ->
        snapshot(context)
    }.distinctUntilChanged()

    private fun preferenceChanges(context: Context) = callbackFlow<Unit> {
        val prefs = preferences(context)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> trySend(Unit) }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        trySend(Unit)
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
}
