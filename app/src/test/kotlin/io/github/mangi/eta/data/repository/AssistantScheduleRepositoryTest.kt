package io.github.mangi.eta.data.repository

import android.app.Application
import android.content.ComponentName
import android.provider.Settings
import io.github.mangi.eta.data.model.ProactiveRunStatus
import io.github.mangi.eta.data.model.ProactiveSettings
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class AssistantScheduleRepositoryTest {
    @Test
    fun scheduleSnapshotSeparatesListenerGrantFromActualConnection() {
        val app = RuntimeEnvironment.getApplication()
        val prefs = AssistantScheduleRepository.preferences(app)
        val listenerSetting = "enabled_notification_listeners"
        val listener = ComponentName(app.packageName, app.packageName + ".agent.device.AgentNotificationHistoryService")
        try {
            Settings.Secure.putString(app.contentResolver, listenerSetting, listener.flattenToString())
            prefs.edit().putLong("heartbeat_wake_at", 100L).putLong("feed_wake_at", 200L).putLong("goal_at", 300L)
                .putLong("heartbeat_last_at", 50L).putString("heartbeat_last_status", ProactiveRunStatus.QUIET.wireValue)
                .apply()
            AssistantScheduleRepository.notificationListenerConnected = false
            val disconnected = AssistantScheduleRepository.snapshot(app)
            assertTrue(disconnected.notificationListenerGranted)
            assertFalse(disconnected.notificationListenerConnected)
            assertEquals(100L, disconnected.nextHeartbeatAt)
            assertEquals(200L, disconnected.nextFeedAt)
            assertEquals(300L, disconnected.nextGoalCheckAt)
            assertEquals(50L, disconnected.lastHeartbeatAt)
            assertEquals(ProactiveRunStatus.QUIET, disconnected.lastHeartbeatStatus)

            AssistantScheduleRepository.notificationListenerConnected = true
            assertTrue(AssistantScheduleRepository.snapshot(app).notificationListenerConnected)
            Settings.Secure.putString(app.contentResolver, listenerSetting, "")
            val revoked = AssistantScheduleRepository.snapshot(app)
            assertFalse(revoked.notificationListenerGranted)
            assertFalse(revoked.notificationListenerConnected)
        } finally {
            Settings.Secure.putString(app.contentResolver, listenerSetting, "")
            AssistantScheduleRepository.notificationListenerConnected = false
            prefs.edit().clear().apply()
        }
    }

    @Test
    fun oldSettingsEnableInspectionAndExplicitlyDisabledSettingRoundTrips() {
        val old = Json.decodeFromString(ProactiveSettings.serializer(), """{"heartbeatEnabled":false}""")
        assertTrue(old.backgroundLocalInspection)
        assertFalse(old.heartbeatEnabled)
        val settings = old.copy(backgroundLocalInspection = false)
        val encoded = Json.encodeToString(ProactiveSettings.serializer(), settings)
        assertEquals(settings, Json.decodeFromString(ProactiveSettings.serializer(), encoded))
    }
}
