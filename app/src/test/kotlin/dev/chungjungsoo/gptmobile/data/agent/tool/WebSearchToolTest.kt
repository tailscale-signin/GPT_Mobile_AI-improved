package dev.chungjungsoo.gptmobile.data.agent.tool

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.network.NetworkClient
import io.ktor.client.engine.cio.CIO
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLDecoder
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WebSearchToolTest {
    @Test fun temperatureSurvivesGeneralSearchCooldownAtEveryEffort() = runBlocking {
        val geo = server("/place", """{"results":[{"name":"Toronto","country":"Canada","latitude":43.65,"longitude":-79.38}]}""")
        val forecast = server("/forecast", """{"current_units":{"temperature_2m":"°C"},"current":{"time":${clock.instant().epochSecond},"temperature_2m":20.5}}""")
        val web = server("/web", "challenge", 202)
        val client = NetworkClient(CIO).also { networkClients += it }
        val search = WebSearchTool(
            WebSearchProviderConfig(WebSearchProvider.AUTO, "", ""),
            client,
            clock,
            autoSearchEndpointTemplates = listOf(web.url("/web?q={query}")),
            autoSearchBlockedUntilMs = AtomicLong(clock.millis() + 300_000L),
            weatherTransportUrl = { endpoint ->
                if (URI(endpoint).host == "geocoding-api.open-meteo.com") geo.url("/place") else forecast.url("/forecast")
            }
        ).owned()
        val query = "What is the temp in Toronto today"
        val args = buildJsonObject { put("query", query) }
        for (level in dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.entries.take(6)) {
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(level))
            val result = kotlinx.coroutines.withContext(policy) { search.execute(level.name, args) }
            assertTrue(!result.isError)
            assertEquals(2, policy.usedSearches)
            val sources = (result.content as ToolResultContent.Json).value.jsonObject.getValue("results").jsonArray
            assertTrue(AuthoritativeSearchEvidence.sufficient(query, sources.map { it.jsonObject }))
            assertTrue(sources.single().toString().contains("20.5 °C"))
            val observation = requireNotNull(policy.temperatureObservation)
            assertTrue(observation.answer(query, sources.map { it.jsonObject }).orEmpty().contains("20.5 °C"))
            assertEquals(null, observation.answer(query, emptyList()))
            assertEquals(JsonPrimitive(true), result.executionReceipt?.get("bodyReceived"))
        }
        assertEquals(0, web.requestCount)
    }

    @Test fun configuredEnginesFilterBeforeTakingTheRequestedCount() = runBlocking {
        val rows = """[{"url":"https://notallowed.example/a","title":"Wrong","snippet":"Wrong"},
                      {"url":"https://allowed.example/ok","title":"Right","snippet":"Right"}]"""
        for (provider in WebSearchProvider.entries.filterNot { it == WebSearchProvider.AUTO }) {
            val body = when (provider) {
                WebSearchProvider.FIRECRAWL -> """{"data":{"web":$rows}}"""
                WebSearchProvider.BRAVE -> """{"web":{"results":$rows}}"""
                else -> """{"results":$rows}"""
            }
            val endpoint = server("/filter", body)
            val request = JsonObject(arguments() + ("maxResults" to JsonPrimitive(1)))
            val result = tool(provider, endpoint.url("/filter")).execute("scoped", request)
            val items = (result.content as ToolResultContent.Json).value.jsonObject.getValue("results").jsonArray
            assertEquals(provider.name, "Right", items.single().jsonObject.getValue("title").jsonPrimitive.content)
        }
    }

    @Test fun builtinSearchAppliesDomainRulesBeforeLimitsAndRefreshesHealth() = runBlocking {
        val endpoint = server(
            "/restricted",
            """<html><a href="https://notallowed.example/" class="result-link">Wrong</a>
                <a href="https://allowed.example/page?uddg=topic" class="result-link">Right</a></html>"""
        )
        val search = WebSearchTool(
            WebSearchProviderConfig(WebSearchProvider.AUTO, "", ""),
            NetworkClient(CIO).also { networkClients += it },
            clock,
            autoSearchEndpointTemplates = listOf(endpoint.url("/restricted?q={query}")),
            autoSearchBlockedUntilMs = AtomicLong(0)
        ).owned()
        val result = search.execute("scope", JsonObject(arguments() + ("maxResults" to JsonPrimitive(1))))
        val items = (result.content as ToolResultContent.Json).value.jsonObject.getValue("results").jsonArray
        assertEquals("https://allowed.example/page?uddg=topic", items.single().jsonObject.getValue("url").jsonPrimitive.content)
        val observation = SearchServiceHealth.observations.value.getValue("builtin-duckduckgo")
        assertEquals("SUCCESS", observation.outcome)
        assertTrue('?' !in observation.route)
    }

    @Test fun automaticSearchAppliesSavedFilteringWithoutAdvertisingUnsupportedDates() = runBlocking {
        for ((mode, expected) in listOf(
            dev.chungjungsoo.gptmobile.data.model.SearchSafeSearch.OFF to "-2",
            dev.chungjungsoo.gptmobile.data.model.SearchSafeSearch.MODERATE to "-1",
            dev.chungjungsoo.gptmobile.data.model.SearchSafeSearch.STRICT to "1"
        )) {
            val endpoint = server("/auto", """<html><a href="https://allowed.example/page" class='result-link'>Reference</a></html>""")
            val client = NetworkClient(CIO).also { networkClients += it }
            val search = WebSearchTool(
                WebSearchProviderConfig(WebSearchProvider.AUTO, "", "", safeSearch = mode),
                client,
                clock,
                autoSearchEndpointTemplates = listOf(endpoint.url("/auto?q={query}")),
                autoSearchBlockedUntilMs = AtomicLong(0)
            ).owned()
            assertTrue("recencyDays" !in search.definition.inputSchema.getValue("properties").jsonObject)
            val result = search.execute("filter-${mode.name}", arguments())
            assertTrue(!result.isError)
            assertEquals(expected, endpoint.request.query["kp"])
            val root = (result.content as ToolResultContent.Json).value.jsonObject
            assertTrue(JsonPrimitive("recencyDays") in root.getValue("unsupportedFilters").jsonArray)
            assertEquals(JsonPrimitive(true), result.executionReceipt?.get("bodyReceived"))
        }
    }

    @Test fun localFirstSearchFallsBackToAuthorizedWebAfterFailureOrEmptyResult() = runBlocking {
        for ((status, body) in listOf(503 to "unavailable", 200 to """{"results":[]}""")) {
            val local = server("/local", body, status)
            val web = server("/web", """<html><a href="https://allowed.example/page" class='result-link'>Reference</a></html>""")
            val client = NetworkClient(CIO).also { networkClients += it }
            val search = WebSearchTool(
                WebSearchProviderConfig(WebSearchProvider.AUTO, "", local.url("/local"), allowLocalSearch = true),
                client,
                clock,
                autoSearchEndpointTemplates = listOf(web.url("/web?q={query}")),
                autoSearchBlockedUntilMs = AtomicLong(0)
            ).owned()
            val effort = AdaptiveWebSearch.forEffort(dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.INSTANT)!!
            val result = kotlinx.coroutines.withContext(effort) { search.execute("fallback", arguments()) }
            assertTrue(!result.isError)
            assertEquals(1, local.requestCount)
            assertEquals(1, web.requestCount)
        }
    }

    @Test fun strictFilterRejectsUnqualifiedProvidersBeforeNetworkOrCost() = runBlocking {
        val endpoint = server("/strict", """{"results":[]}""")
        for (provider in listOf(WebSearchProvider.EXA, WebSearchProvider.FIRECRAWL, WebSearchProvider.PERPLEXITY)) {
            val client = NetworkClient(CIO).also { networkClients += it }
            val result = WebSearchTool(WebSearchProviderConfig(provider, "key", endpoint.url("/strict"), safeSearch = dev.chungjungsoo.gptmobile.data.model.SearchSafeSearch.STRICT), client, clock)
                .owned().execute("strict-${provider.name}", arguments())
            assertEquals("SAFE_SEARCH_UNSUPPORTED", result.errorCode)
            assertEquals(false, result.dispatched)
        }
        assertEquals(0, endpoint.requestCount)
    }

    @Test fun strictAutomaticSearchDoesNotDispatchUnqualifiedLocalRoute() = runBlocking {
        val local = server("/local", """{"results":[]}""")
        val web = server("/web", """<html><a href="https://allowed.example/page" class='result-link'>Reference</a></html>""")
        val client = NetworkClient(CIO).also { networkClients += it }
        val result = WebSearchTool(
            WebSearchProviderConfig(WebSearchProvider.AUTO, "", local.url("/local"), allowLocalSearch = true, safeSearch = dev.chungjungsoo.gptmobile.data.model.SearchSafeSearch.STRICT),
            client,
            clock,
            autoSearchEndpointTemplates = listOf(web.url("/web?q={query}")),
            autoSearchBlockedUntilMs = AtomicLong(0)
        ).owned().execute("strict-local", arguments())
        assertTrue(!result.isError)
        assertEquals(0, local.requestCount)
        assertEquals(1, web.requestCount)
    }

    @Test fun `configured provider records response identity and known failure phase`() = runBlocking {
        val endpoint = server("/receipt", "{malformed", 200)
        val result = tool(WebSearchProvider.BRAVE, endpoint.url("/receipt")).execute("receipt-call", arguments())
        assertTrue(result.isError)
        assertEquals("PARSE_FAILED", result.errorCode)
        assertEquals(JsonPrimitive("PARSING"), result.executionReceipt?.get("phase"))
        assertEquals(JsonPrimitive("receipt-call"), result.executionReceipt?.get("callId"))
        assertEquals(JsonPrimitive(true), result.executionReceipt?.get("requestSent"))
        assertEquals(JsonPrimitive(true), result.executionReceipt?.get("bodyReceived"))
        assertEquals(JsonPrimitive(200), result.executionReceipt?.get("httpStatus"))
        assertEquals(JsonPrimitive("FAILED"), result.executionReceipt?.get("state"))
    }

    @Test fun `invalid requests and missing credentials have no dispatched side effect`() = runBlocking {
        val endpoint = server("/preflight", "{}")
        val client = NetworkClient(CIO).also { networkClients += it }
        val missing = WebSearchTool(WebSearchProviderConfig(WebSearchProvider.BRAVE, "", endpoint.url("/preflight")), client, clock).owned().execute("missing", arguments())
        assertTrue(missing.isError)
        assertEquals("AUTH_REQUIRED", missing.errorCode)
        assertEquals(false, missing.dispatched)
        val invalid = tool(WebSearchProvider.BRAVE, endpoint.url("/preflight")).execute("invalid", buildJsonObject { put("query", "") })
        assertEquals("INVALID_ARGUMENTS", invalid.errorCode)
        assertEquals(false, invalid.dispatched)
        assertEquals(0, endpoint.requestCount)
    }

    @Test
    fun `automatic outcomes distinguish unusable 202 challenge parser failure rate limit and cached failure`() = runBlocking {
        for ((status, body, expected) in listOf(
            Triple(202, "Accepted but no usable results", "CHALLENGE"),
            Triple(202, "<form class='challenge-form'>captcha</form>", "CHALLENGE"),
            Triple(200, "<html>unrecognized search markup</html>", "PARSE_FAILED"),
            Triple(429, "rate limit", "RATE_LIMITED")
        )) {
            val endpoint = server("/typed", body, status)
            val client = NetworkClient(CIO).also { networkClients += it }
            val search = WebSearchTool(
                WebSearchProviderConfig(WebSearchProvider.AUTO, "", ""),
                client,
                clock,
                autoSearchEndpointTemplates = listOf(endpoint.url("/typed?q={query}")),
                autoSearchBlockedUntilMs = AtomicLong(0L)
            ).owned()
            val first = search.execute("first", arguments())
            val second = search.execute("second", arguments())
            assertTrue(first.isError)
            assertEquals(expected, first.errorCode)
            assertEquals(expected, second.errorCode)
            val cached = (second.content as ToolResultContent.Json).value.jsonObject
            assertEquals("true", cached.getValue("cachedFailure").jsonPrimitive.content)
            assertEquals("false", cached.getValue("requestSent").jsonPrimitive.content)
            assertEquals(false, second.dispatched)
            assertEquals(JsonPrimitive("PRECHECK_REJECTED"), second.executionReceipt?.get("state"))
            assertEquals(1, endpoint.requestCount)
        }
    }

    @Test fun `Perplexity auth block survives elapsed cooldown and resets for corrected credentials`() = runBlocking {
        val server = server("/search", "{}", status = 401)
        val client = NetworkClient(CIO).also { networkClients += it }
        val config = WebSearchProviderConfig(WebSearchProvider.PERPLEXITY, "bad-key", server.url("/search"))
        val args = buildJsonObject { put("query", "test") }
        WebSearchTool(config, client, clock).owned().execute("first", args)
        val later = Clock.offset(clock, java.time.Duration.ofDays(1))
        val blocked = WebSearchTool(config, client, later).owned().execute("second", args)
        assertTrue(blocked.content.toString().contains("AUTH_REQUIRED"))
        val changed = WebSearchTool(config.copy(bearerToken = "corrected-key"), client, later).owned().execute("third", args)
        assertTrue(changed.content.toString().contains("HTTP 401"))
    }

    @Test fun sharedChallengeRetainsOriginalCauseAcrossProfiles() = runBlocking {
        val endpoint = server("/shared", "challenge", 202)
        val client = NetworkClient(CIO).also { networkClients += it }
        val cooldown = AtomicLong(0)
        fun search() = WebSearchTool(WebSearchProviderConfig(WebSearchProvider.AUTO, "", ""), client, clock, autoSearchEndpointTemplates = listOf(endpoint.url("/shared?q={query}"), endpoint.url("/shared?q={query}")), autoSearchBlockedUntilMs = cooldown).owned()
        search().execute("first", arguments())
        val cached = search().execute("other-profile", arguments())
        assertEquals("CHALLENGE", cached.errorCode)
        assertTrue(cached.content.toString().contains("202"))
        assertEquals(1, endpoint.requestCount)
    }

    @Test fun repairedSameCredentialCanBeExplicitlyRetested() = runBlocking {
        val endpoint = server("/repair", "{}", 401)
        val client = NetworkClient(CIO).also { networkClients += it }
        val config = WebSearchProviderConfig(WebSearchProvider.PERPLEXITY, "repair-test", endpoint.url("/repair"))
        WebSearchTool(config, client, clock).owned().execute("first", arguments())
        val retry = WebSearchTool(config, client, clock).owned()
        retry.execute("blocked", arguments())
        assertEquals(1, endpoint.requestCount)
        retry.resetAccessFailureAfterRepair()
        retry.execute("explicit-retest", arguments())
        assertEquals(2, endpoint.requestCount)
    }

    @Test
    fun `billing failures suppress repeated requests until the cooldown expires`() = runBlocking {
        val server = server("/search", "{}", status = 402)
        val client = NetworkClient(CIO).also { networkClients += it }
        val config = WebSearchProviderConfig(WebSearchProvider.PERPLEXITY, "billing-key", server.url("/search"))
        val args = buildJsonObject { put("query", "test") }
        WebSearchTool(config, client, clock).owned().execute("first", args)
        val blocked = WebSearchTool(config, client, Clock.offset(clock, java.time.Duration.ofMinutes(4))).owned().execute("second", args)
        assertTrue(blocked.content.toString().contains("AUTH_REQUIRED"))
        assertEquals(1, server.requestCount)
        val retried = WebSearchTool(config, client, Clock.offset(clock, java.time.Duration.ofMinutes(6))).owned().execute("third", args)
        assertTrue(retried.content.toString().contains("HTTP 402"))
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `Brave uses subscription header and GET filters with normalized sources`() = runBlocking {
        val server = server("/web/search", """{"type":"search","web":{"results":[{"title":"Kotlin &amp; Android","url":"https://docs.allowed.example/kotlin","description":"Useful <b>documentation</b>","date":"2026-07-31"}]}}""")
        val result = tool(WebSearchProvider.BRAVE, server.url("/web/search")).execute("brave", arguments())
        assertTrue(!result.isError)
        assertEquals("GET", server.request.method)
        assertEquals("", server.request.authorization)
        assertEquals("", server.request.apiKey)
        assertEquals("brave-key", server.request.subscriptionToken)
        assertEquals("", server.request.body)
        assertEquals(
            mapOf("q" to "latest kotlin site:allowed.example", "count" to "3", "result_filter" to "web", "text_decorations" to "false", "safesearch" to "moderate", "freshness" to "2026-07-30to2026-08-01"),
            server.request.query
        )
        assertTrue(!server.request.query.toString().contains("brave-key"))
        assertNormalized(result.content, "Kotlin & Android", "https://docs.allowed.example/kotlin", "Useful documentation", "2026-07-31")
        assertEquals("Brave Search", (result.content as ToolResultContent.Json).value.jsonObject.getValue("engines").jsonArray.single().jsonPrimitive.content)
    }

    @Test
    fun `Brave accepts empty searches and optional descriptions but rejects malformed responses`() = runBlocking {
        for (response in listOf("""{"type":"search"}""", """{"type":"search","web":{"results":[]}}""")) {
            val server = server("/search", response)
            val result = tool(WebSearchProvider.BRAVE, server.url("/search")).execute("empty", arguments())
            assertTrue(!result.isError)
            assertEquals(0, (result.content as ToolResultContent.Json).value.jsonObject.getValue("results").jsonArray.size)
        }
        val optional = server("/search", """{"web":{"results":[{"title":"Reference","url":"https://allowed.example/doc"}]}}""")
        val result = tool(WebSearchProvider.BRAVE, optional.url("/search")).execute("source", arguments())
        assertTrue(!result.isError)
        val source = (result.content as ToolResultContent.Json).value.jsonObject.getValue("results").jsonArray.single().jsonObject
        assertEquals("", source.getValue("snippet").jsonPrimitive.content)
        val malformed = server("/search", """{"error":"not a search response"}""")
        assertTrue(tool(WebSearchProvider.BRAVE, malformed.url("/search")).execute("bad", arguments()).isError)
    }

    @Test
    fun `Brave errors explain authentication and quota without exposing provider bodies`() = runBlocking {
        for (status in listOf(401, 403, 429)) {
            val server = server("/search", """{"error":"brave-key private diagnostic"}""", status)
            val result = tool(WebSearchProvider.BRAVE, server.url("/search")).execute("failed", arguments())
            val text = result.content.toString()
            assertTrue(result.isError)
            assertTrue(text.contains("Brave Search"))
            assertTrue(text.contains("HTTP $status"))
            assertTrue(!text.contains("brave-key"))
        }
    }

    @Test
    fun `Brave domain exclusions preserve lookalikes and reject actual subdomains`() = runBlocking {
        val server = server("/search", """{"web":{"results":[{"title":"Excluded","url":"https://docs.blocked.example/a"},{"title":"Different host","url":"https://notblocked.example/a"},{"title":"Different suffix","url":"https://blocked.example.other/a"}]}}""")
        val result = tool(WebSearchProvider.BRAVE, server.url("/search")).execute(
            "exclude",
            buildJsonObject {
                put("query", "reference")
                put("excludeDomains", JsonArray(listOf(JsonPrimitive("blocked.example"))))
            }
        )
        assertEquals("reference NOT site:blocked.example", server.request.query["q"])
        val results = (result.content as ToolResultContent.Json).value.jsonObject.getValue("results").jsonArray
        assertEquals(listOf("https://notblocked.example/a", "https://blocked.example.other/a"), results.map { it.jsonObject.getValue("url").jsonPrimitive.content })
    }

    @Test
    fun `Brave rejects oversized queries and operator injection in domains before network`() = runBlocking {
        val server = server("/search", """{"type":"search"}""")
        val tool = tool(WebSearchProvider.BRAVE, server.url("/search"))
        val invalid = listOf(
            buildJsonObject { put("query", "x".repeat(601)) },
            buildJsonObject { put("query", List(76) { "word" }.joinToString(" ")) },
            buildJsonObject {
                put("query", "reference")
                put("includeDomains", JsonArray(listOf(JsonPrimitive("example.com)"))))
            }
        )
        invalid.forEach { assertTrue(tool.execute("invalid", it).isError) }
        assertEquals("", server.request.method)
    }

    @Test
    fun `oversized search snippets keep source links and respect the requested count`() = runBlocking {
        val entries = (1..10).map { index ->
            buildJsonObject {
                put("title", "Source $index")
                put("url", "https://example.com/$index")
                put("snippet", "Useful description ".repeat(10000))
            }
        }
        val server = server("/search", buildJsonObject { put("results", JsonArray(entries)) }.toString())
        val result = tool(WebSearchProvider.PERPLEXITY, server.url("/search")).execute(
            "search",
            buildJsonObject {
                put("query", "public docs")
                put("maxResults", 3)
            }
        )
        val content = (result.content as ToolResultContent.Json).value.jsonObject
        val results = content.getValue("results").jsonArray
        assertEquals(3, results.size)
        assertEquals("https://example.com/1", results.first().jsonObject.getValue("url").jsonPrimitive.content)
        assertTrue(content.toString().toByteArray().size < 8000)
    }

    @Test fun litePreviewsStayWithTheirOwnLinksAtEveryEffort() = runBlocking {
        val lite = server(
            "/previews",
            """<html><table>
                <tr><td><a class="result-link" href="https://allowed.example/one">First</a></td></tr>
                <tr><td class="result-snippet">First <b>passage</b> &amp; context.</td></tr>
                <tr><td><span class="link-text">allowed.example/one</span> <span class="timestamp">2026-07-30T08:00:00.0000000</span></td></tr>
                <tr><td><a href="https://allowed.example/two" class='result-link'>Title only</a></td></tr>
                <tr><td><a href="https://allowed.example/three" class='result-link'>Third</a><span class="result-timestamp">2026-07-31</span></td></tr>
                <tr><td class='result-snippet'>Third passage.</td></tr>
            </table></html>"""
        )
        val client = NetworkClient(CIO).also { networkClients += it }
        val search = WebSearchTool(
            WebSearchProviderConfig(WebSearchProvider.AUTO, "", ""),
            client,
            clock,
            autoSearchEndpointTemplates = listOf(lite.url("/previews?q={query}")),
            autoSearchBlockedUntilMs = AtomicLong(0L)
        ).owned()
        for (level in dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.entries.take(6)) {
            val result = kotlinx.coroutines.withContext(requireNotNull(AdaptiveWebSearch.forEffort(level))) {
                search.execute(level.name, arguments())
            }
            assertTrue(!result.isError)
            val items = (result.content as ToolResultContent.Json).value.jsonObject.getValue("results").jsonArray
            assertEquals(listOf("First passage & context.", "", "Third passage."), items.map { it.jsonObject.getValue("snippet").jsonPrimitive.content })
            assertEquals(listOf("2026-07-30", null, "2026-07-31"), items.map { it.jsonObject["publishedDate"]?.jsonPrimitive?.content })
        }
    }

    @Test fun htmlDatesBelongToTheResultAndNeverComeFromPassageText() = runBlocking {
        val html = server(
            "/dates",
            """<html>
                <div class="web-result"><a class="result__a" href="https://allowed.example/one">First</a>
                    <div class="result__extras__url"><span>2026-07-30</span></div></div>
                <div class="result"><a class="result__a" href="https://allowed.example/two">Second</a>
                    <span class="result__timestamp">2026-02-31</span>
                    <div class="result__snippet">Opens <time datetime="2026-09-01">in September</time>.</div></div>
                <div class="result"><a class="result__a" href="https://allowed.example/three">Third</a>
                    <time datetime="2026-07-31T14:15:00-04:00">Yesterday</time></div>
            </html>"""
        )
        val client = NetworkClient(CIO).also { networkClients += it }
        val result = WebSearchTool(
            WebSearchProviderConfig(WebSearchProvider.AUTO, "", ""),
            client,
            clock,
            autoSearchEndpointTemplates = listOf(html.url("/dates?q={query}")),
            autoSearchBlockedUntilMs = AtomicLong(0)
        ).owned().execute("dated", arguments())
        assertTrue(!result.isError)
        val payload = (result.content as ToolResultContent.Json).value.jsonObject
        val items = payload.getValue("results").jsonArray
        assertEquals(listOf("2026-07-30", null, "2026-07-31T14:15:00-04:00"), items.map { it.jsonObject["publishedDate"]?.jsonPrimitive?.content })
        assertEquals("Opens in September.", items[1].jsonObject.getValue("snippet").jsonPrimitive.content)
        assertTrue(JsonPrimitive("recencyDays") in payload.getValue("unsupportedFilters").jsonArray)
    }

    @Test fun challengeInSuccessfulHttpResponseStopsOtherFrontendsOfTheSameProvider() = runBlocking {
        val blocked = server("/captcha", """<html><form id="challenge-form"></form></html>""")
        val second = server("/second", """<html>No results found</html>""")
        val client = NetworkClient(CIO).also { networkClients += it }
        val search = WebSearchTool(
            WebSearchProviderConfig(WebSearchProvider.AUTO, "", ""),
            client,
            clock,
            autoSearchEndpointTemplates = listOf(blocked.url("/captcha?q={query}"), second.url("/second?q={query}")),
            autoSearchBlockedUntilMs = AtomicLong(0L)
        ).owned()
        val result = search.execute("blocked", arguments())
        assertEquals("CHALLENGE", result.errorCode)
        search.execute("during-cooldown", arguments())
        assertEquals(1, blocked.requestCount)
        assertEquals(0, second.requestCount)
    }

    @Test
    fun `automatic search parses Lite results and backs off after provider blocking`() = runBlocking {
        val lite = server(
            "/lite/",
            """<html><a rel="nofollow" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fdocs.allowed.example%2Fkotlin" class='result-link'>Kotlin docs</a></html>"""
        )
        val client = NetworkClient(CIO).also { networkClients += it }
        val successful = WebSearchTool(
            WebSearchProviderConfig(WebSearchProvider.AUTO, "", ""),
            client,
            clock,
            autoSearchEndpointTemplates = listOf(lite.url("/lite/?q={query}")),
            autoSearchBlockedUntilMs = AtomicLong(0L)
        ).owned().execute("lite", arguments())
        assertTrue(!successful.isError)
        val liteResult = (successful.content as ToolResultContent.Json).value.jsonObject.getValue("results").jsonArray.single().jsonObject
        assertEquals("Kotlin docs", liteResult.getValue("title").jsonPrimitive.content)
        assertEquals("https://docs.allowed.example/kotlin", liteResult.getValue("url").jsonPrimitive.content)
        assertEquals("DuckDuckGo", liteResult.getValue("engine").jsonPrimitive.content)

        val blocked = server("/blocked", "blocked", status = 403)
        val gate = AtomicLong(0L)
        val blockedTool = WebSearchTool(
            WebSearchProviderConfig(WebSearchProvider.AUTO, "", ""),
            client,
            clock,
            autoSearchEndpointTemplates = listOf(blocked.url("/blocked?q={query}")),
            autoSearchBlockedUntilMs = gate
        ).owned()
        blockedTool.execute("blocked-1", arguments())
        blockedTool.execute("blocked-2", arguments())
        assertEquals(1, blocked.requestCount)
    }

    private val servers = mutableListOf<HttpServer>()
    private val networkClients = mutableListOf<NetworkClient>()
    private val ownedTools = mutableListOf<WebSearchTool>()
    private val clock = Clock.fixed(Instant.parse("2026-08-01T12:00:00Z"), ZoneOffset.UTC)

    @After
    fun stopServers() {
        // A later fixture can reuse a stopped server's port and otherwise inherit its auth block.
        ownedTools.forEach { it.resetAccessFailureAfterRepair() }
        servers.forEach { it.stop(0) }
        networkClients.forEach { it().close() }
    }

    @Test
    fun fixtureTeardownReleasesAuthBlockBeforeEndpointReuse() = runBlocking {
        val previousFixture = WebSearchToolTest()
        val endpointUrl = try {
            val rejected = previousFixture.server("/search", "{}", status = 401)
            val endpoint = rejected.url("/search")
            val first = previousFixture.tool(WebSearchProvider.PERPLEXITY, endpoint).execute("first", arguments())
            val blocked = previousFixture.tool(WebSearchProvider.PERPLEXITY, endpoint).execute("blocked", arguments())
            assertEquals("AUTH_REQUIRED", first.errorCode)
            assertEquals("AUTH_REQUIRED", blocked.errorCode)
            assertEquals(false, blocked.dispatched)
            assertEquals(1, rejected.requestCount)
            endpoint
        } finally {
            previousFixture.stopServers()
        }
        val healthy = server("/search", """{"results":[]}""", port = URI(endpointUrl).port)
        assertEquals(endpointUrl, healthy.url("/search"))

        val result = tool(WebSearchProvider.PERPLEXITY, endpointUrl).execute("healthy", arguments())

        assertTrue(!result.isError)
        assertEquals("Bearer perplexity-key", healthy.request.authorization)
        assertEquals(1, healthy.requestCount)
        assertEquals(0, (result.content as ToolResultContent.Json).value.jsonObject.getValue("results").jsonArray.size)
    }

    @Test
    fun `definition exposes web search schema to the model`() {
        val tool = tool(WebSearchProvider.FIRECRAWL, "http://127.0.0.1:1/v2/search")

        val properties = tool.definition.inputSchema["properties"]!!.jsonObject

        assertEquals("web_search", tool.definition.name)
        assertEquals(setOf("query"), tool.definition.inputSchema["required"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet())
        assertEquals(1, properties["maxResults"]!!.jsonObject["minimum"]!!.jsonPrimitive.int)
        assertEquals(10, properties["maxResults"]!!.jsonObject["maximum"]!!.jsonPrimitive.int)
        assertEquals("array", properties["includeDomains"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("array", properties["excludeDomains"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals(0, properties["recencyDays"]!!.jsonObject["minimum"]!!.jsonPrimitive.int)
    }

    @Test
    fun `firecrawl search sends v2 payload and normalizes result`() = runBlocking {
        val response = """
            {
              "success": true,
              "data": {
                "web": [
                  {
                    "title": "Firecrawl title",
                    "url": "https://allowed.example/fire",
                    "description": "Firecrawl snippet",
                    "publishedDate": "2026-07-31"
                  }
                ]
              }
            }
        """.trimIndent()
        val server = server("/v2/search", response)
        val tool = tool(WebSearchProvider.FIRECRAWL, server.url("/v2/search"))

        val result = tool.execute("fire-call", arguments())

        assertEquals("POST", server.request.method)
        assertEquals("/v2/search", server.request.path)
        assertEquals("Bearer firecrawl-key", server.request.authorization)
        assertJsonEquals(
            """
                {
                  "query": "latest kotlin",
                  "limit": 3,
                  "safe": true,
                  "includeDomains": ["allowed.example"],
                  "tbs": "cdr:1,cd_min:07/30/2026,cd_max:08/01/2026"
                }
            """.trimIndent(),
            server.request.body
        )
        assertNormalized(result.content, "Firecrawl title", "https://allowed.example/fire", "Firecrawl snippet", "2026-07-31")
    }

    @Test
    fun `firecrawl search omits domain filters when both lists are empty`() = runBlocking {
        val server = server("/v2/search", """{"success":true,"data":{"web":[]}}""")
        val tool = tool(WebSearchProvider.FIRECRAWL, server.url("/v2/search"))

        tool.execute(
            "fire-empty-domains-call",
            buildJsonObject {
                put("query", "latest kotlin")
                put("maxResults", 3)
            }
        )

        assertJsonEquals(
            """
                {
                  "query": "latest kotlin",
                  "limit": 3,
                  "safe": true
                }
            """.trimIndent(),
            server.request.body
        )
    }

    @Test
    fun `perplexity search sends search api payload and normalizes result`() = runBlocking {
        val response = """
            {
              "results": [
                {
                  "title": "Perplexity title",
                  "url": "https://allowed.example/perplexity",
                  "snippet": "Perplexity snippet",
                  "date": "2026-07-30"
                }
              ]
            }
        """.trimIndent()
        val server = server("/search", response)
        val tool = tool(WebSearchProvider.PERPLEXITY, server.url("/search"))

        val result = tool.execute("perplexity-call", arguments())

        assertEquals("Bearer perplexity-key", server.request.authorization)
        assertJsonEquals(
            """
                {
                  "query": "latest kotlin",
                  "max_results": 3,
                  "search_domain_filter": ["allowed.example"],
                  "search_after_date_filter": "07/30/2026"
                }
            """.trimIndent(),
            server.request.body
        )
        assertNormalized(result.content, "Perplexity title", "https://allowed.example/perplexity", "Perplexity snippet", "2026-07-30")
    }

    @Test
    fun `exa search sends contents payload and normalizes result`() = runBlocking {
        val response = """
            {
              "results": [
                {
                  "title": "Exa title",
                  "url": "https://allowed.example/exa",
                  "publishedDate": "2026-07-29",
                  "highlights": ["Exa snippet"]
                }
              ]
            }
        """.trimIndent()
        val server = server("/search", response)
        val tool = tool(WebSearchProvider.EXA, server.url("/search"))

        val result = tool.execute("exa-call", arguments())

        assertEquals("", server.request.authorization)
        assertEquals("exa-key", server.request.apiKey)
        assertJsonEquals(
            """
                {
                  "query": "latest kotlin",
                  "numResults": 3,
                  "moderation": true,
                  "includeDomains": ["allowed.example"],
                  "startPublishedDate": "2026-07-30T12:00:00Z",
                  "contents": {"highlights": true}
                }
            """.trimIndent(),
            server.request.body
        )
        assertNormalized(result.content, "Exa title", "https://allowed.example/exa", "Exa snippet", "2026-07-29")
    }

    @Test
    fun `validation errors return bounded tool error without calling provider`() = runBlocking {
        val server = server("/search", """{"results": []}""")
        val tool = tool(WebSearchProvider.EXA, server.url("/search"))

        val result = tool.execute(
            "bad-call",
            buildJsonObject {
                put("query", " ")
                put("maxResults", 11)
                put("includeDomains", JsonArray(listOf(JsonPrimitive("allowed.example"))))
                put("excludeDomains", JsonArray(listOf(JsonPrimitive("blocked.example"))))
                put("recencyDays", -1)
            }
        )

        assertTrue(result.isError)
        assertEquals("bad-call", result.callId)
        assertTrue((result.content as ToolResultContent.Text).text.contains("query is required"))
        assertEquals("", server.request.body)
    }

    @Test
    fun `invalid argument types return tool error without calling provider`() = runBlocking {
        val server = server("/search", """{"results": []}""")
        val tool = tool(WebSearchProvider.EXA, server.url("/search"))

        val result = tool.execute(
            "bad-type-call",
            buildJsonObject {
                put("query", "latest kotlin")
                put("maxResults", "lots")
                put("includeDomains", "allowed.example")
                put("recencyDays", "soon")
            }
        )

        assertTrue(result.isError)
        val text = (result.content as ToolResultContent.Text).text
        assertTrue(text.contains("maxResults must be an integer"))
        assertTrue(text.contains("includeDomains must be an array"))
        assertTrue(text.contains("recencyDays must be an integer"))
        assertEquals("", server.request.body)
    }

    @Test
    fun `numeric arguments reject json strings without calling provider`() = runBlocking {
        val server = server("/search", """{"results": []}""")
        val tool = tool(WebSearchProvider.EXA, server.url("/search"))

        val result = tool.execute(
            "string-number-call",
            buildJsonObject {
                put("query", "latest kotlin")
                put("maxResults", "3")
                put("recencyDays", "2")
            }
        )

        assertTrue(result.isError)
        val text = (result.content as ToolResultContent.Text).text
        assertTrue(text.contains("maxResults must be an integer"))
        assertTrue(text.contains("recencyDays must be an integer"))
        assertEquals("", server.request.body)
    }

    @Test
    fun `domain arrays reject non string elements without calling provider`() = runBlocking {
        val server = server("/search", """{"results": []}""")
        val tool = tool(WebSearchProvider.EXA, server.url("/search"))

        val result = tool.execute(
            "bad-domain-element-call",
            buildJsonObject {
                put("query", "latest kotlin")
                put("includeDomains", JsonArray(listOf(JsonPrimitive("allowed.example"), JsonPrimitive(3))))
                put("excludeDomains", JsonArray(listOf(JsonNull)))
            }
        )

        assertTrue(result.isError)
        val text = (result.content as ToolResultContent.Text).text
        assertTrue(text.contains("domains must be strings"))
        assertEquals("", server.request.body)
    }

    @Test
    fun `provider http errors return tool error`() = runBlocking {
        val server = server("/search", """{"error":"rate limit"}""", status = 429)
        val tool = tool(WebSearchProvider.EXA, server.url("/search"))

        val result = tool.execute("http-call", arguments())

        assertTrue(result.isError)
        val error = result.content.toString()
        assertTrue(error.contains("Exa web search rate limit"))
        assertTrue(error.contains("HTTP 429"))
        assertTrue(error.contains("Wait before retrying"))
    }

    @Test
    fun `missing required result fields return tool error`() = runBlocking {
        val server = server("/search", """{"results":[{"title":"Missing URL"}]}""")
        val tool = tool(WebSearchProvider.EXA, server.url("/search"))

        val result = tool.execute("missing-call", arguments())

        assertTrue(result.isError)
        assertEquals("PARSE_FAILED", result.errorCode)
        assertTrue(result.content.toString().contains("bodyReceived"))
    }

    @Test
    fun searchAuthenticationFailuresNameTheSeparateSearchProvider() = runBlocking {
        val server = server("/search", """{"error":{"message":"User not found. perplexity-key"}}""", status = 401)
        val result = tool(WebSearchProvider.PERPLEXITY, server.url("/search")).execute("auth-call", arguments())
        val message = result.content.toString()
        assertTrue(result.isError)
        assertTrue(message.contains("Perplexity"))
        assertTrue(message.contains("HTTP 401"))
        assertTrue(message.contains("Plugins/Tools"))
        assertTrue(message.contains("configured separately"))
        assertTrue(!message.contains("perplexity-key"))
    }

    @Test
    fun `Perplexity authentication failure backs off across tool instances`() = runBlocking {
        val server = server("/search", """{"error":{"message":"invalid key"}}""", status = 401)
        assertTrue(tool(WebSearchProvider.PERPLEXITY, server.url("/search")).execute("first", arguments()).isError)
        assertTrue(tool(WebSearchProvider.PERPLEXITY, server.url("/search")).execute("second", arguments()).isError)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun pastedSearchKeysAreTrimmedBeforeSending() = runBlocking {
        val server = server("/search", """{"results":[]}""")
        val client = NetworkClient(CIO).also { networkClients += it }
        WebSearchTool(WebSearchProviderConfig(WebSearchProvider.EXA, "  exa-key\n", server.url("/search")), client, clock).owned()
            .execute("trim-call", arguments())
        assertEquals("exa-key", server.request.apiKey)
    }

    private fun tool(provider: WebSearchProvider, endpointUrl: String): WebSearchTool {
        val networkClient = NetworkClient(CIO)
        networkClients += networkClient
        return WebSearchTool(
            config = WebSearchProviderConfig(provider, "${provider.name.lowercase()}-key", endpointUrl),
            networkClient = networkClient,
            clock = clock
        ).owned()
    }

    private fun WebSearchTool.owned(): WebSearchTool = also { ownedTools += it }

    private fun arguments(): JsonObject = buildJsonObject {
        put("query", "latest kotlin")
        put("maxResults", 3)
        put("includeDomains", JsonArray(listOf(JsonPrimitive("allowed.example"))))
        put("recencyDays", 2)
    }

    private fun server(path: String, response: String, status: Int = 200, port: Int = 0): RecordingServer {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", port), 0)
        val recorder = RecordingServer(server)
        server.createContext(path) { exchange ->
            recorder.requestCount += 1
            recorder.request = RecordedRequest(
                method = exchange.requestMethod,
                path = exchange.requestURI.path,
                authorization = exchange.requestHeaders.getFirst("Authorization").orEmpty(),
                apiKey = exchange.requestHeaders.getFirst("x-api-key").orEmpty(),
                subscriptionToken = exchange.requestHeaders.getFirst("X-Subscription-Token").orEmpty(),
                query = exchange.requestURI.rawQuery.orEmpty().split('&').filter { it.isNotEmpty() }.associate {
                    val pair = it.split('=', limit = 2)
                    URLDecoder.decode(pair[0], "UTF-8") to URLDecoder.decode(pair.getOrElse(1) { "" }, "UTF-8")
                },
                body = exchange.requestBody.bufferedReader().readText()
            )
            exchange.respond(status, response)
        }
        server.start()
        servers += server
        return recorder
    }

    private fun HttpExchange.respond(status: Int, body: String) {
        val bytes = body.toByteArray()
        responseHeaders.add("Content-Type", "application/json")
        sendResponseHeaders(status, bytes.size.toLong())
        responseBody.use { it.write(bytes) }
    }

    private fun assertNormalized(
        content: ToolResultContent,
        title: String,
        url: String,
        snippet: String,
        publishedDate: String
    ) {
        val result = (content as ToolResultContent.Json).value.jsonObject["results"]!!.jsonArray.single().jsonObject
        assertEquals(title, result["title"]!!.jsonPrimitive.content)
        assertEquals(url, result["url"]!!.jsonPrimitive.content)
        assertEquals(snippet, result["snippet"]!!.jsonPrimitive.content)
        assertEquals(publishedDate, result["publishedDate"]!!.jsonPrimitive.content)
    }

    private fun assertJsonEquals(expected: String, actual: String) {
        assertEquals(NetworkClient.json.parseToJsonElement(expected), NetworkClient.json.parseToJsonElement(actual))
    }
}

private class RecordingServer(private val server: HttpServer) {
    var request: RecordedRequest = RecordedRequest("", "", "", "", "")
    var requestCount: Int = 0

    fun url(path: String): String = "http://127.0.0.1:${server.address.port}$path"
}

private data class RecordedRequest(
    val method: String,
    val path: String,
    val authorization: String,
    val apiKey: String,
    val body: String,
    val subscriptionToken: String = "",
    val query: Map<String, String> = emptyMap()
)
