package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchCrawlPlanTest {
    private val task = "Research battery recycling costs methods safety"
    private val sources = listOf(
        row("https://opened.example/one", page = "Battery recycling recovers useful minerals."),
        row("https://primary.example/unopened", snippet = "Battery recycling costs and methods."),
        row("https://primary.example/another", snippet = "Battery recycling safety."),
        row("https://independent.example/other", snippet = "Battery recycling safety and costs.")
    )

    @Test fun missingFacetUsesBoundedAdvertisedCrawlerAndIndependentUnopenedSeeds() {
        val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.ULTRA))
        val contract = SearchEvidenceContract.resolve(task, policy, sources)
        val plan = requireNotNull(ResearchCrawlPlan.create(task, sources, contract, policy, schema(), 20))
        assertEquals(4, plan.pages)
        assertEquals(JsonPrimitive(1), plan.arguments["maxDepth"])
        assertEquals(JsonPrimitive("deep"), plan.arguments["mode"])
        assertEquals(2, plan.seeds.size)
        assertFalse(plan.seeds.any { it.contains("opened.example") })
        assertTrue(plan.objective.contains("safety") || plan.objective.contains("costs"))
    }

    @Test fun schemaAndRemainingCallsCanOnlyReduceTheFrontier() {
        val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.ULTRA))
        val contract = SearchEvidenceContract.resolve(task, policy, sources)
        val plan = requireNotNull(ResearchCrawlPlan.create(task, sources, contract, policy, schema(pages = 3, seeds = 1, query = 70), 3))
        assertEquals(2, plan.pages)
        assertEquals(1, plan.seeds.size)
        assertTrue((plan.arguments["query"] as JsonPrimitive).content.length <= 70)
        assertNull(ResearchCrawlPlan.create(task, sources, contract, policy, schema(depth = 0), 20))
        assertNull(ResearchCrawlPlan.create(task, sources, contract, policy, buildJsonObject {}, 20))
        assertNull(ResearchCrawlPlan.create(task, sources, contract, policy, schema(), 2))
    }

    @Test fun conservationClosedScopeAndLowerEffortNeverStartAutomaticCrawls() {
        for (policy in listOf(
            requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.PRO)),
            requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.ULTRA, pagesAllowed = false)),
            requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.ULTRA, rules = WebTurnRules(conserve = true))),
            requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.ULTRA, rules = WebTurnRules(allowedLinks = setOf("https://primary.example/unopened"))))
        )) {
            assertNull(ResearchCrawlPlan.create(task, sources, SearchEvidenceContract.resolve(task, policy, sources), policy, schema(), 20))
        }
    }

    @Test fun completeEvidenceAndAttemptedPagesDoNotOpenAnotherFrontier() {
        val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.ULTRA))
        val complete = listOf(row("https://opened.example/one", page = "Research battery recycling costs methods safety are documented here."))
        assertNull(ResearchCrawlPlan.create(task, complete, SearchEvidenceContract.resolve(task, policy, complete), policy, schema(), 20))
        val attempted = sources.map { JsonObject(it + ("acquisitionPageAttempted" to JsonPrimitive(true))) }
        assertNull(ResearchCrawlPlan.create(task, attempted, SearchEvidenceContract.resolve(task, policy, attempted), policy, schema(), 20))
    }

    @Test fun failedOriginCannotBeRetriedThroughAnotherUnopenedSeed() {
        val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.ULTRA))
        val failed = sources.mapIndexed { index, row ->
            if (index == 1) JsonObject(row + ("acquisitionPageAttempted" to JsonPrimitive(true))) else row
        }
        val contract = SearchEvidenceContract.resolve(task, policy, failed)
        val plan = requireNotNull(ResearchCrawlPlan.create(task, failed, contract, policy, schema(), 20))
        assertEquals(listOf("https://independent.example/other"), plan.seeds)
        assertNull(ResearchCrawlPlan.create(task, failed.dropLast(1), contract, policy, schema(), 20))
    }

    private fun row(url: String, snippet: String = "", page: String = "") = buildJsonObject {
        put("url", url)
        put("title", "Battery recycling")
        put("snippet", snippet)
        if (page.isNotEmpty()) put("pageText", page)
    }

    private fun schema(pages: Int = 20, depth: Int = 2, seeds: Int = 10, query: Int = 4000) = buildJsonObject {
        put(
            "properties",
            buildJsonObject {
                put("action", buildJsonObject { put("enum", JsonArray(listOf(JsonPrimitive("start")))) })
                put("mode", buildJsonObject { put("enum", JsonArray(listOf(JsonPrimitive("deep")))) })
                put("maxPages", buildJsonObject { put("maximum", pages) })
                put("maxDepth", buildJsonObject { put("maximum", depth) })
                put("seeds", buildJsonObject { put("maxItems", seeds) })
                put("query", buildJsonObject { put("maxLength", query) })
            }
        )
    }
}
