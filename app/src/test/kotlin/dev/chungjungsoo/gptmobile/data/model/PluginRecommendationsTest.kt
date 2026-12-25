package dev.chungjungsoo.gptmobile.data.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginRecommendationsTest {
    @Test fun githubBehaviorDefaultsCannotResetLimitsOrOtherPluginChoices() {
        val custom = PluginExecutionSettings(timeoutSeconds = 77, maxOutputCharacters = 84000, githubCacheSeconds = 92, githubCopilotEnabled = false, amazonMarketplace = "amazon.co.uk", timeZone = "Europe/London", searchResults = 3)
        val recommended = PluginRecommendations.apply(ToolPluginId.GITHUB, PluginRecommendationGroup.BEHAVIOR, custom)
        assertTrue(recommended.githubCopilotEnabled)
        assertEquals(custom.copy(githubCopilotEnabled = true), recommended)
    }

    @Test fun executionDefaultsPreserveSavedRoutesVersionedPoliciesAndBehavior() {
        val unsupported = CrawlerIntelligenceSettings(schemaVersion = 88, enabled = false, defaultProfileUid = "private", allowCloudProcessing = false)
        val custom = PluginExecutionSettings(timeoutSeconds = 90, maxOutputCharacters = 8000, githubCacheSeconds = 72, githubCopilotEnabled = false, crawlerIntelligence = unsupported, crawlerNative = false)
        val recommended = PluginRecommendations.apply(ToolPluginId.GITHUB, PluginRecommendationGroup.ADVANCED, custom)
        assertEquals(45, recommended.timeoutSeconds)
        assertEquals(32000, recommended.maxOutputCharacters)
        assertEquals(15, recommended.githubCacheSeconds)
        assertFalse(recommended.githubCopilotEnabled)
        assertEquals(unsupported, recommended.crawlerIntelligence)
        assertFalse(recommended.crawlerNative)
    }

    @Test fun undoRestoresTheSelectedGroupAndKeepsLaterUnrelatedEdits() {
        val before = PluginExecutionSettings(githubCopilotFixCi = false, githubCacheSeconds = 60, timeoutSeconds = 85)
        val applied = PluginRecommendations.apply(ToolPluginId.GITHUB, PluginRecommendationGroup.BEHAVIOR, before)
        val later = applied.copy(timeoutSeconds = 22)
        val undone = PluginRecommendations.restore(ToolPluginId.GITHUB, PluginRecommendationGroup.BEHAVIOR, later, before)
        assertEquals(before.copy(timeoutSeconds = 22), undone)
    }

    @Test fun unavailableBehaviorGroupsPreserveVersionedPoliciesAndRegions() {
        val custom = PluginExecutionSettings(newsCountry = "FR", newsLanguage = "fr", timeZone = "Europe/Paris", crawlerNative = false, crawlerIntelligence = CrawlerIntelligenceSettings(schemaVersion = 99))
        listOf(ToolPluginId.NEWS, ToolPluginId.CURRENT_DATE, ToolPluginId.CRAWLERS, "connection:saved").forEach { id ->
            assertEquals(custom, PluginRecommendations.apply(id, PluginRecommendationGroup.BEHAVIOR, custom))
        }
    }

    @Test fun amazonRecommendationsRetainMarketplaceAndCloudProcessingAuthority() {
        val custom = PluginExecutionSettings(amazonMarketplace = "amazon.de", amazonIncludeSponsored = true, amazonDailyRequests = 6, retrievalIntelligence = RetrievalIntelligenceSettings(enabled = false))
        val result = PluginRecommendations.apply(ToolPluginId.AMAZON_FREE, PluginRecommendationGroup.BEHAVIOR, custom)
        assertEquals("amazon.de", result.amazonMarketplace)
        assertFalse(result.amazonIncludeSponsored)
        assertEquals(6, result.amazonDailyRequests)
        assertFalse(result.retrievalIntelligence.enabled)
    }

    @Test fun unavailableGroupsAreNotOfferedAndStrictSearchIsNotWeakened() {
        assertEquals(listOf(PluginRecommendationGroup.ADVANCED), PluginRecommendations.groups(ToolPluginId.CRAWLERS))
        val strict = PluginExecutionSettings(searchSafeSearch = SearchSafeSearch.STRICT, searchResults = 2)
        val result = PluginRecommendations.apply(ToolPluginId.WEB_SEARCH, PluginRecommendationGroup.BEHAVIOR, strict)
        assertEquals(SearchSafeSearch.STRICT, result.searchSafeSearch)
        assertEquals(2, result.searchResults)
    }
}
