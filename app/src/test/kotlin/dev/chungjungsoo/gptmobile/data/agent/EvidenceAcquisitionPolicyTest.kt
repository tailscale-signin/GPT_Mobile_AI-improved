package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.EvidenceAcquisitionPolicy.Decision
import dev.chungjungsoo.gptmobile.data.agent.EvidenceAcquisitionPolicy.Progress
import org.junit.Assert.assertEquals
import org.junit.Test

class EvidenceAcquisitionPolicyTest {
    @Test fun completeRequiresEvidenceAndNeverRestartsAcquisition() {
        val progress = Progress(4, 8, 2, 32)
        assertEquals(Decision.COMPLETE, EvidenceAcquisitionPolicy.decide(true, true, progress))
        assertEquals(Decision.UNAVAILABLE, EvidenceAcquisitionPolicy.decide(false, true, progress))
        assertEquals(Decision.PARTIAL, EvidenceAcquisitionPolicy.decide(true, false))
    }

    @Test fun onlyProductiveBoundedWorkContinues() {
        for (retained in listOf(true, false)) {
            val stop = if (retained) Decision.PARTIAL else Decision.UNAVAILABLE
            for (units in listOf(-1, 0, 4, 8)) {
                assertEquals(stop, EvidenceAcquisitionPolicy.decide(retained, false, Progress(8, units, 2, 32)))
            }
            for (attempt in listOf(-1, 0, 32, Int.MAX_VALUE)) {
                assertEquals(stop, EvidenceAcquisitionPolicy.decide(retained, false, Progress(8, 12, attempt, 32)))
            }
            assertEquals(Decision.CONTINUE, EvidenceAcquisitionPolicy.decide(retained, false, Progress(88, 92, 23, 32)))
        }
    }
}
