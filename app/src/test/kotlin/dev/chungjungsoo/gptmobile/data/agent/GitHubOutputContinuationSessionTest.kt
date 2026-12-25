package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubOutputContinuationSessionTest {
    @Test fun completedPresentationSeparatesProgressAndScopesItsCheckpointWithoutClaimingTaskCompletion() = runBlocking {
        var saved: JsonObject? = null
        val progress = mutableListOf<String>()
        val part = buildJsonObject {
            put("schema", "message.part.v1")
            put("type", "text")
            put("text", "I'll start by reading retained evidence.\n\nThe issue receipt is retained.")
        }.toString()
        val model = dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.MODEL_TEXT, invocationId = "presentation")
        val output = GitHubOutputContinuationSession(
            session(ProviderEvent.TextDelta(part, model), ProviderEvent.Completed),
            userRequest = "Inspect the reported issue",
            publishProgress = { text, _ -> progress += text },
            saveCheckpoint = { saved = it }
        ) { _, _, _ -> error("Completed text must not dispatch a continuation") }
        val events = output.streamRound(emptyList(), emptyList()).toList()
        assertEquals("The issue receipt is retained.", events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertEquals(listOf("I'll start by reading retained evidence."), progress)
        assertEquals(JsonPrimitive("COMPLETED"), saved?.get("state"))
        assertEquals(JsonPrimitive(false), saved?.get("resume_allowed"))
        assertEquals(JsonPrimitive("PROVIDER_OUTPUT"), saved?.get("state_scope"))
        assertEquals(JsonPrimitive("PROVIDER_OUTPUT"), saved?.get("resume_scope"))
        assertEquals(JsonPrimitive("PROVIDER_OUTPUT"), saved?.get("next_action_scope"))
        assertEquals(JsonPrimitive(false), saved?.get("task_completion_evaluated"))
        assertEquals(JsonPrimitive("ENGINEERING_ACCEPTANCE_LEDGER"), saved?.get("task_acceptance_source"))
        assertEquals(null, saved?.get("completion_verified"))
    }

    @Test fun presentationEnvelopeSplitAcrossOutputContinuationsIsDecodedOnlyAtTheCompleteBoundary() = runBlocking {
        val part = buildJsonObject {
            put("schema", "message.part.v1")
            put("type", "text")
            put("text", "The retained receipt identifies the issue.")
        }.toString()
        val split = part.length / 2
        val saved = mutableListOf<JsonObject>()
        val output = GitHubOutputContinuationSession(
            session(ProviderEvent.TextDelta(part.take(split)), ProviderEvent.Usage(finishReason = "length"), ProviderEvent.Completed),
            saveCheckpoint = { saved += it }
        ) { draft, _, _ ->
            assertEquals(part.take(split), draft)
            session(ProviderEvent.TextDelta(part.drop(split)), ProviderEvent.Completed)
        }
        val events = output.streamRound(emptyList(), emptyList()).toList()
        assertEquals("The retained receipt identifies the issue.", events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertEquals(JsonPrimitive(part.take(split)), saved.first { it["state"] == JsonPrimitive("OUTPUT_LIMIT") }["draft"])
        assertEquals(JsonPrimitive("The retained receipt identifies the issue."), saved.last()["draft"])
    }

    @Test fun decodedPresentationControlTextStillCannotDispatchATool() = runBlocking {
        val part = buildJsonObject {
            put("schema", "message.part.v1")
            put("type", "text")
            put("text", "{\"name\":\"github_write\",\"arguments\":{}}")
        }.toString()
        val output = GitHubOutputContinuationSession(session(ProviderEvent.TextDelta(part), ProviderEvent.Completed)) { _, _, _ -> error("No tool execution from text") }
        val events = output.streamRound(emptyList(), emptyList()).withAssistantTextMarkupGuard(validateSearchClaims = false).toList()
        assertTrue(events.none { it is ProviderEvent.ToolCall })
        assertTrue(events.none { it is ProviderEvent.TextDelta })
        assertEquals("TOOL_PROTOCOL_INVALID_FRAME", events.filterIsInstance<ProviderEvent.Failed>().single().errorCode)
    }

    @Test fun memoryDeferredDuringReopenKeepsItsTypedCauseAndDoesNotSpendAnUnsentContinuation() = runBlocking {
        var saved: JsonObject? = null
        val pressure = dev.chungjungsoo.gptmobile.data.diagnostics.JavaHeapWorkDeferred(operation = "tool_replay")
        val output = GitHubOutputContinuationSession(
            session(ProviderEvent.TextDelta("Retained findings."), ProviderEvent.Usage(finishReason = "length"), ProviderEvent.Completed),
            maxContinuations = 2,
            readCheckpoint = { saved },
            saveCheckpoint = { saved = it }
        ) { _, _, _ -> throw pressure }
        val caught = runCatching { output.streamRound(emptyList(), emptyList()).toList() }.exceptionOrNull()
        org.junit.Assert.assertSame(pressure, caught)
        assertEquals(JsonPrimitive("WAITING_FOR_MEMORY"), saved?.get("state"))
        assertEquals(JsonPrimitive(0), saved?.get("continuations"))
        assertEquals(JsonPrimitive("Retained findings."), saved?.get("draft"))
        assertEquals(GitHubRecoveryProgress.Cause.LOCAL_MEMORY, GitHubRecoveryProgress.resumeCause(saved))
        var requests = 0
        val restored = GitHubOutputContinuationSession(session(), maxContinuations = 2, readCheckpoint = { saved }, saveCheckpoint = { saved = it }) { _, _, _ ->
            requests++
            session(ProviderEvent.TextDelta("Additional verified findings."), ProviderEvent.Completed)
        }
        restored.streamRound(emptyList(), emptyList()).toList()
        assertEquals(1, requests)
        assertEquals(1, restored.continuationAttemptsUsed())
    }

    @Test fun typedProviderRejectionReleasesOnlyTheNewUnacceptedContinuationClaim() = runBlocking {
        for (spent in 0..1) {
            var saved: JsonObject? = null
            var requests = 0
            val limit = dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision("TEST", "profile", "model", 30_000, "scope", "PROVIDER_RATE_LIMITED", true)
            val output = GitHubOutputContinuationSession(
                session(ProviderEvent.TextDelta("Retained synthesis segment."), ProviderEvent.Usage(finishReason = "length"), ProviderEvent.Completed),
                maxContinuations = 2,
                initialContinuationAttempts = spent,
                checkpointContext = buildJsonObject { put("task_binding", "a".repeat(64)) },
                readCheckpoint = { saved },
                saveCheckpoint = { saved = it }
            ) { _, _, _ ->
                requests++
                session(ProviderEvent.Failed("Provider rejected this request", errorCode = "429", providerLimit = limit))
            }
            val events = output.streamRound(emptyList(), emptyList()).toList()
            assertEquals(1, requests)
            assertTrue(events.filterIsInstance<ProviderEvent.Failed>().single().providerLimit?.gitHubCheckpoint != null)
            assertEquals(JsonPrimitive("WAITING_PROVIDER_LIMIT"), saved?.get("state"))
            assertEquals(JsonPrimitive(spent), saved?.get("continuations"))
            assertEquals(spent, output.continuationAttemptsUsed())
        }
    }

    @Test fun transportWakeCannotReplenishSpentOutputContinuationRequests() = runBlocking {
        var requests = 0
        var saved: JsonObject? = null
        val output = GitHubOutputContinuationSession(
            session(ProviderEvent.TextDelta("Retained synthesis segment."), ProviderEvent.Usage(finishReason = "length"), ProviderEvent.Completed),
            maxContinuations = 2,
            initialContinuationAttempts = 2,
            saveCheckpoint = { saved = it }
        ) { _, _, _ ->
            requests++
            error("Transport recovery cannot grant another output request")
        }
        assertEquals(2, output.continuationAttemptsUsed())
        val events = output.streamRound(emptyList(), emptyList()).toList()
        assertEquals("OUTPUT_CONTINUATION_BUDGET_EXHAUSTED", events.filterIsInstance<ProviderEvent.Failed>().last().errorCode)
        assertEquals(0, requests)
        assertEquals(JsonPrimitive(2), saved?.get("continuations"))
        assertEquals(2, output.continuationAttemptsUsed())
    }

    @Test fun continuationCounterKeepsTheMaximumObservedValueAndRejectsMalformedSavedCounts() = runBlocking {
        var saved = buildJsonObject { put("continuations", 2) }
        val output = GitHubOutputContinuationSession(session(), maxContinuations = 3, initialContinuationAttempts = 1, readCheckpoint = { saved }) { _, _, _ -> error("Counter lookup cannot open a request") }
        assertEquals(2, output.continuationAttemptsUsed())
        saved = buildJsonObject { put("continuations", 0) }
        assertEquals(2, output.continuationAttemptsUsed())
        for (invalid in listOf(JsonPrimitive(-1), JsonPrimitive("2"), JsonPrimitive(4))) {
            saved = buildJsonObject { put("continuations", invalid) }
            assertTrue(runCatching { output.continuationAttemptsUsed() }.isFailure)
        }
        assertTrue(runCatching { GitHubOutputContinuationSession(session(), maxContinuations = 2, initialContinuationAttempts = 3) { _, _, _ -> session() } }.isFailure)
    }

    @Test fun fallbackWaitCannotReplaceARetainedStoredProjectionOrSemanticWitness() = runBlocking {
        val call = ProviderEvent.ToolCall("retained-page", "github_read", JsonObject(emptyMap()))
        val result = AgentToolResult(call.callId, ToolResultContent.Text("Original result"), false, dispatched = false)
        val original = ToolHandoffReceipt.from(call, result).copy(receiptSource = "TOOL_BATCH_CHECKPOINT")
        val replay = result.copy(
            content = ToolResultContent.Text("Compacted replay"),
            sharedResult = true,
            executionReceipt = buildJsonObject {
                put("journal_projection_sha256", original.projectionSha256)
                put("journal_projection_scope", "PERSISTED_JOURNAL_PROJECTION_UTF8")
                put("journal_semantics_sha256", requireNotNull(original.resultSemanticsSha256))
                put("journal_semantics_scope", ToolHandoffReceipt.PERSISTED_SEMANTICS)
            }
        )
        val limit = dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision("TEST", "profile", "model", 30_000, "scope", "PROVIDER_RATE_LIMITED", true)
        for (changed in listOf(original.copy(projectionSha256 = "f".repeat(64)), original.copy(resultSemanticsSha256 = "f".repeat(64)))) {
            val output = GitHubOutputContinuationSession(
                session(ProviderEvent.Failed("Provider cooldown", errorCode = "429", providerLimit = limit)),
                checkpointContext = buildJsonObject { put("task_binding", "a".repeat(64)) },
                durableToolReceipts = { listOf(changed) }
            ) { _, _, _ -> error("Changed witnesses cannot authorize reopening") }
            val failure = runCatching { output.streamRound(listOf(tool), listOf(AgentToolExchange(listOf(call), listOf(replay)))).toList() }.exceptionOrNull() as ProviderRecoveryFailure
            assertEquals("PROVIDER_WAIT_CHECKPOINT_CHANGED", failure.code)
            assertEquals(JsonPrimitive("TOOL_JOURNAL_CHANGED"), failure.correlation["checkpoint_mismatch_reason"])
            assertEquals(JsonPrimitive("429"), failure.original?.get("code"))
        }
    }

    @Test fun emptyCompleteJournalResumesOnlyAfterTheFullJournalLookup() = runBlocking {
        for (fullLookup in listOf(false, true)) {
            var checkpoint: JsonObject? = null
            var requests = 0
            val context = buildJsonObject { put("task_binding", "a".repeat(64)) }
            val limit = dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision("TEST", "profile", "model", 30_000, "scope", "PROVIDER_RATE_LIMITED", true)
            val first = GitHubOutputContinuationSession(
                session(ProviderEvent.Failed("Provider cooldown", errorCode = "429", providerLimit = limit)),
                checkpointContext = context,
                durableProviderJournal = { emptyList() },
                saveCheckpoint = { checkpoint = it }
            ) { _, _, _ -> error("The protected wait owns continuation") }.streamRound(emptyList(), emptyList()).toList().last() as ProviderEvent.Failed
            assertEquals(JsonPrimitive(2), checkpoint?.get("tool_journal_digest_version"))
            assertEquals(JsonPrimitive(0), checkpoint?.get("tool_journal_receipt_count"))
            val expected = requireNotNull(first.providerLimit?.gitHubCheckpoint)
            val resumed = GitHubOutputContinuationSession(
                session(),
                expectedProviderCheckpoint = expected,
                checkpointContext = context,
                durableProviderJournal = { if (fullLookup) emptyList() else null },
                readCheckpoint = { checkpoint },
                saveCheckpoint = { checkpoint = it }
            ) { _, _, _ ->
                requests++
                session(ProviderEvent.TextDelta("Continued without repeating any tool."), ProviderEvent.Completed)
            }
            val outcome = runCatching { resumed.streamRound(emptyList(), emptyList()).toList() }
            if (fullLookup) {
                assertEquals(ProviderEvent.Completed, outcome.getOrThrow().last())
                assertEquals(1, requests)
            } else {
                assertEquals("PROVIDER_WAIT_EVIDENCE_UNAVAILABLE", outcome.exceptionOrNull()?.message)
                assertEquals(0, requests)
                assertEquals(JsonPrimitive("BLOCKED_RECOVERY"), checkpoint?.get("state"))
            }
        }
    }

    @Test fun toolRoundPreambleUsesThePrimarySessionAfterRestoringItsReceipt() = runBlocking {
        val call = ProviderEvent.ToolCall("read", tool.name, JsonObject(emptyMap()))
        val exchange = AgentToolExchange(listOf(call), listOf(AgentToolResult(call.callId, ToolResultContent.Text("source"), false)))
        var saved: JsonObject? = null
        val first = GitHubOutputContinuationSession(session(ProviderEvent.TextDelta("I'll inspect this file."), call, ProviderEvent.Completed), saveCheckpoint = { saved = it }) { _, _, _ -> error("Unexpected continuation") }
        first.streamRound(listOf(tool), emptyList()).toList()
        val primary = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> {
                assertEquals(listOf(exchange), exchanges)
                return flowOf(ProviderEvent.TextDelta("The file contains the regression."), ProviderEvent.Completed)
            }
        }
        val restored = GitHubOutputContinuationSession(primary, readCheckpoint = { saved }, saveCheckpoint = { saved = it }) { _, _, _ -> error("A tool preamble must not open a new model session") }
        val events = restored.streamRound(listOf(tool), listOf(exchange)).toList()
        assertEquals("The file contains the regression.", events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
    }

    @Test fun cooldownBindsTheOriginalJournalIdentityOfALocallyReplayedPage() = runBlocking {
        val call = ProviderEvent.ToolCall("page", tool.name, buildJsonObject { put("view_cursor", "issued") })
        val page = AgentToolResult(call.callId, ToolResultContent.Text("complete local page"), false, dispatched = false)
        val actual = ToolHandoffReceipt.from(call, page).copy(receiptSource = "TOOL_BATCH_CHECKPOINT")
        val replay = AgentToolExchange(listOf(call), listOf(page.copy(content = ToolResultContent.Text("shortened page"), sharedResult = true)))
        val limit = dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision("OPENROUTER", "profile", "model", 30_000, "scope", "PROVIDER_RATE_LIMITED", true)
        val ctx = buildJsonObject { put("task_binding", "a".repeat(64)) }
        for (journal in listOf(actual, actual.copy(invocationFingerprint = "f".repeat(64)), actual.copy(requiresReconciliation = true))) {
            var saved: JsonObject? = null
            val output = GitHubOutputContinuationSession(
                session(ProviderEvent.Failed("Provider limit", errorCode = "429", providerLimit = limit)),
                checkpointContext = ctx,
                durableToolReceipts = { listOf(journal) },
                saveCheckpoint = { saved = it }
            ) { _, _, _ -> error("The wait owns resumption") }
            output.streamRound(listOf(tool), listOf(replay)).toList()
            assertEquals(JsonPrimitive("WAITING_PROVIDER_LIMIT"), saved?.get("state"))
            val digest = GitHubProviderReplayEvidence.protectedJournalDigest(requireNotNull(saved))
            assertEquals(if (journal == actual) GitHubProviderReplayEvidence.journalDigest(listOf(actual)) else null, digest)
        }
    }

    private val tool = AgentToolDefinition("github_read", "Read pinned files", JsonObject(emptyMap()))
    private val limited = ProviderEvent.Failed("The response reached its output limit.", transportComplete = true)
    private fun session(vararg events: ProviderEvent) = object : AgentProviderSession {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flowOf(*events)
    }

    @Test fun reasoningOnlyCompletionRepairsOnceWithRetainedEvidenceAndAuthorizedTools() = runBlocking {
        val read = ProviderEvent.ToolCall("read", tool.name, JsonObject(emptyMap()))
        val evidence = listOf(AgentToolExchange(listOf(read), listOf(AgentToolResult(read.callId, ToolResultContent.Text("Saved source"), false))))
        val next = ProviderEvent.ToolCall("next-operation", tool.name, buildJsonObject { put("path", "target.kt") })
        var checkpoint: JsonObject? = null
        var requests = 0
        val output = GitHubOutputContinuationSession(
            session(ProviderEvent.ThinkingDelta("Reasoning with no visible work"), ProviderEvent.Usage(finishReason = "stop", invocationId = "first"), ProviderEvent.Completed),
            saveCheckpoint = { checkpoint = it }
        ) { draft, retained, tools ->
            requests++
            assertEquals("", draft)
            assertEquals(evidence, retained)
            assertEquals(listOf(tool), tools)
            session(next, ProviderEvent.Completed)
        }.streamRound(listOf(tool), evidence).toList()
        assertEquals(1, requests)
        assertEquals(listOf(next), output.filterIsInstance<ProviderEvent.ToolCall>())
        assertTrue(output.none { it is ProviderEvent.Failed })
        assertEquals(JsonPrimitive("TOOL_HANDOFF"), checkpoint?.get("state"))
        assertEquals(JsonPrimitive(1), checkpoint?.get("no_output_repairs"))
        assertEquals(JsonPrimitive("REASONING_ONLY"), (checkpoint?.get("no_output_observation") as JsonObject)["no_output_kind"])
    }

    @Test fun exhaustedReasoningCanUseOneChangedVisibleOutputPlanWithinTheAcceptedCap() = runBlocking {
        val call = ProviderEvent.ToolCall("retained-read", tool.name, buildJsonObject { put("path", "source.kt") })
        val evidence = listOf(AgentToolExchange(listOf(call), listOf(AgentToolResult(call.callId, ToolResultContent.Text("Verified source finding"), false))))
        var checkpoint: JsonObject? = null
        var repairs = 0
        val output = GitHubOutputContinuationSession(
            session(
                ProviderEvent.RequestConfigured(effectiveOutputTokens = 6144, serializedOutputTokens = 6144),
                ProviderEvent.ThinkingDelta("Reasoning consumed the complete allowance"),
                ProviderEvent.Usage(outputTokens = 6144, reasoningTokens = 6144, finishReason = "length", invocationId = "reasoning-only"),
                limited
            ),
            reopenForVisibleOutput = { draft, retained, definitions ->
                repairs++
                assertEquals("", draft)
                assertEquals(evidence, retained)
                assertEquals(listOf(tool), definitions)
                assertEquals(JsonPrimitive(1), checkpoint?.get("no_output_repairs"))
                assertEquals(JsonPrimitive(true), checkpoint?.get("visible_output_repair_pending"))
                assertEquals(JsonPrimitive("NO_OUTPUT_REPAIR"), checkpoint?.get("state"))
                val role = dev.chungjungsoo.gptmobile.data.github.GitHubStageBudget.VISIBLE_OUTPUT_REPAIR_ROLE
                val allowance = dev.chungjungsoo.gptmobile.data.github.GitHubStageBudget.resolve(32768, 6144, role)
                val constraints = dev.chungjungsoo.gptmobile.data.agent.provider.RequestConstraints(
                    maxOutputTokens = allowance.output,
                    reasoningModeOverride = dev.chungjungsoo.gptmobile.data.context.ReasoningMode.ON,
                    maximizeReasoning = true
                ).forRole(role)
                assertEquals(6144, constraints.maxOutputTokens)
                assertEquals(3072, allowance.visibleOutput)
                assertTrue(constraints.maximizeReasoning)
                assertEquals(dev.chungjungsoo.gptmobile.data.context.ReasoningMode.ON, constraints.reasoningModeOverride)
                session(ProviderEvent.TextDelta("Verified source finding; the remaining check is still pending."), ProviderEvent.Completed)
            },
            saveCheckpoint = { checkpoint = it }
        ) { _, _, _ -> error("The unchanged continuation is not the empty-output recovery plan") }
            .streamRound(listOf(tool), evidence).toList()
        assertEquals(1, repairs)
        assertTrue(output.none { it is ProviderEvent.Failed || it is ProviderEvent.ToolCall })
        assertEquals("Verified source finding; the remaining check is still pending.", output.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertEquals(JsonPrimitive("COMPLETED"), checkpoint?.get("state"))
        assertEquals(JsonPrimitive(false), checkpoint?.get("visible_output_repair_pending"))
        assertEquals(JsonPrimitive(0), checkpoint?.get("continuations"))
    }

    @Test fun failedChangedOutputRepairStopsAndCannotReplenishAfterRestart() = runBlocking {
        var checkpoint: JsonObject? = null
        var repairs = 0
        fun exhausted() = session(
            ProviderEvent.RequestConfigured(effectiveOutputTokens = 6144, serializedOutputTokens = 6144),
            ProviderEvent.Usage(outputTokens = 6144, reasoningTokens = 6144, finishReason = "length"),
            limited
        )
        val failed = GitHubOutputContinuationSession(
            exhausted(),
            maxNoOutputRepairs = 2,
            reopenForVisibleOutput = { _, _, _ ->
                repairs++
                exhausted()
            },
            saveCheckpoint = { checkpoint = it }
        ) { _, _, _ -> error("No identical request replay") }.streamRound(emptyList(), emptyList()).toList().last() as ProviderEvent.Failed
        assertEquals(1, repairs)
        assertEquals("OUTPUT_CONTINUATION_NO_PROGRESS", failed.errorCode)
        assertEquals(JsonPrimitive(1), failed.failureDetails?.get("no_output_repairs"))
        assertEquals(JsonPrimitive(6144), failed.failureDetails?.get("reasoning_tokens"))
        assertEquals(JsonPrimitive(false), checkpoint?.get("visible_output_repair_pending"))
        val resumed = GitHubOutputContinuationSession(
            session(),
            reopenForVisibleOutput = { _, _, _ -> error("A restart cannot replenish the one changed repair") },
            readCheckpoint = { checkpoint }
        ) { _, _, _ -> error("The no-progress stop is durable") }.streamRound(emptyList(), emptyList()).toList().single() as ProviderEvent.Failed
        assertEquals(failed.failureDetails, resumed.failureDetails)
    }

    @Test fun changedOutputRepairKeepsItsPlanAndClaimAcrossInterruption() = runBlocking {
        var checkpoint: JsonObject? = null
        try {
            GitHubOutputContinuationSession(
                session(ProviderEvent.Usage(finishReason = "length"), limited),
                reopenForVisibleOutput = { _, _, _ -> throw CancellationException("Stopped before dispatch") },
                saveCheckpoint = { checkpoint = it }
            ) { _, _, _ -> error("No ordinary continuation") }.streamRound(emptyList(), emptyList()).toList()
            error("Cancellation expected")
        } catch (_: CancellationException) {
            assertEquals(JsonPrimitive(true), checkpoint?.get("visible_output_repair_pending"))
            assertEquals(JsonPrimitive(1), checkpoint?.get("no_output_repairs"))
        }
        var repairs = 0
        val resumed = GitHubOutputContinuationSession(
            session(),
            reopenForVisibleOutput = { _, _, _ ->
                repairs++
                session(ProviderEvent.Usage(finishReason = "length"), limited)
            },
            readCheckpoint = { checkpoint },
            saveCheckpoint = { checkpoint = it }
        ) { _, _, _ -> error("Restoration must use the already claimed changed plan") }.streamRound(emptyList(), emptyList()).toList()
        assertEquals(1, repairs)
        assertEquals(JsonPrimitive(1), checkpoint?.get("no_output_repairs"))
        assertEquals("OUTPUT_CONTINUATION_NO_PROGRESS", resumed.filterIsInstance<ProviderEvent.Failed>().single().errorCode)
    }

    @Test fun changedOutputRepairPreservesProviderCooldownInsteadOfSpendingAnotherRepair() = runBlocking {
        val limit = dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision("OPENROUTER", "profile", "model", 30_000, "scope", "PROVIDER_RATE_LIMITED", true)
        var checkpoint: JsonObject? = null
        val context = buildJsonObject { put("task_binding", "a".repeat(64)) }
        val first = GitHubOutputContinuationSession(
            session(ProviderEvent.Usage(finishReason = "length"), limited),
            checkpointContext = context,
            reopenForVisibleOutput = { _, _, _ -> session(ProviderEvent.Failed("Provider limit", errorCode = "429", providerLimit = limit)) },
            saveCheckpoint = { checkpoint = it }
        ) { _, _, _ -> error("No ordinary continuation") }.streamRound(emptyList(), emptyList()).toList().last() as ProviderEvent.Failed
        assertTrue(first.providerLimit?.gitHubCheckpoint != null)
        assertEquals(JsonPrimitive("WAITING_PROVIDER_LIMIT"), checkpoint?.get("state"))
        assertEquals(JsonPrimitive(true), checkpoint?.get("visible_output_repair_pending"))
        assertEquals(JsonPrimitive(false), checkpoint?.get("visible_output_repair_request_claimed"))
        assertEquals(JsonPrimitive(1), checkpoint?.get("no_output_repairs"))
        val resumed = GitHubOutputContinuationSession(
            session(),
            checkpointContext = context,
            reopenForVisibleOutput = { _, _, _ -> session(ProviderEvent.TextDelta("The retained finding is ready."), ProviderEvent.Completed) },
            readCheckpoint = { checkpoint },
            saveCheckpoint = { checkpoint = it }
        ) { _, _, _ -> error("The cooldown must retain its changed repair plan") }.streamRound(emptyList(), emptyList()).toList()
        assertTrue(resumed.none { it is ProviderEvent.Failed })
        assertEquals(JsonPrimitive(1), checkpoint?.get("no_output_repairs"))
        assertEquals(JsonPrimitive(false), checkpoint?.get("visible_output_repair_pending"))
        assertEquals(JsonPrimitive(true), checkpoint?.get("visible_output_repair_request_claimed"))
    }

    @Test fun aProcessStopDuringTheChangedRepairCannotReplayItsProviderRequest() = runBlocking {
        var checkpoint: JsonObject? = null
        var atDispatch: JsonObject? = null
        var requests = 0
        val interrupted = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
                requests++
                atDispatch = checkpoint
                assertEquals(JsonPrimitive(true), checkpoint?.get("visible_output_repair_request_claimed"))
                throw CancellationException("Stopped with provider acceptance unknown")
            }
        }
        try {
            GitHubOutputContinuationSession(
                session(ProviderEvent.Usage(finishReason = "length"), limited),
                reopenForVisibleOutput = { _, _, _ -> interrupted },
                saveCheckpoint = { checkpoint = it }
            ) { _, _, _ -> error("No ordinary retry") }.streamRound(emptyList(), emptyList()).toList()
            error("Cancellation expected")
        } catch (_: CancellationException) {
            assertEquals(1, requests)
        }
        // The first snapshot also covers a hard process death where no catch/finally runs.
        for (saved in listOf(requireNotNull(atDispatch), requireNotNull(checkpoint))) {
            val resumed = GitHubOutputContinuationSession(
                session(),
                reopenForVisibleOutput = { _, _, _ -> error("The provider request was already claimed") },
                readCheckpoint = { saved }
            ) { _, _, _ -> error("No restart may dispatch the original request") }.streamRound(emptyList(), emptyList()).toList().single() as ProviderEvent.Failed
            assertEquals("BLOCKED", resumed.taskOutcome)
            assertEquals(JsonPrimitive("VISIBLE_OUTPUT_REPAIR_REQUEST_ALREADY_CLAIMED"), resumed.failureDetails?.get("no_output_stop_reason"))
        }
        assertEquals(1, requests)
    }

    @Test fun changedPlanNeverReplaysDuplicateTextOrExplicitlyBlockedOutput() = runBlocking {
        val draft = "A sufficiently long retained answer with exact prior findings."
        val duplicate = GitHubOutputContinuationSession(
            session(ProviderEvent.TextDelta(draft), limited),
            reopenForVisibleOutput = { _, _, _ -> error("Repeated visible text is not an empty-output repair") }
        ) { _, _, _ -> session(ProviderEvent.TextDelta(draft), limited) }.streamRound(emptyList(), emptyList()).toList().last() as ProviderEvent.Failed
        assertEquals(JsonPrimitive(0), duplicate.failureDetails?.get("no_output_repairs"))
        val blocked = limited.copy(failureDetails = buildJsonObject { put("resume_allowed", false) })
        val output = GitHubOutputContinuationSession(
            session(ProviderEvent.Usage(finishReason = "length"), blocked),
            reopenForVisibleOutput = { _, _, _ -> error("An explicit stop remains authoritative") }
        ) { _, _, _ -> error("An explicit stop remains authoritative") }.streamRound(emptyList(), emptyList()).toList()
        assertEquals(blocked, output.last())
    }

    @Test fun exhaustedReasoningOnlyRepairKeepsItsRealCauseAcrossRestart() = runBlocking {
        var checkpoint: JsonObject? = null
        var requests = 0
        val output = GitHubOutputContinuationSession(
            session(ProviderEvent.ThinkingDelta("First reasoning"), ProviderEvent.Completed),
            saveCheckpoint = { checkpoint = it }
        ) { _, _, _ ->
            requests++
            session(ProviderEvent.ThinkingDelta("Second reasoning"), ProviderEvent.Usage(finishReason = "stop", invocationId = "repair-invocation"), ProviderEvent.Completed)
        }.streamRound(listOf(tool), emptyList()).toList()
        val failure = output.filterIsInstance<ProviderEvent.Failed>().single()
        assertEquals(1, requests)
        assertEquals("repair-invocation", failure.invocationId)
        assertEquals(JsonPrimitive("REASONING_ONLY"), failure.failureDetails?.get("no_output_kind"))
        assertEquals(JsonPrimitive(0), failure.failureDetails?.get("visible_bytes"))
        assertEquals(JsonPrimitive("NO_VISIBLE_ANSWER"), failure.failureDetails?.get("delivery_state"))
        assertTrue(!failure.message.contains("repeated"))
        val restored = GitHubOutputContinuationSession(session(), readCheckpoint = { checkpoint }) { _, _, _ -> error("The durable repair allowance cannot restart") }
            .streamRound(listOf(tool), emptyList()).toList().single() as ProviderEvent.Failed
        assertEquals(failure.failureDetails, restored.failureDetails)
        assertEquals("BLOCKED", restored.taskOutcome)
    }

    @Test fun emptyCompletedResponseIsNotMisreportedAsReasoningOrDuplicateText() = runBlocking {
        var requests = 0
        val output = GitHubOutputContinuationSession(session(ProviderEvent.Completed)) { _, _, _ ->
            requests++
            session(ProviderEvent.Completed)
        }.streamRound(emptyList(), emptyList()).toList()
        val failure = output.filterIsInstance<ProviderEvent.Failed>().single()
        assertEquals(1, requests)
        assertEquals(JsonPrimitive("EMPTY_VISIBLE_COMPLETION"), failure.failureDetails?.get("no_output_kind"))
        assertEquals(JsonPrimitive(0), failure.failureDetails?.get("reasoning_bytes"))
    }

    @Test fun emptyOutputFailureRetainsPhysicalAllowanceUsageAndStopPredicateAcrossRestart() = runBlocking {
        var checkpoint: JsonObject? = null
        val generated = session(
            ProviderEvent.RequestConfigured(effectiveOutputTokens = 4096, serializedOutputTokens = 2048),
            ProviderEvent.ThinkingDelta("Reasoning without visible output"),
            ProviderEvent.Usage(outputTokens = 2048, reasoningTokens = 2048, finishReason = "length", invocationId = "limited-invocation"),
            limited
        )
        val failure = GitHubOutputContinuationSession(generated, maxContinuations = 2, saveCheckpoint = { checkpoint = it }) { _, _, _ ->
            error("Exhausted output without novelty cannot silently repeat the request")
        }.streamRound(emptyList(), emptyList()).toList().last() as ProviderEvent.Failed
        val details = requireNotNull(failure.failureDetails)
        assertEquals(JsonPrimitive("OUTPUT_ALLOWANCE_WITHOUT_NOVELTY"), details["no_output_stop_reason"])
        assertEquals(JsonPrimitive(0), details["continuation_attempt"])
        assertEquals(JsonPrimitive(2), details["continuation_limit"])
        assertEquals(JsonPrimitive(2048), details["output_tokens"])
        assertEquals(JsonPrimitive(2048), details["reasoning_tokens"])
        assertEquals(JsonPrimitive(4096), details["effective_output_tokens"])
        assertEquals(JsonPrimitive(2048), details["serialized_output_tokens"])
        val restored = GitHubOutputContinuationSession(session(), readCheckpoint = { checkpoint }) { _, _, _ -> error("The saved stop remains in force") }
            .streamRound(emptyList(), emptyList()).toList().single() as ProviderEvent.Failed
        assertEquals(details, restored.failureDetails)
    }

    @Test fun completedDuplicateAndEmptyOutputLimitHaveDistinctOutcomesWithoutAnotherRepair() = runBlocking {
        val draft = "A sufficiently long retained answer with exact prior findings."
        val duplicate = GitHubOutputContinuationSession(session(ProviderEvent.TextDelta(draft), limited)) { _, _, _ ->
            session(ProviderEvent.TextDelta(draft), ProviderEvent.Completed)
        }.streamRound(emptyList(), emptyList()).toList().last() as ProviderEvent.Failed
        assertEquals(JsonPrimitive("DUPLICATE_DRAFT"), duplicate.failureDetails?.get("no_output_kind"))
        assertEquals(JsonPrimitive("PARTIAL_DRAFT"), duplicate.failureDetails?.get("delivery_state"))
        val emptyLimit = GitHubOutputContinuationSession(session(ProviderEvent.ThinkingDelta("Thinking"), ProviderEvent.Usage(finishReason = "length"), limited)) { _, _, _ ->
            error("Exhausted output without novelty needs a capacity change")
        }.streamRound(emptyList(), emptyList()).toList().last() as ProviderEvent.Failed
        assertEquals(JsonPrimitive("OUTPUT_LIMIT_WITHOUT_NOVELTY"), emptyLimit.failureDetails?.get("no_output_kind"))
        assertEquals(JsonPrimitive(0), emptyLimit.failureDetails?.get("no_output_repairs"))
    }

    @Test fun processInterruptionCannotReplenishAnAlreadyClaimedEmptyOutputRepair() = runBlocking {
        var checkpoint: JsonObject? = null
        try {
            GitHubOutputContinuationSession(session(ProviderEvent.Completed), saveCheckpoint = { checkpoint = it }) { _, _, _ ->
                throw CancellationException("Process stopped before repair dispatch")
            }.streamRound(emptyList(), emptyList()).toList()
            error("Cancellation expected")
        } catch (_: CancellationException) {
            assertEquals(JsonPrimitive("NO_OUTPUT_REPAIR"), checkpoint?.get("state"))
        }
        var requests = 0
        val resumed = GitHubOutputContinuationSession(session(), readCheckpoint = { checkpoint }, saveCheckpoint = { checkpoint = it }) { _, _, _ ->
            requests++
            session(ProviderEvent.ThinkingDelta("Still no answer"), ProviderEvent.Completed)
        }.streamRound(emptyList(), emptyList()).toList()
        assertEquals(1, requests)
        assertEquals(JsonPrimitive(1), checkpoint?.get("no_output_repairs"))
        assertEquals("BLOCKED", resumed.filterIsInstance<ProviderEvent.Failed>().single().taskOutcome)
    }

    @Test fun explicitContinuationProhibitionAppliesBeforeLengthRepairAndAfterRestoration() = runBlocking {
        for (draft in listOf("", "Retained findings")) {
            var checkpoint: JsonObject? = null
            val failure = limited.copy(failureDetails = JsonObject(mapOf("resume_allowed" to JsonPrimitive(false))))
            val blocked = GitHubOutputContinuationSession(session(ProviderEvent.TextDelta(draft), failure), continuationRevision = "same-config", recoveryRevision = "run-one", saveCheckpoint = { checkpoint = it }) { _, _, _ ->
                error("An explicit continuation prohibition applies before automatic length repair")
            }.streamRound(emptyList(), emptyList()).toList()
            assertEquals(failure, blocked.last())
            assertEquals(JsonPrimitive(false), checkpoint?.get("resume_allowed"))
            assertEquals(JsonPrimitive("run-one"), checkpoint?.get("recovery_revision"))
            val restored = GitHubOutputContinuationSession(
                object : AgentProviderSession {
                    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = error("A saved prohibition cannot become a new provider request")
                },
                continuationRevision = "same-config",
                recoveryRevision = "run-two",
                readCheckpoint = { checkpoint }
            ) { _, _, _ -> error("A saved prohibition cannot be reopened") }
                .streamRound(emptyList(), emptyList()).toList()
            assertEquals("BLOCKED", (restored.single() as ProviderEvent.Failed).taskOutcome)
        }
    }

    @Test fun rejectedNewTurnDoesNotOfferAfterToolResultsRecoveryWithoutReceipts() = runBlocking {
        var checkpoint: JsonObject? = null
        val conflict = ProviderEvent.Failed(
            "The earlier gateway job is still waiting for its tool results.",
            errorCode = "CONVERSATION_CONFLICT",
            failureDetails = JsonObject(
                mapOf(
                    "retryable" to JsonPrimitive(false),
                    "active_job_id" to JsonPrimitive("earlier-job"),
                    "recovery_action" to JsonPrimitive("return_client_tool_results")
                )
            )
        )
        val output = GitHubOutputContinuationSession(session(conflict), saveCheckpoint = { checkpoint = it }) { _, _, _ ->
            error("A rejected new turn cannot reopen an earlier job")
        }.streamRound(emptyList(), emptyList()).toList()
        assertEquals(conflict, output.last())
        assertEquals(JsonPrimitive(false), checkpoint?.get("resume_allowed"))
        assertEquals(JsonPrimitive("ACTIVE_GATEWAY_JOB"), checkpoint?.get("resume_kind"))
        assertEquals(JsonPrimitive("return_client_tool_results"), checkpoint?.get("next_action"))
        assertEquals(kotlinx.serialization.json.JsonArray(emptyList()), checkpoint?.get("completed_results"))
        assertEquals(conflict.failureDetails, checkpoint?.get("failure_details"))
    }

    @Test fun missingBaselineKeepsTheUserInputRequirementInTheSavedCheckpoint() = runBlocking {
        var checkpoint: JsonObject? = null
        val blocked = ProviderEvent.Failed(
            "Select the review baseline.",
            errorCode = "REVIEW_INPUT_REQUIRED",
            taskOutcome = "BLOCKED",
            failureDetails = JsonObject(mapOf("user_input_required" to JsonPrimitive(true), "next_action" to JsonPrimitive("SELECT_REVIEW_BASELINE")))
        )
        GitHubOutputContinuationSession(session(blocked), saveCheckpoint = { checkpoint = it }) { _, _, _ -> error("No provider retry") }
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(JsonPrimitive(false), checkpoint?.get("resume_allowed"))
        assertEquals(JsonPrimitive(true), checkpoint?.get("user_input_required"))
        assertEquals(JsonPrimitive("SELECT_REVIEW_BASELINE"), checkpoint?.get("next_action"))
    }

    @Test fun extractedSegmentCollectorCheckpointsLargeDraftWithoutDuplicatingPublishedText() = runBlocking {
        val body = "verified evidence\n" + "x".repeat(5_000)
        val checkpoints = mutableListOf<JsonObject>()

        val output = GitHubOutputContinuationSession(
            delegate = session(ProviderEvent.TextDelta(body), ProviderEvent.Completed),
            saveCheckpoint = { checkpoints += it }
        ) { _, _, _ -> error("A complete segment must not reopen the provider") }
            .streamRound(emptyList(), emptyList())
            .toList()

        assertEquals(body, output.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertEquals(ProviderEvent.Completed, output.last())
        assertTrue(checkpoints.any { it["state"] == JsonPrimitive("WRITING") && it["draft"] == JsonPrimitive(body) })
        assertEquals(JsonPrimitive("COMPLETED"), checkpoints.last()["state"])
        assertEquals(JsonPrimitive(body), checkpoints.last()["draft"])
    }

    @Test fun usageIsAdditiveAcrossRequestsAndKeepsMeasuredSourcesSeparate() = runBlocking {
        val output = GitHubOutputContinuationSession(session(ProviderEvent.TextDelta("First"), ProviderEvent.Usage(outputTokens = 4096, cumulative = true, finishReason = "length"), limited)) { _, _, _ ->
            session(ProviderEvent.TextDelta(" second"), ProviderEvent.Usage(outputTokens = 1024, cumulative = true), ProviderEvent.Completed)
        }.streamRound(emptyList(), emptyList()).toList()
        val usage = output.filterIsInstance<ProviderEvent.Usage>()
        assertEquals(5120, usage.sumOf { it.outputTokens ?: 0 })
        assertTrue(usage.all { !it.cumulative && it.outputSource == "provider_reported" })
    }

    @Test fun limitedDraftContinuesWithToolsAndCompleteReceipts() = runBlocking {
        val receipt = AgentToolExchange(listOf(ProviderEvent.ToolCall("read", "github_read", JsonObject(emptyMap()))), listOf(AgentToolResult("read", ToolResultContent.Text("Verified file"), false)))
        var checkpoint: JsonObject? = null
        var requests = 0
        val continuing = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> {
                assertEquals(listOf(tool), tools)
                assertTrue(exchanges.isEmpty())
                return flowOf(ProviderEvent.TextDelta(" and the remaining work."), ProviderEvent.Completed)
            }
        }
        val output = GitHubOutputContinuationSession(session(ProviderEvent.TextDelta("Saved findings"), limited), saveCheckpoint = { checkpoint = it }) { draft, evidence, definitions ->
            requests++
            assertEquals("Saved findings", draft)
            assertEquals(listOf(receipt), evidence)
            assertEquals(listOf(tool), definitions)
            continuing
        }.streamRound(listOf(tool), listOf(receipt)).toList()
        assertEquals(1, requests)
        assertEquals("Saved findings and the remaining work.", output.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertEquals(ProviderEvent.Completed, output.last())
        assertEquals(JsonPrimitive("COMPLETED"), checkpoint?.get("state"))
    }

    @Test fun providerCooldownRestoresTheSameToolBoundaryWithNoVisibleDraft() = runBlocking {
        val binding = "a".repeat(64)
        val scope = "2:17:profile"
        val journalKey = GitHubProviderToolCheckpoint.binding(scope, "original-dispatch-guard", null, null)
        val context = JsonObject(mapOf("task_binding" to JsonPrimitive(binding), "tool_checkpoint_binding" to JsonPrimitive(journalKey)))
        val calls = listOf("context", "search").map { id -> ProviderEvent.ToolCall(id, tool.name, JsonObject(emptyMap())) }
        val results = calls.map { AgentToolResult(it.callId, ToolResultContent.Text("Saved ${it.callId}"), false) }
        val receipts = listOf(AgentToolExchange(calls, results))
        val restored = calls.zip(results).map { (call, result) -> AgentToolExchange(listOf(call), listOf(result)) }
        val journals = mapOf(journalKey to restored)
        val limit = dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision("OPENROUTER", "profile", "model", 30_000, "scope", "PROVIDER_RATE_LIMITED", true)
        val rateLimited = ProviderEvent.Failed("Provider limit", errorCode = "429", providerLimit = limit)
        var checkpoint: JsonObject? = null
        val rejected = GitHubOutputContinuationSession(
            session(rateLimited),
            recoveryRevision = "same-run",
            checkpointContext = context,
            saveCheckpoint = { checkpoint = it }
        ) { _, _, _ -> error("A durable wait owns this retry") }
            .streamRound(listOf(tool), receipts).toList().filterIsInstance<ProviderEvent.Failed>().single()
        val saved = requireNotNull(rejected.providerLimit?.gitHubCheckpoint)
        assertEquals(JsonPrimitive("WAITING_PROVIDER_LIMIT"), checkpoint?.get("state"))
        assertTrue(saved.matches(requireNotNull(checkpoint)))
        val resumed = GitHubOutputContinuationSession(
            session(),
            recoveryRevision = "same-run",
            expectedProviderCheckpoint = saved,
            toolCheckpointBinding = GitHubProviderToolCheckpoint.binding(scope, "resumed-provider-wait-guard", saved, checkpoint),
            checkpointContext = context,
            readCheckpoint = { checkpoint },
            saveCheckpoint = { checkpoint = it }
        ) { draft, exchanges, _ ->
            assertEquals("", draft)
            assertEquals(restored, exchanges)
            session(ProviderEvent.TextDelta("Finished from saved results."), ProviderEvent.Completed)
        }
        val output = resumed.streamRound(listOf(tool), journals[resumed.toolCheckpointBinding].orEmpty()).toList()
        assertTrue(output.none { it is ProviderEvent.ToolCall })
        assertEquals("Finished from saved results.", output.filterIsInstance<ProviderEvent.TextDelta>().single().text)
    }

    @Test fun evictedProviderReplayRequiresMatchingDurableIdentitiesAndUnknownEffectsRemainBlocked() = runBlocking {
        for (scenario in listOf("retained", "changed-source", "missing", "unknown", "changed-checkpoint", "same-replay-source", "same-replay-dispatch", "same-replay-error", "same-replay-fingerprint", "same-replay-id", "same-replay-duplicate", "lost-cas")) {
            val call = ProviderEvent.ToolCall("saved", tool.name, JsonObject(emptyMap()))
            val result = ToolHandoffReceipt.identifySource(AgentToolResult(call.callId, ToolResultContent.Text("Retained original receipt"), false))
            val receipt = ToolHandoffReceipt.from(call, result).copy(receiptSource = "TOOL_BATCH_CHECKPOINT")
            var checkpoint: JsonObject? = null
            var requests = 0
            val limit = dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision("TEST", "profile", "model", 30_000, "scope", "PROVIDER_RATE_LIMITED", true)
            val originalFailure = ProviderEvent.Failed(
                "Provider rejected the request",
                errorCode = "429",
                providerLimit = limit,
                failureDetails = buildJsonObject {
                    put("http_status", 429)
                    put("invocation_id", "original-invocation")
                    put("dispatched", true)
                }
            )
            val rejected = GitHubOutputContinuationSession(
                session(originalFailure),
                checkpointContext = buildJsonObject { put("task_binding", "a".repeat(64)) },
                saveCheckpoint = { checkpoint = it }
            ) { _, _, _ -> error("The durable wait owns recovery") }.streamRound(listOf(tool), listOf(AgentToolExchange(listOf(call), listOf(result)))).toList().filterIsInstance<ProviderEvent.Failed>().single()
            val expected = requireNotNull(rejected.providerLimit?.gitHubCheckpoint)
            if (scenario == "changed-checkpoint") checkpoint = JsonObject(requireNotNull(checkpoint) + ("draft" to JsonPrimitive("Newer owner draft")))
            val before = checkpoint
            val durable = when (scenario) {
                "missing" -> emptyList()
                "changed-source", "same-replay-source", "lost-cas" -> listOf(receipt.copy(sourceResultSha256 = "f".repeat(64)))
                "same-replay-dispatch" -> listOf(receipt.copy(dispatched = !receipt.dispatched))
                "same-replay-error" -> listOf(receipt.copy(errorCode = "TOOL_UNAVAILABLE"))
                "same-replay-fingerprint" -> listOf(receipt.copy(invocationFingerprint = "f".repeat(64)))
                "same-replay-id" -> listOf(receipt.copy(callId = "another-call"))
                "same-replay-duplicate" -> listOf(receipt, receipt.copy(callId = "another-call"))
                "unknown" -> listOf(receipt.copy(requiresReconciliation = true, errorCode = "TOOL_OUTCOME_UNKNOWN"))
                else -> listOf(receipt)
            }
            val restored = GitHubOutputContinuationSession(
                session(),
                expectedProviderCheckpoint = expected,
                readCheckpoint = { checkpoint },
                saveCheckpoint = { checkpoint = it },
                durableToolReceipts = { durable },
                saveRecoveryCheckpoint = { _, updated ->
                    if (scenario == "lost-cas") {
                        checkpoint = buildJsonObject {
                            put("state", "COMPLETED")
                            put("draft", "Newer checkpoint")
                        }
                        false
                    } else {
                        checkpoint = updated
                        true
                    }
                }
            ) { _, _, _ ->
                requests++
                session(ProviderEvent.TextDelta("Completed from durable receipts"), ProviderEvent.Completed)
            }
            val replay = if (scenario.startsWith("same-replay")) listOf(AgentToolExchange(listOf(call), listOf(result))) else emptyList()
            val outcome = runCatching { restored.streamRound(listOf(tool), replay).toList() }
            if (scenario == "retained") {
                assertTrue(outcome.isSuccess)
                assertEquals(1, requests)
                assertEquals(JsonPrimitive("COMPLETED"), checkpoint?.get("state"))
            } else {
                val failure = outcome.exceptionOrNull() as ProviderRecoveryFailure
                assertEquals(
                    if (scenario == "unknown") {
                        "PROVIDER_WAIT_OUTCOME_UNKNOWN"
                    } else if (scenario in setOf("changed-checkpoint", "lost-cas")) {
                        "PROVIDER_WAIT_CHECKPOINT_CHANGED"
                    } else {
                        "PROVIDER_WAIT_EVIDENCE_UNAVAILABLE"
                    },
                    failure.code
                )
                assertEquals(0, requests)
                if (scenario == "lost-cas") {
                    assertEquals(JsonPrimitive("COMPLETED"), checkpoint?.get("state"))
                    assertEquals(JsonPrimitive("Newer checkpoint"), checkpoint?.get("draft"))
                } else if (scenario == "changed-checkpoint") {
                    assertEquals(before, checkpoint)
                } else {
                    assertEquals(JsonPrimitive("BLOCKED_RECOVERY"), checkpoint?.get("state"))
                    assertEquals(JsonPrimitive(false), checkpoint?.get("resume_allowed"))
                    assertEquals(before?.get("completed_results"), checkpoint?.get("completed_results"))
                    assertEquals(JsonPrimitive("429"), (checkpoint?.get("original_interruption") as JsonObject)["code"])
                    assertEquals(JsonPrimitive(failure.code), (checkpoint?.get("latest_recovery_failure") as JsonObject)["recovery_code"])
                }
            }
        }
    }

    @Test fun continuationCanRequestRemainingWorkWithoutDispatchingItInsideTheWrapper() = runBlocking {
        val call = ProviderEvent.ToolCall("next", tool.name, JsonObject(emptyMap()))
        val output = GitHubOutputContinuationSession(session(ProviderEvent.TextDelta("Plan"), limited)) { _, _, _ ->
            session(call, ProviderEvent.Completed)
        }.streamRound(listOf(tool), emptyList()).toList()
        assertEquals(listOf(call), output.filterIsInstance<ProviderEvent.ToolCall>())
        assertTrue(output.none { it is ProviderEvent.TextDelta || it is ProviderEvent.ToolResult })
        assertEquals(ProviderEvent.Completed, output.last())
    }

    @Test fun toolHandoffResumesTheDraftWithConfirmedReceiptsWithoutReplenishingTheBudget() = runBlocking {
        val call = ProviderEvent.ToolCall("remaining", tool.name, JsonObject(emptyMap()))
        val receipt = AgentToolExchange(listOf(call), listOf(AgentToolResult(call.callId, ToolResultContent.Text("Confirmed remaining work"), false)))
        var reopenCount = 0
        val recovery = GitHubOutputContinuationSession(session(ProviderEvent.TextDelta("Verified first section."), limited), maxContinuations = 1) { draft, evidence, definitions ->
            assertEquals("Verified first section.", draft)
            assertEquals(listOf(tool), definitions)
            if (++reopenCount == 1) {
                assertTrue(evidence.isEmpty())
                session(call, ProviderEvent.Completed)
            } else {
                assertEquals(listOf(receipt), evidence)
                session(ProviderEvent.TextDelta("\nVerified final section."), ProviderEvent.Completed)
            }
        }
        val handoff = recovery.streamRound(listOf(tool), emptyList()).toList()
        assertEquals(listOf(call), handoff.filterIsInstance<ProviderEvent.ToolCall>())
        val finished = recovery.streamRound(listOf(tool), listOf(receipt)).toList()
        assertEquals(2, reopenCount)
        assertTrue(finished.none { it is ProviderEvent.ToolCall || it is ProviderEvent.Failed })
        assertEquals("Verified first section.\nVerified final section.", finished.filterIsInstance<ProviderEvent.TextDelta>().single().text)
    }

    @Test fun restoredHandoffCannotRegenerateUnconfirmedOrUnknownActions() = runBlocking {
        val call = ProviderEvent.ToolCall("mutation", tool.name, JsonObject(emptyMap()))
        var checkpoint: JsonObject? = null
        GitHubOutputContinuationSession(session(ProviderEvent.TextDelta("Retained draft"), limited), saveCheckpoint = { checkpoint = it }) { _, _, _ -> session(call, ProviderEvent.Completed) }
            .streamRound(listOf(tool), emptyList()).toList()
        val unknown = AgentToolExchange(listOf(call), listOf(AgentToolResult(call.callId, ToolResultContent.Text("Mutation outcome unknown"), true, errorCode = "TOOL_OUTCOME_UNKNOWN")))
        for (receipts in listOf(emptyList(), listOf(unknown))) {
            val output = GitHubOutputContinuationSession(session(ProviderEvent.TextDelta("Must not regenerate")), readCheckpoint = { checkpoint }) { _, _, _ -> error("Unconfirmed actions need reconciliation") }
                .streamRound(listOf(tool), receipts).toList()
            val failure = output.single() as ProviderEvent.Failed
            assertEquals("OUTPUT_CONTINUATION_PENDING_TOOLS", failure.errorCode)
            assertEquals("BLOCKED", failure.taskOutcome)
        }
    }

    @Test fun interruptedNormalRoundAfterToolHandoffDoesNotConsumeOutputContinuationBudget() = runBlocking {
        val call = ProviderEvent.ToolCall("remaining", tool.name, JsonObject(emptyMap()))
        val receipt = AgentToolExchange(listOf(call), listOf(AgentToolResult(call.callId, ToolResultContent.Text("Confirmed result"), false)))
        var checkpoint: JsonObject? = null
        var opened = 0
        val first = GitHubOutputContinuationSession(session(ProviderEvent.TextDelta("Saved draft"), limited), maxContinuations = 1, readCheckpoint = { checkpoint }, saveCheckpoint = { checkpoint = it }) { _, _, _ ->
            if (++opened == 1) session(call, ProviderEvent.Completed) else throw CancellationException("Interrupted normal round before dispatch")
        }
        first.streamRound(listOf(tool), emptyList()).toList()
        try {
            first.streamRound(listOf(tool), listOf(receipt)).toList()
        } catch (_: CancellationException) {
            // Restoring this normal post-tool round must not fabricate a length continuation.
        }
        val resumed = GitHubOutputContinuationSession(session(), maxContinuations = 1, readCheckpoint = { checkpoint }, saveCheckpoint = { checkpoint = it }) { draft, evidence, _ ->
            assertEquals("Saved draft", draft)
            assertEquals(listOf(receipt), evidence)
            session(ProviderEvent.TextDelta(" completed."), ProviderEvent.Completed)
        }.streamRound(listOf(tool), listOf(receipt)).toList()
        assertEquals("Saved draft completed.", resumed.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertEquals(JsonPrimitive(1), checkpoint?.get("continuations"))
    }

    @Test fun incompleteToolFramesAndUnknownMutationsNeverAutoContinue() = runBlocking {
        for (failure in listOf(limited.copy(errorCode = "TOOL_PROTOCOL_INCOMPLETE_FRAME"), limited.copy(errorCode = GatewayOutcomeRecovery.ERROR_CODE), limited.copy(transportComplete = false))) {
            val output = GitHubOutputContinuationSession(session(ProviderEvent.TextDelta("Partial"), failure)) { _, _, _ ->
                error("An unsafe response must not be replayed")
            }.streamRound(listOf(tool), emptyList()).toList()
            assertEquals(failure, output.last())
            assertTrue(output.none { it is ProviderEvent.ToolCall || it is ProviderEvent.TextDelta })
        }
        val output = GitHubOutputContinuationSession(session(ProviderEvent.TextDelta("Partial"), ProviderEvent.ToolCall("uncommitted", tool.name, JsonObject(emptyMap())), limited)) { _, _, _ -> error("Buffered calls require runner repair") }
            .streamRound(listOf(tool), emptyList()).toList()
        assertEquals(limited, output.last())
        assertTrue(output.none { it is ProviderEvent.ToolCall })
    }

    @Test fun processRestartRetainsDraftAndDoesNotReplenishClaimedBudget() = runBlocking {
        var checkpoint: JsonObject? = null
        var generations = 0
        val original = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                generations++
                emit(ProviderEvent.TextDelta("Saved before process death"))
                emit(limited)
            }
        }
        try {
            GitHubOutputContinuationSession(original, maxContinuations = 1, saveCheckpoint = { checkpoint = it }) { _, _, _ ->
                throw CancellationException("Process interrupted after persisted claim")
            }.streamRound(emptyList(), emptyList()).toList()
        } catch (_: CancellationException) {
            // Simulates stopping between a durable claim and receiving the next response.
        }
        val restored = GitHubOutputContinuationSession(original, maxContinuations = 1, readCheckpoint = { checkpoint }, saveCheckpoint = { checkpoint = it }) { _, _, _ -> error("No budget may be fabricated after restart") }
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(1, generations)
        assertEquals("OUTPUT_CONTINUATION_BUDGET_EXHAUSTED", (restored.last() as ProviderEvent.Failed).errorCode)
        assertEquals(JsonPrimitive("Saved before process death"), checkpoint?.get("draft"))
    }

    @Test fun interruptedTextResumesFromItsDurablePrefixWithoutRestartingGeneration() = runBlocking {
        var checkpoint: JsonObject? = null
        val interrupted = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                emit(ProviderEvent.TextDelta("Confirmed prefix"))
                throw CancellationException("Stopped")
            }
        }
        try {
            GitHubOutputContinuationSession(interrupted, saveCheckpoint = { checkpoint = it }) { _, _, _ -> error("No continuation before cancellation") }.streamRound(emptyList(), emptyList()).toList()
        } catch (_: CancellationException) {
            // A fresh session models a later explicit resume after process restoration.
        }
        val unexpectedRestart = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = error("The original generation must not restart")
        }
        val resumed = GitHubOutputContinuationSession(unexpectedRestart, readCheckpoint = { checkpoint }, saveCheckpoint = { checkpoint = it }) { draft, _, definitions ->
            assertEquals("Confirmed prefix", draft)
            assertTrue(definitions.isEmpty())
            session(ProviderEvent.TextDelta(" and continued suffix"), ProviderEvent.Completed)
        }.streamRound(emptyList(), emptyList()).toList()
        assertEquals("Confirmed prefix and continued suffix", resumed.filterIsInstance<ProviderEvent.TextDelta>().single().text)
    }

    @Test fun repeatedOutputStopsWithoutPublishingDuplicatedText() = runBlocking {
        var calls = 0
        val draft = "A sufficiently long retained answer with exact prior findings."
        val output = GitHubOutputContinuationSession(session(ProviderEvent.TextDelta(draft), limited)) { _, _, _ ->
            calls++
            session(ProviderEvent.TextDelta(draft), limited)
        }.streamRound(emptyList(), emptyList()).toList()
        assertEquals(1, calls)
        assertEquals("OUTPUT_CONTINUATION_NO_PROGRESS", (output.last() as ProviderEvent.Failed).errorCode)
        assertTrue(output.none { it is ProviderEvent.TextDelta })
    }

    @Test fun noProgressStaysBlockedUntilConfigurationChangesThenResumesTheSameDraft() = runBlocking {
        var checkpoint: JsonObject? = null
        val draft = "A saved draft with verified findings."
        GitHubOutputContinuationSession(session(ProviderEvent.TextDelta(draft), limited), continuationRevision = "old", saveCheckpoint = { checkpoint = it }) { _, _, _ -> session(ProviderEvent.TextDelta(draft), limited) }
            .streamRound(emptyList(), emptyList()).toList()
        val neverRestart = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = error("The original generation must not repeat")
        }
        val blocked = GitHubOutputContinuationSession(neverRestart, continuationRevision = "old", readCheckpoint = { checkpoint }) { _, _, _ -> error("Unchanged input remains blocked") }
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals("BLOCKED", (blocked.single() as ProviderEvent.Failed).taskOutcome)
        val resumed = GitHubOutputContinuationSession(neverRestart, continuationRevision = "larger-capacity", readCheckpoint = { checkpoint }, saveCheckpoint = { checkpoint = it }) { saved, _, _ ->
            assertEquals(draft, saved)
            session(ProviderEvent.TextDelta(" More findings."), ProviderEvent.Completed)
        }.streamRound(emptyList(), emptyList()).toList()
        assertEquals(draft + " More findings.", resumed.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertEquals(JsonPrimitive(1), checkpoint?.get("continuations"))
    }

    @Test fun safeInterruptedFailureFrameRetainsPrefixForExplicitResume() = runBlocking {
        var checkpoint: JsonObject? = null
        val failure = ProviderEvent.Failed("Unexpected end of stream", errorCode = "STREAM_INTERRUPTED")
        val interrupted = GitHubOutputContinuationSession(session(ProviderEvent.TextDelta("Confirmed prefix"), failure), saveCheckpoint = { checkpoint = it }) { _, _, _ -> error("An interrupted stream does not auto-retry") }
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(failure, interrupted.last())
        val resumed = GitHubOutputContinuationSession(session(), readCheckpoint = { checkpoint }) { draft, _, _ ->
            assertEquals("Confirmed prefix", draft)
            session(ProviderEvent.TextDelta(" and suffix"), ProviderEvent.Completed)
        }.streamRound(emptyList(), emptyList()).toList()
        assertEquals("Confirmed prefix and suffix", resumed.filterIsInstance<ProviderEvent.TextDelta>().single().text)
    }

    @Test fun foreignEvidenceCannotResumeAnotherRoundsDraft() = runBlocking {
        val stale = JsonObject(mapOf("evidence_digest" to JsonPrimitive("different"), "state" to JsonPrimitive("OUTPUT_LIMIT"), "draft" to JsonPrimitive("Foreign draft"), "continuations" to JsonPrimitive(0)))
        val output = GitHubOutputContinuationSession(session(ProviderEvent.TextDelta("Current answer"), ProviderEvent.Completed), readCheckpoint = { stale }) { _, _, _ -> error("Unrelated draft must not be sent") }
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals("Current answer", output.filterIsInstance<ProviderEvent.TextDelta>().single().text)
    }

    @Test fun serverOwnedToolSessionsKeepTheirReconciliationBoundary() = runBlocking {
        val source = object : AgentProviderSession {
            override val handlesToolsInternally = true
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(limited)
        }
        val output = GitHubOutputContinuationSession(source) { _, _, _ -> error("Server-owned work needs reconciliation") }.streamRound(emptyList(), emptyList()).toList()
        assertEquals(listOf(limited), output)
    }
}
