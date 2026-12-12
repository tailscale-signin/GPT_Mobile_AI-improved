package dev.chungjungsoo.gptmobile.data.context

import dev.chungjungsoo.gptmobile.data.agent.AgentToolCapability
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.GitHubToolContextBudgetException
import dev.chungjungsoo.gptmobile.data.agent.ProgressiveToolCatalog
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalContextPlannerTest {
    @Test fun explicitConversationAnalysisKeepsEverySourceTurnUnderOptionalToolPressure() {
        val history = (1..5).map { turn("Source turn $it " + "evidence ".repeat(80)) }
        val tools = (1..12).map { AgentToolDefinition("tool$it", "Optional capability ".repeat(100), buildJsonObject {}) }
        val plan = LocalContextPlanner.plan(history, "Analyze this conversation and describe available tools", "Instructions", tools, 8192, 1024)
        assertEquals(history, plan.priorTurns)
        assertEquals(0, plan.omittedTurns)
        assertTrue(plan.tools.size < tools.size)
        assertTrue(plan.estimatedPromptTokens + LocalContextPlanner.preflightSafetyReserve(plan.estimatedPromptTokens) + plan.outputReserveTokens + plan.toolResultBytes / 2 < 8192)
    }

    @Test fun oversizedConversationAnalysisRejectsWithoutSubstitutingRecentTurns() {
        val history = listOf(turn("Required older evidence ".repeat(700)), turn("Recent response"))
        val error = assertThrows(IllegalArgumentException::class.java) {
            LocalContextPlanner.plan(history, "Review the entire conversation", "", emptyList(), 1024, 128)
        }
        assertTrue(error.message.orEmpty().contains("LOCAL_CONTEXT_EXHAUSTED"))
        val ordinary = LocalContextPlanner.plan(history, "Write a short greeting", "", emptyList(), 1024, 128)
        assertTrue(ordinary.omittedTurns > 0)
    }

    @Test fun previousResponseAnalysisProtectsOnlyTheNamedTurn() {
        val recent = turn("Relevant previous reply " + "source ".repeat(30))
        val history = listOf(turn("Unrelated older material ".repeat(1000)), recent)
        val plan = LocalContextPlanner.plan(history, "Summarize the previous response", "", emptyList(), 1024, 128)
        assertEquals(listOf(recent), plan.priorTurns)
        assertEquals(1, plan.omittedTurns)
    }

    @Test fun requiredGithubSchemaDocumentationCanYieldToAUsefulReplyWithoutDroppingItsContract() {
        val tool = AgentToolDefinition(
            "github_context",
            "Read the authorized repository; no mutation permission is implied.",
            buildJsonObject {
                put("type", "object")
                put("description", "Optional documentation ".repeat(500))
                put("properties", buildJsonObject { put("description", buildJsonObject { put("type", "string") }) })
                put("additionalProperties", false)
            }
        )
        val plan = LocalContextPlanner.plan(
            emptyList(),
            "Inspect issue 2836 on owner/repo at sha:abc. Keep receipt-1 as evidence.",
            "Respect accepted read-only authority.",
            listOf(tool),
            5632,
            1310,
            githubMode = true
        )
        assertEquals(listOf(tool.name), plan.tools.map { it.name })
        assertEquals(tool.description, plan.tools.single().description)
        assertEquals(ToolSchemaDocumentation.compact(tool.inputSchema), plan.tools.single().inputSchema)
        assertTrue(plan.outputReserveTokens >= 512)
        assertTrue(plan.toolResultBytes >= 512)
        assertTrue(plan.estimatedPromptTokens + RequestAdmission.estimateSafety(plan.estimatedPromptTokens) + plan.outputReserveTokens + plan.toolResultBytes / 2 < 5632)
    }

    @Test fun localContextPlanningReservesPhysicalAdmissionUncertaintyBeforeHistory() {
        assertEquals(256, LocalContextPlanner.preflightSafetyReserve(1024))
        assertEquals(1024, LocalContextPlanner.preflightSafetyReserve(4096))
        assertEquals(2048, LocalContextPlanner.preflightSafetyReserve(8192))

        val longHistory = List(16) { turn("Earlier context details ".repeat(40)) }
        val plan = LocalContextPlanner.plan(
            longHistory,
            "Inspect the current task and preserve the answer.",
            "Reply using the authorized tools when required.",
            emptyList(),
            4096,
            512
        )
        assertTrue(plan.omittedTurns > 0)
        // This is still an estimate, not a verified tokenizer result. It must
        // reserve the exact admission estimator's proportional headroom.
        val estimatedPhysicalInput = plan.estimatedPromptTokens +
            RequestAdmission.estimateSafety(plan.estimatedPromptTokens) +
            plan.toolResultBytes / 2 +
            plan.outputReserveTokens
        assertTrue("Estimated final admission needs room for output", estimatedPhysicalInput < 4096)
    }

    @Test fun githubModeHonorsUpstreamSubsetRatherThanRestoringEveryTool() {
        val github = (1..10).map { AgentToolDefinition("opaque_alias_$it", "Repository action", buildJsonObject {}, capabilities = setOf(AgentToolCapability.GITHUB)) } +
            AgentToolDefinition("github_read", "Native read", buildJsonObject {}) +
            AgentToolDefinition("repository_graph__local", "Graph", buildJsonObject {})
        val hidden = github.first().copy(name = "hidden_legacy", modelVisible = false)
        val other = AgentToolDefinition("unrelated_calendar", "Calendar", buildJsonObject {})
        val discovery = AgentToolDefinition("discover_available_tools", "Discover authorized capabilities", buildJsonObject {})
        val definitions = github + hidden + other + discovery
        val selected = LocalContextPlanner.advertisedToolNames(definitions, listOf(github.first(), discovery), githubMode = true)
        assertEquals(setOf(github.first().name, discovery.name), selected)
        assertTrue(LocalContextPlanner.advertisedToolNames(definitions, emptyList()).isEmpty())
        assertThrows(IllegalArgumentException::class.java) {
            LocalContextPlanner.advertisedToolNames(definitions, listOf(other.copy(name = "unauthorized")), githubMode = true)
        }
        val admitted = definitions.filter { it.name in selected }
        assertEquals(setOf(github.first().name, discovery.name), LocalContextPlanner.requiredToolNames("Hi", admitted, githubMode = true))
        val plan = LocalContextPlanner.plan(emptyList(), "Inspect GitHub tools", "", definitions.filter { it.name in selected }, 8192, 1024, githubMode = true)
        assertTrue(plan.tools.any { it.name == discovery.name })
        assertFalse(plan.tools.any { it.name == "github_read" })
    }

    @Test fun smallerPhysicalContextCannotDropTheSuppliedGithubDiscoveryPath() {
        val context = AgentToolDefinition("github_context", "Inspect the repository", buildJsonObject {})
        val deferred = AgentToolDefinition("github_write", "Stage an authorized change", buildJsonObject {})
        val discovery = ProgressiveToolCatalog(listOf(context, deferred), "Repair repository issues", githubMode = true).definition
        val authorized = listOf(context, deferred, discovery)
        val names = LocalContextPlanner.advertisedToolNames(authorized, listOf(context, discovery), githubMode = true)
        val supplied = authorized.filter { it.name in names }
        val fitting = LocalContextPlanner.plan(emptyList(), "Repair repository issues", "", supplied, 4096, 512, githubMode = true)
        assertEquals(setOf(context.name, discovery.name), fitting.tools.map { it.name }.toSet())
        assertFalse(fitting.tools.contains(deferred))
        val blocked = assertThrows(GitHubToolContextBudgetException::class.java) {
            LocalContextPlanner.plan(emptyList(), "Repair repository issues", "", supplied, 1024, 128, githubMode = true)
        }
        assertTrue(blocked.requiredSchemaTokens > blocked.availableSchemaTokens)
        val disabledNames = LocalContextPlanner.advertisedToolNames(authorized, emptyList(), githubMode = true)
        assertTrue(LocalContextPlanner.plan(emptyList(), "Repair repository issues", "", authorized.filter { it.name in disabledNames }, 1024, 128, githubMode = true).tools.isEmpty())
    }

    @Test fun optionalGithubSchemasAreDeferredWhileOversizedRequiredContextFails() {
        val tools = (1..12).map { AgentToolDefinition("opaque_$it", "Action", buildJsonObject {}, capabilities = setOf(AgentToolCapability.GITHUB)) }
        for (renderer in listOf<((List<AgentToolDefinition>) -> String)?>(null, { selected -> "complete schema ".repeat(selected.size * 150) })) {
            val oversized = if (renderer == null) tools.map { it.copy(description = "Complete schema ".repeat(150)) } else tools
            val selected = LocalContextPlanner.advertisedToolNames(oversized, emptyList(), githubMode = true)
            val plan = LocalContextPlanner.plan(emptyList(), "Hi", "", oversized.filter { it.name in selected }, 4096, 1024, renderToolPrompt = renderer, githubMode = true)
            assertTrue("Optional GitHub schemas were forced into a greeting", plan.tools.isEmpty())
        }
        val required = AgentToolDefinition("github_context", "Complete schema ".repeat(500), buildJsonObject {})
        val error = assertThrows(GitHubToolContextBudgetException::class.java) {
            LocalContextPlanner.plan(emptyList(), "Inspect GitHub context", "", listOf(required), 4096, 1024, githubMode = true)
        }
        assertTrue(error.requiredSchemaTokens > error.availableSchemaTokens)
        assertTrue(error.availableSchemaTokens >= 0)
        val ordinary = LocalContextPlanner.plan(emptyList(), "Hi", "", tools, 4096, 1024)
        assertTrue(ordinary.tools.isEmpty())
    }

    @Test fun mandatoryGithubSchemasDoNotHideTheTaskNeededForAContinuation() {
        val tool = AgentToolDefinition("github_context", "Action", buildJsonObject {}, capabilities = setOf(AgentToolCapability.GITHUB))
        val unrelated = turn("irrelevant ".repeat(32))
        val goal = turn("Review deployment ".repeat(12))
        val plan = LocalContextPlanner.plan(
            listOf(unrelated, goal, turn("continue")),
            "continue",
            "",
            listOf(tool),
            1024,
            128,
            githubMode = true
        )
        assertEquals(listOf(tool), plan.tools)
        assertTrue(goal in plan.priorTurns)
        assertFalse(unrelated in plan.priorTurns)
    }

    @Test fun absentUpstreamInventoryPreservesToolsForContextPlanning() {
        val tool = AgentToolDefinition("lookup", "Look things up", buildJsonObject {})
        val candidates = listOf(tool)
        val names = LocalContextPlanner.advertisedToolNames(candidates, null)
        val plan = LocalContextPlanner.plan(emptyList(), "What can you do?", null, candidates.filter { it.name in names }, 8192, 8192)
        assertEquals(listOf(tool), plan.tools)
        assertTrue(LocalContextPlanner.advertisedToolNames(candidates, emptyList()).isEmpty())
    }

    @Test fun upstreamDiscoveryDoesNotExpandToEveryAuthorizedSchema() {
        val catalog = (1..14).map { AgentToolDefinition("github_tool$it", "Authorized", buildJsonObject {}) }
        val discovery = AgentToolDefinition("discover_available_tools", "Discover", buildJsonObject {})
        val names = LocalContextPlanner.advertisedToolNames(catalog + discovery, listOf(discovery), catalog)
        assertEquals(setOf(discovery.name), names)
        assertThrows(IllegalArgumentException::class.java) {
            LocalContextPlanner.advertisedToolNames(catalog, listOf(discovery))
        }
    }

    @Test fun renderedToolSchemasCannotReduceEngineeringReplyTo128Tokens() {
        val definitions = (1..14).map { AgentToolDefinition("optional$it", "Capability", buildJsonObject {}) }
        val plan = LocalContextPlanner.plan(
            emptyList(),
            "Use available tools to inspect this task",
            "Generic instructions",
            definitions,
            8192,
            4096,
            renderToolPrompt = { tools -> "Schema and template ".repeat(tools.size * 100) }
        )
        assertTrue(plan.outputReserveTokens >= 512)
        assertTrue(plan.tools.size < definitions.size)
        assertThrows(IllegalArgumentException::class.java) {
            LocalOutputAllocation.reserve(8192, 7800, 264, 4096, minimum = 512)
        }
    }

    @Test fun greetingWithRealPromptBridgeFitsSmallContextAndLargeCatalog() {
        val tools = (1..15).map { AgentToolDefinition("tool$it", "Optional capability ".repeat(35), buildJsonObject {}) }
        val system = dev.chungjungsoo.gptmobile.data.agent.liveToolSystemPrompt(null, emptyList(), compact = true, deferCapabilities = true)
        val plan = LocalContextPlanner.plan(
            emptyList(),
            "hi",
            system,
            tools,
            2048,
            4096,
            renderToolPrompt = { dev.chungjungsoo.gptmobile.data.agent.provider.LocalPromptToolBridge.instruction(it) },
            renderCapabilityPrompt = { dev.chungjungsoo.gptmobile.data.agent.localToolCapabilityPrompt(it.map { tool -> tool.name }) }
        )
        assertTrue(plan.outputReserveTokens > 0)
        assertTrue(plan.omittedTools > 0)
        assertTrue(plan.toolSelectionReasons.values.all { it == "not_needed_for_request" })
        assertTrue(plan.estimatedPromptTokens + plan.outputReserveTokens + plan.toolResultBytes / 2 + 256 < 2048)
    }

    @Test fun relatedFollowUpsRetainSearchAndItsTaskUnderContextPressure() {
        val search = AgentToolDefinition("web_search", "Search", buildJsonObject {})
        val others = (1..20).map { AgentToolDefinition("a$it", "Unrelated ".repeat(80), buildJsonObject {}) }
        val goal = turn("search hulk hogan")
        val history = listOf(goal, turn("check again"))
        listOf("check again", "test toola", "Please try again!", "tell me", "what did you find").forEach { prompt ->
            val plan = LocalContextPlanner.plan(history, prompt, "", others + search, 1024, null)
            assertTrue(search in plan.tools)
            assertTrue(goal in plan.priorTurns)
            assertEquals("required_follow_up", plan.toolSelectionReasons[search.name])
            assertTrue(plan.toolSelectionReasons.values.contains("not_needed_for_request"))
        }
    }

    @Test fun followUpDoesNotResurrectDisabledToolsOrCrossANewTopic() {
        val date = AgentToolDefinition("current_date", "Date", buildJsonObject {})
        val search = AgentToolDefinition("web_search", "Search", buildJsonObject {})
        val history = listOf(turn("search hulk hogan"), turn("Write a poem"))
        val plan = LocalContextPlanner.plan(history, "check again", "", listOf(search, date), 1024, null)
        assertEquals("not_needed_for_request", plan.toolSelectionReasons[search.name])
        val disabled = LocalContextPlanner.plan(listOf(turn("search hulk hogan")), "check again", "", listOf(date), 1024, null)
        assertTrue(disabled.tools.isEmpty())
        assertEquals("required_current_request", LocalContextPlanner.plan(history, "tell me the time", "", listOf(date, search), 1024, null).toolSelectionReasons[date.name])
    }

    @Test fun explicitSearchKeepsItsReaderAvailableForTitleOnlyResults() {
        val search = AgentToolDefinition("web_search", "Search", buildJsonObject {})
        val reader = AgentToolDefinition("read_url", "Read a public page", buildJsonObject {})
        val plan = LocalContextPlanner.plan(emptyList(), "Search the web for launch news", "", listOf(search, reader), 1024, null)
        assertTrue(plan.tools.containsAll(listOf(search, reader)))
        assertEquals("required_current_request", plan.toolSelectionReasons[reader.name])
    }

    @Test fun finalCapabilityInventoryIsChargedEvenWithNoTools() {
        val plan = LocalContextPlanner.plan(emptyList(), "Hi", "", emptyList(), 1024, null, renderCapabilityPrompt = { "none" })
        assertEquals(2L, plan.toolDefinitionTokens)
        assertEquals(3L, plan.estimatedPromptTokens)
    }

    @Test fun optionalSchemaSelectionIsBoundedByRequestRelevance() {
        val tools = (1..30).map { AgentToolDefinition("tool$it", "Short", buildJsonObject {}) }
        val plan = LocalContextPlanner.plan(emptyList(), "Compare the available actions", "", tools, 32_768, 1024)
        assertEquals(3, plan.tools.size)
        assertEquals(27, plan.omittedTools)
    }

    @Test
    fun `large tool catalog fits a 1024 context with response and result headroom`() {
        val tools = (1..40).map { AgentToolDefinition("tool$it", "description ".repeat(20), buildJsonObject {}) }
        val plan = LocalContextPlanner.plan(emptyList(), "Hi", "Be helpful", tools, 1024, null)
        assertTrue(plan.tools.isEmpty())
        assertTrue(plan.omittedTools > 0)
        assertTrue(plan.estimatedPromptTokens < 200)
        assertEquals(0, plan.toolResultBytes)
    }

    @Test
    fun `tool definitions are not double charged against the context budget`() {
        val tools = (1..8).map { AgentToolDefinition("tool$it", "short", buildJsonObject {}) }
        val plan = LocalContextPlanner.plan(emptyList(), "Use a tool", "", tools, 1024, null)
        assertTrue(plan.tools.isNotEmpty())
    }

    @Test
    fun `single oversized anchor is evicted instead of bypassing compaction`() {
        val huge = turn("x".repeat(40000))
        val plan = LocalContextPlanner.plan(listOf(huge), "Current question", "System", emptyList(), 1024, null)
        assertTrue(plan.priorTurns.isEmpty())
        assertEquals(1, plan.omittedTurns)
    }

    @Test
    fun `oversized anchor cannot exclude recent turns that fit`() {
        val recent = turn("Keep this recent question")
        val plan = LocalContextPlanner.plan(listOf(turn("x".repeat(40000)), recent), "Hi", "", emptyList(), 1024, null)
        assertEquals(listOf(recent), plan.priorTurns)
    }

    @Test
    fun `current prompt is rejected intact when fixed input cannot fit`() {
        assertThrows(IllegalArgumentException::class.java) {
            LocalContextPlanner.plan(emptyList(), "x".repeat(40000), "System", emptyList(), 8192, null)
        }
    }

    @Test
    fun `unicode estimates evict history that an English character ratio would retain`() {
        val prior = turn("界".repeat(1000))
        val plan = LocalContextPlanner.plan(listOf(prior), "Hello", "", emptyList(), 1024, null)
        assertTrue(plan.priorTurns.isEmpty())
    }

    @Test
    fun explicitOutputReserveIsNeverSilentlyReducedToAQuarterOfContext() {
        val plan = LocalContextPlanner.plan(emptyList(), "Full task", "", emptyList(), 8192, 4096)
        assertEquals(4096, plan.outputReserveTokens)
        assertEquals(4096, LocalContextPlanner.plan(emptyList(), "Full task", "", emptyList(), 8192, 16384).outputReserveTokens)
    }

    @Test
    fun `output preference never becomes the engine context size`() {
        val plan = LocalContextPlanner.plan(listOf(turn("x".repeat(2000))), "Hi", "", emptyList(), 8192, 100)
        assertFalse(plan.priorTurns.isEmpty())
    }

    @Test
    fun requiredSearchCannotDisappearUnderContextPressure() {
        val required = AgentToolDefinition("web_search", "Search", buildJsonObject {})
        val others = (1..20).map { AgentToolDefinition("a$it", "Unrelated ".repeat(80), buildJsonObject {}) }
        val plan = LocalContextPlanner.plan(emptyList(), "Research the latest weather", "", others + required, 1024, null)
        assertTrue(plan.tools.any { it.name == "web_search" })
    }

    @Test
    fun unrelatedSchemasCannotEvictDocumentHistory() {
        val anchor = turn("Retained document observations " + "important ".repeat(12))
        val tools = (1..30).map { AgentToolDefinition("unrelated$it", "Management ".repeat(20), buildJsonObject {}) }
        val plan = LocalContextPlanner.plan(listOf(anchor), "Summarize the document", "", tools, 1024, null)
        assertEquals(listOf(anchor), plan.priorTurns)
        assertTrue(plan.omittedTools > 0)
    }

    @Test
    fun largerContextAllowsMoreThanTwoKilobytesOfEvidence() {
        val tool = AgentToolDefinition("web_search", "Search", buildJsonObject {})
        assertTrue(LocalContextPlanner.plan(emptyList(), "Search", "", listOf(tool), 8192, null).toolResultBytes > 2048)
    }

    @Test
    fun optionalSchemasCannotStarveDocumentHistory() {
        val anchor = turn("Attachment: first.pdf\nOriginal document")
        val recent = turn("Attachment: recent.pdf\nRecent document")
        val tools = (1..40).map { AgentToolDefinition("tool$it", "Optional description ".repeat(20), buildJsonObject {}) }
        val plan = LocalContextPlanner.plan(listOf(anchor, recent), "Summarize", "", tools, 1024, null)
        assertEquals(listOf(anchor, recent), plan.priorTurns)
        assertTrue(plan.omittedTools > 0)
        assertTrue(plan.estimatedPromptTokens < 384)
    }

    @Test
    fun requiredSchemasTakePrecedenceOverHistory() {
        val search = AgentToolDefinition("web_search", "Search ".repeat(20), buildJsonObject {})
        val plan = LocalContextPlanner.plan(listOf(turn("x".repeat(600))), "Search", "", listOf(search), 1024, null)
        assertEquals(listOf(search), plan.tools)
        assertTrue(plan.priorTurns.isEmpty())
    }

    @Test
    fun excessiveOutputPreferenceCannotRemoveEveryOptionalTool() {
        val tools = (1..9).map { AgentToolDefinition("tool$it", "Description ".repeat(30), buildJsonObject {}) }
        val plan = LocalContextPlanner.plan(emptyList(), "What can you do?", "Instructions ".repeat(270), tools, 8192, 8192)
        assertTrue(plan.tools.isNotEmpty())
        assertTrue(plan.outputReserveTokens > 0)
    }

    @Test
    fun optionalToolReservationBorrowsOutputSpaceWithoutEvictingDocumentHistory() {
        val history = turn("Document contents ".repeat(8))
        val tool = AgentToolDefinition("lookup", "Optional description ".repeat(20), buildJsonObject {})
        val plan = LocalContextPlanner.plan(listOf(history), "Summarize", "Instruction ".repeat(30), listOf(tool), 1024, 256)
        assertEquals(listOf(history), plan.priorTurns)
        assertTrue(plan.tools.isEmpty())
        assertTrue(plan.outputReserveTokens in 1..256)
        assertTrue(plan.estimatedPromptTokens + plan.outputReserveTokens + plan.toolResultBytes / 2 + 128 < 1024)
    }

    @Test
    fun promptToolCatalogIsChargedOnceAndContainsOnlyAdmittedSchemas() {
        val tools = (1..9).map { AgentToolDefinition("tool$it", "Description ".repeat(100), buildJsonObject {}) }
        val render: (List<AgentToolDefinition>) -> String = { selected ->
            selected.joinToString("\n") { it.name + ":" + it.description + it.inputSchema }
        }
        val system = "Instructions ".repeat(270)
        val user = "What can you do?"
        val plan = LocalContextPlanner.plan(emptyList(), user, system, tools, 8192, 8192, renderToolPrompt = render)
        val actualToolTokens = (render(plan.tools).toByteArray().size.toLong() + 1) / 2
        assertTrue(plan.tools.isNotEmpty())
        assertEquals(actualToolTokens, plan.toolDefinitionTokens)
        assertEquals((system.toByteArray().size.toLong() + 1) / 2 + (user.length + 1) / 2 + actualToolTokens, plan.estimatedPromptTokens)
        assertTrue(plan.estimatedPromptTokens + plan.outputReserveTokens + plan.toolResultBytes / 2 + 256 <= 8192)
    }

    @Test
    fun largeOutputPreferencePreservesUsableCatalogInsteadOfOneTool() {
        val tools = (1..9).map { AgentToolDefinition("tool$it", "Description ".repeat(30), buildJsonObject {}) }
        val plan = LocalContextPlanner.plan(emptyList(), "What can you do?", "Instructions ".repeat(270), tools, 8192, 8192)
        assertEquals(3, plan.tools.size)
        assertTrue(plan.outputReserveTokens >= 512)
        assertTrue(plan.estimatedPromptTokens + plan.outputReserveTokens + plan.toolResultBytes / 2 + 256 < 8192)
    }

    @Test
    fun researchPreservesSearchAndReaderUnderCatalogPressure() {
        val search = AgentToolDefinition("web_search", "Search", buildJsonObject {})
        val reader = AgentToolDefinition("read_url", "Read", buildJsonObject {})
        val others = (1..20).map { AgentToolDefinition("tool$it", "Unrelated ".repeat(80), buildJsonObject {}) }
        val plan = LocalContextPlanner.plan(emptyList(), "Research with sources", "", others + search + reader, 1024, null)
        assertTrue(plan.tools.containsAll(listOf(search, reader)))
    }

    @Test
    fun fileReadingRemainsAvailableWithLargeOutputPreference() {
        val reader = AgentToolDefinition("read_file_slice", "Read file", buildJsonObject {})
        assertEquals(setOf(reader.name), LocalContextPlanner.requiredToolNames("Read the file", listOf(reader)))
    }

    @Test
    fun smallContextBorrowsResultAllowanceBeforeRejectingRequiredTools() {
        val search = AgentToolDefinition("web_search", "Search", buildJsonObject {})
        val reader = AgentToolDefinition("read_url", "Read", buildJsonObject {})
        val prompt = "Search with sources " + "x".repeat(4200)
        val system = "s".repeat(1600)
        val plan = LocalContextPlanner.plan(emptyList(), prompt, system, listOf(search, reader), 4224, 4096)
        assertEquals(listOf(search, reader).toSet(), plan.tools.toSet())
        assertTrue(plan.toolResultBytes in 512 until 2112)
        assertTrue(plan.outputReserveTokens >= 128)
        assertTrue(plan.estimatedPromptTokens + plan.outputReserveTokens + plan.toolResultBytes / 2 + 256 < 4224)
        assertEquals(0, plan.omittedTurns)
    }

    @Test
    fun reducedResultAllowanceCannotAdmitInputWithoutMinimumEvidenceSpace() {
        val search = AgentToolDefinition("web_search", "Search", buildJsonObject {})
        assertThrows(IllegalArgumentException::class.java) {
            LocalContextPlanner.plan(emptyList(), "Search " + "x".repeat(7600), "", listOf(search), 4224, 4096)
        }
    }

    private fun turn(text: String) = ConversationTurn(MessageV2(content = text, platformType = null), null, false)
}
