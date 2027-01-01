package dev.chungjungsoo.gptmobile.data.repository

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceExecutionOwner
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceTurnRoute
import dev.chungjungsoo.gptmobile.data.agent.ResponseDetail
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearch
import dev.chungjungsoo.gptmobile.data.agent.tool.MultiEngineSearchTool
import dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool
import dev.chungjungsoo.gptmobile.data.agent.tool.SearchCrawlStage
import dev.chungjungsoo.gptmobile.data.agent.tool.SearchEvidenceContract
import dev.chungjungsoo.gptmobile.data.agent.tool.SearchMergePolicy
import dev.chungjungsoo.gptmobile.data.agent.tool.admitSearchTransport
import dev.chungjungsoo.gptmobile.data.crawl.CrawlScope
import dev.chungjungsoo.gptmobile.data.crawl.CrawlStore
import dev.chungjungsoo.gptmobile.data.crawl.GatewayCrawlController
import dev.chungjungsoo.gptmobile.data.crawl.GatewayCrawlPlan
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.WebSearchMode
import dev.chungjungsoo.gptmobile.data.model.WebSearchOptions
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayWebSession
import dev.chungjungsoo.gptmobile.data.network.gateway.gatewayExclusiveLevel
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Exercise the real prompt permissions and transport budgets independently of Android rendering. */
class WebSearchDeliveryTest {
    private val url = "https://news.example.org/source"
    private val cases = listOf(
        Triple("Single", WebSearchOptions(mode = WebSearchMode.SEARCH), "Look up Canadian film history"),
        Triple("Multi", WebSearchOptions(query = "film archives", languageTag = "fr-CA"), "Compare film archives"),
        Triple("Combined", WebSearchOptions(avoidEngines = listOf("old")), "Compare two sources"),
        Triple("GitHub", WebSearchOptions(), "Search my repository for web search"),
        Triple("Research", WebSearchOptions(startDate = "2026-05-01", includeUndated = false), "Research film history"),
        Triple("Gateway", WebSearchOptions(maxCostMicrousd = 0L), "Research Canadian films"),
        Triple("Voice", WebSearchOptions(narrowMobile = true), "Search the web for film news"),
        Triple("Private", WebSearchOptions(mode = WebSearchMode.OFF), "Search the web for personal notes"),
        Triple("Temporary", WebSearchOptions(mode = WebSearchMode.LINKS_ONLY), "Read $url")
    )

    @Test fun sliderRoutesKeepOwnerPrivacyReviewAndEvidenceBoundaries() {
        val seen = mutableSetOf<Pair<String, IntelligenceEffort>>()
        val ordinary = IntelligenceExecutionOwner.ORDINARY
        val specialized = mapOf(
            "Research" to IntelligenceExecutionOwner.RESEARCH,
            "Combined" to IntelligenceExecutionOwner.COMBINED,
            "GitHub" to IntelligenceExecutionOwner.GITHUB,
            "Gateway" to IntelligenceExecutionOwner.GATEWAY
        )
        for ((name, options, prompt) in cases) {
            val web = WebTurnBindings.resolve(options.normalized(), prompt, options.limitedBy(mobile = true, metered = false, batterySaver = false))
            for ((index, effort) in IntelligenceEffort.orderedLevels.withIndex()) {
                val route = IntelligenceTurnRoute(
                    effort = IntelligenceEffort.fromSlider(index, ultraEnabled = true),
                    translation = false,
                    combined = name == "Combined",
                    repository = name == "GitHub",
                    gateway = name == "Gateway",
                    research = name == "Research",
                    spoken = name == "Voice"
                )
                val label = "$name / $effort"
                assertEquals(label, effort, route.effort)
                assertEquals(label, specialized[name] ?: ordinary, route.owner)
                assertEquals(label, name in setOf("Private", "Temporary"), route.transientWork(name == "Private", name == "Temporary"))
                assertTrue(label, route.transientWork(false, null))
                if (name == "Multi") {
                    assertTrue(route.participantKey("turn", "first") != route.participantKey("turn", "second"))
                }
                val detail = ResponseDetail.forRequest(prompt, route.effort, null, route.spoken)
                assertEquals(label, if (name == "Voice") ResponseDetail.NORMAL else ResponseDetail.forEffort(effort), detail)
                // Fast has a second call, because a check that cannot correct the answer helps nobody.
                val expectedChecks = if (name in specialized) 0 else listOf(0, 2, 2, 2, 3, 4, 4)[index]
                assertEquals(label, expectedChecks, route.advisoryLimit(true, true, false, false))
                assertEquals(label, if (effort.isProOrUltra) expectedChecks else 0, route.advisoryLimit(true, true, true, false))
                assertEquals(label, 0, route.advisoryLimit(true, false, false, false))
                assertEquals(label, 0, route.advisoryLimit(true, true, false, true))
                val policy = requireNotNull(AdaptiveWebSearch.forEffort(route.effort, web.search, detail, web.read, web.rules))
                assertEquals(label, name !in setOf("GitHub", "Private", "Temporary"), policy.searchAllowed)
                assertEquals(label, name !in setOf("GitHub", "Private"), policy.pagesAllowed)
                assertEquals(null, route.acquisition(policy.receipt(), failed = false))
                if (web.search) {
                    val contract = SearchEvidenceContract.resolve("Is Orion Example dead?", policy, emptyList())
                    assertTrue(label, contract.narrowLookup)
                    assertFalse(label, SearchEvidenceContract.resolve("Research Orion Example in depth using 6 independent sources", policy, emptyList()).narrowLookup)
                    policy.observedSources(kotlinx.serialization.json.Json.parseToJsonElement("""{"engines":[{"outcome":"cooldown","dispatched":false}]}""").jsonObject)
                    assertEquals(label, "Search cooling down · live check unavailable", route.acquisition(policy.receipt(), failed = true))
                    policy.reused(1)
                    val preview = buildJsonObject {
                        put("url", "https://apnews.com/one")
                        put("snippet", "Orion Example has died at age 71, according to his family.")
                    }
                    policy.observedEvidence(contract.assess(listOf(preview)))
                    val observed = requireNotNull(route.acquisition(policy.receipt(), failed = false))
                    assertTrue(label, "previews only" in observed && "reused results" in observed)
                    assertFalse(label, "verified" in observed)
                }
                seen += name to effort
            }
        }
        assertEquals(63, seen.size)
    }

    @Test fun allDeliveryPoliciesAcrossEveryEffort() {
        val seen = mutableSetOf<Pair<String, IntelligenceEffort>>()
        for ((index, level) in IntelligenceEffort.orderedLevels.withIndex()) {
            for ((route, options, prompt) in cases) {
                val limited = options.limitedBy(mobile = true, metered = false, batterySaver = false)
                val turn = WebTurnBindings.resolve(options.normalized(), prompt, limited)
                val owner = requireNotNull(AdaptiveWebSearch.forEffort(level, turn.search, pagesAllowed = turn.read, rules = turn.rules))
                val slot = if (route == "Voice") minOf(index, 1) else index
                val search = route !in setOf("GitHub", "Private", "Temporary")
                val read = route !in setOf("GitHub", "Private")
                assertEquals(route, search, owner.searchAllowed)
                assertEquals(route, read, owner.pagesAllowed)
                assertEquals(route, listOf(1, 2, 2, 3, 4, 6, 12)[slot], owner.parallelism)
                assertEquals(route, listOf(8, 12, 16, 20, 40, 100, 100)[slot], owner.sources)
                assertEquals(route, if (search) listOf(4, 4, 5, 6, 12, 32, 32)[slot] else 0, (1..40).count { owner.reserveSearch() })
                assertEquals(route, if (read) listOf(2, 4, 4, 5, 12, 100, 100)[slot] else 0, (1..120).count { owner.reservePage() })
                when (route) {
                    "Single" -> assertTrue(turn.rules.forceSearch)
                    "Multi" -> assertEquals("film archives", turn.rules.publicQuery)
                    "Combined" -> assertEquals(listOf("old"), turn.rules.avoid)
                    "Research" -> {
                        assertFalse(turn.rules.acceptsDate(null))
                        assertFalse(turn.rules.acceptsDate("2026-04-30"))
                        assertTrue(turn.rules.acceptsDate("2026-05-01"))
                    }
                    "Gateway" -> {
                        val job = GatewayCrawlPlan.forLevel(level.gatewayExclusiveLevel())
                        assertEquals(listOf(2, 3, 5, 10, 20, 40, 60)[index], job.sources)
                        assertEquals(listOf(4, 6, 10, 20, 50, 100, 100)[index], job.pages)
                        assertTrue(job.bounded(3, 1, 1).workers <= 1)
                        assertTrue(job.negotiated(false).level != "ultra")
                    }
                    "Temporary" -> {
                        assertTrue(turn.rules.acceptsLink(url))
                        assertFalse(turn.rules.acceptsLink("$url?extra=1"))
                        assertFalse(turn.rules.acceptsLink("https://other.example.org/source"))
                    }
                }
                seen += route to level
            }
        }
        assertEquals(63, seen.size)
    }

    @Test fun explicitSearchCanPrepareNeutralQuestionsAndSearchOnlyTurns() {
        val search = WebSearchOptions(mode = WebSearchMode.SEARCH)
        assertTrue(WebTurnBindings.resolve(search, "Toronto film festivals", false).rules.forceSearch)
        val snippets = WebTurnBindings.resolve(WebSearchOptions(), "Do not browse. Search for titles only.", false)
        assertTrue(snippets.rules.forceSearch && snippets.search)
        assertFalse(snippets.read)
        val local = WebTurnBindings.resolve(search, "Search my saved chats for headlines", false)
        assertFalse(local.rules.forceSearch || local.search)
    }

    @Test fun inclusiveLocalDatesReviewedSearchAndOfflineOverride() {
        val options = WebSearchOptions(
            query = "public terms",
            includeDomains = listOf("example.com"),
            startDate = "2026-12-26",
            endDate = "2026-12-26",
            includeUndated = false,
            zoneId = "America/Toronto"
        )
        val turn = WebTurnBindings.resolve(options, "Search the web", false)
        assertTrue(turn.rules.acceptsDate("2026-12-27T04:59:00Z"))
        assertFalse(turn.rules.acceptsDate("2026-12-27T05:00:00Z"))
        assertFalse(turn.rules.acceptsDate("not a date"))
        assertTrue(turn.rules.acceptsLink("https://docs.example.com/x"))
        assertFalse(turn.rules.acceptsLink("https://badexample.com/x"))
        val offline = WebTurnBindings.resolve(options, "Stay offline", false)
        assertFalse(offline.search || offline.read)
        assertEquals(null, offline.rules.publicQuery)
    }

    @Test fun searchAndReaderDispatchRespectEveryDeliveryPolicy() = runBlocking {
        var count = 0
        for (level in IntelligenceEffort.entries.take(6)) {
            for ((route, options, prompt) in cases) {
                val label = "$route/$level"
                val limited = options.limitedBy(mobile = true, metered = false, batterySaver = false)
                val turn = WebTurnBindings.resolve(options.normalized(), prompt, limited)
                val policy = requireNotNull(AdaptiveWebSearch.forEffort(level, turn.search, pagesAllowed = turn.read, rules = turn.rules))
                val queries = java.util.concurrent.CopyOnWriteArrayList<String>()
                val opened = java.util.concurrent.CopyOnWriteArrayList<String>()
                val engine = tool("source-$count", "web_search") { id, args ->
                    assertTrue(admitSearchTransport())
                    queries += (args.getValue("query") as JsonPrimitive).content
                    val hits = listOf("2026-06-10", "2026-04-02").map { day ->
                        buildJsonObject {
                            put("title", "Canadian film history $day")
                            put("url", "https://news.example.org/$day")
                            put("snippet", "A selection of archival Canadian film listings available to the public")
                            put("publishedDate", day)
                        }
                    }
                    result(id, hits)
                }
                val skipped = tool("old", "web_search") { _, _ ->
                    queries += "excluded engine"
                    error("Avoided provider called in $label")
                }
                val page = tool("controlled-reader", "read_url") { id, args ->
                    opened += (args.getValue("url") as JsonPrimitive).content
                    AgentToolResult(id, ToolResultContent.Text("Page contents from a controlled reader"), false)
                }
                val aggregate = MultiEngineSearchTool(
                    if (route == "Combined") listOf(skipped, engine) else listOf(engine),
                    policy = SearchMergePolicy(reuseIdenticalRequests = false)
                )
                withContext(policy) {
                    val response = aggregate.execute("check-$count", buildJsonObject { put("query", "film news") })
                    val leads = if (route in setOf("GitHub", "Temporary", "Private")) {
                        assertTrue(label, queries.isEmpty())
                        assertEquals(label, "PERMISSION_DENIED", response.errorCode)
                        assertFalse(label, response.dispatched)
                        listOf(url, "https://news.example.org/unrequested").map { link -> buildJsonObject { put("url", link) } }
                    } else {
                        assertFalse(label, response.isError)
                        assertTrue(label, queries.isNotEmpty())
                        assertTrue(label, queries.all { it == if (route == "Multi") "film archives" else "film news" })
                        val results = (response.content as ToolResultContent.Json).value.jsonObject.getValue("results") as JsonArray
                        assertEquals(label, if (route == "Research") 1 else 2, results.size)
                        results.map { it.jsonObject }
                    }
                    SearchCrawlStage(listOf(page), 2).execute("read-$count", leads)
                    val expected = when (route) {
                        "GitHub", "Private" -> emptySet()
                        "Temporary" -> setOf(url)
                        "Research" -> setOf("https://news.example.org/2026-06-10")
                        else -> setOf("https://news.example.org/2026-06-10", "https://news.example.org/2026-04-02")
                    }
                    assertEquals(label, expected, opened.toSet())
                    assertEquals(label, expected.size, opened.size)
                }
                count++
            }
        }
        assertEquals(54, count)
    }

    @Test fun onlyCurrentLinksIncludingBalancedParenthesesAreAuthorized() {
        val film = "https://news.example.org/The_Thing_(1982_film)"
        val other = "https://archive.example.org/story?q=one%20two"
        val prompt = "Read [https://display.example.org/]($film), then read <$other>. Do not search."
        val turn = WebTurnBindings.resolve(WebSearchOptions(), prompt, false)
        assertFalse(turn.search)
        assertTrue(turn.read)
        assertEquals(setOf(film, other), turn.rules.allowedLinks)
        assertFalse(turn.rules.acceptsLink(film.dropLast(1)))
        assertFalse(turn.rules.acceptsLink("$other&more=true"))
        assertTrue(turn.rules.acceptsLink("$film#cast"))
        assertEquals(emptySet<String>(), WebTurnBindings.messageLinks("https://account:private@example.org/info"))
        val repeated = List(120) { url }.joinToString(" ")
        assertEquals(setOf(url, film), WebTurnBindings.messageLinks("$repeated $film"))
        val followUp = WebTurnBindings.resolve(WebSearchOptions(mode = WebSearchMode.LINKS_ONLY), prompt, false, "Double check")
        assertFalse(followUp.search || followUp.read)
        assertTrue(followUp.rules.allowedLinks.orEmpty().isEmpty())
    }

    @Test fun disabledTurnsDoNotForwardSavedSitesOrReviewText() {
        val options = WebSearchOptions(mode = WebSearchMode.OFF, query = "not public", includeDomains = listOf("sample.org"))
        val filters = requireNotNull(WebTurnBindings.resolve(options, "Search the web", false).gateway(AppFeatureSettings()))
        val payload = requireNotNull(filters.negotiated(mapOf("web_filters_v1" to JsonPrimitive(true))))
        assertFalse("not public" in payload.toString())
        assertFalse("sample.org" in payload.toString())
        assertEquals(JsonPrimitive(false), payload["allowSearch"])
        assertEquals(JsonPrimitive(false), payload["allowRead"])
    }

    @Test fun managedCrawlChecksTheLiveTurnBeforeConnectingAtEveryLevel() = runBlocking { checkManagedGateway() }

    internal suspend fun checkManagedGateway(transport: (suspend (JsonObject) -> JsonObject)? = null) {
        val directory = Files.createTempDirectory("web-turn-guard").toFile()
        try {
            val store = CrawlStore(directory)
            val scope = CrawlScope("profile", 41, "41:1:123456789", "revision", true)
            var connections = 0
            val response = buildJsonObject {
                put("state", "COMPLETED")
                put("jobId", "c".repeat(64))
                put("attemptedPages", 0)
                put("physicalRequests", 0)
                put("downloadedBytes", 0)
                put("uniqueSources", 0)
                put("evidenceIds", JsonArray(emptyList()))
            }
            val approvals = buildJsonObject {
                put("web_filters_v1", true)
                put(
                    "web_filter_routes_v1",
                    JsonArray(
                        listOf(
                            buildJsonObject {
                                put("safeSearch", JsonArray(listOf(JsonPrimitive("MODERATE"))))
                                put("language", true)
                                put("region", true)
                                put("maxCostMicrousd", 0)
                            }
                        )
                    )
                )
            }
            val settings = AppFeatureSettings()
            for (level in IntelligenceEffort.entries.take(6)) {
                val plan = GatewayCrawlPlan.forLevel(level.gatewayExclusiveLevel())
                for ((route, options, prompt) in cases) {
                    val label = "$route/$level"
                    val turn = WebTurnBindings.resolve(options, prompt, options.limitedBy(mobile = true, metered = false, batterySaver = false))
                    val policy = requireNotNull(AdaptiveWebSearch.forEffort(level, turn.search, pagesAllowed = turn.read, rules = turn.rules))
                    val requests = mutableListOf<JsonObject>()
                    val controller = GatewayCrawlController(store, scope, plan, true, { true }, webFilters = turn.gateway(settings)) {
                        connections++
                        GatewayWebSession("owner", true, true, approvals) { request ->
                            requests += request
                            transport?.invoke(request) ?: response
                        }
                    }
                    val initial = connections
                    val query = buildJsonObject { put("query", "unreviewed terms") }
                    withContext(policy) {
                        if (!turn.search) {
                            assertTrue(label, runCatching { controller.start(query, label, false) {} }.isFailure)
                            assertEquals(label, initial, connections)
                        }
                        if (turn.read) {
                            val args = if (turn.search) {
                                query
                            } else {
                                buildJsonObject {
                                    put("seeds", JsonArray(listOf(JsonPrimitive(url))))
                                    put("mode", "deep")
                                    put("query", "unreviewed terms")
                                }
                            }
                            val job = requireNotNull(controller.start(args, label, false) {})
                            if (transport == null) {
                                assertEquals(label, "PARTIAL", job.state)
                                assertEquals(label, 1, requests.size)
                            } else {
                                assertEquals(label, "COMPLETED", job.state)
                                assertEquals(label, 1, job.gateway?.uniqueSources)
                                assertEquals(label, "Read from $url", store.page(scope, job.pageIds.single())?.content)
                            }
                            assertEquals(label, initial + 1, connections)
                            val sent = requests.first()
                            val limits = sent.getValue("options").jsonObject
                            assertEquals(label, JsonPrimitive(plan.level), limits["level"])
                            assertEquals(label, JsonPrimitive(if (route == "Voice") minOf(4, plan.pages) else plan.pages), limits["maxPages"])
                            val filters = limits["webFilters"] as? JsonObject
                            when (route) {
                                "Multi" -> {
                                    assertEquals(JsonPrimitive("film archives"), sent["query"])
                                    assertEquals(JsonPrimitive("fr-CA"), filters?.get("language"))
                                    assertFalse("unreviewed terms" in sent.toString())
                                }
                                "Gateway" -> assertEquals(JsonPrimitive(0), filters?.get("maxCostMicrousd"))
                                "Research" -> assertEquals(JsonPrimitive("2026-05-01"), filters?.get("dateFrom"))
                                "Temporary" -> {
                                    assertFalse("unreviewed terms" in sent.toString())
                                    assertEquals(JsonPrimitive(0), limits["maxDepth"])
                                    assertEquals(JsonPrimitive(false), filters?.get("allowSearch"))
                                }
                            }
                        } else {
                            val seed = buildJsonObject { put("url", url) }
                            assertTrue(label, runCatching { controller.start(seed, label, true) {} }.isFailure)
                            assertTrue(requests.isEmpty())
                            assertEquals(label, initial, connections)
                        }
                    }
                }
                // A controller prepared under an earlier, more permissive scope must still defer to this turn.
                val denied = requireNotNull(AdaptiveWebSearch.forEffort(level, false, pagesAllowed = true))
                val control = GatewayCrawlController(store, scope, plan, true, { true }) {
                    connections++
                    error("Read-only turn tried to connect for a search")
                }
                val initial = connections
                withContext(denied) {
                    val query = buildJsonObject { put("query", "do not send") }
                    assertTrue(runCatching { control.start(query, "never-$level", false) {} }.isFailure)
                    assertEquals(initial, connections)
                }
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun result(id: String, sources: List<JsonObject>) = AgentToolResult(id, ToolResultContent.Json(buildJsonObject { put("results", JsonArray(sources)) }), false)

    private fun tool(name: String, real: String, action: suspend (String, JsonObject) -> AgentToolResult): ResolvedAgentTool {
        val tool = object : AgentTool {
            override val definition = AgentToolDefinition(
                name,
                "Authorized test tool",
                buildJsonObject {
                    put("properties", buildJsonObject { put(if (real == "read_url") "url" else "query", buildJsonObject { put("type", "string") }) })
                    put("required", JsonArray(listOf(JsonPrimitive(if (real == "read_url") "url" else "query"))))
                }
            )
            override suspend fun execute(callId: String, arguments: JsonObject) = action(callId, arguments)
        }
        return ResolvedAgentTool(tool, name, name, real, name)
    }
}
