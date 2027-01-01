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
    @Test fun completedAdvisorsReachTheFirstPrimaryRoundAndAreReused() = runTest {
        val started = CompletableDeferred<Unit>()
        var advisors = 0
        var primaryCalls = 0
        var brief = ""
        var readyBrief = ""
        var usedCharacters = 0
        var contributors = emptyMap<UltraAdvisoryTeam.Role, String>()
        val primary = session {
            error("The original primary should not dispatch when a brief is available")
        }
        val wrapped = UltraConcurrentSession(
            primary,
            "Is Orion Example dead?",
            { role, cap ->
                assertEquals(2_048, cap)
                if (++advisors == 2) started.complete(Unit)
                started.await()
                session {
                    emit(ProviderEvent.TextDelta("check"))
                    emit(ProviderEvent.Usage(inputTokens = 32, outputTokens = 2, invocationId = role.name))
                    emit(ProviderEvent.Completed)
                }
            },
            { instruction ->
                brief = instruction
                session {
                    primaryCalls++
                    emit(ProviderEvent.TextDelta("answer"))
                    emit(ProviderEvent.Completed)
                }
            },
            onBriefReady = { readyBrief = it },
            onBriefUsed = { usedCharacters = it },
            onContributors = { contributors = it },
            followUp = { assertEquals(listOf("check"), it.toList()) },
            roles = UltraAdvisoryTeam.Role.entries + UltraAdvisoryTeam.Role.APPROACH
        )
        val events = wrapped.streamRound(emptyList(), emptyList()).toList()
        assertEquals(ProviderEvent.Completed, events.last())
        assertTrue(events.first() is ProviderEvent.TextDelta)
        assertTrue(brief.contains("APPROACH"))
        assertTrue(brief.contains("CHALLENGE"))
        assertEquals(1, Regex("\"check\"").findAll(brief).count())
        assertEquals(brief, readyBrief)
        assertEquals(brief.length, usedCharacters)
        assertEquals(UltraAdvisoryTeam.Role.entries.associateWith { it.name }, contributors)
        wrapped.streamRound(emptyList(), emptyList()).collect {}
        assertEquals(2, advisors)
        assertEquals(2, primaryCalls)
    }

    @Test fun unavailableFollowUpPreservesTheBriefAndDoesNotRestartAdvisors() = runTest {
        var searches = 0
        val wrapped = UltraConcurrentSession(
            session { error("Expected the prepared writer") },
            "question",
            { _, _ ->
                session {
                    emit(ProviderEvent.TextDelta("check dates"))
                    emit(ProviderEvent.Completed)
                }
            },
            { brief ->
                assertTrue(brief.contains("check dates"))
                session { emit(ProviderEvent.Completed) }
            },
            followUp = {
                searches++
                throw java.io.IOException("offline")
            },
            roles = listOf(UltraAdvisoryTeam.Role.APPROACH)
        )
        repeat(2) {
            assertEquals(ProviderEvent.Completed, wrapped.streamRound(emptyList(), emptyList()).toList().single())
        }
        assertEquals(1, searches)
    }

    @Test fun advisorNotesReachTheFollowUpSearchBeforeTheWriterStarts() = runTest {
        val order = mutableListOf<String>()
        val wrapped = UltraConcurrentSession(
            session { error("The advisors should supply a brief") },
            "question",
            { role, _ ->
                session {
                    emit(ProviderEvent.TextDelta("MISSING: ${role.name}"))
                    emit(ProviderEvent.Completed)
                }
            },
            {
                order += "writer"
                session {
                    emit(ProviderEvent.TextDelta("answer"))
                    emit(ProviderEvent.Completed)
                }
            },
            followUp = { notes ->
                assertEquals(2, notes.size)
                order += "search"
            },
            roles = UltraAdvisoryTeam.Role.entries
        )
        wrapped.streamRound(emptyList(), emptyList()).collect {}
        wrapped.streamRound(emptyList(), emptyList()).collect {}
        assertEquals(listOf("search", "writer"), order)
    }

    @Test fun slowAdvisorsDoNotPreventPrimaryAndCompletedSiblingIsRetained() = runTest {
        var brief = ""
        val wrapped = UltraConcurrentSession(
            session { error("A completed sibling should supply a brief") },
            "question",
            { role, _ ->
                if (role == UltraAdvisoryTeam.Role.CHALLENGE) awaitCancellation()
                session {
                    emit(ProviderEvent.TextDelta("useful approach"))
                    emit(ProviderEvent.Completed)
                }
            },
            { instruction ->
                brief = instruction
                session {
                    emit(ProviderEvent.TextDelta("answer"))
                    emit(ProviderEvent.Completed)
                }
            },
            roles = UltraAdvisoryTeam.Role.entries
        )
        assertEquals(ProviderEvent.Completed, wrapped.streamRound(emptyList(), emptyList()).toList().last())
        assertTrue(brief.contains("APPROACH"))
        assertFalse(brief.contains("CHALLENGE"))
    }

    @Test fun finishedAdvisorDoesNotWaitOutASlowSibling() = runTest {
        val outcomes = mutableMapOf<UltraAdvisoryTeam.Role, String>()
        var startedAt = -1L
        val wrapped = UltraConcurrentSession(
            session { error("The finished advisor should supply a brief") },
            "question",
            { role, _ ->
                session {
                    kotlinx.coroutines.delay(if (role == UltraAdvisoryTeam.Role.APPROACH) 500L else 5_500L)
                    emit(ProviderEvent.TextDelta("brief"))
                    emit(ProviderEvent.Completed)
                }
            },
            {
                session {
                    startedAt = testScheduler.currentTime
                    emit(ProviderEvent.TextDelta("answer"))
                    emit(ProviderEvent.Completed)
                }
            },
            report = { role, outcome, _, _, _ -> outcomes[role] = outcome },
            roles = UltraAdvisoryTeam.Role.entries
        )
        wrapped.streamRound(emptyList(), emptyList()).collect {}
        assertEquals(500L + UltraConcurrentSession.siblingGraceMillis("question".length), startedAt)
        assertEquals("completed", outcomes[UltraAdvisoryTeam.Role.APPROACH])
        assertEquals("cancelled", outcomes[UltraAdvisoryTeam.Role.CHALLENGE])
    }

    @Test fun researchWaitsForDistinctContributorsWithinTheirSharedDeadline() = runTest {
        var brief = ""
        var communityOutcome = ""
        val outcomes = mutableMapOf<UltraAdvisoryTeam.Role, String>()
        val wrapped = UltraConcurrentSession(
            session { error("Research advisors should supply a brief") },
            "Research the public career of Orion Example",
            { role, _ ->
                session {
                    kotlinx.coroutines.delay(if (role == UltraAdvisoryTeam.Role.APPROACH) 500L else 5_500L)
                    emit(ProviderEvent.TextDelta("Distinct finding from ${role.name}"))
                    emit(ProviderEvent.Completed)
                }
            },
            {
                brief = it
                session { emit(ProviderEvent.Completed) }
            },
            report = { role, outcome, _, _, _ -> outcomes[role] = outcome },
            roles = UltraAdvisoryTeam.Role.entries,
            communityReviewer = {
                session {
                    kotlinx.coroutines.delay(7_000L)
                    emit(ProviderEvent.TextDelta("Attributed community reaction"))
                    emit(ProviderEvent.Completed)
                }
            },
            reportCommunity = { outcome, _, _, _ -> communityOutcome = outcome }
        )
        assertEquals(ProviderEvent.Completed, wrapped.streamRound(emptyList(), emptyList()).toList().last())
        assertTrue(brief.contains("Distinct finding from APPROACH"))
        assertTrue(brief.contains("Distinct finding from CHALLENGE"))
        assertTrue(brief.contains("Attributed community reaction"))
        assertEquals("completed", communityOutcome)
        assertEquals(UltraAdvisoryTeam.Role.entries.associateWith { "completed" }, outcomes)
        assertEquals(7_000L, testScheduler.currentTime)
    }

    @Test fun duplicateSpecialistNotesReachTheWriterAndFollowUpOnlyOnce() = runTest {
        var brief = ""
        var requested = emptyList<String>()
        val same = "Supported finding [S1]"
        fun note() = session {
            emit(ProviderEvent.TextDelta(same))
            emit(ProviderEvent.Completed)
        }
        val wrapped = UltraConcurrentSession(
            session { error("The shared brief should be used") },
            "Research the latest published findings",
            openAdvisor = { _, _ -> note() },
            continueWith = {
                brief = it
                session {
                    emit(ProviderEvent.TextDelta("answer"))
                    emit(ProviderEvent.Completed)
                }
            },
            roles = listOf(UltraAdvisoryTeam.Role.APPROACH),
            specialists = linkedMapOf("history" to { note() }, "investigation" to { note() }),
            communityReviewer = { note() },
            followUp = { requested = it.toList() }
        )
        wrapped.streamRound(emptyList(), emptyList()).toList()
        assertEquals(listOf(same), requested)
        assertTrue(brief.contains("APPROACH + COMMUNITY + history + investigation:"))
        assertEquals(1, Regex("Supported finding \\[S1\\]").findAll(brief).count())
    }

    @Test fun communityOnlyReviewReceivesTheSameDeadlineAndReportsItsOutcome() = runTest {
        var brief = ""
        var outcome = ""
        var requested = emptyList<String>()
        val wrapped = UltraConcurrentSession(
            session { error("The community brief should be used") },
            "What do people think?",
            { _, _ -> error("No other advisor is assigned") },
            {
                brief = it
                session { emit(ProviderEvent.Completed) }
            },
            roles = emptyList(),
            communityReviewer = {
                session {
                    kotlinx.coroutines.delay(4_000L)
                    emit(ProviderEvent.TextDelta("Attributed community reaction"))
                    emit(ProviderEvent.Completed)
                }
            },
            followUp = { requested = it.toList() },
            reportCommunity = { status, _, _, _ -> outcome = status }
        )
        assertEquals(ProviderEvent.Completed, wrapped.streamRound(emptyList(), emptyList()).toList().last())
        assertTrue(brief.contains("Attributed community reaction"))
        assertEquals("completed", outcome)
        assertEquals(listOf("Attributed community reaction"), requested)
    }

    @Test fun aUsefulAdvisorAfterSixSecondsIsNotDiscarded() = runTest {
        var brief = ""
        val wrapped = UltraConcurrentSession(
            session { error("The completed advisor should supply a brief") },
            "Is Orion Example dead?",
            { _, _ ->
                session {
                    kotlinx.coroutines.delay(7_000L)
                    emit(ProviderEvent.TextDelta("verified source to check"))
                    emit(ProviderEvent.Completed)
                }
            },
            {
                brief = it
                session { emit(ProviderEvent.Completed) }
            },
            roles = listOf(UltraAdvisoryTeam.Role.APPROACH)
        )
        assertEquals(ProviderEvent.Completed, wrapped.streamRound(emptyList(), emptyList()).toList().last())
        assertTrue(brief.contains("verified source to check"))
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
        assertTrue(events.first() is ProviderEvent.TextDelta)
    }

    @Test fun urgentMaternityGuidanceIsImmediateAndScoped() {
        assertTrue(SafetyCriticalIntent.urgentGuidance("40 weeks and 3 days pregnant with severe pain")!!.contains("maternity unit immediately"))
        assertEquals(null, SafetyCriticalIntent.urgentGuidance("Write a fictional story about pregnancy and severe pain"))
    }

    @Test fun anEasyRequestStartsTheWriterWithoutAnyHelper() = runTest {
        val wrapped = UltraConcurrentSession(
            session {
                emit(ProviderEvent.TextDelta("answer"))
                emit(ProviderEvent.Completed)
            },
            "Tell me about otters",
            { _, _ -> error("No helper is needed") },
            { error("There is no brief") },
            followUp = { error("There is nothing to follow up") },
            roles = UltraAdvisoryTeam.rolesFor("Tell me about otters", hasEvidence = false)
        )
        assertEquals(ProviderEvent.Completed, wrapped.streamRound(emptyList(), emptyList()).toList().last())
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test fun ultraChecksTheSameWorkAsProButOnlyWhereTheDraftCanBeCorrectedInPlace() {
        fun policy(task: String, replaceable: Boolean) = IntelligenceExecutionPolicy.accept(
            task, IntelligenceEffort.ULTRA, IntelligenceExecutionOwner.ORDINARY, "route", 20, 4096, 4, 1000, parallelUltra = true, replaceableDraft = replaceable
        )
        for (task in listOf("Implement bounded retry handling", "Compare the research sources and explain the tradeoffs", "Explain why the proof fails and derive the correct result")) {
            val accepted = policy(task, replaceable = true)
            assertTrue(task, accepted.reviewPasses > 0)
            assertFalse(task, accepted.planningEnabled)
            assertTrue(task, "ULTRA_STREAM_CHECKED" in accepted.limitReasons)
            assertEquals(accepted.receipt(), IntelligenceExecutionPolicy.restore(accepted.receipt()).receipt())
        }
        // Without a replaceable draft a check would hold the answer back, so ordinary work streams.
        assertEquals(0, policy("Implement bounded retry handling", replaceable = false).reviewPasses)
        // A birthday message has nothing to verify.
        assertEquals(0, policy("Write a friendly birthday message for Sam", replaceable = true).reviewPasses)
    }

    @Test fun parallelPolicyChecksResearchWithoutSequentialPlanning() {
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
        assertTrue(policy.reviewPasses > 0)
        assertTrue("ULTRA_PARALLEL" in IntelligenceExecutionPolicy.restore(policy.receipt()).limitReasons)
        fun buffered(task: String) = IntelligenceExecutionPolicy.shouldBufferAnswer(
            task,
            IntelligenceEffort.ULTRA,
            IntelligenceExecutionOwner.ORDINARY,
            4096,
            4,
            parallelUltra = true
        )
        // A checked research answer is shown once, after its check. Everything else still streams.
        assertTrue(buffered("Compare the research sources and explain the tradeoffs"))
        assertFalse(buffered("Implement bounded retry handling"))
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
