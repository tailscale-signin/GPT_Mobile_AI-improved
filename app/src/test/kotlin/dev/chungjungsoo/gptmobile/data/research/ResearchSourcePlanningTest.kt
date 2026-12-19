package dev.chungjungsoo.gptmobile.data.research

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchSourcePlanningTest {
    private fun source(id: String = "S1", captured: Long = 10_000_000) = ResearchSource(id, "https://example.org/$id", "Captured source", "Read", "The recorded observation supports the stated result.", retrievedAt = captured)
    private val plan = ResearchPlanContract(
        listOf(ResearchQuestion("Q1", "First objective"), ResearchQuestion("Q2", "Second objective")),
        listOf(ResearchQuery("query1", "first objective evidence", listOf("Q1")), ResearchQuery("query2", "second objective evidence", listOf("Q2")))
    )

    private fun claim(source: ResearchSource, questionId: String) = ResearchClaim("Supported observation", source.id, source.passage, "Supported", questionId, "Relevant", true)

    @Test fun coveredQuestionsDoNotAcquireAgainAndSourceTargetRemainsBinding() {
        val captured = source()
        val first = claim(captured, "Q1")
        assertEquals(listOf("query2"), remainingResearchQueries(plan, listOf(first), listOf(captured), 1).map { it.id })
        val complete = listOf(first, claim(captured, "Q2"))
        assertTrue(remainingResearchQueries(plan, complete, listOf(captured), 1).isEmpty())
        assertEquals(plan.queries, remainingResearchQueries(plan, complete, listOf(captured), 2))
    }

    @Test fun unreadOrUnsupportedEvidenceCannotSuppressAcquisition() {
        val captured = source()
        val claims = listOf(claim(captured, "Q1"), claim(captured, "Q2"))
        assertEquals(plan.queries, remainingResearchQueries(plan, claims.map { it.copy(verdict = "Unreviewed") }, listOf(captured), 1))
        assertEquals(plan.queries, remainingResearchQueries(plan, claims, listOf(captured.copy(status = "Discovered")), 1))
    }

    @Test fun primaryOnlyRequiresObservedPrimaryMetadataAndNeverPromotesDomainOrTitle() {
        val question = ResearchQuestion("Q1", "What happened?", requirement = ResearchEvidenceRequirement(primaryOnly = true))
        val unknown = source().copy(title = "Official primary evidence", url = "https://agency.gov/report")
        assertEquals(ResearchSourceRole.UNKNOWN, unknown.sourceRole())
        assertEquals(ResearchRequirementResult.METADATA_REQUIRED, assessResearchRequirement(question, unknown))
        assertEquals(ResearchRequirementResult.UNSUITABLE, assessResearchRequirement(question, unknown.copy(publicationType = "systematic review")))
        val primary = unknown.copy(publicationType = "controlled study")
        assertEquals(ResearchRequirementResult.SATISFIED, assessResearchRequirement(question, primary))
        assertEquals("DECLARED_PRIMARY", primary.json().text("sourceRole"))
        assertEquals("OBSERVED_PUBLICATION_METADATA", primary.json().text("sourceRoleBasis"))
        val inferred = primary.copy(metadataProvenance = listOf("publication_type:title_inference"))
        assertEquals(ResearchSourceRole.INFERRED_PRIMARY, inferred.sourceRole())
        assertEquals(ResearchRequirementResult.METADATA_REQUIRED, assessResearchRequirement(question, inferred))
        assertEquals("TITLE_INFERENCE", inferred.json().text("sourceRoleBasis"))
    }

    @Test fun primaryPreferenceIsAnExplicitRankingChoiceAndPreservesSecondarySources() {
        val secondary = source("S1").copy(publicationType = "systematic review")
        val unknown = source("S2")
        val primary = source("S3").copy(publicationType = "controlled study")
        val candidates = listOf(secondary, unknown, primary)
        assertEquals(listOf(primary, unknown, secondary), ResearchSourceDiversity.prioritize(candidates, emptyList(), preferPrimary = true))
        assertEquals(candidates, ResearchSourceDiversity.prioritize(candidates, emptyList(), preferPrimary = false))
    }

    @Test fun titleDesignInferenceNeedsCapturedMetadataBeforePrimaryCoverage() {
        val titleOnly = enrichResearchSourceMetadata(source().copy(title = "Randomized controlled trial of the sample"), "The full captured text has no labeled study design.")
        val question = ResearchQuestion("Q1", "Does it work?", requirement = ResearchEvidenceRequirement(designs = setOf("RANDOMIZED_TRIAL"), primaryOnly = true))
        assertEquals(ResearchSourceRole.INFERRED_PRIMARY, titleOnly.sourceRole())
        assertEquals(ResearchRequirementResult.METADATA_REQUIRED, assessResearchRequirement(question, titleOnly))
        val genericLabel = enrichResearchSourceMetadata(source().copy(title = "Randomized controlled trial of the sample"), "Article type: journal article\nThe captured text does not confirm the design.")
        assertEquals(ResearchSourceRole.INFERRED_PRIMARY, genericLabel.sourceRole())
        assertEquals(ResearchRequirementResult.METADATA_REQUIRED, assessResearchRequirement(question, genericLabel))
        val confirmed = enrichResearchSourceMetadata(titleOnly, "Study design: randomized controlled trial\nCaptured methods and results.")
        assertEquals(ResearchSourceRole.DECLARED_PRIMARY, confirmed.sourceRole())
        assertEquals(ResearchRequirementResult.SATISFIED, assessResearchRequirement(question, confirmed))
    }

    @Test fun currentAndLiveTasksInvalidateOnlyExpiredSourceDependencies() {
        val now = 10_000_000L
        val recent = source()
        val old = source("S2", now - 20 * 60_000)
        val snapshot = ResearchSnapshot("Compare current policy", sources = listOf(recent, old), claims = listOf(claim(recent, "Q1"), claim(old, "Q2")), complete = true)
        val refreshed = snapshot.withFreshEvidence(now)
        assertTrue(refreshed.sources.first().readable)
        assertFalse(refreshed.sources.last().readable)
        assertEquals("Supported", refreshed.claims.first().verdict)
        assertEquals("Unreviewed", refreshed.claims.last().verdict)
        assertFalse(refreshed.complete)
        assertTrue(snapshot.copy(task = "Explain the study's methodology").withFreshEvidence(now).sources.all { it.readable })
        assertEquals(300_000L, researchFreshnessWindowMillis("Check live availability"))
        assertFalse(snapshot.copy(sources = listOf(recent.copy(retrievedAt = now + 1))).withFreshEvidence(now).sources.single().readable)
    }

    @Test fun narrowingKeepsAllSourceClaimIdentitiesAndRemovesMixedScopeQueries() {
        val shared = ResearchQuery("mixed", "first versus second objective", listOf("Q1", "Q2"))
        val narrowed = plan.copy(queries = plan.queries + shared).retainQuestions(setOf("Q2"))
        assertEquals(listOf("query2"), narrowed.queries.map { it.id })
        val captured = source()
        val before = ResearchSnapshot("Both objectives", sources = listOf(captured), claims = listOf(claim(captured, "Q1"), claim(captured, "Q2")), questions = plan.questions.map { it.text }, questionPlan = plan.questions, complete = true, attempts = 7, searches = 3)
        val after = before.withQuestionPlan(narrowed)
        assertEquals(before.sources, after.sources)
        assertEquals(before.claims, after.claims)
        assertEquals(before.task, after.task)
        assertEquals(7, after.attempts)
        assertEquals(3, after.searches)
        assertEquals(listOf("Q2"), after.questionPlan.map { it.id })
        assertFalse(after.complete)
        assertTrue(runCatching { narrowed.retainQuestions(setOf("Q1")) }.isFailure)
    }

    @Test fun narrowingAfterCorpusMergeRestoresAcceptedQuestionBindingsWithoutDroppingFindings() {
        val captured = source()
        val mergedId = "Qabcdef0123456789"
        val mergedQuestion = plan.questions.last().copy(id = mergedId)
        val snapshot = ResearchSnapshot("Both objectives", sources = listOf(captured), questionPlan = listOf(mergedQuestion), claims = listOf(claim(captured, mergedId)))
        val narrowed = snapshot.withQuestionPlan(plan.retainQuestions(setOf("Q2")))
        assertEquals("Q2", narrowed.claims.single().questionId)
        assertEquals(snapshot.claims.single().sourceId, narrowed.claims.single().sourceId)
        assertEquals(snapshot.claims.single().quote, narrowed.claims.single().quote)
        assertTrue(assessResearchCoverage(narrowed.questionPlan, narrowed.claims, narrowed.sources).complete)
    }
}
