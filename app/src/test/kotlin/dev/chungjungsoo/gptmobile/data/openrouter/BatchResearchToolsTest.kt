package dev.chungjungsoo.gptmobile.data.openrouter

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ResearchAcquisitionContext
import dev.chungjungsoo.gptmobile.data.agent.ResearchBudget
import dev.chungjungsoo.gptmobile.data.agent.ResearchRunLedger
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.ReadUrlTool
import dev.chungjungsoo.gptmobile.data.crawl.CrawlerRequestPolicy
import dev.chungjungsoo.gptmobile.data.crawl.CrawlerRobotsRequest
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection
import dev.chungjungsoo.gptmobile.data.model.ProfileBehaviorSettings
import dev.chungjungsoo.gptmobile.data.model.ResearchContentScope
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.model.WebSearchMode
import dev.chungjungsoo.gptmobile.data.model.WebSearchOptions
import dev.chungjungsoo.gptmobile.data.research.text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34, 36])
class BatchResearchToolsTest {
    private val profile = PlatformV2(name = "Research", uid = "research", providerConnectionUid = "router")
    private val features = AppFeatureSettings(
        openRouterBatchProcessing = true,
        ultraIntelligenceEnabled = true,
        profileBehavior = mapOf(profile.uid to ProfileBehaviorSettings(academicSourcesAllowed = true))
    ).withToolPluginEnabled(ToolPluginId.DEEP_RESEARCH, true)
        .withProfileToolPluginEnabled(profile.uid, ToolPluginId.DEEP_RESEARCH, true)

    private fun fake(name: String, invoke: suspend (JsonObject) -> JsonObject) = object : AgentTool {
        override val definition = if (name == "read_url") ReadUrlTool().definition else AgentToolDefinition(name, "Test response", JsonObject(emptyMap()))
        override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
            check(currentCoroutineContext()[ResearchAcquisitionContext] != null)
            return AgentToolResult(callId, ToolResultContent.Json(invoke(arguments)), false)
        }
    }

    private fun session(
        access: BatchToolAccess,
        read: AgentTool = fake("read_url") { error("Unexpected read") },
        live: () -> Boolean = { true }
    ): BatchNativeSession {
        val web = fake("web_search") {
            assertEquals("graphics", it.text("query"))
            buildJsonObject {
                put(
                    "results",
                    buildJsonArray {
                        for (url in listOf("https://localhost/feed", "https://site.com/?token=secret", "https://site.com/one", "https://site.com/one")) {
                            add(buildJsonObject { put("url", url) })
                        }
                    }
                )
            }
        }
        val papers = fake("deep_research_search_papers") {
            Json.parseToJsonElement(
                """{"papers":[{"paperId":"q","canonicalUrl":"https://site.com/q","isRetracted":true},{"paperId":"p","canonicalUrl":"https://site.com/p","abstract":"Findings"}]}"""
            ) as JsonObject
        }
        val paperRead = fake("deep_research_read_paper") {
            assertEquals("p", it.text("identifier"))
            buildJsonObject {
                put("paperId", "p")
                put("retrievalStatus", "abstract_only")
                put("text", "Research findings")
            }
        }
        val budget = ResearchBudget(1, ledger = ResearchRunLedger("run", access.plan.limits))
        return BatchNativeSession(access, "run", budget, false, web, read, papers, paperRead) { live() }
    }

    @Test
    fun approvedResearchScopeControlsEveryPreset() = runBlocking<Unit> {
        for (effort in IntelligenceEffort.entries) {
            for (scope in ResearchContentScope.entries) {
                val selection = MultiSearchResearchSelection(scope = scope).withEffortPreset(effort)
                val access = BatchToolAccess(features, profile, ChatMcpToolConfig(research = selection), selection, 150, 12)
                assertEquals(effort, access.effort)
                assertEquals(scope != ResearchContentScope.PAPERS_ONLY, access.webAllowed())
                assertEquals(scope != ResearchContentScope.WEB_ONLY, access.papersAllowed("search_papers"))
                val session = session(access)
                if (scope != ResearchContentScope.PAPERS_ONLY) {
                    assertEquals("https://site.com/one", session.search("graphics", false, 10).single().url)
                } else {
                    assertNull(session.read("https://other.com/arbitrary"))
                }
                if (scope != ResearchContentScope.WEB_ONLY) {
                    val item = session.search("graphics", true, 10).single()
                    assertEquals("https://site.com/p", item.url)
                    assertEquals("Abstract only. Research findings", session.read(item.url))
                }
                session.close()
            }
        }
    }

    @Test
    fun webReaderHonorsRobotsAndStopsWhenPermissionChanges() = runBlocking<Unit> {
        var live = true
        var acquired = 0
        var robotsChecked = 0
        val reader = fake("read_url") { args ->
            val robots = currentCoroutineContext()[CrawlerRobotsRequest]
            if (robots != null) {
                robotsChecked++
                robots.capture("User-agent: *\nDisallow: /blocked\n".toByteArray(), true)
                JsonObject(emptyMap())
            } else {
                val url = args.text("url")
                checkNotNull(currentCoroutineContext()[CrawlerRequestPolicy]).validate(url)
                acquired++
                buildJsonObject {
                    put("url", url)
                    put("content", "Usable evidence")
                }
            }
        }
        val enabled = features.withToolPluginEnabled(ToolPluginId.CRAWLERS, true)
            .withProfileToolPluginEnabled(profile.uid, ToolPluginId.CRAWLERS, true)
        val access = BatchToolAccess(enabled, profile, ChatMcpToolConfig(), null, 5, 2)
        assertTrue(access.useCrawler)
        val session = session(access, reader) { live }
        assertEquals("Usable evidence", session.read("https://site.com/public"))
        assertTrue(runCatching { session.read("https://site.com/blocked") }.isFailure)
        assertTrue(runCatching { session.search("my password is confidential", false, 3) }.isFailure)
        live = false
        assertTrue(runCatching { session.read("https://site.com/revoked") }.isFailure)
        assertEquals(1, acquired)
        assertEquals(1, robotsChecked)
        session.close()
        live = true
        assertTrue(runCatching { session.search("graphics", false, 3) }.isFailure)
    }

    @Test
    fun approvedPapersStaySeparateFromWebAndRequireTheResearchGrant() = runBlocking<Unit> {
        val selection = MultiSearchResearchSelection(scope = ResearchContentScope.PAPERS_ONLY).withEffortPreset(IntelligenceEffort.FAST)
        val config = ChatMcpToolConfig(research = selection, webSearch = WebSearchOptions(mode = WebSearchMode.OFF))
        val papersOnly = features.withToolPluginEnabled(ToolPluginId.WEB_SEARCH, false).withToolPluginEnabled(ToolPluginId.READ_URL, false)
        val access = BatchToolAccess(papersOnly, profile, config, selection, 5, 2)
        assertFalse(access.webAllowed())
        assertFalse(access.canRead)
        val session = session(access)
        assertTrue(runCatching { session.search("graphics", false, 3) }.isFailure)
        assertEquals("Abstract only. Research findings", session.read(session.search("graphics", true, 3).single().url))
        session.close()
        val noConsent = papersOnly.copy(profileBehavior = papersOnly.profileBehavior.mapValues { it.value.copy(academicSourcesAllowed = false) })
        assertFalse(BatchToolAccess(noConsent, profile, config, selection, 5, 2).papersAllowed("search_papers"))
        assertThrows(IllegalStateException::class.java) {
            BatchToolAccess(papersOnly.withToolPluginEnabled(ToolPluginId.WEB_ACCESS, false), profile, config, selection, 5, 2)
        }
    }

    @Test
    fun filtersAndLogicalCallsRemainBoundForTheWholeRun() = runBlocking<Unit> {
        val options = WebSearchOptions(query = "graphics", includeDomains = listOf("site.com"))
        val config = ChatMcpToolConfig(webSearch = options, maxToolCalls = 1)
        val access = BatchToolAccess(features, profile, config, null, 5, 2)
        val session = session(access)
        assertEquals("https://site.com/one", session.search("must be replaced", false, 4).single().url)
        assertTrue(runCatching { session.search("graphics", false, 4) }.isFailure)
        session.close()
    }

    @Test
    fun resumedToolSessionRetainsPhysicalAndLogicalCharges() = runBlocking<Unit> {
        val access = BatchToolAccess(features, profile, ChatMcpToolConfig(maxToolCalls = 1), null, 5, 2)
        val previous = ResearchRunLedger("resume", access.plan.limits)
        assertTrue(previous.charge(logical = 1, physical = 1, downloaded = 50))
        val checkpoint = BatchAcquisition(0, runId = "resume", usage = previous.snapshot())
        val ledger = ResearchRunLedger(checkpoint.runId, access.plan.limits)
        ledger.restore(requireNotNull(checkpoint.usage))
        val unused = fake("web_search") { error("A resumed request cannot exceed the call limit.") }
        val resumed = BatchNativeSession(access, "resume", ResearchBudget(1, ledger = ledger), false, unused, unused, unused, unused) { true }
        assertTrue(runCatching { resumed.search("graphics", false, 1) }.isFailure)
        assertEquals(1L, resumed.usage().logical)
        assertEquals(1L, resumed.usage().physical)
        assertEquals(50L, resumed.usage().downloaded)
        resumed.close()
    }

    @Test
    fun cancelledSearchKeepsReservedCallsBytesAndTime() = runBlocking<Unit> {
        val access = BatchToolAccess(features, profile, ChatMcpToolConfig(maxToolCalls = 1), null, 5, 2)
        var reserved: ResearchRunLedger.State? = null
        val ledger = ResearchRunLedger("stop", access.plan.limits) { reserved = it }
        var saved = BatchAcquisition(0, runId = "stop")
        var dispatches = 0
        val tool = fake("web_search") {
            check(saved.dispatchPending)
            dispatches++
            check(ledger.charge(physical = 1, downloaded = 50, activeMillis = 1))
            throw CancellationException("Stop after dispatch")
        }
        val session = BatchNativeSession(
            access, "stop", ResearchBudget(1, ledger = ledger), false, tool, tool, tool, tool,
            reservedUsage = { reserved }
        ) { true }
        val failure = runCatching {
            acquireBatch("Research graphics", saved, session) { next, _ -> saved = next }
        }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertEquals(1, dispatches)
        assertFalse(saved.dispatchPending)
        val billed = requireNotNull(saved.usage)
        assertEquals(reserved, billed)
        assertEquals(1L, billed.logical)
        assertEquals(1L, billed.physical)
        assertTrue(billed.downloaded >= 50L && billed.activeMillis >= 1L)
        session.close()

        val restored = ResearchRunLedger("stop", access.plan.limits)
        restored.restore(billed)
        val resumed = BatchNativeSession(access, "stop", ResearchBudget(1, ledger = restored), false, tool, tool, tool, tool) { true }
        assertTrue(runCatching { resumed.search("graphics", false, 1) }.isFailure)
        assertEquals(1L, resumed.usage().logical)
        assertEquals(1, dispatches)
        resumed.close()
    }

    @Test
    fun standaloneNeverBorrowsAnotherConnectionsProfileOrConsent() {
        assertNull(batchToolProfile(listOf(profile), null, "different", listOf(profile.uid)))
        val other = profile.copy(uid = "other")
        assertThrows(IllegalStateException::class.java) {
            batchToolProfile(listOf(profile, other), null, "router", emptyList())
        }
        assertEquals(profile, batchToolProfile(listOf(profile, other), null, "router", listOf(profile.uid)))
        assertThrows(IllegalStateException::class.java) {
            BatchToolAccess(features, profile.copy(disableRemoteTools = true), ChatMcpToolConfig(), null, 5, 2)
        }
        val standalone = BatchToolAccess(features, null, ChatMcpToolConfig(), null, 5, 2)
        assertTrue(standalone.webAllowed())
        assertFalse(standalone.papersAllowed("search_papers"))
        val disabled = features.withToolPluginEnabled(ToolPluginId.WEB_SEARCH, false)
        assertFalse(BatchToolAccess(disabled, profile, ChatMcpToolConfig(), null, 5, 2).webAllowed())
    }

    @Test
    fun linksOnlyAndApprovedDomainsConstrainAllReads() {
        val url = "https://site.com/approved"
        val options = WebSearchOptions(mode = WebSearchMode.LINKS_ONLY, includeDomains = listOf("site.com"))
        val config = ChatMcpToolConfig(webSearch = options, webLinks = listOf(url))
        val access = BatchToolAccess(features, profile, config, null, 5, 2)
        val rules = access.rules(false)
        assertFalse(access.webAllowed())
        assertFalse(access.papersAllowed("search_papers"))
        assertTrue(access.siteAllowed(url, rules))
        assertFalse(access.siteAllowed("https://site.com/other", rules))
        assertFalse(access.siteAllowed("https://other.com/approved", rules))
    }
}
