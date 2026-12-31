package dev.chungjungsoo.gptmobile.data.workspace

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/** Recurrences are wall-clock commitments, not fixed intervals of 168 hours. */
internal object AssistSchedule {
    fun next(weekday: Int, minuteOfDay: Int, after: Long, zone: ZoneId = ZoneId.systemDefault()): Long {
        require(weekday in 1..7 && minuteOfDay in 0..1439)
        val time = LocalTime.of(minuteOfDay / 60, minuteOfDay % 60)
        val now = Instant.ofEpochMilli(after).atZone(zone)
        val date = now.toLocalDate().with(TemporalAdjusters.nextOrSame(DayOfWeek.of(weekday)))
        val candidate = date.atTime(time).atZone(zone)
        return (if (candidate.isAfter(now)) candidate else date.plusWeeks(1).atTime(time).atZone(zone)).toInstant().toEpochMilli()
    }

    fun routine(weekday: Int, minuteOfDay: Int, now: Long, zone: ZoneId = ZoneId.systemDefault()): AssistTask =
        AssistTask(
            profile = "home",
            due = next(weekday, minuteOfDay, now, zone),
            routineDay = weekday,
            routineMinute = minuteOfDay,
            routineZone = zone.id,
            status = "Scheduled · Home only"
        )

    fun reschedule(task: AssistTask, weekday: Int, minuteOfDay: Int, now: Long, zone: ZoneId = ZoneId.systemDefault()): AssistTask {
        require(task.routineDay > 0)
        // The routine editor labels this action Resume for a paused routine. Start at the
        // next local occurrence, without replaying the old unread or snoozed event.
        return routine(weekday, minuteOfDay, now, zone).copy(
            profile = task.profile,
            profileRevision = task.profileRevision,
            routineMemoryId = task.routineMemoryId
        )
    }

    /** Checking ahead keeps the scheduled slot. An overdue manual check consumes that slot once. */
    fun afterCheck(task: AssistTask, now: Long, manual: Boolean): Long =
        if (manual && task.hours > 0 && task.due > now) task.due else now + java.util.concurrent.TimeUnit.HOURS.toMillis(task.hours)

    /** Re-anchor a future event after travel. Snoozes remain relative and an overdue event is delivered once. */
    fun rebase(task: AssistTask, now: Long, zone: ZoneId = ZoneId.systemDefault()): AssistTask {
        if (task.routineDay == 0 || task.routineZone == zone.id || task.due <= now || task.snoozed) return task
        return task.copy(due = next(task.routineDay, task.routineMinute, now, zone), routineZone = zone.id)
    }

    fun advance(task: AssistTask, now: Long, zone: ZoneId = ZoneId.systemDefault()): AssistTask {
        if (!task.eligible(now, false)) return task
        return task.copy(
            due = next(task.routineDay, task.routineMinute, now, zone),
            routineZone = zone.id,
            chat = null,
            unread = true,
            snoozed = false,
            deliveredAt = now,
            status = "Ready on Home"
        )
    }
}

/** Foreground research limits never apply to an unattended refresh. */
internal data class AssistRefreshLimit(val topics: Int, val results: Int, val outputTokens: Int) {
    companion object {
        fun forEffort(effort: IntelligenceEffort): AssistRefreshLimit = when (effort) {
            IntelligenceEffort.INSTANT -> AssistRefreshLimit(1, 4, 48)
            IntelligenceEffort.FAST -> AssistRefreshLimit(2, 5, 64)
            IntelligenceEffort.MEDIUM, IntelligenceEffort.BALANCED -> AssistRefreshLimit(3, 7, 80)
            IntelligenceEffort.DEEP -> AssistRefreshLimit(4, 8, 96)
            IntelligenceEffort.PRO -> AssistRefreshLimit(4, 10, 112)
            IntelligenceEffort.ULTRA -> AssistRefreshLimit(4, 10, 128)
        }
    }
}
