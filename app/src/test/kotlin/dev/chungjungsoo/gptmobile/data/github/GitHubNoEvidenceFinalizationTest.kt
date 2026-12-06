package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentRunTerminalDiagnostics
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.context.RequestCapacityException
import dev.chungjungsoo.gptmobile.data.context.TokenMeasurementKind
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubNoEvidenceFinalizationTest {
    private val task = "Inspect this repository and current branch, open pull requests, required checks, recent failures and outstanding review decisions. Report confirmed status, blockers and the next useful actions. Do not modify the repository."
    private val binding = "accepted-repository-task"
    private fun answer(text: String) = object : AgentProviderSession {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(ProviderEvent.TextDelta(text), ProviderEvent.Completed)
    }

    private class Store {
        val rows = linkedMapOf<String, JsonObject>()
        fun book(binding: String, trustedTools: Set<String> = emptySet()) = GitHubEvidenceBook(
            binding,
            "owner/repo",
            "main",
            trustedTools,
            now = { 1000L },
            load = { rows[it] },
            save = { key, value -> rows[key] = value },
            latestVerdict = { rows.entries.firstOrNull { it.key.startsWith("verification_current_") }?.value }
        )
    }

    @Test fun rejectedZeroReceiptPlanPublishesTypedCapacityAndAllSevenAcceptedRequirements() = runTest {
        val book = Store().book(binding)
        book.retainTaskContract(task, 1, emptyList(), 10)
        var published: JsonObject? = null
        val session = GitHubVerifiedSession(
            answer("PRIVATE_UNSUPPORTED_DRAFT"), book, task, { 0 },
            { error("The rejected plan cannot open a verifier") }, {}, {}, now = { 1000L },
            onPublication = { published = it }
        )
        val events = session.streamRound(emptyList(), emptyList()).toList()
        val failure = events.last() as ProviderEvent.Failed
        assertEquals("GITHUB_EXTRACTION_UNAVAILABLE", failure.errorCode)
        assertFalse(events.any { it is ProviderEvent.Completed || it is ProviderEvent.ToolCall })
        assertFalse(events.filterIsInstance<ProviderEvent.TextDelta>().any { "PRIVATE_UNSUPPORTED_DRAFT" in it.text })
        val report = requireNotNull(published)
        assertEquals(7, report["requirements"]?.jsonArray?.size)
        assertEquals(JsonPrimitive(false), report["completion_verified"])
        val observation = GitHubAcceptancePublicationEvidence.fields(report)
        assertEquals(JsonPrimitive("PLAN_INPUT_LIMIT"), observation["acceptance_extraction_observation"])
        assertEquals(JsonPrimitive(0), observation["acceptance_receipt_snapshot_count"])
        assertEquals(JsonPrimitive(0), observation["acceptance_extraction_input_limit_tokens"])
        assertFalse(GitHubEffectiveRecovery.resolve(report).verificationOnly)
        assertEquals("UPDATE_EXTRACTION_INPUT_CAPACITY", GitHubEffectiveRecovery.resolve(report).action)
        assertEquals(JsonPrimitive("UPDATE_EXTRACTION_INPUT_CAPACITY"), failure.failureDetails?.get("recovery_action"))
    }

    @Test fun explicitlyDisabledToolsBlockBeforeAnyPrimaryVerifierOrExplanationGeneration() = runTest {
        val book = Store().book(binding)
        book.retainTaskContract(task, 1, emptyList(), 10)
        val forbidden = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = error("Disabled repository work must not generate")
        }
        var report: JsonObject? = null
        val session = GitHubVerifiedSession(
            forbidden, book, task, { error("No claim plan is needed") },
            { error("No verifier request") }, {}, {}, now = { 1000L },
            onPublication = { report = it }, toolsExplicitlyDisabled = true,
            finalAnswerPolicy = FinalGitHubAnswerPolicy.MODEL_SUMMARY,
            openFinalExplanation = { error("No explanation request") }
        )
        assertEquals(null, session.requiredToolAction { error("Disabled tools cannot be acquired") })
        val events = session.streamRound(emptyList(), emptyList()).toList()
        val failure = events.last() as ProviderEvent.Failed
        assertEquals("REQUIRED_TOOL_CAPABILITY_UNAVAILABLE", failure.errorCode)
        assertEquals("BLOCKED", failure.taskOutcome)
        assertEquals(JsonPrimitive("TOOLS_DISABLED"), failure.failureDetails?.get("reason_code"))
        assertEquals(7, report?.get("requirements")?.jsonArray?.size)
        assertFalse(events.any { it is ProviderEvent.Completed || it is ProviderEvent.ToolCall })
        assertTrue(events.filterIsInstance<ProviderEvent.TextDelta>().any { "tools are disabled" in it.text })
    }

    @Test fun disabledToolsBlockNewPrimaryWorkWithPartialSavedReceiptsAndKeepUnknownWriteRecovery() = runTest {
        for (unknownWrite in listOf(false, true)) {
            val book = Store().book(binding, setOf("github_context", "github_pr"))
            book.retainTaskContract(task, 1, emptyList(), 10)
            val call = ProviderEvent.ToolCall(
                "earlier-operation",
                if (unknownWrite) "github_pr" else "github_context",
                buildJsonObject { put("action", if (unknownWrite) "merge" else "status") }
            )
            book.observe(
                call,
                AgentToolResult(
                    call.callId,
                    ToolResultContent.Json(buildJsonObject { put("branch", "main") }),
                    unknownWrite,
                    errorCode = "TOOL_OUTCOME_UNKNOWN".takeIf { unknownWrite },
                    dispatched = true
                )
            )
            if (unknownWrite) book.retainClaimBatches("saved-context", "saved-plan", "Unverified saved draft", listOf(null), listOf(setOf(GitHubRequestCompletion.id(GitHubRequestCompletion.requirements(task).first()))), pending = true)
            val before = book.snapshot().first
            val forbidden = object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = error("Saved partial input cannot enable a new primary request")
            }
            var report: JsonObject? = null
            val session = GitHubVerifiedSession(
                forbidden, book, task, { error("No fresh claim plan") },
                { error("No fresh verifier") }, {}, {}, now = { 1000L },
                onPublication = { report = it }, toolsExplicitlyDisabled = true, resumeClaimExtraction = unknownWrite,
                openExecutionContinuation = { error("No new execution request") }
            )
            val events = session.streamRound(emptyList(), emptyList()).toList()
            val failure = events.last() as ProviderEvent.Failed
            assertEquals(if (unknownWrite) "RECONCILIATION_REQUIRED" else "REQUIRED_TOOL_CAPABILITY_UNAVAILABLE", failure.errorCode)
            assertEquals(JsonPrimitive("BLOCKED_REPOSITORY_ATTEMPT_ONLY"), failure.failureDetails?.get("dispatch_scope"))
            assertFalse(events.any { it is ProviderEvent.Completed || it is ProviderEvent.ToolCall })
            assertEquals(before, book.snapshot().first)
            assertEquals(7, report?.get("requirements")?.jsonArray?.size)
            val text = events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text }
            assertTrue(text.contains("No new GitHub reads were performed in this attempt"))
            if (unknownWrite) {
                assertEquals(JsonPrimitive("RECONCILE_REMOTE_OUTCOME"), report?.get("stop_code"))
                assertEquals(JsonPrimitive(1), report?.get("execution_ledger")?.jsonObject?.get("unresolved_remote_outcomes"))
                assertEquals("RECONCILE_REMOTE_OUTCOME", GitHubEffectiveRecovery.resolve(requireNotNull(report)).action)
                assertTrue(text.contains("remote outcome unconfirmed"))
            }
        }
    }

    @Test fun aMissingSavedClaimDraftCannotBypassTheDisabledToolPrerequisite() = runTest {
        val book = Store().book(binding)
        book.retainTaskContract(task, 1, emptyList(), 10)
        val session = GitHubVerifiedSession(
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = error("Missing draft cannot fall through to primary work")
            },
            book, task, { error("No draft to extract") }, { error("No verifier") }, {}, {},
            now = { 1000L }, resumeClaimExtraction = true, toolsExplicitlyDisabled = true
        )
        val events = session.streamRound(emptyList(), emptyList()).toList()
        assertEquals("REQUIRED_TOOL_CAPABILITY_UNAVAILABLE", (events.last() as ProviderEvent.Failed).errorCode)
        assertFalse(events.any { it is ProviderEvent.ToolCall || it is ProviderEvent.Completed })
    }

    @Test fun aSavedClaimDraftWithoutUsefulNativeInputCannotBypassDisabledTools() = runTest {
        val book = Store().book(binding)
        book.retainTaskContract(task, 1, emptyList(), 10)
        book.retainClaimBatches("saved-context", "saved-plan", "Unverified saved draft", listOf(null), listOf(setOf(GitHubRequestCompletion.id(GitHubRequestCompletion.requirements(task).first()))), pending = true)
        val session = GitHubVerifiedSession(
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = error("A saved draft is not repository evidence")
            },
            book, task, { error("No useful saved input") }, { error("No verifier") }, {}, {},
            now = { 1000L }, resumeClaimExtraction = true, toolsExplicitlyDisabled = true
        )
        val events = session.streamRound(emptyList(), emptyList()).toList()
        assertEquals("REQUIRED_TOOL_CAPABILITY_UNAVAILABLE", (events.last() as ProviderEvent.Failed).errorCode)
        assertFalse(events.any { it is ProviderEvent.ToolCall || it is ProviderEvent.Completed })
    }

    @Test fun realRendererFaultKeepsCriteriaAndCausalRecoveryThroughRunAssessmentAndRestart() = runTest {
        val store = Store()
        val book = store.book(binding)
        book.retainTaskContract(task, 1, emptyList(), 10)
        var published: JsonObject? = null
        val session = GitHubVerifiedSession(
            answer("PRIVATE_UNSUPPORTED_DRAFT"), book, task,
            { throw ClassCastException("PRIVATE_BROKEN_RENDERER") },
            { error("The broken renderer cannot open a verifier") }, {}, {}, now = { 1000L },
            onPublication = { published = it }
        )
        val events = session.streamRound(emptyList(), emptyList()).toList()
        val text = events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text }
        assertTrue(text.contains("No repository observations were collected"))
        assertFalse(text.contains("saved evidence is still available"))
        assertFalse(text.contains("PRIVATE_"))
        val report = requireNotNull(published)
        assertEquals(7, report["requirements"]?.jsonArray?.size)
        assertTrue(report.getValue("requirements").jsonArray.all { it.jsonObject["acceptance_state"] == JsonPrimitive("BLOCKED") })
        val captured = GitHubRunAcceptance.capture(report, "run", 0, 1, 2)
        val assessment = requireNotNull(GitHubRunAcceptance.assess(captured, "run", 0, 1, 2, text))
        assertEquals(7, assessment.requiredCriteria)
        for (failure in listOf(null, ProfileFailureRecord("INCOMPLETE", true))) {
            val terminal = AgentRunTerminalDiagnostics.from(AgentRunStatus.PARTIAL, failure, assessment)
            assertEquals(GitHubVerificationFault.CODE, terminal.reason)
            assertEquals("verification", terminal.stage)
            assertEquals("INSPECT_VERIFICATION_FAILURE", terminal.recoveryAction)
            assertFalse(terminal.retryable)
        }
        val restored = store.book(binding)
        restored.restore()
        val restoredReport = requireNotNull(restored.diagnostic())
        assertEquals(report["requirements"], restoredReport["requirements"])
        assertEquals(report[GitHubCausalFailure.KEY], restoredReport[GitHubCausalFailure.KEY])
        assertFalse(GitHubEffectiveRecovery.resolve(restoredReport).verificationOnly)
    }

    @Test fun zeroReceiptPreparationFailureFinalizesTheExistingRunningCheckpointIdempotently() = runTest {
        val store = Store()
        val book = store.book(binding)
        book.retainTaskContract(task, 1, emptyList(), 10)
        book.retainProgress(task, emptyList())
        assertEquals(JsonPrimitive("RUNNING"), book.diagnostic()?.get("task_state"))
        val failure = GitHubVerificationPreparation.capacity(
            RequestCapacityException("CONTEXT_CAPACITY_EXCEEDED", "Corrective request cannot fit", 9000, 2250, 256, 8192, TokenMeasurementKind.UTF8_ESTIMATE)
        )
        val session = GitHubVerifiedSession(answer("unused"), book, task, { 8192 }, { error("No verifier") }, {}, {}, now = { 1000L })
        repeat(2) { assertEquals(listOf(failure), session.retainedFailureResponse(failure).toList()) }
        val current = requireNotNull(book.diagnostic())
        assertEquals(JsonPrimitive("BLOCKED"), current["task_state"])
        assertEquals(JsonPrimitive("CONTEXT_CAPACITY_EXCEEDED"), current["failure_code"])
        assertEquals(7, current["requirements"]?.jsonArray?.size)
        val restored = store.book(binding)
        restored.restore()
        assertEquals(current["requirements"], restored.diagnostic()?.get("requirements"))
        assertEquals(JsonPrimitive("BLOCKED"), restored.diagnostic()?.get("task_state"))
    }

    @Test fun planOnlyAnswerCannotAnnounceResumptionBeforeCorrectiveCapacityAdmission() = runTest {
        val store = Store()
        val book = store.book(binding)
        book.retainTaskContract(task, 1, emptyList(), 10)
        val progress = mutableListOf<String>()
        var primaryRounds = 0
        val primary = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) =
                flowOf(ProviderEvent.TextDelta("I will inspect this repository next"), ProviderEvent.Completed).also { primaryRounds++ }
        }
        val session = GitHubVerifiedSession(
            primary, book, task, { error("No extraction after failed corrective preparation") },
            { error("No verifier") }, {}, { progress += it }, now = { 1000L },
            remainingToolCalls = { 10 }, executionCallLimit = 10,
            openExecutionContinuation = { error("The rejected corrective request cannot be opened") },
            continuationBudget = { GitHubContinuationBudget(1, 256, "", emptyList(), 0) }
        )
        val unavailable = AgentToolDefinition("unavailable_reader", "Unavailable repository reader", JsonObject(emptyMap()))
        val events = session.streamRound(listOf(unavailable), emptyList()).toList()
        val failure = events.last() as ProviderEvent.Failed
        assertEquals(1, primaryRounds)
        assertEquals("CONTEXT_CAPACITY_EXCEEDED", failure.errorCode)
        assertEquals("BLOCKED", failure.taskOutcome)
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("dispatched"))
        assertEquals(JsonPrimitive("REJECTED_CORRECTIVE_REQUEST_ONLY"), failure.failureDetails?.get("dispatch_scope"))
        assertFalse(events.any { it is ProviderEvent.Completed || it is ProviderEvent.ToolCall })
        assertFalse(progress.any { "Resuming the accepted task" in it || "Continuing the first unfinished" in it })
        assertEquals(JsonPrimitive("BLOCKED"), book.diagnostic()?.get("task_state"))
        assertEquals(7, book.diagnostic()?.get("requirements")?.jsonArray?.size)
        val restored = store.book(binding)
        restored.restore()
        assertEquals(JsonPrimitive("BLOCKED"), restored.diagnostic()?.get("task_state"))
    }

    @Test fun usefulEmptyReadCanBeVerifiedButZeroUntrustedOrFailedReceiptsCannot() {
        val contract = contract()
        val raw = buildJsonObject {
            put("failure_code", GitHubVerificationFault.CODE)
            put("task_outcome", "PARTIAL")
            put("evidence_retention_complete", true)
            put("retryable_without_new_input", false)
        }
        val read = buildJsonObject {
            put("trusted", true)
            put("success", true)
            put("result", buildJsonObject { put("items", JsonArray(emptyList())) })
        }
        for ((receipt, eligible) in listOf(
            null to false,
            read to true,
            JsonObject(read + ("trusted" to JsonPrimitive(false))) to false,
            JsonObject(read + ("success" to JsonPrimitive(false))) to false,
            JsonObject(read + ("verification_eligible" to JsonPrimitive(false))) to false
        )) {
            val report = GitHubVerificationCheckpoint.prepare(raw, contract, binding, receipt?.let { mapOf("read" to it) }.orEmpty())
            assertEquals(eligible, GitHubEffectiveRecovery.resolve(report).verificationOnly)
            assertFalse(GitHubEffectiveRecovery.resolve(report).continueWork)
            val otherTask = JsonObject(report + ("binding" to JsonPrimitive("different-task")))
            assertFalse(GitHubEffectiveRecovery.resolve(otherTask).verificationOnly)
        }
    }

    private fun contract() = buildJsonObject {
        put("schema", "github.task-contract.v1")
        put("binding", binding)
        put("request_digest", GitHubEvidenceBook.digest(task))
        put("acceptance_criteria", JsonArray(GitHubRequestCompletion.requirements(task).map(::JsonPrimitive)))
    }
}
