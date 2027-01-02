package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AdaptiveAnswer
import dev.chungjungsoo.gptmobile.data.benchmark.DiscoveryBenchmark
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveDiscoveryTest {
    @Test fun responsivePageRankingRequiresUsefulRecentSamplesAndKeepsAuthorityFirst() {
        var now = 0L
        val performance = ResearchAcquisitionPlan.PagePerformance { now }
        val fast = "https://fast.example/report"
        val slow = "https://slow.example/report"
        fun page(url: String) = buildJsonObject {
            put("url", url)
            put("title", "Ceramic turbine manufacturing")
            put("snippet", "Ceramic turbine manufacturing uses controlled sintering to maintain component strength.")
        }
        val plan = ResearchAcquisitionPlan("ceramic turbine manufacturing", performance = performance)
        performance.observe(fast, 100, true)
        assertEquals(2_000L, performance.expectedMillis(fast))
        performance.observe(fast, 200, true)
        repeat(2) { performance.observe(slow, 3_000, true) }
        assertEquals(listOf(0, 1), plan.order(listOf(page(slow), page(fast)), emptyMap()))
        assertEquals(listOf(1, 0), plan.order(listOf(page(slow), page(fast)), emptyMap(), preferResponsive = true))
        assertEquals(150L, performance.expectedMillis("https://fast.example/another?query=ignored"))
        assertEquals(2_000L, performance.expectedMillis("https://fast.example:8443/report"))
        assertEquals(listOf(0, 1), plan.order(listOf(page("https://standards.gov/report"), page(fast)), emptyMap(), preferResponsive = true))
        repeat(2) { performance.observe("https://failed.example/report", 1, false) }
        assertTrue(performance.expectedMillis("https://failed.example/report") > performance.expectedMillis("https://untried.example/report"))
        now = 300_001L
        assertEquals(2_000L, performance.expectedMillis(fast))
        assertEquals(2_000L, performance.expectedMillis("https://failed.example/report"))
    }

    @Test fun titlesAndFastEmptyExtractionCannotCloseRequestedObjectives() {
        val plan = ResearchAcquisitionPlan("Compare ceramic turbine manufacturing cooling reliability")
        val lead = buildJsonObject {
            put("url", "https://source.example/report")
            put("title", "Ceramic turbine manufacturing cooling reliability")
            put("snippet", "Ceramic turbine manufacturing uses controlled sintering and precision finishing of components.")
            put("pageText", "Menu and navigation. Subscribe to read the rest of this article and explore more coverage.")
        }
        assertFalse(plan.usefulPage(lead))
        assertFalse(plan.coversObjectives(listOf(lead)))
        val page = buildJsonObject {
            put("url", "https://source.example/report")
            put("pageText", "Ceramic turbine manufacturing improves cooling reliability by controlling thermal stress throughout component testing.")
        }
        assertTrue(plan.usefulPage(page))
        assertTrue(plan.coversObjectives(listOf(page)))
    }

    @Test fun measuredLatencyBreaksEvidenceTiesWithoutReplacingRelevance() {
        fun row(url: String, text: String) = buildJsonObject {
            put("url", url)
            put("title", text)
            put("snippet", text)
        }
        val relevant = row("https://slow.example/primary", "Battery recycling safety")
        val equallyRelevant = row("https://quick.example/primary", "Battery recycling safety")
        val unrelated = row("https://fastest.example/other", "Car racing results")
        val order = ResearchAcquisitionPlan("Battery recycling safety").order(listOf(relevant, equallyRelevant, unrelated), emptyMap()) { url ->
            when {
                "slow.example" in url -> 12_000L
                "quick.example" in url -> 200L
                else -> -1_500L
            }
        }
        assertEquals(listOf(1, 0, 2), order)
    }

    @Test fun exactAnswersNeverUseRoundedDivision() {
        assertEquals("0.3", AdaptiveAnswer.calculate("0.1 + 0.2"))
        assertEquals("-2.5", AdaptiveAnswer.calculate("What is -5 ÷ 2?"))
        assertEquals("100000000000000000000", AdaptiveAnswer.calculate("10000000000 * 10000000000"))
        for (input in listOf("1/0", "1/3", "1+2 in binary", "2+2 and save", "2025-01-01")) {
            assertNull(AdaptiveAnswer.calculate(input))
        }
        assertTrue(AdaptiveAnswer.precision("Did it happen?").contains("15–50"))
    }

    @Test fun selectionFitsBytesAndRetainsNegationAfterNavigation() {
        val claim = "Renée Example did not win the 2025 election."
        val text = "Subscribe for updates. ".repeat(120) + claim + " More news follows."
        val selection = PassageSelection("Did Renée Example win?")
        assertEquals(claim, selection.excerpt(text, claim.toByteArray().size))
        assertNull(selection.excerpt(text, claim.toByteArray().size - 1))
    }

    @Test fun graphRetainsConflictingNumbersAndRejectsTitles() {
        fun page(url: String, body: String) = buildJsonObject {
            put("url", url)
            put("title", "Orion study")
            put("pageText", body)
            put("publishedDate", "2026-01-01")
        }
        val graph = ClaimEvidenceGraph("Orion study")
        val sentence = "Orion study enrolled 23 volunteer participants in 2025."
        assertEquals(1, graph.add(listOf(page("https://a.example/x", sentence))))
        assertEquals(0, graph.add(listOf(page("https://b.example/y", sentence), page("https://c.example/z", ""))))
        assertEquals(2, graph.findings.single().support.size)
        assertEquals(1, graph.add(listOf(page("https://d.example/q", sentence.replace("23", "29")))))
        assertEquals(0, graph.add(listOf(page("https://d.example/q", sentence.replace("23", "29")))))
        assertEquals(2, graph.conflicts)
        assertEquals(2, graph.pageFindings)
        val coverage = graph.coverageReceipt()
        assertEquals(2, coverage.candidateClusters)
        assertEquals(2, coverage.clustersWithPage)
        assertEquals(0, coverage.clustersWithMultiplePublishers)
        assertEquals(2, coverage.potentiallyConflictingClusters)
    }

    @Test fun fastPrimaryAvoidsBackupAndSlowOneReleasesResources() = runBlocking {
        assertEquals("ok" to null, raceReads(30, { "ok" }, { error("unnecessary") }) { true })
        var released = false
        val result = raceReads(10, {
            try {
                awaitCancellation()
            } finally {
                released = true
            }
        }, { "supported" }) { it == "supported" }
        assertEquals(null to "supported", result)
        assertTrue(released)
    }

    @Test fun graphExcerptKeepsAdjacentSentencesAndTheirExactBudget() {
        val graph = ClaimEvidenceGraph("Orion study results")
        val url = "https://publisher.example/report"
        val body = "Orion study enrolled 23 volunteer participants in 2025. Orion study found no evidence of harm."
        graph.add(
            listOf(
                buildJsonObject {
                    put("url", url)
                    put("pageText", body)
                }
            )
        )
        val excerpt = graph.excerpt(url, body, body.length)
        assertEquals(body, excerpt)
        assertFalse(excerpt.orEmpty().contains("[…]"))
        assertTrue(graph.excerpt(url, body, body.length - 1).orEmpty().length < body.length)
    }

    @Test fun weakHedgeCannotCancelUsefulPrimary() = runBlocking {
        val pair = raceReads(5, {
            delay(40)
            "complete"
        }, { "title" }) { it == "complete" }
        assertEquals("complete" to "title", pair)
    }

    @Test fun freshnessAndSourceDirectivesLimitReuse() {
        assertFalse(AuthoritativeSearchEvidence.cacheable(listOf(buildJsonObject { put("Cache-Control", "no-store") })))
        val privateCapture = buildJsonObject { put("pageCapture", buildJsonObject { put("httpCache", buildJsonObject { put("noStore", true) }) }) }
        assertFalse(AuthoritativeSearchEvidence.cacheable(listOf(privateCapture)))
        assertEquals(15_000L, AuthoritativeSearchEvidence.freshnessMillis("live news and prices"))
        assertEquals(0L, AuthoritativeSearchEvidence.freshnessMillis("latest GitHub branch"))
        assertEquals(15_000L, AuthoritativeSearchEvidence.freshnessMillis("live price"))
    }

    @Test fun pairedGateRejectsFasterErrorsAndLongerRepetition() {
        val row = DiscoveryBenchmark.Observation("q1", "lookup", false, false, 500, 250, false, true, true, 20, 100, listOf("a"), setOf("a", "b"), setOf("a", "b"))
        fun accepts(next: DiscoveryBenchmark.Observation, pro: Boolean) = runCatching {
            DiscoveryBenchmark.requireImprovement(listOf(row), listOf(next), pro)
        }.isSuccess
        assertFalse(accepts(row.copy(elapsedMillis = 400, correct = false), false))
        assertFalse(accepts(row.copy(words = 40, claims = listOf("a", "a")), true))
        assertFalse(accepts(row.copy(claims = listOf("a", "fake")), true))
        assertTrue(accepts(row.copy(claims = listOf("a", "b")), true))
        assertTrue(accepts(row.copy(elapsedMillis = 400), false))
        val data = (1..100).map { row.copy(elapsedMillis = 500L + it) }
        assertEquals(DiscoveryBenchmark.Percentiles(550, 590, 595), DiscoveryBenchmark.summarize(data).values.single().latency)
    }

    @Test fun fastEmptyResultStartsBackupWithoutWaitingForStagger() = runBlocking {
        assertEquals("empty" to "ok", raceReads(5000, { "empty" }, { "ok" }) { it == "ok" })
    }

    @Test fun navigationCannotHideTheFirstBodySentence() {
        val claim = "Orion Example did not win the election in 2025."
        val page = "Menu\nSubscribe\nSign in\nPhoto credit: A. Photographer\n" + claim
        assertEquals(claim, PassageSelection("Did Orion Example win?").excerpt(page, 90))
    }

    @Test fun coverageRewardsPagesButNotCopiesOrConflicts() {
        val graph = ClaimEvidenceGraph("Orion study")
        fun source(host: String, field: String, count: Int = 23) = buildJsonObject {
            put("url", "https://$host.example/news")
            put(field, "Orion study enrolled $count volunteer participants in 2025.")
        }
        graph.add(listOf(source("one", "snippet")))
        assertEquals(1, graph.coverage)
        graph.add(listOf(source("two", "snippet")))
        assertEquals(1, graph.coverage)
        graph.add(listOf(source("one", "pageText")))
        assertEquals(2, graph.coverage)
        graph.add(listOf(source("three", "pageText", 29)))
        assertEquals(0, graph.coverage)
        assertTrue(ClaimEvidenceGraph.directions("Did Orion Example die?").size >= 5)
        assertTrue(ClaimEvidenceGraph.directions("Briefly, did Orion Example die?").isEmpty())
    }

    @Test fun proFindsDocumentedHistoryAndLaterFindingsWithinSubjectPassages() {
        val graph = ClaimEvidenceGraph("Orion Example death")
        val url = "https://publisher.example/report"
        val body = "Orion Example died on July 24. He had a history of atrial fibrillation. " +
            "Investigators later ruled the death natural. The report found no evidence of surgical injury."
        graph.add(
            listOf(
                buildJsonObject {
                    put("url", url)
                    put("title", "Orion Example report")
                    put("pageText", body)
                }
            )
        )
        val excerpt = graph.excerpt(url, body, 1000).orEmpty()
        assertTrue(excerpt.contains("atrial fibrillation"))
        assertTrue(excerpt.contains("ruled the death natural"))
        assertTrue(ClaimEvidenceGraph.contextTopics(excerpt).containsAll(setOf("history", "health", "findings", "uncertainty")))
        val directions = ClaimEvidenceGraph.directions("Is Orion Example dead?")
        assertTrue(directions.any { it.contains("history") })
        assertTrue(directions.any { it.contains("investigation") })
        assertTrue(ClaimEvidenceGraph.directions("Briefly, is Orion Example dead?").isEmpty())
    }

    @Test fun translatedCopiesRetainLineageWithoutIncreasingGain() {
        val graph = ClaimEvidenceGraph("Orion study")
        val versions = listOf(
            "The Orion study recruited 23 participants in 2025.",
            "El estudio Orion reclutó 23 participantes en 2025.",
            "L’étude Orion a recruté 23 participants en 2025.",
            "O estudo Orion recrutou 23 participantes em 2025."
        )
        for ((index, text) in versions.withIndex()) {
            graph.add(
                listOf(
                    buildJsonObject {
                        put("url", "https://publisher$index.example/a")
                        put("pageText", text)
                    }
                )
            )
            assertEquals(2, graph.coverage)
        }
        assertEquals(4, graph.findings.single().support.size)
        assertEquals(1, graph.priorities().size)
        assertTrue(ClaimEvidenceGraph.directions("Analyse de l’étude Orion").contains("sources primaires"))
    }

    @Test fun oppositeTrendsAndNegatedExamplesRemainDisputed() {
        for ((before, after) in listOf(
            "from 20 to 30" to "from 30 to 20",
            "by 20 kg" to "by 20 mg",
            "by 20" to "by -20",
            "by 20" to "by approximately 20"
        )) {
            val graph = ClaimEvidenceGraph("Orion production")
            graph.add(
                listOf(before, after).mapIndexed { index, detail ->
                    buildJsonObject {
                        put("url", "https://publisher$index.example/a")
                        put("pageText", "Orion production changed $detail in December.")
                    }
                }
            )
            assertEquals(after, 2, graph.conflicts)
            assertEquals(0, graph.coverage)
        }
    }

    @Test fun earlyDateNeedsTwoDifferentPageAccountsOfTheSameEvent() {
        fun page(host: String, passage: String) = buildJsonObject {
            put("url", "https://$host/news")
            put("title", "Orion Example dies at 71")
            put("pageText", passage)
            put("publishedDate", "2026-02-20")
        }
        val first = page("apnews.com", "Orion Example died on July 24, 2025, according to his family.")
        fun lead(body: String) = AuthoritativeSearchEvidence.provisionalStatus(
            "Did Orion Example die?",
            listOf(first, page("reuters.com", body))
        )
        assertNull(lead("A headline was published by the newsroom this week."))
        assertNull(lead("Orion Example died on July 24, 2025, according to his family."))
        assertNull(lead("Orion Example died on July 25, 2025, a spokesperson reported."))
        assertTrue(requireNotNull(lead("Orion Example died on July 24, 2025, a spokesperson reported.")).contains("died on July 24, 2025."))
        assertFalse(requireNotNull(lead("Orion Example has died, a spokesperson confirmed yesterday.")).contains("2025"))
    }

    @Test fun correctionStaysAttachedAcrossByteLimitsAndBlocksEarlyAnswers() {
        val selection = PassageSelection("Did Orion Example die?")
        val claim = "Orion Example died on July 24, 2025."
        val corrected = "$claim That report was later retracted."
        assertEquals(corrected, selection.excerpt(corrected, corrected.toByteArray().size))
        assertEquals("", selection.excerpt(corrected, claim.toByteArray().size))
        assertEquals(claim, selection.excerpt("Menu | Sign in | Subscribe | $claim", 90))
        val source = buildJsonObject {
            put("url", "https://apnews.com/news")
            put("title", "Orion Example dies at 71")
            put("snippet", corrected)
        }
        assertFalse(AuthoritativeSearchEvidence.sufficient(selection.question, listOf(source)))
    }
}
