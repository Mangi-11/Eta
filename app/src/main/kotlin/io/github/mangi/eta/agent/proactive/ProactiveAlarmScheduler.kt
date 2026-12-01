package io.github.mangi.eta.agent.proactive

import io.github.mangi.eta.agent.runtime.AgentRuntimeService
import io.github.mangi.eta.data.model.PersonalAssistantSession
import io.github.mangi.eta.data.repository.AssistantScheduleRepository
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import io.github.mangi.eta.data.model.ProactiveSettings
import io.github.mangi.eta.data.model.ProactiveTurnOrigin
import io.github.mangi.eta.data.repository.ProactiveGoalRepository
import io.github.mangi.eta.data.repository.ProactiveRunRepository
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 心跳、简报和目标检查共用最近一次系统唤醒。 */
internal object ProactiveAlarmScheduler {
    const val ACTION_FIRE = "io.github.mangi.eta.action.PROACTIVE_ALARM"
    private const val REQUEST_CODE = 3201
    private val lock = Mutex()

    fun nextWakeSnapshot(context: Context) = AssistantScheduleRepository.snapshot(context)

    private fun heartbeatBusy(settings: ProactiveSettings) = !ProactiveRunner.hasCapacity() ||
        settings.heartbeatSkipWhenBusy && (ProactiveRunner.hasActiveChecks() ||
            AgentRuntimeService.hasActiveConversationRun(PersonalAssistantSession.CONVERSATION_ID))

    suspend fun observe(context: Context) {
        ProactiveRunner.recover(context)
        combine(RuntimeConfigRepository.proactiveSettingsFlow().distinctUntilChanged(), ProactiveGoalRepository.observe(context)) { _, _ -> Unit }
            .collect { reconcile(context) }
    }

    suspend fun reconcile(context: Context, clockChanged: Boolean = false) = lock.withLock {
        val settings = RuntimeConfigRepository.proactiveSettings()
        val now = System.currentTimeMillis()
        val prefs = AssistantScheduleRepository.preferences(context)
        val feedKey = feedKey(settings)
        val stored = prefs.getLong("feed_at", 0L)
        val pendingFeed = stored.takeIf {
            !clockChanged && it > 0 && prefs.getString("feed_key", null) == feedKey &&
                it >= now - 86_400_000L && ProactiveRunRepository.get("feed-alarm-$it", context) == null
        }
        val feed = if (settings.enabled && settings.feedEnabled)
            pendingFeed ?: ProactiveScheduleCalculator.nextFeed(now, settings) else null
        val heartbeatKey = heartbeatKey(settings)
        val previousHeartbeat = prefs.getLong("heartbeat_last_at", 0L)
        val latestHeartbeat = ProactiveRunRepository.latestFinished(ProactiveTurnOrigin.HEARTBEAT, now, context)
        val lastHeartbeat = latestHeartbeat?.finishedAt ?: previousHeartbeat.takeIf { it in 1..now }
        val savedDue = prefs.getLong("heartbeat_at", 0L)
        val heartbeat = if (settings.periodicHeartbeatEnabled) {
            savedDue.takeIf {
                !clockChanged && it > 0 && prefs.getString("heartbeat_key", null) == heartbeatKey &&
                    previousHeartbeat == (lastHeartbeat ?: 0L) &&
                    ProactiveRunRepository.get("heartbeat-alarm-$it", context) == null
            } ?: ProactiveScheduleCalculator.nextHeartbeat(now, lastHeartbeat, settings)?.let {
                // 时钟回拨后，已消费的时间戳不能阻止新的心跳。
                if (ProactiveRunRepository.get("heartbeat-alarm-$it", context) != null)
                    ProactiveScheduleCalculator.nextHeartbeat(now, null, settings)
                else it
            }
        } else null
        val goals = if (settings.enabled) ProactiveGoalRepository.active(context).mapNotNull { goal ->
            if (ProactiveRunner.isActive(ProactiveTurnOrigin.GOAL_CHECK, goal.id)) return@mapNotNull null
            val next = if (goal.nextCheckAt == null || clockChanged && goal.checkEveryHours == 0)
                ProactiveScheduleCalculator.nextGoalCheck(now, goal, settings)
            else ProactiveScheduleCalculator.deferQuiet(goal.nextCheckAt, settings)
            if (next != goal.nextCheckAt) ProactiveGoalRepository.update(goal.id, context) {
                if (it == goal) it.copy(nextCheckAt = next) else it
            }
            next
        } else emptyList()
        val runnableFeed = feed?.takeUnless { ProactiveRunner.isActive(ProactiveTurnOrigin.FEED, "feed") }
        val heartbeatWake = heartbeat?.takeUnless { ProactiveRunner.isActive(ProactiveTurnOrigin.HEARTBEAT, "heartbeat") }
            ?.let { due ->
                val busy = heartbeatBusy(settings)
                if (busy && settings.heartbeatSkipWhenBusy) {
                    // 交互结束或后台槽位释放时会重新排程；等待期间减少精确闹钟唤醒。
                    val delay = minOf(5, settings.effectiveHeartbeatIntervalMinutes) * 60_000L
                    ProactiveScheduleCalculator.deferQuiet(maxOf(due, now + delay), settings)
                } else {
                    ProactiveScheduleCalculator.nextAlarmTime(now, due, !busy, settings)
                }
            }
        val hasCapacity = ProactiveRunner.hasCapacity()
        val pendingAt = (goals + listOfNotNull(runnableFeed)).minOrNull()
        val otherWake = ProactiveScheduleCalculator.nextAlarmTime(now, pendingAt, hasCapacity, settings)
        val wakeAt = listOfNotNull(otherWake, heartbeatWake).minOrNull()
        prefs.edit().putString("feed_key", feedKey).putLong("feed_at", feed ?: 0L)
            .putLong("feed_wake_at", ProactiveScheduleCalculator.nextAlarmTime(now, runnableFeed, hasCapacity, settings) ?: 0L)
            .putLong("goal_at", ProactiveScheduleCalculator.nextAlarmTime(now, goals.minOrNull(), hasCapacity, settings) ?: 0L)
            .putString("heartbeat_key", heartbeatKey)
            .putLong("heartbeat_at", heartbeat ?: 0L).putLong("heartbeat_wake_at", heartbeatWake ?: 0L)
            .putLong("heartbeat_last_at", lastHeartbeat ?: 0L)
            .putString("heartbeat_last_status", latestHeartbeat?.status
                ?: prefs.getString("heartbeat_last_status", null).takeIf { lastHeartbeat != null })
            .apply()
        val manager = context.getSystemService(AlarmManager::class.java) ?: return@withLock
        val pending = PendingIntent.getBroadcast(context, REQUEST_CODE,
            Intent(context, ProactiveAlarmReceiver::class.java).setAction(ACTION_FIRE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        if (wakeAt == null) {
            manager.cancel(pending)
            return@withLock
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !manager.canScheduleExactAlarms()) {
            manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, wakeAt, pending)
        } else {
            try { manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, wakeAt, pending) }
            catch (_: SecurityException) { manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, wakeAt, pending) }
        }
    }

    suspend fun fire(context: Context) {
        val settings = RuntimeConfigRepository.proactiveSettings()
        val now = System.currentTimeMillis()
        if (settings.enabled && !ProactiveScheduleCalculator.isQuiet(now, settings)) {
            val prefs = AssistantScheduleRepository.preferences(context)
            val due = prefs.getLong("feed_at", 0L)
            if (settings.feedEnabled && due in 1..now && prefs.getString("feed_key", null) == feedKey(settings) &&
                ProactiveRunRepository.get("feed-alarm-$due", context) == null
            ) ProactiveRunner.scheduledFeed(context, due)
            for (goal in ProactiveGoalRepository.active(context)) {
                if (!ProactiveRunner.hasCapacity()) break
                if ((goal.nextCheckAt ?: Long.MAX_VALUE) <= now) ProactiveRunner.scheduledGoal(context, goal)
            }
            val heartbeat = prefs.getLong("heartbeat_at", 0L)
            if (settings.periodicHeartbeatEnabled && heartbeat in 1..now &&
                prefs.getString("heartbeat_key", null) == heartbeatKey(settings) && !heartbeatBusy(settings)
            ) ProactiveRunner.scheduledHeartbeat(context, heartbeat)
        }
        reconcile(context)
    }

    private fun heartbeatKey(settings: ProactiveSettings) = with(settings) {
        listOf(periodicHeartbeatEnabled, effectiveHeartbeatIntervalMinutes, quietHoursEnabled, quietStartHour,
            quietStartMinute, quietEndHour, quietEndMinute, java.time.ZoneId.systemDefault().id).joinToString("/")
    }

    private fun feedKey(settings: ProactiveSettings) = with(settings) {
        listOf(enabled, feedEnabled, feedHour, feedMinute, quietHoursEnabled, quietStartHour,
            quietStartMinute, quietEndHour, quietEndMinute, java.time.ZoneId.systemDefault().id).joinToString("/")
    }
}
