package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubResultViews
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolCatalogSelectorRecoveryTest {
    private fun reader(name: String, visible: Boolean = true) = AgentToolDefinition(name, "Read document status", JsonObject(emptyMap()), modelVisible = visible)

    @Test fun ordinaryToolDescriptionsKeepAllVisibleNamesLocal() = runTest {
        val definitions = listOf("read_first", "read_second").map {
            AgentToolDefinition(
                it,
                "Read",
                buildJsonObject {
                    put("type", "object")
                    put("properties", buildJsonObject {})
                }
            )
        }
        val catalog = ProgressiveToolCatalog(
            definitions,
            "Inspect tools",
            acquireCold = { _, _ ->
                error("Descriptions must not acquire a connection")
            }
        )
        val request = buildJsonObject {
            put("action", "describe")
            put("names", JsonArray(definitions.map { JsonPrimitive(it.name) }))
        }
        val normalized = catalog.canonicalArguments(request)
        assertEquals(request["names"], normalized["names"])
        assertEquals(JsonPrimitive(true), normalized["catalog_only"])
        assertFalse(normalized.containsKey("action"))
        val unknown = JsonObject(request + ("names" to JsonArray(listOf(JsonPrimitive("read_first"), JsonPrimitive("unknown")))))
        assertEquals(unknown, catalog.canonicalArguments(unknown))
        val explicit = JsonObject(request + ("catalog_only" to JsonPrimitive(false)))
        assertEquals(explicit, catalog.canonicalArguments(explicit))
    }

    @Test fun repeatedDiscoveryIdentifiersAreNormalizedWithoutDroppingDistinctValues() {
        val catalog = ProgressiveToolCatalog(listOf(reader("read_document")), "Inspect repository", githubMode = true)
        val original = Json.parseToJsonElement(
            """{"names":["read_document","read_document"],"catalog_only":true,"repository_hint":{"symbols":[" Foo ","Foo","Bar"],"paths":["a.kt","a.kt"]}}"""
        ).jsonObject
        val expected = Json.parseToJsonElement(
            """{"names":["read_document"],"catalog_only":true,"repository_hint":{"symbols":["Foo","Bar"],"paths":["a.kt"]}}"""
        ).jsonObject
        assertEquals(expected, catalog.canonicalArguments(original))
        val invalid = Json.parseToJsonElement("""{"symbols":["Foo",false]}""").jsonObject
        assertEquals(null, RepositoryToolHint.normalize(invalid))
        val oversized = buildJsonObject {
            put("symbols", JsonArray((1..13).map { JsonPrimitive("Symbol$it") }))
        }
        assertEquals(null, RepositoryToolHint.normalize(oversized))
    }

    @Test fun multiNameDescriptionUsesTheVisibleLocalCatalogWithoutAcquiringSchemas() = runTest {
        val definitions = listOf("github_context", "github_pr", "github_search", "github_read", "github_issue", "github_ci", "github_commit", "github_release").map {
            GitHubOperationTool.definition(it, "${it}__selected")
        }
        val catalog = ProgressiveToolCatalog(definitions, "Review repository", githubMode = true, acquireCold = { _, _ ->
            error("A local description cannot acquire schemas")
        })
        val request = buildJsonObject {
            put("action", "describe")
            put("names", JsonArray(definitions.map { JsonPrimitive(it.name) }))
        }
        val expected = JsonObject(request - "action" + ("catalog_only" to JsonPrimitive(true)))
        assertEquals(expected, catalog.canonicalArguments(request))
        val encoded = JsonObject(request + ("names" to JsonPrimitive(request.getValue("names").toString())))
        assertEquals(expected, catalog.canonicalArguments(encoded))
        val encodedResult = catalog.execute("describe-encoded", encoded)
        assertFalse(encodedResult.isError)
        assertFalse(encodedResult.dispatched)
        for (invalid in listOf(
            JsonObject(encoded + ("catalog_only" to JsonPrimitive(false))),
            JsonObject(encoded + ("names" to JsonPrimitive("""["github_pr__selected","github_issue__revoked"]"""))),
            JsonObject(encoded + ("names" to JsonPrimitive("""["github_pr__selected","github_pr__selected"]"""))),
            JsonObject(encoded + ("action" to JsonPrimitive("create")))
        )) {
            assertEquals(invalid, catalog.canonicalArguments(invalid))
        }
        val result = catalog.execute("describe", request)
        assertFalse(result.isError)
        assertFalse(result.dispatched)
        val explicit = JsonObject(request + ("catalog_only" to JsonPrimitive(false)))
        assertEquals(explicit, catalog.canonicalArguments(explicit))
    }

    @Test fun mixedActionSelectionOffersLocalContractLookupWithoutDroppingAnyRequestedName() = runTest {
        val definitions = listOf("github_context", "github_pr", "github_read", "github_ci", "github_issue", "github_search").map {
            GitHubOperationTool.definition(it, "${it}__selected")
        }
        var acquisitions = 0
        val catalog = ProgressiveToolCatalog(definitions, "Review repository", githubMode = true, acquireCold = { _, _ ->
            acquisitions++
            emptyList()
        })
        val names = JsonArray(definitions.map { JsonPrimitive(it.name) })
        val original = buildJsonObject {
            put("names", names)
            put("action", "context")
        }
        val rejected = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 4)).bind(catalog).execute("mixed-action", original)
        assertTrue(rejected.isError)
        assertFalse(rejected.dispatched)
        val body = (rejected.content as ToolResultContent.Json).value.jsonObject
        assertFalse(body.containsKey("correction_calls"))
        val correction = body.getValue("correction_call").jsonObject
        assertEquals(JsonPrimitive(ProgressiveToolCatalog.NAME), correction["tool"])
        val corrected = correction.getValue("arguments").jsonObject
        assertEquals(names, corrected["names"])
        assertEquals(JsonPrimitive(true), corrected["catalog_only"])
        assertFalse(corrected.containsKey("action"))
        val lookup = catalog.execute("inspect-declared-actions", corrected)
        assertFalse(lookup.toString(), lookup.isError)
        assertFalse(lookup.dispatched)
        assertEquals(0, acquisitions)
        val explicitAcquisition = JsonObject(original + ("catalog_only" to JsonPrimitive(false)))
        val blocked = ToolArgumentValidator.rejection("explicit", catalog.definition.name, explicitAcquisition, catalog.definition.inputSchema, catalog = catalog)
        assertFalse((blocked.content as ToolResultContent.Json).value.jsonObject.containsKey("correction_call"))
    }

    @Test fun searchActionWithoutNamesPreservesQueryAndUsesOnlyLocalDiscovery() = runTest {
        val definitions = listOf(reader("read_document"), reader("private_reader", visible = false))
        var coldCalls = 0
        val catalog = ProgressiveToolCatalog(definitions, "Read repository instructions", acquireCold = { _, _ ->
            coldCalls++
            listOf(reader("cold_reader"))
        })
        val budgeted = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 4)).bind(catalog.withRunContext("query-alias-run"))
        for ((index, query) in listOf("  document status  ", "document" + " ".repeat(4088)).withIndex()) {
            val original = buildJsonObject {
                put("action", "search")
                put("query", query)
                if (index == 1) {
                    put("names", JsonNull)
                    put("catalog_only", true)
                }
            }
            val canonical = buildJsonObject {
                put("query", query)
                put("catalog_only", true)
            }
            assertEquals(canonical, catalog.canonicalArguments(original))
            var observed: ProviderEvent.ToolCall? = null
            val result = withContext(ToolReceiptObserver { call, _ -> observed = call }) {
                budgeted.execute("query-search-$index", original)
            }
            assertFalse(result.toString(), result.isError)
            assertFalse(result.dispatched)
            assertEquals("query-search-$index", result.callId)
            assertEquals(result.callId, observed?.callId)
            assertEquals(original, observed?.arguments)
            assertEquals(canonical, result.executionReceipt?.get("canonical_arguments"))
            assertFalse(result.executionReceipt.orEmpty().containsKey("corrected_arguments"))
            val normalization = result.executionReceipt?.get("argument_normalization")?.jsonObject
            assertEquals(JsonPrimitive(false), normalization?.get("semantic_repair"))
            assertEquals(JsonPrimitive("SUCCEEDED"), normalization?.get("outcome"))
            val selected = catalog.selected(definitions + catalog.definition).map { it.name }.toSet()
            assertTrue("read_document" in selected)
            assertFalse("private_reader" in selected)
            assertFalse("cold_reader" in selected)
        }
        assertEquals(0, coldCalls)
    }

    @Test fun bareSearchSelectorOffersLocalInventoryWithoutAcquiringConnections() = runTest {
        var acquisitions = 0
        val catalog = ProgressiveToolCatalog(listOf(reader("read_document")), "Read source", acquireCold = { _, _ ->
            acquisitions++
            emptyList()
        })
        val request = buildJsonObject { put("action", "search") }
        val expected = buildJsonObject { put("catalog_only", true) }
        assertEquals(expected, catalog.canonicalArguments(request))
        val result = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 4)).bind(catalog).execute("bare-search", request)
        assertFalse(result.toString(), result.isError)
        assertFalse(result.dispatched)
        assertEquals(0, acquisitions)
        val explicit = JsonObject(request + ("catalog_only" to JsonPrimitive(false)))
        assertEquals(explicit, catalog.canonicalArguments(explicit))
        val malformed = JsonObject(request + ("query" to JsonPrimitive(false)))
        assertEquals(malformed, catalog.canonicalArguments(malformed))
    }

    @Test fun localSavedQueryBatchProjectsEveryExactReadSchemaAndNeverAcquiresAConnection() = runTest {
        val definitions = listOf("github_pr", "github_search").map { GitHubOperationTool.definition(it, "${it}__selected") }
        var coldCalls = 0
        val catalog = ProgressiveToolCatalog(definitions, "Review repository", githubMode = true, acquireCold = { _, _ ->
            coldCalls++
            emptyList()
        })
        val original = Json.parseToJsonElement(
            """{"names":["github_pr__selected","github_search__selected"],"action":"saved_query","repository_hint":{"feature_ids":["review"],"symbols":["Reader"],"paths":[]}}"""
        ).jsonObject
        val budgeted = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 8)).bind(catalog.withRunContext("saved-query-selector"))
        assertTrue(ToolArgumentValidator.errors(original, catalog.definition.inputSchema).isEmpty())
        val result = budgeted.execute("local-batch", original)
        assertFalse(result.toString(), result.isError)
        assertFalse(result.dispatched)
        val selected = (result.content as ToolResultContent.Json).value.jsonObject.getValue("selected_actions").jsonObject
        assertEquals(definitions.associate { it.name to JsonPrimitive("saved_query") }, selected)
        // A proof phase must not retire another member of the same discovery request.
        val checkpoint = Json.parseToJsonElement(
            """{"acceptance_ledger":{"requirements":[{"id":"github_pr:list","state":"NOT_TESTED","required":true}]}}"""
        ).jsonObject
        catalog.focusRequirement(checkpoint)
        val remaining = catalog.selected(listOf(definitions.last(), catalog.definition))
        assertTrue(remaining.none { it.name == definitions.first().name })
        assertEquals(definitions.last().name, catalog.focusedOperation(remaining))
        for (tool in definitions) {
            val shown = catalog.selected(definitions + catalog.definition).single { it.name == tool.name }
            assertEquals(requireNotNull(GitHubActionSchema.project(tool, "saved_query")).inputSchema, shown.inputSchema)
        }
        val unknown = JsonObject(original + ("names" to JsonArray(listOf(JsonPrimitive(definitions.first().name), JsonPrimitive("missing__selected")))))
        for ((index, arguments) in listOf(unknown, JsonObject(original + ("catalog_only" to JsonPrimitive(false)))).withIndex()) {
            val rejected = catalog.execute("invalid-batch-$index", arguments)
            assertTrue(rejected.isError)
            assertFalse(rejected.dispatched)
            val receipt = requireNotNull(rejected.executionReceipt)
            assertEquals(JsonPrimitive(rejected.callId), receipt["argument_validation_call_id"])
            assertEquals(JsonPrimitive(if (index == 0) "TOOL_ARGUMENT_CONSTRAINT_REJECTED" else "TOOL_ARGUMENT_SCHEMA_REJECTED"), receipt["reason_code"])
            val body = (rejected.content as ToolResultContent.Json).value.jsonObject
            assertTrue(body.getValue("message").toString().contains("one connection"))
            if (index == 0) {
                val proposal = body.getValue("correction_call").jsonObject.getValue("arguments").jsonObject
                assertEquals(JsonObject(arguments - "action" + ("catalog_only" to JsonPrimitive(true))), proposal)
            } else {
                assertFalse("correction_call" in body)
            }
            assertFalse("correction_calls" in body)
        }
        assertEquals(0, coldCalls)
    }

    @Test fun revokedAndCrossConnectionSavedQueryBatchesCannotSplitIntoSeparateActions() = runTest {
        val pull = GitHubOperationTool.definition("github_pr", "github_pr__one")
        val search = GitHubOperationTool.definition("github_search", "github_search__one")
        val foreign = GitHubOperationTool.definition("github_search", "github_search__two")
        val catalog = ProgressiveToolCatalog(listOf(pull, search, foreign), "Review repository", githubMode = true, acquireCold = { _, _ ->
            error("A rejected saved-query batch cannot acquire schemas")
        })
        val available = listOf(pull, foreign, catalog.definition)
        val before = catalog.selected(available)
        for (other in listOf(search, foreign)) {
            val request = buildJsonObject {
                put("action", "saved_query")
                put("names", JsonArray(listOf(JsonPrimitive(pull.name), JsonPrimitive(other.name))))
                put("catalog_only", true)
            }
            val result = catalog.execute("rejected-${other.name}", request)
            assertTrue(result.isError)
            assertFalse(result.dispatched)
            val payload = (result.content as ToolResultContent.Json).value.jsonObject
            assertFalse("correction_calls" in payload)
            assertEquals(JsonObject(request - "action"), payload.getValue("correction_call").jsonObject["arguments"])
            assertEquals(before, catalog.selected(available))
        }
    }

    @Test fun onlyQueryCapableToolsAdvertiseSavedQueriesAndMixedSelectionStaysLocal() = runTest {
        val pull = GitHubOperationTool.definition("github_pr", "github_pr__selected")
        val release = GitHubOperationTool.definition("github_release", "github_release__selected")
        for ((tool, action) in listOf(pull to "context", release to "list")) {
            val supported = GitHubActionSchema.project(tool, "saved_query") != null
            assertEquals(tool.name, tool == pull, supported)
            val cursor = tool.inputSchema.getValue("properties").jsonObject.getValue("view_cursor").jsonObject
            assertEquals(tool.name, supported, "view_query" in cursor.getValue("description").toString())
            val selected = requireNotNull(GitHubActionSchema.project(tool, action))
            assertEquals(tool.name, supported, "saved_query" in selected.description)
            assertFalse("view_query" in selected.inputSchema.getValue("properties").jsonObject)
            assertEquals(selected, GitHubActionSchema.authorized(tool, selected))
        }
        val definitions = listOf(pull, release)
        val catalog = ProgressiveToolCatalog(definitions, "Review repository", githubMode = true, acquireCold = { _, _ ->
            error("Local discovery must not acquire a connection")
        })
        val available = definitions + catalog.definition
        val before = catalog.selected(available)
        val mixed = Json.parseToJsonElement(
            """{"names":["github_pr__selected","github_release__selected"],"action":"saved_query","catalog_only":true}"""
        ).jsonObject
        assertTrue(ToolArgumentValidator.errors(mixed, catalog.definition.inputSchema).isEmpty())
        val rejected = catalog.execute("mixed-query", mixed)
        assertTrue(rejected.isError)
        assertFalse(rejected.dispatched)
        assertEquals(before, catalog.selected(available))
        val receipt = requireNotNull(rejected.executionReceipt)
        assertEquals(JsonPrimitive("TOOL_ARGUMENT_CONSTRAINT_REJECTED"), receipt["reason_code"])
        val body = (rejected.content as ToolResultContent.Json).value.jsonObject
        assertTrue(body.getValue("validation_errors").toString().contains("github_release__selected"))
        val proposal = body.getValue("correction_call").jsonObject
        assertEquals(JsonObject(mixed - "action"), proposal.getValue("arguments"))
    }

    @Test fun issuedQueriesSettleIndependentlyWithinEveryEffortBudget() = runTest {
        val backend = object : AgentTool {
            override val definition = reader("github")
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult = error("Local queries must not reach the remote backend")
        }
        for (githubTask in listOf(false, true)) {
            for (effort in IntelligenceEffort.entries + null) {
                withContext(AcceptedIntelligenceEffortScope(effort)) {
                    val scope = "saved-${effort?.name ?: "legacy"}-${if (githubTask) "verified" else "ordinary"}"
                    val views = GitHubResultViews()
                    val tools = listOf("github_pr", "github_search").map { GitHubOperationTool(it, backend, scope, "${it}__selected", views) }
                    val definitions = tools.map { it.definition }
                    val limits = AgentRunLimits(
                        maxToolCalls = effort?.ordinaryToolCalls ?: AgentRunLimits.DEFAULT_MAX_TOOL_CALLS,
                        contextTokens = effort?.budget?.context ?: Int.MAX_VALUE,
                        githubTask = githubTask,
                        githubTaskRequest = "Review the saved pull request and search results".takeIf { githubTask },
                        githubMode = true
                    )
                    val budget = ToolExecutionBudget(limits)
                    // At Instant, discovery uses the only acquisition slot. Both saved queries must still fit the total allowance.
                    if (githubTask) budget.updateVerificationBudget(pendingCriteria = 1, cleanupReserve = 0)
                    val catalog = ProgressiveToolCatalog(definitions, "Review repository", githubMode = true, contextCeilingTokens = limits.contextTokens)
                    val selection = Json.parseToJsonElement(
                        """{"names":["github_pr__selected","github_search__selected"],"action":"saved_query","repository_hint":{"symbols":["Reader"]}}"""
                    ).jsonObject
                    val discovery = budget.bind(catalog.withRunContext(scope)).execute("discover-$scope", selection)
                    assertFalse("$scope $discovery", discovery.isError)
                    assertFalse(discovery.dispatched)
                    val allowed = definitions + catalog.definition
                    for ((index, tool) in tools.withIndex()) {
                        val name = tool.definition.name
                        val selected = catalog.selected(allowed)
                        assertEquals(scope, name, catalog.focusedOperation(selected))
                        val projected = selected.single { it.name == name }
                        assertEquals(scope, GitHubActionSchema.project(tool.definition, "saved_query"), projected)
                        val source = ToolResultContent.Json(JsonArray(List(index + 1) { JsonPrimitive(it) }))
                        val saved = views.present(scope, tool.operation, name, AgentToolResult("source-$index", source, false))
                        val page = (saved.content as ToolResultContent.Json).value.jsonObject
                        val cursor = page.getValue("recovery_call").jsonObject.getValue("arguments").jsonObject
                        val query = buildJsonObject {
                            put("path", "")
                            put("count_only", true)
                        }
                        val arguments = JsonObject(cursor + ("view_query" to query))
                        val reader = budget.bindPresented(tool, projected)
                        if (githubTask && effort == IntelligenceEffort.INSTANT && index == 1) {
                            budget.updateVerificationBudget(pendingCriteria = 1, cleanupReserve = 1)
                            val reserved = reader.execute("reserve-$scope", arguments)
                            assertEquals("VERIFICATION_RESERVE_REACHED", reserved.errorCode)
                            assertEquals(2, budget.usedCalls())
                            budget.updateVerificationBudget(pendingCriteria = 1, cleanupReserve = 0)
                        }
                        val result = reader.execute("read-$scope-$index", arguments)
                        assertFalse("$scope $result", result.isError)
                        assertTrue(result.sharedResult)
                        assertFalse(result.dispatched)
                        val observation = (result.content as ToolResultContent.Json).value.jsonObject.getValue("query_result").jsonObject
                        assertEquals(scope, JsonPrimitive(index + 1), observation["matched_records"])
                        catalog.recordObservation(name, result, arguments = arguments)
                    }
                    assertEquals(scope, null, catalog.focusedOperation(allowed))
                    assertEquals(scope, 1 + tools.size, budget.usedCalls())
                    assertTrue(scope, budget.usedCalls() <= limits.maxToolCalls)
                }
            }
        }
    }

    @Test fun splitOneSupportedLocalActionAcrossExactNamesWithoutDispatchingAnyRepositoryOperation() = runTest {
        val definitions = listOf("github_pr__first", "github_pr__second").map { GitHubOperationTool.definition("github_pr", it) }
        var coldCalls = 0
        val catalog = ProgressiveToolCatalog(definitions, "Inspect pull requests", githubMode = true, acquireCold = { _, _ ->
            coldCalls++
            emptyList()
        })
        val budgeted = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 8)).bind(catalog.withRunContext("multi-selector"))
        val original = buildJsonObject {
            put("names", JsonArray(definitions.map { JsonPrimitive(it.name) }))
            put("action", "list")
        }
        val rejected = budgeted.execute("original", original)
        assertTrue(rejected.isError)
        assertFalse(rejected.dispatched)
        val payload = (rejected.content as ToolResultContent.Json).value.jsonObject
        assertFalse(payload.containsKey("correction_call"))
        val selectors = payload.getValue("correction_calls") as JsonArray
        assertEquals(2, selectors.size)
        selectors.forEachIndexed { index, value ->
            val selector = value.jsonObject.getValue("arguments").jsonObject
            assertEquals(JsonArray(listOf(JsonPrimitive(definitions[index].name))), selector["names"])
            assertEquals(JsonPrimitive(true), selector["catalog_only"])
            val selected = budgeted.execute("single-$index", selector)
            assertFalse(selected.toString(), selected.isError)
            assertFalse(selected.dispatched)
        }
        assertEquals(0, coldCalls)
        assertTrue(catalog.singleActionSelectors(JsonObject(original + ("catalog_only" to JsonPrimitive(false)))).isEmpty())
        assertTrue(catalog.singleActionSelectors(JsonObject(original + ("action" to JsonPrimitive("unsupported")))).isEmpty())
        assertTrue(catalog.singleActionSelectors(JsonObject(original + ("names" to JsonArray(listOf(JsonPrimitive(definitions.first().name), JsonPrimitive("unassigned")))))).isEmpty())
    }

    @Test fun namedReadAliasSelectsRangesAndUnknownActionsExposeAnExecutableLocalContractLookup() = runTest {
        val tool = GitHubOperationTool.definition("github_read", "github_read__native")
        val catalog = ProgressiveToolCatalog(listOf(tool), "Read source", githubMode = true)
        val selector = buildJsonObject {
            put("names", JsonArray(listOf(JsonPrimitive(tool.name))))
            put("action", "read")
            put("catalog_only", true)
        }
        val canonical = catalog.canonicalArguments(selector)
        assertEquals(JsonPrimitive("ranges"), canonical["action"])
        val selected = catalog.execute("select-read", canonical)
        assertFalse(selected.isError)
        assertFalse(selected.dispatched)
        val invalid = catalog.execute("unknown-action", JsonObject(selector + ("action" to JsonPrimitive("unknown"))))
        assertTrue(invalid.isError)
        val body = (invalid.content as ToolResultContent.Json).value.jsonObject
        assertTrue((body.getValue("available_actions") as JsonArray).contains(JsonPrimitive("ranges")))
        val correction = body.getValue("correction_call").jsonObject
        assertEquals(JsonPrimitive(ProgressiveToolCatalog.NAME), correction["tool"])
        val lookup = catalog.execute("lookup", correction.getValue("arguments").jsonObject)
        assertFalse(lookup.isError)
        assertFalse(lookup.dispatched)
    }

    @Test fun unsupportedKnownActionDoesNotAcquireColdConnectionsAndRetainsTypedRecovery() = runTest {
        val definition = GitHubOperationTool.definition("github_pr", "github_pr__selected")
        var acquisitions = 0
        val catalog = ProgressiveToolCatalog(listOf(definition), "Review pull requests", githubMode = true, acquireCold = { _, _ ->
            acquisitions++
            emptyList()
        })
        val allowed = listOf(definition, catalog.definition)
        val names = JsonArray(listOf(JsonPrimitive(definition.name)))
        val invalid = buildJsonObject {
            put("names", names)
            put("action", "not_a_declared_action")
        }
        val before = catalog.selected(allowed)
        val result = catalog.execute("invalid-local-action", invalid)
        assertTrue(result.isError)
        assertFalse(result.dispatched)
        assertEquals("INVALID_ARGUMENTS", result.errorCode)
        assertEquals(JsonPrimitive("TOOL_ARGUMENT_CONSTRAINT_REJECTED"), result.executionReceipt?.get("reason_code"))
        assertEquals(JsonPrimitive(false), result.executionReceipt?.get("requires_reconciliation"))
        assertEquals(before, catalog.selected(allowed))
        assertEquals(0, acquisitions)
        val body = (result.content as ToolResultContent.Json).value.jsonObject
        val actions = body.getValue("available_actions") as JsonArray
        assertTrue(actions.contains(JsonPrimitive("list")))
        assertFalse(actions.contains(JsonPrimitive("not_a_declared_action")))
        val lookup = body.getValue("correction_call").jsonObject.getValue("arguments").jsonObject
        assertEquals(names, lookup["names"])
        assertEquals(JsonPrimitive(true), lookup["catalog_only"])
        assertFalse(lookup.containsKey("action"))
        assertFalse(catalog.execute("inspect-local", lookup).isError)
        val valid = JsonObject(invalid + ("action" to JsonPrimitive("list")))
        assertFalse(catalog.execute("select-valid", valid).isError)
        assertEquals(0, acquisitions)
        val explicitAcquisition = JsonObject(valid + ("catalog_only" to JsonPrimitive(false)))
        assertFalse(catalog.execute("explicit-acquisition", explicitAcquisition).isError)
        assertEquals(1, acquisitions)
    }

    @Test fun mistypedActionSuggestsOnlyAnExactLocalContractAndDoesNotDispatch() = runTest {
        val pr = GitHubOperationTool.definition("github_pr", "github_pr__selected")
        val simple = reader("plain_reader")
        val catalog = ProgressiveToolCatalog(listOf(pr, simple), "Read a pull request", githubMode = true, acquireCold = { _, _ ->
            error("A spelling correction cannot acquire another connection")
        })
        for ((tool, action) in listOf(pr to " LIST ", pr to "lis", simple to "apply")) {
            val names = JsonArray(listOf(JsonPrimitive(tool.name)))
            val request = buildJsonObject {
                put("names", names)
                put("action", action)
            }
            val rejected = catalog.execute("typo", request)
            assertTrue(rejected.isError)
            assertFalse(rejected.dispatched)
            val body = (rejected.content as ToolResultContent.Json).value.jsonObject
            assertEquals(JsonPrimitive("ACTION_UNAVAILABLE"), body["selector_failure"])
            val recipe = body.getValue("correction_call").jsonObject
            assertEquals(JsonPrimitive(ProgressiveToolCatalog.NAME), recipe["tool"])
            val local = recipe.getValue("arguments").jsonObject
            assertEquals(names, local["names"])
            assertEquals(JsonPrimitive(true), local["catalog_only"])
            assertEquals(if (action == " LIST ") JsonPrimitive("list") else null, local["action"])
            val inspect = catalog.execute("lookup", local)
            assertFalse(inspect.isError)
            assertFalse(inspect.dispatched)
        }
    }

    @Test fun missingLocalActionSelectorKeepsTheExactNameInsteadOfRestartingInventory() = runTest {
        val catalog = ProgressiveToolCatalog(listOf(reader("available_reader"), reader("private_reader", false)), "Read source", acquireCold = { _, _ ->
            error("Local discovery cannot acquire a connection")
        })
        val request = buildJsonObject {
            put("names", JsonArray(listOf(JsonPrimitive("missing_reader"))))
            put("action", "read")
            put("catalog_only", true)
        }
        val rejected = catalog.execute("missing-action", request)
        assertTrue(rejected.isError)
        assertFalse(rejected.dispatched)
        val body = (rejected.content as ToolResultContent.Json).value.jsonObject
        assertEquals(JsonPrimitive("NAME_UNAVAILABLE"), body["selector_failure"])
        assertEquals(JsonArray(listOf(JsonPrimitive("available_reader"))), body["visible_name_suggestions"])
        assertFalse(body.toString().contains("private_reader"))
        assertFalse("available_actions" in body)
        val lookup = body.getValue("correction_call").jsonObject.getValue("arguments").jsonObject
        assertEquals(request["names"], lookup["names"])
        assertEquals(JsonPrimitive(true), lookup["catalog_only"])
        assertFalse(lookup.containsKey("action"))
        val result = catalog.execute("inspect-missing", lookup)
        assertFalse(result.dispatched)
        assertFalse(catalog.selected(listOf(reader("available_reader"), catalog.definition)).any { it.name == "missing_reader" })
    }

    @Test fun searchAliasPreservesNamedActionsAndRejectsConflictingOrMalformedSelectors() = runTest {
        val definition = GitHubOperationTool.definition("github_search", "github_search__native")
        val catalog = ProgressiveToolCatalog(listOf(definition), "Read repository instructions", githubMode = true)
        val allowed = listOf(definition, catalog.definition)
        val namedAction = buildJsonObject {
            put("names", JsonArray(listOf(JsonPrimitive(definition.name))))
            put("action", "search")
            put("query", "  document status  ")
            put("catalog_only", true)
        }
        assertEquals(namedAction, catalog.canonicalArguments(namedAction))
        assertFalse(catalog.execute("select-search", namedAction).isError)
        assertEquals(GitHubActionSchema.project(definition, "search"), catalog.selected(allowed).single { it.name == definition.name })
        catalog.recordSelection(allowed, catalog.selected(allowed))
        for (localOnly in listOf(true, false)) {
            val selected = JsonObject(namedAction + ("catalog_only" to JsonPrimitive(localOnly)))
            val scalar = JsonObject(selected + ("names" to JsonPrimitive(definition.name)))
            assertEquals(selected, catalog.canonicalArguments(scalar))
        }

        val search = buildJsonObject {
            put("action", "search")
            put("query", "document")
        }
        val invalid = listOf(
            JsonObject(search + ("names" to JsonArray(emptyList()))),
            JsonObject(search + ("names" to JsonArray(listOf(JsonPrimitive("one"), JsonPrimitive("two"))))),
            JsonObject(search + ("names" to JsonObject(emptyMap()))),
            JsonObject(search + ("names" to JsonPrimitive(false))),
            JsonObject(search + ("names" to JsonPrimitive("unadvertised_reader"))),
            JsonObject(search + ("catalog_only" to JsonPrimitive(false))),
            JsonObject(search + ("catalog_only" to JsonPrimitive("true"))),
            JsonObject(search + ("catalog_only" to JsonNull)),
            JsonObject(search + ("query" to JsonPrimitive(""))),
            JsonObject(search + ("query" to JsonPrimitive(" "))),
            JsonObject(search + ("query" to JsonNull)),
            JsonObject(search + ("query" to JsonPrimitive(false))),
            JsonObject(search + ("query" to JsonPrimitive("x".repeat(4097)))),
            JsonObject(search + ("action" to JsonPrimitive("SEARCH"))),
            JsonObject(search + ("action" to JsonPrimitive("status"))),
            JsonObject(search + ("inventory_cursor" to JsonPrimitive(0))),
            JsonObject(search + ("inventory_version" to JsonPrimitive("observed"))),
            JsonObject(search + ("repository_hint" to buildJsonObject { put("symbols", JsonArray(listOf(JsonPrimitive("ObservedSymbol")))) })),
            JsonObject(search + ("unexpected" to JsonPrimitive(true)))
        )
        for (original in invalid) assertEquals(original, catalog.canonicalArguments(original))
    }

    @Test fun scalarNameAndQueryOfferAnExplicitLocalProposalWithoutWeakeningAutomaticSelection() = runTest {
        val advertised = reader("read_document__selected")
        val withheld = reader("read_document__withheld")
        val hidden = reader("private_reader", visible = false)
        val definitions = listOf(advertised, withheld, hidden)
        var coldCalls = 0
        val catalog = ProgressiveToolCatalog(definitions, "Read repository instructions", acquireCold = { _, _ ->
            coldCalls++
            listOf(reader("cold_reader"))
        })
        catalog.recordSelection(definitions + catalog.definition, listOf(advertised, catalog.definition))
        for ((index, name) in listOf(withheld.name, "read_document", "cold_reader", hidden.name, "one,two", "one two", "x".repeat(160)).withIndex()) {
            val budgeted = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 2)).bind(catalog)
            val query = if (index == 6) "document" + " ".repeat(4088) else "  document status $index  "
            val original = buildJsonObject {
                put("names", name)
                put("query", query)
            }
            assertEquals(original, catalog.canonicalArguments(original))
            val selectedBefore = catalog.selected(definitions + catalog.definition)
            val rejection = budgeted.execute("scalar-query-$index", original)
            assertTrue(rejection.toString(), rejection.isError)
            assertFalse(rejection.dispatched)
            assertEquals("scalar-query-$index", rejection.callId)
            assertEquals(selectedBefore, catalog.selected(definitions + catalog.definition))
            val content = (rejection.content as ToolResultContent.Json).value.jsonObject
            assertEquals(JsonPrimitive(1), content["corrected_proposal_limit"])
            assertTrue(content.getValue("message").toString().contains("new call ID"))
            val correction = content.getValue("correction_call").jsonObject
            assertEquals(JsonPrimitive(ProgressiveToolCatalog.NAME), correction["tool"])
            val corrected = correction.getValue("arguments").jsonObject
            assertEquals(
                buildJsonObject {
                    put("names", JsonArray(listOf(JsonPrimitive(name))))
                    put("query", query)
                    put("catalog_only", true)
                },
                corrected
            )
            assertTrue(ToolArgumentValidator.errors(corrected, catalog.definition.inputSchema).isEmpty())
            val discovery = budgeted.execute("explicit-discovery-$index", corrected)
            assertFalse(discovery.toString(), discovery.isError)
            assertFalse(discovery.dispatched)
            val selected = catalog.selected(definitions + catalog.definition).map { it.name }.toSet()
            assertFalse(hidden.name in selected)
            assertFalse("cold_reader" in selected)
        }
        assertEquals(0, coldCalls)
    }

    @Test fun localDiscoverySuggestionsPreserveExplicitChoicesAndRejectMalformedOrMixedSelectors() = runTest {
        var coldCalls = 0
        val catalog = ProgressiveToolCatalog(listOf(reader("read_document")), "Read repository instructions", acquireCold = { _, _ ->
            coldCalls++
            emptyList()
        })
        val scalar = buildJsonObject {
            put("names", "unknown_reader")
            put("query", "document")
        }
        val action = buildJsonObject {
            put("action", "search")
            put("query", "document")
        }
        val invalid = listOf(
            JsonObject(action + ("catalog_only" to JsonPrimitive(false))),
            JsonObject(action + ("catalog_only" to JsonPrimitive("true"))),
            JsonObject(action + ("catalog_only" to JsonNull)),
            JsonObject(scalar + ("catalog_only" to JsonPrimitive(false))),
            JsonObject(scalar + ("catalog_only" to JsonPrimitive("true"))),
            JsonObject(scalar + ("catalog_only" to JsonNull)),
            JsonObject(scalar + ("names" to JsonPrimitive(""))),
            JsonObject(scalar + ("names" to JsonPrimitive(" "))),
            JsonObject(scalar + ("names" to JsonPrimitive("x".repeat(161)))),
            JsonObject(scalar + ("names" to JsonPrimitive(false))),
            JsonObject(scalar + ("names" to JsonObject(emptyMap()))),
            JsonObject(scalar + ("query" to JsonPrimitive(""))),
            JsonObject(scalar + ("query" to JsonPrimitive(false))),
            JsonObject(scalar + ("query" to JsonPrimitive("x".repeat(4097)))),
            JsonObject(scalar + ("action" to JsonPrimitive("search"))),
            JsonObject(scalar + ("inventory_cursor" to JsonPrimitive(0))),
            JsonObject(scalar + ("inventory_version" to JsonPrimitive("observed"))),
            JsonObject(scalar + ("repository_hint" to buildJsonObject { put("symbols", JsonArray(listOf(JsonPrimitive("ObservedSymbol")))) })),
            JsonObject(scalar + ("unexpected" to JsonPrimitive(true)))
        )
        for ((index, original) in invalid.withIndex()) {
            val budgeted = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 1)).bind(catalog)
            assertEquals(original, catalog.canonicalArguments(original))
            val result = budgeted.execute("rejected-query-$index", original)
            assertTrue(result.toString(), result.isError)
            assertFalse(result.dispatched)
            assertFalse((result.content as ToolResultContent.Json).value.jsonObject.containsKey("correction_call"))
        }
        assertEquals(0, coldCalls)
    }

    @Test fun catalogOnlySpelledAsAnActionKeepsAllRequestedNamesAndRemainsLocal() = runTest {
        var acquired = false
        val definitions = listOf(reader("github_read"), reader("github_search"))
        val catalog = ProgressiveToolCatalog(definitions, "Read repository instructions", acquireCold = { _, _ ->
            acquired = true
            emptyList()
        })
        val names = JsonArray(definitions.map { JsonPrimitive(it.name) })
        val original = buildJsonObject {
            put("names", names)
            put("action", "catalog_only")
        }
        val canonical = buildJsonObject {
            put("names", names)
            put("catalog_only", true)
        }
        assertEquals(canonical, catalog.canonicalArguments(original))
        val result = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 1)).bind(catalog).execute("catalog", original)
        assertFalse(result.toString(), result.isError)
        assertFalse(acquired)
        val otherAction = JsonObject(original + ("action" to JsonPrimitive("write")))
        assertEquals(otherAction, catalog.canonicalArguments(otherAction))
    }

    @Test fun multiNameCatalogActionKeepsEveryNameAndOnlyUsesTheCurrentInventory() = runTest {
        var coldCalls = 0
        val definitions = listOf(reader("github_read"), reader("github_search"), reader("github_context"), reader("private_reader", visible = false))
        val catalog = ProgressiveToolCatalog(definitions, "Read repository instructions", acquireCold = { _, _ ->
            coldCalls++
            listOf(reader("cold_reader"))
        })
        val names = JsonArray(listOf("github_read", "github_search", "github_context", "private_reader", "cold_reader").map(::JsonPrimitive))
        val original = buildJsonObject {
            put("names", names)
            put("action", "catalog")
        }
        val canonical = buildJsonObject {
            put("names", names)
            put("catalog_only", true)
        }
        assertEquals(canonical, catalog.canonicalArguments(original))
        val result = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 1)).bind(catalog).execute("catalog-alias", original)
        assertFalse(result.toString(), result.isError)
        assertFalse(result.dispatched)
        assertEquals("catalog-alias", result.callId)
        assertEquals(canonical, result.executionReceipt?.get("canonical_arguments"))
        assertEquals(0, coldCalls)
        val selected = catalog.selected(definitions + catalog.definition).map { it.name }.toSet()
        assertTrue(selected.containsAll(listOf("github_read", "github_search", "github_context")))
        assertFalse("private_reader" in selected)
        assertFalse("cold_reader" in selected)
    }

    @Test fun explicitLocalInventoryAliasSupportsOmittedAndEncodedNamesWithoutAcquisition() = runTest {
        val definitions = listOf(reader("github_read"), reader("github_search"))
        var coldCalls = 0
        val catalog = ProgressiveToolCatalog(definitions, "Inspect tools", acquireCold = { _, _ ->
            coldCalls++
            emptyList()
        })
        val names = JsonArray(definitions.map { JsonPrimitive(it.name) })
        val absent = buildJsonObject { put("action", "catalog_only") }
        val encoded = buildJsonObject {
            put("action", "catalog_only")
            put("names", names.toString())
            put("catalog_only", true)
        }
        assertEquals(buildJsonObject { put("catalog_only", true) }, catalog.canonicalArguments(absent))
        val canonical = buildJsonObject {
            put("names", names)
            put("catalog_only", true)
        }
        assertEquals(canonical, catalog.canonicalArguments(encoded))
        assertFalse(catalog.execute("inventory-empty", absent).isError)
        assertFalse(catalog.execute("inventory-encoded", encoded).isError)
        for (invalid in listOf(
            JsonObject(encoded + ("catalog_only" to JsonPrimitive(false))),
            JsonObject(encoded + ("names" to JsonPrimitive("[\"unknown_reader\"]"))),
            JsonObject(encoded + ("names" to JsonPrimitive("[\"github_read\",false]"))),
            JsonObject(encoded + ("repository_hint" to buildJsonObject { put("symbols", names) }))
        )) {
            assertEquals(invalid, catalog.canonicalArguments(invalid))
        }
        assertEquals(0, coldCalls)
    }

    @Test fun encodedMultiNameActionOffersOnlySeparateExactLocalSelectors() = runTest {
        val definitions = listOf("github_pr__first", "github_pr__second").map { GitHubOperationTool.definition("github_pr", it) }
        val catalog = ProgressiveToolCatalog(definitions, "Inspect PRs", githubMode = true)
        val names = JsonArray(definitions.map { JsonPrimitive(it.name) })
        val original = buildJsonObject {
            put("action", "list")
            put("names", names.toString())
            put("catalog_only", true)
        }
        val rejected = catalog.execute("encoded-action", original)
        assertTrue(rejected.isError)
        assertFalse(rejected.dispatched)
        val corrections = (rejected.content as ToolResultContent.Json).value.jsonObject["correction_calls"] as JsonArray
        assertEquals(2, corrections.size)
        for ((index, correction) in corrections.withIndex()) {
            val args = correction.jsonObject.getValue("arguments").jsonObject
            assertEquals(JsonArray(listOf(names[index])), args["names"])
            assertEquals(JsonPrimitive(true), args["catalog_only"])
            val selected = catalog.execute("encoded-selector-$index", args)
            assertFalse(selected.isError)
            assertFalse(selected.dispatched)
        }
        assertTrue(catalog.singleActionSelectors(JsonObject(original + ("catalog_only" to JsonPrimitive(false)))).isEmpty())
    }

    @Test fun catalogAliasPreservesSingleToolActionsAndRejectsConflictingOrMalformedIntent() = runTest {
        val catalog = ProgressiveToolCatalog(listOf(reader("repository_workspace")), "Read repository instructions")
        val validSingle = buildJsonObject {
            put("names", JsonArray(listOf(JsonPrimitive("repository_workspace"))))
            put("action", "catalog")
        }
        assertEquals(validSingle, catalog.canonicalArguments(validSingle))
        val emptyNames = Json.parseToJsonElement("""{"action":"catalog","names":[]}""").jsonObject
        assertEquals(buildJsonObject { put("catalog_only", true) }, catalog.canonicalArguments(emptyNames))
        val inventory = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 1)).bind(catalog).execute("empty-catalog", emptyNames)
        assertFalse(inventory.toString(), inventory.isError)
        assertFalse(inventory.dispatched)
        assertEquals("empty-catalog", inventory.callId)
        assertEquals(buildJsonObject { put("catalog_only", true) }, inventory.executionReceipt?.get("canonical_arguments"))
        assertTrue(inventory.content.toString().contains("authorized_inventory"))
        for (raw in listOf(
            """{"action":"catalog","names":[],"catalog_only":false}""",
            """{"action":"write","names":[]}""",
            """{"action":"catalog","names":["github_read","github_search"],"catalog_only":false}""",
            """{"action":"catalog","names":["github_read",false]}""",
            """{"action":"catalog","names":["github_read","github_search"],"inventory_cursor":1}""",
            """{"action":"catalog","names":["github_read","github_search"],"unexpected":true}"""
        )) {
            val original = Json.parseToJsonElement(raw).jsonObject
            assertEquals(raw, original, catalog.canonicalArguments(original))
        }
        val oversized = JsonObject(validSingle + ("names" to JsonArray((1..13).map { JsonPrimitive("reader_$it") })))
        assertEquals(oversized, catalog.canonicalArguments(oversized))
        val otherAction = JsonObject(validSingle + mapOf("action" to JsonPrimitive("write"), "names" to JsonArray(listOf(JsonPrimitive("github_read"), JsonPrimitive("github_search")))))
        assertEquals(otherAction, catalog.canonicalArguments(otherAction))
    }

    @Test fun runnerNormalizesOnlyAnExactAdvertisedScalarSelectorBeforeItsOwnPrecheck() = runTest {
        for (wrapped in listOf(false, true)) {
            val definition = reader("read_document__selected")
            val catalog = ProgressiveToolCatalog(listOf(definition), "Read document")
            val original = buildJsonObject { put("names", definition.name) }
            val operation = object : AgentTool {
                override val definition = definition
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult = error("Selecting a schema cannot execute its operation")
            }
            var observed: ProviderEvent.ToolCall? = null
            val provider = object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    if (exchanges.isEmpty()) emit(ProviderEvent.ToolCall("original-selector", catalog.definition.name, original)) else emit(ProviderEvent.TextDelta("Selected the documented schema."))
                    emit(ProviderEvent.Completed)
                }
            }
            val events = AgentRunner(AgentRunLimits(maxRounds = 3, maxToolCalls = 2), onToolResult = { call, _ -> observed = call })
                .run(provider.withToolCatalog(catalog), listOf(operation, if (wrapped) catalog.withRunContext("unbudgeted-catalog") else catalog)).toList()
            val finished = events.filterIsInstance<AgentRunEvent.ToolFinished>().single()
            assertFalse(finished.result.toString(), finished.result.isError)
            assertFalse(finished.result.dispatched)
            assertEquals("original-selector", finished.result.callId)
            assertEquals(original, finished.call.arguments)
            assertEquals(original, observed?.arguments)
            assertEquals(buildJsonObject { put("names", JsonArray(listOf(JsonPrimitive(definition.name)))) }, finished.result.executionReceipt?.get("canonical_arguments"))
        }
    }

    @Test fun runnerLeavesUnknownMalformedAndNonCatalogScalarArgumentsRejected() = runTest {
        for (badName in listOf(JsonPrimitive("read_document"), JsonPrimitive("unknown_reader"), JsonPrimitive(false), JsonArray(listOf(JsonObject(emptyMap()))))) {
            val definition = reader("read_document__selected")
            var acquisitions = 0
            val catalog = ProgressiveToolCatalog(listOf(definition), "Read document", acquireCold = { _, _ ->
                acquisitions++
                emptyList()
            })
            catalog.recordSelection(listOf(definition, catalog.definition), listOf(definition, catalog.definition))
            val original = buildJsonObject { put("names", badName) }
            val provider = object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    if (exchanges.isEmpty()) emit(ProviderEvent.ToolCall("invalid-selector", catalog.definition.name, original)) else emit(ProviderEvent.TextDelta("The selector needs correction."))
                    emit(ProviderEvent.Completed)
                }
            }
            val events = AgentRunner(AgentRunLimits(maxRounds = 3, maxToolCalls = 2)).run(provider, listOf(catalog)).toList()
            val result = events.filterIsInstance<AgentRunEvent.ToolFinished>().first().result
            assertTrue(badName.toString(), result.isError)
            assertFalse(result.dispatched)
            assertFalse(result.executionReceipt.orEmpty().containsKey("canonical_arguments"))
            assertEquals(0, acquisitions)
        }
        val original = buildJsonObject { put("names", "exact_record") }
        var mutations = 0
        val operation = object : AgentTool {
            override val definition = AgentToolDefinition(
                "write_records",
                "Write selected records",
                buildJsonObject {
                    put("type", "object")
                    put("required", JsonArray(listOf(JsonPrimitive("names"))))
                    put(
                        "properties",
                        buildJsonObject {
                            put(
                                "names",
                                buildJsonObject {
                                    put("type", "array")
                                    put("items", buildJsonObject { put("type", "string") })
                                }
                            )
                        }
                    )
                }
            )
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                mutations++
                error("Invalid mutation arguments must not execute")
            }
        }
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                if (exchanges.isEmpty()) emit(ProviderEvent.ToolCall("invalid-mutation", operation.definition.name, original)) else emit(ProviderEvent.TextDelta("The mutation was not dispatched."))
                emit(ProviderEvent.Completed)
            }
        }
        val result = AgentRunner(AgentRunLimits(maxRounds = 3, maxToolCalls = 2)).run(provider, listOf(operation)).toList().filterIsInstance<AgentRunEvent.ToolFinished>().single().result
        assertTrue(result.isError)
        assertFalse(result.dispatched)
        assertEquals(0, mutations)
    }

    @Test fun exactAdvertisedScalarNameKeepsTheOriginalInvocationAndOnlySelectsItsSchema() = runTest {
        val definition = reader("read_document__selected")
        val catalog = ProgressiveToolCatalog(listOf(definition), "Read document")
        catalog.recordSelection(listOf(definition, catalog.definition), listOf(definition, catalog.definition))
        val original = buildJsonObject { put("names", definition.name) }
        val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 2))
        var observed: ProviderEvent.ToolCall? = null
        val result = withContext(ToolReceiptObserver { call, _ -> observed = call }) {
            budget.bind(catalog.withRunContext("catalog-run")).execute("same-provider-call", original)
        }
        assertFalse(result.toString(), result.isError)
        assertFalse(result.dispatched)
        assertEquals("same-provider-call", result.callId)
        assertEquals("same-provider-call", observed?.callId)
        assertEquals(ProgressiveToolCatalog.NAME, observed?.name)
        assertEquals(original, observed?.arguments)
        assertEquals(buildJsonObject { put("names", JsonArray(listOf(JsonPrimitive(definition.name)))) }, result.executionReceipt?.get("canonical_arguments"))
        assertTrue(definition in catalog.selected(listOf(definition, catalog.definition)))
    }

    @Test fun scalarSelectionRequiresTheExactAdvertisedProjectionAndPreservesTheSelectedAction() = runTest {
        val definition = GitHubOperationTool.definition("github_pr", "github_pr__native")
        val catalog = ProgressiveToolCatalog(listOf(definition), "Review pull requests", githubMode = true)
        val allowed = listOf(definition, catalog.definition)
        fun selectedArguments(action: String, scalar: Boolean = false) = buildJsonObject {
            put("names", if (scalar) JsonPrimitive(definition.name) else JsonArray(listOf(JsonPrimitive(definition.name))))
            put("action", action)
        }
        assertFalse(catalog.execute("select-list", selectedArguments("list")).isError)
        val listProjection = catalog.selected(allowed)
        assertEquals(GitHubActionSchema.project(definition, "list"), listProjection.single { it.name == definition.name })
        catalog.recordSelection(allowed, listProjection)
        val budgeted = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 3)).bind(catalog.withRunContext("projected-catalog-run"))
        val original = selectedArguments("list", scalar = true)
        assertEquals(selectedArguments("list"), catalog.canonicalArguments(original))
        val result = budgeted.execute("same-projected-call", original)
        assertFalse(result.toString(), result.isError)
        assertFalse(result.dispatched)
        assertEquals(selectedArguments("list"), result.executionReceipt?.get("canonical_arguments"))
        assertEquals(listProjection, catalog.selected(allowed))

        assertFalse(catalog.execute("select-context", selectedArguments("context")).isError)
        val changed = selectedArguments("context", scalar = true)
        assertEquals(changed, catalog.canonicalArguments(changed))
        catalog.recordSelection(allowed, catalog.selected(allowed))
        assertEquals(selectedArguments("context"), catalog.canonicalArguments(changed))
    }

    @Test fun scalarRepairNeverResolvesAliasesPrivateUnadvertisedColdOrRevokedNames() = runTest {
        val advertised = reader("read_document__selected")
        val withheld = reader("read_document__withheld")
        val hidden = reader("private_reader", visible = false)
        var coldCalls = 0
        val catalog = ProgressiveToolCatalog(listOf(advertised, withheld, hidden), "Read document", acquireCold = { _, _ ->
            coldCalls++
            listOf(reader("cold_reader"))
        })
        catalog.recordSelection(listOf(advertised, withheld, catalog.definition), listOf(advertised, catalog.definition))
        val budgeted = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 12)).bind(catalog)
        for ((index, name) in listOf("read_document", "READ_DOCUMENT__SELECTED", "read_document__selected,read_document__withheld", withheld.name, hidden.name, "cold_reader").withIndex()) {
            val original = buildJsonObject { put("names", name) }
            assertEquals(original, catalog.canonicalArguments(original))
            val rejected = budgeted.execute("rejected-$index", original)
            assertTrue(name, rejected.isError)
            assertFalse(rejected.dispatched)
        }
        catalog.recordSelection(listOf(withheld, catalog.definition), listOf(withheld, catalog.definition))
        val revoked = buildJsonObject { put("names", advertised.name) }
        assertEquals(revoked, catalog.canonicalArguments(revoked))
        assertTrue(budgeted.execute("revoked", revoked).isError)
        val changedContract = advertised.copy(inputSchema = buildJsonObject { put("type", "object") })
        catalog.recordSelection(listOf(changedContract, catalog.definition), listOf(changedContract, catalog.definition))
        assertEquals(revoked, catalog.canonicalArguments(revoked))
        assertTrue(budgeted.execute("stale-contract", revoked).isError)
        assertEquals(0, coldCalls)
    }

    @Test fun unusedNullSelectorsUseDocumentedInventoryWithoutChangingPaginationOrActionIntent() = runTest {
        val definition = reader("read_document")
        val catalog = ProgressiveToolCatalog(listOf(definition), "Read document")
        val budgeted = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 8)).bind(catalog)
        val inventory = buildJsonObject {
            put("names", JsonNull)
            put("query", JsonNull)
        }
        val result = budgeted.execute("inventory", inventory)
        assertFalse(result.toString(), result.isError)
        assertEquals(JsonObject(emptyMap()), result.executionReceipt?.get("canonical_arguments"))
        assertTrue("authorized_inventory" in (result.content as ToolResultContent.Json).value.jsonObject)
        for ((index, raw) in listOf(
            """{"action":"status","names":null}""",
            """{"inventory_cursor":12,"inventory_version":"observed","names":null}""",
            """{"query":false,"names":null}""",
            """{"names":null,"unexpected":"value"}"""
        ).withIndex()) {
            val arguments = Json.parseToJsonElement(raw).jsonObject
            assertEquals(arguments, catalog.canonicalArguments(arguments))
            val rejected = budgeted.execute("invalid-null-$index", arguments)
            assertTrue(raw, rejected.isError)
            assertFalse(rejected.dispatched)
        }
    }

    @Test fun actionWithoutAToolOffersOnlyCurrentCatalogDiscoveryAndNeverAcquiresColdTools() = runTest {
        val visible = reader("read_status")
        val hidden = reader("private_status", visible = false)
        var coldCalls = 0
        val catalog = ProgressiveToolCatalog(listOf(visible, hidden), "Read status", acquireCold = { _, _ ->
            coldCalls++
            listOf(reader("cold_status"))
        })
        val budgeted = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 8)).bind(catalog)
        for ((index, names) in listOf(null, JsonNull).withIndex()) {
            val original = buildJsonObject {
                put("action", "status")
                names?.let { put("names", it) }
            }
            val rejection = budgeted.execute("missing-tool-$index", original)
            assertTrue(rejection.isError)
            assertFalse(rejection.dispatched)
            val correction = (rejection.content as ToolResultContent.Json).value.jsonObject.getValue("correction_call").jsonObject
            assertEquals(JsonPrimitive(ProgressiveToolCatalog.NAME), correction["tool"])
            val arguments = correction.getValue("arguments").jsonObject
            assertEquals(
                buildJsonObject {
                    put("query", "status")
                    put("catalog_only", true)
                },
                arguments
            )
            assertTrue(ToolArgumentValidator.errors(arguments, catalog.definition.inputSchema).isEmpty())
            val discovered = budgeted.execute("local-catalog-$index", arguments)
            assertFalse(discovered.toString(), discovered.isError)
            assertFalse(discovered.dispatched)
            assertFalse(discovered.content.toString().contains("private_status"))
            assertFalse(discovered.content.toString().contains("cold_status"))
        }
        assertEquals(0, coldCalls)
    }

    @Test fun catalogWrapperReportsOnlyTheSelectedObservedInvocationCount() = runTest {
        val definitions = (1..20).map { reader("read_document_$it") }
        val catalog = ProgressiveToolCatalog(definitions, "Read document")
        val allowed = definitions + catalog.definition
        var sent = emptyList<AgentToolDefinition>()
        val delegate = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                sent = tools
                emit(ProviderEvent.RequestConfigured(advertisedToolCount = 999))
                emit(ProviderEvent.Completed)
            }
        }
        val events = delegate.withToolCatalog(catalog).streamRound(allowed, emptyList()).toList()
        assertTrue(sent.size < allowed.size)
        assertEquals(sent.count { it.modelVisible }, events.filterIsInstance<ProviderEvent.RequestConfigured>().single().advertisedToolCount)
        val unobserved = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow { emit(ProviderEvent.Completed) }
        }.withToolCatalog(catalog).streamRound(allowed, emptyList()).toList()
        assertTrue(unobserved.none { it is ProviderEvent.RequestConfigured })
    }
}
