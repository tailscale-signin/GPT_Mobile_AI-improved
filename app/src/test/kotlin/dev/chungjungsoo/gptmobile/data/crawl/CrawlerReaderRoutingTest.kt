package dev.chungjungsoo.gptmobile.data.crawl

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CrawlerReaderRoutingTest {
    @Test
    fun nativeRemainsFirstAndSelectedFallbacksLearnFromResults() {
        val ids = listOf("broken", "native", "unknown", "working")
        val health = mapOf(
            "broken" to CrawlerReaderHealth(attempts = 3, failed = 3),
            "working" to CrawlerReaderHealth(attempts = 3, complete = 3),
            "native" to CrawlerReaderHealth(attempts = 3, failed = 3)
        )
        assertEquals(listOf("native", "working", "unknown", "broken"), rankCrawlerReaders(ids, health))
    }

    @Test
    fun restrictedSourcesAndInterruptedAttemptsDoNotPoisonReaderRanking() {
        val neutral = CrawlerReaderHealth()
        val restricted = CrawlerReaderHealth(attempts = 2, policyStops = 1)
        assertEquals(neutral.preference, restricted.preference, 0.0)
        assertEquals(1, restricted.settledCount)
        assertEquals(listOf("first", "second"), rankCrawlerReaders(listOf("first", "second"), mapOf("first" to restricted)))
    }

    @Test
    fun partialReadsRemainDistinctAndHealthRoundTrips() {
        val health = CrawlerReaderHealth(attempts = 1, partial = 1)
        assertEquals(0, health.complete)
        assertEquals(1, health.partial)
        assertTrue(health.preference < CrawlerReaderHealth().preference)
        val encoded = Json.encodeToString(CrawlerReaderHealth.serializer(), health)
        assertEquals(health, Json.decodeFromString(CrawlerReaderHealth.serializer(), encoded))
    }

    @Test
    fun transientCircuitBackoffAndProbeAreBoundedAndSerializable() {
        val start = 1_800_000_000_000L
        val first = CrawlerReaderCircuit().failed(start)
        assertEquals(1, first.consecutiveFailures)
        assertTrue(!first.blocked(start))
        val second = first.failed(start)
        assertEquals(start + 15_000L, second.retryAtMillis)
        assertTrue(second.blocked(start + 14_999))
        assertTrue(!second.blocked(start + 15_000))
        val probe = second.admit(start + 15_000)
        assertTrue(probe.blocked(start + 15_001))
        assertTrue(!probe.neutral().blocked(start + 15_001))
        val third = probe.failed(start + 16_000)
        assertEquals(start + 46_000, third.retryAtMillis)
        val repeated = (1..12).fold(third) { circuit, _ -> circuit.failed(start) }
        assertEquals(start + 120_000, repeated.retryAtMillis)
        val encoded = Json.encodeToString(CrawlerReaderCircuit.serializer(), probe)
        assertEquals(probe, Json.decodeFromString(CrawlerReaderCircuit.serializer(), encoded))
    }

    @Test
    fun circuitKeysIsolateReaderOriginAndPort() {
        val key = crawlerCircuitKey("native", "https://example.org/first")
        assertEquals(key, crawlerCircuitKey("native", "https://example.org:443/second?q=x"))
        assertTrue(key != crawlerCircuitKey("remote", "https://example.org/first"))
        assertTrue(key != crawlerCircuitKey("native", "http://example.org/first"))
        assertTrue(key != crawlerCircuitKey("native", "https://elsewhere.example/first"))
    }

    @Test
    fun transientClassificationNeverTreatsRestrictionsOrContractFailuresAsOutages() {
        assertTrue(crawlerTransientFailure(CrawlerReaderFailure("TIMEOUT", null, "Unavailable")))
        assertTrue(crawlerTransientFailure(CrawlerReaderFailure("SOURCE_SERVER_ERROR", 503, "Unavailable")))
        assertTrue(!crawlerTransientFailure(CrawlerReaderFailure("READER_FAILED", 403, "Unavailable")))
        assertTrue(!crawlerTransientFailure(CrawlerReaderFailure("RATE_LIMITED", 429, "Unavailable")))
        assertTrue(!crawlerTransientFailure(CrawlerReaderFailure("READER_FAILED", 404, "Unavailable")))
        assertTrue(!crawlerTransientFailure(CrawlerAdapterContractRejected("Unknown contract")))
    }

    @Test
    fun companionFailureCodesPreserveSourceRefusalAndUncertainAccounting() {
        for ((code, expected) in listOf(
            "LOGIN_REQUIRED" to "LOGIN_REQUIRED",
            "ROBOTS_DISALLOWED" to "ROBOTS_DISALLOWED",
            "NETWORK_ERROR" to "ACCOUNTING_UNAVAILABLE",
            "NETWORK_TIMEOUT" to "ACCOUNTING_UNAVAILABLE",
            "SOURCE_PAYMENT_REQUIRED" to "SOURCE_PAYMENT_REQUIRED"
        )) {
            val payload = Json.parseToJsonElement("""{"structuredContent":{"schemaVersion":1,"operation":"fetch","error":{"code":"$code"}}}""")
            assertEquals(expected, crawlerCompanionFailureCode(payload))
            val refusal = CrawlerContentRefusal.fromCode(expected)
            val failure = if (refusal != null) CrawlerContentRefused(refusal) else CrawlerReaderFailure(expected, null, "Acquisition failed")
            assertTrue(crawlerStopsFallback(failure))
        }
        assertEquals(null, crawlerCompanionFailureCode(Json.parseToJsonElement("""{"schemaVersion":1,"operation":"status","error":{"code":"LOGIN_REQUIRED"}}""")))
    }

    @Test
    fun archiveReplayKeepsHistoricalCaptureAndOriginalSourceIdentity() {
        val requested = "https://web.archive.org/web/20200101id_/https://example.org/article?q=1"
        val resolved = "https://web.archive.org/web/20200102030405id_/https://example.org/article?q=1"
        val provenance = requireNotNull(crawlerArchiveProvenance(requested, resolved))
        assertEquals(kotlinx.serialization.json.JsonPrimitive("2020-01-02T03:04:05Z"), provenance["captureTime"])
        assertEquals(kotlinx.serialization.json.JsonPrimitive("20200101"), provenance["requestedTimestamp"])
        assertEquals(kotlinx.serialization.json.JsonPrimitive("https://example.org/article?q=1"), provenance["originalUrl"])
        assertEquals(kotlinx.serialization.json.JsonPrimitive(false), provenance["liveContentVerified"])
        assertTrue(!CrawlHttpCache.reusable(CrawlPage(requested, resolved, content = "Historical evidence", engine = "native")))
    }

    @Test
    fun ambiguousArchiveAndChangedOriginalSourceAreTerminal() {
        val requested = "https://web.archive.org/web/20200101id_/https://example.org/article"
        for (resolved in listOf(requested, "https://web.archive.org/web/20200102030405id_/https://other.example/article", "https://example.org/article", "https://web.archive.org/web/20209999030405id_/https://example.org/article")) {
            val error = runCatching { crawlerArchiveProvenance(requested, resolved) }.exceptionOrNull()
            assertTrue(error is CrawlerReaderFailure)
            assertTrue(crawlerStopsFallback(error as CrawlerReaderFailure))
        }
        assertEquals(null, crawlerArchiveProvenance("https://example.org/article", "https://example.org/article"))
    }

    @Test
    fun unknownReadersDoNotGainSelectionAuthority() {
        val health = mapOf("unselected" to CrawlerReaderHealth(attempts = 5, complete = 5))
        assertEquals(listOf("native", "selected"), rankCrawlerReaders(listOf("selected", "native"), health))
    }
}
