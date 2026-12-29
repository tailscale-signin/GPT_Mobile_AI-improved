package dev.chungjungsoo.gptmobile.data.model

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RetrievalIntelligenceSettingsTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test fun savedSearchPreferencesMigrateAndSurviveReload() {
        val legacy = json.decodeFromString<PluginExecutionSettings>("{}")
        assertEquals(100, legacy.searchTotalResults)
        assertEquals(SearchResultOrder.BALANCED, legacy.searchResultOrder)
        assertEquals(1, legacy.copy(searchTotalResults = 0).normalized().searchTotalResults)
        assertEquals(100, legacy.copy(searchTotalResults = 500).normalized().searchTotalResults)
        for (order in SearchResultOrder.entries) {
            val settings = legacy.copy(searchTotalResults = 7, searchResultOrder = order)
            assertEquals(settings, json.decodeFromString<PluginExecutionSettings>(json.encodeToString(settings)))
            assertEquals(7, settings.withEverydaySourceDefaults().searchTotalResults)
        }
    }

    @Test
    fun legacyConfigurationKeepsItsExplicitLimitsAndReceivesGatewayDefaults() {
        val settings = json.decodeFromString<PluginExecutionSettings>("""{"crawlerMaxPages":7,"searchResults":4,"crawlerJina":false}""").normalized()
        assertEquals(7, settings.crawlerMaxPages)
        assertEquals(4, settings.searchResults)
        assertFalse(settings.crawlerJina)
        assertEquals(RetrievalIntelligenceSettings(), settings.retrievalIntelligence)
        assertEquals(RetrievalProfileSelection(RetrievalProfileMode.GATEWAY), settings.retrievalIntelligence.defaultProfile)
        assertNull(settings.retrievalIntelligence.fallbackProfile)
        assertEquals(100, json.decodeFromString<PluginExecutionSettings>("{}").crawlerMaxPages)
    }

    @Test
    fun roundTripPreservesExactProfileBindingsAndIntegerMoney() {
        val settings = PluginExecutionSettings(
            retrievalIntelligence = RetrievalIntelligenceSettings(
                enabled = false,
                defaultProfile = RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, "selected-Profile:ABC"),
                fallbackProfile = RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, "fallback-Profile:DEF"),
                strategy = RetrievalStrategy.DEEP,
                acquisitionWorkers = 11,
                inferenceSlots = 3,
                maxPages = 137,
                cloudBudgetMicros = 123_457L,
                caching = false,
                verification = false
            )
        )
        assertEquals(settings, json.decodeFromString<PluginExecutionSettings>(json.encodeToString(settings)).normalized())
    }

    @Test
    fun normalizationPreservesUnavailableSelectionsWithoutSubstitutingAnotherRoute() {
        val settings = RetrievalIntelligenceSettings(
            defaultProfile = RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, "removed-profile"),
            fallbackProfile = RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, ""),
            enabled = false
        )
        assertEquals(settings, settings.normalized())
        assertFalse(settings.normalized().enabled)
        assertEquals(RetrievalProfileMode.SAVED_PROFILE, settings.normalized().fallbackProfile?.mode)
    }

    @Test
    fun normalizationBoundsResourcesAndKeepsZeroCloudBudget() {
        val low = RetrievalIntelligenceSettings(acquisitionWorkers = Int.MIN_VALUE, inferenceSlots = 0, maxPages = -1, cloudBudgetMicros = Long.MIN_VALUE).normalized()
        assertEquals(1, low.acquisitionWorkers)
        assertEquals(1, low.inferenceSlots)
        assertEquals(1, low.maxPages)
        assertEquals(0L, low.cloudBudgetMicros)
        assertEquals(0L, RetrievalIntelligenceSettings(cloudBudgetMicros = 0).normalized().cloudBudgetMicros)
        val high = RetrievalIntelligenceSettings(acquisitionWorkers = Int.MAX_VALUE, inferenceSlots = 99, maxPages = Int.MAX_VALUE, cloudBudgetMicros = Long.MAX_VALUE).normalized()
        assertEquals(32, high.acquisitionWorkers)
        assertEquals(8, high.inferenceSlots)
        assertEquals(200, high.maxPages)
        assertEquals(100_000_000L, high.cloudBudgetMicros)
    }

    @Test
    fun decimalCloudBudgetsHaveNoFloatingPointRounding() {
        mapOf("0" to 0L, ".50" to 500_000L, " 0.50 " to 500_000L, "0.000001" to 1L, "1." to 1_000_000L, "12.345678" to 12_345_678L, "99.999999" to 99_999_999L, "100.000000" to 100_000_000L).forEach { (input, expected) ->
            assertEquals(input, expected, RetrievalIntelligenceSettings.parseCloudBudgetUsd(input))
        }
    }

    @Test
    fun invalidCloudBudgetsCannotTurnIntoFallbackSpendingLimits() {
        listOf("", ".", "NaN", "Infinity", "1e2", "-0.1", "+0.5", "100.000001", "0.0000001", "20,00", "12.34.56", "9999999999999999999999999999999999999999").forEach { value ->
            assertNull(value, RetrievalIntelligenceSettings.parseCloudBudgetUsd(value))
        }
    }

    @Test
    fun formattedMoneyCanBeEditedAndSavedWithoutLosingMicros() {
        listOf(0L, 1L, 10L, 10_000L, 500_000L, 12_345_678L, 99_999_999L, 100_000_000L).forEach { micros ->
            assertEquals(micros, RetrievalIntelligenceSettings.parseCloudBudgetUsd(RetrievalIntelligenceSettings(cloudBudgetMicros = micros).cloudBudgetUsd()))
        }
        assertEquals("0.50", RetrievalIntelligenceSettings().cloudBudgetUsd())
        assertEquals("0.00", RetrievalIntelligenceSettings(cloudBudgetMicros = 0).cloudBudgetUsd())
    }

    @Test
    fun changingCacheOrVerificationDoesNotRaiseALegacyCrawlerPageLimit() {
        val stored = PluginExecutionSettings(crawlerMaxPages = 7)
        val displayed = stored.crawlerRetrievalIntelligence()
        assertEquals(7, displayed.maxPages)
        val changed = stored.withCrawlerRetrievalIntelligence(displayed.copy(caching = false, verification = false))
        assertEquals(7, changed.crawlerMaxPages)
        assertEquals(100, changed.retrievalIntelligence.maxPages)
        assertFalse(changed.retrievalIntelligence.caching)
        assertFalse(changed.retrievalIntelligence.verification)
    }

    @Test
    fun explicitCrawlerPageEditChangesBothCeilingsTogether() {
        val stored = PluginExecutionSettings(crawlerMaxPages = 7)
        val changed = stored.withCrawlerRetrievalIntelligence(stored.crawlerRetrievalIntelligence().copy(maxPages = 60))
        assertEquals(60, changed.crawlerMaxPages)
        assertEquals(60, changed.retrievalIntelligence.maxPages)
        assertEquals(changed, changed.normalized())
        val capped = stored.withCrawlerRetrievalIntelligence(stored.crawlerRetrievalIntelligence().copy(maxPages = 200))
        assertEquals(100, capped.crawlerMaxPages)
        assertEquals(100, capped.retrievalIntelligence.maxPages)
    }

    @Test
    fun enablingIntelligencePreservesASmallerSavedIntelligenceCeiling() {
        val stored = PluginExecutionSettings(crawlerMaxPages = 80, retrievalIntelligence = RetrievalIntelligenceSettings(enabled = false, maxPages = 3))
        val changed = stored.withCrawlerRetrievalIntelligence(stored.crawlerRetrievalIntelligence().copy(enabled = true))
        assertTrue(changed.retrievalIntelligence.enabled)
        assertEquals(80, changed.crawlerMaxPages)
        assertEquals(3, changed.retrievalIntelligence.maxPages)
        assertEquals(3, changed.crawlerRetrievalIntelligence().maxPages)
    }

    @Test
    fun pluginsKeepIndependentProfilesAndCloudBudgetsThroughSerialization() {
        val configurations = mapOf(
            "web_search" to PluginExecutionSettings(retrievalIntelligence = RetrievalIntelligenceSettings(cloudBudgetMicros = 0, defaultProfile = RetrievalProfileSelection())),
            "crawlers" to PluginExecutionSettings(retrievalIntelligence = RetrievalIntelligenceSettings(cloudBudgetMicros = 500_000, defaultProfile = RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, "crawler-profile")))
        )
        val restored = json.decodeFromString<Map<String, PluginExecutionSettings>>(json.encodeToString(configurations))
        assertEquals(configurations, restored)
        assertEquals(0L, restored.getValue("web_search").retrievalIntelligence.cloudBudgetMicros)
        assertEquals("crawler-profile", restored.getValue("crawlers").retrievalIntelligence.defaultProfile.profileUid)
    }
}
