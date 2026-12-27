package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.accounting.ModelInvocation
import dev.chungjungsoo.gptmobile.data.agent.tool.webPublisherDomain
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEventStatus
import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceReviewTest {
    private val first = "https://news.example.org/report"
    private val second = "https://press.example.com/analysis"
    private val passage = "The city received 20 new electric buses."
    private fun event(
        result: String,
        tool: String = "web_search",
        run: String = "one",
        arguments: String = "{}",
        failed: Boolean = false
    ) = ToolEvent(
        eventId = tool,
        runId = run,
        sequence = if (tool == "web_search") 0 else 1,
        callId = "call",
        connectionUidSnapshot = null,
        connectionNameSnapshot = null,
        toolName = tool,
        modelToolName = tool,
        arguments = arguments,
        result = result,
        resultType = null,
        status = if (failed) ToolEventStatus.FAILED else ToolEventStatus.COMPLETED,
        completedAt = 1000L
    )

    private fun delivery(transport: String, hash: String = researchHash("20 new electric buses")): ModelInvocation {
        val receipt = """{"search_source_delivery":{"attempts":[{"transport":"$transport","sources":[{
            "citation_id":"S1","source_id":"${researchHash(first)}","state":"MATCHED_COMPLETE_RECORD",
            "content_sha256":"${researchHash(passage)}","supporting_passages_delivered":true,
            "spans":[{"start":18,"end":39,"sha256":"$hash"}]
        }]}]}}"""
        return ModelInvocation("inv", "one", "turn", "provider", "model", "answer", 0, 0, usageEvidenceJson = receipt)
    }

    @Test fun independentPublisherDomainsUsePrivateAndCountrySuffixes() {
        assertEquals("example.co.nz", webPublisherDomain("uk.news.example.co.nz"))
        assertEquals("a.github.io", webPublisherDomain("a.github.io"))
        assertEquals("b.github.io", webPublisherDomain("b.github.io"))
    }

    @Test fun distinctCountsPerRunSeparateDiscoveriesFailuresAndDisplayedCitations() {
        val search = event(
            """{"metrics":{"foundCount":7,"filteredCount":2},"results":[{"url":"$first","engine":"Alpha"}],
            "pages":{"results":[{"url":"$first","status":"completed","content":"$passage"},{"url":"$second","status":"failed","content":"sensitive failure detail"}]}}"""
        )
        val other = event("""{"results":[{"url":"$second","snippet":"Other report"}]}""", run = "two")
        val review = SourceReviewInput(first, listOf(search, search, other), listOf(delivery("REQUEST_BODY_SENT"))).collectReview()
        assertEquals(2, review.runs.size)
        val a = review.runs.first()
        assertEquals(listOf(7, 2, 1, 1, 1), listOf(a.found, a.filtered, a.opened, a.sent, a.cited))
        val b = review.runs.last()
        assertEquals(listOf(null, null, 0, null, 0), listOf(b.found, b.filtered, b.opened, b.sent, b.cited))
        assertEquals("20 new electric buses", a.records.first().passage)
        assertTrue(a.records.first().exactSpan)
        assertNotNull(a.records.last().failure)
        assertFalse(review.export(false).contains("sensitive failure detail"))
        assertEquals(2, Json.parseToJsonElement(review.projectJson()).jsonObject.getValue("runs").jsonArray.size)
    }

    @Test fun unverifiedTransmissionAndChangedPassagesCannotClaimAnExactMatch() {
        val page = event(passage, "read_url", arguments = """{"url":"$first","documentPageStart":8}""")
        val unverified = SourceReviewInput("[S1]", listOf(page), listOf(delivery("TRANSMISSION_UNVERIFIED"))).collectReview().records.single()
        assertFalse(unverified.sent)
        assertFalse(unverified.exactSpan)
        assertFalse(unverified.cited)
        assertEquals("$first#page=8", unverified.inspectionUrl)
        val mismatched = SourceReviewInput("[S1]", listOf(page), listOf(delivery("REQUEST_BODY_SENT", "invalid"))).collectReview().records.single()
        assertTrue(mismatched.sent)
        assertTrue(mismatched.cited)
        assertFalse(mismatched.exactSpan)
        assertEquals(passage, mismatched.passage)
    }

    @Test fun syndicationAndSimilarReportsExpandButAreNotIndependentDisagreements() {
        val search = event(
            """{"results":[{"url":"$first","snippet":"$passage","similarSources":[{"url":"$second","duplicateReason":"similar_content","snippet":"${passage.replace("20", "30")}"}]},
            {"url":"https://another.net/replica","syndicatedFrom":"$first","snippet":"$passage"}]}"""
        )
        val review = SourceReviewInput("", listOf(search), emptyList()).collectReview()
        assertEquals(3, review.groups.getValue("example.org").size)
        assertNull(review.difference)
        assertTrue(review.export(true).contains("Similar content"))
    }

    @Test fun managedMetadataComparisonAndChangesUseTheCorrectCapture() {
        val crawl = event(
            """{"results":[{"url":"$first","content":"$passage","retrievedAt":2000,
            "citationMetadata":{"foundBy":["Alpha"],"providerRanks":{"Alpha":3},"publishedDate":"2026-02-28"}},
            {"url":"$second","content":"${passage.replace("20", "30")}","publishedDate":"2026-02-30"}]}""",
            "crawler"
        )
        val review = SourceReviewInput("", listOf(crawl), emptyList()).collectReview()
        val difference = requireNotNull(review.difference)
        assertEquals("Alpha #3", difference.left.providers)
        assertEquals("2026-02-28", difference.left.published)
        assertNull(difference.right.published)
        val prior = difference.left
        assertNull(passageChanges(prior, difference.right))
        assertNull(passageChanges(prior, prior.copy(retrieved = 1000)))
        assertEquals(emptyList<String>(), passageChanges(prior, prior.copy(retrieved = 3000, passage = "  $passage   "))?.added)
        val changed = passageChanges(prior, prior.copy(retrieved = 3000, passage = difference.right.passage))
        assertEquals(listOf(passage), changed?.removed)
        assertEquals(listOf(difference.right.passage), changed?.added)
    }

    @Test fun exportEscapesFormulasAndOmitsRawErrorsAndSignedUrls() {
        val search = event("""{"results":[{"url":"$first","title":"=1+2","snippet":"a|b <tag>"},{"url":"$second?token=private"}]}""")
        val failure = event("secret failure text", "read_url", failed = true)
        val review = SourceReviewInput("", listOf(search, failure), emptyList()).collectReview()
        assertTrue(review.export(false).contains("'=1+2"))
        assertTrue(review.export(true).contains("a\\|b &lt;tag&gt;"))
        assertTrue(review.export(false).contains("Page access failed"))
        assertFalse(review.projectJson().contains("secret failure"))
        assertFalse(review.projectJson().contains("token=private"))
        assertNull(sourceReviewInput("", listOf(event("local", "search_files")), emptyList()))
    }
}
