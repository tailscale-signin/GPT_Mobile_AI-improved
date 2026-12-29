package dev.chungjungsoo.gptmobile.data.delegation

import dev.chungjungsoo.gptmobile.data.agent.tool.reservedReviewer
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ConversationDelegationSettings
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

    @Test fun selectedProfileDefaultsAreBoundedAndNeverAnIndependentReviewer() {
        val team = UltraAgentSettings(enabled = true, maxAgents = 3)
        assertTrue(team.useSelectedForUnassigned)
        val admitted = UltraAgentPolicy.resolve(policy, team, primary, listOf(primary)).policy
        admitted.taskPlan.validate()
        assertEquals(listOf("analyst", "code_review", "critic"), admitted.taskPlan.steps.map { it.id })
        assertTrue(admitted.taskPlan.steps.all { it.workerUid == primary.uid })
        assertEquals(1, admitted.maxConcurrentDelegates)
        assertEquals(3, admitted.maxLocalModelCalls)
        assertTrue(UltraAgentPolicy.stillAllowed(admitted, policy, team))
        assertFalse(UltraAgentPolicy.stillAllowed(admitted, policy, team.copy(useSelectedForUnassigned = false)))
        assertFalse(UltraAgentPolicy.stillAllowed(admitted, policy, team.copy(maxAgents = 2)))
        val required = policy.copy(reviewMode = DelegationReviewMode.REQUIRED)
        assertTrue(UltraAgentPolicy.resolve(required, team, primary, listOf(primary)).stop)
        val separate = UltraAgentPolicy.resolve(required, team, primary, listOf(primary, reviewer)).policy
        assertTrue(separate.enabled)
        assertEquals(reviewer, reservedReviewer(separate, listOf(primary, reviewer), primary))
        assertTrue(DelegationBlockReason.PRIMARY_CONFLICT in DelegationPolicyResolver.reasons(primary, policy, primary))
        assertFalse(UltraAgentPolicy.resolve(policy.withRemoteWorkersAllowed(false), team, primary, listOf(primary)).policy.enabled)
        assertFalse(UltraAgentPolicy.resolve(policy, team, primary, listOf(primary.copy(apiUrl = "https://example.com"))).policy.enabled)
    }

    @Test fun roleCapacityPrioritizesNamedSpecialistsAndNeverExpandsCalls() {
        val team = UltraAgentSettings(enabled = true, researcherUid = analyst.uid, allowReadOnlyTools = true, maxAgents = 4)
        val admitted = UltraAgentPolicy.resolve(policy.copy(maxLocalModelCalls = 4), team, primary, pool).policy
        assertEquals(listOf("researcher", "analyst", "critic"), admitted.taskPlan.steps.map { it.id })
        assertEquals(analyst.uid, admitted.taskPlan.steps.first().workerUid)
        assertEquals(4, admitted.maxLocalModelCalls)
        val bounded = UltraAgentPolicy.resolve(policy.copy(maxLocalModelCalls = 2), team, primary, pool).policy
        assertEquals(listOf("analyst", "critic"), bounded.taskPlan.steps.map { it.id })
        assertFalse(bounded.taskPlan.ultraReads)
        val restored = Json.decodeFromString<UltraAgentSettings>(Json.encodeToString(team.copy(analystUid = planner.uid)))
        assertTrue(restored.useSelectedForUnassigned)
        assertFalse(Json.decodeFromString<UltraAgentSettings>("""{"analystUid":"analyst","criticUid":"critic"}""").useSelectedForUnassigned)
    }

    @Test fun allocationSkipsOptionalWorkButPreservesRequiredChecks() {
        val simple = UltraAgentPolicy.demand("What is the capital of Canada?")
        val team = settings.copy(plannerUid = planner.uid)
        assertFalse(UltraAgentPolicy.resolve(policy, team, primary, pool, simple).policy.enabled)
        val required = UltraAgentPolicy.resolve(policy.copy(reviewMode = DelegationReviewMode.REQUIRED), team, primary, pool, simple)
        assertEquals(listOf("analyst", "critic"), required.policy.taskPlan.steps.map { it.id })
        assertEquals(3, required.policy.maxLocalModelCalls)
        val costly = UltraAgentPolicy.demand("Investigate the latest studies and calculate the percentage change")
        assertTrue(costly.research && costly.crawl && costly.tools && costly.complex)
    }

    @Test fun optionalToolsAndGatewayProfilesAreScopedAndRevocable() {
        val researcher = analyst.copy(uid = "research", model = "search-model", apiUrl = "http://192.168.1.2:8080")
        val reader = researcher.copy(uid = "read", model = "reader-model", apiUrl = "http://192.168.1.3:8080")
        val profiles = pool + researcher + reader
        val team = settings.copy(researcherUid = researcher.uid, crawlerUid = reader.uid, allowReadOnlyTools = true)
        val demand = UltraAgentPolicy.demand("Research the latest studies and compare results")
        val chosen = UltraAgentPolicy.resolve(policy, team, primary, profiles, demand).policy
        chosen.taskPlan.validate()
        assertEquals(listOf(researcher.uid, reader.uid, analyst.uid, critic.uid), chosen.taskPlan.steps.map { it.workerUid })
        assertEquals(6, chosen.maxLocalModelCalls)
        assertTrue(chosen.taskPlan.ultraReads)
        assertFalse(UltraAgentPolicy.stillAllowed(chosen, policy, team.copy(allowReadOnlyTools = false)))
        assertFalse(UltraAgentPolicy.resolve(policy, team, primary, profiles, demand, setOf(reader.uid)).policy.enabled)
        assertFalse(UltraAgentPolicy.resolve(policy, team, primary, profiles, demand, setOf(primary.uid)).policy.enabled)
        assertFalse(UltraAgentDispatch("crawler").permits("read_url"))
        assertTrue(UltraAgentDispatch("crawler", true).permits("read_url"))
        assertFalse(UltraAgentDispatch("researcher", true).permits("read_url"))
        assertFalse(UltraAgentDispatch("tools", true).permits("device_location"))
        assertFalse(UltraAgentDispatch("tools", true).permits("delegate_to_model"))
        assertFalse(UltraAgentDispatch("critic", true).permits("calculate_expression"))
    }

    @Test fun liveResearchLimitsOnlyRevokeTeamsThatCanReadTheWeb() {
        val team = UltraAgentSettings(enabled = true, allowReadOnlyTools = true)
        val research = UltraAgentPolicy.demand("Research the latest studies and compare results")
        val admitted = UltraAgentPolicy.resolve(policy, team, primary, pool, research).policy
        assertTrue(admitted.taskPlan.ultraReads)
        assertTrue(UltraAgentPolicy.stillAllowed(admitted, policy, team))
        val textOnly = UltraAgentPolicy.resolve(policy, team.copy(allowReadOnlyTools = false), primary, pool, research).policy
        val arithmetic = UltraAgentPolicy.resolve(policy, team, primary, pool, research.copy(research = false, crawl = false, tools = true)).policy
        assertTrue(arithmetic.taskPlan.ultraReads)
        listOf(
            policy.copy(maxSearchQueries = 1),
            policy.copy(searchResultsPerEngine = 1),
            policy.copy(maxPages = 1),
            policy.copy(crawlDepth = 0),
            policy.copy(pageFetchConcurrency = 1),
            policy.copy(maxPageCharacters = 1000),
            policy.copy(maxCallsPerTurn = 1)
        ).forEachIndexed { index, reduced ->
            assertFalse("Revoked web grant $index", UltraAgentPolicy.stillAllowed(admitted, reduced, team))
            assertTrue(UltraAgentPolicy.stillAllowed(textOnly, reduced, team))
            assertTrue(UltraAgentPolicy.stillAllowed(arithmetic, reduced, team))
        }
    }

    @Test fun faithfulMinorityQuoteSurvivesUnsupportedVotesAndCompetingQuotesRemainOpen() {
        val workspace = UltraWorkspace()
        val quote = "The observed result was 42 percent."
        val first = workspace.record("reader", quote, "Finding: growth | 42 percent | $quote", 50, 100)
        assertEquals(1, first.discoveries)
        val duplicate = workspace.record("researcher", quote, "Finding: growth | 42 percent | $quote", 90, 100)
        assertEquals(0, duplicate.discoveries)
        assertTrue(duplicate.score < first.score)
        repeat(3) { workspace.record("other", "", "Finding: growth | 90 percent | unknown", 50, 100) }
        assertTrue(workspace.conflicts().single().contains("42 percent"))
        val counter = "A different measure was 90 percent."
        workspace.record("analyst", counter, "Finding: growth | 90 percent | $counter", 50, 100)
        assertTrue(workspace.conflicts().single().startsWith("Unresolved conflict"))
        assertEquals(0, workspace.record("crawler", "", null, 0, 100).score)
        assertTrue(workspace.instruction("critic").contains("Missing crawler deliverable"))
        assertFalse(workspace.brief(false).contains(counter))
    }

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

    @Test fun tighterLimitsAndStricterReviewStopTheAdmittedPlan() {
        val original = policy.copy(reviewerEnabled = true, reviewerProfileUid = reviewer.uid)
        val active = UltraAgentPolicy.resolve(original, settings, primary, pool).policy
        assertTrue(active.enabled)
        assertTrue(UltraAgentPolicy.stillAllowed(active, original, settings))
        listOf(
            original.copy(maxInputCharacters = 1000),
            original.copy(handoffTokens = 128),
            original.copy(timeToFirstTokenTimeoutSeconds = 10),
            original.copy(idleTokenTimeoutSeconds = 5),
            original.copy(maxWastedLocalTokensPerTurn = 1000),
            original.copy(lowBatteryThresholdPercent = 25),
            original.copy(reviewerMinimumScore = 95),
            original.copy(reviewerOutputTokens = 128),
            original.copy(reviewerAutoCorrect = false),
            original.copy(reviewTimeoutSeconds = 15)
        ).forEachIndexed { index, live ->
            assertFalse("Tighter policy $index", UltraAgentPolicy.stillAllowed(active, live.normalized(), settings))
        }
        val relaxed = original.copy(maxInputCharacters = 8000, lowBatteryThresholdPercent = 10, reviewerMinimumScore = 50, reviewerOutputTokens = 1024)
        assertTrue(UltraAgentPolicy.stillAllowed(active, relaxed, settings))
        val noReview = UltraAgentPolicy.resolve(policy, settings, primary, pool).policy
        assertTrue(UltraAgentPolicy.stillAllowed(noReview, policy.copy(reviewerAutoCorrect = false, reviewerMinimumScore = 95), settings))
    }

    @Test fun customPlansRespectNamedWorkersAndConversationOverrides() {
        val plan = DelegationTaskPlan(steps = listOf(DelegationPlanStep("compare", workerUid = analyst.uid)))
        val original = policy.copy(taskPlan = plan, approvedWorkerUids = listOf(analyst.uid, critic.uid))
        val reduced = original.copy(approvedWorkerUids = listOf(critic.uid))
        assertFalse(UltraAgentPolicy.stillAllowed(original, reduced, null))
        assertTrue(UltraAgentPolicy.stillAllowed(reduced, reduced, null))
        assertTrue(UltraAgentPolicy.stillAllowed(original, original.copy(approvedWorkerUids = listOf(analyst.uid)), null))
        assertFalse(UltraAgentPolicy.stillAllowed(original, original.copy(taskPlan = DelegationTaskPlan()), null))
        val preferred = reduced.copy(targetProfileUid = analyst.uid)
        assertTrue(UltraAgentPolicy.stillAllowed(preferred, preferred, null))
        assertFalse(UltraAgentPolicy.stillAllowed(preferred, reduced, null))
        val chat = ConversationDelegationSettings(enabled = true, targetProfileUid = analyst.uid, selectionMode = WorkerSelectionMode.FIXED, delegationAmount = 100)
        val scoped = chat.applyTo(reduced)
        assertTrue(scoped.reviewerEnabled)
        assertTrue(UltraAgentPolicy.stillAllowed(scoped, chat.applyTo(reduced.copy(targetProfileUid = critic.uid)), null))
        assertFalse(UltraAgentPolicy.stillAllowed(scoped, chat.applyTo(reduced.copy(reviewMode = DelegationReviewMode.OFF)), null))
    }

    @Test fun customAutomaticStepsKeepOnlyAdmittedGrantsAndReview() {
        val plan = DelegationTaskPlan(steps = listOf(DelegationPlanStep("compare")))
        val active = policy.copy(taskPlan = plan, reviewMode = DelegationReviewMode.REQUIRED, reviewerProfileUid = reviewer.uid).normalized()
        val ordered = active.copy(approvedWorkerUids = listOf(analyst.uid, critic.uid))
        assertFalse(UltraAgentPolicy.stillAllowed(active, ordered, null))
        assertTrue(UltraAgentPolicy.stillAllowed(ordered, active, null))
        assertTrue(UltraAgentPolicy.stillAllowed(ordered, ordered.copy(approvedWorkerUids = listOf(critic.uid, analyst.uid)), null))
        listOf(
            ordered.copy(approvedWorkerUids = listOf(analyst.uid)),
            ordered.copy(targetProfileUid = planner.uid),
            ordered.copy(reviewerProfileUid = planner.uid),
            ordered.copy(reviewMode = DelegationReviewMode.OFF),
            ordered.copy(reviewerRetryLimit = 0),
            ordered.copy(reviewerMinimumScore = 95),
            ordered.copy(reviewerAutoCorrect = false),
            ordered.copy(maxInputCharacters = 1000),
            ordered.copy(timeoutSeconds = 5),
            ordered.copy(maxPages = 0),
            ordered.copy(automaticResearch = false),
            ordered.copy(researchEnabled = false),
            ordered.copy(maxSearchQueries = 1),
            ordered.copy(maxCallsPerTurn = 1),
            ordered.copy(retryChunkSizeTokens = 500),
            ordered.copy(lowBatteryThresholdPercent = 30),
            ordered.withRemoteWorkersAllowed(false)
        ).forEachIndexed { index, live ->
            assertFalse("Revocation $index", UltraAgentPolicy.stillAllowed(ordered, live.normalized(), null))
        }
        val pinned = ordered.copy(targetProfileUid = planner.uid, fallbackPolicy = DelegationFallback.APPROVED_ORDER)
        val fixed = pinned.copy(fallbackPolicy = DelegationFallback.NONE)
        assertFalse(UltraAgentPolicy.stillAllowed(pinned, fixed, null))
        assertTrue(UltraAgentPolicy.stillAllowed(fixed, fixed.copy(approvedWorkerUids = emptyList()), null))
        assertTrue(UltraAgentPolicy.stillAllowed(policy, ordered, null))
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
