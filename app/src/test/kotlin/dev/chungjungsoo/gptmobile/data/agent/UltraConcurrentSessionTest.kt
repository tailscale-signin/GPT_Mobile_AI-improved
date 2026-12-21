package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UltraConcurrentSessionTest {
    @Test fun primaryStreamsWhileAdvisorsRunAndUsesBriefOnNextRound() = runTest {
        val started = CompletableDeferred<Unit>()
        var advisors = 0
        var brief = ""
        var readyBrief = ""
        val primary = session {
            emit(ProviderEvent.TextDelta("first"))
            started.await()
            emit(ProviderEvent.Completed)
        }
        val wrapped = UltraConcurrentSession(
            primary,
            "question",
            { _, cap ->
                assertEquals(2_048, cap)
                if (++advisors == 2) started.complete(Unit)
                session {
                    emit(ProviderEvent.TextDelta("check"))
                    emit(ProviderEvent.Completed)
                }
            },
            { instruction ->
                brief = instruction
                session {
                    emit(ProviderEvent.TextDelta("next"))
                    emit(ProviderEvent.Completed)
                }
            },
            onBriefReady = { readyBrief = it }
        )
        val events = wrapped.streamRound(emptyList(), emptyList()).toList()
        assertEquals(ProviderEvent.Completed, events.last())
        assertTrue(events.first() is ProviderEvent.TextDelta)
        wrapped.streamRound(emptyList(), emptyList()).collect {}
        assertTrue(brief.contains("APPROACH"))
        assertTrue(brief.contains("CHALLENGE"))
        assertEquals(brief, readyBrief)
        assertEquals(2, advisors)
    }

    @Test fun missingTerminalFailsAndSlowAdvisorsDoNotBlock() = runTest {
        val wrapped = UltraConcurrentSession(
            session { emit(ProviderEvent.TextDelta("retained")) },
            "question",
            { _, _ -> session { awaitCancellation() } },
            { error("No brief should be used") }
        )
        val events = wrapped.streamRound(emptyList(), emptyList()).toList()
        assertTrue(events.last() is ProviderEvent.Failed)
        assertFalse(events.any { it == ProviderEvent.Completed })
    }

    @Test fun urgentMaternityGuidanceIsImmediateAndScoped() {
        assertTrue(SafetyCriticalIntent.urgentGuidance("40 weeks and 3 days pregnant with severe pain")!!.contains("maternity unit immediately"))
        assertEquals(null, SafetyCriticalIntent.urgentGuidance("Write a fictional story about pregnancy and severe pain"))
        assertEquals(4_096, UltraAdvisoryTeam.outputTokens(2_001))
    }

    @Test fun parallelPolicyDoesNotScheduleSequentialPlanningOrReviews() {
        val policy = IntelligenceExecutionPolicy.accept(
            "Compare the research sources and explain the tradeoffs",
            IntelligenceEffort.ULTRA,
            IntelligenceExecutionOwner.ORDINARY,
            "route",
            20,
            4096,
            4,
            1000,
            parallelUltra = true
        )
        assertFalse(policy.planningEnabled)
        assertEquals(0, policy.reviewPasses)
        assertTrue("ULTRA_PARALLEL" in IntelligenceExecutionPolicy.restore(policy.receipt()).limitReasons)
        assertFalse(
            IntelligenceExecutionPolicy.shouldBufferAnswer(
                "Compare the research sources",
                IntelligenceEffort.ULTRA,
                IntelligenceExecutionOwner.ORDINARY,
                4096,
                4,
                parallelUltra = true
            )
        )
    }

    @Test fun provenReadCanSettleGenericLabelWhileMutationDebtRemains() {
        val read = ObservedExecutionOutcome(
            effect = ToolOperationEffect.READ_ONLY,
            recovery = ObservedExecutionOutcome.Recovery.BLOCKED,
            originalCode = "TIMEOUT_OUTCOME_UNKNOWN",
            unresolvedOperations = 0
        )
        val receipt = buildJsonObject { put(ObservedExecutionOutcome.FIELD, read.toJson()) }
        val result = ToolResultEnvelope.error("read", "RECONCILIATION_REQUIRED", "Unavailable", dispatched = true)
            .copy(executionReceipt = receipt)
        assertFalse(ToolReconciliationEvidence.requiresReconciliation(result))
        assertFalse(ToolReconciliationEvidence.requiresRetainedReconciliation(result))
        val debt = kotlinx.serialization.json.JsonObject(receipt + ("requires_reconciliation" to JsonPrimitive(true)))
        assertTrue(ToolReconciliationEvidence.requiresReconciliation(result.copy(executionReceipt = debt)))
        val unknown = buildJsonObject {
            put(ObservedExecutionOutcome.FIELD, read.copy(effect = ToolOperationEffect.UNKNOWN).toJson())
        }
        assertTrue(ToolReconciliationEvidence.requiresReconciliation(result.copy(executionReceipt = unknown)))
    }

    private fun session(block: suspend kotlinx.coroutines.flow.FlowCollector<ProviderEvent>.() -> Unit) = object : AgentProviderSession {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow { block() }
    }
}
