package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchEvidenceContractTest {
    @Test fun sameUrlUpgradesToPageAndSyndicatedPagesDoNotCorroborate() {
        val preview = source("https://a.example.org/item", "Original preview.")
        val page = JsonObject(preview + ("pageText" to JsonPrimitive("Orion report. ".repeat(10))))
        val copy = JsonObject(page + ("url" to JsonPrimitive("https://other.example.net/item")))
        assertEquals(listOf(page), SearchEvidenceContract.distinctEvidence("Orion", listOf(preview, page, copy)))
    }

    @Test fun titleOnlyPublisherResultsCannotEstablishPageEvidence() {
        val sources = (1..10).map { source("https://apnews.com/$it") }
        val contract = contract(IntelligenceEffort.PRO, "Is Orion Example dead?", sources)
        val result = contract.assess(sources)
        assertEquals(1, result.publisherCount)
        assertEquals(10, result.titleOnlySources)
        assertEquals(0, result.pagesRead)
        assertTrue(result.unresolvedReasons.contains("PAGE_EVIDENCE_MISSING"))
        assertTrue(contract.shouldSeekCorroboration(sources))
        assertEquals("NOT_ESTABLISHED_BY_ACQUISITION", result.factualVerification)
    }

    @Test fun proInspectsMaterialClaimsEvenWhenOnePreviewLooksDecisive() {
        val sources = listOf(source("https://apnews.com/one", "Orion Example has died at age 71, according to his family."))
        for (effort in IntelligenceEffort.entries) {
            val contract = contract(effort, "Is Orion Example dead?", sources)
            assertEquals(effort.title, effort != IntelligenceEffort.PRO, contract.acquisitionReady(sources))
            assertEquals(effort.title, effort == IntelligenceEffort.PRO, contract.shouldSeekCorroboration(sources))
        }
    }

    @Test fun broadDeepAndProTasksRequireMoreReadPassagesWithoutVerificationKeyword() {
        val sources = listOf(source("https://example.org/one", "Preview of a complex comparison."))
        assertEquals(2, contract(IntelligenceEffort.BALANCED, "Search the web and compare battery technologies", sources).minimumPageReads)
        assertEquals(2, contract(IntelligenceEffort.DEEP, "Search the web and compare battery technologies", sources).minimumPageReads)
        assertEquals(3, contract(IntelligenceEffort.PRO, "Search the web and compare battery technologies", sources).minimumPageReads)
    }

    @Test fun samePublisherSubdomainsAndDeclaredSyndicationShareAnOriginGroup() {
        val sources = listOf(
            source("https://news.example.co.uk/one"),
            source("https://www.example.co.uk/two"),
            JsonObject(source("https://republisher.test/three") + ("originalUrl" to JsonPrimitive("https://news.example.co.uk/one")))
        )
        assertEquals(1, contract(IntelligenceEffort.PRO, "Verify current reports with independent sources", sources).assess(sources).publisherCount)
    }

    @Test fun identicalWireCopiesCannotCorroborateEachOther() {
        val snippet = "Orion Example has died at seventy one according to a statement released by his family on Tuesday morning."
        val sources = listOf(source("https://apnews.com/a", snippet), source("https://second.example/a", snippet))
        val contract = contract(IntelligenceEffort.PRO, "Is Orion Example dead?", sources)
        assertEquals(1, SearchEvidenceContract.distinctEvidence(contract.task, sources).size)
        assertTrue(contract.shouldSeekCorroboration(sources))
        assertFalse(contract.acquisitionReady(sources))
    }

    @Test fun pageConflictsRemainUnresolvedAfterSuccessfulReads() {
        val sources = listOf(
            source("https://apnews.com/one", page = "Orion Example has died at age 71."),
            source("https://reuters.com/two", page = "Orion Example is alive and denied the false death report.")
        )
        val result = contract(IntelligenceEffort.PRO, "Is Orion Example dead?", sources).assess(sources, attemptedReads = 2)
        assertEquals(2, result.pagesRead)
        assertEquals("SOURCE_GAPS", result.evidenceStatus)
        assertTrue(result.unresolvedReasons.contains("SOURCE_CONFLICT_UNRESOLVED"))
    }

    @Test fun exhaustedPhysicalAllowanceDoesNotReduceEvidenceRequirementsToSuccess() {
        val sources = listOf(source("https://example.org/one", page = "One acquired passage."))
        val policy = AdaptiveWebSearch(IntelligenceEffort.PRO, 2, 1, 4, 1_000)
        val contract = SearchEvidenceContract.resolve("Search the web and compare battery technologies", policy, sources)
        assertEquals(1, contract.pageLimit)
        assertEquals(3, contract.minimumPageReads)
        assertEquals("SOURCE_GAPS", contract.assess(sources, 1, stopReason = "PAGE_LIMIT_REACHED").evidenceStatus)
    }

    @Test fun effectiveRunCeilingsAccumulateFollowupsAndNeverUnderstatePhysicalAttempts() {
        val policy = AdaptiveWebSearch(IntelligenceEffort.PRO, 8, 4, 8, 1_000)
        policy.plannedEngines(3)
        repeat(3) { assertTrue(policy.reserveSearch()) }
        policy.plannedEngines(2)
        repeat(2) { assertTrue(policy.reserveSearch()) }
        assertEquals(5, policy.receipt().effectiveEngineLimit)
        assertTrue(policy.reserveSearch()) // A native child retry spends the same physical allowance.
        assertEquals(6, policy.receipt().effectiveEngineLimit)
        policy.plannedEngines(0)
        policy.plannedPages(2)
        repeat(2) { assertTrue(policy.reservePage()) }
        policy.plannedPages(1)
        assertTrue(policy.reservePage())
        policy.plannedPages(0)
        assertEquals(3, policy.receipt().effectivePageLimit)
        policy.plannedEngines(8)
        policy.plannedPages(4)
        assertEquals(8, policy.receipt().effectiveEngineLimit)
        assertEquals(4, policy.receipt().effectivePageLimit)
    }

    private fun contract(effort: IntelligenceEffort, task: String, sources: List<JsonObject>) =
        SearchEvidenceContract.resolve(task, AdaptiveWebSearch.forEffort(effort), sources)

    private fun source(url: String, snippet: String = "", page: String = "") = buildJsonObject {
        put("url", url)
        put("title", "Orion Example report")
        put("snippet", snippet)
        if (page.isNotEmpty()) put("pageText", page)
    }
}
