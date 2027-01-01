package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.agent.tool.SearchRoutingPolicy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchPerformanceBookTest {
    private val route = SearchPerformanceBook.key("engine", "fixture")

    @Test fun localConnectivityAndNetworkChangesCannotTrainProviderPerformance() {
        assertFalse(SearchRoutingPolicy.observeForeground("dns_failed", "DNS_FAILED", true))
        assertFalse(SearchRoutingPolicy.observeForeground("unavailable", "NETWORK_DISCONNECTED", true))
        assertFalse(SearchRoutingPolicy.observeForeground("success", null, false))
        assertFalse(SearchRoutingPolicy.observeForeground("timeout", "TIMEOUT", false))
        assertTrue(SearchRoutingPolicy.observeForeground("success", null, true))
        assertTrue(SearchRoutingPolicy.observeForeground("rate_limited", "RATE_LIMITED", false))
        assertTrue(SearchRoutingPolicy.observeForeground("authentication_failed", "AUTH_REQUIRED", false))
    }

    @Test fun unrelatedLongPreviewCannotEarnUsefulEvidenceCredit() {
        val unrelated = buildJsonObject {
            put("title", "Weekend travel guide")
            put("snippet", "A long and readable guide to hiking trails, restaurants and summer holidays with many details.")
        }
        val relevant = buildJsonObject {
            put("title", "Sodium battery cycle life")
            put("snippet", "Measured sodium battery cycle life depends on temperature and charge rate in the laboratory study.")
        }
        assertEquals(25, SearchRoutingPolicy.evidenceQuality("sodium battery cycle life", listOf(unrelated)))
        assertEquals(65, SearchRoutingPolicy.evidenceQuality("sodium battery cycle life", listOf(relevant)))
        assertEquals(25, SearchRoutingPolicy.evidenceQuality("sodium battery cycle life", listOf(JsonObject(relevant + ("snippet" to JsonPrimitive("Too short"))))))
        assertEquals(0, SearchRoutingPolicy.evidenceQuality("sodium battery", emptyList()))
    }

    @Test fun restoredEvidenceKeepsItsPreferenceAndContainsNoRequestMaterial() {
        val book = SearchPerformanceBook { 1_000L }
        val host = requireNotNull(SearchPerformanceBook.host("https://user:secret@EXAMPLE.org/private/path?query=personal#fragment"))
        val key = SearchPerformanceBook.key("page", host, "direct", "wifi")
        repeat(5) { book.record(key, SearchPerformanceOutcome.USEFUL, 400, 95) }
        val encoded = book.snapshot().toString()
        listOf("example", "private", "personal", "user", "secret").forEach { assertFalse(encoded.contains(it)) }
        val restored = SearchPerformanceBook { 1_000L }
        restored.restore(Json.parseToJsonElement(encoded) as kotlinx.serialization.json.JsonObject)
        assertEquals(book.estimate(key), restored.estimate(key))
        assertEquals("example.org", host)
    }

    @Test fun cancelledHedgesDoNotBecomeCompletionLatencyOrReliabilitySamples() {
        val book = SearchPerformanceBook { 1_000L }
        repeat(5) { book.record(route, SearchPerformanceOutcome.USEFUL, 2_000, 80) }
        val before = requireNotNull(book.estimate(route))
        repeat(12) { book.record(route, SearchPerformanceOutcome.CANCELLED, 10) }
        val after = requireNotNull(book.estimate(route))
        assertEquals(before.predictedMillis, after.predictedMillis)
        assertEquals(before.usefulRate, after.usefulRate)
        assertEquals(before.samples, after.samples)
        assertEquals(before.p50Millis, after.p50Millis)
        assertEquals(12, after.censored)
    }

    @Test fun fastEmptyResponsesCannotBeatSlowerUsefulEvidence() {
        val book = SearchPerformanceBook { 1_000L }
        val empty = SearchPerformanceBook.key("empty")
        repeat(6) {
            book.record(route, SearchPerformanceOutcome.USEFUL, 1_200, 90)
            book.record(empty, SearchPerformanceOutcome.EMPTY, 5)
        }
        fun rank(key: String) = SearchRoutingPolicy.rank(null, null, null, 50, true, 1_000, book.estimate(key))
        assertTrue(rank(route) < rank(empty))
        assertEquals(1_500L, requireNotNull(book.estimate(empty)).predictedMillis)
        assertNull(requireNotNull(book.estimate(empty)).p50Millis)
    }

    @Test fun percentilesRequireEnoughUsefulCompletedObservations() {
        val book = SearchPerformanceBook { 1_000L }
        repeat(2) { book.record(route, SearchPerformanceOutcome.USEFUL, 100) }
        assertNull(book.estimate(route))
        book.record(route, SearchPerformanceOutcome.USEFUL, 500)
        assertEquals(100L, requireNotNull(book.estimate(route)).p50Millis)
        assertNull(requireNotNull(book.estimate(route)).p90Millis)
        repeat(7) { book.record(route, SearchPerformanceOutcome.USEFUL, 1_000) }
        assertEquals(1_000L, requireNotNull(book.estimate(route)).p90Millis)
        assertNull(requireNotNull(book.estimate(route)).p95Millis)
        repeat(10) { book.record(route, SearchPerformanceOutcome.USEFUL, 2_000) }
        assertEquals(2_000L, requireNotNull(book.estimate(route)).p95Millis)
    }

    @Test fun localFailuresAreExcludedAndTimeoutsAffectUsefulnessWithoutInventingSuccessfulLatency() {
        val book = SearchPerformanceBook { 1_000L }
        repeat(3) { book.record(route, SearchPerformanceOutcome.USEFUL, 250, 100) }
        val successful = requireNotNull(book.estimate(route))
        repeat(10) { book.record(route, SearchPerformanceOutcome.LOCAL_FAILURE, 0) }
        assertEquals(successful, book.estimate(route))
        repeat(3) { book.record(route, SearchPerformanceOutcome.TIMEOUT, 20_000) }
        val timedOut = requireNotNull(book.estimate(route))
        assertTrue(timedOut.usefulRate < successful.usefulRate)
        assertEquals(250L, timedOut.predictedMillis)
        assertEquals(250L, timedOut.p50Millis)
    }

    @Test fun oldSparseRoutesReturnToNeutralAndExpire() {
        var time = 1_000L
        val book = SearchPerformanceBook { time }
        repeat(3) { book.record(route, SearchPerformanceOutcome.USEFUL, 10, 100) }
        assertTrue(book.estimate(route) != null)
        time += SearchPerformanceBook.HALF_LIFE
        assertNull(book.estimate(route))
        time += SearchPerformanceBook.MAX_AGE
        assertEquals(0 to 0, book.counts())
    }

    @Test fun routeAndSampleRetentionAreBoundedAndStartupMergeKeepsLiveSamples() {
        val book = SearchPerformanceBook { 1_000L }
        repeat(SearchPerformanceBook.MAX_SAMPLES + 10) { book.record(route, SearchPerformanceOutcome.USEFUL, 10, 100) }
        assertEquals(SearchPerformanceBook.MAX_SAMPLES, book.counts().second)
        repeat(SearchPerformanceBook.MAX_ROUTES) { index ->
            book.record(SearchPerformanceBook.key("route", index.toString()), SearchPerformanceOutcome.EMPTY, 10)
        }
        assertEquals(SearchPerformanceBook.MAX_ROUTES, book.counts().first)
        assertNull(book.estimate(route))
        val saved = SearchPerformanceBook { 1_000L }
        repeat(3) { saved.record(route, SearchPerformanceOutcome.USEFUL, 1_000, 100) }
        val live = SearchPerformanceBook { 1_001L }
        repeat(3) { live.record(route, SearchPerformanceOutcome.USEFUL, 100, 100) }
        live.restore(saved.snapshot())
        assertEquals(6, requireNotNull(live.estimate(route)).samples)
        assertTrue(requireNotNull(live.estimate(route)).predictedMillis in 549L..550L)
    }

    @Test fun malformedFutureAndExpiredSnapshotsCannotCreatePreferences() {
        val bad = """{"schema":1,"routes":[{"id":"$route","samples":[[1100,12,"USEFUL",100],[-9999999999,12,"USEFUL",100],[1000,-1,"USEFUL",100],[1000,12,"UNKNOWN",100],[1000,12,"USEFUL",101]]}]}"""
        val book = SearchPerformanceBook { 1_000L }
        book.restore(Json.parseToJsonElement(bad) as kotlinx.serialization.json.JsonObject)
        assertEquals(0 to 0, book.counts())
        assertEquals("unknown", SearchPerformanceBook.network("my-private-wifi-network"))
        assertEquals("cellular", SearchPerformanceBook.network("CELLULAR"))
    }
}
