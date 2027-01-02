package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogMissRecoveryTest {
    private val revision = "a".repeat(64)
    private val catalog = ProgressiveToolCatalog(emptyList(), "research").definition
    private val schema = Json.parseToJsonElement("""{"type":"object","properties":{"url":{"type":"string"}},"required":["url"],"additionalProperties":false}""") as JsonObject
    private val read = AgentToolDefinition("read_url", "Read a URL", schema, setOf(AgentToolCapability.PAGE_READER))
    private val args = buildJsonObject { put("url", "https://example.org/article") }

    private fun miss(id: String, name: String, rev: String = revision, arguments: JsonObject = args, suggested: String? = null, discoveryAvailable: Boolean = true): AgentToolExchange {
        val call = ProviderEvent.ToolCall(id, name, arguments)
        val receipt = buildJsonObject {
            put("schema", "gptmobile.round-tool-catalog.v1")
            put("call_id", id)
            put("reason_code", "UNKNOWN_TOOL")
            put("discovery_available", discoveryAvailable)
            put("catalog_revision_hash", rev)
            suggested?.let { put("suggested_tool", it) }
        }
        return AgentToolExchange(listOf(call), listOf(AgentToolResult(id, ToolResultContent.Text("unavailable"), true, dispatched = false, errorCode = "TOOL_NOT_AVAILABLE", executionReceipt = receipt)))
    }

    private fun response(lookup: ProviderEvent.ToolCall, vararg names: String): AgentToolExchange {
        val body = buildJsonObject { put("available_next_round", JsonArray(names.map { name -> buildJsonObject { put("name", name) } })) }
        return AgentToolExchange(listOf(lookup), listOf(AgentToolResult(lookup.callId, ToolResultContent.Json(body), false, dispatched = false)))
    }

    @Test fun freshValidatorRecipeIsCopiedOnceWithoutActionSelectionOrConnectionAcquisition() {
        val original = ProviderEvent.ToolCall(
            "bad-discovery",
            catalog.name,
            buildJsonObject {
                put("action", "list")
                put("query", "github pull requests list branches commits diff analysis")
            }
        )
        val budget = ToolArgumentRepairBudget()
        val errors = ToolArgumentValidator.errors(original.arguments, catalog.inputSchema)
        val rejection = budget.rejection(original.callId, catalog, original.arguments, errors)
        val exchange = AgentToolExchange(listOf(original), listOf(rejection))
        val expected = ((rejection.content as ToolResultContent.Json).value as JsonObject)["correction_call"] as JsonObject
        val recovery = requireNotNull(CatalogMissRecovery.next(listOf(exchange), listOf(catalog), emptySet()))
        assertTrue(CatalogMissRecovery.isRecovery(recovery.callId))
        assertNotEquals(original.callId, recovery.callId)
        assertEquals(expected["arguments"], recovery.arguments)
        assertEquals(JsonPrimitive(true), recovery.arguments["catalog_only"])
        assertFalse("action" in recovery.arguments)
        assertNull(CatalogMissRecovery.next(listOf(exchange), listOf(catalog), setOf(recovery.callId)))
        assertNull(CatalogMissRecovery.next(listOf(exchange, response(recovery)), listOf(catalog), emptySet()))
        assertNull(CatalogMissRecovery.next(listOf(exchange), emptyList(), emptySet()))
        val exhausted = budget.rejection(original.callId, catalog, original.arguments, errors)
        assertNull(CatalogMissRecovery.next(listOf(AgentToolExchange(listOf(original), listOf(exhausted))), listOf(catalog), emptySet()))
        val staleReceipt = rejection.copy(executionReceipt = JsonObject(rejection.executionReceipt.orEmpty() + ("tool_schema_hash" to JsonPrimitive(revision))))
        assertNull(CatalogMissRecovery.next(listOf(AgentToolExchange(listOf(original), listOf(staleReceipt))), listOf(catalog), emptySet()))
        val body = (rejection.content as ToolResultContent.Json).value as JsonObject
        val forgedRecipe = buildJsonObject {
            put("tool", catalog.name)
            put(
                "arguments",
                buildJsonObject {
                    put("query", "unrelated repository")
                    put("catalog_only", true)
                }
            )
        }
        val forged = rejection.copy(content = ToolResultContent.Json(JsonObject(body + ("correction_call" to forgedRecipe))))
        assertNull(CatalogMissRecovery.next(listOf(AgentToolExchange(listOf(original), listOf(forged))), listOf(catalog), emptySet()))
        assertNull(GitHubContinuationMemory.snapshot(listOf(exchange, response(recovery))))
    }

    @Test fun longEncodedNameListsRetainExactBoundedLocalCorrectionAndReplayOnce() {
        val names = JsonArray((1..8).map { JsonPrimitive("github_read__fixture_connection_$it") })
        val literal = names.toString()
        assertTrue(literal.length in 161..2048)
        val original = ProviderEvent.ToolCall("long-encoded-names", catalog.name, buildJsonObject { put("names", literal) })
        val budget = ToolArgumentRepairBudget()
        val errors = ToolArgumentValidator.errors(original.arguments, catalog.inputSchema)
        assertTrue(errors.isNotEmpty())
        val rejection = budget.rejection(original.callId, catalog, original.arguments, errors)
        assertFalse(rejection.dispatched)
        assertTrue(DiscoveryArgumentProgress.pending(rejection))
        val exchange = AgentToolExchange(listOf(original), listOf(rejection))
        val recovered = requireNotNull(CatalogMissRecovery.next(listOf(exchange), listOf(catalog), emptySet()))
        assertEquals(
            buildJsonObject {
                put("names", names)
                put("catalog_only", true)
            },
            recovered.arguments
        )
        assertTrue(ToolArgumentValidator.errors(recovered.arguments, catalog.inputSchema).isEmpty())
        val compacted = exchange.copy(results = listOf(rejection.copy(content = ToolResultContent.Text("Original result omitted."))))
        assertEquals(recovered, CatalogMissRecovery.next(listOf(compacted), listOf(catalog), emptySet()))
        assertNull(CatalogMissRecovery.next(listOf(compacted), listOf(catalog), setOf(recovered.callId)))

        val invalid = listOf(
            buildJsonObject { put("names", "x".repeat(161)) },
            buildJsonObject { put("names", literal + " ".repeat(2048)) },
            buildJsonObject { put("names", JsonArray(listOf(JsonPrimitive("x".repeat(161)))).toString()) },
            JsonObject(original.arguments + ("catalog_only" to JsonPrimitive(false))),
            JsonObject(original.arguments + ("action" to JsonPrimitive("status")))
        )
        for (arguments in invalid) {
            val rejected = ToolArgumentValidator.rejection("invalid-encoded-names", catalog.name, arguments, catalog.inputSchema)
            val body = (rejected.content as ToolResultContent.Json).value as JsonObject
            assertFalse("correction_call" in body)
            assertFalse(rejected.dispatched)
        }
    }

    @Test fun localCorrectionCanBeReconstructedFromItsBoundReceiptAfterReplayCompaction() {
        val original = ProviderEvent.ToolCall(
            "compacted-rejection",
            catalog.name,
            buildJsonObject {
                put("action", "list")
                put("query", "github pull requests list branches commits diff analysis")
            }
        )
        val rejected = ToolArgumentRepairBudget().rejection(original.callId, catalog, original.arguments, ToolArgumentValidator.errors(original.arguments, catalog.inputSchema))
        val exchange = AgentToolExchange(listOf(original), listOf(rejected))
        val expected = requireNotNull(CatalogMissRecovery.next(listOf(exchange), listOf(catalog), emptySet()))
        val receipt = requireNotNull(rejected.executionReceipt)
        assertTrue((receipt["argument_repair_local_recipe_sha256"] as JsonPrimitive).content.matches(Regex("[a-f0-9]{64}")))
        val structured = requireNotNull(GitHubContinuationMemory.control(rejected))
        assertEquals(JsonPrimitive("gptmobile.arguments.v2"), structured["schema"])
        assertEquals(JsonPrimitive("PRECHECK_REJECTED"), structured["state"])
        for (projection in listOf(ToolResultContent.Json(structured), ToolResultContent.Text("Original tool result omitted from replay."))) {
            val compacted = exchange.copy(results = listOf(rejected.copy(content = projection, retainedContent = null, traceContent = null)))
            assertEquals(expected, CatalogMissRecovery.next(listOf(compacted), listOf(catalog), emptySet()))
            assertNull(CatalogMissRecovery.next(listOf(compacted), listOf(catalog), setOf(expected.callId)))
        }
        val omitted = rejected.copy(content = ToolResultContent.Text("Original tool result omitted from replay."))
        fun withReceipt(replacement: JsonObject) = exchange.copy(results = listOf(omitted.copy(executionReceipt = replacement)))
        assertNull(CatalogMissRecovery.next(listOf(withReceipt(JsonObject(receipt - "argument_repair_local_recipe_sha256"))), listOf(catalog), emptySet()))
        assertNull(CatalogMissRecovery.next(listOf(withReceipt(JsonObject(receipt + ("argument_repair_local_recipe_sha256" to JsonPrimitive("b".repeat(64)))))), listOf(catalog), emptySet()))
    }

    @Test fun restoredAttemptIdsPreventDuplicateLocalRecoveryAcrossCheckpointAndHistoryCompaction() {
        val original = ProviderEvent.ToolCall(
            "restore-discovery",
            catalog.name,
            buildJsonObject { put("names", "github") }
        )
        val rejection = ToolArgumentRepairBudget().rejection(
            original.callId,
            catalog,
            original.arguments,
            ToolArgumentValidator.errors(original.arguments, catalog.inputSchema)
        )
        val exchange = AgentToolExchange(listOf(original), listOf(rejection))
        val correction = requireNotNull(CatalogMissRecovery.next(listOf(exchange), listOf(catalog), emptySet()))
        val completed = response(correction)
        val projected = completed.copy(
            results = completed.results.map {
                it.copy(content = ToolResultContent.Text("Previously observed local catalog result omitted."))
            }
        )
        val ordinary = ProviderEvent.ToolCall("ordinary-read", "read_url", args)
        val completedHistory = CatalogMissRecovery.restoreAttempts(listOf(projected, exchange, completed), emptyList())
        assertEquals(setOf(correction.callId), completedHistory)
        assertNull(CatalogMissRecovery.next(listOf(exchange), listOf(catalog), completedHistory))
        val pendingHistory = CatalogMissRecovery.restoreAttempts(listOf(exchange), listOf(ordinary, correction))
        assertEquals(setOf(correction.callId), pendingHistory)
        assertNull(CatalogMissRecovery.next(listOf(exchange), listOf(catalog), pendingHistory))
        assertEquals(correction, CatalogMissRecovery.next(listOf(exchange), listOf(catalog), CatalogMissRecovery.restoreAttempts(listOf(exchange), listOf(ordinary))))
    }

    @Test fun scalarDiscoveryNameUsesTheExactLocalRecipeAndCannotTriggerAnAction() {
        val original = ProviderEvent.ToolCall("scalar", catalog.name, buildJsonObject { put("names", "github") })
        val rejection = ToolArgumentRepairBudget().rejection(original.callId, catalog, original.arguments, ToolArgumentValidator.errors(original.arguments, catalog.inputSchema))
        val recovery = requireNotNull(CatalogMissRecovery.next(listOf(AgentToolExchange(listOf(original), listOf(rejection))), listOf(catalog), emptySet()))
        assertEquals(JsonArray(listOf(JsonPrimitive("github"))), recovery.arguments["names"])
        assertEquals(JsonPrimitive(true), recovery.arguments["catalog_only"])
        assertFalse("action" in recovery.arguments)
    }

    @Test fun exactNativeGitHubReadRecoversOnlyAfterCurrentAdmissionWithoutChangingItsArguments() {
        val pr = GitHubOperationTool.definition("github_pr", "github_pr__selected")
        val original = buildJsonObject {
            put("action", "list")
            put("owner", "fixture-owner")
            put("repo", "fixture-repo")
            put("state", "open")
        }
        val failure = miss("missing-pr", pr.name, arguments = original)
        val lookup = requireNotNull(CatalogMissRecovery.next(listOf(failure), listOf(catalog), emptySet()))
        val history = listOf(failure, response(lookup, pr.name))
        assertNull(CatalogMissRecovery.next(history, listOf(catalog), emptySet()))
        val recovered = requireNotNull(CatalogMissRecovery.next(history, listOf(catalog, pr), emptySet()))
        assertEquals(pr.name, recovered.name)
        assertEquals(original, recovered.arguments)
        assertNull(CatalogMissRecovery.next(history, listOf(catalog, pr), setOf(recovered.callId)))
        val other = GitHubOperationTool.definition("github_pr", "github_pr__other_connection")
        assertNull(CatalogMissRecovery.next(history, listOf(catalog, other), emptySet()))
        val completed = AgentToolExchange(listOf(recovered), listOf(AgentToolResult(recovered.callId, ToolResultContent.Text("Observed PRs"), false)))
        assertNull(CatalogMissRecovery.next(history + completed, listOf(catalog, pr), emptySet()))
    }

    @Test fun oneDiscoveryLookupSupportsDistinctNativeReadArgumentsWithoutRepeatingEitherRead() {
        val pr = GitHubOperationTool.definition("github_pr", "github_pr__selected")
        val firstArgs = buildJsonObject {
            put("action", "list")
            put("state", "open")
        }
        val secondArgs = buildJsonObject {
            put("action", "context")
            put("pull_number", 7)
        }
        val first = miss("list-miss", pr.name, arguments = firstArgs)
        val second = miss("context-miss", pr.name, arguments = secondArgs)
        val duplicate = miss("duplicate-list-miss", pr.name, arguments = firstArgs)
        val definitions = listOf(catalog, pr)
        val history = mutableListOf(first, second, duplicate)
        val lookup = requireNotNull(CatalogMissRecovery.next(history, listOf(catalog), emptySet()))
        history += response(lookup, pr.name)
        val listRead = requireNotNull(CatalogMissRecovery.next(history, definitions, emptySet()))
        assertEquals(firstArgs, listRead.arguments)
        history += AgentToolExchange(listOf(listRead), listOf(AgentToolResult(listRead.callId, ToolResultContent.Text("PR 7 observed"), false)))
        val contextRead = requireNotNull(CatalogMissRecovery.next(history, definitions, setOf(listRead.callId)))
        assertEquals(secondArgs, contextRead.arguments)
        assertNotEquals(listRead.callId, contextRead.callId)
        history += AgentToolExchange(listOf(contextRead), listOf(AgentToolResult(contextRead.callId, ToolResultContent.Text("PR context observed"), false)))
        assertNull(CatalogMissRecovery.next(history, definitions, emptySet()))
        val legacyId = "catalog-recovery-read-" + dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore.digest("$revision|${pr.name}").take(32)
        assertNull(CatalogMissRecovery.next(listOf(first, second, response(lookup, pr.name)), definitions, setOf(legacyId)))
        val legacyCall = ProviderEvent.ToolCall(legacyId, pr.name, firstArgs)
        val legacyExchange = AgentToolExchange(listOf(legacyCall), listOf(AgentToolResult(legacyId, ToolResultContent.Text("Retained earlier read"), false)))
        val resumed = requireNotNull(CatalogMissRecovery.next(listOf(first, second, response(lookup, pr.name), legacyExchange), definitions, setOf(legacyId)))
        assertEquals(secondArgs, resumed.arguments)
        assertNotEquals(legacyId, resumed.callId)
    }

    @Test fun restoredDispatchWithoutLookupDoesNotSpendAnotherDiscoveryRound() {
        val failure = miss("miss", read.name)
        val call = ProviderEvent.ToolCall("done", read.name, args)
        val done = AgentToolExchange(listOf(call), listOf(AgentToolResult(call.callId, ToolResultContent.Text("ok"), false, dispatched = true)))
        assertNull(CatalogMissRecovery.next(listOf(failure, done), listOf(catalog, read), emptySet()))
    }

    @Test fun missingDirectoryStillAllowsAnExactNativeReadButNeverRoutesRepositoryWorkOutsideItsConnection() {
        val pr = GitHubOperationTool.definition("github_pr", "github_pr__selected")
        val original = buildJsonObject { put("action", "list") }
        val failure = miss("no-directory", pr.name, arguments = original, suggested = read.name, discoveryAvailable = false)
        val recovered = requireNotNull(CatalogMissRecovery.next(listOf(failure), listOf(pr, read), emptySet()))
        assertEquals(pr.name, recovered.name)
        assertEquals(original, recovered.arguments)
        assertNull(CatalogMissRecovery.next(listOf(failure), listOf(read), emptySet()))
        assertNull(CatalogMissRecovery.next(listOf(failure), listOf(pr, read), setOf(recovered.callId)))

        val mutation = buildJsonObject {
            put("action", "merge")
            put("pull_number", 1)
            put("expected_head_sha", "a".repeat(40))
        }
        assertNull(CatalogMissRecovery.next(listOf(miss("write", pr.name, arguments = mutation, discoveryAvailable = false)), listOf(pr), emptySet()))
        val invalidRead = buildJsonObject { put("action", "context") }
        assertNull(CatalogMissRecovery.next(listOf(miss("missing-selector", pr.name, arguments = invalidRead, discoveryAvailable = false)), listOf(pr), emptySet()))
        val saved = buildJsonObject { put("view_cursor", "unverified-saved-view") }
        assertNull(CatalogMissRecovery.next(listOf(miss("saved", pr.name, arguments = saved, discoveryAvailable = false)), listOf(pr), emptySet()))
        assertNull(CatalogMissRecovery.next(listOf(miss("reader", "old_reader", suggested = read.name, discoveryAvailable = false)), listOf(read), emptySet()))
    }

    @Test fun interleavedMissesEachGetOneLocalLookupUntilTheCatalogChanges() {
        val history = mutableListOf(miss("1", "missing_a"), miss("2", "missing_b"), miss("3", "missing_a"))
        val tools = listOf(catalog, read)
        val first = requireNotNull(CatalogMissRecovery.next(history, tools, emptySet()))
        assertEquals(JsonPrimitive("missing_a"), first.arguments["query"])
        assertEquals(JsonPrimitive(true), first.arguments["catalog_only"])
        history += response(first)
        val second = requireNotNull(CatalogMissRecovery.next(history, tools, setOf(first.callId)))
        assertEquals(JsonPrimitive("missing_b"), second.arguments["query"])
        history += response(second)
        assertNull(CatalogMissRecovery.next(history, tools, setOf(first.callId, second.callId)))
        history += miss("4", "missing_a", rev = "b".repeat(64))
        val refreshed = requireNotNull(CatalogMissRecovery.next(history, tools, setOf(first.callId, second.callId)))
        assertNotEquals(first.callId, refreshed.callId)
    }

    @Test fun onlyAnAdmittedReturnedReadWithItsOriginalValidArgumentsIsRetriedOnce() {
        val tools = listOf(catalog, read)
        val failure = miss("1", "old_reader", suggested = read.name)
        val lookup = requireNotNull(CatalogMissRecovery.next(listOf(failure), tools, emptySet()))
        assertNull(CatalogMissRecovery.next(listOf(failure, response(lookup, "other")), tools, emptySet()))
        assertNull(CatalogMissRecovery.next(listOf(failure, response(lookup, read.name)), listOf(catalog), emptySet()))
        val history = listOf(failure, response(lookup, read.name))
        val action = requireNotNull(CatalogMissRecovery.next(history, tools, emptySet()))
        assertEquals(read.name, action.name)
        assertEquals(args, action.arguments)
        assertNull(CatalogMissRecovery.next(history, tools, setOf(action.callId)))
        val conflictingReader = read.copy(capabilities = setOf(AgentToolCapability.PAGE_READER, AgentToolCapability.GITHUB))
        assertNull(CatalogMissRecovery.next(history, listOf(catalog, conflictingReader), emptySet()))
        val invalid = miss("1", "old_reader", arguments = JsonObject(emptyMap()), suggested = read.name)
        assertNull(CatalogMissRecovery.next(listOf(invalid, response(lookup, read.name)), tools, emptySet()))
        val write = read.copy(name = "create_issue", capabilities = setOf(AgentToolCapability.GITHUB))
        val writeMiss = miss("2", write.name)
        val findWrite = requireNotNull(CatalogMissRecovery.next(listOf(writeMiss), listOf(catalog, write), emptySet()))
        assertNull(CatalogMissRecovery.next(listOf(writeMiss, response(findWrite, write.name)), listOf(catalog, write), emptySet()))
    }
}
