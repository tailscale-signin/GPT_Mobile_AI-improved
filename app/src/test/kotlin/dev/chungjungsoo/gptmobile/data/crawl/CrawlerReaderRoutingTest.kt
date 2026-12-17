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
    fun unknownReadersDoNotGainSelectionAuthority() {
        val health = mapOf("unselected" to CrawlerReaderHealth(attempts = 5, complete = 5))
        assertEquals(listOf("native", "selected"), rankCrawlerReaders(listOf("selected", "native"), health))
    }
}
