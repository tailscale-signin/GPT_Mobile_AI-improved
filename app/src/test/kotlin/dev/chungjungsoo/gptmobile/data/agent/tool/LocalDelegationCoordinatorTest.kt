package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.delegation.DelegationFallback
import dev.chungjungsoo.gptmobile.data.delegation.DelegationReviewMode
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.ModelDelegationSettings
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalDelegationCoordinatorTest {
    @Test fun ultraDeliversEachRoleOnceWithoutToolsAndRetainsTheCritique() = runTest {
        val critic = target.copy(uid = "critic", model = "qwen3-8b")
        val planner = target.copy(uid = "planner", model = "llama-3.2-3b")
        val pool = listOf(target, critic, planner)
        val team = dev.chungjungsoo.gptmobile.data.model.UltraAgentSettings(enabled = true, plannerUid = planner.uid, analystUid = target.uid, criticUid = critic.uid, outputTokens = 256)
        val active = dev.chungjungsoo.gptmobile.data.delegation.UltraAgentPolicy.resolve(config.copy(maxLocalModelCalls = 3), team, source, pool).policy
        val calls = mutableListOf<String>()
        val coordinator = LocalDelegationCoordinator(
            source,
            { active },
            { pool },
            { _, _, _ -> error("Team cannot inherit tools") },
            generateWithProgress = { _, _, _, _, _ -> error("Team cannot inherit tools") },
            generateTextWithProgress = { worker, task, cap, _, _ ->
                calls += worker.uid
                assertTrue(kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.delegation.UltraAgentDispatch] != null)
                assertEquals(256, cap)
                when (worker) {
                    planner -> "Check option constraints"
                    target -> {
                        assertTrue(task.contains("Check option constraints"))
                        "Candidate result"
                    }
                    critic -> {
                        assertTrue(task.contains("Check option constraints"))
                        assertTrue(task.contains("Candidate result"))
                        "Corrected finding with an unresolved caveat."
                    }
                    else -> error("Unexpected team member")
                }
            }
        )
        val answer = coordinator.prepare("Analyze the supplied options", listOf(tool()), "team", automatic = true)
        assertEquals(listOf(planner.uid, target.uid, critic.uid), calls)
        assertEquals(LocalResearchOutcome.SUCCESS, answer.outcome)
        assertTrue(answer.handoff.contains("Corrected finding"))
        assertTrue(runCatching { coordinator.delegate(target, "Repeat", 256, emptyList(), "repeat") }.isFailure)
        assertEquals(3, calls.size)
    }

    @Test fun ultraRequiredReviewRejectsTheBriefWithoutReplayingAnyRole() = runTest {
        val writer = source.copy(model = "gpt-4.1", apiUrl = "https://api.openai.com")
        val analyst = writer.copy(uid = "analyst", model = "gpt-4.1-mini")
        val critic = writer.copy(uid = "critic", model = "gpt-5")
        val reviewer = writer.copy(uid = "reviewer", model = "gpt-5-mini")
        val pool = listOf(analyst, critic, reviewer)
        val settings = dev.chungjungsoo.gptmobile.data.model.UltraAgentSettings(enabled = true, analystUid = analyst.uid, criticUid = critic.uid)
        val input = config.withRemoteWorkersAllowed(true).copy(maxLocalModelCalls = 3, reviewMode = dev.chungjungsoo.gptmobile.data.delegation.DelegationReviewMode.REQUIRED)
        val policy = dev.chungjungsoo.gptmobile.data.delegation.UltraAgentPolicy.resolve(input, settings, writer, pool).policy
        val calls = mutableListOf<String>()
        val coordinator = LocalDelegationCoordinator(
            writer,
            { policy },
            { pool },
            { _, _, _ -> error("Unexpected worker route") },
            generateTextWithProgress = { worker, _, _, _, _ ->
                calls += worker.uid
                "Rejected draft"
            },
            generateReviewerWithProgress = { worker, _, _, _, _ ->
                calls += worker.uid
                """{"review_score":0,"verdict":"REJECT","issues":["No source"],"corrections":null}"""
            }
        )
        val result = coordinator.prepare("Analyze the options", emptyList(), "review", automatic = true)
        assertEquals(listOf(analyst.uid, critic.uid, reviewer.uid), calls)
        assertEquals(LocalResearchOutcome.NO_USEFUL_OUTPUT, result.outcome)
        assertFalse(result.handoff.contains("Rejected draft"))
    }

    @Test fun ultraStopsThePlanWhenConsentIsRevokedDuringAnalysis() = runTest {
        val critic = target.copy(uid = "critic", model = "other-model")
        val pool = listOf(target, critic)
        val team = dev.chungjungsoo.gptmobile.data.model.UltraAgentSettings(enabled = true, analystUid = target.uid, criticUid = critic.uid)
        val policy = dev.chungjungsoo.gptmobile.data.delegation.UltraAgentPolicy.resolve(config, team, source, pool).policy
        var authorized = true
        var calls = 0
        val coordinator = LocalDelegationCoordinator(
            source,
            { policy },
            { pool },
            { _, _, _ -> error("Unexpected worker route") },
            generateTextWithProgress = { _, _, _, _, _ ->
                calls++
                authorized = false
                "Discard this late answer"
            },
            beforeDispatch = { authorized }
        )
        val result = coordinator.prepare("Analyze the options", emptyList(), "revocation", automatic = true)
        assertEquals(1, calls)
        assertEquals(LocalResearchOutcome.NO_USEFUL_OUTPUT, result.outcome)
        assertFalse(result.handoff.contains("Discard this late answer"))
    }

    @Test fun ultraSpecialistSharesOneObservedReadWithReasoningAndCritique() = runTest {
        val reader = target.copy(uid = "reader", model = "reader-model", apiUrl = "http://192.168.1.3:8080")
        val critic = target.copy(uid = "critic", model = "critic-model")
        val pool = listOf(target, reader, critic)
        val team = dev.chungjungsoo.gptmobile.data.model.UltraAgentSettings(
            enabled = true,
            analystUid = target.uid,
            criticUid = critic.uid,
            crawlerUid = reader.uid,
            allowReadOnlyTools = true
        )
        val policy = dev.chungjungsoo.gptmobile.data.delegation.UltraAgentPolicy.resolve(config.copy(maxLocalModelCalls = 4), team, source, pool).policy
        val reads = mutableListOf<String>()
        val scores = mutableListOf<Int>()
        val coordinator = LocalDelegationCoordinator(
            source,
            { policy },
            { pool },
            { _, _, _ -> error("Unexpected fallback") },
            generateWithProgress = { worker, _, _, _, _ ->
                reads += worker.uid
                val scope = requireNotNull(kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.delegation.UltraAgentDispatch])
                scope.retain("read_url", "Observed sample contained 41 people.")
                assertTrue(scope.reserveAnswer())
                "Finding: sample | 41 | Observed sample contained 41 people."
            },
            generateTextWithProgress = { _, task, _, _, _ ->
                assertTrue(task.contains("Observed crawler result"))
                "The reported sample included 41 people."
            },
            onEvent = { event -> event.contributionScore?.let(scores::add) }
        )
        val read = tool().copy(
            connectionUid = null,
            shareableReadOnly = true,
            realToolName = "read_url",
            operationEffect = dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect.READ_ONLY
        )
        val result = coordinator.prepare("Inspect the provided article", listOf(read), "read", automatic = true)
        assertEquals(LocalResearchOutcome.SUCCESS, result.outcome)
        assertEquals(listOf(reader.uid), reads)
        assertEquals(3, scores.size)
        assertTrue(scores.first() > scores.last())
    }

    @Test fun ultraResumesAnEmptyReadOnceWithoutAdvertisingToolsAgain() = runTest {
        val reader = target.copy(uid = "resume-reader", model = "reader-model", apiUrl = "http://192.168.1.3:8080")
        val critic = target.copy(uid = "resume-critic", model = "critic-model")
        val pool = listOf(target, reader, critic)
        val team = dev.chungjungsoo.gptmobile.data.model.UltraAgentSettings(
            enabled = true,
            analystUid = target.uid,
            criticUid = critic.uid,
            crawlerUid = reader.uid,
            allowReadOnlyTools = true
        )
        val policy = dev.chungjungsoo.gptmobile.data.delegation.UltraAgentPolicy.resolve(config.copy(maxLocalModelCalls = 4), team, source, pool).policy
        var reads = 0
        val writers = mutableListOf<String>()
        val passage = "The article reported a sample of 41."
        val coordinator = LocalDelegationCoordinator(
            source,
            { policy },
            { pool },
            { _, _, _ -> error("Unexpected fallback") },
            generateWithProgress = { _, _, _, _, _ ->
                reads++
                val scope = requireNotNull(kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.delegation.UltraAgentDispatch])
                scope.retain("read_url", passage)
                ""
            },
            generateTextWithProgress = { profile, prompt, _, _, _ ->
                writers += profile.uid
                assertTrue(prompt.contains(passage))
                "Finding: sample | 41 | $passage"
            }
        )
        val read = tool().copy(
            connectionUid = null,
            shareableReadOnly = true,
            realToolName = "read_url",
            operationEffect = dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect.READ_ONLY
        )
        val result = coordinator.prepare("Inspect the article", listOf(read), "resume", automatic = true)
        assertEquals(1, reads)
        assertEquals(listOf(reader.uid, target.uid, critic.uid), writers)
        assertEquals(LocalResearchOutcome.SUCCESS, result.outcome)
    }

    @Test fun ultraOnlySchedulesReserveForOpenObjectives() = runTest {
        val reserve = target.copy(uid = "reserve", model = "reconciliation-model")
        val critic = target.copy(uid = "critic", model = "checking-model")
        val pool = listOf(target, reserve, critic)
        val team = dev.chungjungsoo.gptmobile.data.model.UltraAgentSettings(
            enabled = true,
            analystUid = target.uid,
            criticUid = critic.uid,
            resolverUid = reserve.uid
        )
        val policy = dev.chungjungsoo.gptmobile.data.delegation.UltraAgentPolicy.resolve(config.copy(maxLocalModelCalls = 3), team, source, pool).policy
        for (open in listOf(true, false)) {
            val workers = mutableListOf<String>()
            val coordinator = LocalDelegationCoordinator(
                source,
                { policy },
                { pool },
                { _, _, _ -> error("Unexpected fallback") },
                generateTextWithProgress = { worker, task, _, _, _ ->
                    workers += worker.uid
                    if (worker == reserve) assertTrue(task.contains("Open objective: Missing date"))
                    if (worker == target && open) "Gap: Missing date" else "Supported finding with limitations."
                }
            )
            val result = coordinator.prepare("Check this date", emptyList(), "reserve", automatic = true)
            assertEquals(LocalResearchOutcome.SUCCESS, result.outcome)
            assertEquals(if (open) listOf(target.uid, reserve.uid, critic.uid) else listOf(target.uid, critic.uid), workers)
        }
    }

    @Test fun cancellationOfParallelSpecialistsLeavesNoRunningWorkersOrCritic() = runTest {
        val researcher = target.copy(uid = "search", model = "search-model", apiUrl = "http://192.168.1.3:8080")
        val reader = researcher.copy(uid = "reader", model = "reading-model", apiUrl = "http://192.168.1.4:8080")
        val critic = target.copy(uid = "critic", model = "checking-model")
        val pool = listOf(researcher, reader, target, critic)
        val team = dev.chungjungsoo.gptmobile.data.model.UltraAgentSettings(
            enabled = true,
            analystUid = target.uid,
            criticUid = critic.uid,
            researcherUid = researcher.uid,
            crawlerUid = reader.uid
        )
        val policy = dev.chungjungsoo.gptmobile.data.delegation.UltraAgentPolicy.resolve(
            config.copy(maxLocalModelCalls = 4, maxConcurrentDelegates = 2),
            team,
            source,
            pool,
            dev.chungjungsoo.gptmobile.data.delegation.UltraAgentPolicy.Demand(suppliedPage = true)
        ).policy
        val started = mutableSetOf<String>()
        val stopped = mutableSetOf<String>()
        val both = kotlinx.coroutines.CompletableDeferred<Unit>()
        val coordinator = LocalDelegationCoordinator(
            source,
            { policy },
            { pool },
            { _, _, _ -> error("Unexpected fallback") },
            generateTextWithProgress = { worker, _, _, _, _ ->
                started += worker.uid
                if (started.size == 2) both.complete(Unit)
                try {
                    kotlinx.coroutines.awaitCancellation()
                } finally {
                    stopped += worker.uid
                }
            }
        )
        val job = async { coordinator.prepare("Study https://example.org", emptyList(), "cancel-pair", automatic = true) }
        kotlinx.coroutines.withTimeout(1000) { both.await() }
        job.cancel()
        job.join()
        assertEquals(setOf("search", "reader"), started)
        assertEquals(started, stopped)
    }

    @Test fun ultraPairsDistinctGatewayRoutesOnlyWhenIndependentAndPermitted() = runTest {
        val researcher = target.copy(uid = "search", model = "search-model", apiUrl = "http://192.168.1.3:8080")
        val reader = researcher.copy(uid = "reader", model = "reading-model", apiUrl = "http://192.168.1.4:8080")
        val critic = target.copy(uid = "critic", model = "checking-model")
        val team = dev.chungjungsoo.gptmobile.data.model.UltraAgentSettings(
            enabled = true,
            analystUid = target.uid,
            criticUid = critic.uid,
            researcherUid = researcher.uid,
            crawlerUid = reader.uid
        )
        val demand = dev.chungjungsoo.gptmobile.data.delegation.UltraAgentPolicy.Demand(suppliedPage = true)
        for (mode in listOf("independent", "limited", "same-route", "needs-discovery")) {
            val pool = listOf(target, researcher, if (mode == "same-route") reader.copy(apiUrl = researcher.apiUrl) else reader, critic)
            val policy = dev.chungjungsoo.gptmobile.data.delegation.UltraAgentPolicy.resolve(
                config.copy(maxLocalModelCalls = 4, maxConcurrentDelegates = if (mode == "limited") 1 else 2),
                team,
                source,
                pool,
                demand.copy(suppliedPage = mode != "needs-discovery")
            ).policy
            policy.taskPlan.validate()
            var inFlight = 0
            var peak = 0
            val finished = mutableListOf<String>()
            val coordinator = LocalDelegationCoordinator(
                source,
                { policy },
                { pool },
                { _, _, _ -> error("Unexpected fallback") },
                generateTextWithProgress = { worker, prompt, _, _, _ ->
                    inFlight++
                    peak = maxOf(peak, inFlight)
                    if (worker == target) {
                        assertTrue(prompt.indexOf("search contribution") >= 0)
                        assertTrue(prompt.indexOf("reader contribution") > prompt.indexOf("search contribution"))
                        assertEquals(2, finished.size)
                    }
                    delay(if (worker.uid == "search") 100 else 10)
                    inFlight--
                    finished += worker.uid
                    worker.uid + " contribution to this task."
                }
            )
            val result = coordinator.prepare("Research https://example.org", emptyList(), "pair", automatic = true)
            assertEquals(LocalResearchOutcome.SUCCESS, result.outcome)
            assertEquals(mode, if (mode == "independent") 2 else 1, peak)
            assertEquals(4, finished.distinct().size)
            assertEquals("critic", finished.last())
        }
    }

    @Test fun ultraSelectedProfileCanPerformBoundedSelfChecksWithoutDelegatingToAnotherProfile() = runTest {
        val team = dev.chungjungsoo.gptmobile.data.model.UltraAgentSettings(enabled = true, maxAgents = 2)
        val pool = listOf(target)
        val policy = dev.chungjungsoo.gptmobile.data.delegation.UltraAgentPolicy.resolve(config, team, target, pool).policy
        val stages = mutableListOf<String>()
        val coordinator = LocalDelegationCoordinator(
            target,
            { policy },
            { pool },
            { _, _, _ -> error("Unexpected fallback") },
            generateTextWithProgress = { worker, _, _, _, _ ->
                assertEquals(target, worker)
                val scope = requireNotNull(kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.delegation.UltraAgentDispatch])
                stages += scope.role
                "Bounded feedback for the writer."
            }
        )
        assertTrue(coordinator.researchAvailable())
        val result = coordinator.prepare("Check the solution", emptyList(), "same-profile", automatic = true)
        assertEquals(LocalResearchOutcome.SUCCESS, result.outcome)
        assertEquals(listOf("analyst", "critic"), stages)
        assertTrue(result.handoff.contains("not independent verification"))
        assertTrue(coordinator.reviewerScoresSnapshot().isEmpty())
    }

    @Test fun ultraFailedOptionalReaderReassignsTheGapAndKeepsTheUsefulBrief() = runTest {
        val reader = target.copy(uid = "reader", model = "reading-model")
        val reserve = target.copy(uid = "reserve", model = "gap-model")
        val critic = target.copy(uid = "critic", model = "critic-model")
        val pool = listOf(target, reserve, reader, critic)
        val team = dev.chungjungsoo.gptmobile.data.model.UltraAgentSettings(
            enabled = true,
            analystUid = target.uid,
            criticUid = critic.uid,
            crawlerUid = reader.uid,
            resolverUid = reserve.uid
        )
        val policy = dev.chungjungsoo.gptmobile.data.delegation.UltraAgentPolicy.resolve(config.copy(maxLocalModelCalls = 4), team, source, pool).policy
        val invoked = mutableListOf<String>()
        val coordinator = LocalDelegationCoordinator(
            source,
            { policy },
            { pool },
            { _, _, _ -> error("Unexpected fallback") },
            generateTextWithProgress = { profile, prompt, _, _, _ ->
                invoked += profile.uid
                when (profile) {
                    reader -> "[UNVERIFIED] No readable source."
                    reserve -> {
                        assertTrue(prompt.contains("Missing crawler deliverable"))
                        "Report the gap without repeating the read."
                    }
                    else -> "The available evidence supports a partial answer."
                }
            }
        )
        val result = coordinator.prepare("Inspect the source", emptyList(), "partial", automatic = true)
        assertEquals(LocalResearchOutcome.PARTIAL_USEFUL, result.outcome)
        assertEquals(listOf(reader.uid, target.uid, reserve.uid, critic.uid), invoked)
        assertTrue(result.handoff.contains("crawler"))
        assertTrue(result.handoff.contains("partial answer"))
    }

    @Test fun automaticRoutinePreparationDoesNotInspectProfilesOrStartWorkers() = runTest {
        val automatic = config.copy(
            selectionMode = dev.chungjungsoo.gptmobile.data.delegation.WorkerSelectionMode.AUTOMATIC,
            targetProfileUid = "",
            deepResearch = dev.chungjungsoo.gptmobile.data.model.DeepResearchSettings(enabled = false)
        )
        val coordinator = LocalDelegationCoordinator(
            source,
            { automatic },
            { error("Routine automatic preparation must not inspect or load a helper") },
            { _, _, _ -> error("Routine automatic preparation must not start a model") },
            nowMs = { error("No preparation deadline is started for skipped work") }
        )
        val result = coordinator.prepare("Rewrite: Thank you for your help.", emptyList(), "routine", automatic = true)
        assertEquals(LocalResearchOutcome.NO_RESEARCH_NEEDED, result.outcome)
        assertEquals("", result.handoff)
        assertEquals(0, result.pagesRead)
    }

    @Test fun gatewayCompletionRepairExhaustionCannotRestartTheIdenticalChild() = runTest {
        var calls = 0
        val coordinator = LocalDelegationCoordinator(source, { config.copy(researchEnabled = false, localRetryLimit = 5, fallbackToAnotherProfile = false) }, { listOf(target) }, { _, _, _ ->
            calls++
            error("PROVIDER_PAYLOAD_ERROR: Backend exhausted the output allowance without a usable completion. code=completion_repair_budget_exhausted · retryable=false")
        })
        assertNull(coordinator.executeTask(target, "Extract the supplied source", 512))
        assertEquals(1, calls)
    }

    @Test fun unknownChildOutcomeStopsRetriesAndApprovedFallbackUntilReconciled() = runTest {
        var calls = 0
        val fallback = target.copy(uid = "unknown-outcome-fallback")
        val coordinator = LocalDelegationCoordinator(source, { config.copy(researchEnabled = false, localRetryLimit = 5, fallbackToAnotherProfile = true) }, { listOf(target, fallback) }, { _, _, _ ->
            calls++
            error("GATEWAY_OUTCOME_UNKNOWN: inspect the saved job before retrying")
        })
        assertTrue(runCatching { coordinator.executeTask(target, "Apply selected changes", 512) }.exceptionOrNull()?.message.orEmpty().contains("GATEWAY_OUTCOME_UNKNOWN"))
        assertTrue(runCatching { coordinator.executeTask(fallback, "Apply a smaller change", 512) }.exceptionOrNull()?.message.orEmpty().contains("GATEWAY_OUTCOME_UNKNOWN"))
        assertEquals(1, calls)
    }

    @Test fun deterministicReasoningFailureStopsBeforeIdenticalRetries() = runTest {
        var calls = 0
        val coordinator = LocalDelegationCoordinator(
            source,
            { config.copy(researchEnabled = false, localRetryLimit = 5, fallbackToAnotherProfile = false) },
            { listOf(target) },
            { _, _, _ ->
                calls++
                error("REASONING_OFF_UNSUPPORTED: choose Auto")
            }
        )
        assertNull(coordinator.executeTask(target, "Extract the supplied source", 512))
        assertEquals(1, calls)
    }

    @Test fun `full task that exceeds available input is rejected before dispatch`() = runTest {
        var calls = 0
        val coordinator = LocalDelegationCoordinator(
            source,
            { config.copy(researchEnabled = false, fallbackToAnotherProfile = false) },
            { listOf(target) },
            { _, _, _ ->
                calls++
                "must not dispatch"
            },
            inputBudget = { _, _ -> 1000 }
        )
        val result = coordinator.executeTask(target, "Original goal ".repeat(500) + "NEVER publish", 256)
        assertNull(result)
        assertEquals(0, calls)
    }

    @Test fun inputCapacityIsTokensAndThePhysicalChildKeepsThatCeiling() = runTest {
        val task = "evidence ".repeat(180)
        var calls = 0
        val coordinator = LocalDelegationCoordinator(
            source,
            { config.copy(researchEnabled = false, fallbackToAnotherProfile = false) },
            { listOf(target) },
            { _, _, _ -> error("Expected the bounded child transport") },
            generateWithProgress = { _, prompt, output, input, _ ->
                calls++
                assertEquals(task, prompt)
                assertTrue(prompt.length > 1000)
                assertEquals(1000, input)
                val actualRequest = prompt + DelegatedRequestPrompt.systemPrompt("delegate", output)
                assertTrue(dev.chungjungsoo.gptmobile.data.context.ContextBudgetService.estimate(actualRequest) <= input)
                "Complete evidence"
            },
            inputBudget = { _, _ -> 1000 }
        )
        assertEquals("Complete evidence", coordinator.executeTask(target, task, 256))
        assertEquals(1, calls)
    }

    @Test fun systemPromptCannotConsumeUnreservedContextAfterTaskAdmission() = runTest {
        var calls = 0
        val coordinator = LocalDelegationCoordinator(
            source,
            { config.copy(researchEnabled = false, fallbackToAnotherProfile = false) },
            { listOf(target) },
            { _, _, _ ->
                calls++
                "must not dispatch"
            },
            inputBudget = { _, _ -> 1000 }
        )
        // The task alone fits 1000 estimated tokens; its real system prompt does not.
        val task = "a".repeat(2900)
        assertTrue(dev.chungjungsoo.gptmobile.data.context.ContextBudgetService.estimate(task) <= 1000)
        assertNull(coordinator.executeTask(target, task, 256))
        assertEquals(0, calls)
    }

    @Test fun customPlanRequiresReviewBeforeReturningOrReusingAComparison() = runTest {
        val writer = source.copy(model = "gpt-4.1", apiUrl = "https://api.openai.com")
        val worker = writer.copy(uid = target.uid, model = "gpt-4.1-mini")
        val reviewer = writer.copy(uid = "separate", model = "gpt-5-mini")
        val step = dev.chungjungsoo.gptmobile.data.delegation.DelegationPlanStep(
            "compare",
            dev.chungjungsoo.gptmobile.data.delegation.DelegationTemplate.Role.STRUCTURED_COMPARISON,
            workerUid = worker.uid
        )
        val policy = config.withRemoteWorkersAllowed(true).copy(
            taskPlan = dev.chungjungsoo.gptmobile.data.delegation.DelegationTaskPlan(steps = listOf(step)),
            reviewMode = DelegationReviewMode.REQUIRED,
            reviewerProfileUid = reviewer.uid,
            reviewerRetryLimit = 0
        ).normalized()
        var saved: dev.chungjungsoo.gptmobile.data.research.ResearchSnapshot? = null
        val journal = object : dev.chungjungsoo.gptmobile.data.research.ResearchJournal {
            override suspend fun load() = saved
            override suspend fun save(snapshot: dev.chungjungsoo.gptmobile.data.research.ResearchSnapshot) {
                saved = snapshot
            }
            override fun stopRequested() = false
        }
        val calls = mutableListOf<String>()
        fun run(active: ModelDelegationSettings, available: List<PlatformV2>, pass: Boolean) = LocalDelegationCoordinator(
            writer,
            { active },
            { available },
            { profile, _, _ ->
                calls += profile.uid
                "Unreviewed draft."
            },
            generateReviewerWithProgress = { profile, _, _, _, _ ->
                calls += profile.uid
                if (pass) {
                    """{"review_score":96,"verdict":"CORRECTED","issues":[],"corrections":"Corrected comparison."}"""
                } else {
                    "malformed"
                }
            },
            researchJournal = journal
        )
        val team = listOf(worker, reviewer)
        val task = "Compare the supplied documents"
        val missing = run(policy, listOf(worker), true).prepare(task, emptyList(), "missing")
        assertEquals(LocalResearchOutcome.FAILED, missing.outcome)
        val short = run(policy.copy(maxLocalModelCalls = 1), team, true).prepare(task, emptyList(), "short")
        assertEquals(LocalResearchOutcome.FAILED, short.outcome)
        assertTrue(calls.isEmpty())
        saved = null
        val twoSteps = policy.copy(
            taskPlan = policy.taskPlan.copy(steps = listOf(step, step.copy(id = "check", dependsOn = listOf(step.id)))),
            maxLocalModelCalls = 3
        )
        val insufficient = run(twoSteps, team, true).prepare(task, emptyList(), "underfunded")
        assertEquals(LocalResearchOutcome.FAILED, insufficient.outcome)
        assertTrue("at least 4 specialist calls" in insufficient.handoff)
        assertTrue(calls.isEmpty())
        assertNull(saved)
        val failed = run(policy, team, false).prepare(task, emptyList(), "malformed")
        assertEquals(LocalResearchOutcome.FAILED, failed.outcome)
        assertTrue(failed.handoff.startsWith("[REVIEW_REJECTED]"))
        assertFalse("Unreviewed draft" in failed.handoff)
        assertTrue(saved?.delegationPlan?.steps?.single()?.output.isNullOrEmpty())
        assertEquals(listOf(worker.uid, reviewer.uid), calls)

        saved = null
        calls.clear()
        val done = run(policy, team, true).prepare(task, emptyList(), "pass")
        assertEquals(LocalResearchOutcome.SUCCESS, done.outcome)
        assertTrue("Corrected comparison." in done.handoff)
        assertFalse("Unreviewed draft" in done.handoff)
        val resumed = run(policy, team, true).prepare(task, emptyList(), "resume")
        assertEquals(done.handoff, resumed.handoff)
        val checkpoint = requireNotNull(saved?.delegationPlan)
        assertEquals(2, checkpoint.reservedCalls)
        val legacy = checkpoint.steps.single().copy(reason = null, output = "Unreviewed legacy draft.")
        saved = saved?.copy(delegationPlan = checkpoint.copy(steps = listOf(legacy)))
        val blocked = run(policy, team, true).prepare(task, emptyList(), "legacy")
        assertEquals(LocalResearchOutcome.FAILED, blocked.outcome)
        assertFalse("Unreviewed legacy draft" in blocked.handoff)
        assertEquals(listOf(worker.uid, reviewer.uid), calls)
    }

    @Test fun customPlanChecksThePinnedWorkerAndStepBudgetBeforeAutomaticPreparation() = runTest {
        val step = dev.chungjungsoo.gptmobile.data.delegation.DelegationPlanStep(
            "compare",
            dev.chungjungsoo.gptmobile.data.delegation.DelegationTemplate.Role.STRUCTURED_COMPARISON,
            workerUid = target.uid,
            outputTokens = 257
        )
        var active = config.copy(
            taskPlan = dev.chungjungsoo.gptmobile.data.delegation.DelegationTaskPlan(steps = listOf(step)),
            approvedWorkerUids = listOf(target.uid),
            targetProfileUid = "removed",
            fallbackToAnotherProfile = false,
            maxOutputTokens = 512
        ).normalized()
        val probes = mutableListOf<Pair<String, Int>>()
        val calls = mutableListOf<String>()
        val coordinator = LocalDelegationCoordinator(
            source,
            { active },
            { listOf(target) },
            { profile, _, _ ->
                calls += profile.uid
                "Prepared comparison."
            },
            inputBudget = { profile, cap ->
                probes += profile.uid to cap
                if (cap <= 257) 6000 else 0
            }
        )
        assertTrue(coordinator.researchAvailable())
        assertEquals(listOf(target.uid to 257), probes)
        assertTrue(calls.isEmpty())
        val result = coordinator.prepare("Compare these documents", emptyList(), "custom", automatic = true)
        assertEquals(LocalResearchOutcome.SUCCESS, result.outcome)
        assertEquals(listOf(target.uid), calls)
        probes.clear()
        active = active.copy(approvedWorkerUids = emptyList())
        assertFalse(coordinator.researchAvailable())
        assertTrue(probes.isEmpty())
    }

    @Test fun customReviewRevocationDiscardsLateResultAndLeavesNoReviewedCheckpoint() = runTest {
        val writer = source.copy(model = "gpt-4.1", apiUrl = "https://api.openai.com")
        val worker = writer.copy(uid = "worker", model = "gpt-4.1-mini")
        val reviewer = writer.copy(uid = "reviewer", model = "gpt-5-mini")
        val step = dev.chungjungsoo.gptmobile.data.delegation.DelegationPlanStep(
            "compare",
            dev.chungjungsoo.gptmobile.data.delegation.DelegationTemplate.Role.STRUCTURED_COMPARISON,
            workerUid = worker.uid
        )
        val admitted = config.withRemoteWorkersAllowed(true).copy(
            taskPlan = dev.chungjungsoo.gptmobile.data.delegation.DelegationTaskPlan(steps = listOf(step)),
            targetProfileUid = "",
            approvedWorkerUids = listOf(worker.uid),
            reviewMode = DelegationReviewMode.REQUIRED
        ).normalized()
        for (withdrawn in listOf(admitted.copy(approvedWorkerUids = emptyList()), admitted.copy(reviewMode = DelegationReviewMode.OFF).normalized())) {
            var live = admitted
            var saved: dev.chungjungsoo.gptmobile.data.research.ResearchSnapshot? = null
            val journal = object : dev.chungjungsoo.gptmobile.data.research.ResearchJournal {
                override suspend fun load() = saved
                override suspend fun save(snapshot: dev.chungjungsoo.gptmobile.data.research.ResearchSnapshot) {
                    saved = snapshot
                }
                override fun stopRequested() = false
            }
            val calls = mutableListOf<String>()
            val coordinator = LocalDelegationCoordinator(
                writer,
                { admitted },
                { listOf(worker, reviewer) },
                { profile, _, _ ->
                    calls += profile.uid
                    "Private comparison."
                },
                generateReviewerWithProgress = { profile, _, _, _, _ ->
                    calls += profile.uid
                    live = withdrawn
                    """{"review_score":98,"verdict":"CORRECTED","issues":[],"corrections":"Late correction."}"""
                },
                beforeDispatch = { dev.chungjungsoo.gptmobile.data.delegation.UltraAgentPolicy.stillAllowed(admitted, live, null) },
                researchJournal = journal
            )
            val result = coordinator.prepare("Compare draft A with draft B", emptyList(), "revoked")
            assertEquals(listOf(worker.uid, reviewer.uid), calls)
            assertEquals(LocalResearchOutcome.FAILED, result.outcome)
            assertTrue(result.handoff, "INTERRUPTED" in result.handoff)
            assertFalse("Private comparison" in result.handoff || "Late correction" in result.handoff)
            assertTrue(coordinator.reviewerScoresSnapshot().isEmpty())
            val checkpoint = requireNotNull(saved?.delegationPlan)
            assertEquals(2, checkpoint.reservedCalls)
            assertTrue(checkpoint.steps.single().output.isEmpty())
        }
    }

    @Test fun completedPlansCannotReturnDraftsOrRewriteTheJournalAfterRevocation() = runTest {
        val critic = target.copy(uid = "critic", model = "other-model")
        val pool = listOf(target, critic)
        val team = dev.chungjungsoo.gptmobile.data.model.UltraAgentSettings(enabled = true, analystUid = target.uid, criticUid = critic.uid)
        val ultra = dev.chungjungsoo.gptmobile.data.delegation.UltraAgentPolicy.resolve(config, team, source, pool).policy
        val step = dev.chungjungsoo.gptmobile.data.delegation.DelegationPlanStep(
            "extract",
            dev.chungjungsoo.gptmobile.data.delegation.DelegationTemplate.Role.STRUCTURED_COMPARISON,
            workerUid = target.uid
        )
        val custom = config.normalized().copy(taskPlan = dev.chungjungsoo.gptmobile.data.delegation.DelegationTaskPlan(steps = listOf(step)))
        for (active in listOf(ultra, custom)) {
            var saved: dev.chungjungsoo.gptmobile.data.research.ResearchSnapshot? = null
            var calls = 0
            var authorized = true
            var stopped = false
            val journal = object : dev.chungjungsoo.gptmobile.data.research.ResearchJournal {
                override suspend fun load() = saved
                override suspend fun save(snapshot: dev.chungjungsoo.gptmobile.data.research.ResearchSnapshot) {
                    saved = snapshot
                }
                override fun stopRequested() = stopped
            }
            fun coordinator() = LocalDelegationCoordinator(
                source,
                { active },
                { pool },
                { _, _, _ -> error("Unexpected tool-enabled worker") },
                generateTextWithProgress = { _, _, _, _, _ ->
                    calls++
                    "Private retained answer."
                },
                researchJournal = journal,
                beforeDispatch = { authorized }
            )
            val task = "Analyze the supplied evidence"
            val completed = coordinator().prepare(task, emptyList(), "first")
            assertEquals(LocalResearchOutcome.SUCCESS, completed.outcome)
            assertTrue(completed.handoff, "Private retained answer." in completed.handoff)
            val checkpoint = requireNotNull(saved)
            authorized = false
            val denied = coordinator().prepare(task, emptyList(), "revoked")
            authorized = true
            stopped = true
            val held = coordinator().prepare(task, emptyList(), "stopped")
            stopped = false
            val canceled = coordinator().apply { cancelDelegation() }.prepare(task, emptyList(), "canceled")
            for (blocked in listOf(denied, held, canceled)) {
                assertEquals(LocalResearchOutcome.NO_USEFUL_OUTPUT, blocked.outcome)
                assertFalse("Private retained answer." in blocked.handoff)
            }
            assertTrue(saved === checkpoint)
            assertEquals(active.taskPlan.steps.size, calls)
        }
    }

    @Test fun revokedReviewerCannotPublishALateScoreOrCorrection() = runTest {
        val writer = source.copy(model = "gpt-4.1", apiUrl = "https://api.openai.com")
        val worker = writer.copy(uid = target.uid, model = "gpt-4.1-mini")
        val reviewer = writer.copy(uid = "reviewer", model = "gpt-5-mini")
        val policy = config.withRemoteWorkersAllowed(true).copy(reviewMode = DelegationReviewMode.REQUIRED, reviewerProfileUid = reviewer.uid).normalized()
        for (change in listOf("stop", "profile", "cloud")) {
            var permitted = true
            var active = policy
            var pool = listOf(worker, reviewer)
            var reviews = 0
            val coordinator = LocalDelegationCoordinator(
                writer,
                { active },
                { pool },
                { _, _, _ -> "Private draft." },
                beforeDispatch = { permitted },
                generateReviewerWithProgress = { _, _, _, _, _ ->
                    reviews++
                    when (change) {
                        "stop" -> permitted = false
                        "profile" -> pool = listOf(worker, reviewer.copy(apiUrl = "https://other.invalid"))
                        "cloud" -> active = policy.withRemoteWorkersAllowed(false)
                    }
                    """{"review_score":97,"verdict":"CORRECTED","issues":[],"corrections":"Late correction."}"""
                }
            )
            val result = coordinator.executeTask(worker, "Compare samples", 256).orEmpty()
            assertTrue(change, result.startsWith("[REVIEW_REJECTED]"))
            assertFalse("Private draft." in result || "Late correction." in result)
            assertTrue(coordinator.reviewerScoresSnapshot().isEmpty())
            assertEquals(1, reviews)
        }
    }

    @Test fun customPlanResearchUsesRemainingTimeEvenAfterDeviceUptime() = runTest {
        val step = dev.chungjungsoo.gptmobile.data.delegation.DelegationPlanStep("research", workerUid = target.uid)
        val active = config.normalized().copy(
            taskPlan = dev.chungjungsoo.gptmobile.data.delegation.DelegationTaskPlan(steps = listOf(step)),
            processingOwnership = 0,
            preparationTimeoutSeconds = 30,
            deepResearch = config.deepResearch.copy(enabled = false),
            reviewMode = DelegationReviewMode.OFF
        )
        val calls = mutableListOf<String>()
        val coordinator = LocalDelegationCoordinator(
            source,
            { active },
            { listOf(target) },
            { _, _, _ -> error("Unexpected legacy generation") },
            generateTextWithProgress = { _, _, _, _, _ ->
                calls += "plan"
                delay(2_000)
                """{"queries":[],"urls":[]}"""
            },
            generateWithProgress = { _, _, _, _, _ ->
                calls += "answer"
                "Read the two provided samples side by side."
            },
            nowMs = { 86_400_000L + testScheduler.currentTime }
        )
        val result = coordinator.prepare("Explain how to compare samples", emptyList(), "uptime")
        assertEquals(LocalResearchOutcome.SUCCESS, result.outcome)
        assertEquals(listOf("plan", "answer"), calls)
        assertTrue(result.handoff, "two provided samples" in result.handoff)
    }

    @Test fun customPlanRejectsOversizedTasksBeforeDispatch() = runTest {
        val step = dev.chungjungsoo.gptmobile.data.delegation.DelegationPlanStep(
            "compare",
            dev.chungjungsoo.gptmobile.data.delegation.DelegationTemplate.Role.STRUCTURED_COMPARISON,
            workerUid = target.uid
        )
        val active = config.normalized().copy(
            taskPlan = dev.chungjungsoo.gptmobile.data.delegation.DelegationTaskPlan(steps = listOf(step)),
            maxInputCharacters = 1000
        )
        val sent = mutableListOf<String>()
        val coordinator = LocalDelegationCoordinator(source, { active }, { listOf(target) }, { _, prompt, _ ->
            sent += prompt
            "Compared."
        })
        val task = "a".repeat(990) + "KEEP FINAL"
        val blocked = coordinator.prepare(task + "!", emptyList(), "oversized")
        assertEquals(LocalResearchOutcome.FAILED, blocked.outcome)
        assertTrue(blocked.handoff, "1000" in blocked.handoff)
        assertTrue(sent.isEmpty())
        val accepted = coordinator.prepare(task, emptyList(), "exact")
        assertEquals(LocalResearchOutcome.SUCCESS, accepted.outcome)
        assertTrue(sent.single().contains(task))
    }

    @Test fun lowBatteryPausesPinnedRolesWithoutConsumingTheTeamAllowance() = runTest {
        val critic = target.copy(uid = "critic", model = "other-model")
        val pool = listOf(target, critic)
        val team = dev.chungjungsoo.gptmobile.data.model.UltraAgentSettings(enabled = true, analystUid = target.uid, criticUid = critic.uid)
        val policy = dev.chungjungsoo.gptmobile.data.delegation.UltraAgentPolicy.resolve(config.copy(lowBatteryThresholdPercent = 20), team, source, pool).policy
        val sent = mutableListOf<String>()
        var battery = 20
        var dropAfterAnalysis = false
        fun coordinator() = LocalDelegationCoordinator(
            source,
            { policy },
            { pool },
            { _, _, _ -> error("Unexpected fallback") },
            batteryPercent = { battery },
            generateTextWithProgress = { profile, _, _, _, _ ->
                sent += profile.uid
                if (dropAfterAnalysis) battery = 20
                "A supported finding."
            }
        )
        val run = coordinator()
        run.prepare("Compare the options", emptyList(), "low", automatic = true)
        assertTrue(sent.isEmpty())
        battery = 21
        val ready = run.prepare("Compare the options", emptyList(), "ready", automatic = true)
        assertEquals(LocalResearchOutcome.SUCCESS, ready.outcome)
        assertEquals(listOf(target.uid, critic.uid), sent)
        sent.clear()
        dropAfterAnalysis = true
        coordinator().prepare("Compare the options", emptyList(), "drop", automatic = true)
        assertEquals(listOf(target.uid), sent)
    }

    @Test fun queuedBatteryDropPreservesTheLastCallAndUnknownBatteryStillAllowsWork() = runTest {
        var battery: Int? = 16
        var pause = true
        var calls = 0
        val active = config.normalized().copy(maxLocalModelCalls = 1, lowBatteryThresholdPercent = 15)
        val coordinator = LocalDelegationCoordinator(
            source,
            { active },
            { listOf(target) },
            { _, _, _ ->
                calls++
                "Response"
            },
            batteryPercent = { battery },
            beforeDispatch = {
                if (pause) battery = 15
                true
            }
        )
        assertNull(coordinator.executeTask(target, "Queued", 256))
        assertEquals(0, calls)
        pause = false
        battery = null
        assertEquals("Response", coordinator.executeTask(target, "Available", 256))
        assertEquals(1, calls)
    }

    @Test fun requiredReviewWithholdsTheDraftIfTheBatteryDropsBeforeReview() = runTest {
        val writer = source.copy(model = "gpt-4.1", apiUrl = "https://api.openai.com")
        val worker = writer.copy(uid = target.uid, model = "gpt-4.1-mini")
        val reviewer = writer.copy(uid = "reviewer", model = "gpt-5-mini")
        val active = config.withRemoteWorkersAllowed(true).copy(
            reviewMode = DelegationReviewMode.REQUIRED,
            reviewerProfileUid = reviewer.uid,
            lowBatteryThresholdPercent = 15
        )
        var battery = 16
        var reviews = 0
        val coordinator = LocalDelegationCoordinator(
            writer,
            { active },
            { listOf(worker, reviewer) },
            { _, _, _ ->
                battery = 15
                "Private draft."
            },
            batteryPercent = { battery },
            generateReviewerWithProgress = { _, _, _, _, _ ->
                reviews++
                """{"review_score":95,"verdict":"PASS","issues":[],"corrections":null}"""
            }
        )
        val result = coordinator.executeTask(worker, "Check evidence", 256).orEmpty()
        assertEquals(0, reviews)
        assertTrue(result, result.startsWith("[REVIEW_REJECTED]"))
        assertFalse(result.contains("Private draft."))
    }

    @Test fun customPlanValidatesReviewedClaimsWithoutTreatingScoresAsJson() = runTest {
        val writer = source.copy(model = "gpt-4.1", apiUrl = "https://api.openai.com")
        val worker = writer.copy(uid = target.uid, model = "gpt-4.1-mini")
        val reviewer = writer.copy(uid = "separate", model = "gpt-5-mini")
        val contract = dev.chungjungsoo.gptmobile.data.delegation.DelegationStepContract(outputSchema = dev.chungjungsoo.gptmobile.data.delegation.DelegationOutputSchema.EVIDENCE_CLAIMS)
        val step = dev.chungjungsoo.gptmobile.data.delegation.DelegationPlanStep("claims", dev.chungjungsoo.gptmobile.data.delegation.DelegationTemplate.Role.DOCUMENT_EXTRACTION, workerUid = worker.uid, contract = contract)
        val policy = config.withRemoteWorkersAllowed(true).copy(
            taskPlan = dev.chungjungsoo.gptmobile.data.delegation.DelegationTaskPlan(steps = listOf(step)),
            reviewMode = DelegationReviewMode.REQUIRED,
            reviewerProfileUid = reviewer.uid,
            reviewerRetryLimit = 0
        ).normalized()
        val coordinator = LocalDelegationCoordinator(
            writer,
            { policy },
            { listOf(worker, reviewer) },
            { _, _, _ -> """{"findings":"Limited data","claims":[{"id":"one","claim":"One reported claim"}]}""" },
            generateReviewerWithProgress = { _, _, _, _, _ -> """{"review_score":91,"verdict":"PASS","issues":[],"corrections":null}""" }
        )
        val result = coordinator.prepare("Check document claims", emptyList(), "contract")
        assertEquals(LocalResearchOutcome.SUCCESS, result.outcome)
        assertTrue(result.handoff, "delegation.claims.v1" in result.handoff)
        assertEquals(listOf(91), coordinator.reviewerScoresSnapshot())
    }

    @Test fun completedPlanStepsSurviveCancellationWithoutReplenishingCalls() = runTest {
        val stepA = dev.chungjungsoo.gptmobile.data.delegation.DelegationPlanStep("a", dev.chungjungsoo.gptmobile.data.delegation.DelegationTemplate.Role.DOCUMENT_EXTRACTION)
        val stepB = stepA.copy(id = "b", dependsOn = listOf("a"))
        val policy = config.normalized().copy(taskPlan = dev.chungjungsoo.gptmobile.data.delegation.DelegationTaskPlan(steps = listOf(stepA, stepB)), reviewerEnabled = false, maxLocalModelCalls = 3)
        var saved: dev.chungjungsoo.gptmobile.data.research.ResearchSnapshot? = null
        val journal = object : dev.chungjungsoo.gptmobile.data.research.ResearchJournal {
            override suspend fun load() = saved
            override suspend fun save(snapshot: dev.chungjungsoo.gptmobile.data.research.ResearchSnapshot) {
                saved = snapshot
            }
            override fun stopRequested() = false
        }
        var calls = 0
        fun coordinator() = LocalDelegationCoordinator(source, { policy }, { listOf(target) }, { _, _, _ ->
            calls++
            if (calls == 2) throw kotlinx.coroutines.CancellationException("process interrupted")
            "Supported fixture fact [S1]."
        }, researchJournal = journal)
        try {
            coordinator().prepare("Extract the supplied fixture", emptyList(), "first")
        } catch (_: kotlinx.coroutines.CancellationException) { }
        assertEquals(dev.chungjungsoo.gptmobile.data.delegation.PlanStepState.COMPLETE, saved?.delegationPlan?.steps?.first()?.status)
        coordinator().prepare("Extract the supplied fixture", emptyList(), "resumed")
        assertEquals(3, calls)
        assertEquals(3, saved?.delegationPlan?.reservedCalls)
        assertTrue(saved?.delegationPlan?.steps?.all { it.status == dev.chungjungsoo.gptmobile.data.delegation.PlanStepState.COMPLETE } == true)
    }

    @Test fun failedDependencyDoesNotPreventIndependentPlanDeliverable() = runTest {
        val missing = dev.chungjungsoo.gptmobile.data.delegation.DelegationPlanStep("missing", dev.chungjungsoo.gptmobile.data.delegation.DelegationTemplate.Role.DOCUMENT_EXTRACTION, workerUid = "unavailable-profile")
        val dependent = missing.copy(id = "dependent", workerUid = "", dependsOn = listOf("missing"))
        val independent = missing.copy(id = "independent", workerUid = "", instruction = "Extract independent fixture")
        val policy = config.normalized().copy(taskPlan = dev.chungjungsoo.gptmobile.data.delegation.DelegationTaskPlan(steps = listOf(missing, dependent, independent)), reviewerEnabled = false)
        var calls = 0
        val coordinator = LocalDelegationCoordinator(source, { policy }, { listOf(target) }, { _, prompt, _ ->
            calls++
            assertTrue(prompt.contains("Extract independent fixture"))
            "Independent result survives."
        })
        val result = coordinator.prepare("Extract fixture facts", emptyList(), "independent")
        assertEquals(1, calls)
        assertTrue(result.handoff.contains("Step missing: FAILED"))
        assertTrue(result.handoff.contains("Step dependent: PENDING"))
        assertTrue(result.handoff.contains("Step independent: COMPLETE"))
        assertTrue(result.handoff.contains("Independent result survives."))
    }

    @Test fun invalidPlanDeliverableDoesNotEraseIndependentSuccess() = runTest {
        val contract = dev.chungjungsoo.gptmobile.data.delegation.DelegationStepContract(outputSchema = dev.chungjungsoo.gptmobile.data.delegation.DelegationOutputSchema.EVIDENCE_CLAIMS)
        val invalid = dev.chungjungsoo.gptmobile.data.delegation.DelegationPlanStep("invalid", dev.chungjungsoo.gptmobile.data.delegation.DelegationTemplate.Role.DOCUMENT_EXTRACTION, contract = contract)
        val independent = invalid.copy(id = "valid", contract = dev.chungjungsoo.gptmobile.data.delegation.DelegationStepContract())
        val policy = config.normalized().copy(taskPlan = dev.chungjungsoo.gptmobile.data.delegation.DelegationTaskPlan(steps = listOf(invalid, independent)), reviewerEnabled = false)
        var calls = 0
        val coordinator = LocalDelegationCoordinator(source, { policy }, { listOf(target) }, { _, _, _ ->
            calls++
            if (calls == 1) "This prose does not satisfy the claims contract." else "Independent retained facts."
        })
        val result = coordinator.prepare("Extract fixture facts", emptyList(), "contracts")
        assertEquals(2, calls)
        assertTrue(result.handoff.contains("Step invalid: FAILED"))
        assertTrue(result.handoff.contains("Step valid: COMPLETE"))
        assertFalse(result.handoff.contains("This prose does not satisfy"))
    }

    @Test fun latePlanOutputIsNotCommittedAfterObjectiveChanges() = runTest {
        val step = dev.chungjungsoo.gptmobile.data.delegation.DelegationPlanStep("late", dev.chungjungsoo.gptmobile.data.delegation.DelegationTemplate.Role.DOCUMENT_EXTRACTION)
        val policy = config.normalized().copy(taskPlan = dev.chungjungsoo.gptmobile.data.delegation.DelegationTaskPlan(steps = listOf(step)), reviewerEnabled = false)
        var current = true
        val coordinator = LocalDelegationCoordinator(source, { policy }, { listOf(target) }, { _, _, _ ->
            current = false
            "OBSOLETE_CHILD_RESULT"
        }, beforeDispatch = { current })
        val result = coordinator.prepare("Original fixture objective", emptyList(), "late")
        assertTrue(result.handoff.contains("INTERRUPTED"))
        assertFalse(result.handoff.contains("OBSOLETE_CHILD_RESULT"))
    }

    @Test fun `unavailable reviewer preserves evidence without a rejected verdict`() = runTest {
        val coordinator = LocalDelegationCoordinator(
            source,
            { config.copy(reviewerEnabled = true, reviewerProfileUid = "missing-reviewer") },
            { listOf(target) },
            { _, _, _ -> "Useful retained evidence [S1]." }
        )
        val result = coordinator.executeTask(target, "French history", 512).orEmpty()
        assertEquals(DelegateReviewState.UNAVAILABLE, delegateReviewState(result))
        assertFalse(result.contains("REVIEW_REJECTED"))
        assertTrue(result.contains("Useful retained evidence"))
        assertTrue(coordinator.reviewerScoresSnapshot().isEmpty())
    }

    @Test fun `reasoning only output limit charges all observed failed usage and stops unchanged dispatch`() = runTest {
        var calls = 0
        val coordinator = LocalDelegationCoordinator(
            source,
            { config.copy(researchEnabled = false, localRetryLimit = 5) },
            { listOf(target) },
            { _, _, _ ->
                calls++
                throw DelegateGenerationException(DelegateFailureKind.OUTPUT_LIMIT, "reached its output limit", 381, 2956, 3337, true)
            }
        )
        assertNull(coordinator.executeTask(target, "French history", 2048))
        assertEquals(1, calls)
        assertEquals(3337L, coordinator.computeStats().failedTokens)
    }

    @Test
    fun `automatic shopping preparation uses product capable worker at partial ownership`() = runTest {
        var calls = 0
        val task = "Find headphones on Amazon.ca under $100"
        val productTool = AmazonSearchTool({ error("No live provider requests in this fixture") })
        val tools = listOf(ResolvedAgentTool(productTool, "shopping", "Amazon", AmazonSearchTool.SEARCH, productTool.definition.name))
        val coordinator = LocalDelegationCoordinator(
            source,
            { config.copy(researchEnabled = true, automaticResearch = true, processingOwnership = 25) },
            { listOf(target) },
            { _, _, _ -> error("Unexpected legacy generation") },
            generateWithProgress = { _, prompt, _, _, _ ->
                calls++
                assertTrue(prompt.contains(task))
                "Product facts from the enabled shopping tool."
            },
            generateTextWithProgress = { _, _, _, _, _ -> error("Generic web preparation must not replace product lookup") }
        )
        val result = coordinator.prepare(task, tools, "shopping-preparation", automatic = true)
        assertEquals(LocalResearchOutcome.SUCCESS, result.outcome)
        assertTrue(result.handoff.contains("Product facts"))
        assertEquals(1, calls)
    }

    @Test
    fun `Amazon shopping uses tool capable worker without generic web preparation`() = runTest {
        var calls = 0
        val task = "Find headphones on Amazon.ca under $100"
        val productTool = AmazonSearchTool({ error("The worker fixture does not make live provider requests") })
        val tools = listOf(ResolvedAgentTool(productTool, "shopping", "Amazon", AmazonSearchTool.SEARCH, productTool.definition.name))
        val coordinator = LocalDelegationCoordinator(
            source,
            { config.copy(researchEnabled = true, automaticResearch = true, maxLocalModelCalls = 4) },
            { listOf(target) },
            { _, _, _ -> error("Unexpected legacy generation") },
            generateWithProgress = { _, prompt, _, _, _ ->
                calls++
                assertTrue(prompt.contains(task))
                "Products supplied by the shopping tool."
            },
            generateTextWithProgress = { _, _, _, _, _ -> error("Public web planner must not discard retail product facts") }
        )
        assertEquals("Products supplied by the shopping tool.", coordinator.delegate(target, task, 256, tools, "amazon-task"))
        assertEquals(1, calls)
    }

    @Test fun requiredReviewWithholdsDraftAfterTransportFailureInvalidJsonOrTimeout() = runTest {
        val writer = source.copy(model = "gpt-4.1", apiUrl = "https://api.openai.com")
        val worker = writer.copy(uid = target.uid, model = "gpt-4.1-mini")
        val reviewer = writer.copy(uid = "independent", model = "gpt-5-mini")
        val policy = config.withRemoteWorkersAllowed(true).copy(
            reviewerProfileUid = reviewer.uid,
            reviewMode = DelegationReviewMode.REQUIRED,
            reviewerRetryLimit = 0,
            reviewTimeoutSeconds = 15
        )
        for (failure in listOf("dns", "malformed", "timeout", "correction disabled")) {
            var reviews = 0
            val coordinator = LocalDelegationCoordinator(
                writer,
                { policy.copy(reviewerAutoCorrect = failure != "correction disabled") },
                { listOf(worker, reviewer) },
                { _, _, _ -> "Unreviewed claim [S1]." },
                generateReviewerWithProgress = { _, _, _, _, _ ->
                    reviews++
                    when (failure) {
                        "dns" -> throw java.net.UnknownHostException("Unable to resolve host")
                        "timeout" -> {
                            delay(20_000)
                            "late"
                        }
                        "correction disabled" -> """{"review_score":90,"verdict":"CORRECTED","issues":[],"corrections":"Replacement."}"""
                        else -> "invalid verdict"
                    }
                },
                nowMs = { testScheduler.currentTime }
            )
            val result = coordinator.executeTask(worker, "Check evidence", 512).orEmpty()
            assertEquals(failure, 1, reviews)
            assertTrue(result, result.startsWith("[REVIEW_REJECTED]"))
            assertFalse("Unreviewed claim" in result)
            assertEquals(if (failure == "correction disabled") listOf(90) else emptyList(), coordinator.reviewerScoresSnapshot())
        }
    }

    @Test fun requiredReviewDiscardsCheckpointAtPreparationDeadline() = runTest {
        val writer = source.copy(model = "gpt-4.1", apiUrl = "https://api.openai.com")
        val worker = writer.copy(uid = target.uid, model = "gpt-4.1-mini")
        val reviewer = writer.copy(uid = "independent", model = "gpt-5-mini")
        val policy = config.withRemoteWorkersAllowed(true).copy(
            processingOwnership = 0,
            reviewerProfileUid = reviewer.uid,
            reviewMode = DelegationReviewMode.REQUIRED,
            preparationTimeoutSeconds = 30,
            reviewTimeoutSeconds = 90,
            timeToFirstTokenTimeoutSeconds = 60,
            maxDelegateRuntimeSeconds = 120,
            deepResearch = config.deepResearch.copy(enabled = false)
        )
        var reviews = 0
        val coordinator = LocalDelegationCoordinator(
            writer,
            { policy },
            { listOf(worker, reviewer) },
            { _, _, _ -> "Unreviewed repository evidence." },
            generateReviewerWithProgress = { _, _, _, _, _ ->
                reviews++
                delay(60_000)
                "too late"
            },
            nowMs = { testScheduler.currentTime }
        )
        val result = coordinator.prepare("Check repository changes", emptyList(), "deadline", targetOverride = worker)
        assertEquals(1, reviews)
        assertEquals(LocalResearchOutcome.FAILED, result.outcome)
        assertTrue(result.handoff, result.handoff.startsWith("[REVIEW_REJECTED][PREPARATION_TIMEOUT]"))
        assertFalse("Unreviewed repository evidence" in result.handoff)
        assertTrue(result.assistPackets.isEmpty())
    }

    @Test fun reasoningWorkerAndReviewerUseTheirSeparateOutputCeilings() = runTest {
        val writer = source.copy(model = "gpt-4.1", apiUrl = "https://api.openai.com")
        val worker = target.copy(compatibleType = ClientType.OPENROUTER, apiUrl = "https://openrouter.ai/api/v1", model = "qwen/qwen3-8b")
        val reviewer = worker.copy(uid = "reviewer", model = "deepseek/deepseek-r1")
        val policy = config.withRemoteWorkersAllowed(true).copy(
            maxOutputTokens = 512,
            reviewMode = DelegationReviewMode.REQUIRED,
            reviewerProfileUid = reviewer.uid,
            reviewerOutputTokens = 257
        )
        val caps = mutableListOf<Pair<String, Int>>()
        val coordinator = LocalDelegationCoordinator(
            writer,
            { policy },
            { listOf(worker, reviewer) },
            { profile, _, output ->
                caps += profile.uid to output
                "Evidence from the supplied document."
            },
            generateReviewerWithProgress = { profile, _, output, _, _ ->
                caps += profile.uid to output
                """{"review_score":95,"verdict":"PASS","issues":[],"corrections":null}"""
            }
        )
        val result = coordinator.executeTask(worker, "Check the supplied document", 512).orEmpty()
        assertEquals(listOf(worker.uid to 512, reviewer.uid to 257), caps)
        assertTrue(result.startsWith("[Reviewer Score: 95/100"))
    }

    @Test fun `reviewer DNS failure retains unverified evidence and stops identical retries`() = runTest {
        val source = source.copy(compatibleType = ClientType.OPENAI, apiUrl = "https://api.openai.com", model = "gpt-4.1")
        val target = target.copy(compatibleType = ClientType.OPENROUTER, apiUrl = "https://openrouter.ai/api/v1", model = "qwen/qwen3-8b")
        val config = config.copy(allowRemoteWorkers = true, localPlatformsOnly = false)
        val reviewer = target.copy(uid = "dns-reviewer", model = "anthropic/claude-sonnet-4")
        var reviews = 0
        val coordinator = LocalDelegationCoordinator(
            source,
            { config.copy(reviewerEnabled = true, reviewerProfileUid = reviewer.uid) },
            { listOf(target, reviewer) },
            { _, _, _ -> "Research facts [S1] with unique details." },
            generateReviewerWithProgress = { _, _, _, _, _ ->
                reviews++
                throw java.net.UnknownHostException("Unable to resolve host")
            }
        )
        val result = coordinator.executeTask(target, "Check evidence", 512).orEmpty()
        assertTrue(result.contains("REVIEW_FAILED"))
        assertTrue(result.contains("unverified"))
        assertTrue(result.contains("Research facts [S1]"))
        assertEquals(1, reviews)
        assertTrue(coordinator.reviewerScoresSnapshot().isEmpty())
    }

    @Test fun `readiness cooldown persists across turns but model change retries immediately`() = runTest {
        val helper = target.copy(uid = "readiness-model-change", model = "missing-model")
        var active = helper
        var probes = 0
        fun coordinator() = LocalDelegationCoordinator(
            source,
            { config.copy(targetProfileUid = helper.uid, researchEnabled = true) },
            { listOf(active) },
            { _, _, _ -> "unused" },
            inputBudget = { profile, _ ->
                probes++
                if (profile.model == "missing-model") error("model not downloaded")
                4000
            }
        )
        assertFalse(coordinator().researchAvailable())
        assertFalse(coordinator().researchAvailable())
        assertEquals(1, probes)
        active = helper.copy(model = "installed-model")
        assertTrue(coordinator().researchAvailable())
        assertEquals(3, probes)
    }

    @Test fun `GitHub task uses tool capable worker without spending budget on public web planner`() = runTest {
        var calls = 0
        val task = "Create a draft PR in the repository"
        val coordinator = LocalDelegationCoordinator(
            source,
            { config.copy(researchEnabled = true, automaticResearch = true, maxLocalModelCalls = 4) },
            { listOf(target) },
            { _, _, _ -> error("Unexpected legacy generation") },
            generateWithProgress = { _, prompt, _, _, _ ->
                calls++
                assertTrue(prompt.contains(task))
                "GitHub draft PR created"
            },
            generateTextWithProgress = { _, _, _, _, _ -> error("Public web planner must not run for GitHub tasks") }
        )
        assertEquals("GitHub draft PR created", coordinator.delegate(target, task, 256, emptyList(), "github-task"))
        assertEquals(1, calls)
    }

    @Test fun `first empty result recovers and failed profiles are not revisited within the same task`() = runTest {
        val second = target.copy(uid = "second")
        val third = target.copy(uid = "third")
        val dispatched = mutableListOf<String>()
        val coordinator = LocalDelegationCoordinator(
            source,
            { config.copy(researchEnabled = false, maxLocalModelCalls = 6) },
            { listOf(target, second, third) },
            { profile, _, _ ->
                dispatched += profile.uid
                if (profile.uid != third.uid) error("EMPTY_RESPONSE: no usable output")
                "recovered"
            }
        )
        assertEquals("recovered", coordinator.executeTask(target, "Read evidence", 128))
        assertEquals(2, dispatched.count { it == target.uid })
        assertEquals(2, dispatched.count { it == second.uid })
        assertEquals(1, dispatched.count { it == third.uid })
        assertEquals(third.uid, dispatched.last())
    }

    @Test fun `fallback preflight excludes helpers without input capacity`() = runTest {
        val unavailable = target.copy(uid = "unavailable")
        val available = target.copy(uid = "available")
        val dispatched = mutableListOf<String>()
        val coordinator = LocalDelegationCoordinator(
            source,
            { config.copy(researchEnabled = false, maxLocalModelCalls = 4) },
            { listOf(target, unavailable, available) },
            { profile, _, _ ->
                dispatched += profile.uid
                if (profile.uid == target.uid) error("Software caused connection abort")
                "recovered"
            },
            inputBudget = { profile, _ -> if (profile.uid == unavailable.uid) 100 else 4000 }
        )
        assertEquals("recovered", coordinator.executeTask(target, "Read evidence", 128))
        assertEquals(2, dispatched.count { it == target.uid })
        assertEquals(0, dispatched.count { it == unavailable.uid })
        assertEquals(1, dispatched.count { it == available.uid })
        assertEquals(available.uid, dispatched.last())
    }

    @Test fun `benchmark runtime honors configured allowance while chat keeps workload limit`() = runTest {
        for (benchmark in listOf(false, true)) {
            val coordinator = LocalDelegationCoordinator(
                source,
                { config.copy(researchEnabled = false, timeoutSeconds = 75, maxDelegateRuntimeSeconds = 120) },
                { listOf(target) },
                { _, _, _ ->
                    delay(50_000)
                    "done"
                },
                useWorkloadRuntimeLimit = !benchmark
            )
            val result = runCatching { coordinator.delegate(target, "small task", 128, emptyList(), "runtime") }
            if (benchmark) assertEquals("done", result.getOrNull()) else assertTrue(result.isFailure)
        }
    }

    @Test fun `maximum delegation prepares repository work before isolated review`() = runTest {
        val source = source.copy(compatibleType = ClientType.OPENAI, apiUrl = "https://api.openai.com", model = "gpt-4.1")
        val target = target.copy(compatibleType = ClientType.OPENROUTER, apiUrl = "https://openrouter.ai/api/v1", model = "qwen/qwen3-8b")
        val config = config.copy(allowRemoteWorkers = true, localPlatformsOnly = false)
        val reviewer = target.copy(uid = "max-reviewer", name = "Reviewer", model = "anthropic/claude-sonnet-4")
        val calls = mutableListOf<String>()
        val coordinator = LocalDelegationCoordinator(
            source,
            { config.copy(processingOwnership = 0, researchEnabled = true, automaticResearch = true, reviewerProfileUid = reviewer.uid) },
            { listOf(target, reviewer) },
            { _, _, _ -> error("Unexpected legacy generation") },
            generateWithProgress = { profile, prompt, _, _, _ ->
                calls += profile.uid
                assertEquals("Inspect the GitHub repository", prompt)
                "Verified repository files and prepared findings."
            },
            generateTextWithProgress = { _, _, _, _, _ -> error("Repository tasks must bypass web planning") },
            generateReviewerWithProgress = { profile, _, _, _, _ ->
                calls += profile.uid
                """{"review_score":95,"verdict":"PASS","issues":[],"corrections":null}"""
            }
        )
        val result = coordinator.prepare("Inspect the GitHub repository", emptyList(), "max", automatic = true)
        assertEquals(LocalResearchOutcome.SUCCESS, result.outcome)
        assertEquals(listOf(target.uid, reviewer.uid), calls)
        assertTrue(result.handoff.contains("Reviewer Score: 95/100"))
    }

    @Test fun `maximum delegation handles a non web task after the planner declines research`() = runTest {
        val source = source.copy(compatibleType = ClientType.OPENAI, apiUrl = "https://api.openai.com", model = "gpt-4.1")
        val target = target.copy(compatibleType = ClientType.OPENROUTER, apiUrl = "https://openrouter.ai/api/v1", model = "qwen/qwen3-8b")
        val config = config.copy(allowRemoteWorkers = true, localPlatformsOnly = false)
        val reviewer = target.copy(uid = "direct-reviewer", model = "anthropic/claude-sonnet-4")
        val stages = mutableListOf<String>()
        val coordinator = LocalDelegationCoordinator(
            source,
            { config.copy(processingOwnership = 0, reviewerProfileUid = reviewer.uid) },
            { listOf(target, reviewer) },
            { _, _, _ -> error("Unexpected legacy generation") },
            generateWithProgress = { _, _, _, _, _ ->
                stages += "delegate"
                "A concise prepared explanation."
            },
            generateTextWithProgress = { _, _, _, _, _ ->
                stages += "plan"
                """{"questions":[],"queries":[],"noResearchNeeded":true}"""
            },
            generateReviewerWithProgress = { _, _, _, _, _ ->
                stages += "review"
                """{"review_score":90,"verdict":"PASS","issues":[],"corrections":null}"""
            }
        )
        val result = coordinator.prepare("Explain a simple concept", emptyList(), "direct", automatic = true)
        assertEquals(LocalResearchOutcome.SUCCESS, result.outcome)
        assertEquals(listOf("plan", "delegate", "review"), stages)
    }

    private val source = PlatformV2(uid = "remote", name = "Remote", compatibleType = ClientType.OPENAI, apiUrl = "https://api.example.com")
    private val target = PlatformV2(uid = "local", name = "Local", compatibleType = ClientType.LLAMA, model = java.util.UUID.randomUUID().toString(), apiUrl = "http://192.168.1.2:8080")
    private val config = ModelDelegationSettings(enabled = true, processingOwnership = 50, targetProfileUid = "local", maxLocalModelCalls = 2)
    private val raw = ToolResultContent.Text("Completed action: id=42. " + "Details. ".repeat(1000))
    private fun tool(action: () -> Unit = {}): ResolvedAgentTool {
        val tool = object : AgentTool {
            override val definition = AgentToolDefinition("update_document", "", buildJsonObject {})
            override val managesExecutionBudget = true
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                action()
                return AgentToolResult(callId, raw, false)
            }
        }
        return ResolvedAgentTool(tool, "docs", "Documents", "update_document", "update_document")
    }

    @Test fun `research transforms and direct tasks use separate worker paths`() = runTest {
        var textCalls = 0
        var toolCalls = 0
        val coordinator = LocalDelegationCoordinator(
            source,
            { config.copy(researchEnabled = false) },
            { listOf(target) },
            { _, _, _ -> error("Must use explicit worker path") },
            generateWithProgress = { _, _, _, _, _ ->
                toolCalls++
                "tool answer"
            },
            generateTextWithProgress = { _, _, _, _, _ ->
                textCalls++
                "text answer"
            }
        )
        assertEquals("text answer", coordinator.processText("Extract a code", 256))
        assertEquals("tool answer", coordinator.executeTask(target, "Inspect a repository", 256))
        assertEquals(1, textCalls)
        assertEquals(1, toolCalls)
    }

    @Test fun `successful retry clears transient malformed call quarantine state`() = runTest {
        var calls = 0
        val coordinator = LocalDelegationCoordinator(
            source,
            { config.copy(researchEnabled = false, maxLocalModelCalls = 10) },
            { listOf(target) },
            { _, _, _ ->
                calls++
                if (calls % 2 == 1) error("DELEGATION_FAILED: Tool arguments were not valid JSON.")
                "usable answer"
            }
        )
        repeat(5) { index ->
            assertEquals("usable answer", coordinator.delegate(target, "Task", 256, emptyList(), "case-$index"))
        }
        assertEquals("usable answer", coordinator.delegate(target, "Task", 256, emptyList(), "recovered-again"))
        assertEquals(12, calls)
    }

    @Test fun `parallel result processing serializes local inference and shares its call allowance`() = runTest {
        var calls = 0
        var active = 0
        var peak = 0
        val coordinator = LocalDelegationCoordinator(source, { config }, { listOf(target) }, { _, _, _ ->
            calls++
            active++
            peak = maxOf(peak, active)
            delay(10)
            active--
            "Completed action id=42."
        })
        val wrapped = coordinator.processToolResults(tool(), "What changed?").tool
        val results = (1..3).map { index -> async { wrapped.execute("$index", buildJsonObject {}) } }.awaitAll()
        assertEquals(2, calls)
        assertEquals(1, peak)
        assertTrue(results.none { it.isError })
        assertTrue(results.all { it.traceContent == raw })
        assertTrue(results.all { it.content.researchText().toByteArray().size <= config.handoffTokens * 3 })
        assertTrue(results.last().content.researchText().contains("exact excerpts"))
    }

    @Test fun `local processing rechecks actual destination and preserves completed action status on failure`() = runTest {
        var profileReads = 0
        var generations = 0
        var actions = 0
        val coordinator = LocalDelegationCoordinator(source, { config.withRemoteWorkersAllowed(false) }, {
            profileReads++
            listOf(if (profileReads == 1) target else target.copy(apiUrl = "https://public.example.com"))
        }, { _, _, _ ->
            generations++
            error("Must not send local evidence to a changed cloud destination")
        })
        val result = coordinator.processToolResults(tool { actions++ }, "Inspect the action").tool.execute("result", buildJsonObject {})
        assertEquals(1, actions)
        assertEquals(0, generations)
        assertFalse(result.isError)
        assertTrue(result.content.researchText().contains("do not repeat"))
    }

    @Test fun `disabled same-profile free and unavailable local destinations do not replace remote search`() = runTest {
        for ((helper, settings) in listOf(target to config.copy(enabled = false), source to config.copy(targetProfileUid = source.uid), target.copy(compatibleType = ClientType.FREE) to config, target.copy(apiUrl = "https://public.example.com") to config)) {
            assertFalse(LocalDelegationCoordinator(source, { settings }, { listOf(helper) }, { _, _, _ -> "unused" }).researchAvailable())
        }
        assertFalse(LocalDelegationCoordinator(source, { config }, { listOf(target) }, { _, _, _ -> "unused" }, inputBudget = { _, _ -> error("not downloaded") }).researchAvailable())
    }

    @Test fun `profile local-tool switch prevents result processing and research`() = runTest {
        val coordinator = LocalDelegationCoordinator(source.copy(disableLocalTools = true), { config }, { listOf(target) }, { _, _, _ -> error("Disabled") })
        assertFalse(coordinator.researchAvailable())
        assertEquals(raw, coordinator.processToolResults(tool(), "task").tool.execute("call", buildJsonObject {}).content)
    }

    @Test fun `worker prompt remains bounded when global input budget is unlimited`() = runTest {
        var dispatchedPrompt = ""
        val coordinator = LocalDelegationCoordinator(
            source,
            { config.copy(researchEnabled = false, maxInputCharacters = 64_000) },
            { listOf(target) },
            { _, prompt, _ ->
                dispatchedPrompt = prompt
                "done"
            },
            inputBudget = { _, _ -> Int.MAX_VALUE }
        )

        coordinator.delegate(target, "x".repeat(30_000), 512, emptyList(), "bounded")

        assertTrue(dispatchedPrompt.length <= 24_000)
    }

    @Test fun `oversized direct delegation is chunked and never dispatches the original giant payload`() = runTest {
        val prompts = mutableListOf<String>()
        val safe = config.copy(
            researchEnabled = false,
            maxLocalModelCalls = 8,
            maxInputCharacters = 64_000,
            maxInputTokensPerDelegate = 2_000,
            chunkSizeTokens = 1_500,
            retryChunkSizeTokens = 750
        )
        val coordinator = LocalDelegationCoordinator(
            source,
            { safe },
            { listOf(target) },
            { _, prompt, _ ->
                prompts += prompt
                "summary-${prompts.size}"
            }
        )

        val original = "x".repeat(20_000)
        val result = coordinator.delegate(target, original, 512, emptyList(), "oversized")

        assertTrue(prompts.size >= 2)
        assertTrue(prompts.none { it == original })
        assertTrue(prompts.all { (it.length + 3) / 4 <= safe.maxInputTokensPerDelegate })
        assertTrue(result.contains("summary"))
    }

    @Test fun `exhausted worker budget does not drift or invite another delegation`() = runTest {
        var generations = 0
        val oneCall = config.copy(researchEnabled = false, maxLocalModelCalls = 1)
        val coordinator = LocalDelegationCoordinator(
            source,
            { oneCall },
            { listOf(target) },
            { _, _, _ ->
                generations++
                "done"
            }
        )

        assertEquals("done", coordinator.delegate(target, "first", 128, emptyList(), "first"))
        val exhausted = coordinator.delegate(target, "second", 128, emptyList(), "second")

        assertEquals(1, generations)
        assertTrue(exhausted.contains("allowance for this turn is exhausted"))
        assertFalse(coordinator.researchAvailable())
    }

    @Test fun `two consecutive empty delegated responses open the worker circuit`() = runTest {
        var calls = 0
        val coordinator = LocalDelegationCoordinator(
            source,
            { config.copy(researchEnabled = false, maxLocalModelCalls = 6, maxWastedLocalTokensPerTurn = 64000) },
            { listOf(target) },
            { _, _, _ -> error("progressive path expected") },
            generateWithProgress = { _, _, _, _, progress ->
                calls++
                progress(DelegateProgress(DelegateProgressKind.USAGE, inputTokens = 4_800, outputTokens = 256, totalTokens = 5_056))
                error("EMPTY_RESPONSE: delegated provider completed without usable content.")
            }
        )

        val first = runCatching { coordinator.delegate(target, "first", 256, emptyList(), "first") }.exceptionOrNull()
        val second = runCatching { coordinator.delegate(target, "second", 256, emptyList(), "second") }.exceptionOrNull()
        val third = runCatching { coordinator.delegate(target, "third", 256, emptyList(), "third") }.exceptionOrNull()

        assertTrue(first?.message.orEmpty().contains("CANCELED_NO_RESULT"))
        assertTrue(second?.message.orEmpty().contains("CANCELED_NO_RESULT"))
        assertTrue(third?.message.orEmpty().contains("CANCELED_NO_RESULT"))
        assertEquals(2, calls)
        assertFalse(coordinator.researchAvailable())
    }

    @Test fun `two watchdog timeouts stop further dispatches to the same worker`() = runTest {
        var calls = 0
        val coordinator = LocalDelegationCoordinator(
            source,
            { config.copy(researchEnabled = true, maxLocalModelCalls = 6, timeoutSeconds = 5, maxDelegateRuntimeSeconds = 5) },
            { listOf(target) },
            { _, _, _ ->
                calls++
                delay(60_000)
                "too late"
            }
        )

        repeat(3) {
            val failure = runCatching { coordinator.delegate(target, "task", 128, emptyList(), "timeout-$it") }.exceptionOrNull()
            assertTrue(failure?.message.orEmpty().contains("CANCELED_NO_RESULT"))
        }
        assertEquals(2, calls)
        assertFalse(coordinator.researchAvailable())
    }

    @Test fun `watchdog timeout circuit fails over within the same request`() = runTest {
        val fallback = target.copy(uid = "fallback")
        val dispatched = mutableListOf<String>()
        val coordinator = LocalDelegationCoordinator(
            source,
            { config.copy(researchEnabled = false, maxLocalModelCalls = 6, timeoutSeconds = 5, maxDelegateRuntimeSeconds = 5) },
            { listOf(target, fallback) },
            { profile, _, _ ->
                dispatched += profile.uid
                if (profile.uid == target.uid) delay(60_000)
                "recovered"
            }
        )

        assertEquals("recovered", coordinator.delegate(target, "first", 128, emptyList(), "first"))
        assertEquals("recovered", coordinator.delegate(target, "second", 128, emptyList(), "second"))
        assertEquals("recovered", coordinator.delegate(target, "third", 128, emptyList(), "third"))
        assertEquals(2, dispatched.count { it == target.uid })
        assertEquals(3, dispatched.count { it == fallback.uid })
        assertEquals(fallback.uid, dispatched.last())
    }

    @Test fun `successful response resets consecutive timeout circuit`() = runTest {
        var calls = 0
        val coordinator = LocalDelegationCoordinator(
            source,
            { config.copy(researchEnabled = false, maxLocalModelCalls = 6, timeoutSeconds = 5) },
            { listOf(target) },
            { _, _, _ ->
                calls++
                if (calls % 2 == 1) delay(60_000)
                "done"
            }
        )

        assertEquals("done", coordinator.delegate(target, "first", 128, emptyList(), "first"))
        assertEquals("done", coordinator.delegate(target, "second", 128, emptyList(), "second"))
        assertEquals("done", coordinator.delegate(target, "third", 128, emptyList(), "third"))
        assertEquals("done", coordinator.delegate(target, "fourth", 128, emptyList(), "fourth"))
        assertEquals(8, calls)
    }

    @Test fun `repeated connection abort quarantines worker`() = runTest {
        var calls = 0
        val coordinator = LocalDelegationCoordinator(
            source,
            { config.copy(researchEnabled = true, maxLocalModelCalls = 6) },
            { listOf(target) },
            { _, _, _ ->
                calls++
                error("DELEGATION_FAILED: Software caused connection abort")
            }
        )

        repeat(2) {
            assertTrue(runCatching { coordinator.delegate(target, "task", 128, emptyList(), "abort-$it") }.isFailure)
        }
        assertEquals(2, calls)
        assertFalse(coordinator.researchAvailable())
    }

    @Test fun `repeated socket timeout quarantines worker and uses fallback`() = runTest {
        val fallback = target.copy(uid = "fallback")
        val dispatched = mutableListOf<String>()
        val coordinator = LocalDelegationCoordinator(
            source,
            { config.copy(researchEnabled = false, maxLocalModelCalls = 4) },
            { listOf(target, fallback) },
            { profile, _, _ ->
                dispatched += profile.uid
                if (profile.uid == target.uid) throw java.net.SocketTimeoutException("Read timed out")
                "recovered"
            }
        )

        assertEquals("recovered", coordinator.executeTask(target, "first", 128))
        assertEquals("recovered", coordinator.executeTask(target, "second", 128))
        assertEquals(2, dispatched.count { it == target.uid })
        assertEquals(2, dispatched.count { it == fallback.uid })
        assertEquals(fallback.uid, dispatched.last())
    }

    @Test fun `stale configured target falls back to an eligible helper`() = runTest {
        val stale = config.copy(targetProfileUid = "missing", researchEnabled = true)
        val coordinator = LocalDelegationCoordinator(
            source,
            { stale },
            { listOf(target) },
            { _, _, _ -> "done" }
        )

        assertTrue(coordinator.researchAvailable())
    }

    @Test fun `single reasoning only response does not quarantine worker`() = runTest {
        var calls = 0
        val coordinator = LocalDelegationCoordinator(
            source,
            { config.copy(researchEnabled = false, maxLocalModelCalls = 4) },
            { listOf(target) },
            { _, _, _ -> error("progressive path expected") },
            generateWithProgress = { _, _, _, _, progress ->
                calls++
                progress(DelegateProgress(DelegateProgressKind.USAGE, inputTokens = 1_000, outputTokens = 256, totalTokens = 1_256))
                if (calls == 1) error("REASONING_ONLY_RESPONSE: delegated provider produced reasoning tokens but no usable final answer.")
                "recovered"
            }
        )

        val first = coordinator.delegate(target, "first", 256, emptyList(), "first")
        val second = coordinator.delegate(target, "second", 256, emptyList(), "second")

        assertEquals("recovered", first)
        assertEquals("recovered", second)
        assertEquals(3, calls)
    }

    @Test fun `authorization failure blocks same credential across coordinators but credential change retries`() = runTest {
        var calls = 0
        var active = target.copy(uid = "auth-blocked-worker", token = "bad-token")
        fun coordinator() = LocalDelegationCoordinator(
            source,
            { config.copy(researchEnabled = false, maxLocalModelCalls = 6) },
            { listOf(active) },
            { _, _, _ ->
                calls++
                error("OpenRouter denied access (HTTP 403)")
            }
        )

        val first = runCatching { coordinator().delegate(active, "first", 256, emptyList(), "first") }.exceptionOrNull()
        val second = runCatching { coordinator().delegate(active, "second", 256, emptyList(), "second") }.exceptionOrNull()

        assertTrue(first?.message.orEmpty().contains("CANCELED_NO_RESULT"))
        assertTrue(second?.message.orEmpty().contains("CANCELED_NO_RESULT"))
        assertEquals(1, calls)

        active = active.copy(token = "rotated-token")
        runCatching { coordinator().delegate(active, "after credential rotation", 256, emptyList(), "third") }
        assertEquals(2, calls)
    }

    @Test fun `retired model is quarantined and delegation immediately fails over`() = runTest {
        val fallback = target.copy(
            uid = "fallback",
            name = "Fallback",
            compatibleType = ClientType.LLAMA,
            apiUrl = "http://192.168.1.3:8080"
        )
        val dispatched = mutableListOf<String>()
        val coordinator = LocalDelegationCoordinator(
            source,
            { config.copy(researchEnabled = false, maxLocalModelCalls = 4) },
            { listOf(target, fallback) },
            { profile, _, _ ->
                dispatched += profile.uid
                if (profile.uid == target.uid) {
                    error("HTTP 410 Gone: model retired and no longer available")
                }
                "recovered"
            }
        )

        assertEquals("recovered", coordinator.delegate(target, "first", 256, emptyList(), "first"))
        assertEquals("recovered", coordinator.delegate(target, "second", 256, emptyList(), "second"))
        assertEquals(1, dispatched.count { it == target.uid })
        assertEquals(2, dispatched.count { it == fallback.uid })
        assertEquals(fallback.uid, dispatched.last())
    }

    @Test fun `llama prompt evaluation honors the configured first response deadline`() = runTest {
        val coordinator = LocalDelegationCoordinator(
            source,
            {
                config.copy(
                    researchEnabled = false,
                    maxLocalModelCalls = 2,
                    timeoutSeconds = 30,
                    maxDelegateRuntimeSeconds = 30,
                    timeToFirstTokenTimeoutSeconds = 5,
                    idleTokenTimeoutSeconds = 5
                )
            },
            { listOf(target) },
            { _, _, _ -> error("progressive path expected") },
            nowMs = { testScheduler.currentTime },
            generateWithProgress = { _, _, _, _, progress ->
                progress(DelegateProgress(DelegateProgressKind.REQUEST_STARTED))
                delay(6_000)
                progress(DelegateProgress(DelegateProgressKind.OUTPUT))
                "done"
            }
        )

        assertTrue(runCatching { coordinator.delegate(target, "slow prompt evaluation", 128, emptyList(), "llama-warmup") }.isFailure)
        assertTrue(coordinator.failureReason().orEmpty().contains("WATCHDOG"))
    }

    @Test fun `tool activity keeps worker alive beyond short adaptive runtime`() = runTest {
        val coordinator = LocalDelegationCoordinator(
            source,
            {
                config.copy(
                    researchEnabled = false,
                    timeoutSeconds = 45,
                    maxDelegateRuntimeSeconds = 90,
                    timeToFirstTokenTimeoutSeconds = 5,
                    idleTokenTimeoutSeconds = 45
                )
            },
            { listOf(target) },
            { _, _, _ -> error("progressive path expected") },
            nowMs = { testScheduler.currentTime },
            generateWithProgress = { _, _, _, _, progress ->
                progress(DelegateProgress(DelegateProgressKind.TOOL_ACTIVITY))
                delay(40_000)
                progress(DelegateProgress(DelegateProgressKind.TOOL_ACTIVITY))
                delay(20_000)
                progress(DelegateProgress(DelegateProgressKind.OUTPUT))
                "done"
            }
        )

        assertEquals("done", coordinator.delegate(target, "GitHub task", 128, emptyList(), "tool-active"))
    }

    @Test fun `output cap violation quarantines provider and fails over`() = runTest {
        val fallback = target.copy(uid = "cap-fallback")
        val dispatched = mutableListOf<String>()
        val coordinator = LocalDelegationCoordinator(
            source,
            { config.copy(researchEnabled = false, maxLocalModelCalls = 4) },
            { listOf(target, fallback) },
            { profile, _, _ ->
                dispatched += profile.uid
                if (profile.uid == target.uid) error("OUTPUT_CAP_EXCEEDED: provider generated 2650 tokens with effective cap 2048")
                "bounded recovery"
            }
        )

        assertEquals("bounded recovery", coordinator.executeTask(target, "task", 256))
        assertEquals(1, dispatched.count { it == target.uid })
        assertEquals(1, dispatched.count { it == fallback.uid })
        assertEquals(fallback.uid, dispatched.last())
    }

    @Test fun `settings failure after completed action returns original success without reexecution`() = runTest {
        var actions = 0
        val coordinator = LocalDelegationCoordinator(source, { error("Settings unavailable") }, { listOf(target) }, { _, _, _ -> error("Unused") })
        val result = coordinator.processToolResults(tool { actions++ }, "task").tool.execute("call", buildJsonObject {})
        assertEquals(1, actions)
        assertFalse(result.isError)
        assertEquals(raw, result.content)
    }

    @Test fun `named missing model is quarantined on the first failure`() = runTest {
        var failedCalls = 0
        val fallback = target.copy(uid = "working", model = "available-model")
        val coordinator = LocalDelegationCoordinator(source, { config.copy(researchEnabled = false) }, { listOf(target, fallback) }, { profile, _, _ ->
            if (profile.uid == target.uid) {
                failedCalls++
                error("DELEGATION_FAILED: model 'jackod' not found")
            }
            "usable fallback answer"
        })
        assertEquals("usable fallback answer", coordinator.executeTask(target, "Read a page", 256))
        assertEquals(1, failedCalls)
        assertFalse(coordinator.researchAvailable())
    }

    @Test fun `not downloaded local model is quarantined before repeated fallback attempts`() = runTest {
        var missingGenerations = 0
        var fallbackGenerations = 0
        val missing = target.copy(uid = "missing-local", compatibleType = ClientType.LITERT_LM, model = "missing-model")
        val fallback = target.copy(uid = "working-local", model = "available-model")
        val coordinator = LocalDelegationCoordinator(
            source,
            { config.copy(targetProfileUid = missing.uid, researchEnabled = false, maxLocalModelCalls = 4) },
            { listOf(missing, fallback) },
            { profile, _, _ ->
                if (profile.uid == missing.uid) {
                    missingGenerations++
                    error("Missing worker must never reach generation")
                }
                fallbackGenerations++
                "usable fallback answer"
            },
            inputBudget = { profile, _ ->
                if (profile.uid == missing.uid) {
                    error("This Local Model is not downloaded. Download it from Settings → Local Models.")
                }
                Int.MAX_VALUE
            }
        )

        assertEquals("usable fallback answer", coordinator.executeTask(missing, "Read a page", 256))
        assertEquals("usable fallback answer", coordinator.executeTask(missing, "Read another page", 256))
        assertEquals(0, missingGenerations)
        assertEquals(2, fallbackGenerations)
    }

    @Test fun `reasoning only recovery expands the next output cap`() = runTest {
        val caps = mutableListOf<Int>()
        val coordinator = LocalDelegationCoordinator(
            source,
            { config.copy(researchEnabled = false, maxLocalModelCalls = 4, maxOutputTokens = 768) },
            { listOf(target) },
            { _, _, _ -> error("progressive path expected") },
            generateWithProgress = { _, _, cap, _, progress ->
                caps += cap
                progress(DelegateProgress(DelegateProgressKind.USAGE, inputTokens = 3_900, outputTokens = cap.toLong(), totalTokens = 3_900L + cap))
                if (caps.size == 1) {
                    error("REASONING_ONLY_RESPONSE: delegated provider produced reasoning tokens but no usable final answer.")
                }
                "recovered"
            }
        )

        assertEquals("recovered", coordinator.delegate(target, "first", 128, emptyList(), "first"))
        assertEquals(listOf(128, 768), caps)
    }

    @Test fun `Google missing identity quarantines worker immediately`() = runTest {
        var calls = 0
        val coordinator = LocalDelegationCoordinator(source, { config.copy(researchEnabled = false) }, { listOf(target) }, { _, _, _ ->
            calls++
            error("Method doesn't allow unregistered callers. Please use API Key.")
        })
        coordinator.executeTask(target, "first", 256)
        coordinator.executeTask(target, "second", 256)
        assertEquals(1, calls)
    }

    @Test fun `pinned unavailable worker never substitutes another provider`() = runTest {
        var calls = 0
        val fallback = target.copy(uid = "other")
        val coordinator = LocalDelegationCoordinator(source, { config.copy(fallbackToAnotherProfile = false) }, { listOf(fallback) }, { _, _, _ ->
            calls++
            "wrong provider"
        })
        assertNull(coordinator.executeTask(target, "task", 256))
        assertEquals(0, calls)
    }

    @Test fun explicitFallbackPolicyControlsInteractiveRecovery() = runTest {
        for (policy in DelegationFallback.entries) {
            val first = target.copy(uid = "first-$policy")
            val backup = target.copy(uid = "next-$policy", apiUrl = "http://192.168.1.3:8080")
            val later = target.copy(uid = "last-$policy", apiUrl = "http://192.168.1.4:8080")
            val active = config.copy(
                targetProfileUid = first.uid,
                approvedWorkerUids = listOf(first.uid, backup.uid, later.uid),
                researchEnabled = false,
                fallbackPolicy = policy,
                fallbackToAnotherProfile = policy == DelegationFallback.APPROVED_ORDER
            )
            val dispatched = mutableListOf<String>()
            var prompts = 0
            val coordinator = LocalDelegationCoordinator(
                source,
                { active },
                { listOf(first, later, backup) },
                { profile, _, _ ->
                    dispatched += profile.uid
                    if (profile.uid == first.uid) error("HTTP 410 Gone: model retired")
                    profile.uid
                },
                onRecoveryRequired = { _, candidates, _ ->
                    prompts++
                    assertEquals(listOf(backup.uid, later.uid), candidates.map { it.uid })
                    DelegationRecoveryDecision.SwitchProfile(later.uid)
                }
            )
            val expected = when (policy) {
                DelegationFallback.NONE -> null
                DelegationFallback.ASK -> later.uid
                DelegationFallback.APPROVED_ORDER -> backup.uid
            }
            assertEquals(policy.name, expected, coordinator.executeTask(first, "task", 256))
            assertEquals(policy.name, listOfNotNull(first.uid, expected), dispatched)
            assertEquals(policy.name, if (policy == DelegationFallback.ASK) 1 else 0, prompts)
        }
    }

    @Test fun `interactive recovery switches to the user selected delegate`() = runTest {
        val fallback = target.copy(uid = "fallback", name = "Fallback", apiUrl = "http://192.168.1.3:8080")
        val dispatched = mutableListOf<String>()
        var recoveryPrompts = 0
        val coordinator = LocalDelegationCoordinator(
            source,
            { config.copy(researchEnabled = false, maxLocalModelCalls = 4, fallbackToAnotherProfile = false) },
            { listOf(target, fallback) },
            { profile, _, _ ->
                dispatched += profile.uid
                if (profile.uid == target.uid) error("HTTP 410 Gone: model retired")
                "recovered"
            },
            onRecoveryRequired = { failed, candidates, reason ->
                recoveryPrompts++
                assertEquals(target.uid, failed.uid)
                assertTrue(reason.contains("failed", ignoreCase = true))
                assertEquals(listOf(fallback.uid), candidates.map { it.uid })
                DelegationRecoveryDecision.SwitchProfile(fallback.uid)
            }
        )

        assertEquals("recovered", coordinator.delegate(target, "task", 256, emptyList(), "interactive"))
        assertEquals("recovered", coordinator.delegate(target, "follow-up", 256, emptyList(), "interactive-follow-up"))
        assertEquals(1, dispatched.count { it == target.uid })
        assertEquals(2, dispatched.count { it == fallback.uid })
        assertEquals(listOf(fallback.uid, fallback.uid), dispatched.takeLast(2))
        assertEquals(1, recoveryPrompts)
    }

    @Test fun `canceling interactive recovery disables delegation for the rest of the turn`() = runTest {
        val fallback = target.copy(uid = "fallback", name = "Fallback", apiUrl = "http://192.168.1.3:8080")
        var generations = 0
        var recoveryPrompts = 0
        val coordinator = LocalDelegationCoordinator(
            source,
            { config.copy(researchEnabled = false, maxLocalModelCalls = 4) },
            { listOf(target, fallback) },
            { _, _, _ ->
                generations++
                error("HTTP 410 Gone: model retired")
            },
            onRecoveryRequired = { _, _, _ ->
                recoveryPrompts++
                DelegationRecoveryDecision.PrimaryOnly
            }
        )

        val first = coordinator.delegate(target, "task", 256, emptyList(), "cancel")
        val second = coordinator.delegate(target, "another task", 256, emptyList(), "cancel-again")

        assertTrue(first.contains("primary model only"))
        assertTrue(second.contains("primary model only"))
        assertEquals(1, generations)
        assertEquals(1, recoveryPrompts)
        assertFalse(coordinator.researchAvailable())
    }

    @Test fun `identical failures stop after one retry and use fallback`() = runTest {
        val fallback = target.copy(uid = "retry-fallback", model = "fallback-model")
        val targetAttemptTimes = mutableListOf<Long>()
        val dispatched = mutableListOf<String>()
        val coordinator = LocalDelegationCoordinator(
            source,
            { config.copy(researchEnabled = false, maxLocalModelCalls = 4, localRetryLimit = 5) },
            { listOf(target, fallback) },
            { profile, _, _ ->
                dispatched += profile.uid
                if (profile.uid == target.uid) {
                    targetAttemptTimes += testScheduler.currentTime
                    error("temporary delegate failure")
                }
                "recovered after retries"
            },
            nowMs = { testScheduler.currentTime }
        )

        assertEquals("recovered after retries", coordinator.executeTask(target, "retry spacing", 128))
        assertEquals(listOf(0L, 1000L), targetAttemptTimes)
        assertEquals(2, dispatched.count { it == target.uid })
        assertEquals(1, dispatched.count { it == fallback.uid })
        assertEquals(fallback.uid, dispatched.last())
    }

    @Test fun `reviewer uses a different model and can correct delegate context with a score`() = runTest {
        val source = source.copy(compatibleType = ClientType.OPENAI, apiUrl = "https://api.openai.com", model = "gpt-4.1")
        val target = target.copy(compatibleType = ClientType.OPENROUTER, apiUrl = "https://openrouter.ai/api/v1", model = "qwen/qwen3-8b")
        val config = config.copy(allowRemoteWorkers = true, localPlatformsOnly = false)
        val reviewer = target.copy(uid = "reviewer", name = "Reviewer", model = "anthropic/claude-sonnet-4", apiUrl = "https://openrouter.ai/api/v1")
        val dispatched = mutableListOf<String>()
        val coordinator = LocalDelegationCoordinator(
            source,
            {
                config.copy(
                    researchEnabled = false,
                    reviewerEnabled = true,
                    reviewerProfileUid = reviewer.uid,
                    reviewerOutputTokens = 384
                )
            },
            { listOf(target, reviewer) },
            { profile, _, _ ->
                dispatched += profile.uid
                "The parcel code is PKG-wrong."
            },
            generateReviewerWithProgress = { profile, _, _, _, _ ->
                dispatched += profile.uid
                """{"review_score":92,"verdict":"CORRECTED","issues":["Unsupported parcel code"],"corrections":"The verified parcel code is PKG-correct."}"""
            }
        )

        val result = coordinator.executeTask(target, "Report the verified parcel code.", 256).orEmpty()

        assertTrue(result.contains("Reviewer Score: 92/100"))
        assertTrue(result.contains("PKG-correct"))
        assertFalse(result.contains("PKG-wrong"))
        assertEquals(listOf(target.uid, reviewer.uid), dispatched)
        assertEquals(listOf(92), coordinator.reviewerScoresSnapshot())
    }

    @Test fun `reviewer refuses the delegate model even when another profile has the same model`() = runTest {
        val sameModelReviewer = target.copy(uid = "same-model-reviewer", name = "Same model reviewer")
        var reviewerCalls = 0
        val coordinator = LocalDelegationCoordinator(
            source,
            {
                config.copy(
                    researchEnabled = false,
                    reviewerEnabled = true,
                    reviewerProfileUid = sameModelReviewer.uid
                )
            },
            { listOf(target, sameModelReviewer) },
            { profile, _, _ ->
                if (profile.uid == sameModelReviewer.uid) reviewerCalls++
                "delegate answer"
            }
        )

        val result = coordinator.executeTask(target, "Check this answer.", 128).orEmpty()

        assertTrue(result.isEmpty())
        assertTrue(coordinator.failureReason().orEmpty().contains("REVIEWER_ROLE_RESERVED"))
        assertEquals(0, reviewerCalls)
        assertTrue(coordinator.reviewerScoresSnapshot().isEmpty())
    }

    @Test fun `engineering helper and independent reviewer process the supplied diff without tool access`() = runTest {
        val primary = source.copy(compatibleType = ClientType.OPENAI, apiUrl = "https://api.openai.com", model = "gpt-4.1")
        val helper = target.copy(compatibleType = ClientType.OPENROUTER, apiUrl = "https://openrouter.ai/api/v1", model = "qwen/qwen3-8b")
        val reviewer = helper.copy(uid = "independent", model = "anthropic/claude-sonnet-4")
        val calls = mutableListOf<String>()
        val coordinator = LocalDelegationCoordinator(
            primary,
            { config.copy(allowRemoteWorkers = true, localPlatformsOnly = false, targetProfileUid = helper.uid, reviewerEnabled = true, reviewerProfileUid = reviewer.uid) },
            { listOf(helper, reviewer) },
            { _, _, _ -> error("Unexpected transport") },
            generateWithProgress = { _, _, _, _, _ -> error("Tool-capable transport must remain closed") },
            generateTextWithProgress = { profile, prompt, _, _, _ ->
                calls += profile.uid
                assertTrue(prompt.contains("widget.kt"))
                "widget.kt line 7 introduces the requested bounds check."
            },
            generateReviewerWithProgress = { profile, prompt, _, _, _ ->
                calls += profile.uid
                assertTrue(prompt.contains("widget.kt line 7"))
                assertTrue(prompt.contains("execution receipts"))
                """{"review_score":92,"verdict":"PASS","issues":[],"corrections":null}"""
            }
        )
        val result = coordinator.executeTask(helper, "GitHub diff on widget.kt line 7 adds a bounds check. Review the implementation.", 512, allowTools = false)
        assertTrue(result.orEmpty().contains("widget.kt line 7"))
        assertEquals(listOf(helper.uid, reviewer.uid), calls)
        assertEquals(listOf(92), coordinator.reviewerScoresSnapshot())
    }

    @Test fun `direct dispatch cannot bypass reviewer reservation`() = runTest {
        val source = source.copy(compatibleType = ClientType.OPENAI, apiUrl = "https://api.openai.com", model = "gpt-4.1")
        val target = target.copy(compatibleType = ClientType.OPENROUTER, apiUrl = "https://openrouter.ai/api/v1", model = "qwen/qwen3-8b")
        val config = config.copy(allowRemoteWorkers = true, localPlatformsOnly = false)
        val reviewer = target.copy(uid = "reserved", model = "anthropic/claude-sonnet-4")
        val coordinator = LocalDelegationCoordinator(
            source,
            { config.copy(reviewerEnabled = true, reviewerProfileUid = reviewer.uid) },
            { listOf(target, reviewer) },
            { _, _, _ -> error("Reserved reviewer must not be dispatched") }
        )
        assertNull(coordinator.executeTask(reviewer, "Research this", 512))
        assertTrue(coordinator.reviewerScoresSnapshot().isEmpty())
    }

    @Test fun `reviewer rejection triggers correction and rejects after validation limit`() = runTest {
        val source = source.copy(compatibleType = ClientType.OPENAI, apiUrl = "https://api.openai.com", model = "gpt-4.1")
        val target = target.copy(compatibleType = ClientType.OPENROUTER, apiUrl = "https://openrouter.ai/api/v1", model = "qwen/qwen3-8b")
        val config = config.copy(allowRemoteWorkers = true, localPlatformsOnly = false)
        val reviewer = target.copy(uid = "reserved", model = "anthropic/claude-sonnet-4")
        var reviews = 0
        var drafts = 0
        val coordinator = LocalDelegationCoordinator(
            source,
            { config.copy(reviewerEnabled = true, reviewerProfileUid = reviewer.uid, maxLocalModelCalls = 3) },
            { listOf(target, reviewer) },
            { _, _, _ -> error("No legacy callback") },
            generateWithProgress = { profile, _, _, _, _ ->
                assertEquals(target.uid, profile.uid)
                "Finished delegate evidence ${++drafts}"
            },
            generateReviewerWithProgress = { profile, prompt, _, _, _ ->
                reviews++
                assertEquals(reviewer.uid, profile.uid)
                assertTrue(prompt.contains("Finished delegate evidence"))
                """{"review_score":${30 + reviews * 5},"verdict":"REJECT","issues":["Not supported"],"corrections":null}"""
            }
        )
        assertTrue(coordinator.executeTask(target, "Check evidence", 512).orEmpty().startsWith("[REVIEW_REJECTED]"))
        assertEquals(3, reviews)
        assertEquals(listOf(35, 40, 45), coordinator.reviewerScoresSnapshot())
    }

    @Test fun `unchanged rejected evidence stops further review requests`() = runTest {
        val source = source.copy(compatibleType = ClientType.OPENAI, apiUrl = "https://api.openai.com", model = "gpt-4.1")
        val target = target.copy(compatibleType = ClientType.OPENROUTER, apiUrl = "https://openrouter.ai/api/v1", model = "qwen/qwen3-8b")
        val config = config.copy(allowRemoteWorkers = true, localPlatformsOnly = false)
        val reviewer = target.copy(uid = "unchanged-reviewer", model = "anthropic/claude-sonnet-4")
        var reviews = 0
        var drafts = 0
        val coordinator = LocalDelegationCoordinator(
            source,
            { config.copy(reviewerEnabled = true, reviewerProfileUid = reviewer.uid) },
            { listOf(target, reviewer) },
            { _, _, _ ->
                drafts++
                "Unchanged unsupported evidence"
            },
            generateReviewerWithProgress = { _, _, _, _, _ ->
                reviews++
                """{"review_score":35,"verdict":"REJECT","issues":["Not supported"],"corrections":null}"""
            }
        )
        val result = coordinator.executeTask(target, "Check evidence", 512).orEmpty()
        assertTrue(result.startsWith("[REVIEW_REJECTED]"))
        assertTrue(result.contains("No changed evidence"))
        assertEquals(1, reviews)
        assertEquals(2, drafts)
    }

    @Test fun `reviewer accepts repaired evidence only after a second review`() = runTest {
        val source = source.copy(compatibleType = ClientType.OPENAI, apiUrl = "https://api.openai.com", model = "gpt-4.1")
        val target = target.copy(compatibleType = ClientType.OPENROUTER, apiUrl = "https://openrouter.ai/api/v1", model = "qwen/qwen3-8b")
        val config = config.copy(allowRemoteWorkers = true, localPlatformsOnly = false)
        val reviewer = target.copy(uid = "repair-reviewer", model = "anthropic/claude-sonnet-4")
        var drafts = 0
        var reviews = 0
        val coordinator = LocalDelegationCoordinator(
            source,
            { config.copy(reviewerEnabled = true, reviewerProfileUid = reviewer.uid) },
            { listOf(target, reviewer) },
            { _, _, _ -> error("No legacy callback") },
            generateWithProgress = { _, prompt, _, _, _ ->
                drafts++
                if (drafts > 1) assertTrue(prompt.contains("unsupported number"))
                if (drafts == 1) "Unsupported number 99" else "Verified number 42 [S1]"
            },
            generateReviewerWithProgress = { _, prompt, _, _, _ ->
                reviews++
                if (reviews == 1) {
                    """{"review_score":10,"verdict":"REJECT","issues":["unsupported number"],"corrections":null}"""
                } else {
                    assertTrue(prompt.contains("Verified number 42 [S1]"))
                    """{"review_score":90,"verdict":"PASS","issues":[],"corrections":null}"""
                }
            }
        )
        val result = coordinator.executeTask(target, "Check evidence", 512).orEmpty()
        assertTrue(result.contains("Verified number 42 [S1]"))
        assertFalse(result.contains("Unsupported number 99"))
        assertEquals(2, drafts)
        assertEquals(listOf(10, 90), coordinator.reviewerScoresSnapshot())
    }

    @Test fun `invalid reviews retry statelessly and never record zero quality`() = runTest {
        val source = source.copy(compatibleType = ClientType.OPENAI, apiUrl = "https://api.openai.com", model = "gpt-4.1")
        val target = target.copy(compatibleType = ClientType.OPENROUTER, apiUrl = "https://openrouter.ai/api/v1", model = "qwen/qwen3-8b")
        val config = config.copy(allowRemoteWorkers = true, localPlatformsOnly = false)
        val reviewer = target.copy(uid = "reserved", model = "anthropic/claude-sonnet-4")
        val prompts = mutableListOf<String>()
        val caps = mutableListOf<Int>()
        val coordinator = LocalDelegationCoordinator(
            source,
            { config.copy(reviewerEnabled = true, reviewerProfileUid = reviewer.uid) },
            { listOf(target, reviewer) },
            { _, _, _ -> "Finished evidence" },
            generateReviewerWithProgress = { _, prompt, cap, _, _ ->
                prompts += prompt
                caps += cap
                "I will do the original research instead."
            }
        )
        assertTrue(coordinator.executeTask(target, "Original task", 512).orEmpty().contains("REVIEW_FAILED"))
        assertEquals(3, prompts.size)
        assertEquals(1, prompts.distinct().size)
        assertEquals(caps[0], caps[1])
        assertTrue(coordinator.reviewerScoresSnapshot().isEmpty())
    }

    @Test fun `primary only handoff cancels active review and prevents later reviews`() = runTest {
        val source = source.copy(compatibleType = ClientType.OPENAI, apiUrl = "https://api.openai.com", model = "gpt-4.1")
        val target = target.copy(compatibleType = ClientType.OPENROUTER, apiUrl = "https://openrouter.ai/api/v1", model = "qwen/qwen3-8b")
        val config = config.copy(allowRemoteWorkers = true, localPlatformsOnly = false)
        val reviewer = target.copy(uid = "cancel-review", model = "anthropic/claude-sonnet-4")
        val fallback = target.copy(uid = "cancel-fallback", model = "fallback-model")
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        var reviewCancelled = false
        var reviews = 0
        val coordinator = LocalDelegationCoordinator(
            source,
            { config.copy(reviewerEnabled = true, reviewerProfileUid = reviewer.uid, maxLocalModelCalls = 10, maxConcurrentDelegates = 2) },
            { listOf(target, reviewer, fallback) },
            { _, task, _ -> if (task == "fail") error("temporary failure") else "Completed delegate evidence" },
            generateReviewerWithProgress = { _, _, _, _, _ ->
                reviews++
                started.complete(Unit)
                try {
                    kotlinx.coroutines.awaitCancellation()
                } finally {
                    reviewCancelled = true
                }
            },
            onRecoveryRequired = { _, _, _ -> DelegationRecoveryDecision.PrimaryOnly },
            nowMs = { testScheduler.currentTime }
        )
        val review = async { coordinator.executeTask(target, "success", 512) }
        started.await()
        assertNull(coordinator.executeTask(target, "fail", 512))
        assertTrue(review.await().orEmpty().contains("primary model only"))
        assertTrue(reviewCancelled)
        assertTrue(coordinator.reviewerScoresSnapshot().isEmpty())
        assertNull(coordinator.executeTask(target, "later", 512))
        assertEquals(1, reviews)
    }

    @Test fun `review score regression stops correction without accepting rejected claims`() = runTest {
        val source = source.copy(compatibleType = ClientType.OPENAI, apiUrl = "https://api.openai.com", model = "gpt-4.1")
        val target = target.copy(compatibleType = ClientType.OPENROUTER, apiUrl = "https://openrouter.ai/api/v1", model = "qwen/qwen3-8b")
        val config = config.copy(allowRemoteWorkers = true, localPlatformsOnly = false)
        val reviewer = target.copy(uid = "regression-reviewer", model = "anthropic/claude-sonnet-4")
        var calls = 0
        var repairs = 0
        val coordinator = LocalDelegationCoordinator(
            source,
            { config.copy(researchEnabled = false, reviewerEnabled = true, reviewerProfileUid = reviewer.uid, reviewerRetryLimit = 5) },
            { listOf(target, reviewer) },
            { _, _, _ -> "Changed evidence ${++repairs}" },
            generateReviewerWithProgress = { _, _, _, _, _ ->
                calls++
                if (calls == 1) {
                    """{"review_score":35,"verdict":"REJECT","issues":["Unsupported"],"corrections":null}"""
                } else {
                    """{"review_score":20,"verdict":"REJECT","issues":["Still unsupported"],"corrections":null}"""
                }
            }
        )
        val result = coordinator.executeTask(target, "Original task", 512).orEmpty()
        assertTrue(result.contains("REVIEW_REJECTED"))
        assertTrue(result.contains("did not improve"))
        assertEquals(2, calls)
    }

    @Test fun `non research preparation deadline is shared and does not reset with retries`() = runTest {
        var calls = 0
        val coordinator = LocalDelegationCoordinator(
            source,
            { config.copy(researchEnabled = true, preparationTimeoutSeconds = 30, deepResearch = config.deepResearch.copy(enabled = false)) },
            { listOf(target) },
            { _, _, _ ->
                calls++
                delay(60_000)
                "unused"
            },
            nowMs = { testScheduler.currentTime }
        )
        val result = coordinator.prepare("Research latency", emptyList(), "deadline")
        val firstCalls = calls
        assertEquals(LocalResearchOutcome.FAILED, result.outcome)
        assertTrue(result.handoff.contains("PREPARATION_TIMEOUT"))
        coordinator.prepare("Research again", emptyList(), "deadline-again")
        assertEquals(firstCalls, calls)
        assertEquals(30_000L, testScheduler.currentTime)
    }

    @Test fun `repair waste ceiling stops another physical request`() = runTest {
        var calls = 0
        val coordinator = LocalDelegationCoordinator(
            source,
            { config.copy(researchEnabled = false, maxWastedLocalTokensPerTurn = 1000) },
            { listOf(target) },
            { _, _, _ -> "unused" },
            generateWithProgress = { _, _, _, _, progress ->
                calls++
                progress(DelegateProgress(DelegateProgressKind.REPAIR_WASTE, totalTokens = 1000))
                error("A repair should not start")
            }
        )
        coordinator.executeTask(target, "Work", 512)
        assertEquals(1, calls)
        assertEquals(1000L, coordinator.computeStats().repairWastedTokens)
        assertEquals(1, coordinator.computeStats().attempts)
        coordinator.executeTask(target, "Try again", 512)
        assertEquals(1, calls)
    }
}
