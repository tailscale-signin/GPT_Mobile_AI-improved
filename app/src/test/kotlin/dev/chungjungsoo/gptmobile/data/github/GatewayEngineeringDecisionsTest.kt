package dev.chungjungsoo.gptmobile.data.github

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class GatewayEngineeringDecisionsTest {
    private fun controls(status: GatewayEngineeringControlPolicy.Status) = GatewayEngineeringControlPolicy.Presentation(status)

    @Test fun inputAndUncertainWorkspaceOutcomeRemainSeparatePendingDecisions() {
        assertEquals(
            listOf(GatewayEngineeringDecisions.Kind.WORKSPACE_OUTCOME, GatewayEngineeringDecisions.Kind.RESUME, GatewayEngineeringDecisions.Kind.TASK_INPUT),
            GatewayEngineeringDecisions.pending("NEEDS_INPUT", controls(GatewayEngineeringControlPolicy.Status.PAUSED), false, true)
        )
    }

    @Test fun pausedOrUnconfirmedStateCannotOfferMergeApprovalDecision() {
        for (status in listOf(GatewayEngineeringControlPolicy.Status.PAUSED, GatewayEngineeringControlPolicy.Status.PAUSE_PENDING, GatewayEngineeringControlPolicy.Status.UNCONFIRMED)) {
            val result = GatewayEngineeringDecisions.pending("MERGE_READY", controls(status), true, false)
            assertFalse(GatewayEngineeringDecisions.Kind.MERGE_REVIEW in result)
        }
        assertEquals(
            listOf(GatewayEngineeringDecisions.Kind.MERGE_REVIEW),
            GatewayEngineeringDecisions.pending("MERGE_READY", controls(GatewayEngineeringControlPolicy.Status.AVAILABLE), true, false)
        )
    }

    @Test fun cancellationCannotEraseAnUncertainWorkspaceReceiptOrOfferResume() {
        assertEquals(
            listOf(GatewayEngineeringDecisions.Kind.WORKSPACE_OUTCOME),
            GatewayEngineeringDecisions.pending("CANCELLED", controls(GatewayEngineeringControlPolicy.Status.PAUSED), true, true)
        )
    }

    @Test fun ordinaryRunningAndCompletedTasksDoNotManufactureDecisions() {
        for (state in listOf("IMPLEMENT", "CI", "COMPLETED")) {
            assertEquals(emptyList<GatewayEngineeringDecisions.Kind>(), GatewayEngineeringDecisions.pending(state, controls(GatewayEngineeringControlPolicy.Status.AVAILABLE), false, false))
        }
    }

    private val decision = GatewayAgentDecision("ar_" + "a".repeat(40), "PLAN_REVIEW", "WAITING_FOR_INPUT", "b".repeat(40))
    private val observation = GatewayAgentDecisionObservation(
        "gateway.engineering-agent-decisions.v1", "job", 2, "b".repeat(40), "COMPLETE", "RETAINED_OBSERVATION", 1, 1, 0, listOf(decision)
    )

    @Test fun delegatedPlanDecisionRetainsExactRunIdentityForNavigationOnly() {
        val view = GatewayEngineeringDecisions.agents(observation, "job", 2, "b".repeat(40))
        assertEquals(listOf(decision), view.decisions)
        assertFalse(view.incomplete)
        assertEquals(
            listOf(GatewayEngineeringDecisions.Kind.AGENT_INPUT),
            GatewayEngineeringDecisions.pending("IMPLEMENT", controls(GatewayEngineeringControlPolicy.Status.AVAILABLE), false, false, view)
        )
    }

    @Test fun staleOrForeignDelegatedDecisionCannotBecomeCurrentPlanApproval() {
        for (value in listOf(observation.copy(jobId = "foreign"), observation.copy(checkpointRevision = 1), observation.copy(headSha = "c".repeat(40)), observation.copy(coverage = "STALE"))) {
            val view = GatewayEngineeringDecisions.agents(value, "job", 2, "b".repeat(40))
            assertEquals(emptyList<GatewayAgentDecision>(), view.decisions)
            assertEquals(listOf(GatewayEngineeringDecisions.Kind.AGENT_COVERAGE), GatewayEngineeringDecisions.pending("IMPLEMENT", controls(GatewayEngineeringControlPolicy.Status.AVAILABLE), false, false, view))
        }
    }

    @Test fun omittedDuplicateAndForeignSourceRecordsRemainExplicit() {
        val value = observation.copy(totalRuns = 6, inspectedRuns = 4, unavailableRuns = 1, coverage = "PARTIAL", decisions = listOf(decision, decision, decision.copy(runId = "ar_" + "d".repeat(40), sourceSha = "c".repeat(40))))
        val view = GatewayEngineeringDecisions.agents(value, "job", 2, "b".repeat(40))
        assertEquals(listOf(decision), view.decisions)
        assertEquals(5, view.omittedRuns)
        assertEquals(true, view.incomplete)
    }

    @Test fun knownStaleAgentSourceAppearsAsReviewWithoutInputAuthority() {
        val value = observation.copy(decisions = listOf(decision.copy(kind = "SOURCE_REVIEW", sourceSha = "c".repeat(40))))
        val view = GatewayEngineeringDecisions.agents(value, "job", 2, "b".repeat(40))
        assertEquals(listOf(GatewayEngineeringDecisions.Kind.AGENT_SOURCE), GatewayEngineeringDecisions.pending("IMPLEMENT", controls(GatewayEngineeringControlPolicy.Status.AVAILABLE), false, false, view))
    }
}
