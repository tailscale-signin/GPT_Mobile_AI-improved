package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolReconciliationEvidenceTest {
    @Test fun restoredUnknownCallsRetainIdentityWithoutClaimingDispatch() {
        val call = ProviderEvent.ToolCall("saved-call", "remote-write", buildJsonObject { put("id", "private") })
        val snapshot = ToolBatchRecoverySnapshot(
            pending = listOf(call),
            dispatchedCount = 0,
            pendingDispatchedIds = emptySet(),
            pendingRetainedIds = setOf(call.callId),
            loadMillis = 0,
            objectiveMillis = null,
            objectiveStatus = "NOT_CONFIGURED",
            unsettledCalls = listOf(call)
        )
        val observations = ToolReconciliationEvidence.retainedObservations(snapshot) { false }
        val evidence = observations.values.single()
        assertTrue(ToolReconciliationEvidence.matchesOriginal(evidence, call.callId, call.name, call.arguments))
        assertNull(evidence["reconciliation_original_dispatched"])
        assertEquals(JsonPrimitive(1), ToolReconciliationEvidence.summary(observations.values)["reconciliation_tracked_operation_count"])
        assertTrue(ToolReconciliationEvidence.retainedObservations(snapshot) { true }.isEmpty())
    }

    @Test fun gatewayUncertaintyRequiresACodeOrLeadingLegacyMarker() {
        assertTrue(GatewayOutcomeRecovery.requiresReconciliation(" GATEWAY_OUTCOME_UNKNOWN: disconnected"))
        assertTrue(GatewayOutcomeRecovery.requiresReconciliation("provider failed", "REMOTE_OUTCOME_UNKNOWN"))
        assertFalse(GatewayOutcomeRecovery.requiresReconciliation("Documentation mentions GATEWAY_OUTCOME_UNKNOWN: example"))
        assertFalse(GatewayOutcomeRecovery.requiresReconciliation("REMOTE_OUTCOME_UNKNOWN_EXTRA: example"))
    }

    @Test fun unsupportedOutcomeCannotSettleAReadAndCompletionRetainsExplicitRecovery() {
        val result = ToolResultEnvelope.error("read", "SOURCE_UNAVAILABLE", "Source unavailable", dispatched = true)
            .copy(executionReceipt = buildJsonObject { put(ObservedExecutionOutcome.FIELD, "unsupported") })
        assertTrue(ToolReconciliationEvidence.requiresReconciliation(result, replayableRead = true))
        val failure = requireNotNull(ToolReconciliationEvidence.completionFailure(true, listOf(original()), true, true))
        assertEquals("RECONCILIATION_REQUIRED", failure.errorCode)
        val details = requireNotNull(failure.failureDetails)
        assertEquals(JsonPrimitive("RECONCILE_OUTCOME"), details["recovery_action"])
        assertEquals(JsonPrimitive(false), details["request_replay_allowed"])
        assertEquals(JsonPrimitive(false), details["retryable"])
        assertEquals(JsonPrimitive(false), details["resume_allowed"])
        assertEquals(JsonPrimitive(true), details["partial_output_preserved"])
    }

    private val arguments = buildJsonObject { put("private-path", "private-user-content") }

    private fun original(id: String = "original-call"): JsonObject {
        val call = ProviderEvent.ToolCall(id, "private-remote-tool", arguments)
        return ToolReconciliationEvidence.observation(call, ToolResultEnvelope.error(id, "DISPATCH_OUTCOME_UNKNOWN", "private exception", dispatched = true))
    }

    @Test fun blockedRetryKeepsTheOriginalIdentityWithoutDispatchingOrReplaying() {
        val evidence = original()
        val blocked = ToolReconciliationEvidence.blocked("blocked-new-call", evidence)
        val retained = requireNotNull(blocked.executionReceipt)
        assertFalse(blocked.dispatched)
        assertTrue(blocked.isError)
        assertEquals(JsonPrimitive(false), retained["request_replay_allowed"])
        assertEquals(JsonPrimitive(true), retained["requires_reconciliation"])
        assertEquals(JsonPrimitive(true), retained["reconciliation_original_dispatched"])
        assertEquals(JsonPrimitive(IssueReportContext.identifierHash("call", "original-call")), retained["reconciliation_original_call_hash"])
        val again = ToolReconciliationEvidence.observation(ProviderEvent.ToolCall("blocked-new-call", "private-remote-tool", arguments), blocked)
        assertEquals(evidence, again)
        assertFalse(retained.toString().contains("private-"))
        assertFalse(retained.toString().contains("original-call"))
    }

    @Test fun multipleUncertainOperationsDoNotPublishOneAsTheOnlyCause() {
        val summary = ToolReconciliationEvidence.summary(listOf(original("first"), original("second")))
        assertEquals(JsonPrimitive("MULTIPLE"), summary["reconciliation_identity_state"])
        assertEquals(JsonPrimitive(2), summary["reconciliation_tracked_operation_count"])
        assertTrue(ToolReconciliationEvidence.hashes.none { it in summary })
        val unknown = ToolReconciliationEvidence.summary(emptyList())
        assertEquals(JsonPrimitive("NOT_RECORDED"), unknown["reconciliation_identity_state"])
        assertEquals(JsonPrimitive("MULTIPLE"), ToolReconciliationEvidence.summary(listOf(original(), unknown))["reconciliation_identity_state"])
    }

    @Test fun multipleUnknownOperationsRetainExplicitNoReplayRecovery() {
        val failure = requireNotNull(ToolReconciliationEvidence.completionFailure(true, listOf(original("first"), original("second")), true, true))
        assertTrue(failure.message.contains("2 tracked"))
        assertEquals(JsonPrimitive(2), failure.failureDetails?.get("reconciliation_tracked_operation_count"))
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("request_replay_allowed"))
        assertEquals(JsonPrimitive("RECONCILE_OUTCOME"), failure.failureDetails?.get("recovery_action"))
    }

    @Test fun projectionRequiresAnUnknownOutcomeAndRejectsMalformedIdentityFields() {
        val evidence = original()
        assertNull(ToolReconciliationEvidence.retained("CHAT_FAILED", evidence))
        for (bad in listOf(JsonPrimitive("raw-private-id"), Json.parseToJsonElement("1".repeat(64)))) {
            val malformed = JsonObject(evidence + ("reconciliation_original_call_hash" to bad))
            assertNull(ToolReconciliationEvidence.retained("RECONCILIATION_REQUIRED", malformed))
        }
        assertNull(ToolReconciliationEvidence.validValue("reconciliation_original_dispatched", JsonPrimitive("true")))
        assertNull(ToolReconciliationEvidence.validValue("reconciliation_tracked_operation_count", JsonPrimitive(1025)))
        assertNull(ToolReconciliationEvidence.validValue("reconciliation_original_code", JsonPrimitive("PRIVATE_EXCEPTION")))
    }

    @Test fun partialSuccessfulReadRetainsExplicitDebtAndBlocksAnotherAttemptWithoutLosingItsBody() {
        val call = ProviderEvent.ToolCall("partial-read", "web_search", arguments)
        val result = AgentToolResult(
            call.callId,
            ToolResultContent.Text("A useful retained source."),
            false,
            executionReceipt = buildJsonObject { put("requires_reconciliation", true) }
        )
        assertTrue(ToolReconciliationEvidence.requiresReconciliation(result, replayableRead = true))
        val observation = ToolReconciliationEvidence.observation(call, result)
        assertEquals(JsonPrimitive("RECONCILIATION_REQUIRED"), observation["reconciliation_original_code"])
        val blocked = ToolReconciliationEvidence.blocked("new-call-id", observation)
        assertFalse(blocked.dispatched)
        assertEquals("RECONCILIATION_REQUIRED", blocked.errorCode)
        assertEquals("A useful retained source.", (result.content as ToolResultContent.Text).text)
        assertFalse(result.isError)
        val failure = requireNotNull(ToolReconciliationEvidence.completionFailure(true, listOf(observation), transportComplete = true, answerPresent = true))
        assertEquals("PARTIAL", failure.taskOutcome)
        assertEquals("RECONCILIATION_REQUIRED", failure.errorCode)
        assertEquals(JsonPrimitive(true), failure.failureDetails?.get("partial_output_preserved"))
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("request_replay_allowed"))
    }

    @Test fun compactedObservedDebtStillBlocksReplayableReadAndPreservesPartialOutput() {
        val result = AgentToolResult("retained", ToolResultContent.Text("Retained source"), false)
        val debt = ObservedExecutionOutcome(
            effect = ToolOperationEffect.READ_ONLY,
            recovery = ObservedExecutionOutcome.Recovery.RECONCILE,
            unresolvedOperations = 1
        )
        val compacted = result.copy(executionReceipt = buildJsonObject { put(ObservedExecutionOutcome.FIELD, debt.toJson()) })
        assertTrue(ToolReconciliationEvidence.requiresReconciliation(compacted, replayableRead = true))
        val settled = result.copy(
            executionReceipt = buildJsonObject {
                put(ObservedExecutionOutcome.FIELD, debt.copy(recovery = ObservedExecutionOutcome.Recovery.NONE, unresolvedOperations = 0).toJson())
            }
        )
        assertFalse(ToolReconciliationEvidence.requiresReconciliation(settled, replayableRead = true))
    }

    @Test fun settledReadAndUnqualifiedReadTransportFailureDoNotAcquireReconciliationDebt() {
        val settled = AgentToolResult("settled", ToolResultContent.Text("Observed source"), false)
        assertFalse(ToolReconciliationEvidence.requiresReconciliation(settled, replayableRead = true))
        assertNull(ToolReconciliationEvidence.completionFailure(false, emptyList(), transportComplete = true, answerPresent = true))
        val transport = ToolResultEnvelope.error("read", "DISPATCH_OUTCOME_UNKNOWN", "response unavailable", dispatched = true)
        assertFalse(ToolReconciliationEvidence.requiresReconciliation(transport, replayableRead = true))
        assertTrue(ToolReconciliationEvidence.requiresReconciliation(transport, replayableRead = false))
        val olderDebt = settled.copy(executionReceipt = buildJsonObject { put("reconciliation_original_code", "TOOL_OUTCOME_UNKNOWN") })
        assertTrue(ToolReconciliationEvidence.requiresReconciliation(olderDebt, replayableRead = true))
    }

    @Test fun provenReadTransportFailureDoesNotCreateMutationDebtOnRestore() {
        val transport = ToolResultEnvelope.error("read", "DISPATCH_OUTCOME_UNKNOWN", "response unavailable", dispatched = true)
        val read = ObservedExecutionOutcome.attach(transport, ToolOperationEffect.READ_ONLY)
        assertFalse(ToolReconciliationEvidence.requiresReconciliation(read, replayableRead = true))
        assertFalse(ToolReconciliationEvidence.requiresRetainedReconciliation(read))
        val mutation = ObservedExecutionOutcome.attach(transport, ToolOperationEffect.MUTATION)
        assertTrue(ToolReconciliationEvidence.requiresRetainedReconciliation(mutation))
        val explicit = ObservedExecutionOutcome.attach(
            transport.copy(executionReceipt = buildJsonObject { put("requires_reconciliation", true) }),
            ToolOperationEffect.READ_ONLY
        )
        assertTrue(ToolReconciliationEvidence.requiresRetainedReconciliation(explicit))
    }

    @Test fun savedReadFailuresDoNotBecomeUnresolvedWritesWhenTheirToolsAreUnavailable() {
        fun exchange(id: String, effect: ToolOperationEffect): AgentToolExchange {
            val call = ProviderEvent.ToolCall(id, "tool-$id", arguments)
            val transport = ToolResultEnvelope.error(id, "DISPATCH_OUTCOME_UNKNOWN", "response unavailable", dispatched = true)
            return AgentToolExchange(listOf(call), listOf(ObservedExecutionOutcome.attach(transport, effect)))
        }
        val saved = ToolBatchRecoverySnapshot(
            pending = emptyList(),
            dispatchedCount = 2,
            pendingDispatchedIds = emptySet(),
            pendingRetainedIds = emptySet(),
            loadMillis = 0,
            objectiveMillis = null,
            objectiveStatus = "NOT_CONFIGURED",
            completedExchanges = listOf(exchange("first", ToolOperationEffect.READ_ONLY)),
            pendingCompletedExchange = exchange("second", ToolOperationEffect.READ_ONLY)
        )
        assertTrue(ToolReconciliationEvidence.retainedObservations(saved) { false }.isEmpty())
        val write = exchange("write", ToolOperationEffect.MUTATION)
        val mixed = saved.copy(pendingCompletedExchange = write)
        for (availableRead in listOf(false, true)) {
            val evidence = ToolReconciliationEvidence.retainedObservations(mixed) { availableRead }.values.single()
            assertTrue(ToolReconciliationEvidence.matchesOriginal(evidence, "write", "tool-write", arguments))
            assertFalse(ToolReconciliationEvidence.blocked("repeat", evidence).dispatched)
        }
    }

    @Test fun refusalForMultipleUnknownOperationsPreservesTheOriginalCountAndNoReplayDecision() {
        val summary = ToolReconciliationEvidence.summary(listOf(original("first"), original("second")))
        val blocked = ToolReconciliationEvidence.blocked("repeat", summary)
        val retained = ToolReconciliationEvidence.observation(ProviderEvent.ToolCall("repeat", "aggregate", arguments), blocked)
        assertEquals(summary, retained)
        val failure = requireNotNull(ToolReconciliationEvidence.completionFailure(true, listOf(retained), true, true))
        assertTrue(failure.message.contains("2 tracked"))
        val details = requireNotNull(failure.failureDetails)
        assertEquals(JsonPrimitive("RECONCILIATION_REQUIRED"), details["recovery_observation"])
        assertEquals(JsonPrimitive(1), details["reconciliation_tracked_signature_count"])
        assertEquals(JsonPrimitive(2), details["reconciliation_tracked_operation_count"])
        assertEquals(JsonPrimitive(false), details["request_replay_allowed"])
        assertEquals(JsonPrimitive(false), details["resume_allowed"])
        assertFalse(blocked.dispatched)
    }

    @Test fun wrappingAProvenFailedReadCannotManufactureAnUnsettledWrite() {
        val failed = ToolResultEnvelope.error("read", "TIMEOUT_OUTCOME_UNKNOWN", "no response", dispatched = true)
        val observed = ObservedExecutionOutcome.attach(failed, ToolOperationEffect.READ_ONLY)
        val wrapped = observed.copy(errorCode = "RECONCILIATION_REQUIRED")
        val bound = ToolFailureMetadata.receipt(wrapped, "read_url", replaySafe = true)
        val recorded = ObservedExecutionOutcome.attach(bound, ToolOperationEffect.READ_ONLY)
        assertTrue(recorded.isError)
        assertEquals("TIMEOUT_OUTCOME_UNKNOWN", recorded.errorCode)
        assertEquals("FAILED", ToolResultEnvelope.executionState(recorded))
        assertFalse(ToolReconciliationEvidence.requiresRetainedReconciliation(recorded))
        assertFalse(ToolReconciliationEvidence.requiresReconciliation(recorded, replayableRead = true))
        assertFalse(ToolFailureMetadata.retryable(recorded))

        for (extra in listOf(
            buildJsonObject { put("requires_reconciliation", true) },
            buildJsonObject { put("mutation_requests", 1) },
            buildJsonObject { put("call_id", "different") },
            buildJsonObject { put("cause_code", "GATEWAY_OUTCOME_UNKNOWN") }
        )) {
            val conflict = wrapped.copy(executionReceipt = JsonObject(wrapped.executionReceipt.orEmpty() + extra))
            val receipt = ToolFailureMetadata.receipt(conflict, "read_url", replaySafe = true)
            assertEquals("RECONCILIATION_REQUIRED", receipt.errorCode)
            assertTrue(ToolReconciliationEvidence.requiresRetainedReconciliation(receipt))
        }
    }

    @Test fun conflictingReceiptCannotSettleAnotherReadBeforeOrAfterWrapping() {
        val failed = ToolResultEnvelope.error("read", "TIMEOUT_OUTCOME_UNKNOWN", "timeout", dispatched = true)
        val observed = ObservedExecutionOutcome.attach(failed, ToolOperationEffect.READ_ONLY)
        for (code in listOf(failed.errorCode, "RECONCILIATION_REQUIRED")) {
            for (conflict in listOf(
                buildJsonObject { put("callId", "other") },
                buildJsonObject { put("call_id", "other") },
                buildJsonObject { put("reconciliation_tracked_operation_count", 1) },
                buildJsonObject { put("causal_failure_code", "REMOTE_OUTCOME_UNKNOWN") }
            )) {
                val result = observed.copy(errorCode = code, executionReceipt = JsonObject(observed.executionReceipt.orEmpty() + conflict))
                assertTrue(ToolReconciliationEvidence.requiresRetainedReconciliation(result))
                assertTrue(ToolReconciliationEvidence.requiresRestoredReconciliation(result, replayableRead = true))
                val rebound = ToolFailureMetadata.receipt(result, "read_url", replaySafe = true)
                assertTrue(ToolReconciliationEvidence.requiresRetainedReconciliation(rebound))
                assertFalse(ToolFailureMetadata.retryable(rebound))
            }
        }
    }

    @Test fun restoredTransportReceiptMustBelongToTheSameToolBeforeSettling() {
        val call = ProviderEvent.ToolCall("read", "github_read__selected", arguments)
        val failed = ToolResultEnvelope.error(call.callId, "TIMEOUT_OUTCOME_UNKNOWN", "no response", dispatched = true)
        val observed = ObservedExecutionOutcome.attach(failed, ToolOperationEffect.READ_ONLY)
        for (code in listOf(failed.errorCode, "RECONCILIATION_REQUIRED")) {
            val receipt = JsonObject(observed.executionReceipt.orEmpty() + ("tool" to JsonPrimitive("github_read__other")))
            val result = observed.copy(errorCode = code, executionReceipt = receipt)
            for (available in listOf(true, false)) {
                assertFalse(ToolReconciliationEvidence.requiresRestoredReconciliation(result, available, "github_read__other"))
                assertTrue(ToolReconciliationEvidence.requiresRestoredReconciliation(result, available, call.name))
            }
            val evidence = ToolReconciliationEvidence.observation(call, result)
            assertTrue(ToolReconciliationEvidence.matchesOriginal(evidence, call.callId, call.name, arguments))
            assertNull(evidence["reconciliation_original_dispatched"])
            assertFalse(ToolReconciliationEvidence.blocked("duplicate", evidence).dispatched)
        }
    }

    @Test fun readApprovalCannotOverrideAnUnmatchedReceiptOrMutationDebt() {
        for (code in ToolResultEnvelope.unknownOutcomeCodes) {
            val failed = ToolResultEnvelope.error("read", code, "result unavailable", dispatched = true)
            val read = ObservedExecutionOutcome.attach(failed, ToolOperationEffect.READ_ONLY)
            val bound = ToolFailureMetadata.receipt(read, "read_source")
            val unknown = !ObservedExecutionOutcome.isReadTransportCode(code)
            assertEquals(code, unknown, ToolReconciliationEvidence.requiresReconciliation(read, replayableRead = true))
            assertEquals(code, unknown, ToolReconciliationEvidence.requiresRetainedReconciliation(bound))
            for (extra in listOf(
                buildJsonObject { put("mutation_requests", 1) },
                buildJsonObject { put("state", "UNKNOWN_OUTCOME") },
                buildJsonObject { put("cause_code", "REMOTE_OUTCOME_UNKNOWN") },
                buildJsonObject { put("requires_reconciliation", "false") },
                buildJsonObject { put("reconciliation_original_code", "RECONCILIATION_REQUIRED") }
            )) {
                val conflict = read.copy(executionReceipt = JsonObject(read.executionReceipt.orEmpty() + extra))
                assertTrue(code, ToolReconciliationEvidence.requiresRetainedReconciliation(conflict))
            }
        }
    }
}
