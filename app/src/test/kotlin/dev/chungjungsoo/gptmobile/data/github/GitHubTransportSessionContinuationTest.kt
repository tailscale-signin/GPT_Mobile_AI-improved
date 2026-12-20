package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentRunEvent
import dev.chungjungsoo.gptmobile.data.agent.AgentRunLimits
import dev.chungjungsoo.gptmobile.data.agent.AgentRunner
import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.GitHubProviderReplayEvidence
import dev.chungjungsoo.gptmobile.data.agent.GitHubTransportResumeContext
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolBatchCheckpoint
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.provider.withProviderGenerationAdmission
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class GitHubTransportSessionContinuationTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    @Test fun exactLiveVerificationReadUsesProofReserveAndOrdinaryAcquisitionCannot() = runBlocking {
        for (live in listOf(false, true)) {
            val binding = "c".repeat(64)
            val task = "Implement a source change and run its tests"
            val ci = GitHubOperationTool.definition("github_ci", "github_ci__selected")
            val tools = listOf(ci)
            var clock = 1000L
            val book = GitHubEvidenceBook(binding, "owner/repo", "main", setOf(ci.name, "github_write"), now = { clock })
            book.retainTaskContract(task, 1, tools, 20)
            book.observe(
                ProviderEvent.ToolCall("staged-work", "github_write", json("{}")),
                AgentToolResult("staged-work", ToolResultContent.Json(json("""{"status":"STAGED","stage_id":"owned-stage","committed":false}""")), false, dispatched = false)
            )
            val reserve = GitHubChecklistBudget.ordinaryVerificationReserve(20, GitHubChecklistBudget.actionableProofCriteria(book.snapshot().first, book.acceptedPromptContract(), null))
            assertEquals(2, reserve)
            val call = ProviderEvent.ToolCall("failed-jobs", ci.name, json("""{"action":"jobs","run_id":7,"commit_sha":"${"a".repeat(40)}","verify_live":$live}"""))
            book.observe(
                call,
                AgentToolResult(
                    call.callId,
                    ToolResultContent.Text("DNS unavailable"),
                    true,
                    errorCode = "DNS_RESOLUTION_FAILED",
                    dispatched = true,
                    executionReceipt = json("""{"schema":"github.dispatch.v1","phase":"READ_FAILED","requires_reconciliation":false,"mutation_requests":0,"accepted_mutations":0,"rejected_mutations":0,"unknown_mutations":0}""")
                )
            )
            var checkpoint: JsonObject? = null
            var planned: GitHubTransportWait.Plan? = null
            fun session(resume: JsonObject? = null, remaining: Int = 2) = GitHubVerifiedSession(
                object : AgentProviderSession {
                    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = error("Exact transport admission cannot enter a model round")
                },
                book, task, { 32_768 }, { error("Transport admission cannot verify a claim") }, {}, {},
                now = { clock }, authorizedTools = tools, remainingToolCalls = { remaining }, executionCallLimit = 20, transportResume = resume,
                deferTransportWait = { plan ->
                    planned = plan
                    checkpoint = GitHubTransportWait.checkpoint(plan, "tool-turn", "1".repeat(64), "run", 1)
                    ProviderEvent.Failed("Waiting for the exact read", errorCode = plan.failureCode, taskOutcome = "WAITING_FOR_CONNECTION")
                }
            )
            val deferred = session().deferTransportRecovery(emptyList())
            if (!live) {
                assertNull(deferred)
                assertNull(checkpoint)
                continue
            }
            assertNotNull(deferred)
            clock = requireNotNull(planned).retryAtMillis
            val resumed = session(requireNotNull(checkpoint))
            assertEquals(call.arguments, requireNotNull(resumed.requiredToolAction { tools }).arguments)
            val emitted = resumed.streamRound(tools, emptyList()).toList().filterIsInstance<ProviderEvent.ToolCall>().single()
            assertEquals(call.arguments, emitted.arguments)
            val exhausted = session(requireNotNull(checkpoint), 0)
            assertNull(exhausted.requiredToolAction { tools })
            assertEquals("GITHUB_TRANSPORT_RESUME_BLOCKED", exhausted.streamRound(tools, emptyList()).toList().filterIsInstance<ProviderEvent.Failed>().single().errorCode)
        }
    }

    @Test fun unavailableCallFinalizationCannotHideAnOwnedTransientReadWait() = runBlocking {
        val binding = "f".repeat(64)
        val task = "Inspect the repository source and identify a defect. Budget: 1 minute."
        val context = GitHubOperationTool.definition("github_context", "github_context__selected")
        val tools = listOf(context)
        val saved = mutableMapOf<String, JsonObject>()
        val book = GitHubEvidenceBook(binding, "owner/repo", "main", setOf(context.name), now = { 1000 }, load = { saved[it] }, save = { id, row -> saved[id] = row })
        book.retainTaskContract(task, 1, tools, 64)
        val failedRead = ProviderEvent.ToolCall("owned-read", context.name, json("""{"action":"status"}"""))
        book.observe(
            failedRead,
            AgentToolResult(
                failedRead.callId,
                ToolResultContent.Text("DNS unavailable"),
                true,
                errorCode = "DNS_RESOLUTION_FAILED",
                dispatched = true,
                executionReceipt = json("""{"schema":"github.dispatch.v1","phase":"READ_FAILED","requires_reconciliation":false,"mutation_requests":0,"accepted_mutations":0,"rejected_mutations":0,"unknown_mutations":0}""")
            )
        )
        var providerRounds = 0
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(
                ProviderEvent.ToolCall("unavailable-${++providerRounds}", "unregistered_read", json("{}")),
                ProviderEvent.Completed
            )
        }
        var scheduled: GitHubTransportWait.Plan? = null
        val verified = GitHubVerifiedSession(
            provider, book, task, { 32_768 }, { error("Transport wait must precede final claim verification") }, {}, {},
            now = { 1000 }, authorizedTools = tools, remainingToolCalls = { 63 }, executionCallLimit = 64,
            deferTransportWait = { plan ->
                scheduled = plan
                val reference = GitHubTransportWait.reference(GitHubTransportWait.checkpoint(plan, "saved-tool-turn", "1".repeat(64), "run", 2))
                ProviderEvent.Failed(
                    "Waiting for the owned GitHub read",
                    errorCode = plan.failureCode,
                    taskOutcome = "WAITING_FOR_CONNECTION",
                    providerLimit = ProviderLimitDecision(
                        "GITHUB", "profile", "model", plan.retryAtMillis, reference.key, "TOOL_TRANSPORT", false,
                        retrySource = GitHubTransportWait.RETRY_SOURCE, checkpointContinuationAllowed = true, gitHubTransportCheckpoint = reference
                    )
                )
            }
        )
        val executor = object : AgentTool {
            override val definition = context
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult = error("No new remote call is authorized by unavailable-tool proposals")
        }
        val events = AgentRunner(
            AgentRunLimits(maxToolCalls = 64, maxRounds = 16, githubTask = true, githubMode = true, githubTaskRequest = task),
            onToolResult = { call, result -> book.observe(call, result) },
            remainingTaskMillis = book::remainingTaskMillis
        ).run(verified, listOf(executor)).toList()
        // The second miss sets UNAVAILABLE_CALLS before the three-failure hook.
        // Parking must be evaluated even though finishBatch has requested a final response.
        assertEquals(2, providerRounds)
        val misses = events.filterIsInstance<AgentRunEvent.ToolFinished>()
        assertEquals(2, misses.size)
        assertTrue(misses.all { it.result.errorCode == "TOOL_NOT_AVAILABLE" && !it.result.dispatched })
        assertEquals(JsonPrimitive(true), misses.last().result.executionReceipt?.get("same_catalog_rejection"))
        val plan = requireNotNull(scheduled)
        assertEquals(2, plan.roundsUsed)
        assertEquals(failedRead.name, plan.call.name)
        assertEquals(failedRead.arguments, plan.call.arguments)
        assertEquals(61_000L, plan.taskDeadlineMillis)
        val failure = events.filterIsInstance<AgentRunEvent.Provider>().map { it.event }.filterIsInstance<ProviderEvent.Failed>().single()
        assertEquals("WAITING_FOR_CONNECTION", failure.taskOutcome)
        assertEquals("DNS_RESOLUTION_FAILED", failure.errorCode)
        assertFalse(events.any { it is AgentRunEvent.Provider && it.event is ProviderEvent.TextDelta })
    }

    @Test fun dnsFailureParksTheReviewBeforeBlockedPublicationAndRestoresItsExactRead() = runBlocking {
        val binding = "d".repeat(64)
        val task = "Review the latest PR branch. Budget: 1 minute."
        val checkpointFile = temporaryFolder.root.resolve("review-transport.json")
        val toolCheckpoint = ToolBatchCheckpoint(checkpointFile, "original-tool-turn")
        val pull = GitHubOperationTool.definition("github_pr", "github_pr__selected").copy(githubSelectedRepository = "owner/repo", githubSelectedRef = "main")
        val tools = listOf(pull)
        val saved = mutableMapOf<String, JsonObject>()
        var clock = 1000L
        var providerCalls = 0
        var generationChecks = 0
        var remoteCalls = 0
        var wait: JsonObject? = null
        val scheduled = mutableListOf<GitHubTransportWait.Plan>()
        fun book() = GitHubEvidenceBook(binding, "owner/repo", "main", setOf(pull.name), now = { clock }, load = { saved[it] }, save = { id, row -> saved[id] = row }, retainedIds = { saved.keys.filter { it.startsWith("ev_") } })
        fun session(book: GitHubEvidenceBook, resume: JsonObject? = null) = GitHubVerifiedSession(
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf<ProviderEvent>(ProviderEvent.Completed).also { providerCalls++ }
            }.withProviderGenerationAdmission {
                generationChecks++
                ProviderEvent.Failed("Provider quota unavailable", errorCode = "BILLING_UNAVAILABLE")
            },
            book, task, { 32_768 }, { error("A DNS outage cannot start claim verification") }, {}, {},
            now = { clock }, authorizedTools = tools, remainingToolCalls = { 64 - remoteCalls }, executionCallLimit = 64,
            transportResume = resume,
            deferTransportWait = { plan ->
                scheduled += plan
                val journal = requireNotNull(GitHubProviderReplayEvidence.journalDigest(toolCheckpoint.providerWaitReceipts()))
                val checkpoint = GitHubTransportWait.checkpoint(plan, toolCheckpoint.taskBinding, journal, "original-run", 7)
                wait = checkpoint
                val reference = GitHubTransportWait.reference(checkpoint)
                ProviderEvent.Failed(
                    "GitHub connectivity is unavailable; the exact saved read is waiting.",
                    errorCode = plan.failureCode,
                    taskOutcome = "WAITING_FOR_CONNECTION",
                    providerLimit = ProviderLimitDecision(
                        "GITHUB", "profile", "model", plan.retryAtMillis, reference.key, "TOOL_TRANSPORT", false,
                        retrySource = GitHubTransportWait.RETRY_SOURCE, checkpointContinuationAllowed = true, gitHubTransportCheckpoint = reference
                    ),
                    failureDetails = buildJsonObject {
                        put("recovery_state", "WAITING_FOR_CONNECTION")
                        put("resume_kind", GitHubTransportWait.RETRY_SOURCE)
                        put("request_replay_allowed", false)
                        put("resume_allowed", true)
                        put("retry_not_before_ms", plan.retryAtMillis)
                    }
                )
            }
        )
        val firstBook = book()
        firstBook.retainTaskContract(task, 1, tools, 64)
        assertEquals(60_000L, firstBook.remainingTaskMillis())
        val executor = object : AgentTool {
            override val definition = pull
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                assertEquals(1, requireNotNull(currentCoroutineContext()[GitHubRetryAllowance.OperationScope]).claim("/repos/owner/repo/pulls"))
                remoteCalls++
                return AgentToolResult(
                    callId,
                    ToolResultContent.Text("Name resolution failed"),
                    true,
                    errorCode = "DNS_RESOLUTION_FAILED",
                    dispatched = true,
                    executionReceipt = json("""{"schema":"github.dispatch.v1","phase":"READ_FAILED","requires_reconciliation":false,"mutation_requests":0,"accepted_mutations":0,"rejected_mutations":0,"unknown_mutations":0}""")
                )
            }
        }
        val events = AgentRunner(
            AgentRunLimits(maxToolCalls = 64, maxRounds = 16, githubTask = true, githubMode = true, githubTaskRequest = task),
            checkpoint = toolCheckpoint,
            onToolResult = { call, result -> firstBook.observe(call, result) },
            retryClockMillis = { clock },
            remainingTaskMillis = firstBook::remainingTaskMillis
        ).run(session(firstBook), listOf(executor)).toList()
        val failure = events.filterIsInstance<AgentRunEvent.Provider>().map { it.event }.filterIsInstance<ProviderEvent.Failed>().single()
        assertEquals("DNS_RESOLUTION_FAILED", failure.errorCode)
        assertEquals("WAITING_FOR_CONNECTION", failure.taskOutcome)
        assertNotNull(failure.providerLimit?.gitHubTransportCheckpoint)
        assertEquals(1, remoteCalls)
        assertEquals(0, providerCalls)
        assertEquals(0, generationChecks)
        val original = events.filterIsInstance<AgentRunEvent.ToolFinished>().single()
        val originalAllowance = requireNotNull(original.result.executionReceipt?.get("retry_allowance") as? JsonObject)
        assertEquals(JsonPrimitive(61_000L), originalAllowance["deadline_ms"])
        val originalRoot = (originalAllowance.getValue("root_operation") as JsonPrimitive).content
        assertEquals(JsonPrimitive(1), originalAllowance["physical_attempts"])
        assertEquals(originalRoot, toolCheckpoint.retainedRetryOperation(original.call))
        val initial = scheduled.single()
        assertTrue(initial.roundsUsed > 0)
        assertEquals(61_000L, initial.taskDeadlineMillis)
        assertFalse(events.any { it is AgentRunEvent.Provider && it.event is ProviderEvent.TextDelta })

        // A process restart revalidates receipt eligibility and can reorder JSON
        // keys. Those local proof projections must not corrupt the saved read identity.
        val restored = book().also { it.restore() }
        clock = initial.retryAtMillis - 1
        val earlySession = session(restored, requireNotNull(wait))
        assertEquals(initial.roundsUsed, earlySession.restoredLoopRounds())
        earlySession.observeLoopRound(initial.roundsUsed - 1)
        assertEquals(initial.roundsUsed, earlySession.restoredLoopRounds())
        val early = earlySession.streamRound(tools, emptyList()).toList()
        assertEquals("WAITING_FOR_CONNECTION", early.filterIsInstance<ProviderEvent.Failed>().single().taskOutcome)
        assertEquals(initial, scheduled.last())
        assertEquals(2, scheduled.size)
        assertEquals(1, remoteCalls)
        assertEquals(0, providerCalls)

        clock = initial.retryAtMillis
        val resumedBook = book().also { it.restore() }
        val resumed = session(resumedBook, requireNotNull(wait))
        assertEquals(initial.roundsUsed, resumed.restoredLoopRounds())
        assertEquals(initial.call, resumed.requiredToolAction { tools })
        val success = object : AgentTool {
            override val definition = pull
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                val allowance = requireNotNull(currentCoroutineContext()[GitHubRetryAllowance.OperationScope])
                assertEquals(originalAllowance["root_operation"], allowance.receipt()["root_operation"])
                assertEquals(originalAllowance["deadline_ms"], allowance.receipt()["deadline_ms"])
                assertEquals(2, allowance.claim("/repos/owner/repo/pulls"))
                remoteCalls++
                assertEquals(initial.call.callId, callId)
                assertEquals(initial.call.arguments, arguments)
                return AgentToolResult(callId, ToolResultContent.Json(json("""{"items":[{"number":2651,"state":"open"}],"has_more":false}""")), false)
            }
        }
        // Reopen the original journal and retry sidecar, as the owned transport wake does.
        // A new empty checkpoint must not grant this retained read another retry allowance.
        val reopened = ToolBatchCheckpoint(checkpointFile, toolCheckpoint.taskBinding)
        assertEquals(originalRoot, reopened.retainedRetryOperation(initial.call, binding))
        val completed = withContext(GitHubTransportResumeContext(GitHubTransportWait.reference(requireNotNull(wait)))) {
            AgentRunner(
                AgentRunLimits(maxToolCalls = 64, maxRounds = 16, githubTask = true, githubMode = true, githubTaskRequest = task),
                checkpoint = reopened,
                onToolResult = { call, result -> resumedBook.observe(call, result) },
                retryClockMillis = { clock },
                remainingTaskMillis = resumedBook::remainingTaskMillis
            ).run(resumed, listOf(success)).first { it is AgentRunEvent.ToolFinished && it.call.callId == initial.call.callId }
        } as AgentRunEvent.ToolFinished
        assertFalse(completed.result.isError)
        assertTrue(completed.result.dispatched)
        val resumedAllowance = requireNotNull(completed.result.executionReceipt?.get("retry_allowance") as? JsonObject)
        assertEquals(originalAllowance["root_operation"], resumedAllowance["root_operation"])
        assertEquals(originalAllowance["deadline_ms"], resumedAllowance["deadline_ms"])
        assertEquals(JsonPrimitive(2), resumedAllowance["physical_attempts"])
        assertEquals(JsonPrimitive(1), resumedAllowance["retries_used"])
        assertEquals(initial.roundsUsed + 1, resumed.restoredLoopRounds())
        assertEquals(2, remoteCalls)
        assertEquals(0, providerCalls)
        assertTrue(requireNotNull(resumedBook.remainingTaskMillis()) < 60_000)
        val afterCrash = book().also { it.restore() }
        assertEquals(GitHubTransportWait.Resume.Consumed, GitHubTransportWait.resume(requireNotNull(wait), binding, tools, afterCrash.snapshot().first, clock))
        val afterConsumed = session(afterCrash, requireNotNull(wait))
        val required = requireNotNull(afterConsumed.requiredToolAction { tools })
        assertEquals(JsonPrimitive("context"), required.arguments["action"])
        assertEquals(JsonPrimitive(2651), required.arguments["pull_number"])
        val next = requireNotNull(afterConsumed.streamRound(tools, emptyList()).toList().filterIsInstance<ProviderEvent.ToolCall>().singleOrNull())
        assertEquals(required, next)
        assertEquals(JsonPrimitive("context"), next.arguments["action"])
        assertEquals(JsonPrimitive(2651), next.arguments["pull_number"])
        assertEquals(0, generationChecks)
    }
}
