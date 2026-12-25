package dev.chungjungsoo.gptmobile.data.backup

import org.junit.Assert.assertEquals
import org.junit.Test

class CrawlerBackupPreferencesTest {
    @Test fun crawlerConfigurationRestoreRetainsPinnedProfilesAndTheExistingPagePermission() {
        val key = "advanced_feature_settings_json"
        val current = mapOf(key to BackupValue("string", """{"profileBehavior":{"owner":{"maxCrawlPages":3,"crawlersEnabled":false}}}"""))
        val incoming = mapOf(key to BackupValue("string", """{"pluginExecution":{"crawlers":{"retrievalIntelligence":{"defaultProfile":{"mode":"SAVED_PROFILE","profileUid":"retrieval-worker"},"cloudBudgetMicros":1250001}}},"profileBehavior":{"owner":{"crawlerSettingsVersion":1,"maxCrawlPages":100,"crawlerIntelligence":{"defaultProfileUid":"saved-gateway","fallbackProfileUid":"chosen-fallback","strategy":"DEEP"}}}}"""))
        val saved = dev.chungjungsoo.gptmobile.data.model.FeatureSettingsJson.decode(PluginBackupPreferences.merge(current, incoming).getValue(key).value)
        val behavior = saved.profileBehavior.getValue("owner")
        assertEquals(3, behavior.maxCrawlPages)
        assertEquals(false, behavior.crawlersEnabled)
        assertEquals("saved-gateway", behavior.crawlerIntelligence?.defaultProfileUid)
        assertEquals("chosen-fallback", behavior.crawlerIntelligence?.fallbackProfileUid)
        assertEquals(20, saved.pluginExecution.getValue("crawlers").crawlerMaxPages)
        assertEquals("retrieval-worker", saved.pluginExecution.getValue("crawlers").retrievalIntelligence.defaultProfile.profileUid)
        assertEquals(1_250_001L, saved.pluginExecution.getValue("crawlers").retrievalIntelligence.cloudBudgetMicros)
    }
}
