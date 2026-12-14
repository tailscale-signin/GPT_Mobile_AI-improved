package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.context.RequestAuthorizationGuard
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolExecutionContractIdentityTest {
    private val schema = Json.parseToJsonElement("""{"type":"object","properties":{"page":{"type":"integer"}},"required":["page"]}""").jsonObject

    @Test fun localDiscoveryCompletesWithoutInventingRemoteDispatchTaskCompletionOrDelivery() = runBlocking {
        val backend = object : AgentTool {
            override val definition = AgentToolDefinition("discover_available_tools", "Local inventory", schema)
            override suspend fun execute(callId: String, arguments: JsonObject) = AgentToolResult(callId, ToolResultContent.Text("Catalog metadata"), false, dispatched = false)
        }
        val result = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 2)).bind(backend).execute("local", Json.parseToJsonElement("""{"page":1}""").jsonObject)
        val receipt = requireNotNull(result.executionReceipt)
        assertEquals(JsonPrimitive("COMPLETED"), receipt["local_operation_completion"])
        assertEquals(JsonPrimitive("NOT_APPLICABLE"), receipt["remote_dispatch"])
        assertEquals(JsonPrimitive("SUCCEEDED"), (receipt["tool_contract_chain"] as JsonArray).last().jsonObject["outcome"])
        val observed = ObservedExecutionOutcome.fromJson(receipt[ObservedExecutionOutcome.FIELD] as JsonObject)
        assertEquals(ObservedExecutionOutcome.Dispatch.NOT_APPLICABLE, observed.dispatch)
        assertEquals("COMPLETED", observed.localOperationCompletion)
        assertEquals(ObservedExecutionOutcome.Completion.UNKNOWN, observed.completion)
        assertEquals(ObservedExecutionOutcome.Delivery.UNKNOWN, observed.delivery)
        assertEquals(JsonPrimitive("completed_locally"), ToolResultEnvelope.document("discover_available_tools", result).getValue("execution").jsonObject["outcome"])
    }

    @Test fun boundDecisionWaitSurvivesContractAndObservedProjectionWithoutBecomingRetryable() {
        val definition = AgentToolDefinition("github_decide", "Saved decision", schema)
        val arguments = Json.parseToJsonElement("""{"page":1}""").jsonObject
        val contract = ToolContractIdentity("original-choice", definition, null, definition, definition, arguments, arguments, "HOST_AUTOMATION_OR_UNOBSERVED")
        val pending = AgentToolResult("original-choice", ToolResultContent.Json(Json.parseToJsonElement("""{"status":"GITHUB_CHOICE_PENDING","choice_prompt_id":"${"a".repeat(64)}"}""")), true, dispatched = false, sharedResult = true, errorCode = "GITHUB_CHOICE_PENDING")
        val result = ObservedExecutionOutcome.attach(contract.attach(pending), ToolOperationEffect.UNKNOWN)
        assertTrue(result.isError) // Existing orchestration control semantics are retained.
        assertFalse(ToolFailureMetadata.retryable(result))
        assertEquals("WAITING_FOR_USER", ToolResultEnvelope.executionState(result))
        val receipt = requireNotNull(result.executionReceipt)
        assertEquals(JsonPrimitive("WAITING_FOR_USER"), (receipt["tool_contract_chain"] as JsonArray).last().jsonObject["outcome"])
        val observed = ObservedExecutionOutcome.fromJson(receipt[ObservedExecutionOutcome.FIELD] as JsonObject)
        assertEquals(ObservedExecutionOutcome.Recovery.WAIT_FOR_USER, observed.recovery)
        assertEquals(ObservedExecutionOutcome.Dispatch.NOT_APPLICABLE, observed.dispatch)
        assertEquals(ObservedExecutionOutcome.Completion.UNKNOWN, observed.completion)
        assertEquals(ObservedExecutionOutcome.Delivery.UNKNOWN, observed.delivery)
    }

    @Test fun timeoutSynthesizedByTheBudgetRetainsTheExecutedContractIdentity() = runTest {
        var executions = 0
        val backend = object : AgentTool, ApprovedReadOnlyAgentTool {
            override val definition = AgentToolDefinition("read_page", "Read", schema)
            override val approvedReadOnly = true
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                executions++
                delay(1000)
                error("Read must time out before body completion")
            }
        }
        val arguments = Json.parseToJsonElement("""{"page":1}""").jsonObject
        val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 1, toolTimeoutMillis = 10))
        val result = budget.bind(backend).execute("timed-out", arguments)
        assertEquals(1, executions)
        assertEquals(1, budget.usedCalls())
        assertEquals("READ_DEADLINE", result.errorCode)
        assertTrue(result.dispatched)
        val chain = result.executionReceipt?.get("tool_contract_chain") as JsonArray
        assertEquals(1, chain.size)
        val identity = chain.single().jsonObject
        assertEquals(JsonPrimitive(true), identity["dispatched"])
        assertEquals(JsonPrimitive("FAILED"), identity["outcome"])
        assertEquals(JsonPrimitive(ToolContractFingerprint.exact(arguments)), identity["normalized_arguments_sha256"])
    }

    @Test fun caughtReadFailureRetainsItsExecutedContractIdentity() = runBlocking {
        var executions = 0
        val backend = object : AgentTool, ApprovedReadOnlyAgentTool {
            override val definition = AgentToolDefinition("read_page", "Read", schema)
            override val approvedReadOnly = true
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                executions++
                throw IOException("Response body failed")
            }
        }
        val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 2))
        val result = budget.bind(backend).execute("failed-read", Json.parseToJsonElement("""{"page":1}""").jsonObject)
        assertEquals(1, executions)
        assertEquals(1, budget.usedCalls())
        assertEquals("READ_FAILED", result.errorCode)
        assertTrue(result.dispatched)
        val identity = (result.executionReceipt?.get("tool_contract_chain") as JsonArray).last().jsonObject
        assertEquals(JsonPrimitive(true), identity["dispatched"])
        assertEquals(JsonPrimitive("FAILED"), identity["outcome"])
        assertEquals(JsonPrimitive(ToolContractFingerprint.exact(schema)), identity["validation_schema_sha256"])
    }

    @Test fun authorizationCallbackFailureRetainsUnsentIdentityWithoutSpendingACall() = runBlocking {
        var executions = 0
        val backend = object : AgentTool {
            override val definition = AgentToolDefinition("read_page", "Read", schema)
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                executions++
                error("Authorization did not complete")
            }
        }
        val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 2))
        val result = budget.bind(backend, authorize = { _, _ -> throw IOException("Authorization unavailable") })
            .execute("blocked", Json.parseToJsonElement("""{"page":1}""").jsonObject)
        assertEquals(0, executions)
        assertEquals(0, budget.usedCalls())
        assertEquals("TOOL_PRECHECK_FAILED", result.errorCode)
        assertFalse(result.dispatched)
        val identity = (result.executionReceipt?.get("tool_contract_chain") as JsonArray).last().jsonObject
        assertEquals(JsonPrimitive(false), identity["dispatched"])
    }

    @Test fun failedPhysicalBoundaryCheckCannotInventAnUncertainWrite() = runBlocking {
        var executions = 0
        val backend = object : AgentTool {
            override val definition = AgentToolDefinition("write_page", "Write", schema)
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                executions++
                return AgentToolResult(callId, ToolResultContent.Text("completed"), false)
            }
        }
        val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 2))
        val bound = budget.bind(backend)
        val arguments = Json.parseToJsonElement("""{"page":1}""").jsonObject
        val blocked = withContext(RequestAuthorizationGuard("revision") { throw IOException("Precheck unavailable") }) {
            bound.execute("blocked", arguments)
        }
        assertEquals(0, executions)
        assertEquals("TOOL_PRECHECK_FAILED", blocked.errorCode)
        assertFalse(blocked.dispatched)
        assertEquals(JsonPrimitive(false), blocked.executionReceipt?.get("requires_reconciliation"))
        assertEquals(JsonPrimitive(false), (blocked.executionReceipt?.get("tool_contract_chain") as JsonArray).last().jsonObject["dispatched"])
        val retry = bound.execute("explicit-resume", arguments)
        assertFalse(retry.isError)
        assertEquals(1, executions)
        assertEquals(2, budget.usedCalls())
    }

    @Test fun aLaterPresentationFailureCannotOverwriteAnObservedContractRejection() = runBlocking {
        var currentDefinition = AgentToolDefinition("read_page", "Read", schema)
        var changedSchemaInspected = false
        var presentationFailed = false
        var executions = 0
        val backend = object : AgentTool {
            override val definition: AgentToolDefinition
                get() {
                    if (changedSchemaInspected) {
                        presentationFailed = true
                        throw IOException("Definition unavailable after rejection")
                    }
                    return currentDefinition
                }
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                executions++
                error("Changed contract must not dispatch")
            }
        }
        val bounded = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 2)).bind(backend) as PreparableAgentTool
        val prepared = bounded.prepareExecution("rejected", Json.parseToJsonElement("""{"page":1}""").jsonObject)
        val replacement = Json.parseToJsonElement("""{"type":"object","required":["new_field"]}""").jsonObject
        // Arm the later failure when the changed schema is actually inspected,
        // independently of metadata lookups during execution preflight.
        currentDefinition = currentDefinition.copy(
            inputSchema = JsonObject(object : Map<String, JsonElement> by replacement {
                override val entries: Set<Map.Entry<String, JsonElement>>
                    get() {
                        changedSchemaInspected = true
                        return replacement.entries
                    }
            })
        )
        val result = prepared()
        assertEquals(0, executions)
        assertTrue(changedSchemaInspected)
        assertTrue(presentationFailed)
        assertEquals("TOOL_CONTRACT_CHANGED", result.errorCode)
        assertFalse(result.dispatched)
        val chain = result.executionReceipt?.get("tool_contract_chain") as JsonArray
        assertEquals(1, chain.size)
        assertEquals(JsonPrimitive(false), chain.single().jsonObject["dispatched"])
    }

    @Test fun deliveryAuthorityFailureRetainsAnInnerContractChainAndCompletedObservation() = runBlocking {
        val inner = Json.parseToJsonElement("""{"schema":"inner.contract.v1","call_id":"completed"}""").jsonObject
        val backend = object : AgentTool {
            override val definition = AgentToolDefinition("read_page", "Read", schema)
            override suspend fun execute(callId: String, arguments: JsonObject) = AgentToolResult(
                callId,
                ToolResultContent.Text("completed"),
                false,
                executionReceipt = JsonObject(mapOf("tool_contract_chain" to JsonArray(listOf(inner))))
            )
        }
        val result = withContext(ToolReceiptObserver { _, _ -> throw IllegalStateException("DISPATCH_POLICY_CHANGED: authority changed during delivery") }) {
            ToolExecutionBudget(AgentRunLimits(maxToolCalls = 2)).bind(backend)
                .execute("completed", Json.parseToJsonElement("""{"page":1}""").jsonObject)
        }
        assertFalse(result.isError)
        assertTrue(result.dispatched)
        assertEquals(ToolResultContent.Text("completed"), result.content)
        assertEquals(JsonPrimitive("DISPATCH_POLICY_CHANGED"), result.executionReceipt?.get("authority_invalidation_code"))
        val chain = result.executionReceipt?.get("tool_contract_chain") as JsonArray
        assertEquals(2, chain.size)
        assertEquals(inner, chain.first())
        assertEquals(JsonPrimitive(true), chain.last().jsonObject["dispatched"])
        assertEquals(JsonPrimitive("SUCCEEDED"), chain.last().jsonObject["outcome"])
    }

    @Test fun schemaReplacementWhilePreparedCannotReachTheExecutor() = runBlocking {
        var currentDefinition = AgentToolDefinition("read_page", "Read", schema)
        var executions = 0
        val backend = object : AgentTool {
            override val definition get() = currentDefinition
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                executions++
                return AgentToolResult(callId, ToolResultContent.Text("read"), false)
            }
        }
        val bounded = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 2)).bind(backend) as PreparableAgentTool
        val prepared = bounded.prepareExecution("call", Json.parseToJsonElement("""{"page":1}""").jsonObject)
        currentDefinition = currentDefinition.copy(inputSchema = Json.parseToJsonElement("""{"type":"object","required":["page","required_now"]}""").jsonObject)
        val result = prepared()
        assertEquals(0, executions)
        assertEquals("TOOL_CONTRACT_CHANGED", result.errorCode)
        assertFalse(result.dispatched)
    }

    @Test fun normalizedExecutionRetainsTheActualAdvertisedSchemaAndArgumentsDigest() = runBlocking {
        val selected = AgentToolDefinition("read_page", "Read", schema, normalizeMcpScalars = true)
        val advertised = selected.copy(description = "The exact selected round")
        var executed: JsonObject? = null
        val backend = object : AgentTool {
            override val definition = selected
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                executed = arguments
                return AgentToolResult(callId, ToolResultContent.Text("read"), false)
            }
        }
        val bounded = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 2)).bind(backend)
        val providerCall = ProviderWireEvidence.capture(ProviderEvent.ToolCall("call", "read_page", Json.parseToJsonElement("""{"page":"2"}""").jsonObject), advertised.inputSchema)
        val result = withContext(ToolContractRound(listOf(advertised)) + ToolContractInvocation("call", "read_page", providerCall.contractWireIdentity())) {
            bounded.execute("call", providerCall.arguments)
        }
        assertFalse(result.isError)
        assertEquals(JsonPrimitive(2), executed?.get("page"))
        val identity = (result.executionReceipt?.get("tool_contract_chain") as JsonArray).last().jsonObject
        assertEquals(JsonPrimitive("PROVIDER_WIRE"), identity["presentation"])
        assertEquals(JsonPrimitive(ToolContractFingerprint.exact(advertised.inputSchema)), identity["advertised_schema_sha256"])
        assertEquals(JsonPrimitive(ToolContractFingerprint.exact(requireNotNull(executed))), identity["normalized_arguments_sha256"])
        assertTrue(identity["submitted_arguments_sha256"] != identity["normalized_arguments_sha256"])
        assertEquals(JsonPrimitive(ToolContractFingerprint.exact(providerCall.arguments)), identity["provider_arguments_sha256"])
    }
}
