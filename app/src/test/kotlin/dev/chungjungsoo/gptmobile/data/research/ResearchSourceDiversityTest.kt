package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchSourceDiversityTest {
    private val article = "Researchers examined the relationship between measured temperature, rainfall, soil composition, seasonal changes, and plant growth across several independently monitored locations. " +
        "The investigation recorded observations every morning, preserved instrument calibration records, and compared each experimental plot with a separately maintained control area. " +
        "Participants documented missing measurements, unexpected weather events, equipment failures, and changes to the original collection protocol. " +
        "The authors reported uncertainty intervals alongside the estimated differences and identified limitations affecting interpretation. " +
        "They released the underlying tables, described their analysis procedure, retained contrary observations, and recommended additional replication before applying these findings to other environments."
    private fun source(id: String, url: String, text: String = article, doi: String = "") = ResearchSource(id, url, "Field observations", status = "Read", passage = text, retrievalQuality = "FULL_TEXT", doi = doi)

    @Test fun syndicatedCaptureAcrossDifferentHostsDoesNotInflateEvidenceCoverage() {
        val sources = listOf(source("S1", "https://original.example/report"), source("S2", "https://syndicated.example/copy", article.uppercase().replace(" ", "  ")))
        assertTrue(sources.all { it.readable })
        val observation = ResearchSourceDiversity.observe(sources)
        assertEquals(2, observation.captureCount)
        assertEquals(1, observation.distinctEvidenceCount)
        assertEquals(setOf("SHARED_CAPTURED_TEXT"), observation.groups.single().reasons)
        assertEquals(listOf("S1", "S2"), observation.groups.single().sourceIds)
        assertFalse(observation.publisherIndependenceVerified)
        assertEquals(1, sources.readableWorkCount())
        assertEquals(2, sources.size)
    }

    @Test fun differentMiddleEvidenceIsNotCollapsedByMatchingLeadAndFooter() {
        val changed = article.replace("compared each experimental plot", "did not compare the experimental plots")
        val observation = ResearchSourceDiversity.observe(listOf(source("S1", "https://one.example/a"), source("S2", "https://two.example/b", changed)))
        assertEquals(2, observation.distinctEvidenceCount)
    }

    @Test fun shortSharedQuotesAndRepeatedBoilerplateCannotEstablishSyndication() {
        for (passage in listOf("A short quotation shared by two independent reports.", "The standard terms and conditions apply to this page. ".repeat(40))) {
            val sources = listOf(source("S1", "https://one.example/a", passage), source("S2", "https://two.example/b", passage))
            assertEquals(sources.count { it.readable }, ResearchSourceDiversity.observe(sources).distinctEvidenceCount)
        }
    }

    @Test fun normalizedDoiStillGroupsDifferentCapturedVersionsOfOneWork() {
        val sources = listOf(source("S1", "https://one.example/a", doi = "10.1234/ARTICLE"), source("S2", "https://two.example/b", article + " A later version corrected the final table.", doi = "https://doi.org/10.1234/article"))
        val observation = ResearchSourceDiversity.observe(sources)
        assertEquals(1, observation.distinctEvidenceCount)
        assertTrue("SAME_IDENTIFIED_WORK" in observation.groups.single().reasons)
    }

    @Test fun unreadLeadsDoNotSupplyIndependenceOrCapturedWorkCoverage() {
        val lead = source("S2", "https://two.example/b").copy(status = "Discovered", retrievalQuality = "LEAD")
        assertEquals(1, ResearchSourceDiversity.observe(listOf(source("S1", "https://one.example/a"), lead)).distinctEvidenceCount)
    }

    @Test fun newWorkAndNewPublisherArePrioritizedWithoutDiscardingCandidates() {
        val observed = source("S1", "https://one.example/a", doi = "10.1234/original")
        val duplicate = source("S2", "https://mirror.example/copy", doi = "10.1234/original")
        val samePublisher = source("S3", "https://one.example/new", doi = "10.1234/new")
        val novel = source("S4", "https://other.example/new", doi = "10.1234/other")
        val ranked = ResearchSourceDiversity.prioritize(listOf(duplicate, samePublisher, novel), listOf(observed))
        assertEquals(listOf(novel, samePublisher, duplicate), ranked)
        assertEquals(3, ranked.toSet().size)
    }

    @Test fun questionRankingPrefersMissingRelevantEvidenceAndRetainsAllLeads() {
        val known = source("S1", "https://one.example/a", doi = "10.1234/original")
        val duplicate = source("S2", "https://mirror.example/a", doi = "10.1234/original").copy(title = "Rainfall soil growth")
        val unrelated = source("S3", "https://other.example/a").copy(title = "Financial market prices", passage = "", status = "Discovered", retrievalQuality = "LEAD")
        val gap = source("S4", "https://new.example/a").copy(title = "Rainfall soil growth", passage = "", status = "Discovered", retrievalQuality = "LEAD", publicationType = "original research")
        val ranked = ResearchSourceDiversity.prioritizeForQuestions(
            listOf(duplicate, unrelated, gap),
            listOf(known),
            listOf(ResearchQuestion("Q1", "Rainfall soil growth")),
            setOf("Q1"),
            true,
            "Research rainfall",
            IntelligenceEffort.PRO,
            2026
        )
        assertEquals(gap, ranked.first())
        assertEquals(setOf(duplicate, unrelated, gap), ranked.toSet())
        assertEquals(duplicate, ranked.last())
    }

    @Test fun deeperRankingGivesUnansweredQuestionsAnEarlyReadWithoutPromotingRetractedLeads() {
        val questions = listOf(ResearchQuestion("Q1", "Device request limits"), ResearchQuestion("Q2", "Device restart recovery"))
        val first = ResearchSource("S1", "https://one.example/a", "Device request limits", publicationType = "official documentation")
        val similar = ResearchSource("S2", "https://two.example/b", "Device request limits", publicationType = "official documentation")
        val gap = ResearchSource("S3", "https://three.example/c", "Device restart recovery")
        val retracted = ResearchSource("S4", "https://four.example/d", "Device restart recovery", isRetracted = true)
        val leads = listOf(first, similar, retracted, gap)
        for (effort in IntelligenceEffort.entries.take(6)) {
            val order = ResearchSourceDiversity.prioritizeForQuestions(
                leads,
                emptyList(),
                questions,
                setOf("Q1", "Q2"),
                true,
                "Compare device behavior",
                effort,
                2026
            )
            val deep = effort == IntelligenceEffort.DEEP || effort.isProOrUltra
            assertEquals(if (deep) listOf(first, gap, similar, retracted) else listOf(first, similar, gap, retracted), order)
            assertEquals(0, order.readableWorkCount())
        }
    }

    @Test fun fiveLevelsUseMetadataBeforeDeeperCaptureAnalysis() {
        val unrelated = source("S1", "https://one.example/a", "The report documents market prices and financial transactions.")
        val relevant = source("S2", "https://two.example/b", "Rainfall soil growth was measured across independent experimental plots.")
        val questions = listOf(ResearchQuestion("Q1", "Rainfall soil growth"))
        for (effort in IntelligenceEffort.entries.take(6)) {
            val ranked = ResearchSourceDiversity.prioritizeForQuestions(
                listOf(unrelated, relevant),
                emptyList(),
                questions,
                setOf("Q1"),
                false,
                "Investigate rainfall",
                effort,
                2026
            )
            val expected = if (effort == IntelligenceEffort.INSTANT || effort == IntelligenceEffort.FAST) unrelated else relevant
            assertEquals(effort.name, expected, ranked.first())
            assertEquals(2, ranked.size)
        }
    }

    @Test fun lightlyEditedSyndicationRanksBelowDistinctCapturedEvidence() {
        val original = source("S1", "https://one.example/original")
        val mirror = source("S2", "https://mirror.example/copy", article.replaceFirst("experimental", "experimental revised"))
        val distinct = source(
            "S3",
            "https://other.example/study",
            "Rainfall soil growth was assessed through independent watershed measurements. Researchers measured nutrient transport across slopes and observed seasonal differences in root development. The report describes sampling limitations and provides separate estimates for dry and wet locations."
        )
        val ranked = ResearchSourceDiversity.prioritizeForQuestions(
            listOf(mirror, distinct),
            listOf(original),
            listOf(ResearchQuestion("Q1", "Rainfall soil growth")),
            setOf("Q1"),
            false,
            "Investigate rainfall",
            IntelligenceEffort.PRO,
            2026
        )
        assertEquals(listOf(distinct, mirror), ranked)
    }

    @Test fun changedTopicalNumbersRemainEligibleDespiteSyndication() {
        val originalText = "Rainfall increased soil growth by 60 percent across the experimental plots. " + article
        val original = source("S1", "https://one.example/original", originalText, "10.1234/study")
        val mirror = source("S2", "https://mirror.example/copy", originalText, "10.1234/study")
        val corrected = source("S3", "https://one.example/corrected", originalText.replace("60 percent", "80 percent"), "10.1234/study")
        val ranked = ResearchSourceDiversity.prioritizeForQuestions(
            listOf(mirror, corrected),
            listOf(original),
            listOf(ResearchQuestion("Q1", "Rainfall soil growth")),
            setOf("Q1"),
            false,
            "Investigate rainfall",
            IntelligenceEffort.PRO,
            2026
        )
        assertEquals(listOf(corrected, mirror), ranked)
    }

    @Test fun urlKeywordsAndUnrelatedNoveltyDoNotOutrankTopicalEvidence() {
        val misleading = source("S1", "https://one.example/rainfall-soil-growth", "")
            .copy(title = "Financial market prices", status = "Discovered", retrievalQuality = "LEAD")
        val topical = source("S2", "https://two.example/report", "")
            .copy(title = "Rainfall soil growth", status = "Discovered", retrievalQuality = "LEAD")
        val unrelated = source("S3", "https://three.example/report", "")
            .copy(title = "Astronomy telescope discoveries", status = "Discovered", retrievalQuality = "LEAD")
        val candidates = listOf(misleading, unrelated, topical)
        for (effort in IntelligenceEffort.entries.take(6)) {
            val ranked = ResearchSourceDiversity.prioritizeForQuestions(
                candidates,
                emptyList(),
                listOf(ResearchQuestion("Q1", "Rainfall soil growth")),
                setOf("Q1"),
                false,
                "Investigate rainfall",
                effort,
                2026
            )
            assertEquals(listOf(topical, misleading, unrelated), ranked)
        }
    }

    @Test fun historicalRankingUsesRequestedYearAndLegacyOrderingIsPreserved() {
        val older = source("S1", "https://one.example/a").copy(publicationYear = 1890)
        val recent = source("S2", "https://two.example/b").copy(publicationYear = 2025)
        val questions = listOf(ResearchQuestion("Q1", "Field observations"))
        val candidates = listOf(recent, older)
        assertEquals(older, ResearchSourceDiversity.prioritizeForQuestions(candidates, emptyList(), questions, emptySet(), false, "History in 1890", IntelligenceEffort.DEEP, 2026).first())
        assertEquals(candidates, ResearchSourceDiversity.prioritizeForQuestions(candidates, emptyList(), questions, emptySet(), false, "History", null, 2026))
    }

    @Test fun urlUsedAsMissingTitleDoesNotSupplyTopicalEvidence() {
        val url = "https://one.example/rainfall-soil-growth"
        val fallback = source("S1", url, "").copy(title = url, status = "Discovered", retrievalQuality = "LEAD")
        val topical = source("S2", "https://two.example/report", "")
            .copy(title = "Rainfall soil growth", status = "Discovered", retrievalQuality = "LEAD")
        val neutral = source("S3", "https://three.example/report", "")
            .copy(title = "General observations", status = "Discovered", retrievalQuality = "LEAD")
        for (effort in IntelligenceEffort.entries.take(6)) {
            val ranked = ResearchSourceDiversity.prioritizeForQuestions(
                listOf(fallback, neutral, topical),
                emptyList(),
                listOf(ResearchQuestion("Q1", "Rainfall soil growth")),
                setOf("Q1"),
                false,
                "Investigate rainfall",
                effort,
                2026
            )
            assertEquals(topical, ranked.first())
            assertEquals(listOf(fallback, neutral), ranked.drop(1))
        }
    }

    @Test fun headlineReorderingIsDeprioritizedButANumericalRevisionRemainsEligible() {
        val prior = source("A", "https://first.example/soil").copy(title = "Rainfall increased soil growth by 30 percent across monitored sites")
        val reprint = ResearchSource("B", "https://second.example/soil", "Across monitored sites rainfall increased soil growth by 30 percent")
        val update = ResearchSource("C", "https://third.example/soil", prior.title.replace("30", "35"))
        val ranked = ResearchSourceDiversity.prioritizeForQuestions(
            listOf(reprint, update),
            listOf(prior),
            listOf(ResearchQuestion("Q1", "Rainfall soil growth")),
            setOf("Q1"),
            false,
            "Rainfall soil growth",
            IntelligenceEffort.PRO
        )
        assertEquals(listOf(update, reprint), ranked)
    }

    @Test fun queryAdmissionDeduplicatesAcrossCasingAndWhitespaceBeforeLimiting() {
        val proposals = listOf("  DEVICE   limits ", "new evidence", "NEW  evidence", "other evidence")
        assertEquals(
            listOf("new evidence", "other evidence"),
            unusedResearchQueries(proposals, listOf("device limits"), 2)
        )
    }

    @Test fun gapRecoveryPrioritizesMissingQuestionsAndDoesNotRepeatQueries() {
        val questions = listOf(ResearchQuestion("Q1", "Rainfall effects"), ResearchQuestion("Q2", "Soil composition"))
        val conflict = ResearchClaim("Claim", "S1", "Quote", verdict = "Contradicted", questionId = "Q2", exactQuoteVerified = true)
        val previous = listOf("soil composition contradictory evidence")
        val queries = researchGapQueries(questions, setOf("Q2"), listOf(conflict), previous)
        assertEquals("Soil composition primary sources", queries.first())
        assertEquals(2, queries.size)
        assertTrue(researchGapQueries(emptyList(), emptySet(), emptyList(), emptyList()).isEmpty())
    }

    @Test fun changingAnImmutableCaptureRecomputesSyndicationWithoutChangingTheOriginal() {
        val original = source("S1", "https://one.example/a")
        val mirror = source("S2", "https://two.example/b")
        repeat(3) { assertEquals(1, ResearchSourceDiversity.observe(listOf(original, mirror)).distinctEvidenceCount) }
        val changed = mirror.copy(passage = article.replace("compared each experimental plot", "did not compare the experimental plots"))
        assertEquals(2, ResearchSourceDiversity.observe(listOf(original, changed)).distinctEvidenceCount)
        assertEquals(1, ResearchSourceDiversity.observe(listOf(original, mirror)).distinctEvidenceCount)
        assertFalse(original.diversityTextIdentity == changed.diversityTextIdentity)
    }

    @Test fun doiPmidAndPmcAliasesJoinTransitivelyWithoutDiscardingCorrectedCaptures() {
        val doi = source("S1", "https://doi.org/10.1234/study", article, "10.1234/study")
        val publisher = source("S2", "https://publisher.example/study", article + " Corrected table.", "10.1234/study").copy(pmid = "67890")
        val pubmed = source("S3", "https://pubmed.ncbi.nlm.nih.gov/67890/", article + " Registry abstract.").copy(pmid = "67890", pmcid = "PMC12345")
        val pmc = source("S4", "https://pmc.ncbi.nlm.nih.gov/articles/PMC12345/", article + " Archived article.").copy(pmcid = "PMC12345")
        val mirror = source("S5", "https://mirror.example/study", article + " Mirror snapshot.").copy(canonicalUrl = publisher.canonicalUrl)
        val sources = listOf(doi, publisher, pubmed, pmc, mirror)
        val capturedVersions = sources.map(::capturedResearchVersion)

        val observation = ResearchSourceDiversity.observe(sources)

        assertEquals(1, observation.distinctEvidenceCount)
        assertEquals(5, observation.captureCount)
        assertEquals(sources.map { it.id }.toSet(), observation.groups.single().sourceIds.toSet())
        assertEquals(capturedVersions, sources.map(::capturedResearchVersion))
        assertEquals(5, capturedVersions.distinct().size)
    }
}
