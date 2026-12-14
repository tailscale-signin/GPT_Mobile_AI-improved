package dev.chungjungsoo.gptmobile.data.workspace

import dev.chungjungsoo.gptmobile.data.model.CrawlerIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.model.CrawlerProcessingStrategy
import dev.chungjungsoo.gptmobile.data.model.PluginExecutionSettings
import org.junit.Assert.assertEquals
import org.junit.Test

class CrawlerPluginConfigurationTest {
    @Test fun legacyPortableDefaultsKeepTheirTwentyPageCeiling() {
        val restored = PluginConfiguration.decode("""{"schemaVersion":1,"plugins":{"crawlers":{}}}""").plugins.getValue("crawlers")
        assertEquals(20, restored.crawlerMaxPages)
        assertEquals(20, restored.crawlerIntelligence.maxPages)
    }

    @Test fun explicitNewSettingsKeepProfileStrategyAndIntegerBudgetOnExport() {
        val settings = PluginExecutionSettings(crawlerIntelligence = CrawlerIntelligenceSettings(defaultProfileUid = "saved-gateway", strategy = CrawlerProcessingStrategy.DEEP, cloudBudgetMicros = 275_001))
        val restored = PluginConfiguration.decode(PluginConfiguration.export(mapOf("crawlers" to settings), emptyList())).plugins.getValue("crawlers")
        assertEquals(settings, restored)
        assertEquals(100, restored.crawlerMaxPages)
    }
}
