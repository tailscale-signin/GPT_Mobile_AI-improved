package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.provider.withRemoteInferenceAdmission
import dev.chungjungsoo.gptmobile.data.dto.openai.response.GatewayProgress
import dev.chungjungsoo.gptmobile.data.localruntime.InferenceAdmission
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ProgressWatchdogSessionTest {
    @Test
    fun queuedRemoteRoundDoesNotConsumeModelProgressDeadline() = runTest {
        val holding = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val benchmark = launch {
            InferenceAdmission.benchmark {
                holding.complete(Unit)
                release.await()
            }
        }
        holding.await()
        var dispatched = false
        val session = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                dispatched = true
                delay(500)
                emit(ProviderEvent.TextDelta("answer"))
                emit(ProviderEvent.Completed)
            }
        }
        val round = async {
            session.withRemoteInferenceAdmission("remote-queue")
                .withProgressWatchdog(1000, 1000, 10_000, nowMillis = { testScheduler.currentTime })
                .streamRound(emptyList(), emptyList()).toList()
        }
        runCurrent()
        advanceTimeBy(3000)
        runCurrent()
        assertTrue(round.isActive)
        assertEquals(false, dispatched)
        release.complete(Unit)
        benchmark.join()
        assertEquals(listOf(ProviderEvent.TextDelta("answer"), ProviderEvent.Completed), round.await())
        assertTrue(dispatched)
    }

    @Test
    fun modelStallAfterAdmissionStillUsesTheOriginalProgressAllowance() = runTest {
        val holding = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val benchmark = launch {
            InferenceAdmission.benchmark {
                holding.complete(Unit)
                release.await()
            }
        }
        holding.await()
        val session = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> { delay(10_000) }
        }
        val round = async {
            session.withRemoteInferenceAdmission("post-queue-stall")
                .withProgressWatchdog(1000, 1000, 10_000, nowMillis = { testScheduler.currentTime })
                .streamRound(emptyList(), emptyList()).toList()
        }
        runCurrent()
        advanceTimeBy(3000)
        runCurrent()
        assertTrue(round.isActive)
        release.complete(Unit)
        benchmark.join()
        val failure = round.await().filterIsInstance<ProviderEvent.Failed>().single()
        assertEquals("MODEL_PROGRESS_TIMEOUT", failure.progressDeadline?.deadline)
        assertEquals(4000L, testScheduler.currentTime)
    }

    @Test
    fun queuedRemoteRoundStillHonorsAcceptedOverallDeadlineWithoutDispatch() = runTest {
        val holding = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val benchmark = launch {
            InferenceAdmission.benchmark {
                holding.complete(Unit)
                release.await()
            }
        }
        holding.await()
        var dispatched = false
        val session = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                dispatched = true
                emit(ProviderEvent.Completed)
            }
        }
        val events = session.withRemoteInferenceAdmission("remote-deadline")
            .withProgressWatchdog(100, 100, 1000, nowMillis = { testScheduler.currentTime })
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(false, dispatched)
        assertEquals("RUN_DEADLINE_EXCEEDED", events.filterIsInstance<ProviderEvent.Failed>().single().progressDeadline?.deadline)
        assertEquals(1000L, testScheduler.currentTime)
        assertTrue(InferenceAdmission.blockers.value.isEmpty())
        release.complete(Unit)
        benchmark.join()
    }

    @Test
    fun acceptedRoundDeadlineIsNotRoundedUpToTheWatchdogPollInterval() = runTest {
        val session = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                emit(ProviderEvent.ThinkingDelta("work"))
                delay(10_000)
                emit(ProviderEvent.Completed)
            }
        }
        for (limit in listOf(75L, 1250L)) {
            val started = testScheduler.currentTime
            val events = session.withProgressWatchdog(roundMillis = limit, nowMillis = { testScheduler.currentTime })
                .streamRound(emptyList(), emptyList()).toList()
            val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
            assertEquals("RUN_DEADLINE_EXCEEDED", failure.progressDeadline?.deadline)
            assertEquals(limit, failure.progressDeadline?.elapsedMillis)
            assertEquals(limit, testScheduler.currentTime - started)
            assertTrue(events.none { it == ProviderEvent.Completed })
        }
    }

    @Test
    fun profileConnectionTimeoutIsCarriedIntoThePhysicalTransportContext() = runTest {
        var observed: Long? = null
        val session = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                observed = kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.network.ProfileConnectionTimeout]?.millis
                emit(ProviderEvent.Completed)
            }
        }
        session.withProgressWatchdog(settings = ProgressDeadlineSettings(connectMillis = 12_000), nowMillis = { testScheduler.currentTime }).streamRound(emptyList(), emptyList()).toList()
        assertEquals(12_000L, observed)
    }

    @Test
    fun latePrefillLabelDoesNotRestartTheFirstProgressDeadline() = runTest {
        val session = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                delay(900)
                emit(ProviderEvent.PhaseChanged(dev.chungjungsoo.gptmobile.data.localruntime.LocalInferencePhase.PREFILL))
                delay(5000)
            }
        }
        val events = session.withProgressWatchdog(1000, 1000, nowMillis = { testScheduler.currentTime }).streamRound(emptyList(), emptyList()).toList()
        assertEquals("MODEL_PROGRESS_TIMEOUT", events.filterIsInstance<ProviderEvent.Failed>().single().progressDeadline?.deadline)
        assertEquals(1000L, testScheduler.currentTime)
    }

    @Test
    fun stalledRoundKeepsPartialTextAndStopsDespiteHeartbeats() = runTest {
        val session = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                emit(ProviderEvent.TextDelta("partial evidence"))
                repeat(50) {
                    delay(100)
                    emit(ProviderEvent.GatewayProgressUpdate(GatewayProgress(event = "heartbeat", timestamp = it.toDouble())))
                }
                emit(ProviderEvent.Completed)
            }
        }
        val events = session.withProgressWatchdog(1000, 1000, 5000) { testScheduler.currentTime }.streamRound(emptyList(), emptyList()).toList()
        assertEquals(ProviderEvent.TextDelta("partial evidence"), events.first())
        assertTrue(events.last() is ProviderEvent.Failed)
        assertTrue(testScheduler.currentTime <= 2000)
        assertTrue(events.none { it == ProviderEvent.Completed })
    }

    @Test
    fun productiveRoundCompletesWithoutFalseTimeout() = runTest {
        val session = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                repeat(6) {
                    delay(400)
                    emit(ProviderEvent.TextDelta("part $it"))
                }
                emit(ProviderEvent.Completed)
            }
        }
        val events = session.withProgressWatchdog(1000, 1000, 5000) { testScheduler.currentTime }.streamRound(emptyList(), emptyList()).toList()
        assertEquals(ProviderEvent.Completed, events.last())
        assertTrue(events.none { it is ProviderEvent.Failed })
    }

    @Test
    fun lc09ActiveReasoningCanExceedOldRoundCutoff() = runTest {
        val session = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                repeat(5) {
                    delay(50_000)
                    emit(ProviderEvent.ThinkingDelta("working $it"))
                }
                emit(ProviderEvent.TextDelta("visible answer"))
                emit(ProviderEvent.Completed)
            }
        }
        val events = session.withProgressWatchdog(nowMillis = { testScheduler.currentTime }).streamRound(emptyList(), emptyList()).toList()
        assertEquals(250_000L, testScheduler.currentTime)
        assertEquals(ProviderEvent.Completed, events.last())
        assertTrue(events.none { it is ProviderEvent.Failed })
    }

    @Test
    fun lc11ReasoningThenStallIsNotContextOverflow() = runTest {
        val session = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                emit(ProviderEvent.ThinkingDelta("reasoning"))
                delay(200_000)
            }
        }
        val events = session.withProgressWatchdog(nowMillis = { testScheduler.currentTime }).streamRound(emptyList(), emptyList()).toList()
        assertEquals(1, events.filterIsInstance<ProviderEvent.Failed>().size)
        assertTrue(events.filterIsInstance<ProviderEvent.Failed>().single().message.startsWith("GENERATION_STALLED"))
    }

    @Test
    fun lc14NonCooperativeTransportCannotWithholdTerminalOutcome() = runTest {
        val session = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                try {
                    delay(100_000)
                } finally {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { delay(30_000) }
                }
            }
        }
        val events = session.withProgressWatchdog(1000, 1000, 5000) { testScheduler.currentTime }.streamRound(emptyList(), emptyList()).toList()
        assertEquals(1, events.filterIsInstance<ProviderEvent.Failed>().size)
        assertTrue(testScheduler.currentTime <= 6000)
        testScheduler.advanceUntilIdle()
    }

    @Test
    fun completedAnswerFinishesWithinCleanupBudgetWhileTransportKeepsItsLease() = runTest {
        var transportClosed = false
        val session = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                try {
                    emit(ProviderEvent.TextDelta("verified answer"))
                    emit(ProviderEvent.Completed)
                } finally {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { delay(30_000) }
                    transportClosed = true
                }
            }
        }
        val events = session.withProgressWatchdog(1000, 1000, 5000) { testScheduler.currentTime }.streamRound(emptyList(), emptyList()).toList()
        assertEquals(listOf(ProviderEvent.TextDelta("verified answer"), ProviderEvent.Completed), events)
        assertTrue("The delivered terminal decision must not wait for an uncooperative close", testScheduler.currentTime <= 5000)
        assertEquals(false, transportClosed)
        testScheduler.advanceUntilIdle()
        assertEquals(true, transportClosed)
    }

    @Test
    fun deliveredFailureIsPreservedWhileNonCooperativeCleanupIsBounded() = runTest {
        var transportClosed = false
        val failure = ProviderEvent.Failed("Original provider failure")
        val session = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                try {
                    emit(ProviderEvent.ThinkingDelta("retained reasoning"))
                    emit(failure)
                } finally {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { delay(30_000) }
                    transportClosed = true
                }
            }
        }
        val events = session.withProgressWatchdog(1000, 1000, 5000) { testScheduler.currentTime }.streamRound(emptyList(), emptyList()).toList()
        assertEquals(listOf(ProviderEvent.ThinkingDelta("retained reasoning"), failure), events)
        assertTrue("The original failure must finish within the cleanup budget", testScheduler.currentTime <= 5000)
        assertEquals(false, transportClosed)
        testScheduler.advanceUntilIdle()
        assertEquals(true, transportClosed)
    }

    @Test
    fun advancingCountersKeepPrefillAliveButRepeatedCountersDoNot() = runTest {
        val session = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                emit(ProviderEvent.PhaseChanged(dev.chungjungsoo.gptmobile.data.localruntime.LocalInferencePhase.PREFILL))
                repeat(4) {
                    delay(400)
                    emit(ProviderEvent.Usage(inputTokens = (it + 1) * 100))
                }
                repeat(20) {
                    delay(200)
                    emit(ProviderEvent.Usage(inputTokens = 400))
                }
            }
        }
        val events = session.withProgressWatchdog(1000, 1000, nowMillis = { testScheduler.currentTime }).streamRound(emptyList(), emptyList()).toList()
        val deadline = requireNotNull(events.filterIsInstance<ProviderEvent.Failed>().single().progressDeadline)
        assertEquals(ObservedProgressStage.PREFILL, deadline.stage)
        assertEquals("GENERATION_STALLED", deadline.deadline)
        assertEquals(false, deadline.visibleOutputObserved)
        assertTrue(deadline.elapsedMillis in 2600..3000)
    }

    @Test
    fun repeatedStageLabelsAndAlternatingOldCheckpointsCannotKeepAStallAlive() = runTest {
        val session = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                repeat(30) {
                    delay(100)
                    emit(ProviderEvent.GatewayProgressUpdate(GatewayProgress(event = "checkpoint", checkpoint = if (it % 2 == 0) 2 else 1, phase = "prefill")))
                }
            }
        }
        val events = session.withProgressWatchdog(1000, 1000, nowMillis = { testScheduler.currentTime }).streamRound(emptyList(), emptyList()).toList()
        assertEquals(1, events.filterIsInstance<ProviderEvent.Failed>().size)
        assertTrue(testScheduler.currentTime <= 2000)
    }

    @Test
    fun queueDeadlineIsSeparateAndAnExplicitTotalDeadlineStillBoundsProductiveReasoning() = runTest {
        fun session(queued: Boolean) = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                repeat(30) {
                    emit(if (queued) ProviderEvent.GatewayProgressUpdate(GatewayProgress(event = "heartbeat", phase = "queued")) else ProviderEvent.ThinkingDelta("work"))
                    delay(100)
                }
            }
        }
        val queued = session(true).withProgressWatchdog(settings = ProgressDeadlineSettings(queueMillis = 500), nowMillis = { testScheduler.currentTime }).streamRound(emptyList(), emptyList()).toList()
        assertEquals("QUEUE_DEADLINE_EXCEEDED", queued.filterIsInstance<ProviderEvent.Failed>().single().progressDeadline?.deadline)
        val active = session(false).withProgressWatchdog(settings = ProgressDeadlineSettings(roundDeadlineMillis = 500), nowMillis = { testScheduler.currentTime }).streamRound(emptyList(), emptyList()).toList()
        assertEquals("RUN_DEADLINE_EXCEEDED", active.filterIsInstance<ProviderEvent.Failed>().single().progressDeadline?.deadline)
    }

    @Test
    fun adaptiveObservationsAreScopedBoundedAndNeverOverrideUserValues() {
        val history = AdaptiveProgressHistory()
        repeat(3) { history.record("runtime-a-size-1", 150_000, "runtime-a-$it") }
        assertEquals(300_000L, history.firstProgressMillis("runtime-a-size-1", 180_000, ProgressDeadlineSettings()))
        assertEquals(180_000L, history.firstProgressMillis("runtime-b-size-1", 180_000, ProgressDeadlineSettings()))
        assertEquals(20_000L, history.firstProgressMillis("runtime-a-size-1", 180_000, ProgressDeadlineSettings(firstProgressMillis = 20_000)))
        repeat(3) { history.record("slow", Long.MAX_VALUE, "slow-$it") }
        assertEquals(900_000L, history.firstProgressMillis("slow", 180_000, ProgressDeadlineSettings()))
    }

    @Test
    fun roundTimingCannotBorrowPriorOrRetryReceiptsAndSeparatesAcceptedEffort() = runTest {
        val runtime = dev.chungjungsoo.gptmobile.data.context.RuntimeFingerprint(
            "connection",
            "route",
            "credential",
            "model",
            "model",
            "epoch",
            "template",
            "allocation"
        )
        val receipt = dev.chungjungsoo.gptmobile.data.context.RequestAdmission.prepare(
            "payload",
            "primary",
            dev.chungjungsoo.gptmobile.data.context.CapacitySnapshot(runtime, 10_000),
            dev.chungjungsoo.gptmobile.data.context.RequestMeasurement(
                1,
                1,
                dev.chungjungsoo.gptmobile.data.context.TokenMeasurementKind.UTF8_ESTIMATE
            ),
            128,
            "permissions"
        ).receipt.copy(physicalAttemptId = "prior")
        val history = AdaptiveProgressHistory { testScheduler.currentTime }
        val effort = IntelligenceEffort.DEEP
        val key = requireNotNull(progressObservationKey(listOf(receipt), 0, effort))
        val proKey = requireNotNull(progressObservationKey(listOf(receipt), 0, IntelligenceEffort.PRO))
        val reducedKey = requireNotNull(progressObservationKey(listOf(receipt.copy(outputTokens = 64)), 0, effort))
        val settings = ProgressDeadlineSettings()
        fun allowance(cohort: String = key) = history.firstProgressMillis(cohort, 100L, settings)

        suspend fun runRound(kind: String, freshAttempt: String = "new") {
            val dispatch = dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext(emptySet()).apply {
                receipts += receipt
            }
            val session = object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                    if (kind in listOf("fresh", "retry", "replacement", "reused")) {
                        dispatch.receipts += receipt.copy(physicalAttemptId = if (kind == "reused") "prior" else freshAttempt)
                    }
                    delay(300L)
                    emit(ProviderEvent.TextDelta("answer"))
                    if (kind == "retry" || kind == "late") {
                        dispatch.receipts += receipt.copy(physicalAttemptId = "later")
                    }
                    if (kind == "replacement") {
                        dispatch.receipts[1] = receipt.copy(physicalAttemptId = "replacement")
                    }
                    emit(ProviderEvent.Completed)
                }
            }
            val events = kotlinx.coroutines.withContext(dispatch + AcceptedIntelligenceEffortScope(effort)) {
                session.withProgressWatchdog(
                    1000L,
                    1000L,
                    history = history,
                    nowMillis = { testScheduler.currentTime }
                ).streamRound(emptyList(), emptyList()).toList()
            }
            assertEquals(listOf(ProviderEvent.TextDelta("answer"), ProviderEvent.Completed), events)
        }

        assertEquals(null, progressObservationKey(listOf(receipt), 1, effort))
        assertEquals(null, progressObservationKey(listOf(receipt.copy(physicalAttemptId = null)), 0, effort))
        assertEquals(null, progressObservationKey(listOf(receipt, receipt.copy(physicalAttemptId = "retry")), 0, effort))
        assertEquals(null, progressObservationKey(listOf(receipt, receipt), 1, effort))
        for (kind in listOf("prior", "late", "retry", "reused", "replacement")) {
            repeat(3) { runRound(kind) }
            assertEquals(100L, allowance())
        }
        repeat(3) { runRound("fresh", "same-attempt") }
        assertEquals(100L, allowance())
        repeat(2) { runRound("fresh", "independent-$it") }
        assertEquals(600L, allowance())
        assertEquals(100L, allowance(proKey))
        assertEquals(100L, allowance(reducedKey))
        assertEquals(20L, history.firstProgressMillis(key, 100L, ProgressDeadlineSettings(firstProgressMillis = 20L)))
    }

    @Test
    fun adaptiveObservationsRejectReplayedAttemptsAcrossCohortsAndCapacityEviction() {
        var now = 0L
        val history = AdaptiveProgressHistory { now }
        val settings = ProgressDeadlineSettings()
        fun allowance(key: String) = history.firstProgressMillis(key, 100L, settings)

        history.record("first", 300L, "replay")
        repeat(3) { history.record("second", 300L, "replay") }
        assertEquals(100L, allowance("second"))
        // Evict the original cohort without evicting its unexpired physical identity.
        repeat(129) { history.record("cohort-$it", 300L, "attempt-$it") }
        history.record("second", 300L, "replay")
        history.record("second", 300L, "unique-1")
        history.record("second", 300L, "unique-2")
        assertEquals(100L, allowance("second"))
        history.record("second", 300L, "unique-3")
        assertEquals(600L, allowance("second"))
        repeat(3963) { history.record("capacity", 300L, "capacity-$it") }
        repeat(3) { history.record("overflow", 300L, "overflow-$it") }
        assertEquals(100L, allowance("overflow"))
        now = 1_800_000L
        repeat(3) { history.record("overflow", 300L, "overflow-$it") }
        assertEquals(600L, allowance("overflow"))
    }

    @Test
    fun activeCohortSurvivesCapacityPressureWithoutKeepingStaleCohorts() {
        val history = AdaptiveProgressHistory { 1000L }
        val settings = ProgressDeadlineSettings()
        repeat(3) { history.record("active", 300L, "active-$it") }
        repeat(3) { history.record("cold", 300L, "cold-$it") }
        repeat(126) { history.record("cohort-$it", 300L, "attempt-$it") }
        history.record("active", 300L, "active-refresh")
        history.record("new", 300L, "new-attempt")
        assertEquals(600L, history.firstProgressMillis("active", 100L, settings))
        assertEquals(100L, history.firstProgressMillis("cold", 100L, settings))
        // Replaying an evicted cohort's old attempt still cannot train the history.
        repeat(3) { history.record("cold", 300L, "cold-$it") }
        assertEquals(100L, history.firstProgressMillis("cold", 100L, settings))
    }

    @Test
    fun adaptiveProgressSamplesExpireIndependentlyWithoutChangingExplicitLimits() {
        var now = 0L
        val history = AdaptiveProgressHistory { now }
        val settings = ProgressDeadlineSettings()
        fun allowance(key: String = "slow", config: ProgressDeadlineSettings = settings, fallback: Long = 180_000L): Long =
            history.firstProgressMillis(key, fallback, config)

        repeat(3) { history.record("slow", 450_000L, "initial-$it") }
        assertEquals(900_000L, allowance())
        now = 1_799_999L
        history.record("slow", 100_000L, "recent")
        assertEquals(900_000L, allowance())
        repeat(3) { history.record("other", 200_000L, "other-$it") }
        now = 1_800_000L
        assertEquals(180_000L, allowance())
        assertEquals(400_000L, allowance("other"))
        history.record("slow", 150_000L, "requalified-1")
        assertEquals(180_000L, allowance())
        history.record("slow", 150_000L, "requalified-2")
        assertEquals(300_000L, allowance())
        assertEquals(20_000L, allowance(config = ProgressDeadlineSettings(firstProgressMillis = 20_000L)))
        assertEquals(180_000L, allowance(config = ProgressDeadlineSettings(adaptiveFirstProgress = false)))
        assertEquals(400_000L, allowance(fallback = 400_000L))
        now = 1_799_998L
        assertEquals(180_000L, allowance())
        assertEquals(180_000L, allowance("other"))
    }
}
