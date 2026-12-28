package dev.chungjungsoo.gptmobile.data.repository

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearch
import dev.chungjungsoo.gptmobile.data.agent.tool.WebTurnRules
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import dev.chungjungsoo.gptmobile.data.dto.ApiState
import dev.chungjungsoo.gptmobile.data.model.PluginExecutionSettings
import dev.chungjungsoo.gptmobile.data.model.WebPhotoMode
import dev.chungjungsoo.gptmobile.data.model.WebSearchOptions
import dev.chungjungsoo.gptmobile.data.photos.FreePhotoPlan
import dev.chungjungsoo.gptmobile.data.photos.FreePhotoRoute
import dev.chungjungsoo.gptmobile.data.photos.FreePhotoSearchTest
import dev.chungjungsoo.gptmobile.data.photos.FreePhotoSource
import dev.chungjungsoo.gptmobile.data.photos.FreePhotoSources
import dev.chungjungsoo.gptmobile.data.photos.PhotoGroup
import dev.chungjungsoo.gptmobile.data.photos.PhotoHit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FreePhotoDeliveryTest {
    private val fixtures = FreePhotoSearchTest()
    private val nextId = AtomicInteger(1)
    private fun results() = fixtures.series(nextId.getAndAdd(4))

    @Test
    fun gatewayDownloadCountReflectsSingleRequestsAndSharedTurnLimits() {
        for (effort in IntelligenceEffort.entries) {
            val budget = requireNotNull(AdaptiveWebSearch.forEffort(effort))
            val config = PluginExecutionSettings(searchResults = 4, searchTotalResults = 24)
            val one = FreePhotoPlan.topics("One photo of Mars", effort)
            assertEquals(1, gatewayPreviewLimit(one, config, budget))
            val tour = FreePhotoPlan.topics("Pictures of France", effort)
            val share = (minOf(24, budget.sources) + tour.size - 1) / tour.size
            assertEquals(minOf(4, share), gatewayPreviewLimit(tour, config, budget))
            assertEquals(1, gatewayPreviewLimit(tour, config.copy(searchResults = 1), budget))
        }
    }

    @Test
    fun concurrentWidgetContinuationsCannotExceedTheAcceptedTransportCap() = runBlocking {
        val budget = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.PRO))
        assertTrue(budget.reserveSearch())
        val grants = PhotoContinuationBudget(budget, 2)
        assertEquals(1, List(6) { async { grants.reserve() } }.awaitAll().count { it })
        assertEquals(2, budget.usedSearches)
    }

    @Test
    fun routesEachNamedSourceThroughTheAcceptedProfilesAndTheDeliveryFlow() = runBlocking {
        var cases = 0
        var blocked = 0
        var gatewayCases = 0
        val modes = listOf("Single", "Multi", "Combined", "GitHub", "Research", "Gateway", "Voice", "Private", "Temporary")
        for (mode in modes) {
            val members = if (mode in listOf("Multi", "Combined")) listOf("one", "two") else listOf("one")
            for (effort in IntelligenceEffort.entries) {
                for (source in FreePhotoSource.entries) {
                    val prompt = "Search ${source.label} for pictures of Mars"
                    val route = requireNotNull(
                        FreePhotoRoute.resolve(
                            prompt, effort, members, { WebSearchOptions() }, enabled = true,
                            privateChat = mode == "Private", gatewayOnly = mode == "Gateway", combined = mode == "Combined", owner = "two"
                        )
                    )
                    cases++
                    val case = "$mode $effort $source"
                    assertEquals(case, mode == "Private", route.blocked != null)
                    if (route.blocked != null) {
                        blocked++
                        continue
                    }
                    assertEquals(case, mode == "Gateway", route.gatewayOnly)
                    if (route.gatewayOnly) gatewayCases++
                    assertEquals(if (mode == "Combined") listOf("two") else members, route.recipients)
                    for (uid in route.recipients) {
                        val budget = requireNotNull(AdaptiveWebSearch.forEffort(effort))
                        val events = flow<ApiState> {
                            val delivered = collectFreePhotoResults(
                                FreePhotoPlan.topics(prompt, effort), PluginExecutionSettings(), budget.rules, budget, budget.dispatches,
                                permitted = { uid in members },
                                search = {
                                    assertEquals(FreePhotoSources.request(source, "Mars"), it)
                                    fixtures.fixture(source)
                                },
                                preview = { it.copy(thumbnail = "", previewId = "memory-only") },
                                voiceLanguage = if (mode == "Voice") "pt-PT" else null
                            )
                            assertTrue(delivered)
                        }.toList().filterIsInstance<ApiState.Success>()
                        assertEquals(1, budget.usedSearches)
                        val group = requireNotNull(events.single { it.photoGroup != null }.photoGroup)
                        val photo = group.photos.single()
                        assertEquals(case, source.label, photo.provider)
                        assertEquals(case, "https://example.org/1", photo.page)
                        assertTrue(case, photo.thumbnail.isEmpty())
                        assertTrue(case, events.all { it.lineage.origin == OutputOrigin.APPLICATION_REPORT })
                        assertTrue(events.first().textChunk.isNotBlank())
                        if (mode == "Voice") assertEquals("Aqui estão as fotos que pediu.", events.single().textChunk)
                        if (mode == "Temporary") assertFalse(Json.encodeToString(events.first().photoGroup).contains("thumbnail"))
                    }
                }
            }
        }
        assertEquals(324, cases)
        assertEquals(36, blocked)
        assertEquals(36, gatewayCases)
    }

    @Test
    fun protectedWorkflowsAndPerProfileOptOutRemainInForce() {
        fun route(mode: WebPhotoMode, translation: Boolean = false, protected: Boolean = false, text: Boolean = false) = FreePhotoRoute.resolve(
            "Pictures of Mars",
            IntelligenceEffort.ULTRA,
            listOf("one"),
            { WebSearchOptions(photoMode = mode) },
            enabled = true,
            translation = translation,
            protectedWorkflow = protected,
            textOnly = text
        )
        assertTrue(route(WebPhotoMode.OFF) == null)
        assertTrue(route(WebPhotoMode.AUTO, protected = true) == null)
        assertTrue(route(WebPhotoMode.PHOTOS, protected = true)?.blocked != null)
        assertTrue(route(WebPhotoMode.PHOTOS, translation = true) == null)
        assertTrue(route(WebPhotoMode.AUTO, text = true) == null)
    }

    @Test
    fun gatewayRoutingCannotOverridePrivateOrProtectedTurns() {
        for (mode in listOf(WebPhotoMode.AUTO, WebPhotoMode.PHOTOS)) {
            fun route(privateChat: Boolean = false, protected: Boolean = false) = FreePhotoRoute.resolve(
                "Pictures of Mars", IntelligenceEffort.INSTANT, listOf("one"),
                { WebSearchOptions(photoMode = mode) }, enabled = true, privateChat = privateChat,
                gatewayOnly = true, protectedWorkflow = protected
            )
            val gateway = requireNotNull(route())
            assertTrue(gateway.gatewayOnly)
            assertTrue(gateway.blocked == null)
            assertTrue(route(privateChat = true)?.blocked != null)
            val protectedRoute = route(protected = true)
            assertTrue(protectedRoute == null || protectedRoute.blocked != null)
        }
    }

    @Test
    fun avoidedNamedProvidersNeverDispatchOrDiscloseTheSubjectToFallbacks() = runBlocking {
        for (source in FreePhotoSource.entries) {
            val effort = IntelligenceEffort.PRO
            val topics = FreePhotoPlan.topics("Search ${source.label} for pictures of Mars", effort)
            assertEquals(source, topics.single().source)
            for (id in listOf(source.name, source.label)) {
                val rules = WebTurnRules(avoid = listOf(id.lowercase()))
                val budget = requireNotNull(AdaptiveWebSearch.forEffort(effort, rules = rules))
                val events = flow<ApiState> {
                    val delivered = collectFreePhotoResults(
                        topics, PluginExecutionSettings(), rules, budget, budget.dispatches,
                        permitted = { true },
                        search = { throw AssertionError("Dispatched a blocked source or fallback") },
                        preview = { throw AssertionError("Preview requested for a blocked source") }
                    )
                    assertFalse(delivered)
                }.toList()
                assertTrue(events.isEmpty())
                assertEquals(0, budget.usedSearches)
            }
        }
    }

    @Test
    fun sixEffortLevelsDeliverAnOrderedTourThroughTheRealFlowCollector() = runBlocking {
        for (effort in IntelligenceEffort.entries) {
            val budget = requireNotNull(AdaptiveWebSearch.forEffort(effort))
            val topics = FreePhotoPlan.topics("Could you show me pictures of France?", effort)
            val events = flow<ApiState> {
                val delivered = collectFreePhotoResults(
                    topics,
                    PluginExecutionSettings(),
                    budget.rules,
                    budget,
                    budget.dispatches,
                    permitted = { true },
                    search = { fixtures.series(nextId.getAndAdd(4), source = requireNotNull(it.source)) },
                    preview = { it.copy(thumbnail = "", previewId = it.page.substringAfterLast('/')) }
                )
                assertTrue(delivered)
            }.toList().filterIsInstance<ApiState.Success>()
            val rows = events.mapNotNull { it.photoGroup }
            assertEquals(topics.map { it.title }, rows.map { it.title })
            assertEquals(topics.size, budget.usedSearches)
            assertEquals(FreePhotoSource.entries.take(topics.size).map { it.label }, rows.map { it.photos.first().provider })
            assertEquals(minOf(topics.size * 4, budget.sources), rows.sumOf { it.photos.size })
            assertTrue(events.all { it.lineage.origin == OutputOrigin.APPLICATION_REPORT })
            val answer = events.joinToString("") { it.textChunk }
            assertTrue(answer.contains("photos"))
            assertFalse(answer.contains("http"))
            assertFalse(answer.contains("photographer"))
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun stalledSecondSubjectLeavesTimeForFirstSubjectsPreviews() = runTest {
        val effort = IntelligenceEffort.FAST
        val budget = AdaptiveWebSearch(
            effort,
            dispatches = 2,
            pages = 0,
            sources = 4,
            timeoutMillis = 6_000,
            nanoTime = { testScheduler.currentTime * 1_000_000L }
        )
        val topics = FreePhotoPlan.topics("Show me pictures of France", effort)
        assertEquals(2, topics.size)
        val events = flow<ApiState> {
            val delivered = collectFreePhotoResults(
                topics,
                PluginExecutionSettings(),
                budget.rules,
                budget,
                2,
                permitted = { true },
                search = { request ->
                    if (request == FreePhotoSources.request(FreePhotoSource.BRAVE, topics[0].query)) results() else awaitCancellation()
                },
                preview = { it.copy(thumbnail = "", previewId = it.page) }
            )
            assertTrue(delivered)
        }.toList().filterIsInstance<ApiState.Success>()
        assertEquals(2, budget.usedSearches)
        assertEquals(topics.first().title, events.mapNotNull { it.photoGroup }.single().title)
        assertTrue(events.last().textChunk.contains("1 of 2 topics"))
        assertTrue(testScheduler.currentTime in 1L until budget.acquisitionTimeoutMillis)
    }

    @Test
    fun missingGrantBlockedPublisherOrRevocationReturnsNoGallery() = runBlocking {
        for (test in listOf("blocked", "empty", "revoked", "noPermission")) {
            val rules = WebTurnRules(exclude = if (test == "blocked") listOf("example.org") else emptyList())
            val budget = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.PRO, rules = rules))
            val searched = AtomicInteger()
            val previews = AtomicInteger()
            val events = flow<ApiState> {
                val delivered = collectFreePhotoResults(
                    FreePhotoPlan.approved("Paris"),
                    PluginExecutionSettings(),
                    rules,
                    budget,
                    1,
                    permitted = { test != "noPermission" && (test != "revoked" || searched.get() == 0) },
                    search = {
                        searched.incrementAndGet()
                        if (test == "empty") null else results()
                    },
                    preview = {
                        previews.incrementAndGet()
                        it.copy(previewId = it.page)
                    }
                )
                assertFalse(delivered)
            }.toList()
            assertTrue(events.isEmpty())
            assertEquals(if (test == "noPermission") 0 else 1, searched.get())
            if (test != "revoked") assertEquals(0, previews.get())
        }
    }

    @Test
    fun legacyDefaultsTurnOnlyPhotoModeAndMetadataSurviveSerialization() {
        val json = Json { encodeDefaults = true }
        assertEquals(WebPhotoMode.AUTO, json.decodeFromString<WebSearchOptions>("{}").photoMode)
        assertFalse(json.encodeToString(WebSearchOptions()).contains("photoMode"))
        val options = WebSearchOptions(query = "Paris", photoMode = WebPhotoMode.PHOTOS)
        assertEquals(options, json.decodeFromString<WebSearchOptions>(json.encodeToString(options)))
        assertEquals(WebPhotoMode.AUTO, options.forProfile().photoMode)
        assertEquals(WebPhotoMode.OFF, options.copy(photoMode = WebPhotoMode.OFF).forProfile().photoMode)
        val hit = PhotoHit("Paris", "https://preview.org/image", "https://example.org/source", "Author", "Check rights", "", FreePhotoSource.BRAVE.label, "opaque")
        val data = json.encodeToString(PhotoGroup("France", listOf(hit)))
        assertFalse(data.contains("preview.org"))
        assertEquals(hit.copy(thumbnail = ""), json.decodeFromString<PhotoGroup>(data).photos.single())
    }
}
