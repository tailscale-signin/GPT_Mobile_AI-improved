package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentRunEvent
import dev.chungjungsoo.gptmobile.data.agent.AgentRunLimits
import dev.chungjungsoo.gptmobile.data.agent.AgentRunner
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ProgressiveToolCatalog
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolObservationRetention
import dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect
import dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffects
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.withRequestedPhotos
import dev.chungjungsoo.gptmobile.data.context.LocalContextPlanner
import dev.chungjungsoo.gptmobile.data.diagnostics.AmpleDiagnosticMemory
import dev.chungjungsoo.gptmobile.data.model.PluginExecutionSettings
import dev.chungjungsoo.gptmobile.data.photos.FreePhotoSearchTest
import dev.chungjungsoo.gptmobile.data.photos.PhotoIntent
import dev.chungjungsoo.gptmobile.data.photos.PhotoRequest
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ShowPhotosToolTest {
    @get:Rule val diagnosticMemory = AmpleDiagnosticMemory()
    private val fixtures = FreePhotoSearchTest()
    private val nextId = AtomicInteger(1)
    private val requests = java.util.Collections.synchronizedList(mutableListOf<PhotoRequest>())

    private fun tool(allowed: suspend () -> Boolean = { true }, empty: (String) -> Boolean = { false }) = ShowPhotosTool(
        settings = { PluginExecutionSettings() },
        allowed = allowed,
        open = {
            PhotoLookup(
                search = { request, _ ->
                    requests += request
                    if (empty(request.query)) null else fixtures.series(nextId.getAndAdd(4), source = requireNotNull(request.source))
                },
                preview = { it.copy(thumbnail = "", previewId = it.page.substringAfterLast('/')) }
            )
        }
    )

    private fun arguments(vararg subjects: String, each: Int? = null) = buildJsonObject {
        put("subjects", JsonArray(subjects.map(::JsonPrimitive)))
        each?.let { put("per_subject", it) }
    }

    private fun AgentToolResult.json() = (content as ToolResultContent.Json).value.jsonObject

    @Test
    fun theModelLearnsWhatIsAvailableButNeverReceivesSearchResults() = runBlocking {
        val result = MeasuredAgentTool(tool()).execute("call", arguments("Eiffel Tower (Paris)", "Montmartre, Paris"))
        assertFalse(result.isError)
        assertEquals(listOf("Eiffel Tower Paris", "Montmartre, Paris"), result.photos.map { it.title })
        assertTrue(result.photos.all { it.photos.size == 4 })
        val shown = result.json().getValue("available").jsonArray.map { it.jsonObject.getValue("subject").jsonPrimitive.content }
        assertEquals(result.photos.map { it.title }, shown)
        assertEquals("UNVERIFIED", result.json().getValue("delivery_status").jsonPrimitive.content)
        val wire = result.json().toString()
        for (hidden in listOf("http", "example.org", "Picture 1", "previewId")) assertFalse(hidden, hidden in wire)
        // Every wrapper between the tool and the chat keeps the rows.
        assertEquals(result.photos, ToolObservationRetention.bound(result).photos)
    }

    @Test
    fun theRealAgentLoopDeliversPhotosToTheChatAndOnlyAReceiptToTheProvider() = runBlocking {
        val replay = mutableListOf<String>()
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                if (exchanges.isEmpty()) {
                    assertTrue(tools.any { it.name == ShowPhotosTool.NAME })
                    emit(ProviderEvent.ToolCall("photos-1", ShowPhotosTool.NAME, arguments("Paris, France")))
                } else {
                    replay += exchanges.flatMap { it.results }.map { (it.content as ToolResultContent.Json).value.toString() }
                    emit(ProviderEvent.TextDelta("Paris is a low city of pale stone."))
                }
                emit(ProviderEvent.Completed)
            }
        }
        val events = AgentRunner(AgentRunLimits(maxRounds = 3)).run(provider, listOf(MeasuredAgentTool(tool()))).toList()
        val finished = events.filterIsInstance<AgentRunEvent.ToolFinished>().single().result
        assertFalse(finished.isError)
        assertEquals("Paris, France", finished.photos.single().title)
        assertEquals(4, finished.photos.single().photos.size)
        assertTrue(replay.single().contains("screen delivery is not verified"))
        assertFalse(replay.single().contains("can already see these photos"))
        assertFalse(replay.single().contains("example.org"))
    }

    @Test
    fun oneSubjectAndOnePhotoStaysOnePhoto() = runBlocking {
        val result = tool().execute("call", arguments("Mars", each = 1))
        assertEquals(1, result.photos.single().photos.size)
        assertEquals(1, requests.size)
    }

    @Test
    fun fastAnswerOptimizationKeepsTheNativePhotoRouteForHelpfulAndRequestedPrompts() {
        val native = ResolvedAgentTool(tool(), null, "Photos", ShowPhotosTool.NAME, ShowPhotosTool.NAME)
        val remote = native.copy(connectionUid = "remote")
        assertTrue(listOf(native).offerAnswerPhotos(PhotoIntent.HELPFUL))
        assertTrue(listOf(native).offerAnswerPhotos(PhotoIntent.REQUESTED))
        assertFalse(listOf(native).offerAnswerPhotos(PhotoIntent.NONE))
        assertFalse(listOf(remote).offerAnswerPhotos(PhotoIntent.HELPFUL))
        assertFalse(emptyList<ResolvedAgentTool>().offerAnswerPhotos(PhotoIntent.REQUESTED))
    }

    @Test
    fun lowerEffortsDefaultToSmallerGalleriesWithoutOverridingExplicitCounts() = runBlocking {
        for ((effort, expected) in listOf(IntelligenceEffort.INSTANT to 1, IntelligenceEffort.FAST to 2)) {
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(effort))
            val result = withContext(policy) { tool().execute("call", arguments("Rome")) }
            assertEquals(expected, result.photos.single().photos.size)
        }
        val explicit = withContext(requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.INSTANT))) {
            tool().execute("call", arguments("Rome", each = 2))
        }
        assertEquals(2, explicit.photos.single().photos.size)
    }

    @Test
    fun privateUnsafeOrLinkedSubjectsNeverReachASearchEngine() = runBlocking {
        for (subject in listOf("my home", "joe@example.com", "https://example.org/a", "leaked nudes", "passport 12345678", "x")) {
            val result = tool().execute("call", arguments(subject))
            assertTrue(subject, result.isError && !result.dispatched && result.photos.isEmpty())
            assertEquals("PHOTO_SUBJECT_REQUIRED", result.errorCode)
        }
        assertTrue(requests.isEmpty())
    }

    @Test
    fun missingSubjectsAreReportedAndAnEmptySearchIsNotAFailure() = runBlocking {
        val partial = tool(empty = { "Atlantis" in it }).execute("call", arguments("Rome", "Atlantis"))
        assertEquals(listOf("Rome"), partial.photos.map { it.title })
        assertEquals("Atlantis", partial.json().getValue("not_found").jsonArray.single().jsonPrimitive.content)
        val none = tool(empty = { true }).execute("call", arguments("Atlantis"))
        assertFalse(none.isError)
        assertTrue(none.photos.isEmpty())
        assertTrue("No photos were available" in none.json().getValue("next").jsonPrimitive.content)
    }

    @Test
    fun messageLevelWebChoicesAndRevokedPermissionBlockTheSearch() = runBlocking {
        val denied = listOf(
            AdaptiveWebSearch.forEffort(IntelligenceEffort.PRO, searchAllowed = false),
            AdaptiveWebSearch.forEffort(IntelligenceEffort.PRO, rules = WebTurnRules(allowedLinks = setOf("https://example.org"))),
            AdaptiveWebSearch.forEffort(IntelligenceEffort.PRO, rules = WebTurnRules(includeUndated = false)),
            AdaptiveWebSearch.forEffort(IntelligenceEffort.PRO, rules = WebTurnRules(avoid = listOf("builtin-duckduckgo")))
        )
        for (policy in denied) {
            val result = withContext(requireNotNull(policy)) { tool().execute("call", arguments("Rome")) }
            assertEquals("PHOTO_SEARCH_UNAVAILABLE", result.errorCode)
        }
        assertEquals("PHOTO_SEARCH_UNAVAILABLE", tool(allowed = { false }).execute("call", arguments("Rome")).errorCode)
        assertTrue(requests.isEmpty())
        val reviewed = AdaptiveWebSearch.forEffort(IntelligenceEffort.PRO, rules = WebTurnRules(publicQuery = "Lisbon"))
        withContext(requireNotNull(reviewed)) { tool().execute("call", arguments("Rome")) }
        assertTrue(requests.isNotEmpty() && requests.all { it.query == "Lisbon" })
    }

    @Test
    fun anEarlierWebSearchCannotSpendTheAnswersPhotos() = runBlocking {
        val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.BALANCED))
        while (policy.reserveSearch()) Unit
        val result = withContext(policy) { tool().execute("call", arguments("Rome")) }
        assertEquals(1, result.photos.single().photos.size)
    }

    @Test
    fun effortBoundsTheRowsAndRepeatedCallsCannotRefillThem() = runBlocking {
        val names = arrayOf("Rome", "Oslo", "Lima", "Cairo", "Quito", "Kyoto")
        for ((effort, rows) in mapOf(IntelligenceEffort.INSTANT to 1, IntelligenceEffort.FAST to 2, IntelligenceEffort.BALANCED to 1, IntelligenceEffort.ULTRA to 6)) {
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(effort))
            val photos = tool()
            val first = withContext(policy) { photos.execute("one", arguments(*names)) }
            assertEquals("$effort", rows, first.photos.size)
            val again = withContext(policy) { photos.execute("two", arguments("Delhi")) }
            assertEquals("PHOTO_LIMIT_REACHED", again.errorCode)
        }
        val repeat = tool()
        repeat.execute("one", arguments("Rome"))
        assertEquals("PHOTO_ALREADY_SHOWN", repeat.execute("two", arguments("rome")).errorCode)
    }

    @Test
    fun aFailedLookupIsARetryableReadAndNeverAnUnknownAction() {
        assertEquals(ToolOperationEffect.READ_ONLY, ToolOperationEffects.of(tool()))
        assertEquals(ToolOperationEffect.READ_ONLY, MeasuredAgentTool(tool()).operationEffect)
    }

    private fun other(name: String, description: String) = AgentToolDefinition(name, description, Json.parseToJsonElement("""{"type":"object","properties":{"query":{"type":"string"}}}""") as JsonObject)

    /** The catalog from the reported chat, where the model searched for an image tool twice and found none. */
    private val installed = listOf(
        other("mcp__brave_search__discover_tools", "Find tools by describing the data or task. Use when you need to browse, search, look up, or discover what tools exist."),
        other("amazon_search__free_native", "Search Amazon Canada, US, UK or France products using one public results page."),
        other("mcp__jina_mcp__search_arxiv", "Search arXiv preprints."),
        other("mcp__jina_mcp__search_jina_blog", "Search Jina AI's news and blog."),
        other("mcp__jina_mcp__search_ssrn", "Search SSRN working papers."),
        other("web_search", "Search selected compatible engines within shared permissions and budgets."),
        other("read_url", "Read a public page."),
        other("news", "News search."),
        other("airbnb", "Search places to stay.")
    )

    @Test
    fun theReportedPromptsReceiveThePhotoToolInTheFirstRound() {
        val definitions = installed + tool().definition
        for (prompt in listOf("Could you show me photos?", "Show me picture france paris", "How does paris look like?")) {
            val catalog = ProgressiveToolCatalog(definitions, prompt)
            assertTrue(prompt, catalog.selected(definitions + catalog.definition).any { it.name == ShowPhotosTool.NAME })
            assertTrue(prompt, LocalContextPlanner.relevantTools(prompt, definitions).any { it.name == ShowPhotosTool.NAME })
        }
        for (prompt in listOf("Show me how to sort a list", "What's the capital of Peru?")) {
            val catalog = ProgressiveToolCatalog(definitions, prompt)
            assertFalse(prompt, catalog.selected(definitions + catalog.definition).any { it.name == ShowPhotosTool.NAME })
            assertFalse(prompt, LocalContextPlanner.relevantTools(prompt, definitions).any { it.name == ShowPhotosTool.NAME })
        }
    }

    @Test
    fun discoveryFindsThePhotoToolFirst() = runBlocking {
        val definitions = installed + tool().definition
        for (query in listOf("image search photos pictures", "image search pictures photos")) {
            val catalog = ProgressiveToolCatalog(definitions, "Tell me something")
            val found = catalog.execute("find", buildJsonObject { put("query", query) }).json()
            assertEquals(ShowPhotosTool.NAME, found.getValue("available_next_round").jsonArray.first().jsonObject.getValue("name").jsonPrimitive.content)
        }
    }

    private fun answer(events: List<AgentRunEvent>) = events.filterIsInstance<AgentRunEvent.Provider>().map { it.event }.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text }

    @Test
    fun aDraftThatOnlyLinksToPicturesIsReplacedByRealPhotos() = runBlocking {
        val rounds = mutableListOf<Int>()
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                rounds += exchanges.size
                if (exchanges.isEmpty()) {
                    emit(ProviderEvent.TextDelta("Here you go: ![Eiffel Tower](https://images.example/a.jpg) "))
                    emit(ProviderEvent.TextDelta("![Montmartre](https://images.example/b.jpg)"))
                } else {
                    emit(ProviderEvent.TextDelta("Two views of Paris."))
                }
                emit(ProviderEvent.Completed)
            }
        }
        val events = AgentRunner(AgentRunLimits(maxRounds = 4)).run(provider.withRequestedPhotos(PhotoIntent.REQUESTED), listOf(MeasuredAgentTool(tool()))).toList()
        val photos = events.filterIsInstance<AgentRunEvent.ToolFinished>().single().result.photos
        assertEquals(listOf("Eiffel Tower", "Montmartre"), photos.map { it.title })
        assertEquals("Two views of Paris.", answer(events))
        assertEquals(listOf(0, 1), rounds)
    }

    @Test
    fun aPhotoRequestAsksForItsToolWhenOnlyTheDirectoryArrivedInTime() = runBlocking {
        val photos = tool()
        val directory = ProgressiveToolCatalog(emptyList(), "Display it in app", acquireCold = { _, _ -> listOf(photos.definition) })
        val offered = mutableListOf<List<String>>()
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                offered += tools.map { it.name }
                if (exchanges.none { exchange -> exchange.calls.any { it.name == ShowPhotosTool.NAME } }) {
                    emit(ProviderEvent.ToolCall("photos-1", ShowPhotosTool.NAME, arguments("Lisbon")))
                } else {
                    emit(ProviderEvent.TextDelta("Lisbon from the river."))
                }
                emit(ProviderEvent.Completed)
            }
        }
        val events = AgentRunner(AgentRunLimits(maxRounds = 5)).run(
            provider.withRequestedPhotos(PhotoIntent.REQUESTED),
            listOf(directory),
            dynamicTools = { listOf(directory, MeasuredAgentTool(photos)) },
            selectDefinitions = directory::selected
        ).toList()
        // The model's first round already holds the photo tool. It never has to guess that one exists.
        assertTrue(offered.first().toString(), ShowPhotosTool.NAME in offered.first())
        assertEquals(2, offered.size)
        assertEquals("Lisbon", events.filterIsInstance<AgentRunEvent.ToolFinished>().last().result.photos.single().title)
        assertEquals("Lisbon from the river.", answer(events))
    }

    @Test
    fun otherAnswersAndAnswersWithoutPicturesPassThroughUnchanged() = runBlocking {
        val links = "![Eiffel Tower](https://images.example/a.jpg)"
        for ((intent, text) in listOf(PhotoIntent.NONE to links, PhotoIntent.HELPFUL to links, PhotoIntent.REQUESTED to "Which city do you mean?")) {
            val provider = object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    assertTrue(exchanges.isEmpty())
                    emit(ProviderEvent.TextDelta(text))
                    emit(ProviderEvent.Completed)
                }
            }
            val events = AgentRunner(AgentRunLimits(maxRounds = 3)).run(provider.withRequestedPhotos(intent), listOf(MeasuredAgentTool(tool()))).toList()
            assertEquals(text, answer(events))
            assertTrue(events.none { it is AgentRunEvent.ToolFinished })
        }
        assertEquals(0, requests.size)
    }

    @Test
    fun automaticEditorialPhotosRequireCorroboratedPublicRole() {
        fun source(url: String, title: String) = buildJsonObject {
            put("url", JsonPrimitive(url))
            put("title", JsonPrimitive(title))
        }
        val first = source("https://example.org/one", "Hulk Hogan wrestler remembered")
        val second = source("https://example.net/two", "WWE wrestler Hulk Hogan")
        val samePublisher = source("https://example.org/two", "WWE wrestler Hulk Hogan")
        val task = "Is Hulk Hogan dead?"
        assertNull(AutomaticEditorialPhotos.plan(task, listOf(first, samePublisher), IntelligenceEffort.ULTRA))
        assertNull(AutomaticEditorialPhotos.plan(task, listOf(first), IntelligenceEffort.INSTANT))
        assertNotNull(AutomaticEditorialPhotos.plan(task, listOf(first, second), IntelligenceEffort.INSTANT))
        val ultra = AutomaticEditorialPhotos.plan(task, listOf(first, second), IntelligenceEffort.ULTRA)
        assertEquals(1, ultra?.get("subjects")?.jsonArray?.size)
        assertEquals("1", ultra?.get("per_subject").toString())
        val pro = AutomaticEditorialPhotos.plan(task, listOf(first, second), IntelligenceEffort.PRO)
        assertEquals(1, pro?.get("subjects")?.jsonArray?.size)
        assertEquals("1", pro?.get("per_subject").toString())
        val biography = AutomaticEditorialPhotos.plan("Who was Hulk Hogan?", listOf(first, second), IntelligenceEffort.ULTRA)
        assertEquals(2, biography?.get("subjects")?.jsonArray?.size)
        assertEquals("4", biography?.get("per_subject").toString())
        assertNull(AutomaticEditorialPhotos.plan("Is my friend dead?", listOf(first, second), IntelligenceEffort.ULTRA))
        assertNull(AutomaticEditorialPhotos.plan("Is Hulk Hogan dead? No photos", listOf(first, second), IntelligenceEffort.ULTRA))
    }
}
