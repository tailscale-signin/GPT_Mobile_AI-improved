package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.repository.AppAssistedSearch
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SafetyCriticalIntentTest {
    @Test
    fun medicalDecisionsRequestEvidenceAcrossModes() {
        val task = "What are the risks of induction of labor during pregnancy?"
        assertTrue(AppAssistedSearch.requested(task))
        for (effort in IntelligenceEffort.entries) {
            val policy = IntelligenceExecutionPolicy.accept(task, effort, IntelligenceExecutionOwner.ORDINARY, "profile", 32, 1024, 4, 1000)
            assertTrue(policy.taskKind == IntelligenceTaskKind.RESEARCH)
        }
        assertFalse(AppAssistedSearch.requested("$task Stay offline."))
        assertFalse(AppAssistedSearch.requested("Explain how a medical search engine works"))
        assertFalse(AppAssistedSearch.requested("Write a poem about pregnancy"))
    }

    @Test
    fun urgentGuidanceRequiresPresentPersonalSymptoms() {
        assertTrue(SafetyCriticalIntent.urgentGuidance("I am having chest pain") != null)
        assertTrue(SafetyCriticalIntent.urgentGuidance("What causes chest pain?") == null)
    }
}
