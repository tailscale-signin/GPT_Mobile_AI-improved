package dev.chungjungsoo.gptmobile.data.workspace

import java.time.Instant
import java.time.ZoneId
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistBriefTest {
    private val now = 1_800_000_000_000L
    private val topic = AssistFollow("a", "Blender", now, pinned = true, team = false)
    private val feed = AssistFeedState(follows = listOf(topic))

    @Test fun migrationPreservesConsentAndNoStatusCanTriggerSearch() {
        val old = Json.decodeFromString<AssistFollow>("""{"id":"a","name":"Blender","started":$now,"lastCheck":$now,"team":false}""")
        val migrated = feed.copy(follows = listOf(old), status = "Waiting for an allowed network")
        assertEquals(now + 7 * ASSIST_DAY, migrated.nextWake(now))
        assertTrue(migrated.due(now, 4).isEmpty())
        assertEquals(7 * ASSIST_DAY, AssistPublicChecks.interval(old.copy(sourceChat = 1, intervalHours = 6)))
        assertEquals(6 * 3_600_000L, AssistPublicChecks.interval(topic.copy(intervalHours = 6)))
        assertEquals(ASSIST_DAY, AssistPublicChecks.interval(topic.copy(intervalHours = 24)))
    }

    @Test fun explicitCheckPersistsAndKeepsTheNextSlot() {
        val early = topic.success(now)
        val later = now + ASSIST_DAY
        val manual = feed.copy(follows = listOf(topic.copy(id = "b"), early)).requestChecks(later, "a").requestChecks(later, "a")
        val restored = Json.decodeFromString<AssistFeedState>(Json.encodeToString(manual))
        assertEquals(listOf("a"), restored.requested)
        assertEquals(early, restored.due(later, 1).single())
        assertEquals(early.scheduledAt, early.success(later).scheduledAt)
        assertEquals(now + 17 * ASSIST_DAY, early.success(now + 10 * ASSIST_DAY).scheduledAt)
        val receipt = restored.record(AssistCheck("a", later, AssistOutcome.UNCHANGED))
        assertTrue(receipt.requested.isEmpty())
        assertEquals(1, receipt.activity.size)
    }

    @Test fun cooldownBackoffAndSnoozeSurviveManualRequests() {
        val first = topic.missed(now, 0)
        val second = first.missed(first.retryAt, 0)
        val last = second.missed(second.retryAt, 0)
        assertEquals(0L, last.lastCheck)
        assertEquals(second.retryAt + ASSIST_DAY, last.retryAt)
        assertEquals(now + 90_000, topic.missed(now, now + 90_000).retryAt)
        val blocked = topic.missed(now, now + 2 * ASSIST_DAY)
        val requested = feed.copy(follows = listOf(blocked)).requestChecks(now)
        assertTrue(requested.due(now, 4).isEmpty())
        assertEquals(blocked.retryAt, requested.nextWake(now))
        assertEquals(blocked, requested.due(blocked.retryAt, 4).single())
        assertNull(feed.copy(follows = listOf(topic.copy(paused = true))).nextWake(now))
        assertEquals(now + 42, feed.copy(follows = listOf(topic.copy(snoozedUntil = now + 42))).nextWake(now))
        assertNull(feed.copy(preferences = AssistPreferences(publicChecks = false)).requestChecks(now).nextWake(now))
    }

    @Test fun noFalseSuccessAndBoundedHistory() {
        assertEquals(AssistOutcome.FAILED, assistOutcome(true, false, 0, false))
        assertEquals(AssistOutcome.PARTIAL, assistOutcome(true, true, 1, false))
        assertEquals(AssistOutcome.EMPTY, assistOutcome(false, false, 0, false))
        assertEquals(AssistOutcome.FILTERED, assistOutcome(false, false, 1, false))
        assertEquals(AssistOutcome.UNCHANGED, assistOutcome(false, false, 1, true))
        val latest = (1..60).fold(feed) { state, i -> state.record(AssistCheck("a", now + i, AssistOutcome.UPDATED)) }
        assertEquals(32, latest.activity.size)
        assertEquals(now + 60, latest.activity.first().at)
        assertFalse(Json.encodeToString(latest.activity).contains(topic.name))
    }

    @Test fun datedCorrectionHasOneNewIdentityAndDoesNotSendHardware() {
        val day = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate().toString()
        val source = AssistSource("Blender releases new benchmark results", "https://www.blender.org/press/results", "Blender reported a requirement of 14 GB VRAM.", day)
        val first = requireNotNull(AssistStories.select(topic, listOf(source), now))
        val follow = AssistStories.remember(topic, first)
        val corrected = source.copy(summary = "Blender published a corrected figure of 18.5 GB of VRAM.")
        val next = requireNotNull(AssistStories.select(follow, listOf(corrected), now, first)).withPrevious(first)
        assertTrue(next.id != first.id)
        assertEquals(first.detail, next.previousDetail)
        assertTrue(next.memoryComparison(16).orEmpty().contains("2.5 GB above"))
        assertNull(next.memoryComparison(0))
        assertNull(next.copy(detail = "15–18 GB VRAM").memoryComparison(16))
        assertFalse(AssistStories.query(follow, null, now).contains("16 GB"))
        assertNull(AssistStories.select(AssistStories.remember(follow, next), listOf(source, corrected), now, next))
    }

    @Test fun cancelHoldsAllAutomaticSourcesAcrossRestartAndOnlyResumesAnExplicitRequest() {
        val second = topic.copy(id = "b", name = "Android")
        val local = feed.copy(preferences = AssistPreferences(nearby = true, area = "Toronto"), follows = listOf(topic, second))
        val cancelled = local.requestChecks(now).cancelRequests(now)
        val restored = Json.decodeFromString<AssistFeedState>(Json.encodeToString(cancelled))
        val wake = now + 3_600_000L
        assertEquals(wake, restored.nextWake(now + 60_000))
        assertTrue(restored.requested.isEmpty())
        assertTrue(restored.due(wake - 1, 4).isEmpty())
        assertEquals(wake, restored.nextLocal())
        assertEquals(listOf(topic, second), restored.due(wake, 4))
        val manual = restored.requestChecks(now + 10, second.id)
        assertEquals(listOf(second), manual.due(now + 10, 4))
        assertEquals(wake, manual.nextLocal())
        val nearby = restored.requestChecks(now + 10, LOCAL_CHECK)
        assertEquals(0L, nearby.nextLocal())
        assertTrue(nearby.due(now + 10, 4).isEmpty())
        val limited = restored.copy(follows = listOf(topic.copy(retryAt = wake + 10)))
        assertTrue(limited.requestChecks(now, topic.id).due(wake, 4).isEmpty())
    }

    @Test fun activityOpensOnlyItsExactVisibleResult() {
        val item = AssistHighlight("abc", "topic", "Article", "", "", "", now, now + ASSIST_DAY, "", followId = topic.id)
        val entry = AssistCheck(topic.id, now, AssistOutcome.UPDATED, 4, 1, highlightId = item.id)
        assertEquals(item, entry.visibleHighlight(listOf(item)))
        assertNull(entry.visibleHighlight(emptyList()))
        assertNull(entry.visibleHighlight(listOf(item.copy(id = "new"))))
        assertNull(entry.visibleHighlight(listOf(item.copy(followId = "other"))))
        assertNull(entry.copy(highlightId = "").visibleHighlight(listOf(item)))
        assertNull(entry.copy(source = LOCAL_CHECK).visibleHighlight(listOf(item)))
        assertFalse(Json.encodeToString(entry).contains(item.title))
    }
}
