package dev.chungjungsoo.gptmobile.data.workspace

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistScheduleTest {
    private val zone = ZoneId.of("America/Toronto")
    private fun at(date: String, local: ZoneId = zone) = LocalDateTime.parse(date).atZone(local).toInstant().toEpochMilli()

    @Test fun everyIntelligenceLevelHasAnExplicitBoundedRefresh() {
        val limits = IntelligenceEffort.entries.map { AssistRefreshLimit.forEffort(it) }
        assertEquals(listOf(1, 2, 3, 4, 4, 4), limits.map { it.topics })
        assertEquals(listOf(4, 5, 7, 8, 10, 10), limits.map { it.results })
        assertEquals(listOf(48, 64, 80, 96, 112, 128), limits.map { it.outputTokens })
    }

    @Test fun oncePerWeekAtLocalTimeAcrossSpringAndAutumn() {
        for (time in listOf("2027-03-07" to "2027-03-14", "2027-10-31" to "2027-11-07")) {
            val first = at(time.first + "T08:45")
            val schedule = AssistSchedule.routine(DayOfWeek.SUNDAY.value, 525, first - 1, zone)
            assertEquals(first, schedule.due)
            val delivered = AssistSchedule.advance(schedule, first, zone)
            assertTrue(delivered.unread)
            assertEquals(at(time.second + "T08:45"), delivered.due)
            assertEquals(delivered, AssistSchedule.advance(delivered, first, zone))
            assertFalse(delivered.eligible(first, true))
        }
    }

    @Test fun travelReanchorsTheClockAndSnoozingKeepsRelativeTime() {
        val local = ZoneId.of("Europe/Lisbon")
        val now = at("2027-03-12T11:00")
        val task = AssistSchedule.routine(1, 480, now, zone)
        val moved = AssistSchedule.rebase(task, now, local)
        assertEquals(at("2027-03-15T08:00", local), moved.due)
        val snoozed = task.copy(snoozed = true, due = now + 3_600_000)
        assertEquals(snoozed, AssistSchedule.rebase(snoozed, now, local))
        val delivered = AssistSchedule.advance(snoozed, snoozed.due, local)
        assertFalse(delivered.snoozed)
        assertEquals(moved.due, delivered.due)
    }

    @Test fun delayedWorkersDoNotFloodHomeWithMissedWeeks() {
        val task = AssistSchedule.routine(1, 480, at("2027-01-01T12:00"), zone)
        val now = at("2027-03-16T13:00")
        assertEquals(at("2027-03-22T08:00"), AssistSchedule.advance(task, now, zone).due)
        val paused = task.copy(paused = true)
        assertEquals(paused, AssistSchedule.advance(paused, now, zone))
    }
}
