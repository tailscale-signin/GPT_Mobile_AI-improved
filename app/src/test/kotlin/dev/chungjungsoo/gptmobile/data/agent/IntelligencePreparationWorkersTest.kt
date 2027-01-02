package dev.chungjungsoo.gptmobile.data.agent

import org.junit.Assert.assertEquals
import org.junit.Test

class IntelligencePreparationWorkersTest {
    @Test fun repositoryWorkWithoutATeamGrantUsesTheSelectedPrimaryForProAndInstant() {
        for (effort in listOf(IntelligenceEffort.PRO, IntelligenceEffort.INSTANT)) {
            assertEquals(IntelligenceEffortController.ProfileWorkers.PRIMARY_ONLY, IntelligenceEffortController.preparationWorkers(effort, false, false, false, false, false))
        }
        assertEquals(IntelligenceEffortController.ProfileWorkers.TEAM_ELIGIBLE, IntelligenceEffortController.preparationWorkers(IntelligenceEffort.ULTRA, false, false, false, false, false))
        assertEquals(IntelligenceEffortController.ProfileWorkers.STANDARD, IntelligenceEffortController.preparationWorkers(IntelligenceEffort.BALANCED, false, false, false, false, false))
    }

    @Test fun explicitAndPreviouslyAcceptedWorkflowObligationsKeepTheirExistingAdmission() {
        val team = IntelligenceEffortController.ProfileWorkers.TEAM_ELIGIBLE
        for (effort in listOf(IntelligenceEffort.PRO, IntelligenceEffort.INSTANT)) {
            assertEquals(team, IntelligenceEffortController.preparationWorkers(effort, true, false, false, false, false))
            assertEquals(team, IntelligenceEffortController.preparationWorkers(effort, false, true, false, false, false))
            assertEquals(team, IntelligenceEffortController.preparationWorkers(effort, false, false, true, false, false))
            assertEquals(team, IntelligenceEffortController.preparationWorkers(effort, false, false, false, true, false))
            assertEquals(team, IntelligenceEffortController.preparationWorkers(effort, false, false, false, false, true))
        }
        assertEquals(team, IntelligenceEffortController.preparationWorkers(null, false, false, false, false, false))
    }
}
