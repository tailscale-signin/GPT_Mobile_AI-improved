package dev.chungjungsoo.gptmobile.presentation.common

import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringBinding
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringJob
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringRequest
import dev.chungjungsoo.gptmobile.data.github.GatewayJobSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayHistoryQueryTest {
    private val request = GatewayEngineeringRequest("group/mobile", "dev", "main", "Verify São Miguel", "engine", chatId = 5, requestId = "request-71")
    private val job = GatewayEngineeringJob("job-12", "group/mobile", "staging", state = "COMPLETED", revision = 7, createdAt = 1.0, deadline = 10.0, message = "private-transcript", pr = 2651, headSha = "abc1234")
    private val saved = GatewayEngineeringBinding("profile", "https://private-host", request, job)
    private val summary = GatewayJobSummary("job-12", "engineering", title = "Repair [tests]", repository = "group/mobile", workingBranch = "staging", sourceSha = "abc1234", state = "COMPLETED", acceptedAt = 1.0)

    @Test fun termsMatchAcrossFieldsOfOneJobOnly() {
        val other = summary.copy(jobId = "job-13", state = "FAILED", workingBranch = "other")
        val rows = listOf(other, summary)
        assertEquals(listOf(summary), GatewayHistoryQuery("  MOBILE  staging\t[tests] ").catalog(rows) { it })
        assertTrue(GatewayHistoryQuery("failed staging").catalog(rows) { it }.isEmpty())
        assertTrue(GatewayHistoryQuery(".*").catalog(rows) { it }.isEmpty())
    }

    @Test fun searchesLoadedCatalogBeforeGroupingWithoutRetainingPriorRows() {
        val query = GatewayHistoryQuery("abc1234 completed")
        val first = List(250) { summary.copy(jobId = "old-$it", sourceSha = null) }
        assertTrue(query.catalog(first) { it }.isEmpty())
        val newer = summary.copy(jobId = "job-14")
        val extended = first + listOf(newer, summary)
        assertEquals(listOf(newer, summary), query.catalog(extended) { it })
        assertTrue(query.catalog(first) { it }.isEmpty())
        assertSame(extended, GatewayHistoryQuery("  ").catalog(extended) { it })
    }

    @Test fun originalRequestCannotCrossRestoredChatBoundary() {
        val restored = saved.copy(localChatId = 41)
        val query = GatewayHistoryQuery("SÃO\u00a0miguel #2651  AbC123")
        assertEquals(listOf(restored), query.conversation(listOf(saved, restored), 41))
        assertTrue(query.conversation(listOf(restored), 5).isEmpty())
        assertEquals(listOf(saved), GatewayHistoryQuery("").conversation(listOf(saved, restored), 5))
    }

    @Test fun pendingJobsAndDeepPagesAreSearchableWithoutOpeningAWorkspace() {
        val pending = saved.copy(job = null)
        val older = saved.copy(request = request.copy(requestId = "request-80", objective = "Review export"))
        val history = List(55) { saved.copy(request = request.copy(requestId = "other-$it")) } + listOf(older, pending)
        assertSame(older, GatewayHistoryQuery("export job-12").conversation(history, 5).single())
        assertSame(pending, GatewayHistoryQuery("request-71 engine").conversation(history, 5).single())
    }

    @Test fun endpointTranscriptAndExternalIdentifiersAreExcluded() {
        for (query in listOf("private-host", "private-transcript", "private-conversation")) {
            assertTrue(GatewayHistoryQuery(query).conversation(listOf(saved), 5).isEmpty())
            assertTrue(GatewayHistoryQuery(query).catalog(listOf(summary.copy(conversationId = "private-conversation"))) { it }.isEmpty())
        }
    }
}
