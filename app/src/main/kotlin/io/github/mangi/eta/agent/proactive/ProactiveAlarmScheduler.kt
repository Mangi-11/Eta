package io.github.mangi.eta.agent.proactive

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

/** 一个系统闹钟负责最近的简报或目标检查。 */
internal object ProactiveAlarmScheduler {
    const val ACTION_FIRE = "io.github.mangi.eta.action.PROACTIVE_ALARM"
    private const val REQUEST_CODE = 3201
    private val lock = Mutex()

    suspend fun observe(context: Context) {
        ProactiveRunner.recover(context)
        combine(RuntimeConfigRepository.proactiveSettingsFlow().distinctUntilChanged(), ProactiveGoalRepository.observe(context)) { _, _ -> Unit }
            .collect { reconcile(context) }
    }

    suspend fun reconcile(context: Context, clockChanged: Boolean = false) = lock.withLock {
        val settings = RuntimeConfigRepository.proactiveSettings()
        val now = System.currentTimeMillis()
        val prefs = context.getSharedPreferences("eta_proactive_alarm", Context.MODE_PRIVATE)
        val feedKey = feedKey(settings)
        val stored = prefs.getLong("feed_at", 0L)
        val pendingFeed = stored.takeIf {
            !clockChanged && it > 0 && prefs.getString("feed_key", null) == feedKey &&
                it >= now - 86_400_000L && ProactiveRunRepository.get("feed-alarm-$it", context) == null
        }
        val feed = if (settings.enabled && settings.feedEnabled)
            pendingFeed ?: ProactiveScheduleCalculator.nextFeed(now, settings) else null
        prefs.edit().putString("feed_key", feedKey).putLong("feed_at", feed ?: 0L).apply()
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
        val pendingAt = (goals + listOfNotNull(runnableFeed)).minOrNull()
        val wakeAt = ProactiveScheduleCalculator.nextAlarmTime(now, pendingAt, ProactiveRunner.hasCapacity(), settings)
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
            val prefs = context.getSharedPreferences("eta_proactive_alarm", Context.MODE_PRIVATE)
            val due = prefs.getLong("feed_at", 0L)
            if (settings.feedEnabled && due in 1..now && prefs.getString("feed_key", null) == feedKey(settings) &&
                ProactiveRunRepository.get("feed-alarm-$due", context) == null
            ) ProactiveRunner.scheduledFeed(context, due)
            for (goal in ProactiveGoalRepository.active(context)) {
                if (!ProactiveRunner.hasCapacity()) break
                if ((goal.nextCheckAt ?: Long.MAX_VALUE) <= now) ProactiveRunner.scheduledGoal(context, goal)
            }
        }
        reconcile(context)
    }

    private fun feedKey(settings: ProactiveSettings) = with(settings) {
        listOf(enabled, feedEnabled, feedHour, feedMinute, quietHoursEnabled, quietStartHour,
            quietStartMinute, quietEndHour, quietEndMinute, java.time.ZoneId.systemDefault().id).joinToString("/")
    }
}
