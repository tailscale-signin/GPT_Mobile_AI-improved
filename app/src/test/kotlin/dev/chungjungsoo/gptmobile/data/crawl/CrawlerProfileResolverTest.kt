package dev.chungjungsoo.gptmobile.data.crawl

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.CrawlerIntelligenceSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class CrawlerProfileResolverTest {
    @Test fun duplicateActiveGatewayCannotSilentlySelectAnotherDestination() {
        val active = PlatformV2(id = 1, uid = "active", name = "Active Gateway", compatibleType = ClientType.LLAMA, apiUrl = "http://127.0.0.1:8080/v1", model = "fixture")
        val other = active.copy(id = 3, uid = "other", name = "Other Gateway")
        for (duplicate in listOf(active.copy(id = 2), active.copy(id = 2, enabled = false))) {
            val profiles = listOf(active, duplicate, other)
            val automatic = CrawlerProfileResolver.resolve(CrawlerIntelligenceSettings(), profiles, active)
            assertNull(automatic.worker)
            assertNull(automatic.gateway)
            assertNotNull(automatic.reason)

            val namedDuplicate = CrawlerProfileResolver.resolve(CrawlerIntelligenceSettings(defaultProfileUid = active.uid), profiles, active)
            assertNull(namedDuplicate.worker)
            assertNotNull(namedDuplicate.reason)

            val namedOther = CrawlerProfileResolver.resolve(CrawlerIntelligenceSettings(defaultProfileUid = other.uid), profiles, active)
            assertEquals(other, namedOther.worker)
            assertEquals(other, namedOther.gateway)
            assertNull(namedOther.reason)

            val cloud = active.copy(id = 4, uid = "cloud", compatibleType = ClientType.OPENAI, apiUrl = "https://api.openai.com/v1")
            val namedCloud = CrawlerProfileResolver.resolve(
                CrawlerIntelligenceSettings(defaultProfileUid = cloud.uid, allowCloudProcessing = true),
                profiles + cloud,
                active
            )
            assertEquals(cloud, namedCloud.worker)
            assertNull(namedCloud.gateway)
            assertNotNull(namedCloud.reason)

            val activeOther = CrawlerProfileResolver.resolve(CrawlerIntelligenceSettings(), profiles, other)
            assertEquals(other, activeOther.worker)
            assertNull(activeOther.reason)
        }
    }
}
