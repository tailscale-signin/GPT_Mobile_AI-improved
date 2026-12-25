package dev.chungjungsoo.gptmobile.data.model

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CrawlerIntelligenceSettingsTest {
    @Test fun defaultsUseGatewaySelectionWithoutGrantingAnyProfileAccess() {
        val defaults = CrawlerIntelligenceSettings()
        assertNull(defaults.defaultProfileUid)
        assertNull(defaults.fallbackProfileUid)
        assertEquals(CrawlerProcessingStrategy.ADAPTIVE, defaults.strategy)
        assertEquals(8, defaults.acquisitionWorkers)
        assertEquals(2, defaults.inferenceSlots)
        assertEquals(100, defaults.maxPages)
        assertEquals(500_000L, defaults.cloudBudgetMicros)
        assertTrue(defaults.caching && defaults.verification && defaults.sharedBudgets)
        assertFalse(defaults.allowCloudProcessing)
        val features = AppFeatureSettings()
        assertFalse(features.isToolPluginEnabledForProfile("new-profile", ToolPluginId.CRAWLERS))
        assertEquals(100, features.crawlerIntelligenceFor("new-profile").maxPages)
    }

    @Test fun aProfileCannotEnlargeTheSharedBudgetOrEnableDeniedCloudProcessing() {
        val shared = CrawlerIntelligenceSettings(defaultProfileUid = "gateway", maxPages = 40, acquisitionWorkers = 4, inferenceSlots = 1, cloudBudgetMicros = 100_000, caching = false)
        val profile = CrawlerIntelligenceSettings(defaultProfileUid = "named-worker", fallbackProfileUid = "named-fallback", maxPages = 80, allowCloudProcessing = true, verification = false, sharedBudgets = false)
        val effective = effectiveCrawlerIntelligence(shared, profile)
        assertEquals("named-worker", effective.defaultProfileUid)
        assertEquals("named-fallback", effective.fallbackProfileUid)
        assertEquals(40, effective.maxPages)
        assertEquals(4, effective.acquisitionWorkers)
        assertEquals(1, effective.inferenceSlots)
        assertEquals(100_000L, effective.cloudBudgetMicros)
        assertFalse(effective.allowCloudProcessing)
        assertFalse(effective.caching)
        assertTrue(effective.verification)
        assertTrue(effective.sharedBudgets)
        assertFalse(effectiveCrawlerIntelligence(shared.copy(enabled = false), profile).enabled)
        assertTrue(effectiveCrawlerIntelligence(shared.copy(deterministicOnly = true), profile).deterministicOnly)
    }

    @Test fun exactMicroDollarBudgetsAndPinnedProfilesRoundTrip() {
        val original = CrawlerIntelligenceSettings(defaultProfileUid = "saved-gateway", fallbackProfileUid = "approved-worker", strategy = CrawlerProcessingStrategy.DEEP, cloudBudgetMicros = 125_001, allowCloudProcessing = true)
        assertEquals(original, Json.decodeFromString<CrawlerIntelligenceSettings>(Json.encodeToString(original)))
        assertEquals(8, original.copy(acquisitionWorkers = 16).normalized().acquisitionWorkers)
        assertEquals(2, original.copy(inferenceSlots = 4).normalized().inferenceSlots)
        assertEquals(100, original.copy(maxPages = 200).normalized().maxPages)
        assertEquals(500_000L, original.copy(cloudBudgetMicros = Long.MAX_VALUE).normalized().cloudBudgetMicros)
        assertEquals(0L, original.copy(cloudBudgetMicros = -1).normalized().cloudBudgetMicros)
    }

    @Test fun futureVersionsStrategiesAndMalformedAuthorityRemainInactiveAndRoundTrippable() {
        val payloads = listOf(
            """{"schemaVersion":2,"strategy":{"new":"adaptive"},"cloudBudgetMicros":"unlimited","future":{"keep":true}}""",
            """{"schemaVersion":1,"strategy":"FUTURE","enabled":true,"future":42}""",
            """{"schemaVersion":1,"defaultProfileUid":{"uid":"another-profile"},"allowCloudProcessing":true}""",
            """{"schemaVersion":1,"allowCloudProcessing":"true"}"""
        )
        payloads.forEach { raw ->
            val value = Json.decodeFromString<CrawlerIntelligenceSettings>(raw)
            assertFalse(value.isSupported)
            assertFalse(value.normalized().enabled)
            assertFalse(value.normalized().allowCloudProcessing)
            assertEquals(Json.parseToJsonElement(raw), Json.parseToJsonElement(Json.encodeToString(value)))
        }
    }

    @Test fun oldGlobalAndProfileCeilingsArePreservedWhenAddingHundredPageSupport() {
        val raw = """{"pluginExecution":{"crawlers":{}},"profileBehavior":{"restricted":{"maxCrawlPages":3},"oldOutOfRange":{"maxCrawlPages":80},"oldDefault":{}}}"""
        val migrated = FeatureSettingsJson.decode(raw)
        assertEquals(20, migrated.pluginExecution.getValue(ToolPluginId.CRAWLERS).crawlerMaxPages)
        assertEquals(20, migrated.pluginExecution.getValue(ToolPluginId.CRAWLERS).crawlerIntelligence.maxPages)
        assertEquals(3, migrated.crawlerIntelligenceFor("restricted").maxPages)
        assertEquals(20, migrated.crawlerIntelligenceFor("oldOutOfRange").maxPages)
        assertEquals(5, migrated.crawlerIntelligenceFor("oldDefault").maxPages)
        val normalized = FeatureSettingsJson.normalize(raw)
        assertEquals(normalized, FeatureSettingsJson.normalize(normalized))
    }

    @Test fun explicitNewPagePermissionsSurviveBackupsWithDefaultJsonOptions() {
        val profile = ProfileBehaviorSettings(maxCrawlPages = 80, crawlerIntelligence = CrawlerIntelligenceSettings(strategy = CrawlerProcessingStrategy.FAST))
        val serializedProfile = Json.encodeToString(profile)
        assertTrue(serializedProfile.contains("\"crawlerSettingsVersion\":1"))
        val features = FeatureSettingsJson.decode("""{"profileBehavior":{"owner":$serializedProfile}}""")
        assertEquals(80, features.crawlerIntelligenceFor("owner").maxPages)
        assertEquals(CrawlerProcessingStrategy.FAST, features.crawlerIntelligenceFor("owner").strategy)
    }

    @Test fun newDefaultPageCeilingsRetainMarkersInDefaultJsonBackups() {
        val plugin = Json.encodeToString(PluginExecutionSettings())
        val profile = Json.encodeToString(ProfileBehaviorSettings())
        assertTrue(plugin.contains("\"crawlerIntelligence\""))
        assertTrue(profile.contains("\"crawlerSettingsVersion\":1"))
        val restored = FeatureSettingsJson.decode("""{"pluginExecution":{"crawlers":$plugin},"profileBehavior":{"new-profile":$profile}}""")
        assertEquals(100, restored.pluginExecution.getValue(ToolPluginId.CRAWLERS).crawlerMaxPages)
        assertEquals(100, restored.pluginExecution.getValue(ToolPluginId.CRAWLERS).retrievalIntelligence.maxPages)
        assertEquals(100, restored.profileBehavior.getValue("new-profile").maxCrawlPages)
        assertEquals(100, restored.crawlerIntelligenceFor("new-profile").maxPages)
        assertFalse(restored.profileBehavior.getValue("new-profile").crawlersEnabled)
        val legacy = FeatureSettingsJson.decode("""{"pluginExecution":{"crawlers":{}},"profileBehavior":{"old-profile":{}}}""")
        assertEquals(20, legacy.pluginExecution.getValue(ToolPluginId.CRAWLERS).crawlerMaxPages)
        assertEquals(5, legacy.profileBehavior.getValue("old-profile").maxCrawlPages)
    }

    @Test fun unrelatedChangesRetainFutureCrawlerPoliciesAndNestedFields() {
        val raw = """{"edgeFades":true,"pluginExecution":{"crawlers":{"crawlerIntelligence":{"schemaVersion":8,"strategy":{"future":true},"newField":12}}}}"""
        val before = FeatureSettingsJson.decode(raw)
        val saved = FeatureSettingsJson.merge(raw, before, before.copy(edgeFades = false))
        val after = FeatureSettingsJson.decode(saved)
        assertFalse(after.pluginExecution.getValue(ToolPluginId.CRAWLERS).crawlerIntelligence.isSupported)
        assertEquals(before.pluginExecution.getValue(ToolPluginId.CRAWLERS).crawlerIntelligence.preservedFields, after.pluginExecution.getValue(ToolPluginId.CRAWLERS).crawlerIntelligence.preservedFields)
        assertFalse(after.edgeFades)
    }

    @Test fun crawlerAndRetrievalPoliciesKeepIndependentProfilesAndExactBudgets() {
        val configuration = PluginExecutionSettings(
            crawlerIntelligence = CrawlerIntelligenceSettings(defaultProfileUid = "crawler-gateway", strategy = CrawlerProcessingStrategy.DEEP, cloudBudgetMicros = 125_001),
            retrievalIntelligence = RetrievalIntelligenceSettings(defaultProfile = RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, "retrieval-worker"), strategy = RetrievalStrategy.FAST, cloudBudgetMicros = 1_250_001, maxPages = 137)
        )
        val raw = """{"edgeFades":true,"pluginExecution":{"crawlers":${Json.encodeToString(configuration)}},"profileBehavior":{"owner":{"crawlerSettingsVersion":1,"maxCrawlPages":3}}}"""
        val before = FeatureSettingsJson.decode(raw)
        val after = FeatureSettingsJson.decode(FeatureSettingsJson.merge(raw, before, before.copy(edgeFades = false)))
        assertEquals(configuration, after.pluginExecution.getValue(ToolPluginId.CRAWLERS))
        assertEquals(3, after.crawlerIntelligenceFor("owner").maxPages)
        assertEquals("crawler-gateway", after.crawlerIntelligenceFor("owner").defaultProfileUid)
        assertEquals("retrieval-worker", after.pluginExecution.getValue(ToolPluginId.CRAWLERS).retrievalIntelligence.defaultProfile.profileUid)
    }

    @Test fun addingRetrievalPreferencesPreservesLegacyCrawlerAndProfileCeilings() {
        val raw = """{"pluginExecution":{"crawlers":{"crawlerMaxPages":7,"retrievalIntelligence":{"defaultProfile":{"mode":"SAVED_PROFILE","profileUid":"retrieval-worker"},"maxPages":100,"cloudBudgetMicros":1250001}}},"profileBehavior":{"owner":{}}}"""
        val migrated = FeatureSettingsJson.decode(raw)
        val plugin = migrated.pluginExecution.getValue(ToolPluginId.CRAWLERS)
        assertEquals(7, plugin.crawlerMaxPages)
        assertEquals(7, plugin.crawlerIntelligence.maxPages)
        assertEquals(100, plugin.retrievalIntelligence.maxPages)
        assertEquals(7, plugin.crawlerRetrievalIntelligence().maxPages)
        assertEquals(5, migrated.profileBehavior.getValue("owner").maxCrawlPages)
        assertEquals(5, migrated.crawlerIntelligenceFor("owner").maxPages)
        val edited = plugin.withCrawlerRetrievalIntelligence(plugin.crawlerRetrievalIntelligence().copy(verification = false))
        assertEquals(7, edited.crawlerMaxPages)
        assertEquals(plugin.crawlerIntelligence, edited.crawlerIntelligence)
        assertEquals("retrieval-worker", edited.retrievalIntelligence.defaultProfile.profileUid)
        assertEquals(1_250_001L, edited.retrievalIntelligence.cloudBudgetMicros)
    }
}
