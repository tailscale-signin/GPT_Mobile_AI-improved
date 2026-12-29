package dev.chungjungsoo.gptmobile.data.workspace

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistMemoryGrantTest {
    @Test fun grantSurvivesPresentationEditsButNotReconnectionOrDestinationChanges() {
        val approved = AssistPreferences(profile = "reader", profileModel = "one", profileRevision = "endpoint", cloudMemory = true)
        val admitted = AssistMemoryGrant(approved, 7, 12)
        assertTrue(admitted.matches(AssistMemoryGrant(approved.copy(compact = true), 7, 12)))
        assertFalse(admitted.matches(null))
        assertFalse(admitted.matches(AssistMemoryGrant(approved, 8, 12)))
        assertFalse(admitted.matches(AssistMemoryGrant(approved, 7, 13)))
        for (changed in listOf(
            approved.copy(profile = "other"),
            approved.copy(profileModel = "two"),
            approved.copy(profileRevision = "different"),
            approved.copy(cloudMemory = false),
            approved.copy(gatewayMemory = true)
        )) {
            assertFalse(AssistMemoryGrant.sameSharing(approved, changed))
            assertFalse(admitted.matches(AssistMemoryGrant(changed, 7, 12)))
        }
    }

    @Test fun draftVoiceAndSubmittedRequestsUseTheSameSixLevelsAndUltraAvailability() {
        assertEquals(IntelligenceEffort.BALANCED, AssistMemoryGrant.effort(null, null, false))
        for (effort in IntelligenceEffort.entries) {
            assertEquals(effort, AssistMemoryGrant.effort(null, effort, true))
            for (requested in IntelligenceEffort.entries) {
                assertEquals(effort, AssistMemoryGrant.effort(effort, requested, true))
                val available = if (effort == IntelligenceEffort.ULTRA) IntelligenceEffort.PRO else effort
                assertEquals(available, AssistMemoryGrant.effort(effort, requested, false))
                assertEquals(available, AssistMemoryGrant.effort(null, effort, false))
            }
        }
    }
}
