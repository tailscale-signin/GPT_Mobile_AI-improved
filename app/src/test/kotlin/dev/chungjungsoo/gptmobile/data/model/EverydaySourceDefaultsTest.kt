package dev.chungjungsoo.gptmobile.data.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EverydaySourceDefaultsTest {
    @Test fun freshDefaultsKeepSafeFilteringAndBoundedGatewayPreference() {
        val settings = PluginExecutionSettings()
        assertEquals(SearchSafeSearch.MODERATE, settings.searchSafeSearch)
        assertEquals(RetrievalProfileSelection(), settings.retrievalIntelligence.defaultProfile)
        assertEquals(null, settings.retrievalIntelligence.fallbackProfile)
        assertEquals(8, settings.retrievalIntelligence.acquisitionWorkers)
        assertEquals(2, settings.retrievalIntelligence.inferenceSlots)
        assertEquals(100, settings.crawlerMaxPages)
        assertFalse(settings.crawlerJina)
        assertFalse(settings.crawlerIntelligence.allowCloudProcessing)
    }

    @Test fun explicitPresetPreservesDisabledFeaturesAndLowerPermissions() {
        val saved = PluginExecutionSettings(
            searchSafeSearch = SearchSafeSearch.STRICT,
            crawlerNative = false,
            crawlerJina = false,
            crawlerMaxPages = 3,
            retrievalIntelligence = RetrievalIntelligenceSettings(enabled = false, acquisitionWorkers = 1, inferenceSlots = 1, maxPages = 3, cloudBudgetMicros = 0),
            crawlerIntelligence = CrawlerIntelligenceSettings(enabled = false, acquisitionWorkers = 1, inferenceSlots = 1, maxPages = 3, cloudBudgetMicros = 0, allowCloudProcessing = false)
        )
        val preset = saved.withEverydaySourceDefaults()
        assertEquals(SearchSafeSearch.STRICT, preset.searchSafeSearch)
        assertFalse(preset.crawlerNative)
        assertFalse(preset.crawlerJina)
        assertFalse(preset.retrievalIntelligence.enabled)
        assertFalse(preset.crawlerIntelligence.enabled)
        assertFalse(preset.crawlerIntelligence.allowCloudProcessing)
        assertEquals(1, preset.retrievalIntelligence.acquisitionWorkers)
        assertEquals(3, preset.crawlerMaxPages)
        assertEquals(3, preset.crawlerIntelligence.maxPages)
        assertEquals(0L, preset.crawlerIntelligence.cloudBudgetMicros)
    }

    @Test fun loadingSavedSettingsKeepsProfileRoutesAndExplicitOff() {
        val saved = PluginExecutionSettings(
            searchSafeSearch = SearchSafeSearch.OFF,
            retrievalIntelligence = RetrievalIntelligenceSettings(
                defaultProfile = RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, "saved-helper"),
                fallbackProfile = RetrievalProfileSelection(RetrievalProfileMode.DEVICE_LOCAL)
            )
        )
        val json = Json { encodeDefaults = true }
        assertEquals(saved, json.decodeFromString(PluginExecutionSettings.serializer(), json.encodeToString(PluginExecutionSettings.serializer(), saved)).normalized())
        assertEquals("saved-helper", saved.retrievalIntelligence.defaultProfile.profileUid)
        assertEquals(null, saved.withEverydaySourceDefaults().retrievalIntelligence.fallbackProfile)
    }

    @Test fun firstAuthorizedEnableSelectsNativeReaderOnly() {
        val enabled = ProfileBehaviorSettings().withCrawlersEnabled(true, nativeReaderAllowed = true)
        assertEquals(setOf(":read_url"), enabled.crawlerToolIds)
        assertTrue(enabled.crawlerSelectionInitialized)
        assertTrue(enabled.crawlersEnabled)
    }

    @Test fun existingEmptySelectionRemainsEmptyAcrossDisableEnable() {
        val saved = ProfileBehaviorSettings(crawlerSelectionInitialized = true)
        assertTrue(saved.withCrawlersEnabled(false, true).withCrawlersEnabled(true, true).crawlerToolIds.isEmpty())
    }

    @Test fun firstEnableCannotOverrideNativeReaderDenialOrExistingSelection() {
        assertTrue(ProfileBehaviorSettings().withCrawlersEnabled(true, false).crawlerToolIds.isEmpty())
        val saved = ProfileBehaviorSettings(crawlerToolIds = setOf("connection:reader"))
        assertEquals(saved.crawlerToolIds, saved.withCrawlersEnabled(true, true).crawlerToolIds)
    }

    @Test fun migrationPreservesLegacyEmptyReaderIntentAndFutureFields() {
        val root = Json.parseToJsonElement(FeatureSettingsJson.normalize("""{"profileBehavior":{"p":{"crawlerSettingsVersion":1,"crawlersEnabled":false,"crawlerToolIds":[],"future":"keep"}}}""")) as JsonObject
        val profile = (root["profileBehavior"] as JsonObject)["p"] as JsonObject
        assertEquals(JsonPrimitive(true), profile["crawlerSelectionInitialized"])
        assertEquals(JsonPrimitive("keep"), profile["future"])
        assertEquals(JsonPrimitive(false), profile["crawlersEnabled"])
    }
}
