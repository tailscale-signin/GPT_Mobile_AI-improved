package dev.chungjungsoo.gptmobile.data.workspace

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceRefreshAvailabilityTest {
    @Test
    fun onlyOfferChecksForAnActiveSource() {
        val topic = AssistFollow("id", "Space", 1, team = false)
        val p = AssistPreferences(voiceHighlights = true)
        val empty = AssistFeedState(preferences = p)
        assertNotNull(empty.voiceRefreshBlocker(10))
        assertNotNull(empty.copy(follows = listOf(topic.copy(paused = true))).voiceRefreshBlocker(10))
        val feed = empty.copy(follows = listOf(topic.copy(snoozedUntil = 20)))
        assertNotNull(feed.voiceRefreshBlocker(10))
        assertNull(feed.voiceRefreshBlocker(20))
        assertNotNull(feed.copy(preferences = p.copy(publicChecks = false)).voiceRefreshBlocker(20))
        assertNull(empty.copy(preferences = p.copy(nearby = true, area = "Toronto")).voiceRefreshBlocker(10))
    }
}
