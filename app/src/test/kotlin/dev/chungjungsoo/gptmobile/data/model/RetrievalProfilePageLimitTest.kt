package dev.chungjungsoo.gptmobile.data.model

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class RetrievalProfilePageLimitTest {
    @Test
    fun newProfilesCanConfigureOneHundredPagesWithoutEnablingCrawlers() {
        val settings = Json.decodeFromString<ProfileBehaviorSettings>("{}")
        assertEquals(100, settings.maxCrawlPages)
        assertEquals(100, RetrievalIntelligenceSettings().maxPages)
        assertEquals(100, CrawlerIntelligenceSettings().maxPages)
        assertFalse(settings.crawlersEnabled)
        assertFalse(settings.delegationEnabled)
    }

    @Test
    fun legacyExplicitPageLimitsRemainExactWhenRestoredAndSaved() {
        for (limit in listOf(5, 20, 63, 100)) {
            val restored = Json.decodeFromString<ProfileBehaviorSettings>("{\"maxCrawlPages\":$limit,\"crawlersEnabled\":true}").normalized()
            val reloaded = Json.decodeFromString<ProfileBehaviorSettings>(Json.encodeToString(restored))
            assertEquals(limit, reloaded.maxCrawlPages)
        }
    }

    @Test
    fun malformedProfileLimitsNormalizeToSupportedBoundaries() {
        assertEquals(1, ProfileBehaviorSettings(maxCrawlPages = Int.MIN_VALUE).normalized().maxCrawlPages)
        assertEquals(100, ProfileBehaviorSettings(maxCrawlPages = Int.MAX_VALUE).normalized().maxCrawlPages)
    }
}
