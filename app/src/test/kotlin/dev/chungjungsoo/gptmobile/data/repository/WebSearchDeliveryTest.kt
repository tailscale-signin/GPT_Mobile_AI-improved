package dev.chungjungsoo.gptmobile.data.repository

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearch
import dev.chungjungsoo.gptmobile.data.crawl.GatewayCrawlPlan
import dev.chungjungsoo.gptmobile.data.model.WebSearchMode
import dev.chungjungsoo.gptmobile.data.model.WebSearchOptions
import dev.chungjungsoo.gptmobile.data.network.gateway.gatewayExclusiveLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Exercise the real prompt permissions and transport budgets independently of Android rendering. */
class WebSearchDeliveryTest {
    @Test fun allDeliveryPoliciesAcrossEveryEffort() {
        val url = "https://news.example.org/source"
        val cases = listOf(
            Triple("Single", WebSearchOptions(mode = WebSearchMode.SEARCH), "Look up Canadian film history"),
            Triple("Multi", WebSearchOptions(query = "film archives", languageTag = "fr-CA"), "Compare film archives"),
            Triple("Combined", WebSearchOptions(avoidEngines = listOf("old")), "Compare two sources"),
            Triple("GitHub", WebSearchOptions(), "Search my repository for web search"),
            Triple("Research", WebSearchOptions(startDate = "2026-05-01", includeUndated = false), "Research film history"),
            Triple("Gateway", WebSearchOptions(maxCostMicrousd = 0L), "Research Canadian films"),
            Triple("Voice", WebSearchOptions(narrowMobile = true), "Search the web for film news"),
            Triple("Private", WebSearchOptions(mode = WebSearchMode.OFF), "Search the web for personal notes"),
            Triple("Temporary", WebSearchOptions(mode = WebSearchMode.LINKS_ONLY), "Read $url")
        )
        val seen = mutableSetOf<Pair<String, IntelligenceEffort>>()
        for ((index, level) in IntelligenceEffort.entries.withIndex()) {
            for ((route, options, prompt) in cases) {
                val limited = options.limitedBy(mobile = true, metered = false, batterySaver = false)
                val turn = WebTurnBindings.resolve(options.normalized(), prompt, limited)
                val owner = requireNotNull(AdaptiveWebSearch.forEffort(level, turn.search, pagesAllowed = turn.read, rules = turn.rules))
                val slot = if (route == "Voice") minOf(index, 1) else index
                val search = route !in setOf("GitHub", "Private", "Temporary")
                val read = route !in setOf("GitHub", "Private")
                assertEquals(route, search, owner.searchAllowed)
                assertEquals(route, read, owner.pagesAllowed)
                assertEquals(route, listOf(1, 2, 3, 4, 6, 12)[slot], owner.parallelism)
                assertEquals(route, listOf(8, 12, 20, 40, 100, 100)[slot], owner.sources)
                assertEquals(route, if (search) listOf(4, 4, 6, 12, 32, 32)[slot] else 0, (1..40).count { owner.reserveSearch() })
                assertEquals(route, if (read) listOf(2, 4, 5, 12, 100, 100)[slot] else 0, (1..120).count { owner.reservePage() })
                when (route) {
                    "Single" -> assertTrue(turn.rules.forceSearch)
                    "Multi" -> assertEquals("film archives", turn.rules.publicQuery)
                    "Combined" -> assertEquals(listOf("old"), turn.rules.avoid)
                    "Research" -> {
                        assertFalse(turn.rules.acceptsDate(null))
                        assertFalse(turn.rules.acceptsDate("2026-04-30"))
                        assertTrue(turn.rules.acceptsDate("2026-05-01"))
                    }
                    "Gateway" -> {
                        val job = GatewayCrawlPlan.forLevel(level.gatewayExclusiveLevel())
                        assertEquals(listOf(2, 5, 10, 20, 40, 60)[index], job.sources)
                        assertEquals(listOf(4, 10, 20, 50, 100, 100)[index], job.pages)
                        assertTrue(job.bounded(3, 1, 1).workers <= 1)
                        assertTrue(job.negotiated(false).level != "ultra")
                    }
                    "Temporary" -> {
                        assertTrue(turn.rules.acceptsLink(url))
                        assertFalse(turn.rules.acceptsLink("$url?extra=1"))
                        assertFalse(turn.rules.acceptsLink("https://other.example.org/source"))
                    }
                }
                seen += route to level
            }
        }
        assertEquals(54, seen.size)
    }

    @Test fun explicitSearchCanPrepareNeutralQuestionsAndSearchOnlyTurns() {
        val search = WebSearchOptions(mode = WebSearchMode.SEARCH)
        assertTrue(WebTurnBindings.resolve(search, "Toronto film festivals", false).rules.forceSearch)
        val snippets = WebTurnBindings.resolve(WebSearchOptions(), "Do not browse. Search for titles only.", false)
        assertTrue(snippets.rules.forceSearch && snippets.search)
        assertFalse(snippets.read)
        val local = WebTurnBindings.resolve(search, "Search my saved chats for headlines", false)
        assertFalse(local.rules.forceSearch || local.search)
    }

    @Test fun inclusiveLocalDatesReviewedSearchAndOfflineOverride() {
        val options = WebSearchOptions(
            query = "public terms",
            includeDomains = listOf("example.com"),
            startDate = "2026-12-26",
            endDate = "2026-12-26",
            includeUndated = false,
            zoneId = "America/Toronto"
        )
        val turn = WebTurnBindings.resolve(options, "Search the web", false)
        assertTrue(turn.rules.acceptsDate("2026-12-27T04:59:00Z"))
        assertFalse(turn.rules.acceptsDate("2026-12-27T05:00:00Z"))
        assertFalse(turn.rules.acceptsDate("not a date"))
        assertTrue(turn.rules.acceptsLink("https://docs.example.com/x"))
        assertFalse(turn.rules.acceptsLink("https://badexample.com/x"))
        val offline = WebTurnBindings.resolve(options, "Stay offline", false)
        assertFalse(offline.search || offline.read)
        assertEquals(null, offline.rules.publicQuery)
    }
}
