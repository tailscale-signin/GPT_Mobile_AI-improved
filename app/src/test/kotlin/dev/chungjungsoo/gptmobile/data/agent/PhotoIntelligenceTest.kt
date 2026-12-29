package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.PhotoIntelligence.Recipient
import dev.chungjungsoo.gptmobile.data.agent.PhotoIntelligence.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoIntelligenceTest {
    private val remote = Recipient("a", "Xiaomi", Route.PROFILE, true)
    private val gateway = Recipient("g", "Home", Route.GATEWAY, null)
    private val phone = Recipient("l", "Local", Route.PHONE, true)

    @Test
    fun eachModeOnlyOffersItsOwnRecipientAndHonorsLocalOnlyExtraction() {
        for (recipient in listOf(remote, gateway, phone)) {
            val plan = PhotoIntelligence.plan(listOf(recipient), false)
            assertTrue(plan.canSend)
            assertEquals(recipient.route, plan.route)
            assertEquals(recipient.name, plan.detail)
            assertFalse(PhotoIntelligence.plan(listOf(recipient), true).canSend)
        }
    }

    @Test
    fun onlyUnambiguousSupportedRecipientsCanGetPhotos() {
        val second = remote.copy(id = "b", name = "Second")
        val group = PhotoIntelligence.plan(listOf(remote, second), false)
        assertEquals(2, group.count)
        assertEquals("Xiaomi, Second", group.detail)
        assertTrue(group.canSend)
        for (blocked in listOf(
            emptyList(),
            listOf(remote, gateway),
            listOf(remote, phone),
            listOf(remote, remote),
            listOf(remote, second.copy(supportsPhotos = false)),
            listOf(gateway, gateway.copy(id = "g2"))
        )) {
            assertFalse(PhotoIntelligence.plan(blocked, false).canSend)
        }
    }

    @Test
    fun evidenceGuidanceOnlyAppliesToVisualQuestionsAndMatchesRequestedEffort() {
        for (level in IntelligenceEffort.entries) {
            assertEquals("", PhotoIntelligence.guidance(0, level, "meaning"))
            assertTrue(PhotoIntelligence.guidance(1, level, "Read the sign").contains("Transcribe"))
            assertTrue(PhotoIntelligence.guidance(2, level, "What is the meaning of this photo?").contains("possible interpretation"))
            assertTrue(PhotoIntelligence.guidance(2, level, "").contains("attached order"))
        }
        assertTrue(PhotoIntelligence.guidance(1, IntelligenceEffort.INSTANT, "").contains("brief"))
        assertTrue(PhotoIntelligence.guidance(1, IntelligenceEffort.ULTRA, "").contains("uncertain"))
    }
}
