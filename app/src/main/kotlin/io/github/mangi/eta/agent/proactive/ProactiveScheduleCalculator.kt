package io.github.mangi.eta.agent.proactive

import io.github.mangi.eta.data.model.ProactiveRunStatus
import io.github.mangi.eta.data.model.ProactiveGoalStatus
import io.github.mangi.eta.data.db.ProactiveGoalEntity
import io.github.mangi.eta.data.model.ProactiveSettings
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** 日历任务按本地时间计算，固定间隔按经过的真实时长计算。 */
internal object ProactiveScheduleCalculator {
    /** 运行槽满时保留待执行任务的闹钟，并给到期任务短暂退避。 */
    fun nextAlarmTime(
        now: Long, pendingAt: Long?, hasCapacity: Boolean, settings: ProactiveSettings,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Long? = pendingAt?.let {
        val delay = if (hasCapacity) 1_000L else 60_000L
        deferQuiet(it.coerceAtLeast(now + delay), settings, zone)
    }

    fun nextHeartbeat(
        now: Long, lastHeartbeatAt: Long?, settings: ProactiveSettings, zone: ZoneId = ZoneId.systemDefault(),
    ): Long? {
        if (!settings.periodicHeartbeatEnabled) return null
        val interval = Duration.ofMinutes(settings.effectiveHeartbeatIntervalMinutes.toLong()).toMillis()
        return deferQuiet((lastHeartbeatAt ?: now) + interval, settings, zone)
    }

    fun nextFeed(now: Long, settings: ProactiveSettings, zone: ZoneId = ZoneId.systemDefault()): Long? =
        if (!settings.enabled || !settings.feedEnabled) null else deferQuiet(
            nextDaily(now, time(settings.feedHour, settings.feedMinute), zone), settings, zone,
        )

    fun nextGoalCheck(
        now: Long,
        goal: ProactiveGoalEntity,
        settings: ProactiveSettings,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Long? {
        if (!settings.enabled || !goal.enabled || !ProactiveGoalStatus.schedules(goal.status)) return null
        val candidate = if (goal.checkEveryHours > 0) {
            val interval = Duration.ofHours(goal.checkEveryHours.toLong()).toMillis()
            (goal.lastCheckedAt ?: now).plus(interval).coerceAtLeast(now)
        } else nextDaily(now, time(goal.checkHour, goal.checkMinute), zone)
        return deferQuiet(candidate, settings, zone)
    }

    fun afterGoalRun(
        now: Long, goal: ProactiveGoalEntity, settings: ProactiveSettings, status: ProactiveRunStatus,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Long? {
        if (!settings.enabled || !goal.enabled || !ProactiveGoalStatus.schedules(goal.status)) return null
        return when (status) {
            ProactiveRunStatus.FAILED, ProactiveRunStatus.TIMEOUT ->
                deferQuiet(now + Duration.ofMinutes(15).toMillis(), settings, zone)
            else -> nextGoalCheck(now, goal.copy(lastCheckedAt = now), settings, zone)
        }
    }

    fun isQuiet(at: Long, settings: ProactiveSettings, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        if (!settings.quietHoursEnabled) return false
        val start = time(settings.quietStartHour, settings.quietStartMinute)
        val end = time(settings.quietEndHour, settings.quietEndMinute)
        val local = Instant.ofEpochMilli(at).atZone(zone).toLocalTime()
        return when {
            start == end -> false
            start < end -> local >= start && local < end
            else -> local >= start || local < end
        }
    }

    fun deferQuiet(at: Long, settings: ProactiveSettings, zone: ZoneId = ZoneId.systemDefault()): Long {
        if (!isQuiet(at, settings, zone)) return at
        val local = Instant.ofEpochMilli(at).atZone(zone)
        val start = time(settings.quietStartHour, settings.quietStartMinute)
        val end = time(settings.quietEndHour, settings.quietEndMinute)
        val date = if (start > end && local.toLocalTime() >= start) local.toLocalDate().plusDays(1) else local.toLocalDate()
        val boundary = date.atTime(end).atZone(zone)
        val first = boundary.toInstant().toEpochMilli()
        return if (first >= at) first else boundary.withLaterOffsetAtOverlap().toInstant().toEpochMilli().coerceAtLeast(at)
    }

    private fun nextDaily(now: Long, time: LocalTime, zone: ZoneId): Long {
        val current = Instant.ofEpochMilli(now).atZone(zone)
        fun onDate(date: java.time.LocalDate): ZonedDateTime = date.atTime(time).atZone(zone)
        val today = onDate(current.toLocalDate()).toInstant().toEpochMilli()
        return if (today > now) today else onDate(current.toLocalDate().plusDays(1)).toInstant().toEpochMilli()
    }

    private fun time(hour: Int, minute: Int) = LocalTime.of(hour.coerceIn(0, 23), minute.coerceIn(0, 59))
}
