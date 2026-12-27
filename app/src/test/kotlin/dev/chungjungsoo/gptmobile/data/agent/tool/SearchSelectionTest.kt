package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.model.SearchResultOrder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchSelectionTest {
    private fun candidate(id: String, host: String = "first.example", owner: Int = 0, date: String? = null, snippet: String = "") = requireNotNull(
        SearchCandidate.create(
            buildJsonObject {
                put("title", id)
                put("url", "https://$host/$id")
                put("snippet", snippet)
                date?.let { put("publishedDate", it) }
            },
            "source-$owner",
            owner,
            "engine-$owner",
            1
        )
    )

    private fun merge(order: SearchResultOrder, vararg rows: SearchCandidate, total: Int = 100, perEngine: Int = 10): SearchMergeResult =
        SearchResultMerger.merge(rows.groupBy { it.ownerIndex }.toSortedMap().values.toList(), perEngine, 100, SearchMergePolicy(totalResultLimit = total, resultOrder = order))

    private fun titles(result: SearchMergeResult) = result.sources.map { (it.getValue("title") as JsonPrimitive).content }

    @Test fun mixedSitesPreserveStableTiesAndStillFillTheRequestedSlots() {
        val result = merge(SearchResultOrder.VARIED_HOSTS, candidate("a"), candidate("b", "www.first.example"), candidate("c", "second.example"), candidate("d", "third.example"))
        assertEquals(listOf("a", "c", "d", "b"), titles(result))
        assertEquals(4, result.retainedSources.size)
    }

    @Test fun discardedEngineResultsDoNotConsumeHostDiversitySlots() {
        val result = merge(
            SearchResultOrder.VARIED_HOSTS,
            candidate("first"),
            candidate("discarded", "second.example"),
            candidate("repeat", owner = 1),
            candidate("distinct", "second.example", owner = 1),
            perEngine = 1
        )
        assertEquals(listOf("first", "distinct"), titles(result))
        assertEquals(mapOf(0 to 1, 1 to 1), result.contributions)
    }

    @Test fun duplicateMetadataIsAvailableBeforeRankingAndTrimming() {
        for (order in listOf(SearchResultOrder.NEWEST, SearchResultOrder.PASSAGES)) {
            val result = merge(
                order,
                candidate("older", date = "2025-02-15"),
                candidate("shared", owner = 1),
                candidate("shared", date = "2026-03-21", snippet = "Relevant passage"),
                total = 1,
                perEngine = 1
            )
            assertEquals(listOf("shared"), titles(result))
            assertEquals(mapOf(1 to 1), result.contributions)
            assertEquals(JsonPrimitive("2026-03-21"), result.sources.single()["publishedDate"])
            assertEquals(JsonPrimitive("Relevant passage"), result.sources.single()["snippet"])
        }
    }

    @Test fun publicationDatesUseOffsetsAndKeepUnknownDatesInOriginalOrder() {
        val result = merge(
            SearchResultOrder.NEWEST,
            candidate("no-date"),
            candidate("invalid", date = "2026-02-30"),
            candidate("earlier", date = "2026-08-03T01:00:00+02:00"),
            candidate("later", date = "2026-08-03"),
            candidate("same", date = "2026-08-03T00:00:00Z")
        )
        assertEquals(listOf("later", "same", "earlier", "no-date", "invalid"), titles(result))
    }

    @Test fun aShortPassageOutranksALinkWhenRequested() {
        val result = merge(SearchResultOrder.PASSAGES, candidate("empty", snippet = "   "), candidate("useful", snippet = "Current status"), total = 1)
        assertEquals(listOf("useful"), titles(result))
        assertEquals(2, result.retainedSources.size)
    }

    @Test fun capNeverLiftsPerEngineLimitsAndDoesNotLoseAttribution() {
        for (mode in SearchResultOrder.entries) {
            val result = merge(
                mode,
                candidate("first", date = "2026-01-01"),
                candidate("repeat", date = "2026-10-01"),
                candidate("other", "example.net", owner = 1, date = "2025-12-01"),
                perEngine = 1,
                total = 2
            )
            assertEquals(mapOf(0 to 1, 1 to 1), result.contributions)
            assertEquals(2, result.sources.size)
            assertTrue(result.sources.all { "engines" in it })
            assertEquals(3, result.retainedSources.size)
        }
    }

    @Test fun defaultsKeepOldOrderingAndALowerRequestedCountWins() {
        val rows = listOf(listOf(candidate("first"), candidate("second", date = "2026-11-01")))
        assertEquals(listOf("first"), titles(SearchResultMerger.merge(rows, 10, 1, SearchMergePolicy(totalResultLimit = 2))))
        for (limit in listOf(0, 101)) assertTrue(runCatching { SearchMergePolicy(totalResultLimit = limit) }.isFailure)
    }

    @Test fun domainMatchingAcceptsRealSubdomainsAndRequiresNavigableLinks() {
        val wanted = listOf("allowed.example")
        assertTrue(matchesSearchDomains("https://DOCS.allowed.example./news", wanted, emptyList()))
        assertFalse(matchesSearchDomains("https://disallowed.example/", wanted, emptyList()))
        assertFalse(matchesSearchDomains("https://name@allowed.example/", wanted, emptyList()))
        assertFalse(matchesSearchDomains("https://allowed.example:99999/news", wanted, emptyList()))
        assertTrue(matchesSearchDomains("https://bücher.example/title", listOf("xn--bcher-kva.example"), emptyList()))
        assertFalse(matchesSearchDomains("https://bücher.example/title", emptyList(), listOf("xn--bcher-kva.example")))
    }
}
