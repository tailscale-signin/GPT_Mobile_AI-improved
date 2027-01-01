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
        val limits = IntelligenceEffort.entries.take(6).map { AssistRefreshLimit.forEffort(it) }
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

    @Test fun resumingAPausedRoutineKeepsTheLinkAndSkipsOldUnreadAndSnoozedOccurrences() {
        val now = at("2027-03-12T11:00")
        val paused = AssistSchedule.routine(1, 480, now, zone).copy(
            profile = "work",
            profileRevision = "approved",
            routineMemoryId = "memory",
            paused = true,
            unread = true,
            snoozed = true,
            due = now - 1L,
            status = "Review the linked memory"
        )
        assertEquals(paused, AssistSchedule.advance(paused, now, zone))
        val revised = AssistSchedule.reschedule(paused, 2, 540, now, zone)
        assertEquals(at("2027-03-16T09:00"), revised.due)
        assertEquals(paused.profile, revised.profile)
        assertEquals(paused.profileRevision, revised.profileRevision)
        assertEquals(paused.routineMemoryId, revised.routineMemoryId)
        assertFalse(revised.paused || revised.unread || revised.snoozed)
        assertEquals(revised, AssistSchedule.advance(revised, now, zone))
        val late = revised.due + 3_600_000L
        val delivered = AssistSchedule.advance(revised, late, zone)
        assertTrue(delivered.unread)
        assertEquals(delivered, AssistSchedule.advance(delivered, late, zone))
    }

    @Test fun checkingAnOverdueSearchConsumesOneSlotAndCheckingEarlyPreservesTheNextOne() {
        val now = at("2027-03-12T11:00")
        for (hours in listOf(6L, 24L, 168L)) {
            val overdue = AssistTask("work", now - 1, hours, search = true)
            val next = AssistSchedule.afterCheck(overdue, now, manual = true)
            assertEquals(now + hours * 3_600_000L, next)
            val scheduled = overdue.copy(due = next)
            assertFalse(scheduled.eligible(now, manual = false))
            assertEquals(next, AssistSchedule.afterCheck(scheduled, now + 1L, manual = true))
            assertEquals(next, AssistSchedule.afterCheck(overdue, now, manual = false))
        }
    }

    @Test fun closingAnOlderCardCannotAcknowledgeANewerDeliveryInTheSameChat() {
        val shown = AssistTask("profile", 0, search = true, hours = 24, chat = 9, unread = true, deliveredAt = 100)
        val newer = shown.copy(deliveredAt = 200)
        assertEquals(newer, newer.dismissDelivery(shown))
        assertEquals(newer.copy(unread = false), newer.dismissDelivery(newer))
        val rescheduled = newer.copy(due = 1_000)
        assertEquals(rescheduled.copy(unread = false), rescheduled.dismissDelivery(newer))
    }

    @Test fun delayedWorkersDoNotFloodHomeWithMissedWeeks() {
        val task = AssistSchedule.routine(1, 480, at("2027-01-01T12:00"), zone)
        val now = at("2027-03-16T13:00")
        assertEquals(at("2027-03-22T08:00"), AssistSchedule.advance(task, now, zone).due)
        val paused = task.copy(paused = true)
        assertEquals(paused, AssistSchedule.advance(paused, now, zone))
    }
}
