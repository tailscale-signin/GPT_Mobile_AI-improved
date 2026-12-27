package dev.chungjungsoo.gptmobile.data.workspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistPublicChecksTest {
    private val now = 1_800_000_000_000L
    private val topic = AssistFollow("topic", "blender", now, team = false)
    private val preferences = AssistPreferences()

    @Test fun previewsMatchTheActualSearchAndDuration() {
        val scheduled = AssistPublicChecks.taskPreview("  Blender  ", 168, "")
        assertTrue(scheduled.contains(AssistPublicChecks.taskQuery("Blender")))
        assertTrue(scheduled.contains("weekly") && scheduled.contains("Until you stop"))
        val temporary = AssistPublicChecks.preview(topic, preferences, now)
        assertTrue(temporary.contains(AssistStories.query(topic, null, now)))
        assertTrue(temporary.contains(AssistPublicChecks.date(now + 30 * ASSIST_DAY)))
        val team = requireNotNull(AssistSports.byName("Toronto Raptors"))
        val follow = AssistFollow(team.id, "Private chat", now)
        val preview = AssistPublicChecks.preview(follow, preferences, now)
        assertTrue(preview.contains(AssistStories.query(follow, team, now)))
        assertFalse(preview.contains("Private chat"))
        assertFalse(AssistPublicChecks.preview(follow, preferences.copy(news = false), now).contains("Web Search"))
    }

    @Test fun outagesCanRetrySoonerButSnoozeAndPauseStillWin() {
        val checked = topic.copy(lastCheck = now)
        assertEquals(now + 7 * ASSIST_DAY, AssistPublicChecks.next(checked))
        val failed = checked.copy(retryAt = now + ASSIST_DAY)
        assertEquals(now + ASSIST_DAY, AssistPublicChecks.next(failed))
        val snoozed = failed.copy(snoozedUntil = now + 2 * ASSIST_DAY)
        assertEquals(snoozed.snoozedUntil, AssistPublicChecks.next(snoozed))
        assertFalse(snoozed.eligible(preferences, now + ASSIST_DAY))
        assertTrue(snoozed.eligible(preferences, snoozed.snoozedUntil))
        assertFalse(snoozed.copy(paused = true).eligible(preferences, snoozed.snoozedUntil))
    }
}
