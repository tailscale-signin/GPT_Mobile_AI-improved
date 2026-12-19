package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.github.GitHubRetryAllowance
import dev.chungjungsoo.gptmobile.data.github.GitHubRetryAllowanceExhausted
import dev.chungjungsoo.gptmobile.data.github.GitHubTransportWait
import dev.chungjungsoo.gptmobile.data.network.GitHubTransportCheckpoint
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class GitHubTransportToolCheckpointTest {
    @Test fun graphWakeReusesDebtOnlyForTheExactProtectedPinnedSourceRecipe() = runTest {
        withJournal { _, binding, journal, _ ->
            val arguments = buildJsonObject {
                put("action", "query")
                put("query", "AgentRunner")
            }
            val source = ProviderEvent.ToolCall("graph-source", "repository_graph", arguments)
            val pinned = JsonObject(arguments + ("map_source" to JsonPrimitive("gateway")))
            val allowance = GitHubRetryAllowance(journal.retryStorageFile, binding, now = { 1000 }).operation("original-graph-read", 10_000)
            allowance.claim("/graph")
            val execution = buildJsonObject {
                put("schema", "gptmobile.repository-graph.v1")
                put("call_id", source.callId)
                put("source_call_id", source.callId)
                put("map_source", "gateway")
                put("replay_safe", true)
                put("request_replay_allowed", true)
                put("mutation_state", "NOT_APPLICABLE_READ_ONLY")
                put("requires_reconciliation", false)
                put("index_outcome_unknown", false)
                put("current_index_outcome_unknown", false)
                put("retry_allowance", allowance.receipt())
                put(
                    "recovery_call",
                    buildJsonObject {
                        put("tool", source.name)
                        put("source_call_id", source.callId)
                        put("arguments", pinned)
                    }
                )
            }
            journal.enqueue(listOf(source))
            journal.execute(source) { AgentToolResult(source.callId, ToolResultContent.Text("Transient graph read failure"), true, errorCode = "REPOSITORY_GRAPH_UNAVAILABLE", executionReceipt = execution) }
            val call = retryWake(source).copy(arguments = pinned)
            val root = journal.retainedRetryOperation(call, "a".repeat(64))
            assertEquals(allowance.receipt()["root_operation"], root?.let(::JsonPrimitive))
            for (changed in listOf(
                JsonObject(pinned + ("map_source" to JsonPrimitive("phone"))),
                JsonObject(pinned + ("query" to JsonPrimitive("Another symbol")))
            )) {
                assertTrue(runCatching { journal.retainedRetryOperation(call.copy(arguments = changed), "a".repeat(64)) }.exceptionOrNull() is GitHubRetryAllowanceExhausted)
            }
        }
    }

    @Test fun canonicalTransportWakeReopensTheOriginalPhysicalDebtCooldownAndDeadline() = runTest {
        withJournal { directory, binding, journal, _ ->
            var now = 1000L
            val arguments = buildJsonObject {
                put("action", "runs")
                put("per_page", "10")
            }
            val canonical = JsonObject(arguments + ("per_page" to JsonPrimitive(10)))
            val source = ProviderEvent.ToolCall("canonical-source", "github_ci", arguments)
            val allowance = GitHubRetryAllowance(journal.retryStorageFile, binding, now = { now }).operation("submitted-read", 10_000)
            allowance.claim("/runs")
            allowance.claim("/runs")
            allowance.retainCooldown(6000)
            journal.enqueue(listOf(source))
            journal.execute(source) {
                AgentToolResult(
                    source.callId,
                    ToolResultContent.Text("Temporary failure"),
                    true,
                    errorCode = "READ_FAILED",
                    executionReceipt = buildJsonObject {
                        put("retry_allowance", allowance.receipt())
                        put("canonical_arguments", canonical)
                    }
                )
            }
            journal.recordLoopRound("run", 4)
            val call = retryWake(source).copy(arguments = canonical)
            val saved = JsonObject(descriptor(binding, requireNotNull(GitHubProviderReplayEvidence.journalDigest(journal.providerWaitReceipts()))) + ("call" to callDescriptor(call)))
            val resolved = GitHubTransportToolCheckpoint.resolve(directory, 3, "3:11:profile", GitHubTransportWait.reference(saved), saved, true, nowMillis = now)
            val reopened = ToolBatchCheckpoint.forTurn(directory, 3, resolved.binding, persistent = true, expectedProviderJournalDigest = resolved.journalDigest)
            val root = requireNotNull(reopened.retainedRetryOperation(call, "a".repeat(64)))
            assertEquals(allowance.receipt()["root_operation"], JsonPrimitive(root))
            assertEquals(journal.retryStorageFile, reopened.retryStorageFile)
            assertEquals(4, reopened.loopRounds("run"))
            val resumed = GitHubRetryAllowance(reopened.retryStorageFile, resolved.binding, now = { now }).resumeOperation(root, Long.MAX_VALUE)
            assertEquals(allowance.receipt(), resumed.receipt())
            now = 6999
            assertTrue(runCatching { resumed.claim("/runs") }.exceptionOrNull() is GitHubRetryAllowanceExhausted)
            now = 7000
            val attempt = resumed.claim("/runs")
            assertEquals(3, attempt)
            assertEquals(JsonPrimitive(2), resumed.receipt()["retries_used"])
            assertTrue(runCatching { resumed.claim("/runs") }.exceptionOrNull() is GitHubRetryAllowanceExhausted)
            resumed.observed("/runs", 200, attempt)
            assertEquals(JsonPrimitive(11000), resumed.receipt()["deadline_ms"])
            now = 11000
            assertTrue(runCatching { resumed.claim("/runs") }.exceptionOrNull() is GitHubRetryAllowanceExhausted)
        }
    }

    @Test fun transportWakeCannotReplaceAMissingLedgerOrBorrowAnotherReadIdentity() = runTest {
        withJournal { _, binding, journal, _ ->
            val source = wakeCall().copy(callId = "failed-source")
            val call = retryWake(source)
            assertTrue(runCatching { journal.retainedRetryOperation(call, "a".repeat(64)) }.exceptionOrNull() is GitHubRetryAllowanceExhausted)
            val allowance = GitHubRetryAllowance(journal.retryStorageFile, binding, now = { 1000 }).operation("original-read", 10_000)
            allowance.claim("/jobs")
            journal.enqueue(listOf(source))
            journal.execute(source) {
                AgentToolResult(source.callId, ToolResultContent.Text("Temporary failure"), true, errorCode = "READ_FAILED", executionReceipt = buildJsonObject { put("retry_allowance", allowance.receipt()) })
            }
            val root = requireNotNull(journal.retainedRetryOperation(call, "a".repeat(64)))
            assertTrue(runCatching { journal.retainedRetryOperation(call, "b".repeat(64)) }.exceptionOrNull() is GitHubRetryAllowanceExhausted)
            val otherSource = retryWake(source.copy(callId = "different-source"))
            assertTrue(runCatching { journal.retainedRetryOperation(otherSource, "a".repeat(64)) }.exceptionOrNull() is GitHubRetryAllowanceExhausted)
            val changed = call.copy(arguments = JsonObject(call.arguments + ("run_id" to JsonPrimitive(8))))
            assertTrue(runCatching { journal.retainedRetryOperation(changed, "a".repeat(64)) }.exceptionOrNull() is GitHubRetryAllowanceExhausted)
            val renamed = call.copy(name = "github_read")
            assertTrue(runCatching { journal.retainedRetryOperation(renamed, "a".repeat(64)) }.exceptionOrNull() is GitHubRetryAllowanceExhausted)
            val file = requireNotNull(journal.retryStorageFile)
            file.writeText("corrupt")
            assertTrue(runCatching { GitHubRetryAllowance(file, binding).resumeOperation(root, Long.MAX_VALUE) }.exceptionOrNull() is GitHubRetryAllowanceExhausted)
            assertTrue(file.delete())
            val missing = GitHubRetryAllowance(file, binding, now = { 1000 })
            assertTrue(runCatching { missing.resumeOperation(root, Long.MAX_VALUE) }.exceptionOrNull() is GitHubRetryAllowanceExhausted)
            assertTrue(!file.exists())
            missing.operation("different-read", 10_000)
            assertTrue(runCatching { missing.resumeOperation(root, Long.MAX_VALUE) }.exceptionOrNull() is GitHubRetryAllowanceExhausted)
        }
    }

    @Test fun exactCompletedWakeReadRestoresWithTheCurrentFullJournalDigest() = runTest {
        withJournal { directory, binding, journal, saved ->
            val call = wakeCall()
            journal.enqueue(listOf(call))
            journal.execute(call) { AgentToolResult(call.callId, ToolResultContent.Text("Confirmed jobs"), false) }
            journal.recordLoopRound("run", 2)
            val currentDigest = requireNotNull(GitHubProviderReplayEvidence.journalDigest(journal.providerWaitReceipts()))
            val resumed = GitHubTransportToolCheckpoint.resolve(directory, 3, "3:11:profile", GitHubTransportWait.reference(saved), saved, true, nowMillis = 1000)
            assertEquals(binding, resumed.binding)
            assertEquals(currentDigest, resumed.journalDigest)
            assertTrue(saved["tool_journal_digest"] != JsonPrimitive(currentDigest))
            val restored = ToolBatchCheckpoint.forTurn(directory, 3, resumed.binding, persistent = true, expectedProviderJournalDigest = resumed.journalDigest)
            assertEquals(2, restored.loopRounds("run"))
            val retained = restored.recoverySnapshot().completedExchanges.flatMap { it.calls }
            assertEquals(listOf("observed", call.callId), retained.map { it.callId })
            assertEquals(currentDigest, GitHubProviderReplayEvidence.journalDigest(restored.providerWaitReceipts()))
        }
    }

    @Test fun appendProofRejectsDifferentCallsArgumentsExecutionAndMutatingRecipes() = runTest {
        for (scenario in listOf("another-call", "arguments", "execution", "mutating-recipe", "two-appends", "early")) {
            withJournal { directory, _, journal, saved ->
                val original = wakeCall()
                val call = when (scenario) {
                    "another-call" -> original.copy(callId = "another-call")
                    "arguments" -> original.copy(
                        arguments = buildJsonObject {
                            put("action", "jobs")
                            put("run_id", 8)
                        }
                    )
                    "execution" -> original.captureProviderInvocation().copy(name = "github_commit", arguments = buildJsonObject { put("action", "commit") })
                    "mutating-recipe" -> original.copy(name = "github_commit", arguments = buildJsonObject { put("action", "commit") })
                    else -> original
                }
                journal.enqueue(listOf(call))
                journal.execute(call) { AgentToolResult(call.callId, ToolResultContent.Text("Observed result"), false) }
                if (scenario == "two-appends") {
                    val other = original.copy(callId = "second-append")
                    journal.enqueue(listOf(other))
                    journal.execute(other) { AgentToolResult(other.callId, ToolResultContent.Text("Another result"), false) }
                }
                val checkpoint = if (scenario == "mutating-recipe") JsonObject(saved + ("call" to callDescriptor(call))) else saved
                val failure = refusal(directory, checkpoint, if (scenario == "early") 999 else 1000)
                assertEquals("PROVIDER_WAIT_CHECKPOINT_CHANGED", failure.code)
                assertEquals(JsonPrimitive(if (scenario == "early") "RESUME_DISALLOWED" else "TOOL_JOURNAL_CHANGED"), failure.correlation["checkpoint_mismatch_reason"])
            }
        }
    }

    @Test fun changedProtectedPrefixCannotBorrowTheExactReadAppend() = runTest {
        withJournal { directory, _, journal, saved ->
            val call = wakeCall()
            journal.enqueue(listOf(call))
            journal.execute(call) { AgentToolResult(call.callId, ToolResultContent.Text("Confirmed jobs"), false) }
            journal.compact()
            val file = directory.resolve("tool-batches/3").listFiles()!!.single { it.extension == "json" }
            val stored = Json.parseToJsonElement(file.readText()).jsonObject
            val entries = stored.getValue("entries").jsonObject
            val prior = entries.getValue("observed").jsonObject
            val result = prior.getValue("result").jsonObject
            val body = "Changed protected result"
            val changed = JsonObject(result + mapOf("body" to JsonPrimitive(body), "projectionSha256" to JsonPrimitive(dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook.digest(body))))
            file.writeText(JsonObject(stored + ("entries" to JsonObject(entries + ("observed" to JsonObject(prior + ("result" to changed)))))).toString())
            val failure = refusal(directory, saved)
            assertEquals("PROVIDER_WAIT_CHECKPOINT_CHANGED", failure.code)
            assertEquals(JsonPrimitive("TOOL_JOURNAL_CHANGED"), failure.correlation["checkpoint_mismatch_reason"])
        }
    }

    @Test fun pendingAndUnknownWakeResultsNeverQualifyAsACompletedReadAppend() = runTest {
        for (scenario in listOf("queued", "dispatched", "unknown", "unknown-phase", "unsettled-phase")) {
            withJournal { directory, _, journal, saved ->
                val call = wakeCall()
                journal.enqueue(listOf(call))
                when (scenario) {
                    "dispatched" -> runCatching { journal.execute(call) { error("Process stopped after dispatch") } }
                    "unknown" -> journal.execute(call) { AgentToolResult(call.callId, ToolResultContent.Text("Unknown outcome"), true, errorCode = "TOOL_OUTCOME_UNKNOWN") }
                    "unknown-phase", "unsettled-phase" -> journal.execute(call) {
                        AgentToolResult(call.callId, ToolResultContent.Text("Unsettled receipt"), true, errorCode = "READ_FAILED", executionReceipt = buildJsonObject { put("phase", if (scenario == "unknown-phase") "UNKNOWN_OUTCOME" else "DISPATCHED") })
                    }
                }
                val failure = refusal(directory, saved)
                assertEquals(if (scenario == "queued") "PROVIDER_WAIT_CHECKPOINT_CHANGED" else "PROVIDER_WAIT_OUTCOME_UNKNOWN", failure.code)
                assertEquals(JsonPrimitive(if (scenario == "queued") "TOOL_RESULTS_PENDING" else "TOOL_OUTCOME_UNKNOWN"), failure.correlation["checkpoint_mismatch_reason"])
            }
        }
    }

    @Test fun restartReusesTheOriginalSettledJournalAndRejectsChangedResults() = runTest {
        val directory = Files.createTempDirectory("github-transport-journal").toFile()
        val binding = "3:11:profile:original-authority"
        val journal = ToolBatchCheckpoint.forTurn(directory, 3, binding, persistent = true)
        try {
            val call = ProviderEvent.ToolCall(
                "observed",
                "github_ci",
                buildJsonObject {
                    put("action", "jobs")
                    put("run_id", 7)
                }
            )
            journal.enqueue(listOf(call))
            journal.execute(call) { AgentToolResult(call.callId, ToolResultContent.Text("Retained observation"), false) }
            val digest = requireNotNull(GitHubProviderReplayEvidence.journalDigest(journal.providerWaitReceipts()))
            val saved = descriptor(binding, digest)
            val reference = GitHubTransportWait.reference(saved)
            val resumed = GitHubTransportToolCheckpoint.resolve(directory, 3, "3:11:profile", reference, saved, true, nowMillis = 1000)
            assertEquals(binding, resumed.binding)
            assertEquals(digest, resumed.journalDigest)
            assertNull(resumed.evidenceDigest)
            val changed = call.copy(callId = "another-observation")
            journal.enqueue(listOf(changed))
            journal.execute(changed) { AgentToolResult(changed.callId, ToolResultContent.Text("Changed evidence"), false) }
            var refused = false
            try {
                GitHubTransportToolCheckpoint.resolve(directory, 3, "3:11:profile", reference, saved, true, nowMillis = 1000)
            } catch (failure: ProviderRecoveryFailure) {
                assertEquals("PROVIDER_WAIT_CHECKPOINT_CHANGED", failure.code)
                refused = true
            }
            assertTrue(refused)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun transportDescriptorCannotCrossSourceProfileOrDeadline() = runTest {
        val directory = Files.createTempDirectory("github-transport-boundary").toFile()
        try {
            val saved = descriptor("3:11:profile:original-authority", "b".repeat(64))
            val reference = GitHubTransportWait.reference(saved)
            for ((scope, now) in listOf("3:12:profile" to 1000L, "3:11:another-profile" to 1000L, "3:11:profile" to 5000L)) {
                var refused = false
                try {
                    GitHubTransportToolCheckpoint.resolve(directory, 3, scope, reference, saved, true, nowMillis = now)
                } catch (_: ProviderRecoveryFailure) {
                    refused = true
                }
                assertTrue(refused)
            }
            val altered = JsonObject(saved + ("retry_not_before_ms" to JsonPrimitive(1001)))
            var refused = false
            try {
                GitHubTransportToolCheckpoint.resolve(directory, 3, "3:11:profile", reference, altered, true, nowMillis = 1000)
            } catch (_: ProviderRecoveryFailure) {
                refused = true
            }
            assertTrue(refused)
        } finally {
            directory.deleteRecursively()
        }
    }

    private suspend fun withJournal(block: suspend (File, String, ToolBatchCheckpoint, JsonObject) -> Unit) {
        val directory = Files.createTempDirectory("github-transport-append").toFile()
        val binding = "3:11:profile:original-authority"
        try {
            val journal = ToolBatchCheckpoint.forTurn(directory, 3, binding, persistent = true)
            val call = ProviderEvent.ToolCall(
                "observed",
                "github_ci",
                buildJsonObject {
                    put("action", "jobs")
                    put("run_id", 7)
                }
            )
            journal.enqueue(listOf(call))
            journal.execute(call) { AgentToolResult(call.callId, ToolResultContent.Text("Retained observation"), false) }
            val digest = requireNotNull(GitHubProviderReplayEvidence.journalDigest(journal.providerWaitReceipts()))
            block(directory, binding, journal, descriptor(binding, digest))
        } finally {
            directory.deleteRecursively()
        }
    }

    private suspend fun refusal(directory: File, saved: JsonObject, now: Long = 1000): ProviderRecoveryFailure = try {
        GitHubTransportToolCheckpoint.resolve(directory, 3, "3:11:profile", GitHubTransportWait.reference(saved), saved, true, nowMillis = now)
        error("Changed or unsettled journal must be rejected")
    } catch (failure: ProviderRecoveryFailure) {
        failure
    }

    private fun retryWake(source: ProviderEvent.ToolCall): ProviderEvent.ToolCall {
        val binding = "a".repeat(64)
        val receiptId = "ev_" + dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook.digest(binding + "|" + source.callId).take(24)
        return source.copy(callId = "transport-wake-" + dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook.digest(binding + "|" + receiptId).take(24) + "-1")
    }

    private fun wakeCall() = ProviderEvent.ToolCall(
        "transport-wake-${"d".repeat(24)}-1",
        "github_ci",
        buildJsonObject {
            put("action", "jobs")
            put("run_id", 7)
        }
    )

    private fun callDescriptor(call: ProviderEvent.ToolCall) = buildJsonObject {
        put("call_id", call.callId)
        put("tool", call.name)
        put("arguments", call.arguments)
    }

    private fun descriptor(binding: String, digest: String) = buildJsonObject {
        put("schema", GitHubTransportCheckpoint.SCHEMA)
        put("binding", "a".repeat(64))
        put("state", "WAITING_TOOL_TRANSPORT")
        put("resume_allowed", true)
        put("request_replay_allowed", false)
        put("requires_reconciliation", false)
        put("task_deadline_at_ms", 5000)
        put("retry_not_before_ms", 1000)
        put("tool_checkpoint_binding", binding)
        put("tool_journal_digest", digest)
        put("call", callDescriptor(wakeCall()))
    }
}
