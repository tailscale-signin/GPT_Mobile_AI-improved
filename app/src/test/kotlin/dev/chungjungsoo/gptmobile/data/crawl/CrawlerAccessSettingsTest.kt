package dev.chungjungsoo.gptmobile.data.crawl

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ResponseDetail
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ProfileBehaviorSettings
import dev.chungjungsoo.gptmobile.data.model.WebSearchMode
import dev.chungjungsoo.gptmobile.data.model.WebSearchOptions
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CrawlerAccessSettingsTest {
    private val profile = PlatformV2(uid = "primary", name = "Primary")
    private val initial = AppFeatureSettings(conversationIdentities = mapOf(17 to "original"))
    private val scope = CrawlScope("primary", 17, "17:1:12345", "unbound", true)

    private suspend fun revision(settings: AppFeatureSettings, selected: PlatformV2 = profile): String =
        crawlHash(settings.crawlerAccessSettings(selected).toString() + selected.toString())

    @Test fun effortAndLengthDoNotOrphanSavedJobsInEitherConversation() = runBlocking {
        val saved = scope.copy(revision = revision(initial))
        val context = CrawlerRunContext(saved)
        for (chatId in listOf(17, 38)) {
            for (level in IntelligenceEffort.entries) {
                for (detail in ResponseDetail.entries) {
                    val changed = initial.copy(
                        conversationIntelligenceEffort = mapOf(chatId to level),
                        conversationAnswerDetail = mapOf(chatId to detail)
                    )
                    assertTrue(changed.sameCrawlerAccessAs(initial))
                    assertEquals(saved, context.scopeFor(scope.copy(revision = revision(changed))))
                }
            }
        }
    }

    @Test fun changingOwnershipOrPermissionStillRejectsThePreviousNamespace() = runBlocking {
        val saved = scope.copy(revision = revision(initial))
        val context = CrawlerRunContext(saved)
        val blocked = initial.copy(
            profileBehavior = mapOf("primary" to ProfileBehaviorSettings(webSearch = WebSearchOptions(mode = WebSearchMode.OFF)))
        )
        assertFalse(blocked.sameCrawlerAccessAs(initial))
        val moved = initial.copy(conversationIdentities = mapOf(17 to "new"))
        for (candidate in listOf(
            saved.copy(revision = revision(blocked)),
            saved.copy(revision = revision(moved)),
            saved.copy(revision = revision(initial, profile.copy(model = "other"))),
            saved.copy(persistent = false),
            saved.copy(chatId = 38),
            saved.copy(profileUid = "other")
        )) {
            assertTrue(runCatching { context.scopeFor(candidate) }.isFailure)
        }
    }

    @Test fun previouslySavedRevisionRequiresTheExactLegacySettings() = runBlocking {
        val original = initial.copy(conversationIntelligenceEffort = mapOf(17 to IntelligenceEffort.DEEP))
        val legacy = scope.copy(revision = crawlHash(original.toString() + profile.toString()))
        assertNotEquals(legacy.revision, revision(original))
        withContext(CrawlerRunContext(legacy)) {
            assertEquals(legacy.revision, revision(original))
            assertNotEquals(legacy.revision, revision(original.copy(conversationIdentities = emptyMap())))
            assertNotEquals(legacy.revision, revision(original, profile.copy(model = "changed")))
        }
    }
}
