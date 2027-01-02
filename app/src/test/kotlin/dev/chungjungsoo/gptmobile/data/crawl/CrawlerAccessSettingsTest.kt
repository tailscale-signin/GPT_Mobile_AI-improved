package dev.chungjungsoo.gptmobile.data.crawl

import android.content.Context
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ResponseDetail
import dev.chungjungsoo.gptmobile.data.agent.tool.ReadUrlTool
import dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.PluginExecutionSettings
import dev.chungjungsoo.gptmobile.data.model.ProfileBehaviorSettings
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.model.WebSearchMode
import dev.chungjungsoo.gptmobile.data.model.WebSearchOptions
import io.mockk.every
import io.mockk.mockk
import java.nio.file.Files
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

    @Test fun emptyOrUnavailableReaderSelectionKeepsOnlyIndependentTools() {
        val context = mockk<Context>()
        val reader = ResolvedAgentTool(ReadUrlTool(), null, null, "read_url", "read_url")
        val existing = listOf(reader)
        val enabled = initial.copy(toolPluginStates = mapOf(ToolPluginId.CRAWLERS to true))
        assertTrue(enabled.isToolPluginEnabledForProfile("primary", ToolPluginId.CRAWLERS))
        for (selection in listOf(emptySet(), setOf(":jina_crawler_fetch"), setOf("removed:reader"))) {
            val features = enabled.copy(
                profileBehavior = mapOf("primary" to ProfileBehaviorSettings(crawlersEnabled = true, crawlerSelectionInitialized = true, crawlerToolIds = selection)),
                pluginExecution = mapOf(ToolPluginId.CRAWLERS to PluginExecutionSettings(crawlerNative = true, crawlerJina = false))
            )
            assertEquals(existing, CrawlerIntegration.attach(context, scope, features, existing) { true })
        }
    }

    @Test fun selectedNativeReaderStillExposesManagedResearch() {
        val directory = Files.createTempDirectory("crawler-admission").toFile()
        try {
            val context = mockk<Context>()
            every { context.filesDir } returns directory
            val features = initial.copy(
                toolPluginStates = mapOf(ToolPluginId.CRAWLERS to true),
                profileBehavior = mapOf("primary" to ProfileBehaviorSettings(crawlersEnabled = true, crawlerSelectionInitialized = true, crawlerToolIds = setOf(":read_url")))
            )
            val names = CrawlerIntegration.attach(context, scope, features, emptyList()) { true }.map { it.realToolName }
            assertTrue("crawler" in names)
            assertTrue("web_read" in names)
            assertTrue("web_research" in names)
            assertFalse("jina_crawler_fetch" in names)
        } finally {
            directory.deleteRecursively()
        }
    }
}
