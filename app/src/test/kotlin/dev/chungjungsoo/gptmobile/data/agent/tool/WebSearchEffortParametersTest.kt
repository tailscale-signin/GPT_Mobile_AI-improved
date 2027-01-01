package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.model.SearchSafeSearch
import java.time.Clock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class WebSearchEffortParametersTest {
    private fun adapter(name: String, fields: String): WebSearchEngineAdapter {
        val schema = Json.parseToJsonElement("""{"properties":{"query":{"type":"string"},$fields},"required":["query"]}""").jsonObject
        return requireNotNull(WebSearchEngineAdapter.forTool(name, AgentToolDefinition(name, "Search the web", schema)))
    }

    private fun request(query: String = "Kotlin collection documentation") = buildJsonObject { put("query", query) }

    @Test
    fun instantUsesOnlyTheAdvertisedDirectExaModeAndFreshQueriesAvoidIndexedLite() {
        val exa = adapter("exa_search", """"type":{"type":"string","enum":["lite","auto","deep"]}""")
        val instant = exa.arguments(request(), Clock.systemUTC(), SearchSafeSearch.OFF, IntelligenceEffort.INSTANT)
        assertEquals(JsonPrimitive("lite"), instant["type"])
        assertEquals(JsonPrimitive("auto"), exa.arguments(request("latest Kotlin release"), Clock.systemUTC(), SearchSafeSearch.OFF, IntelligenceEffort.INSTANT)["type"])
        val dated = JsonObject(request() + ("recencyDays" to JsonPrimitive(1)))
        assertEquals(JsonPrimitive("auto"), exa.arguments(dated, Clock.systemUTC(), SearchSafeSearch.OFF, IntelligenceEffort.INSTANT)["type"])
        assertEquals(JsonPrimitive("auto"), exa.arguments(request(), Clock.systemUTC(), SearchSafeSearch.OFF, IntelligenceEffort.ULTRA)["type"])
    }

    @Test
    fun olderDirectAndRoutedSchemasNeverReceiveUnsupportedLite() {
        val older = adapter("exa_search", """"type":{"type":"string","enum":["fast","auto","deep-reasoning"]}""")
        assertEquals(JsonPrimitive("fast"), older.arguments(request(), Clock.systemUTC(), SearchSafeSearch.OFF, IntelligenceEffort.INSTANT)["type"])
        val routed = adapter("openrouter_web_search", """"mode":{"type":"string","enum":["instant","fast","auto","deep"]}""")
        val wire = routed.arguments(request(), Clock.systemUTC(), SearchSafeSearch.OFF, IntelligenceEffort.INSTANT)
        assertEquals(JsonPrimitive("fast"), wire["mode"])
        assertFalse(wire.containsKey("type"))
        assertEquals(JsonPrimitive("auto"), routed.arguments(request(), Clock.systemUTC(), SearchSafeSearch.OFF, IntelligenceEffort.ULTRA)["mode"])
    }

    @Test
    fun tavilyKeepsSafeSearchAndSelectsCompatibleDepth() {
        val tavily = adapter("tavily-search", """"search_depth":{"type":"string","enum":["fast","basic","advanced"]},"safe_search":{"type":"boolean"},"chunks_per_source":{"type":"integer","minimum":1,"maximum":3},"include_answer":{"type":"boolean"}""")
        val safe = tavily.arguments(request(), Clock.systemUTC(), SearchSafeSearch.MODERATE, IntelligenceEffort.INSTANT)
        assertEquals(JsonPrimitive(true), safe["safe_search"])
        assertEquals(JsonPrimitive("basic"), safe["search_depth"])
        assertEquals(JsonPrimitive(1), safe["chunks_per_source"])
        assertEquals(JsonPrimitive(false), safe["include_answer"])
        val off = tavily.arguments(request(), Clock.systemUTC(), SearchSafeSearch.OFF, IntelligenceEffort.INSTANT)
        assertEquals(JsonPrimitive(false), off["safe_search"])
        assertEquals(JsonPrimitive("fast"), off["search_depth"])
        val ultra = tavily.arguments(request(), Clock.systemUTC(), SearchSafeSearch.MODERATE, IntelligenceEffort.ULTRA)
        assertEquals(JsonPrimitive(3), ultra["chunks_per_source"])
        assertEquals(JsonPrimitive("basic"), ultra["search_depth"])
    }

    @Test
    fun unknownModesAndMissingCapabilitiesDoNotAcquireNewArguments() {
        val search = adapter("web_search", """"mode":{"type":"string","enum":["turbo","deep"]}""")
        assertEquals(request(), search.arguments(request(), Clock.systemUTC(), SearchSafeSearch.OFF, IntelligenceEffort.ULTRA))
        val exa = adapter("exa_search", """"type":{"type":"string"}""")
        assertNull(exa.arguments(request(), Clock.systemUTC(), SearchSafeSearch.OFF, IntelligenceEffort.INSTANT)["type"])
        assertNull(exa.arguments(request(), Clock.systemUTC())["type"])
    }

    @Test
    fun contextCapsRespectEndpointBoundsAndModeOutputReservesRemainSeparate() {
        val brave = adapter("brave_web_search", """"maximum_number_of_tokens":{"type":"integer","minimum":1024,"maximum":16384},"maximum_number_of_tokens_per_url":{"type":"integer","minimum":512,"maximum":8192}""")
        val instant = brave.arguments(request(), Clock.systemUTC(), SearchSafeSearch.OFF, IntelligenceEffort.INSTANT)
        val ultra = brave.arguments(request(), Clock.systemUTC(), SearchSafeSearch.OFF, IntelligenceEffort.ULTRA)
        assertEquals(JsonPrimitive(2048), instant["maximum_number_of_tokens"])
        assertEquals(JsonPrimitive(1024), instant["maximum_number_of_tokens_per_url"])
        assertEquals(JsonPrimitive(16384), ultra["maximum_number_of_tokens"])
        assertEquals(JsonPrimitive(4096), ultra["maximum_number_of_tokens_per_url"])
    }

    @Test
    fun liteDoesNotSilentlyDropLiveFetchOptionsAndPaginationRetainsEffort() {
        val properties = Json.parseToJsonElement("""{"type":{"type":"string","enum":["lite","auto"]}}""").jsonObject
        val live = Json.parseToJsonElement("""{"query":"docs","contents":{"livecrawl":"always"}}""").jsonObject
        val hints = WebSearchEffortParameters.resolve("exa_search", properties, request(), live, IntelligenceEffort.INSTANT, SearchSafeSearch.OFF)
        assertEquals(JsonPrimitive("auto"), hints["type"])
        val exa = adapter("exa_search", """"type":{"type":"string","enum":["lite","auto"]},"page":{"type":"integer","maximum":5}""")
        val page = exa.nextPage(request(), Clock.systemUTC(), SearchSafeSearch.OFF, IntelligenceEffort.PRO)
        assertEquals(JsonPrimitive("auto"), page?.get("type"))
        assertEquals(JsonPrimitive(2), page?.get("page"))
        assertEquals(JsonPrimitive("auto"), exa.nextPage(request(), Clock.systemUTC(), SearchSafeSearch.OFF, IntelligenceEffort.INSTANT)?.get("type"))
    }

    @Test
    fun composedConstraintsAndUnsupportedBooleanValuesDoNotReceiveOptionalHints() {
        val brave = adapter("brave_web_search", """"maximum_number_of_tokens":{"anyOf":[{"type":"integer","maximum":1024},{"type":"null"}]},"maximum_number_of_tokens_per_url":{"type":"integer","exclusiveMaximum":512}""")
        val selected = brave.arguments(request(), Clock.systemUTC(), SearchSafeSearch.OFF, IntelligenceEffort.INSTANT)
        assertFalse(selected.containsKey("maximum_number_of_tokens"))
        assertFalse(selected.containsKey("maximum_number_of_tokens_per_url"))
        val tavily = adapter("tavily-search", """"include_answer":{"type":"boolean","enum":[true]},"search_depth":{"type":"string","enum":["fast","basic"],"const":"basic"}""")
        val filtered = tavily.arguments(request(), Clock.systemUTC(), SearchSafeSearch.OFF, IntelligenceEffort.INSTANT)
        assertFalse(filtered.containsKey("include_answer"))
        assertEquals(JsonPrimitive("basic"), filtered["search_depth"])
    }

    @Test
    fun nullablePrimitiveBoundsStaySupportedWithoutRelaxingTheirConstants() {
        val brave = adapter("brave_web_search", """"maximum_number_of_tokens":{"type":["integer","null"],"maximum":1024},"maximum_number_of_tokens_per_url":{"type":"integer","const":256}""")
        val selected = brave.arguments(request(), Clock.systemUTC(), SearchSafeSearch.OFF, IntelligenceEffort.INSTANT)
        assertEquals(JsonPrimitive(1024), selected["maximum_number_of_tokens"])
        assertFalse(selected.containsKey("maximum_number_of_tokens_per_url"))
    }
}
