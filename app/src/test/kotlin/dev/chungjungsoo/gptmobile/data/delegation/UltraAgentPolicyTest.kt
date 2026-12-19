package dev.chungjungsoo.gptmobile.data.delegation

import dev.chungjungsoo.gptmobile.data.agent.tool.reservedReviewer
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ModelDelegationSettings
import dev.chungjungsoo.gptmobile.data.model.ProfileBehaviorSettings
import dev.chungjungsoo.gptmobile.data.model.UltraAgentSettings
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UltraAgentPolicyTest {
    private val primary = PlatformV2(uid = "writer", name = "Writer", model = "gpt-4.1")
    private val analyst = primary.copy(uid = "analyst", model = "gpt-4.1-mini")
    private val critic = primary.copy(uid = "critic", model = "gpt-5")
    private val planner = primary.copy(uid = "planner", model = "gpt-5-mini")
    private val reviewer = primary.copy(uid = "reviewer", model = "gpt-5-nano")
    private val pool = listOf(primary, analyst, critic, planner, reviewer)
    private val policy = ModelDelegationSettings(enabled = true).withRemoteWorkersAllowed(true).normalized()
    private val settings = UltraAgentSettings(enabled = true, analystUid = analyst.uid, criticUid = critic.uid)

    @Test fun existingPreferencesRemainOptedOutAndSavedPlansRemainIntact() {
        val legacy = Json.decodeFromString<ProfileBehaviorSettings>("""{"delegationEnabled":true}""")
        assertTrue(legacy.delegationEnabled)
        assertFalse(legacy.ultra.enabled)
        val original = policy.copy(taskPlan = DelegationTaskPlan(steps = listOf(DelegationPlanStep("custom"))))
        assertEquals(original, UltraAgentPolicy.resolve(original, legacy.ultra, primary, pool).policy)
        val saved = legacy.copy(ultra = settings)
        assertEquals(saved, Json.decodeFromString<ProfileBehaviorSettings>(Json.encodeToString(saved)))
        assertFalse(UltraAgentPolicy.resolve(policy.copy(enabled = false), settings, primary, pool).policy.enabled)
    }

    @Test fun optionalPlannerFeedsBothAgentsAndInheritsLowerGlobalLimits() {
        val capped = policy.copy(maxOutputTokens = 256, preparationTimeoutSeconds = 60)
        val admitted = UltraAgentPolicy.resolve(capped, settings.copy(plannerUid = planner.uid), primary, pool).policy
        assertTrue(admitted.enabled)
        admitted.taskPlan.validate()
        assertEquals(listOf("planner", "analyst", "critic"), admitted.taskPlan.ordered().map { it.id })
        assertEquals(listOf("planner", "analyst"), admitted.taskPlan.steps.last().dependsOn)
        assertTrue(admitted.taskPlan.steps.all { it.outputTokens == 256 })
        assertEquals(60, admitted.preparationTimeoutSeconds)
        assertEquals(3, admitted.effectiveLocalModelCalls())
        assertEquals(0, admitted.localRetryLimit)
        assertFalse(DelegationPolicyResolver.allowsAutomaticFallback(admitted))
        assertTrue(UltraAgentPolicy.stillAllowed(admitted, capped, settings.copy(plannerUid = planner.uid)))
        assertFalse(UltraAgentPolicy.stillAllowed(admitted, capped, settings))
        assertFalse(UltraAgentPolicy.stillAllowed(admitted, capped.copy(approvedWorkerUids = listOf(analyst.uid)), settings.copy(plannerUid = planner.uid)))
    }

    @Test fun revokedMissingOrDuplicateProfilesAndInsufficientBudgetsBlockTheWholePlan() {
        val invalid = listOf(
            UltraAgentPolicy.resolve(policy.withRemoteWorkersAllowed(false), settings, primary, pool),
            UltraAgentPolicy.resolve(policy, settings, primary, pool - analyst),
            UltraAgentPolicy.resolve(policy, settings, primary, pool + analyst),
            UltraAgentPolicy.resolve(policy, settings.copy(criticUid = primary.uid), primary, pool),
            UltraAgentPolicy.resolve(policy, settings.copy(criticUid = analyst.uid), primary, pool),
            UltraAgentPolicy.resolve(policy.copy(maxLocalModelCalls = 1), settings, primary, pool),
            UltraAgentPolicy.resolve(policy.copy(approvedWorkerUids = listOf(analyst.uid)), settings, primary, pool),
            UltraAgentPolicy.resolve(policy.copy(reviewMode = DelegationReviewMode.REQUIRED, reviewerProfileUid = critic.uid), settings, primary, pool)
        )
        invalid.forEach {
            assertNotNull(it.problem)
            assertFalse(it.policy.enabled)
        }
    }

    @Test fun invalidAssignmentsNeverBypassRequiredPreparationOrReview() {
        val incomplete = settings.copy(criticUid = "")
        assertFalse(UltraAgentPolicy.resolve(policy, incomplete, primary, pool).stop)
        assertTrue(UltraAgentPolicy.resolve(policy.copy(reviewMode = DelegationReviewMode.REQUIRED), incomplete, primary, pool).stop)
        assertTrue(UltraAgentPolicy.resolve(policy.copy(processingOwnership = 0), incomplete, primary, pool).stop)
    }

    @Test fun automaticReviewerIsReservedOutsideTheWholeTeam() {
        val required = policy.copy(reviewMode = DelegationReviewMode.REQUIRED)
        val result = UltraAgentPolicy.resolve(required, settings.copy(plannerUid = planner.uid), primary, pool)
        assertTrue(result.policy.enabled)
        assertEquals(4, result.policy.effectiveLocalModelCalls())
        assertEquals(reviewer, reservedReviewer(result.policy, pool, primary))
    }

    @Test fun boundedHandoffPreservesTheCritiqueAndMarksIncompleteWork() {
        val steps = listOf(
            DelegationStepCheckpoint("analyst", PlanStepState.COMPLETE, output = "a".repeat(5000)),
            DelegationStepCheckpoint("critic", PlanStepState.COMPLETE, output = "Unresolved counterexample")
        )
        val handoff = UltraAgentPolicy.handoff(steps, 512)
        assertTrue(handoff.length <= 512)
        assertTrue(handoff.contains("Unresolved counterexample"))
        assertTrue(UltraAgentPolicy.handoff(steps + DelegationStepCheckpoint("missing"), 512).startsWith("[UNVERIFIED]"))
    }
}
