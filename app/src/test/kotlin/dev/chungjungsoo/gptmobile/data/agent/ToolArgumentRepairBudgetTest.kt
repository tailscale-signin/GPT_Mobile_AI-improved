package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.coroutines.flow.toList
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolArgumentRepairBudgetTest {
    private val schema = buildJsonObject {
        put("type", "object")
        put("additionalProperties", false)
        put(
            "properties",
            buildJsonObject {
                put("action", buildJsonObject { put("type", "string") })
                put("issue_number", buildJsonObject { put("type", "integer") })
            }
        )
    }
    private val definition = AgentToolDefinition("github_issue__account", "Issue fixture", schema)

    @Test fun mixedCiRunsCursorOffersOnlyASeparatePinnedReadProposal() {
        val head = "a".repeat(40)
        val definition = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.definition("github_ci")
        val mixed = buildJsonObject {
            put("action", "runs")
            put("owner", "owner")
            put("repo", "repo")
            put("head_sha", head)
            put("view_cursor", "unissued:1:2048")
        }
        val rejection = ToolArgumentValidator.rejection("mixed", definition.name, mixed, definition.inputSchema)
        assertFalse(rejection.dispatched)
        val content = (rejection.content as ToolResultContent.Json).value as JsonObject
        val recipe = content["correction_call"] as JsonObject
        assertEquals(JsonObject(mixed - "view_cursor"), recipe["arguments"])
        val budget = ToolArgumentRepairBudget()
        val errors = ToolArgumentValidator.errors(mixed, definition.inputSchema)
        budget.rejection("first", definition, mixed, errors)
        val handoff = budget.rejection("last", definition, mixed, errors)
        assertTrue(DiscoveryArgumentProgress.independentReadHandoff(handoff))
        assertFalse(handoff.dispatched)
        assertFalse(DiscoveryArgumentProgress.independentReadHandoff(budget.rejection("again", definition, mixed, errors)))
        assertEquals(null, ToolArgumentValidator.pinnedRunsReadWithoutCursor(definition.name, JsonObject(mixed - "head_sha")))
        assertEquals(null, ToolArgumentValidator.pinnedRunsReadWithoutCursor(definition.name, JsonObject(mixed + ("job_id" to JsonPrimitive(12)))))
        assertEquals(null, ToolArgumentValidator.pinnedRunsReadWithoutCursor(definition.name, JsonObject(mixed - "repo")))
    }

    @Test fun repeatedConstraintIsBoundedAcrossDifferentArgumentsAndNewCallIds() {
        val budget = ToolArgumentRepairBudget()
        val signatures = mutableSetOf<kotlinx.serialization.json.JsonElement?>()
        repeat(7) { index ->
            val arguments = buildJsonObject {
                put("action", "context")
                put("number", index + 1)
            }
            val result = budget.rejection("new-call-$index", definition, arguments, ToolArgumentValidator.errors(arguments, schema))
            assertEquals("INVALID_ARGUMENTS", result.errorCode)
            assertFalse(result.dispatched)
            assertEquals(JsonPrimitive(index >= 1), result.executionReceipt?.get("argument_repair_exhausted"))
            assertEquals(JsonPrimitive((index + 1).coerceAtMost(2)), result.executionReceipt?.get("argument_repair_attempt"))
            assertEquals(index > 0, result.sharedResult)
            signatures += result.executionReceipt?.get("argument_repair_signature_hash")
        }
        assertEquals(1, signatures.size)
        assertTrue((signatures.single() as JsonPrimitive).content.matches(Regex("[a-f0-9]{64}")))
    }

    @Test fun exactRejectedProposalAndConsumedBudgetSurviveRestoreWithinTheAuthorizedState() {
        val budget = ToolArgumentRepairBudget()
        val selected = definition.copy(githubSelectedRepository = "owner/repo", githubSelectedRef = "main")
        val arguments = buildJsonObject {
            put("action", "context")
            put("number", 7)
        }
        val errors = ToolArgumentValidator.errors(arguments, selected.inputSchema)
        val first = budget.rejection("first", selected, arguments, errors)
        assertEquals(JsonPrimitive(false), first.executionReceipt?.get("argument_repair_proposal_unchanged"))
        val restored = ToolArgumentRepairBudget().apply { restore(budget.snapshot()) }
        val repeated = restored.rejection("new-call-id", selected, arguments, errors)
        assertEquals(JsonPrimitive(true), repeated.executionReceipt?.get("argument_repair_proposal_unchanged"))
        assertEquals(JsonPrimitive(2), repeated.executionReceipt?.get("argument_repair_attempt"))
        assertFalse(repeated.dispatched)
        val changedArguments = JsonObject(arguments + ("number" to JsonPrimitive(8)))
        val changed = restored.rejection("another-guess", selected, changedArguments, errors)
        assertEquals(JsonPrimitive(false), changed.executionReceipt?.get("argument_repair_proposal_unchanged"))
        assertEquals(first.executionReceipt?.get("argument_repair_signature_hash"), changed.executionReceipt?.get("argument_repair_signature_hash"))
        assertEquals(JsonPrimitive(2), changed.executionReceipt?.get("argument_repair_attempt"))
        val otherScope = selected.copy(githubSelectedRepository = "owner/other")
        assertEquals(JsonPrimitive(1), restored.rejection("authorized-other", otherScope, arguments, errors).executionReceipt?.get("argument_repair_attempt"))
        assertEquals(JsonPrimitive(2), restored.rejection("back-to-original", selected, arguments, errors).executionReceipt?.get("argument_repair_attempt"))
        assertTrue(
            ToolArgumentValidator.errors(
                buildJsonObject {
                    put("action", "context")
                    put("issue_number", 7)
                },
                selected.inputSchema
            ).isEmpty()
        )
    }

    @Test fun exhaustedRepairRetainsOnlyIndependentValidatedReadGuidance() {
        val ci = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.definition("github_ci", "github_ci__account")
        val jobs = buildJsonObject {
            put("action", "jobs")
            put("run_id", 4500000000L)
            put("view_cursor", "unverified:0:1536")
        }
        val budget = ToolArgumentRepairBudget()
        val errors = ToolArgumentValidator.errors(jobs, ci.inputSchema)
        assertTrue(errors.isNotEmpty())
        budget.rejection("first", ci, jobs, errors)
        val exhausted = budget.rejection("second", ci, jobs, errors)
        val payload = (exhausted.content as ToolResultContent.Json).value as JsonObject
        assertEquals(JsonPrimitive(true), payload["independent_read_available"])
        assertEquals(JsonPrimitive(0), payload["corrected_proposal_limit"])
        assertEquals(JsonPrimitive(false), exhausted.executionReceipt?.get("argument_repair_pending"))
        assertFalse(DiscoveryArgumentProgress.pending(exhausted))
        assertTrue(DiscoveryArgumentProgress.independentReadHandoff(exhausted))
        assertFalse(DiscoveryArgumentProgress.independentReadHandoff(budget.rejection("repeat", ci, jobs, errors)))
        val restored = ToolArgumentRepairBudget()
        restored.restore(budget.snapshot())
        assertFalse(DiscoveryArgumentProgress.independentReadHandoff(restored.rejection("resumed", ci, jobs, errors)))
        assertFalse(exhausted.dispatched)
        assertEquals(JsonObject(jobs - "view_cursor"), (payload["correction_call"] as JsonObject)["arguments"])

        val ambiguous = JsonObject(jobs + ("repo" to JsonPrimitive("other")))
        val ambiguousErrors = ToolArgumentValidator.errors(ambiguous, ci.inputSchema)
        budget.rejection("third", ci, ambiguous, ambiguousErrors)
        val rejected = budget.rejection("fourth", ci, ambiguous, ambiguousErrors)
        val rejectedPayload = (rejected.content as ToolResultContent.Json).value as JsonObject
        assertFalse("correction_call" in rejectedPayload)
        assertFalse("independent_read_available" in rejectedPayload)
        assertFalse(DiscoveryArgumentProgress.pending(rejected))
    }

    @Test fun exhaustedReadGuidanceSurvivesReplayWithoutRestoringTheRepairAllowance() = kotlinx.coroutines.test.runTest {
        val ci = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.definition("github_ci", "github_ci__account")
        val invalid = buildJsonObject {
            put("action", "jobs")
            put("run_id", 4500000000L)
            put("view_cursor", "unverified:0:1536")
        }
        val budget = ToolArgumentRepairBudget()
        val errors = ToolArgumentValidator.errors(invalid, ci.inputSchema)
        budget.rejection("first", ci, invalid, errors)
        val exhausted = budget.rejection("second", ci, invalid, errors)
        val raw = (exhausted.content as ToolResultContent.Json).value as JsonObject
        val proposal = raw.getValue("correction_call") as JsonObject
        val control = requireNotNull(GitHubContinuationMemory.control(exhausted))
        assertEquals(proposal, control["independent_read_call"])
        assertEquals(JsonPrimitive(true), control["independent_read_requires_fresh_admission"])
        assertEquals(JsonPrimitive(0), control["corrected_proposal_limit"])
        assertFalse("correction_call" in control)
        assertFalse("correction_calls" in control)
        val compacted = exhausted.copy(content = ToolResultContent.Json(control))
        assertEquals(control, GitHubContinuationMemory.control(compacted))
        assertFalse(DiscoveryArgumentProgress.pending(compacted))
        val exchange = AgentToolExchange(listOf(ProviderEvent.ToolCall(exhausted.callId, ci.name, invalid)), listOf(compacted))
        val replay = ToolReplayPreparation.prepare(listOf(exchange), 4096, 64, true, "Inspect workflow jobs")
        val record = (requireNotNull(replay.continuationMemory).getValue("corrections") as JsonArray).single() as JsonObject
        assertEquals(proposal, record["independent_read_call"])
        assertEquals(JsonPrimitive(0), record["corrected_proposal_limit"])
        assertFalse("correction_call" in record)

        val changed = JsonObject(proposal + ("arguments" to JsonObject((proposal.getValue("arguments") as JsonObject) + ("run_id" to JsonPrimitive(9)))))
        val tampered = exhausted.copy(content = ToolResultContent.Json(JsonObject(raw + ("correction_call" to changed))))
        assertFalse("independent_read_call" in requireNotNull(GitHubContinuationMemory.control(tampered)))
        val missingDigest = exhausted.copy(executionReceipt = JsonObject(exhausted.executionReceipt.orEmpty() - "argument_repair_independent_recipe_sha256"))
        assertFalse("independent_read_call" in requireNotNull(GitHubContinuationMemory.control(missingDigest)))

        val restored = ToolArgumentRepairBudget().apply { restore(budget.snapshot()) }
        for (rejected in listOf(budget.rejection("repeat", ci, invalid, errors), restored.rejection("restored", ci, invalid, errors))) {
            val repeatedControl = requireNotNull(GitHubContinuationMemory.control(rejected))
            assertFalse("independent_read_call" in repeatedControl)
            assertFalse(DiscoveryArgumentProgress.independentReadHandoff(rejected))
            assertFalse(DiscoveryArgumentProgress.pending(rejected))
            val repeated = AgentToolExchange(listOf(ProviderEvent.ToolCall(rejected.callId, ci.name, invalid)), listOf(rejected))
            val latest = requireNotNull(GitHubContinuationMemory.snapshot(replay.exchanges + repeated))
            val latestRecord = (latest.getValue("corrections") as JsonArray).single() as JsonObject
            assertFalse("independent_read_call" in latestRecord)
            assertEquals(JsonPrimitive(0), latestRecord["corrected_proposal_limit"])
        }
    }

    @Test fun runnerKeepsOneIndependentReadRoundAfterRepairExhaustion() = kotlinx.coroutines.test.runTest {
        val jobs = buildJsonObject {
            put("action", "jobs")
            put("run_id", 4500000000L)
        }
        val invalid = JsonObject(jobs + ("view_cursor" to JsonPrimitive("unverified:0:1536")))
        for (corrected in listOf(true, false)) {
            val executed = mutableListOf<JsonObject>()
            val backend = object : AgentTool {
                override val definition = AgentToolDefinition("github", "Fixture backend", buildJsonObject {})
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                    executed += arguments
                    return AgentToolResult(callId, ToolResultContent.Json(buildJsonObject { put("ok", true) }), false)
                }
            }
            val native = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool("github_ci", backend, "independent-read", "github_ci__account")
            var rounds = 0
            val session = object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = kotlinx.coroutines.flow.flow {
                    when (++rounds) {
                        1, 2 -> emit(ProviderEvent.ToolCall("bad-$rounds", native.definition.name, invalid))
                        3 -> {
                            assertTrue(tools.any { it.name == native.definition.name })
                            assertTrue(DiscoveryArgumentProgress.independentReadHandoff(exchanges.last().results.single()))
                            emit(ProviderEvent.ToolCall("next", native.definition.name, if (corrected) jobs else invalid))
                        }
                        else -> {
                            if (!corrected) assertTrue(tools.isEmpty())
                            emit(ProviderEvent.TextDelta("Retained observations."))
                        }
                    }
                    emit(ProviderEvent.Completed)
                }
            }
            val events = AgentRunner(AgentRunLimits(githubTask = true, maxRounds = 6, maxToolCalls = 8)).run(session, listOf(native))
            events.toList()
            assertEquals(4, rounds)
            assertEquals(if (corrected) 1 else 0, executed.size)
            if (corrected) assertEquals(jobs["run_id"], executed.single()["run_id"])
        }
    }

    @Test fun correctedArgumentsDifferentConstraintsActionsAndSchemasRemainEligible() {
        val budget = ToolArgumentRepairBudget()
        fun reject(definition: AgentToolDefinition = this.definition, field: String = "number", action: String = "context"): AgentToolResult {
            val arguments = buildJsonObject {
                put("action", action)
                put(field, 4)
            }
            return budget.rejection("new-call", definition, arguments, ToolArgumentValidator.errors(arguments, definition.inputSchema))
        }
        repeat(3) { reject() }
        val corrected = buildJsonObject {
            put("action", "context")
            put("issue_number", 4)
        }
        assertTrue(ToolArgumentValidator.errors(corrected, schema).isEmpty())
        assertEquals(JsonPrimitive(false), reject(field = "unknown_selector").executionReceipt?.get("argument_repair_exhausted"))
        assertEquals(JsonPrimitive(false), reject(action = "comments").executionReceipt?.get("argument_repair_exhausted"))
        val changed = definition.copy(inputSchema = JsonObject(schema + ("required" to JsonArray(listOf(JsonPrimitive("issue_number"))))))
        assertEquals(JsonPrimitive(false), reject(changed).executionReceipt?.get("argument_repair_exhausted"))
        assertEquals(JsonPrimitive(false), ToolArgumentRepairBudget().rejection("new-turn", definition, buildJsonObject { put("number", 1) }, listOf("$.number: undeclared field")).executionReceipt?.get("argument_repair_exhausted"))
    }

    @Test fun schemaSelectionRequiresAnOperationBeforeMoreDiscovery() {
        val call = ProviderEvent.ToolCall(
            "model-1",
            ProgressiveToolCatalog.NAME,
            buildJsonObject {
                put("action", "list")
                put("names", JsonArray(listOf(JsonPrimitive("github_issue"))))
            }
        )
        val result = AgentToolResult(
            "model-1",
            ToolResultContent.Json(
                buildJsonObject {
                    put("selected_actions", buildJsonObject { put("github_issue", "list") })
                }
            ),
            isError = false
        )
        assertTrue(DiscoveryArgumentProgress.schemaHandoff(call, result))
        assertFalse(DiscoveryArgumentProgress.schemaHandoff(call.copy(callId = "checklist-1"), result))
        assertFalse(DiscoveryArgumentProgress.schemaHandoff(call, result.copy(isError = true)))
        assertFalse(DiscoveryArgumentProgress.schemaHandoff(call.copy(arguments = JsonObject(emptyMap())), result))
    }
}
