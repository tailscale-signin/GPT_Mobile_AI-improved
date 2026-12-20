package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentRunLimits
import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolExecutionBudget
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.model.DeepResearchSettings
import dev.chungjungsoo.gptmobile.data.model.ModelDelegationSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalResearchWorkflowTest {
    @Test fun `shared discovery exhaustion retains verification allowance for collected snippets`() = runTest {
        val budget = dev.chungjungsoo.gptmobile.data.agent.ResearchBudget(24)
        val discovery = dev.chungjungsoo.gptmobile.data.agent.ResearchBudget.Phase.DISCOVERY
        while (budget.snapshot().remainingByPhase.getValue(discovery) > 2) budget.tryCharge(discovery, true)
        val journal = object : dev.chungjungsoo.gptmobile.data.research.ResearchJournal {
            override suspend fun load(): dev.chungjungsoo.gptmobile.data.research.ResearchSnapshot? = null
            override suspend fun save(snapshot: dev.chungjungsoo.gptmobile.data.research.ResearchSnapshot) = Unit
            override fun stopRequested() = false
            override fun budget(totalLogicalCalls: Int, downloadLimitBytes: Int) = budget
        }
        var reads = 0
        var summaries = 0
        val search = tool("web_search") { id, _ -> response(id, """{"results":[{"title":"Benchmark","url":"https://example.org/latency","snippet":"Measured latency is 42 ms."}]}""") }
        val reader = tool("read_url") { id, _ ->
            reads++
            response(id, "{}")
        }
        val result = LocalResearchWorkflow(config, listOf(search, reader), { prompt, _ ->
            if (prompt.startsWith("Extract facts")) summaries++
            worker(prompt)
        }, journal = journal).run("Research latency", "shared")
        assertEquals(0, reads)
        assertEquals(1, summaries)
        assertEquals(0, budget.snapshot().remainingByPhase.getValue(discovery))
        assertEquals("true", Json.parseToJsonElement(result.handoff).jsonObject.getValue("partial").jsonPrimitive.content)
        assertTrue(result.handoff.contains("42 ms"))
    }

    @Test fun `authentication circuit survives worker restart while healthy reader remains available`() = runTest {
        val health = dev.chungjungsoo.gptmobile.data.agent.ResearchReaderHealth()
        val journal = object : dev.chungjungsoo.gptmobile.data.research.ResearchJournal {
            override suspend fun load(): dev.chungjungsoo.gptmobile.data.research.ResearchSnapshot? = null
            override suspend fun save(snapshot: dev.chungjungsoo.gptmobile.data.research.ResearchSnapshot) = Unit
            override fun stopRequested() = false
            override fun readerHealth() = health
        }
        var deniedCalls = 0
        var healthyCalls = 0
        val denied = tool("read_url") { id, _ ->
            deniedCalls++
            AgentToolResult(id, ToolResultContent.Text("invalid api key"), true, errorCode = "AUTH_FAILED")
        }.copy(modelToolName = "reader_denied")
        val healthy = tool("read_url") { id, _ ->
            healthyCalls++
            response(id, """{"content":"Verified latency is 42 ms.","links":[]}""")
        }.copy(modelToolName = "reader_healthy")
        repeat(2) { turn ->
            val result = LocalResearchWorkflow(
                config.copy(maxPages = 1, crawlDepth = 0),
                listOf(denied, healthy),
                { prompt, _ -> if (prompt.startsWith("Plan")) """{"queries":[],"urls":[]}""" else worker(prompt) },
                journal = journal
            ).run("Read https://example.org/latency", "worker-$turn")
            assertEquals(1, result.pagesRead)
        }
        assertEquals(1, deniedCalls)
        assertEquals(2, healthyCalls)
    }

    @Test fun `explicit site denial does not retry the page through another reader`() = runTest {
        var fallbackReads = 0
        val denied = tool("read_url") { id, _ ->
            AgentToolResult(id, ToolResultContent.Text("HTTP 403 access denied"), true)
        }
        val fallback = tool("read_url") { id, _ ->
            fallbackReads++
            response(id, """{"content":"Verified latency is 42 ms.","links":[]}""")
        }.copy(modelToolName = "reader_fallback")
        val result = LocalResearchWorkflow(
            config.copy(maxPages = 1, crawlDepth = 0),
            listOf(denied, fallback),
            { prompt, _ -> if (prompt.startsWith("Plan")) """{"queries":[],"urls":[]}""" else worker(prompt) }
        ).run("Read https://example.org/latency", "site-denial")
        assertEquals(0, fallbackReads)
        assertEquals(0, result.pagesRead)
    }

    @Test fun `target forbidden response is host scoped and leaves other hosts available`() {
        val health = dev.chungjungsoo.gptmobile.data.agent.ResearchReaderHealth()
        val outcome = researchReaderOutcome(AgentToolResult("read", ToolResultContent.Text("HTTP 403 Forbidden"), true), "")
        assertEquals(dev.chungjungsoo.gptmobile.data.agent.ToolOutcome.BLOCKED, outcome)
        health.record("reader", "https://denied.example/page", outcome)
        assertFalse(health.available("reader", "https://denied.example/another"))
        assertTrue(health.available("reader", "https://healthy.example/page"))
    }

    @Test fun `retrieved passages survive a failed summarizer independently of its handoff`() = runTest {
        var saved: dev.chungjungsoo.gptmobile.data.research.ResearchSnapshot? = null
        val journal = object : dev.chungjungsoo.gptmobile.data.research.ResearchJournal {
            override suspend fun load() = saved
            override suspend fun save(snapshot: dev.chungjungsoo.gptmobile.data.research.ResearchSnapshot) {
                saved = snapshot
            }
            override fun stopRequested() = false
        }
        val search = tool("web_search") { id, _ -> response(id, """{"results":[{"title":"Chronology","url":"https://example.org/history","snippet":"French history"}]}""") }
        val reader = tool("read_url") { id, _ -> response(id, """{"content":"The French Revolution began in 1789.","links":[]}""") }
        val failure = runCatching {
            LocalResearchWorkflow(config, listOf(search, reader), { prompt, _ ->
                when {
                    prompt.startsWith("Plan") -> """{"queries":["French history"],"urls":[]}"""
                    prompt.startsWith("Choose") -> """{"ids":["S1"]}"""
                    else -> error("injected summarizer failure")
                }
            }, journal = journal).run("French history", "evidence")
        }
        assertTrue(failure.isFailure)
        assertEquals("French history", saved?.task)
        assertTrue(saved?.sources?.single()?.passage.orEmpty().contains("1789"))
        assertEquals("https://example.org/history", saved?.sources?.single()?.url)
        assertFalse(saved?.complete == true)
    }

    @Test fun `collection leaves deadline headroom and marks incomplete coverage`() = runTest {
        var searches = 0
        val search = tool("web_search") { id, _ ->
            searches++
            delay(21_000)
            response(id, """{"results":[{"title":"Evidence","url":"https://example.org/history","snippet":"Retained evidence"}]}""")
        }
        val result = LocalResearchWorkflow(
            config.copy(preparationTimeoutSeconds = 30, maxPages = 0, maxSearchQueries = 3),
            listOf(search),
            { prompt, _ -> if (prompt.startsWith("Plan")) """{"queries":["one","two","three"],"urls":[]}""" else "Retained evidence [S1]." },
            nowMs = { testScheduler.currentTime }
        ).run("Research history", "headroom")
        assertEquals(1, searches)
        assertEquals(21_000L, testScheduler.currentTime)
        assertTrue(result.handoff.contains("reserve time"))
        assertEquals(LocalResearchOutcome.PARTIAL_USEFUL, result.outcome)
    }

    @Test fun `empty relevance selection does not crawl unrelated results`() = runTest {
        var reads = 0
        val search = tool("web_search") { id, _ -> response(id, """{"results":[{"title":"Unrelated","url":"https://example.org/other","snippet":"Unrelated lead"}]}""") }
        val reader = tool("read_url") { id, _ ->
            reads++
            response(id, "{}")
        }
        LocalResearchWorkflow(config, listOf(search, reader), { prompt, _ ->
            when {
                prompt.startsWith("Plan") -> """{"queries":["history"],"urls":[]}"""
                prompt.startsWith("Choose") -> """{"ids":[]}"""
                else -> "No relevant page evidence."
            }
        }).run("French history", "relevance")
        assertEquals(0, reads)
    }

    // These contracts exercise the retained legacy path; deep research uses the shared orchestrator.
    private val config = ModelDelegationSettings(
        enabled = true,
        maxPages = 2,
        crawlDepth = 1,
        maxSearchQueries = 1,
        deepResearch = DeepResearchSettings(enabled = false)
    )
    private fun tool(name: String, action: suspend (String, JsonObject) -> AgentToolResult): ResolvedAgentTool {
        val tool = object : AgentTool {
            override val definition = AgentToolDefinition(name, "", Json.parseToJsonElement(if (name == "read_url") """{"properties":{"url":{"type":"string"},"includeLinks":{"type":"boolean"}},"required":["url"]}""" else """{"properties":{"query":{"type":"string"}},"required":["query"]}""").jsonObject)
            override suspend fun execute(callId: String, arguments: JsonObject) = action(callId, arguments)
        }
        return ResolvedAgentTool(tool, null, name, name, name)
    }
    private fun response(id: String, json: String) = AgentToolResult(id, ToolResultContent.Json(Json.parseToJsonElement(json)), false)
    private fun worker(prompt: String): String = when {
        prompt.startsWith("Plan public-web") -> """{"queries":["local model latency"],"urls":[]}"""
        prompt.startsWith("Choose up to") -> """{"ids":["S1","S999"]}"""
        else -> "Measured latency is 42 ms [S1]."
    }

    @Test fun rejectedInputsAndUnreadSourcesCannotCertifyPreparation() = runTest {
        val invalid = LocalResearchWorkflow(config, emptyList(), { _, _ ->
            """{"queries":["  "],"urls":["https://example.org/invented"]}"""
        }).run("Research latency", "invalid")
        assertEquals(LocalResearchOutcome.NO_USEFUL_OUTPUT, invalid.outcome)
        assertTrue(invalid.handoff.contains("unusable"))
        val missing = LocalResearchWorkflow(config, emptyList(), { prompt, _ ->
            if (prompt.startsWith("Plan")) """{"queries":[],"urls":[]}""" else "invented finding"
        }).run("Read https://example.org/unread", "no-page")
        assertEquals(LocalResearchOutcome.NO_USEFUL_OUTPUT, missing.outcome)
        assertFalse(missing.handoff.contains("invented finding"))
    }

    @Test fun `non web tasks return to tool capable delegation without an ungrounded text answer`() = runTest {
        var generated = 0
        val result = LocalResearchWorkflow(config, emptyList(), { _, _ ->
            generated++
            """{"queries":[],"urls":[]}"""
        }).run("Inspect my repository and fix the failing test", "repository")
        assertEquals(LocalResearchOutcome.NO_RESEARCH_NEEDED, result.outcome)
        assertEquals("", result.handoff)
        assertEquals(1, generated)
    }

    @Test fun `local worker searches reads and crawls within host and page limits before handing off`() = runTest {
        val calls = mutableListOf<String>()
        val search = tool("web_search") { id, args ->
            calls += "search"
            assertEquals("local model latency", args.getValue("query").jsonPrimitive.content)
            response(id, """{"results":[{"title":"Official benchmark","url":"https://example.org/start","snippet":"Measured latency"}]}""")
        }
        val reader = tool("read_url") { id, args ->
            val url = args.getValue("url").jsonPrimitive.content
            calls += url
            assertEquals("true", args.getValue("includeLinks").jsonPrimitive.content)
            response(id, """{"content":"Latency is exactly 42 ms.","links":["https://example.org/details","https://other.example/outside","https://example.org/third"]}""")
        }
        val result = LocalResearchWorkflow(config, listOf(search, reader), { prompt, _ -> worker(prompt) }).run("Research local model latency", "turn")
        assertEquals(listOf("search", "https://example.org/start", "https://example.org/details"), calls)
        assertEquals(2, result.pagesRead)
        assertEquals(1, result.searches)
        assertTrue(result.handoff.contains("42 ms"))
        assertFalse(result.handoff.contains("S999"))
        assertFalse(result.handoff.contains("other.example"))
        assertTrue(result.handoff.toByteArray().size <= config.handoffTokens * 3)
    }

    @Test fun `disabled search and invalid plans never send guessed task text to an engine`() = runTest {
        var calls = 0
        val search = tool("web_search") { _, _ ->
            calls++
            error("Must not run")
        }
        val result = LocalResearchWorkflow(config, listOf(search), { _, _ -> "not JSON" }).run("Private task content", "bad", automatic = true)
        assertEquals(0, calls)
        assertTrue(result.handoff.contains("no guessed query"))
        val denied = LocalResearchWorkflow(config, emptyList(), { prompt, _ -> worker(prompt) }).run("Research latency", "disabled")
        assertTrue(denied.handoff.contains("not enabled"))
    }

    @Test fun `shared tool allowance prevents page fetching and parent cancellation propagates`() = runTest {
        var pageCalls = 0
        val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 1))
        val search = tool("web_search") { id, _ -> response(id, """{"results":[{"title":"One","url":"https://example.org/one","snippet":"Snippet"}]}""") }
        val boundedSearch = search.copy(tool = budget.bind(search.tool))
        val reader = tool("read_url") { id, _ ->
            pageCalls++
            response(id, "{}")
        }
        val result = LocalResearchWorkflow(config, listOf(boundedSearch, reader), { prompt, _ -> worker(prompt) }).run("Research latency", "budget")
        assertEquals(0, pageCalls)
        assertTrue(result.handoff.contains("shared tool-call limit"))
        assertTrue(result.handoff.contains("1/1 executable calls used"))
        val cancelled = runCatching { LocalResearchWorkflow(config, emptyList(), { _, _ -> throw CancellationException("stop") }).run("test", "cancel") }.exceptionOrNull()
        assertTrue(cancelled is CancellationException)
    }

    @Test fun `timeout retains fetched sources and reports incomplete research`() = runTest {
        val search = tool("web_search") { id, _ -> response(id, """{"results":[{"title":"One","url":"https://example.org/one","snippet":"A verified search snippet"}]}""") }
        val result = LocalResearchWorkflow(config.copy(timeoutSeconds = 5, preparationTimeoutSeconds = 30, maxLocalModelCalls = 1, maxPages = 0), listOf(search), { prompt, _ ->
            if (prompt.startsWith("Plan")) {
                worker(prompt)
            } else {
                // Exceed the whole preparation deadline after fetching usable evidence.
                delay(36_000)
                "late"
            }
        }).run("Research latency", "timeout")
        assertTrue(result.handoff.contains("timed out"))
        assertEquals(LocalResearchOutcome.PARTIAL_USEFUL, result.outcome)
        assertTrue(result.handoff.contains("https://example.org/one"))
        assertEquals(0, result.pagesRead)
    }

    @Test fun `legacy research limits are clamped to the search tool contract`() = runTest {
        var requestedLimit = 0
        val search = tool("web_search") { id, args ->
            requestedLimit = args.getValue("maxResults").jsonPrimitive.content.toInt()
            response(id, """{"results":[{"title":"One","url":"https://example.org/one","snippet":"Verified snippet"}]}""")
        }
        val result = LocalResearchWorkflow(config.copy(searchResultsPerEngine = 28, maxPages = 0), listOf(search), { prompt, _ -> worker(prompt) }).run("Research latency", "legacy")
        assertEquals(10, requestedLimit)
        assertEquals(LocalResearchOutcome.SUCCESS, result.outcome)
    }

    @Test fun `planned searches are not skipped merely because early search results cross the old URL threshold`() = runTest {
        var searches = 0
        val search = tool("web_search") { id, _ ->
            searches++
            response(
                id,
                """{"results":[{"title":"A","url":"https://example.org/$searches-a","snippet":"A"},{"title":"B","url":"https://example.org/$searches-b","snippet":"B"},{"title":"C","url":"https://example.org/$searches-c","snippet":"C"}]}"""
            )
        }
        val result = LocalResearchWorkflow(
            config.copy(maxSearchQueries = 3, maxPages = 0),
            listOf(search),
            { prompt, _ ->
                if (prompt.startsWith("Plan")) """{"queries":["one","two","three"],"urls":[]}""" else "Evidence [S1]."
            }
        ).run("Research all three query angles", "threshold")

        assertEquals(3, searches)
        assertEquals(3, result.searches)
        assertFalse(result.handoff.contains("remaining searches were skipped"))
    }

    @Test fun `unreadable first source falls through to another candidate without consuming verified page target`() = runTest {
        val reads = mutableListOf<String>()
        val search = tool("web_search") { id, _ ->
            response(
                id,
                """{"results":[{"title":"Blocked","url":"https://example.org/blocked","snippet":"blocked snippet"},{"title":"Readable","url":"https://example.org/readable","snippet":"readable snippet"}]}"""
            )
        }
        val reader = tool("read_url") { id, args ->
            val url = args.getValue("url").jsonPrimitive.content
            reads += url
            if (url.endsWith("/blocked")) {
                AgentToolResult(id, ToolResultContent.Text("Read URL failed: consent wall."), true)
            } else {
                response(id, """{"content":"Verified article says latency is 42 ms.","links":[]}""")
            }
        }
        val result = LocalResearchWorkflow(
            config.copy(maxPages = 1, crawlDepth = 0),
            listOf(search, reader),
            { prompt, _ ->
                when {
                    prompt.startsWith("Plan") -> """{"queries":["latency"],"urls":[]}"""
                    prompt.startsWith("Choose up to") -> """{"ids":["S1"]}"""
                    else -> "Latency is 42 ms [S2]."
                }
            }
        ).run("Research latency", "fallback-source")

        assertEquals(listOf("https://example.org/blocked", "https://example.org/readable"), reads)
        assertEquals(1, result.pagesRead)
        assertTrue(result.handoff.contains("42 ms"))
    }

    @Test fun `research authorized at start is not aborted when live settings change mid run`() = runTest {
        var enabledChecks = 0
        var searches = 0
        val search = tool("web_search") { id, _ ->
            searches++
            response(id, """{"results":[{"title":"One","url":"https://example.org/one","snippet":"Verified snippet"}]}""")
        }
        val result = LocalResearchWorkflow(
            config.copy(maxPages = 0),
            listOf(search),
            { prompt, _ -> if (prompt.startsWith("Plan")) """{"queries":["one"],"urls":[]}""" else "Verified [S1]." },
            stillEnabled = {
                enabledChecks++
                enabledChecks == 1
            }
        ).run("Research one", "settings-race")

        assertEquals(1, searches)
        assertEquals(LocalResearchOutcome.SUCCESS, result.outcome)
        assertFalse(result.handoff.contains("disabled before research completed"))
    }

    @Test fun `consent shell page is rejected and another source is verified`() = runTest {
        val reads = mutableListOf<String>()
        val search = tool("web_search") { id, _ ->
            response(
                id,
                """{"results":[{"title":"Consent","url":"https://example.org/consent","snippet":"snippet"},{"title":"Article","url":"https://example.org/article","snippet":"snippet"}]}"""
            )
        }
        val reader = tool("read_url") { id, args ->
            val url = args.getValue("url").jsonPrimitive.content
            reads += url
            if (url.endsWith("/consent")) {
                response(id, """{"content":"Cookie preferences. Manage preferences. Accept all cookies. Privacy choices.","links":[]}""")
            } else {
                response(id, """{"content":"The verified article says the latency is 42 ms.","links":[]}""")
            }
        }
        val result = LocalResearchWorkflow(
            config.copy(maxPages = 1, crawlDepth = 0),
            listOf(search, reader),
            { prompt, _ ->
                when {
                    prompt.startsWith("Plan") -> """{"queries":["latency"],"urls":[]}"""
                    prompt.startsWith("Choose up to") -> """{"ids":["S1"]}"""
                    else -> "Latency is 42 ms [S2]."
                }
            }
        ).run("Research latency", "consent-shell")

        assertEquals(listOf("https://example.org/consent", "https://example.org/article"), reads)
        assertEquals(1, result.pagesRead)
        assertTrue(result.handoff.contains("42 ms"))
    }

    @Test fun `unusable search providers attempt every planned query without claiming successful research`() = runTest {
        for (isError in listOf(true, false)) {
            var searches = 0
            val search = tool("web_search") { id, _ ->
                searches++
                AgentToolResult(id, ToolResultContent.Text("No usable results"), isError)
            }
            val result = LocalResearchWorkflow(config.copy(maxSearchQueries = 12), listOf(search), { _, _ ->
                """{"queries":["one","two","three","four"],"urls":[]}"""
            }).run("Research latency", "unavailable")
            assertEquals(4, searches)
            assertEquals(LocalResearchOutcome.NO_USEFUL_OUTPUT, result.outcome)
            assertTrue(result.handoff.contains("remaining planned queries were still attempted"))
        }
    }

    @Test fun `failed search provider falls through to another enabled provider without forcing partial evidence`() = runTest {
        val calls = mutableListOf<String>()
        val first = tool("web_search") { id, _ ->
            calls += "first"
            AgentToolResult(id, ToolResultContent.Text("provider unavailable"), true)
        }
        val second = tool("web_search") { id, _ ->
            calls += "second"
            response(id, """{"results":[{"title":"Working source","url":"https://example.org/working","snippet":"Latency is 42 ms."}]}""")
        }
        val result = LocalResearchWorkflow(
            config.copy(maxPages = 0),
            listOf(first, second),
            { prompt, _ ->
                if (prompt.startsWith("Plan")) {
                    """{"queries":["latency"],"urls":[]}"""
                } else {
                    "Latency is 42 ms [S1]."
                }
            }
        ).run("Research latency", "search-provider-fallback")

        assertEquals(listOf("first", "second"), calls)
        assertEquals(1, result.searches)
        assertEquals(LocalResearchOutcome.SUCCESS, result.outcome)
        val payload = Json.parseToJsonElement(result.handoff).jsonObject
        assertEquals("false", payload.getValue("partial").jsonPrimitive.content)
        assertTrue(payload.getValue("warnings").toString().contains("another enabled search provider was attempted"))
    }

    @Test fun `pages supplied by aggregate search count as read evidence`() = runTest {
        val search = tool("web_search") { id, _ ->
            response(id, """{"results":[{"title":"Benchmark","url":"https://example.org/start","snippet":"Snippet"}],"pages":{"results":[{"url":"https://example.org/start","status":"completed","content":"Verified latency is 42 ms.","truncated":false}]}}""")
        }
        val result = LocalResearchWorkflow(config, listOf(search), { prompt, _ -> worker(prompt) }).run("Research latency", "aggregate")
        assertEquals(1, result.pagesRead)
        assertEquals(1, result.pagesAttempted)
        assertEquals(1, result.pagesRetrieved)
        assertTrue(result.handoff.contains("page read"))
    }

    @Test fun `failed aggregate page retrieval is never counted as read evidence`() = runTest {
        val search = tool("web_search") { id, _ ->
            response(id, """{"results":[{"title":"Benchmark","url":"https://example.org/start","snippet":"Snippet"}],"pages":{"results":[{"url":"https://example.org/start","status":"failed","content":"HTTP 403"}]}}""")
        }
        val result = LocalResearchWorkflow(config, listOf(search), { prompt, _ -> worker(prompt) }).run("Research latency", "failed-page")
        assertEquals(0, result.pagesRead)
        assertEquals(1, result.pagesAttempted)
        assertEquals(0, result.pagesRetrieved)
        assertTrue(result.handoff.contains("search snippet"))
        assertEquals(LocalResearchOutcome.PARTIAL_USEFUL, result.outcome)
    }

    @Test fun refusedAndMetadataPagesDoNotDisplaceEligibleEvidence() = runTest {
        for (body in listOf(
            """{"status":"blocked","content":"No article was returned"}""",
            """{"status":"completed","content":"This is a preview of subscription content."}""",
            """{"evidenceKind":"SEARCH_SNIPPET","content":"Only an engine result."}""",
            """{"title":"Metadata","url":"https://example.org/one"}""",
            """{"content":"404 Not Found"}"""
        )) {
            val search = tool("web_search") { id, _ ->
                response(id, """{"results":[{"url":"https://example.org/one","snippet":"Lead A"},{"url":"https://another.org/two","snippet":"Lead B"}]}""")
            }
            val visited = mutableListOf<String>()
            val reader = tool("read_url") { id, args ->
                val url = args.getValue("url").jsonPrimitive.content
                visited += url
                if (url.endsWith("/one")) response(id, body) else response(id, """{"content":"Verified latency of 42 ms."}""")
            }
            val result = LocalResearchWorkflow(config.copy(maxPages = 1, crawlDepth = 0), listOf(search, reader), { prompt, _ -> worker(prompt) }).run("Research latency", "access")
            assertEquals(body, listOf("https://example.org/one", "https://another.org/two"), visited)
            assertEquals(body, 1, result.pagesRead)
        }
    }

    @Test fun nativePaymentFailureRotatesToAnEligibleSourceWithoutAProviderSwitch() = runTest {
        val search = tool("web_search") { id, _ ->
            response(id, """{"results":[{"url":"https://example.org/paid","snippet":"Lead A"},{"url":"https://example.org/free","snippet":"Lead B"}]}""")
        }
        val native = tool("read_url") { id, args ->
            if (args.getValue("url").jsonPrimitive.content.endsWith("/paid")) {
                AgentToolResult(id, ToolResultContent.Text("Payment required."), true, errorCode = "SOURCE_PAYMENT_REQUIRED")
            } else {
                response(id, """{"content":"Verified latency of 42 ms."}""")
            }
        }
        var fallbackCalls = 0
        val fallback = tool("read_url") { id, _ ->
            fallbackCalls++
            response(id, "{}")
        }.copy(modelToolName = "reader_2")
        val result = LocalResearchWorkflow(config.copy(maxPages = 1), listOf(search, native, fallback), { prompt, _ -> worker(prompt) }).run("Research latency", "payment")
        assertEquals(0, fallbackCalls)
        assertEquals(1, result.pagesRead)
        assertEquals(2, result.pagesAttempted)
    }

    @Test fun aRetainedCaptureSuppliesEvidenceWithoutReadingAgainOrRefreshingItsAge() = runTest {
        var reads = 0
        var saved: dev.chungjungsoo.gptmobile.data.research.ResearchSnapshot? = null
        val journal = object : dev.chungjungsoo.gptmobile.data.research.ResearchJournal {
            override suspend fun load() = saved
            override suspend fun save(snapshot: dev.chungjungsoo.gptmobile.data.research.ResearchSnapshot) {
                saved = snapshot
            }
            override fun stopRequested() = false
        }
        val observed = System.currentTimeMillis() - 1000
        val search = tool("web_search") { id, _ ->
            val full = response(id, """{"results":[{"url":"https://example.org/start","snippet":"Lead"}],"pages":{"results":[{"url":"https://example.org/start","status":"completed","content":"Latency 42 ms","reusedResult":true,"retrievedAt":$observed}]}}""")
            response(id, """{"results":[{"url":"https://example.org/start","snippet":"Lead"}]}""").copy(retainedContent = full.content)
        }
        val reader = tool("read_url") { id, _ ->
            reads++
            response(id, "{}")
        }
        val result = LocalResearchWorkflow(config.copy(maxPages = 1), listOf(search, reader), { prompt, _ -> worker(prompt) }, journal = journal).run("Research latency", "retained")
        assertEquals(1, result.pagesRead)
        assertEquals(0, reads)
        assertEquals(observed, saved?.sources?.single()?.retrievedAt)
        assertTrue(result.rawBytes > 150)
    }

    @Test fun staleOrUndatedReusedCapturesAreRefreshedBeforeCountingAsEvidence() = runTest {
        for (age in listOf("", ""","retrievedAt":1""")) {
            var reads = 0
            val search = tool("web_search") { id, _ ->
                response(id, """{"results":[{"url":"https://example.org/start","snippet":"Lead"}],"pages":{"results":[{"url":"https://example.org/start","status":"completed","content":"Old measurement","reusedResult":true$age}]}}""")
            }
            val reader = tool("read_url") { id, _ ->
                reads++
                response(id, """{"content":"Verified latency of 42 ms."}""")
            }
            val result = LocalResearchWorkflow(config.copy(maxPages = 1), listOf(search, reader), { prompt, _ -> worker(prompt) }).run("Research latest latency", "expired")
            assertEquals(1, result.pagesRead)
            assertEquals(1, reads)
        }
    }

    @Test fun unresolvedSearchCannotTriggerAnotherProviderOrAnotherQuery() = runTest {
        var calls = 0
        val search = tool("web_search") { id, _ ->
            calls++
            response(id, """{"results":[]}""").copy(executionReceipt = Json.parseToJsonElement("""{"requires_reconciliation":true}""").jsonObject)
        }
        val result = LocalResearchWorkflow(config.copy(maxSearchQueries = 2), listOf(search, search.copy(modelToolName = "other")), { prompt, _ ->
            if (prompt.startsWith("Plan")) """{"queries":["first","second"],"urls":[]}""" else worker(prompt)
        }).run("Research latency", "unknown")
        assertEquals(1, calls)
        assertEquals(LocalResearchOutcome.NO_USEFUL_OUTPUT, result.outcome)
    }

    @Test fun emptyResultRotatesProvidersOnlyBeforeCollectionDeadline() = runTest {
        for (delayMs in listOf(0L, 21_000L)) {
            var calls = 0
            val first = tool("web_search") { id, _ ->
                delay(delayMs)
                response(id, """{"results":[]}""")
            }
            val second = tool("web_search") { id, _ ->
                calls++
                response(id, """{"results":[{"url":"https://example.org/one","snippet":"Latency measured at 42 ms."}]}""")
            }
            val result = LocalResearchWorkflow(
                config.copy(maxPages = 0, preparationTimeoutSeconds = 30),
                listOf(first, second),
                { prompt, _ -> worker(prompt) },
                nowMs = { testScheduler.currentTime }
            ).run("Research latency", "empty")
            assertEquals(if (delayMs == 0L) 1 else 0, calls)
            assertEquals(if (delayMs == 0L) LocalResearchOutcome.SUCCESS else LocalResearchOutcome.NO_USEFUL_OUTPUT, result.outcome)
        }
    }

    @Test fun identicalBodiesDoNotCompleteADistinctPageTarget() = runTest {
        val search = tool("web_search") { id, _ ->
            response(id, """{"results":[{"url":"https://example.org/a","snippet":"Lead A"},{"url":"https://example.org/b","snippet":"Lead B"}]}""")
        }
        val reader = tool("read_url") { id, _ -> AgentToolResult(id, ToolResultContent.Text("The lab measured 42 ms on the device. ".repeat(4)), false) }
        val result = LocalResearchWorkflow(config.copy(crawlDepth = 0), listOf(search, reader), { prompt, _ -> worker(prompt) }).run("Research latency", "copies")
        assertEquals(1, result.pagesRead)
        assertEquals(2, result.pagesRetrieved)
        assertEquals(LocalResearchOutcome.PARTIAL_USEFUL, result.outcome)
    }
}
