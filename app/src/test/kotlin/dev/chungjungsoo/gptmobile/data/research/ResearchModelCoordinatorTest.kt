package dev.chungjungsoo.gptmobile.data.research

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ResearchModelCoordinatorTest {
    private val plan = """{"questions":[],"queries":[],"noResearchNeeded":true}"""
    private fun endpoint(id: String, key: String = id, available: suspend () -> Boolean = { true }, generate: suspend () -> String) =
        ResearchModelEndpoint(id, id, key, id == "local", available) { _, _, _ -> ResearchModelReply(generate(), key, "inv-$id") }

    @Test fun extractionPrefersAcceptedExaminerAndFallsBackToWorker() = runTest {
        var examinerCalls = 0
        var workerCalls = 0
        val examiner = endpoint("examiner") {
            examinerCalls++
            if (examinerCalls > 1) throw java.io.IOException("unavailable")
            """{"claims":[]}"""
        }
        val worker = endpoint("worker") {
            workerCalls++
            """{"claims":[]}"""
        }
        val coordinator = ResearchModelCoordinator(listOf(worker), examiner = examiner)
        assertNotNull(coordinator.generate(ResearchModelStage.EXTRACT, "first", 512))
        assertEquals(1, examinerCalls)
        assertEquals(0, workerCalls)
        assertNotNull(coordinator.generate(ResearchModelStage.EXTRACT, "second", 512))
        assertEquals(1, workerCalls)
    }

    @Test fun wrappedLocalRejectionsAndCooldownsAreNotMisreportedAsTransportFailures() {
        fun wrapped(message: String) = dev.chungjungsoo.gptmobile.data.agent.tool.DelegateGenerationException(
            dev.chungjungsoo.gptmobile.data.agent.tool.DelegateFailureKind.TRANSPORT_FAILURE,
            message,
            0,
            0,
            0,
            true
        )
        assertEquals("ADMISSION", ResearchModelCoordinator.failureCategory(wrapped("RESEARCH_STAGE_TERMINAL: stage is closed")))
        assertEquals("BUDGET_DENIED", ResearchModelCoordinator.failureCategory(wrapped("RESEARCH_OUTPUT_ALLOWANCE: fixed ceiling exceeds hard limit")))
        assertEquals("RATE_LIMITED", ResearchModelCoordinator.failureCategory(wrapped("Blocked locally by saved provider cooldown. The allowance may not have reset.")))
        assertEquals("CONTEXT_LIMIT", ResearchModelCoordinator.failureCategory(wrapped("DELEGATE_OVERSIZED: prompt exceeds capacity")))
        assertEquals("REASONING_ONLY", ResearchModelCoordinator.failureCategory(wrapped("REASONING_BUDGET_EXHAUSTED: no visible answer")))
        assertEquals("EMPTY_OUTPUT", ResearchModelCoordinator.failureCategory(wrapped("NO_VISIBLE_ANSWER: provider returned no answer")))
        assertEquals("OUTPUT_LIMIT", ResearchModelCoordinator.failureCategory(wrapped("completion_repair_budget_exhausted: exhausted the output allowance")))
    }

    @Test fun acceptedPolicyChangeStopsDependentStagesWithoutAnAuthorizationCascade() = runTest {
        var attempts = 0
        val target = endpoint("worker") {
            attempts++
            error("DISPATCH_POLICY_CHANGED: request authorization changed")
        }
        val coordinator = ResearchModelCoordinator(listOf(target))
        repeat(6) { assertNull(coordinator.generate(ResearchModelStage.EXTRACT, "packet-$it", 256)) }
        assertEquals(1, attempts)
        assertEquals(1, coordinator.events.size)
        assertEquals("AUTHORIZATION", coordinator.events.single().failureCategory)
    }

    @Test fun supersededAttemptStopsAllRoutesWithoutQuarantiningTheNextAttempt() = runTest {
        var oldCalls = 0
        var peerCalls = 0
        val old = endpoint("worker") {
            oldCalls++
            throw java.io.IOException("RESEARCH_ATTEMPT_SUPERSEDED")
        }
        val peer = endpoint("peer") {
            peerCalls++
            """{"claims":[]}"""
        }
        val scope = java.util.UUID.randomUUID().toString()
        val coordinator = ResearchModelCoordinator(listOf(old, peer), healthScope = scope)
        repeat(4) { assertNull(coordinator.generate(ResearchModelStage.EXTRACT, "packet-$it", 256)) }
        assertEquals(1, oldCalls)
        assertEquals(0, peerCalls)
        assertEquals("SUPERSEDED", coordinator.events.single().failureCategory)
        val next = ResearchModelCoordinator(listOf(endpoint("worker") { """{"claims":[]}""" }), healthScope = scope)
        assertNotNull(next.generate(ResearchModelStage.EXTRACT, "new attempt", 256))
    }

    @Test fun slowPlanningDoesNotDisableExtractionOnTheSameRoute() = runTest {
        val target = ResearchModelEndpoint("worker", "model", "route", false, { true }, timeoutMillis = 100L) { stage, _, _ ->
            if (stage == ResearchModelStage.PLAN) delay(200)
            ResearchModelReply("""{"claims":[]}""", "route")
        }
        val coordinator = ResearchModelCoordinator(listOf(target))
        repeat(2) { assertNull(coordinator.generate(ResearchModelStage.PLAN, "plan-$it", 256)) }
        assertNotNull(coordinator.generate(ResearchModelStage.EXTRACT, "source", 256))
        assertEquals("SUCCESS", coordinator.events.last().outcome)
    }

    @Test fun completeSchemaAtProviderOutputLimitIsStillAccepted() = runTest {
        val target = ResearchModelEndpoint("worker", "m", "route", false, { true }) { _, _, _ ->
            ResearchModelReply("{\"claims\":[]}", "route", outputLimitReached = true, finishReason = "length")
        }
        val coordinator = ResearchModelCoordinator(listOf(target))
        assertNotNull(coordinator.generate(ResearchModelStage.EXTRACT, "packet", 256))
        assertTrue(coordinator.events.last().stageAccepted)
    }

    @Test fun malformedExactPacketsDoNotRepeatButCorrectedPacketsCanRun() = runTest {
        var attempts = 0
        val target = endpoint("worker") {
            attempts++
            "{"
        }
        val coordinator = ResearchModelCoordinator(listOf(target))
        assertNull(coordinator.generate(ResearchModelStage.EXTRACT, "packet", 256))
        assertNull(coordinator.generate(ResearchModelStage.EXTRACT, "packet", 256))
        assertEquals(1, attempts)
        assertEquals("REQUEST_CONFIGURATION_REJECTED", coordinator.events.last().reason)
        assertNull(coordinator.generate(ResearchModelStage.EXTRACT, "corrected packet", 256))
        assertEquals(2, attempts)
    }

    @Test fun remoteTransportFailuresStopRepeatedSourceDispatchAndAllowPinnedHealthyPeer() = runTest {
        var attempts = 0
        val coordinator = ResearchModelCoordinator(
            listOf(
                endpoint("broken") {
                    attempts++
                    throw java.io.IOException("socket closed")
                },
                endpoint("healthy") { """{"claims":[]}""" }
            )
        )
        repeat(12) { assertNotNull(coordinator.generate(ResearchModelStage.EXTRACT, "source-$it", 512)) }
        assertEquals(1, attempts)
        assertEquals(1, coordinator.events.count { it.profileUid == "broken" })
        assertTrue(coordinator.events.filter { it.profileUid == "healthy" }.all { it.stageAccepted })
    }

    @Test fun outputLimitsDoNotOpenHealthCircuitsForTypedOrReturnedFailures() = runTest {
        for (typed in listOf(false, true)) {
            var attempts = 0
            val target = ResearchModelEndpoint("worker", "model", "route", false, { true }) { _, _, _ ->
                attempts++
                if (attempts <= 2) {
                    if (typed) {
                        throw dev.chungjungsoo.gptmobile.data.agent.tool.DelegateGenerationException(
                            dev.chungjungsoo.gptmobile.data.agent.tool.DelegateFailureKind.OUTPUT_LIMIT,
                            "Output limit",
                            0,
                            0,
                            0,
                            true,
                            partialText = "{\"claims\":["
                        )
                    }
                    ResearchModelReply("{\"claims\":[", "route", transportComplete = true, finishReason = "length", outputLimitReached = true)
                } else {
                    ResearchModelReply("""{"claims":[]}""", "route")
                }
            }
            val coordinator = ResearchModelCoordinator(listOf(target))
            repeat(2) { assertNull(coordinator.generate(ResearchModelStage.EXTRACT, "source", 128)) }
            assertEquals(listOf("OUTPUT_LIMIT", "OUTPUT_LIMIT"), coordinator.events.map { it.failureCategory })
            assertTrue(coordinator.events.all { it.outcome == "FAILED" && !it.schemaValid && !it.stageAccepted })
            assertNotNull(coordinator.generate(ResearchModelStage.EXTRACT, "source", 512))
            assertEquals(3, attempts)
            assertFalse(coordinator.events.any { it.reason == "MODEL_CIRCUIT_OPEN" })
            assertTrue(coordinator.events.last().stageAccepted)
        }
    }

    @Test fun unavailableLocalWorkerIsCheckedOnceAcrossStagesAndRemoteStillRuns() = runTest {
        var checks = 0
        var localGenerations = 0
        val available = {
            checks++
            false
        }
        val local = endpoint("local", available = available) {
            localGenerations++
            plan
        }
        val remote = ResearchModelEndpoint("remote", "remote", "remote", false, { true }) { stage, _, _ ->
            ResearchModelReply(if (stage == ResearchModelStage.PLAN) plan else """{"claims":[]}""", "remote")
        }
        val coordinator = ResearchModelCoordinator(listOf(local, remote))
        for (stage in listOf(ResearchModelStage.PLAN, ResearchModelStage.EXTRACT, ResearchModelStage.EXTRACT)) {
            assertNotNull(coordinator.generate(stage, "source", 256))
        }
        assertEquals(1, checks)
        assertEquals(0, localGenerations)
        assertEquals(1, coordinator.events.count { it.local })
    }

    @Test fun providerCooldownAdmissionNeverCreatesRunningGeneration() = runTest {
        var attempts = 0
        val endpoint = ResearchModelEndpoint("limited", "model", "route", false, { true }, admission = { ResearchAdmission.PROVIDER_COOLDOWN }) { _, _, _ ->
            attempts++
            ResearchModelReply(plan, "route")
        }
        val coordinator = ResearchModelCoordinator(listOf(endpoint))
        repeat(10) { assertNull(coordinator.generate(ResearchModelStage.EXTRACT, "source-$it", 512)) }
        assertEquals(0, attempts)
        assertTrue(coordinator.events.all { it.outcome == "SKIPPED" && it.reason == "PROVIDER_COOLDOWN" && it.failureCategory == "ADMISSION" })
    }

    @Test fun stageCompletionRetainsFailuresBeyondTheBoundedEventHistory() = kotlinx.coroutines.test.runTest {
        var ready = true
        val endpoint = ResearchModelEndpoint("primary", "model", "identity", false, { ready }) { _, _, _ -> ResearchModelReply("""{"claims":[]}""", "identity") }
        val coordinator = ResearchModelCoordinator(listOf(endpoint))
        assertNotNull(coordinator.generate(ResearchModelStage.EXTRACT, "source", 128))
        assertTrue(coordinator.completedStage("extract"))
        ready = false
        assertNull(coordinator.generate(ResearchModelStage.EXTRACT, "another source", 128))
        ready = true
        repeat(205) { coordinator.generate(ResearchModelStage.EXTRACT, "source", 128) }
        assertFalse(coordinator.completedStage("extract"))
        assertTrue(coordinator.events.size <= 200)
    }

    @Test fun groundingRejectionRevokesStageAcceptanceWithoutRewritingSuccessfulTransport() = runTest {
        val worker = ResearchModelCoordinator(listOf(endpoint("primary") { """{"claims":[]}""" }))
        val reply = requireNotNull(worker.generate(ResearchModelStage.EXTRACT, "source", 128))
        assertTrue(worker.events.single().stageAccepted)
        worker.rejectGrounding(reply.invocationId)
        val rejected = worker.events.single()
        assertEquals("VALIDATION_FAILED", rejected.outcome)
        assertEquals("EVIDENCE_VALIDATION", rejected.failureCategory)
        assertTrue(rejected.transportComplete)
        assertTrue(rejected.schemaValid)
        assertFalse(rejected.stageAccepted)
        assertFalse(worker.completedStage("EXTRACT"))
    }

    @Test fun completedOutputLimitTransportCannotBecomeAcceptedStructuredStage() = runTest {
        val endpoint = ResearchModelEndpoint("primary", "model", "identity", false, { true }) { _, _, _ ->
            ResearchModelReply("{\"claims\":[", "identity", transportComplete = true, finishReason = "length", outputLimitReached = true)
        }
        val worker = ResearchModelCoordinator(listOf(endpoint))
        assertNull(worker.generate(ResearchModelStage.EXTRACT, "source", 128))
        val rejected = worker.events.single()
        assertEquals("OUTPUT_LIMIT", rejected.failureCategory)
        assertTrue(rejected.transportComplete)
        assertFalse(rejected.schemaValid)
        assertFalse(rejected.stageAccepted)
        assertFalse(worker.completedStage("EXTRACT"))
    }

    @Test fun localFailureDoesNotCancelPrimaryOrDiscardSuccessfulOutput() = runTest {
        var fallback = 0
        val worker = ResearchModelCoordinator(
            listOf(
                endpoint("local") { error("load failed") },
                endpoint("primary") {
                    fallback++
                    plan
                }
            )
        )
        assertEquals(plan, worker.generate(ResearchModelStage.PLAN, "task", 128)?.text)
        assertEquals(1, fallback)
        assertEquals(listOf("FAILED", "SUCCESS"), worker.events.map { it.outcome })
    }

    @Test fun timeoutUsesNextPinnedEndpointAndStopsRepeatingFailedModel() = runTest {
        var localAttempts = 0
        val worker = ResearchModelCoordinator(
            listOf(
                endpoint("local") {
                    localAttempts++
                    delay(100)
                    plan
                },
                endpoint("primary") { plan }
            ),
            deadlineMillis = 10
        )
        repeat(3) { assertNotNull(worker.generate(ResearchModelStage.PLAN, "task", 128)) }
        assertEquals(1, localAttempts)
        assertEquals(1, worker.events.count { it.profileUid == "local" })
        assertTrue(worker.events.drop(1).all { it.profileUid == "primary" && it.stageAccepted })
    }

    @Test fun unavailableAndMalformedResponsesAreNotSuccessfulReview() = runTest {
        val worker = ResearchModelCoordinator(listOf(endpoint("unavailable", available = { false }) { error("must not dispatch") }, endpoint("malformed") { "plain text, not a review" }))
        assertNull(worker.generate(ResearchModelStage.REVIEW, "evidence", 128, "author"))
        assertEquals(listOf("SKIPPED", "INVALID_RESPONSE"), worker.events.map { it.outcome })
    }

    @Test fun readinessExceptionFallsBackAndNoCandidateIsNotAnInvocation() = runTest {
        val worker = ResearchModelCoordinator(listOf(endpoint("broken", available = { error("readiness unavailable") }) { plan }, endpoint("healthy") { plan }))
        assertNotNull(worker.generate(ResearchModelStage.PLAN, "task", 128))
        val absent = ResearchModelCoordinator(emptyList())
        assertFalse(absent.hasCandidates)
        assertNull(absent.generate(ResearchModelStage.PLAN, "task", 128))
        assertTrue(absent.events.isEmpty())
    }

    @Test fun parentCancellationIsNotRetriedAsProviderFailure() = runTest {
        val started = CompletableDeferred<Unit>()
        var fallback = 0
        val worker = ResearchModelCoordinator(
            listOf(
                endpoint("local") {
                    started.complete(Unit)
                    delay(10_000)
                    plan
                },
                endpoint("primary") {
                    fallback++
                    plan
                }
            )
        )
        val request = async { worker.generate(ResearchModelStage.PLAN, "task", 128) }
        runCurrent()
        started.await()
        request.cancelAndJoin()
        assertEquals(0, fallback)
        assertEquals("CANCELLED", worker.events.last().outcome)
    }

    @Test fun revocationDuringGenerationRetainsTheReplyBeforeBlockingWithoutAcceptingItOrTryingAnotherDestination() = runTest {
        var enabled = true
        var fallback = 0
        val retained = mutableListOf<Triple<String, String, String>>()
        val worker = ResearchModelCoordinator(
            listOf(
                endpoint("local") {
                    enabled = false
                    plan
                },
                endpoint("primary") {
                    fallback++
                    plan
                }
            ),
            stillEnabled = { enabled },
            retainPartial = { stage, profile, text ->
                retained += Triple(stage, profile, text)
                "private-checkpoint"
            },
            onEvent = { if (it.reason == "PERMISSION_REVOKED") assertEquals(plan, retained.single { entry -> entry.first == "PLAN" }.third) }
        )
        assertNull(worker.generate(ResearchModelStage.PLAN, "task", 128))
        assertEquals(0, fallback)
        assertEquals(Triple("PLAN", "local", plan), retained.single { it.first == "PLAN" })
        assertEquals(1, retained.count { it.first.startsWith("PLAN_REQUEST_") })
        val stopped = worker.events.last()
        assertEquals("PERMISSION_REVOKED", stopped.reason)
        assertEquals("private-checkpoint", stopped.checkpointId)
        assertEquals("private-checkpoint", stopped.requestCheckpointId)
        assertTrue(stopped.partialRetained)
        assertTrue(stopped.transportComplete)
        assertFalse(stopped.stageAccepted)
        assertFalse(worker.completedStage("PLAN"))
    }

    @Test fun selectedReasoningStageUsesItsAdmittedBudgetAndStopsBeforeDispatchWhenHardLimitsCannotFit() = runTest {
        val selected = dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2(uid = "selected", name = "Gateway", compatibleType = dev.chungjungsoo.gptmobile.data.model.ClientType.LLAMA, model = "qwen3.5-9b", maxTokens = 4096)
        for (limit in listOf(512, 1024, 2048, 4096)) {
            val dispatched = mutableListOf<Int>()
            val target = ResearchModelEndpoint(
                selected.uid,
                selected.model,
                "selected-route",
                false,
                { true },
                requestBudget = { ResearchProviderBudget.request(selected, it, dev.chungjungsoo.gptmobile.data.context.TokenBudgetSettings(outputTokens = limit)) }
            ) { _, _, cap ->
                dispatched += cap
                ResearchModelReply(plan, "selected-route")
            }
            val worker = ResearchModelCoordinator(listOf(target))
            val prepared = worker.requestBudget(ResearchModelStage.PLAN, 512)
            if (limit < 2048) {
                assertEquals(0, prepared.outputTokens)
                assertNull(worker.generate(ResearchModelStage.PLAN, "task", 512))
                assertTrue(dispatched.isEmpty())
                assertEquals("BUDGET_DENIED", worker.events.single().failureCategory)
            } else {
                assertEquals(2048, prepared.outputTokens)
                assertNotNull(worker.generate(ResearchModelStage.PLAN, "task", prepared.outputTokens))
                assertEquals(listOf(2048), dispatched)
            }
        }
    }

    @Test fun structuredStageCannotDispatchWhenReasoningLeavesNoContextForThePacket() = runTest {
        val selected = dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2(name = "Gateway", compatibleType = dev.chungjungsoo.gptmobile.data.model.ClientType.LLAMA, model = "qwen3.5-9b", maxTokens = 4096)
        var dispatched = false
        val target = ResearchModelEndpoint(
            selected.uid,
            selected.model,
            "selected-route",
            false,
            { true },
            requestBudget = { ResearchProviderBudget.request(selected, it, dev.chungjungsoo.gptmobile.data.context.TokenBudgetSettings(contextTokens = 2048)) }
        ) { _, _, _ ->
            dispatched = true
            ResearchModelReply(plan, "selected-route")
        }
        val worker = ResearchModelCoordinator(listOf(target))
        assertNull(worker.generate(ResearchModelStage.PLAN, "task", 512))
        assertFalse(dispatched)
        assertEquals("RESEARCH_CONTEXT_OR_OUTPUT_CAPACITY", worker.events.single().reason)
        assertFalse(worker.events.single().stageAccepted)
    }

    @Test fun onlyDistinctKnownModelsCanClaimIndependentReview() = runTest {
        val review = """{"verdict":"Supported","relevance":"Relevant","questionId":"Q1"}"""
        for ((reviewer, author, expected) in listOf(Triple("known-B", "known-A", true), Triple("known-A", "known-A", false), Triple("", "known-A", false), Triple("known-B", "", false))) {
            val worker = ResearchModelCoordinator(emptyList(), endpoint("reviewer", reviewer) { review })
            assertEquals(expected, worker.generate(ResearchModelStage.REVIEW, "quoted evidence", 128, author)?.independent)
        }
    }

    @Test fun persistedTimelineDoesNotExposePromptOrModelOutput() = runTest {
        val worker = ResearchModelCoordinator(listOf(endpoint("primary") { plan }))
        worker.generate(ResearchModelStage.PLAN, "PRIVATE_SOURCE_SENTINEL", 128)
        val snapshot = ResearchSnapshot("task", modelEvents = worker.events)
        val restored = ResearchSnapshot.parse(snapshot.json())!!
        assertEquals(worker.events, restored.modelEvents)
        assertFalse(snapshot.json().toString().contains("PRIVATE_SOURCE_SENTINEL"))
        assertTrue(restored.modelEvents.single().inputTokensEstimate > 0)
    }

    @Test fun failedPlanningDoesNotOpenTheExtractionOrReviewCircuit() = runTest {
        val endpoint = ResearchModelEndpoint("worker", "model", "same-model", false, { true }) { stage, _, _ ->
            if (stage == ResearchModelStage.PLAN) error("planner schema failed")
            ResearchModelReply(if (stage == ResearchModelStage.EXTRACT) """{"claims":[]}""" else """{"verdict":"Insufficient","relevance":"Relevant","questionId":"Q1"}""", "same-model")
        }
        val coordinator = ResearchModelCoordinator(listOf(endpoint))
        repeat(2) { assertNull(coordinator.generate(ResearchModelStage.PLAN, "task", 128)) }
        assertNull(coordinator.generate(ResearchModelStage.PLAN, "task", 128))
        assertNotNull(coordinator.generate(ResearchModelStage.EXTRACT, "source", 128))
        assertNotNull(coordinator.generate(ResearchModelStage.REVIEW, "claim", 128))
        assertEquals(listOf("PLAN"), coordinator.events.filter { it.reason == "MODEL_CIRCUIT_OPEN" }.map { it.stage })
    }

    @Test fun failedStageCanRecoverAfterBoundedCooldown() = runTest {
        var now = 0L
        var healthy = false
        var attempts = 0
        val coordinator = ResearchModelCoordinator(
            listOf(
                endpoint("worker") {
                    attempts++
                    if (!healthy) error("provider unavailable")
                    plan
                }
            ),
            monotonicClock = { now }
        )
        repeat(3) { assertNull(coordinator.generate(ResearchModelStage.PLAN, "task", 128)) }
        assertEquals(2, attempts)
        now = 30_001
        healthy = true
        assertNotNull(coordinator.generate(ResearchModelStage.PLAN, "task", 128))
        assertEquals(3, attempts)
    }

    @Test fun failureBeforeInvocationRecordsSanitizedOrigin() = runTest {
        val coordinator = ResearchModelCoordinator(listOf(endpoint("worker", available = { throw IllegalArgumentException("PRIVATE_SOURCE_SENTINEL") }) { plan }))
        assertNull(coordinator.generate(ResearchModelStage.PLAN, "task", 128))
        val event = coordinator.events.single()
        assertEquals("READINESS", event.failurePhase)
        assertEquals("ARGUMENT_VALIDATION", event.failureCategory)
        assertEquals("IllegalArgumentException", event.exceptionType)
        assertNull(event.invocationId)
        assertFalse(event.toString().contains("PRIVATE_SOURCE_SENTINEL"))
    }

    @Test fun onlyOneHalfOpenProbeRunsAfterCircuitCooldown() = runTest {
        var now = 0L
        var attempts = 0
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val coordinator = ResearchModelCoordinator(
            listOf(
                endpoint("worker") {
                    attempts++
                    if (attempts <= 2) error("provider failed")
                    started.complete(Unit)
                    release.await()
                    plan
                }
            ),
            monotonicClock = { now }
        )
        repeat(2) { assertNull(coordinator.generate(ResearchModelStage.PLAN, "task", 128)) }
        now = 30_001
        val probe = async { coordinator.generate(ResearchModelStage.PLAN, "task", 128) }
        started.await()
        assertNull(coordinator.generate(ResearchModelStage.PLAN, "another task", 128))
        assertEquals(3, attempts)
        release.complete(Unit)
        assertNotNull(probe.await())
    }

    @Test fun noticeOnlyFailuresOpenSharedCircuitAcrossStructuredStages() = runTest {
        var attempts = 0
        val worker = ResearchModelCoordinator(
            listOf(
                endpoint("primary") {
                    attempts++
                    "This model reached its response limit. Would you like me to continue?"
                }
            )
        )
        assertNull(worker.generate(ResearchModelStage.PLAN, "task", 1536))
        assertNull(worker.generate(ResearchModelStage.EXTRACT, "source", 2048))
        assertNull(worker.generate(ResearchModelStage.FIND_GAPS, "task", 1536))
        assertEquals(2, attempts)
        assertEquals("MODEL_CIRCUIT_OPEN", worker.events.last().reason)
        assertFalse(worker.completedStage("PLAN"))
    }

    @Test fun reasoningOnlyCompletionUsesPinnedPeerAndRecordsTypedOutcome() = runTest {
        val empty = ResearchModelEndpoint("reasoning", "model", "route", false, { true }) { _, _, _ ->
            ResearchModelReply("", "route", reasoningTokens = 512, outputTokens = 512)
        }
        val worker = ResearchModelCoordinator(listOf(empty, endpoint("healthy") { plan }))
        assertEquals(plan, worker.generate(ResearchModelStage.PLAN, "task", 512)?.text)
        val failed = worker.events.first()
        assertEquals(dev.chungjungsoo.gptmobile.research.reliability.ProviderOutcome.REASONING_ONLY, failed.providerOutcome)
        assertTrue(failed.transportComplete)
        assertFalse(failed.stageAccepted)
        assertEquals(dev.chungjungsoo.gptmobile.research.reliability.ProviderOutcome.SUCCESS_VISIBLE, worker.events.last().providerOutcome)
    }

    @Test fun invalidRequestIsNotRepeatedAfterCheckpointRestoreButNewConfigurationCanRun() = runTest {
        var calls = 0
        val broken = endpoint("broken") {
            calls++
            throw java.io.IOException("HTTP 422 invalid request")
        }
        val first = ResearchModelCoordinator(listOf(broken), healthScope = "request-restore-test")
        assertNull(first.generate(ResearchModelStage.PLAN, "original", 512))
        assertEquals("REQUEST_INVALID", first.events.single().failureCategory)
        val saved = kotlinx.serialization.json.Json.encodeToString(
            kotlinx.serialization.builtins.ListSerializer(ResearchModelEvent.serializer()),
            first.events
        )
        val restored = ResearchModelCoordinator(listOf(broken), healthScope = "request-restore-test")
        restored.restoreProviderFailures(
            kotlinx.serialization.json.Json.decodeFromString(
                kotlinx.serialization.builtins.ListSerializer(ResearchModelEvent.serializer()),
                saved
            )
        )
        assertNull(restored.generate(ResearchModelStage.PLAN, "original", 512))
        assertEquals(1, calls)
        assertEquals("REQUEST_CONFIGURATION_REJECTED", restored.events.single().reason)
        assertNull(restored.generate(ResearchModelStage.PLAN, "different packet", 512))
        assertEquals(2, calls)
        assertNull(restored.generate(ResearchModelStage.PLAN, "original", 1024))
        assertEquals(3, calls)
    }

    @Test fun invalidExaminerRequestIsNotRepeatedAfterCheckpointRestore() = runTest {
        var calls = 0
        val examiner = endpoint("examiner") {
            calls++
            throw java.io.IOException("HTTP 422 invalid request")
        }
        val first = ResearchModelCoordinator(emptyList(), healthScope = "examiner-restore-test", examiner = examiner)
        assertNull(first.generate(ResearchModelStage.EXTRACT, "original", 512))
        assertEquals("REQUEST_INVALID", first.events.single().failureCategory)

        val restored = ResearchModelCoordinator(emptyList(), healthScope = "examiner-restore-test", examiner = examiner)
        restored.restoreProviderFailures(first.events)
        assertNull(restored.generate(ResearchModelStage.EXTRACT, "original", 512))
        assertEquals(1, calls)
        assertEquals("REQUEST_CONFIGURATION_REJECTED", restored.events.single().reason)
        assertNull(restored.generate(ResearchModelStage.EXTRACT, "corrected", 512))
        assertEquals(2, calls)

        val other = ResearchModelCoordinator(emptyList(), healthScope = "examiner-other-turn", examiner = examiner)
        other.restoreProviderFailures(first.events)
        assertNull(other.generate(ResearchModelStage.EXTRACT, "original", 512))
        assertEquals(3, calls)
    }

    @Test fun rejectedConfigurationsCannotLeakAcrossAcceptedTurns() = runTest {
        val broken = endpoint("broken") { throw java.io.IOException("HTTP 400 invalid request") }
        val first = ResearchModelCoordinator(listOf(broken), healthScope = "turn-one")
        first.generate(ResearchModelStage.PLAN, "task", 512)
        var calls = 0
        val second = ResearchModelCoordinator(
            listOf(
                endpoint("broken") {
                    calls++
                    plan
                }
            ),
            healthScope = "turn-two"
        )
        second.restoreProviderFailures(first.events)
        assertNotNull(second.generate(ResearchModelStage.PLAN, "task", 512))
        assertEquals(1, calls)
    }

    @Test fun completedReasoningBudgetExhaustionIsNotMislabelledAsOrdinaryTruncation() = runTest {
        val reasoningEndpoint = ResearchModelEndpoint("reasoning", "model", "route", false, { true }) { _, _, _ ->
            kotlinx.coroutines.currentCoroutineContext()[ResearchStageTrace]?.usage(
                ResearchUsageObservation("reasoning-invocation", outputTokens = 512, visibleOutputEstimate = 0, reasoningTokens = 512)
            )
            throw dev.chungjungsoo.gptmobile.data.agent.tool.DelegateGenerationException(
                dev.chungjungsoo.gptmobile.data.agent.tool.DelegateFailureKind.OUTPUT_LIMIT,
                "Output limit reached",
                10,
                512,
                522,
                false,
                transportComplete = true
            )
        }
        val worker = ResearchModelCoordinator(listOf(reasoningEndpoint, endpoint("healthy") { plan }))
        assertNotNull(worker.generate(ResearchModelStage.PLAN, "task", 512))
        assertEquals("REASONING_ONLY", worker.events.first().failureCategory)
        assertEquals(dev.chungjungsoo.gptmobile.research.reliability.ProviderOutcome.REASONING_ONLY, worker.events.first().providerOutcome)
        assertTrue(worker.events.first().transportComplete)
        assertFalse(worker.events.first().stageAccepted)
    }
}
