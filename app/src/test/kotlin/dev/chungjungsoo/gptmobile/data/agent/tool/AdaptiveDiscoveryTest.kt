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
}
