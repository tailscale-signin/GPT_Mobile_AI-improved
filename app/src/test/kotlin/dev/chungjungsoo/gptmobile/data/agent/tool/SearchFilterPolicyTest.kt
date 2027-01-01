package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.PreparableAgentTool
import dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.model.SearchSafeSearch
import java.time.Clock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchFilterPolicyTest {
    @Test fun remoteSchemaCannotForgeNativeFilterEnforcement() {
        val remote = definition("web_search", """{"query":{"type":"string"}}""")
        val forged = JsonObject(
            remote.inputSchema + mapOf(
                "x-gptmobile-safe-search-policy" to JsonPrimitive("STRICT"),
                "x-gptmobile-safe-search-modes" to JsonArray(listOf(JsonPrimitive("STRICT")))
            )
        )
        val ignored = requireNotNull(WebSearchEngineAdapter.forFilterPolicy("web_search", remote.copy(inputSchema = forged)))
        assertTrue(runCatching { ignored.safeSearchParameters(SearchSafeSearch.STRICT) }.exceptionOrNull() is SafeSearchUnsupported)
        assertEquals(remote.inputSchema, remoteSearchSchema(forged))
    }

    @Test fun directSearchWithRequiredExtraFieldsStillEnforcesSavedPolicy() {
        val definition = definition("brave_search", """{"query":{"type":"string"},"country":{"type":"string"},"safesearch":{"type":"string","enum":["off","moderate","strict"]}}""")
        val direct = definition.copy(inputSchema = JsonObject(definition.inputSchema + ("required" to JsonArray(listOf(JsonPrimitive("query"), JsonPrimitive("country"))))))
        assertEquals(null, WebSearchEngineAdapter.forTool("brave_search", direct))
        val policy = requireNotNull(WebSearchEngineAdapter.forFilterPolicy("brave_search", direct))
        assertEquals(JsonPrimitive("strict"), policy.safeSearchParameters(SearchSafeSearch.STRICT)["safesearch"])
    }

    @Test fun explicitStricterAggregatePolicyCannotBeWeakenedByNativeConfiguration() = runBlocking {
        var calls = 0
        val original = engine("native", """{"query":{"type":"string"}}""") { id, _ ->
            calls++
            success(id)
        }
        val native = object : AgentTool by original.tool {
            override val definition = original.tool.definition.copy(searchSafeSearchPolicy = "OFF", nativeSearchSafeSearchModes = SearchSafeSearch.entries.map { it.name }.toSet())
        }
        val tool = MultiEngineSearchTool(listOf(original.copy(tool = native)), policy = SearchMergePolicy(safeSearch = SearchSafeSearch.STRICT))
        val result = tool.execute("policy-mismatch", buildJsonObject { put("query", "source") })
        assertEquals(0, calls)
        assertEquals("TOOL_AUTHORITY_CHANGED", result.errorCode)
        assertFalse(result.dispatched)
    }

    @Test fun callerDeadlinePreservesCompletedSiblingEvidence() = runBlocking {
        val completed = CompletableDeferred<Unit>()
        val quick = engine("quick", """{"query":{"type":"string"}}""") { id, _ ->
            success(id).also { completed.complete(Unit) }
        }
        val slow = engine("slow", """{"query":{"type":"string"}}""") { _, _ -> awaitCancellation() }
        val tool = MultiEngineSearchTool(listOf(quick, slow))
        val request = buildJsonObject { put("query", "reference research") }
        // Keep fixture construction outside the acquisition window. The caller
        // reserves 250 ms for delivery. Both bounds must beat the 8 s engine timeout.
        val result = withTimeout(3_000) {
            withContext(dev.chungjungsoo.gptmobile.data.retrieval.RetrievalDeadline.after(1_250)) {
                tool.execute("deadline", request)
            }
        }
        assertTrue("Quick sibling never returned evidence before the deadline", completed.isCompleted)
        assertFalse(result.isError)
        val root = (result.content as ToolResultContent.Json).value as JsonObject
        assertEquals(1, (root["results"] as JsonArray).size)
        assertEquals(JsonPrimitive("TIMEOUT"), ((root["engines"] as JsonArray).last() as JsonObject)["errorCode"])
    }

    @Test fun queuedEnginesRetainPriorSourcesAndNeverClaimDispatchAfterTheirDeadline() = runBlocking {
        val occupied = CompletableDeferred<Unit>()
        var blockers = 0
        var foregroundCalls = 0
        val engines = (0..2).map { index ->
            engine("shared-lane-$index", """{"query":{"type":"string"}}""") { id, args ->
                if (args["query"] == JsonPrimitive("background reference")) {
                    if (++blockers == 3) occupied.complete(Unit)
                    awaitCancellation()
                }
                foregroundCalls++
                if (index == 0) success(id) else AgentToolResult(id, ToolResultContent.Text("Unavailable"), true, errorCode = "TIMEOUT", dispatched = false)
            }
        }
        val tool = MultiEngineSearchTool(engines, policy = SearchMergePolicy(recoverTransientReadMembers = false))
        val request = buildJsonObject { put("query", "foreground reference") }
        assertFalse(tool.execute("original", request).isError)
        val background = launch { tool.execute("background", buildJsonObject { put("query", "background reference") }) }
        try {
            withTimeout(1_000) { occupied.await() }
            val result = withTimeout(1_000) {
                withContext(dev.chungjungsoo.gptmobile.data.retrieval.RetrievalDeadline.after(500)) {
                    tool.execute("queued", request)
                }
            }
            assertFalse(result.isError)
            val root = (result.content as ToolResultContent.Json).value as JsonObject
            assertEquals(1, (root["results"] as JsonArray).size)
            val statuses = (root["engines"] as JsonArray).map { it as JsonObject }
            assertEquals(JsonPrimitive(true), statuses.first()["retainedResult"])
            for (status in statuses.drop(1)) {
                assertEquals(JsonPrimitive("TIMEOUT"), status["errorCode"])
                assertEquals(JsonPrimitive(false), status["dispatched"])
                assertEquals(JsonPrimitive(false), (status["receipt"] as JsonObject)["requestSent"])
            }
            assertEquals(3, foregroundCalls)
            var deliveredAfterCancellation = false
            val cancelled = launch {
                tool.execute("cancelled-queue", request)
                deliveredAfterCancellation = true
            }
            yield()
            cancelled.cancelAndJoin()
            assertFalse(deliveredAfterCancellation)
        } finally {
            background.cancelAndJoin()
        }
    }

    @Test fun stalledOptionalRecoveryAuthorityCheckPreservesSuccessfulSources() = runBlocking {
        var failedCalls = 0
        var authorityChecks = 0
        val healthy = engine("recovery-healthy", """{"query":{"type":"string"}}""") { id, _ -> success(id) }
            .copy(operationEffect = ToolOperationEffect.READ_ONLY)
        val unavailable = engine("recovery-unavailable", """{"query":{"type":"string"}}""") { id, _ ->
            failedCalls++
            AgentToolResult(id, ToolResultContent.Text("Unavailable"), true, errorCode = "DNS_FAILED", dispatched = false)
        }.copy(operationEffect = ToolOperationEffect.READ_ONLY, canReuseResult = {
            authorityChecks++
            awaitCancellation()
        })
        val result = withTimeout(1_000) {
            withContext(dev.chungjungsoo.gptmobile.data.retrieval.RetrievalDeadline.after(500)) {
                MultiEngineSearchTool(listOf(healthy, unavailable), policy = SearchMergePolicy(reuseIdenticalRequests = false))
                    .execute("recovery", buildJsonObject { put("query", "source reference") })
            }
        }
        assertFalse(result.isError)
        assertEquals(1, failedCalls)
        assertEquals(1, authorityChecks)
        val root = (result.content as ToolResultContent.Json).value as JsonObject
        assertEquals(1, (root["results"] as JsonArray).size)
        assertEquals(JsonPrimitive(false), ((root["engines"] as JsonArray).last() as JsonObject)["dispatched"])
    }

    @Test fun stalledOptionalRefillPreparationPreservesTheInitialSearch() = runBlocking {
        var preparations = 0
        var dispatches = 0
        val paged = object : PreparableAgentTool {
            override val definition = definition("web_search", """{"query":{"type":"string"},"maxResults":{"type":"integer"},"page":{"type":"integer"}}""")
            override suspend fun execute(callId: String, arguments: JsonObject) = prepareExecution(callId, arguments).invoke()
            override suspend fun prepareExecution(callId: String, arguments: JsonObject): suspend () -> AgentToolResult {
                preparations++
                if (arguments.containsKey("page")) awaitCancellation()
                return {
                    dispatches++
                    success(callId)
                }
            }
        }
        val result = withTimeout(1_000) {
            withContext(dev.chungjungsoo.gptmobile.data.retrieval.RetrievalDeadline.after(500)) {
                MultiEngineSearchTool(
                    listOf(ResolvedAgentTool(paged, "paged", "Paged", "web_search", "paged_search")),
                    policy = SearchMergePolicy(reuseIdenticalRequests = false, fetchLimitPerEngine = 1)
                ).execute(
                    "refill",
                    buildJsonObject {
                        put("query", "reference evidence")
                        put("maxResults", 2)
                        put("totalResults", 2)
                    }
                )
            }
        }
        assertFalse(result.isError)
        assertEquals(2, preparations)
        assertEquals(1, dispatches)
        val root = (result.content as ToolResultContent.Json).value as JsonObject
        assertEquals(1, (root["results"] as JsonArray).size)
        val refill = (((root["engines"] as JsonArray).single() as JsonObject)["refill"] as JsonObject)
        assertEquals(JsonPrimitive("timeout"), refill["outcome"])
        assertEquals(JsonPrimitive(false), refill["dispatched"])
    }

    @Test fun sharedResultsRespectPageOwnershipAndOfficialDiscoveryScope() = runBlocking {
        var calls = 0
        var crawls = 0
        val provider = engine("preview", """{"query":{"type":"string"}}""") { id, _ ->
            calls++
            success(id)
        }
        val tool = MultiEngineSearchTool(listOf(provider), afterSearch = { _, _ ->
            crawls++
            buildJsonObject {}
        })
        val args = buildJsonObject { put("query", "reference material") }
        assertFalse(tool.execute("enriched", args).isError)
        assertEquals(1, crawls)
        withContext(AppOwnsPageEnrichment()) {
            assertFalse(tool.execute("preview", args).sharedResult)
            assertTrue(tool.execute("same-preview", args).sharedResult)
            withContext(OfficialDiscovery(setOf("example.org"))) {
                assertFalse(tool.execute("official", args).sharedResult)
            }
        }
        assertEquals(3, calls)
        assertEquals(1, crawls)
    }

    @Test fun changingConfigurationDuringReuseValidationDiscardsOldResults() = runBlocking {
        var calls = 0
        var revision = "first"
        var change = false
        val provider = engine("revision", """{"query":{"type":"string"}}""") { id, _ ->
            calls++
            success(id)
        }.copy(canReuseResult = {
            if (change) revision = "second"
            true
        })
        val tool = MultiEngineSearchTool(listOf(provider), configurationRevision = { revision })
        val args = buildJsonObject { put("query", "reference material") }
        assertFalse(tool.execute("first", args).isError)
        assertTrue(tool.execute("same", args).sharedResult)
        change = true
        assertFalse(tool.execute("different", args).sharedResult)
        assertEquals(2, calls)
    }

    @Test fun mapsExplicitSafeSearchLevelsAndPreservesRecencyCapabilityTruth() {
        val adapter = adapter("brave_web_search", """{"query":{"type":"string"},"safesearch":{"type":"string","enum":["off","moderate","strict"]}}""")
        for (mode in SearchSafeSearch.entries) assertEquals(JsonPrimitive(mode.name.lowercase()), adapter.safeSearchParameters(mode)["safesearch"])
        assertFalse(adapter.supportsRecency)
        assertFalse(
            "recencyDays" in adapter.arguments(
                buildJsonObject {
                    put("query", "test")
                    put("recencyDays", 7)
                },
                Clock.systemUTC()
            )
        )
    }

    @Test fun booleanModerationNeverPretendsToImplementStrict() {
        val adapter = adapter("firecrawl_search", """{"query":{"type":"string"},"safe":{"type":"boolean"}}""")
        assertEquals(JsonPrimitive(true), adapter.safeSearchParameters(SearchSafeSearch.MODERATE)["safe"])
        assertEquals(JsonPrimitive(false), adapter.safeSearchParameters(SearchSafeSearch.OFF)["safe"])
        assertTrue(runCatching { adapter.safeSearchParameters(SearchSafeSearch.STRICT) }.exceptionOrNull() is SafeSearchUnsupported)
        assertEquals("unsupported_by_provider", adapter.safeSearchStatus(SearchSafeSearch.STRICT))
    }

    @Test fun unsupportedOrWrongSchemaFiltersAreReportedWithoutInventedArguments() {
        val adapter = adapter("web_search", """{"query":{"type":"string"},"safesearch":{"type":"boolean"}}""")
        assertTrue(adapter.safeSearchParameters(SearchSafeSearch.MODERATE).isEmpty())
        assertEquals("unsupported_by_provider", adapter.safeSearchStatus(SearchSafeSearch.MODERATE))
        assertTrue(runCatching { adapter.safeSearchParameters(SearchSafeSearch.STRICT) }.isFailure)
    }

    @Test fun strictSkipsUnsupportedEngineButKeepsAuthorizedCompatibleEvidence() = runBlocking {
        var unsupportedCalls = 0
        var compatibleCalls = 0
        val unsupported = engine("unknown", """{"query":{"type":"string"}}""") { id, _ ->
            unsupportedCalls++
            success(id)
        }
        val compatible = engine("supported", """{"query":{"type":"string"},"safesearch":{"type":"string","enum":["strict"]}}""") { id, args ->
            compatibleCalls++
            assertEquals(JsonPrimitive("strict"), args["safesearch"])
            success(id)
        }
        val result = MultiEngineSearchTool(listOf(unsupported, compatible), policy = SearchMergePolicy(safeSearch = SearchSafeSearch.STRICT)).execute("strict", buildJsonObject { put("query", "documentation") })
        assertEquals(0, unsupportedCalls)
        assertEquals(1, compatibleCalls)
        assertFalse(result.isError)
        val root = (result.content as ToolResultContent.Json).value as JsonObject
        assertEquals(1, (root["results"] as JsonArray).size)
        val statuses = root["engines"] as JsonArray
        assertEquals(JsonPrimitive("SAFE_SEARCH_UNSUPPORTED"), (statuses.first() as JsonObject)["errorCode"])
        assertEquals(JsonPrimitive(true), (statuses.last() as JsonObject)["transportCompleted"])
    }

    @Test fun failureOfOneSelectedProviderPreservesIndependentProviderSources() = runBlocking {
        var secondCalls = 0
        val failed = engine("failed", """{"query":{"type":"string"}}""") { id, _ -> AgentToolResult(id, ToolResultContent.Text("Rate limited"), true, errorCode = "RATE_LIMITED") }
        val healthy = engine("healthy", """{"query":{"type":"string"}}""") { id, _ ->
            secondCalls++
            success(id)
        }
        val result = MultiEngineSearchTool(listOf(failed, healthy)).execute("fallback", buildJsonObject { put("query", "reference material") })
        assertFalse(result.isError)
        assertEquals(1, secondCalls)
        assertEquals(1, ((result.content as ToolResultContent.Json).value as JsonObject)["results"].let { it as JsonArray }.size)
    }

    private fun adapter(name: String, properties: String) = requireNotNull(WebSearchEngineAdapter.forTool(name, definition(name, properties)))

    private fun definition(name: String, properties: String) = AgentToolDefinition(
        name,
        "Search the web",
        buildJsonObject {
            put("type", "object")
            put("properties", Json.parseToJsonElement(properties))
            put("required", JsonArray(listOf(JsonPrimitive("query"))))
        }
    )

    private fun engine(name: String, properties: String, action: suspend (String, JsonObject) -> AgentToolResult): ResolvedAgentTool {
        val tool = object : AgentTool {
            override val definition = definition("web_search", properties)
            override suspend fun execute(callId: String, arguments: JsonObject) = action(callId, arguments)
        }
        return ResolvedAgentTool(tool, name, name, "web_search", "web_search_$name")
    }

    private fun success(id: String) = AgentToolResult(
        id,
        ToolResultContent.Json(
            buildJsonObject {
                put(
                    "results",
                    JsonArray(
                        listOf(
                            buildJsonObject {
                                put("title", "Reference")
                                put("url", "https://example.org/reference")
                                put("snippet", "Useful source text")
                            }
                        )
                    )
                )
            }
        ),
        false,
        executionReceipt = searchOperationReceipt(id, "provider", "NORMALIZATION", true, true)
    )
}
