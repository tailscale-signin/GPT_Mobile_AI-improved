package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.accounting.ModelPrice
import dev.chungjungsoo.gptmobile.data.context.TokenBudgetSettings
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.ResearchIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.model.ResearchReviewRequirement
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileMode
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileSelection
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchCompletionFeasibilityTest {
    private val worker = PlatformV2(uid = "worker", name = "Worker", model = "gpt-4.1", apiUrl = "https://api.openai.com/v1")
    private val reviewer = worker.copy(uid = "reviewer", model = "gpt-4o")
    private val now = 1000L
    private fun policy(required: Boolean = false, profiles: List<PlatformV2> = listOf(worker, reviewer)) = ResearchIntelligencePolicy.freeze(
        ResearchIntelligenceSettings(
            defaultProfile = RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, worker.uid),
            reviewerProfile = RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, reviewer.uid),
            reviewRequirement = if (required) ResearchReviewRequirement.REQUIRED_INDEPENDENT else ResearchReviewRequirement.PREFERRED_INDEPENDENT
        ),
        worker,
        profiles,
        emptySet(),
        now,
        cloudProcessingAllowed = true
    )
    private fun route(profile: PlatformV2 = worker, rate: Long = 1_000_000L) = ResearchCompletionRoute(profile, false, ModelPrice(profile.model, rate, rate, "Fixture exact model rate", now))
    private fun assess(
        policy: ResearchIntelligencePolicy = policy(),
        task: String = "Compare the supplied evidence.",
        writer: ResearchCompletionRoute? = route(),
        reviewer: ResearchCompletionRoute? = route(this.reviewer),
        budget: Long = policy.cloudBudgetMicros,
        settings: TokenBudgetSettings = TokenBudgetSettings(),
        at: Long = now
    ) = ResearchCompletionPlanner.assess(policy, task, worker, writer, reviewer, settings, 2048, budget, at)

    @Test fun unpricedWorkerCanUseOnlyTheResolvedFallbackAndNeverFundsAnUnpricedWriter() = runBlocking {
        val unpriced = route().copy(price = null)
        val backup = route(reviewer)
        val local = backup.copy(local = true, price = null)
        val current = route()
        suspend fun choose(primary: ResearchCompletionRoute?, fallback: ResearchCompletionRoute?) =
            ResearchCompletionPlanner.selectWorker(primary, { fallback }, { now })
        assertEquals(backup, choose(unpriced, backup))
        assertEquals(local, choose(unpriced, local))
        assertEquals(backup, choose(null, backup))
        assertEquals(backup, choose(current.copy(price = current.price!!.copy(model = "wrong")), backup))
        assertEquals(current, ResearchCompletionPlanner.selectWorker(current, { error("Unneeded fallback") }, { now }))
        assertTrue(choose(unpriced, null)?.priced(now) == false)
        assertEquals("RESEARCH_COMPLETION_PRICE_UNKNOWN", assess(writer = unpriced).blocker)
    }

    @Test fun writerOnlyCollectionRequiresAnOtherwiseAdmissibleTask() {
        assertEquals("RESEARCH_WRITER_UNAVAILABLE", assess(writer = null).blocker)
        assertEquals("RESEARCH_INDEPENDENT_REVIEWER_UNAVAILABLE", assess(policy(true), writer = null, reviewer = null).blocker)
        assertEquals("RESEARCH_COMPLETION_DEADLINE_UNFUNDED", assess(writer = null, at = policy().deadlineAtMillis).blocker)
    }

    @Test fun writingReassessmentUsesTheActionTimeAndRetainsTheCostLimit() {
        val accepted = policy()
        val start = accepted.deadlineAtMillis + 1L
        fun recheck(at: Long, budget: Long) = ResearchCompletionPlanner.assess(
            accepted,
            "Compare the supplied evidence.",
            worker,
            route(),
            null,
            TokenBudgetSettings(),
            2048,
            budget,
            at,
            writingRetryAtMillis = start
        )
        assertNull(recheck(start, accepted.cloudBudgetMicros).blocker)
        assertEquals("RESEARCH_COMPLETION_BUDGET_UNFUNDED", recheck(start, 0L).blocker)
        assertEquals("RESEARCH_COMPLETION_DEADLINE_UNFUNDED", recheck(start - 1, accepted.cloudBudgetMicros).blocker)
        assertEquals("RESEARCH_COMPLETION_DEADLINE_UNFUNDED", recheck(start + accepted.deadlineAtMillis - accepted.acceptedAtMillis, accepted.cloudBudgetMicros).blocker)
    }

    @Test fun reportExpansionProtectsEvidenceAndTheRequiredReviewFloor() {
        val accepted = policy(true)
        val base = assess(accepted)
        fun expanded(budget: Long) = ResearchCompletionPlanner.assess(
            accepted,
            "Compare the supplied evidence.",
            worker,
            route(),
            route(reviewer),
            TokenBudgetSettings(),
            2048,
            budget,
            now,
            reportOutputTarget = 6144
        )
        val tight = expanded(base.totalReserveMicros)
        assertEquals(2048, tight.writerOutputTarget)
        assertEquals(base.totalReserveMicros, tight.totalReserveMicros)
        val roomy = expanded(accepted.cloudBudgetMicros)
        assertNull(roomy.blocker)
        assertTrue(roomy.writerOutputTarget in setOf(2048, 4096, 6144))
        assertTrue(roomy.writerEvidenceTokens >= base.writerEvidenceTokens)
        assertEquals(base.requiredReviewReserveMicros, roomy.requiredReviewReserveMicros)
        assertTrue(roomy.totalReserveMicros <= accepted.cloudBudgetMicros)
    }

    @Test fun feasibleMandatoryReviewHasSeparateFloorsAndEnvelopeDigests() {
        val planned = assess(policy(required = true))
        assertNull(planned.blocker)
        assertTrue(planned.writerReserveMicros > 0)
        assertTrue(planned.requiredReviewReserveMicros > 0)
        assertEquals(planned.writerReserveMicros + planned.requiredReviewReserveMicros, planned.totalReserveMicros)
        assertTrue(planned.writerEvidenceTokens >= 512)
        assertTrue(planned.reviewEvidenceTokens >= 512)
        assertNotNull(planned.writerEnvelopeDigest)
        assertNotNull(planned.reviewEnvelopeDigest)
        assertEquals(180_000L, planned.completionWindowMillis)
    }

    @Test fun optionalReviewDoesNotReserveOrRequireAnotherRoute() {
        val planned = assess(reviewer = null)
        assertNull(planned.blocker)
        assertTrue(planned.writerReserveMicros > 0)
        assertEquals(0L, planned.requiredReviewReserveMicros)
        assertEquals(90_000L, planned.completionWindowMillis)
    }

    @Test fun missingOrSameCanonicalMandatoryReviewerBlocksOptionalWork() {
        assertEquals("RESEARCH_INDEPENDENT_REVIEWER_UNAVAILABLE", assess(policy(required = true), reviewer = null).blocker)
        val alias = reviewer.copy(model = "gpt-4.1-2025-04-14")
        val selected = policy(required = true, profiles = listOf(worker, alias))
        assertEquals("RESEARCH_INDEPENDENT_REVIEWER_UNAVAILABLE", assess(selected, reviewer = route(alias)).blocker)
    }

    @Test fun unknownStaleAndDifferentModelCloudRatesAreNeverFree() {
        for (price in listOf(null, route().price!!.copy(checkedAt = 0), route().price!!.copy(model = "different"), route().price!!.copy(source = ""))) {
            val planned = assess(writer = route().copy(price = price))
            assertEquals("RESEARCH_COMPLETION_PRICE_UNKNOWN", planned.blocker)
        }
        val oldPolicy = policy().copy(acceptedAtMillis = 31L * 86_400_000L, deadlineAtMillis = 31L * 86_400_000L + 900_000L)
        assertEquals("RESEARCH_COMPLETION_PRICE_UNKNOWN", assess(oldPolicy, at = oldPolicy.acceptedAtMillis).blocker)
    }

    @Test fun verifiedLocalRouteMayCompleteWithZeroCloudBudget() {
        val gateway = worker.copy(uid = "gateway", compatibleType = ClientType.LLAMA, apiUrl = "http://127.0.0.1:8080/v1", model = "qwen3-8b")
        val selected = ResearchIntelligencePolicy.freeze(ResearchIntelligenceSettings(cloudBudgetMicros = 0), gateway, listOf(gateway), setOf(gateway.uid), now)
        val planned = ResearchCompletionPlanner.assess(selected, "Compare supplied evidence.", gateway, ResearchCompletionRoute(gateway, true, null), null, TokenBudgetSettings(), 2048, 0, now)
        assertNull(planned.blocker)
        assertEquals(0L, planned.totalReserveMicros)
        assertTrue(planned.writerEvidenceTokens >= 512)
    }

    @Test fun mandatoryTaskAndEvidenceCannotBeTruncatedToFitTinyContext() {
        assertEquals("RESEARCH_COMPLETION_CONTEXT_UNFUNDED", assess(settings = TokenBudgetSettings(contextTokens = 512)).blocker)
        assertEquals("RESEARCH_COMPLETION_CONTEXT_UNFUNDED", assess(task = "Full mandatory task. ".repeat(10000), settings = TokenBudgetSettings(contextTokens = 4096)).blocker)
    }

    @Test fun remainingMoneyAndOriginalDeadlineMustFundCompletionBeforeOptionalWork() {
        val planned = assess(policy(required = true))
        assertEquals("RESEARCH_COMPLETION_BUDGET_UNFUNDED", assess(policy(required = true), budget = planned.totalReserveMicros - 1).blocker)
        assertEquals("RESEARCH_COMPLETION_DEADLINE_UNFUNDED", assess(policy(required = true), at = policy(required = true).deadlineAtMillis - 179_999).blocker)
        assertEquals("RESEARCH_WRITER_UNAVAILABLE", assess(writer = null).blocker)
    }
}
