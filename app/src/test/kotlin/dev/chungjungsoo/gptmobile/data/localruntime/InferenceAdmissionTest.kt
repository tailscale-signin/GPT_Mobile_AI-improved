package dev.chungjungsoo.gptmobile.data.localruntime

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InferenceAdmissionTest {
    @Test
    fun benchmarkWaitsForChatAndAllowsItsOwnNestedInference() = runBlocking {
        val enteredChat = CompletableDeferred<Unit>()
        val releaseChat = CompletableDeferred<Unit>()
        val enteredBenchmark = CompletableDeferred<Unit>()
        val chat = launch {
            InferenceAdmission.shared {
                enteredChat.complete(Unit)
                releaseChat.await()
            }
        }
        enteredChat.await()
        val benchmark = launch { InferenceAdmission.benchmark { InferenceAdmission.shared { enteredBenchmark.complete(Unit) } } }
        yield()
        assertFalse(enteredBenchmark.isCompleted)
        releaseChat.complete(Unit)
        benchmark.join()
        chat.join()
        assertTrue(enteredBenchmark.isCompleted)
    }

    @Test
    fun canceledBenchmarkWaiterDoesNotBlockNewChat() = runBlocking {
        val release = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val chat = launch {
            InferenceAdmission.shared {
                entered.complete(Unit)
                release.await()
            }
        }
        entered.await()
        val waiting = launch { InferenceAdmission.benchmark { error("Must not acquire") } }
        yield()
        waiting.cancel()
        waiting.join()
        release.complete(Unit)
        chat.join()
        var resumed = false
        InferenceAdmission.shared { resumed = true }
        assertTrue(resumed)
    }

    @Test
    fun canceledChatWaiterDoesNotCorruptReaderCount() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val benchmark = launch {
            InferenceAdmission.benchmark {
                entered.complete(Unit)
                release.await()
            }
        }
        entered.await()
        val waitingChat = launch { InferenceAdmission.shared { error("Must not acquire") } }
        yield()
        waitingChat.cancel()
        waitingChat.join()
        release.complete(Unit)
        benchmark.join()
        kotlinx.coroutines.withTimeout(2000) { InferenceAdmission.benchmark { } }
    }
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ResourceAwareInferenceAdmissionTest {
    @Test
    fun localWorkObservationIncludesWaitersAndHeldLeasesButNotRemoteWork() = kotlinx.coroutines.test.runTest {
        assertFalse(InferenceAdmission.hasLocalRuntimeWork)
        InferenceAdmission.shared(ResourceRequest.remote("remote-observation", "endpoint")) {
            assertFalse(InferenceAdmission.hasLocalRuntimeWork)
            assertFalse(InferenceAdmission.isExclusiveBusy)
        }
        InferenceAdmission.shared(ResourceRequest.local("held-observation")) {
            assertTrue(InferenceAdmission.hasLocalRuntimeWork)
            assertFalse(InferenceAdmission.isExclusiveBusy)
        }
        assertFalse(InferenceAdmission.hasLocalRuntimeWork)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val benchmark = launch {
            InferenceAdmission.benchmark {
                entered.complete(Unit)
                release.await()
            }
        }
        entered.await()
        assertTrue(InferenceAdmission.isExclusiveBusy)
        assertFalse(InferenceAdmission.hasLocalRuntimeWork)
        val local = launch { InferenceAdmission.shared(ResourceRequest.local("queued-observation")) { error("The measurement owns admission") } }
        runCurrent()
        assertTrue(InferenceAdmission.hasLocalRuntimeWork)
        local.cancel()
        local.join()
        assertFalse(InferenceAdmission.hasLocalRuntimeWork)
        assertTrue(InferenceAdmission.isExclusiveBusy)
        release.complete(Unit)
        benchmark.join()
        assertFalse(InferenceAdmission.isExclusiveBusy)
    }

    @Test
    fun saturatedQueueRejectsBeforeDispatchAndCancellationFreesCapacity() = kotlinx.coroutines.test.runTest {
        val release = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val owner = launch {
            InferenceAdmission.shared(ResourceRequest.local("owner")) {
                entered.complete(Unit)
                release.await()
            }
        }
        entered.await()
        val waiting = (1..InferenceAdmission.MAX_WAITING).map { index -> launch { InferenceAdmission.shared(ResourceRequest.local("queued-$index")) { } } }
        runCurrent()
        var dispatched = false
        val failure = runCatching { InferenceAdmission.shared(ResourceRequest.local("overflow")) { dispatched = true } }.exceptionOrNull()
        assertTrue(failure is AdmissionCapacityException)
        assertFalse(dispatched)
        org.junit.Assert.assertEquals(InferenceAdmission.MAX_WAITING, InferenceAdmission.blockers.value.size)
        var independentRan = false
        InferenceAdmission.shared(ResourceRequest.remote("independent", "other-endpoint")) { independentRan = true }
        assertTrue(independentRan)
        waiting.first().cancel()
        waiting.first().join()
        val replacement = launch { InferenceAdmission.shared(ResourceRequest.local("replacement")) { dispatched = true } }
        runCurrent()
        assertTrue(replacement.isActive)
        assertFalse(dispatched)
        release.complete(Unit)
        owner.join()
        waiting.forEach { it.join() }
        replacement.join()
        assertTrue(dispatched)
        assertTrue(InferenceAdmission.blockers.value.isEmpty())
        InferenceAdmission.benchmark { }
    }

    @Test
    fun queuedResearchSurvivesOldSixtySecondDeadlineAndRunsAtTrialBoundary() = kotlinx.coroutines.test.runTest {
        val release = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        val trial = launch {
            InferenceAdmission.benchmark {
                entered.complete(Unit)
                release.await()
                order += "checkpoint"
            }
        }
        entered.await()
        val states = mutableListOf<AdmissionOutcome>()
        val research = launch {
            InferenceAdmission.shared(ResourceRequest.remote("research", "public-endpoint"), { states += it }) { order += "research" }
        }
        runCurrent()
        advanceTimeBy(90_000)
        assertTrue(research.isActive)
        assertTrue(states.single() is AdmissionOutcome.Waiting)
        val nextTrial = launch { InferenceAdmission.benchmark { order += "next_trial" } }
        runCurrent()
        release.complete(Unit)
        trial.join()
        research.join()
        nextTrial.join()
        org.junit.Assert.assertEquals(listOf("checkpoint", "research", "next_trial"), order)
    }

    @Test
    fun independentCloudWorkDoesNotNeedLocalResource() = kotlinx.coroutines.test.runTest {
        val release = CompletableDeferred<Unit>()
        val localEntered = CompletableDeferred<Unit>()
        val local = launch {
            InferenceAdmission.shared(ResourceRequest.local("local")) {
                localEntered.complete(Unit)
                release.await()
            }
        }
        localEntered.await()
        var remoteRan = false
        InferenceAdmission.shared(ResourceRequest.remote("remote", "endpoint")) { remoteRan = true }
        assertTrue(remoteRan)
        release.complete(Unit)
        local.join()
    }

    @Test
    fun localResourceRemainsExclusiveWithoutBenchmark() = kotlinx.coroutines.test.runTest {
        val release = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val first = launch {
            InferenceAdmission.shared(ResourceRequest.local("first")) {
                entered.complete(Unit)
                release.await()
            }
        }
        entered.await()
        var secondRan = false
        val second = launch { InferenceAdmission.shared(ResourceRequest.local("second")) { secondRan = true } }
        runCurrent()
        assertFalse(secondRan)
        second.cancel()
        second.join()
        release.complete(Unit)
        first.join()
        InferenceAdmission.shared(ResourceRequest.local("third", 2)) { assertFalse(secondRan) }
    }

    @Test
    fun explicitAdmissionDeadlineIsNotProviderFailureAndDoesNotLeakLease() = kotlinx.coroutines.test.runTest {
        val release = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val trial = launch {
            InferenceAdmission.benchmark {
                entered.complete(Unit)
                release.await()
            }
        }
        entered.await()
        var dispatched = false
        val outcome = async {
            runCatching { InferenceAdmission.shared(ResourceRequest(ownerId = "deadline", queueTimeoutMillis = 100)) { dispatched = true } }
        }
        advanceTimeBy(101)
        assertTrue(outcome.await().exceptionOrNull() is AdmissionExpiredException)
        assertFalse(dispatched)
        release.complete(Unit)
        trial.join()
        InferenceAdmission.benchmark { }
    }

    @Test
    fun speculativeRemoteQueueExpiresWithoutDispatchOrBlockingOrdinaryWork() = kotlinx.coroutines.test.runTest {
        val release = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val trial = launch {
            InferenceAdmission.benchmark {
                entered.complete(Unit)
                release.await()
            }
        }
        entered.await()
        var speculativeDispatched = false
        var ordinaryDispatched = false
        val speculative = async {
            runCatching {
                InferenceAdmission.remoteFlow(flow<Unit> { speculativeDispatched = true }, "instant-endpoint", queueTimeoutMillis = 100L).collect {}
            }
        }
        val ordinary = launch {
            InferenceAdmission.remoteFlow(flow<Unit> { ordinaryDispatched = true }, "instant-endpoint").collect {}
        }
        advanceTimeBy(101)
        assertTrue(speculative.await().exceptionOrNull() is AdmissionExpiredException)
        assertFalse(speculativeDispatched)
        assertFalse(ordinaryDispatched)
        release.complete(Unit)
        trial.join()
        ordinary.join()
        assertTrue(ordinaryDispatched)
        assertTrue(InferenceAdmission.blockers.value.isEmpty())
    }

    @Test
    fun opportunisticReaderUsesOnlySpareCapacityAndNeverQueues() = kotlinx.coroutines.test.runTest {
        val release = CompletableDeferred<Unit>()
        val holders = (1..3).map { index ->
            launch {
                InferenceAdmission.shared(ResourceRequest.remote("foreground-$index", "instant-spare")) {
                    release.await()
                }
            }
        }
        runCurrent()
        var readerDispatched = false
        val failure = runCatching {
            InferenceAdmission.remoteFlow(
                flow<Unit> { readerDispatched = true },
                "instant-spare",
                opportunistic = true
            ).collect {}
        }.exceptionOrNull()
        assertTrue(failure is SpeculativeAdmissionUnavailable)
        assertFalse(readerDispatched)
        assertTrue(InferenceAdmission.blockers.value.isEmpty())
        holders.first().cancelAndJoin()
        InferenceAdmission.remoteFlow(
            flow<Unit> { readerDispatched = true },
            "instant-spare",
            opportunistic = true
        ).collect {}
        assertTrue(readerDispatched)
        release.complete(Unit)
        holders.forEach { it.join() }
        assertTrue(InferenceAdmission.blockers.value.isEmpty())
    }

    @Test
    fun opportunisticReaderCannotInheritAnIsolatedBenchmarkLease() = kotlinx.coroutines.test.runTest {
        InferenceAdmission.benchmark {
            var dispatched = false
            val failure = runCatching {
                InferenceAdmission.remoteFlow(
                    flow<Unit> { dispatched = true },
                    "benchmark-isolation",
                    opportunistic = true
                ).collect {}
            }.exceptionOrNull()
            assertTrue(failure is SpeculativeAdmissionUnavailable)
            assertFalse(dispatched)
            assertTrue(InferenceAdmission.blockers.value.isEmpty())
        }
    }

    @Test
    fun explicitDualReplayAllowsTwoChildLeasesButExcludesOutsideWork() = kotlinx.coroutines.test.runTest {
        val primaryStarted = CompletableDeferred<ResourceLease>()
        val releasePrimary = CompletableDeferred<Unit>()
        val readerStarted = CompletableDeferred<ResourceLease>()
        val releaseReader = CompletableDeferred<Unit>()
        val releaseBenchmark = CompletableDeferred<Unit>()
        val fixture = dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkInstantRaceControl(
            dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkInstantVariant.DUAL,
            "Latest news in Toronto",
            mapOf("https://example.org/news" to "Fixture: https://example.org/news")
        )
        val owner = launch {
            InferenceAdmission.benchmark {
                withContext(
                    dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkRequestContext(
                        executionPolicy = dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkExecutionPolicy.INTELLIGENT_EXECUTION_V1,
                        intelligenceEffort = dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.INSTANT,
                        instantRaceControl = fixture
                    )
                ) {
                    coroutineScope {
                        val primary = launch {
                            InferenceAdmission.remoteFlow(
                                flow<Unit> {
                                    primaryStarted.complete(requireNotNull(InferenceAdmission.currentLease()))
                                    releasePrimary.await()
                                },
                                "instant-replay"
                            ).collect {}
                        }
                        val primaryLease = primaryStarted.await()
                        val reader = launch {
                            InferenceAdmission.remoteFlow(
                                flow<Unit> {
                                    readerStarted.complete(requireNotNull(InferenceAdmission.currentLease()))
                                    releaseReader.await()
                                },
                                "instant-replay",
                                opportunistic = true
                            ).collect {}
                        }
                        val secondaryLease = readerStarted.await()
                        assertTrue(primaryLease.leaseId != secondaryLease.leaseId)
                        assertTrue(primaryLease.isolatedMeasurement && secondaryLease.isolatedMeasurement)
                        assertFalse(secondaryLease.measuredUnderSharedLoad)
                        val extra = runCatching {
                            InferenceAdmission.remoteFlow(flow<Unit> { error("Unexpected third request") }, "instant-replay", opportunistic = true).collect {}
                        }.exceptionOrNull()
                        assertTrue(extra is SpeculativeAdmissionUnavailable)
                        releaseReader.complete(Unit)
                        releasePrimary.complete(Unit)
                        reader.join()
                        primary.join()
                        releaseBenchmark.await()
                    }
                }
            }
        }
        readerStarted.await()
        var outsideStarted = false
        val outside = launch {
            InferenceAdmission.shared(ResourceRequest.remote("outside", "instant-replay")) { outsideStarted = true }
        }
        runCurrent()
        assertFalse(outsideStarted)
        releaseBenchmark.complete(Unit)
        owner.join()
        outside.join()
        assertTrue(outsideStarted)
        assertFalse(InferenceAdmission.isExclusiveBusy)
    }

    @Test
    fun measuredOwnerCanAcquireRealNestedLocalLease() = kotlinx.coroutines.test.runTest {
        InferenceAdmission.benchmark {
            InferenceAdmission.admit(ResourceRequest.local("measured-local")) { lease ->
                assertTrue(ResourceRequest.LOCAL_RUNTIME in lease.resourceKeys)
                InferenceAdmission.shared(ResourceRequest.local("nested")) { }
            }
        }
        assertFalse(InferenceAdmission.isExclusiveBusy)
    }

    @Test
    fun benchmarkQueueBudgetExpiresBeforeAdmissionAndDoesNotReleaseItsBlocker() = kotlinx.coroutines.test.runTest {
        val release = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val holder = launch {
            InferenceAdmission.shared(ResourceRequest.local("held-local-owner")) {
                entered.complete(Unit)
                release.await()
            }
        }
        entered.await()
        val observations = mutableListOf<AdmissionOutcome>()
        var enteredBenchmark = false
        val waiting = async {
            runCatching {
                InferenceAdmission.benchmark("bounded-benchmark", 100, { observations += it }) { enteredBenchmark = true }
            }
        }
        advanceTimeBy(101)
        assertTrue(waiting.await().exceptionOrNull() is AdmissionExpiredException)
        assertFalse(enteredBenchmark)
        assertTrue(observations.filterIsInstance<AdmissionOutcome.Waiting>().single().blockingOwners == listOf("held-local-owner"))
        assertTrue(observations.none { it is AdmissionOutcome.Acquired })
        assertFalse(InferenceAdmission.blockers.value.any { it.ownerId == "bounded-benchmark" })
        var localEntered = false
        val stillBlocked = launch { InferenceAdmission.shared(ResourceRequest.local("next-local-owner")) { localEntered = true } }
        runCurrent()
        assertFalse(localEntered)
        release.complete(Unit)
        holder.join()
        stillBlocked.join()
        InferenceAdmission.benchmark("next-benchmark", 100) { assertTrue(localEntered) }
    }

    @Test
    fun boundedBenchmarkPublishesWaitingProgressWithoutChangingItsBlocker() = kotlinx.coroutines.test.runTest {
        val release = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val holder = launch {
            InferenceAdmission.shared(ResourceRequest.remote("ongoing-remote", "endpoint")) {
                entered.complete(Unit)
                release.await()
            }
        }
        entered.await()
        val waits = mutableListOf<AdmissionOutcome.Waiting>()
        val waiting = launch {
            InferenceAdmission.benchmark("observable-benchmark", 20_000, { if (it is AdmissionOutcome.Waiting) waits += it }) { error("Must remain queued") }
        }
        runCurrent()
        advanceTimeBy(5_001)
        runCurrent()
        assertTrue(waits.size >= 2)
        assertTrue(waits.all { it.blockingOwners == listOf("ongoing-remote") })
        waiting.cancel()
        waiting.join()
        assertFalse(InferenceAdmission.blockers.value.any { it.ownerId == "observable-benchmark" })
        release.complete(Unit)
        holder.join()
        assertFalse(InferenceAdmission.isExclusiveBusy)
    }

    @Test
    fun remoteTaskReleasesItsSlotBetweenProviderRoundsWhileTaskRemainsActive() = kotlinx.coroutines.test.runTest {
        val firstStarted = CompletableDeferred<Unit>()
        val finishFirst = CompletableDeferred<Unit>()
        val waitingForTool = CompletableDeferred<Unit>()
        val finishTool = CompletableDeferred<Unit>()
        val observations = mutableListOf<AdmissionOutcome>()
        var secondStarted = false
        val task = launch {
            InferenceAdmission.remoteTask("tool-task", 7, { observations += it }) {
                InferenceAdmission.remoteFlow(
                    kotlinx.coroutines.flow.flow<Unit> {
                        firstStarted.complete(Unit)
                        finishFirst.await()
                    },
                    "endpoint"
                ).collect { }
                waitingForTool.complete(Unit)
                finishTool.await()
                InferenceAdmission.remoteFlow(kotlinx.coroutines.flow.flow<Unit> { secondStarted = true }, "endpoint").collect { }
            }
        }
        firstStarted.await()
        val measured = CompletableDeferred<Unit>()
        val finishMeasurement = CompletableDeferred<Unit>()
        val benchmark = launch {
            InferenceAdmission.benchmark("measurement", 10_000) {
                measured.complete(Unit)
                finishMeasurement.await()
            }
        }
        runCurrent()
        assertFalse(measured.isCompleted)
        finishFirst.complete(Unit)
        waitingForTool.await()
        measured.await()
        assertTrue(task.isActive)
        finishTool.complete(Unit)
        runCurrent()
        assertFalse(secondStarted)
        finishMeasurement.complete(Unit)
        benchmark.join()
        task.join()
        assertTrue(secondStarted)
        val leases = observations.filterIsInstance<AdmissionOutcome.Acquired>().map { it.lease }
        org.junit.Assert.assertEquals(2, leases.size)
        assertTrue(leases.all { it.ownerId == "tool-task" && it.generation == 7L })
        assertTrue(leases.map { it.leaseId }.distinct().size == 2)
        org.junit.Assert.assertEquals(2, observations.filterIsInstance<AdmissionOutcome.Released>().size)
    }

    @Test
    fun queuedBenchmarkCannotBeOvertakenByLaterInteractiveRounds() = kotlinx.coroutines.test.runTest {
        val active = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        val first = launch {
            InferenceAdmission.shared(ResourceRequest.remote("active", "endpoint")) {
                active.complete(Unit)
                release.await()
            }
        }
        active.await()
        val benchmark = launch { InferenceAdmission.benchmark("waiting-measurement", 10_000) { order += "benchmark" } }
        runCurrent()
        val later = launch { InferenceAdmission.shared(ResourceRequest.remote("later-round", "endpoint")) { order += "interactive" } }
        runCurrent()
        assertTrue(order.isEmpty())
        release.complete(Unit)
        first.join()
        benchmark.join()
        later.join()
        org.junit.Assert.assertEquals(listOf("benchmark", "interactive"), order)
    }

    @Test
    fun cancelingRemoteRoundReleasesOnlyItsOwnedLease() = kotlinx.coroutines.test.runTest {
        val started = CompletableDeferred<Unit>()
        val task = launch {
            InferenceAdmission.remoteTask("cancelled-task") {
                InferenceAdmission.remoteFlow(
                    kotlinx.coroutines.flow.flow<Unit> {
                        started.complete(Unit)
                        kotlinx.coroutines.awaitCancellation()
                    },
                    "endpoint"
                ).collect { }
            }
        }
        started.await()
        var benchmarkRan = false
        val benchmark = launch { InferenceAdmission.benchmark("after-cancellation", 10_000) { benchmarkRan = true } }
        runCurrent()
        assertFalse(benchmarkRan)
        task.cancel()
        task.join()
        benchmark.join()
        assertTrue(benchmarkRan)
        assertTrue(InferenceAdmission.blockers.value.isEmpty())
    }

    @Test
    fun canceledRemoteRoundKeepsIsolationUntilTransportCleanupActuallyFinishes() = kotlinx.coroutines.test.runTest {
        val started = CompletableDeferred<Unit>()
        var closed = false
        val task = launch {
            InferenceAdmission.remoteTask("closing-task") {
                InferenceAdmission.remoteFlow(
                    kotlinx.coroutines.flow.flow<Unit> {
                        try {
                            started.complete(Unit)
                            kotlinx.coroutines.awaitCancellation()
                        } finally {
                            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { kotlinx.coroutines.delay(2000) }
                            closed = true
                        }
                    },
                    "endpoint"
                ).collect { }
            }
        }
        started.await()
        var measured = false
        val benchmark = launch {
            InferenceAdmission.benchmark("after-retirement", 10_000) {
                assertTrue(closed)
                measured = true
            }
        }
        runCurrent()
        task.cancel()
        advanceTimeBy(1000)
        runCurrent()
        assertFalse(closed)
        assertFalse(measured)
        task.join()
        benchmark.join()
        assertTrue(measured)
    }

    @Test
    fun remoteRoundNestedInMeasurementIgnoresExternalWaitersWithoutReleasingIsolation() = kotlinx.coroutines.test.runTest {
        val measuring = CompletableDeferred<Unit>()
        val continueRound = CompletableDeferred<Unit>()
        var externalRan = false
        val measurement = launch {
            InferenceAdmission.benchmark("measured-round", 10_000) {
                measuring.complete(Unit)
                continueRound.await()
                InferenceAdmission.remoteTask("benchmark-task") {
                    InferenceAdmission.remoteFlow(
                        kotlinx.coroutines.flow.flow<Unit> {
                            assertFalse(externalRan)
                        },
                        "endpoint"
                    ).collect { }
                }
                assertFalse(externalRan)
            }
        }
        measuring.await()
        val external = launch { InferenceAdmission.shared(ResourceRequest.remote("external", "endpoint")) { externalRan = true } }
        runCurrent()
        continueRound.complete(Unit)
        measurement.join()
        external.join()
        assertTrue(externalRan)
    }

    @Test
    fun admissionClockCountsOnlyActualQueueWaitAndClearsOnCancellation() = kotlinx.coroutines.test.runTest {
        val active = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val holder = launch {
            InferenceAdmission.benchmark {
                active.complete(Unit)
                release.await()
            }
        }
        active.await()
        val clock = InferenceAdmissionWaitClock { testScheduler.currentTime }
        val pending = launch(clock) { InferenceAdmission.shared(ResourceRequest.remote("clocked", "endpoint")) { error("must stay queued") } }
        runCurrent()
        advanceTimeBy(2_000)
        org.junit.Assert.assertEquals(2_000L, clock.elapsedMillis())
        assertTrue(clock.isWaiting())
        pending.cancel()
        pending.join()
        assertFalse(clock.isWaiting())
        advanceTimeBy(2_000)
        org.junit.Assert.assertEquals(2_000L, clock.elapsedMillis())
        release.complete(Unit)
        holder.join()
    }

    @Test
    fun cancellingOneParallelRoundKeepsTheOtherWaiterVisible() = kotlinx.coroutines.test.runTest {
        val holding = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val benchmark = launch {
            InferenceAdmission.benchmark {
                holding.complete(Unit)
                release.await()
            }
        }
        holding.await()
        var otherWaiterVisible = false
        InferenceAdmission.remoteTask("shared-task") {
            coroutineScope {
                val first = launch { InferenceAdmission.remoteFlow(flow<Unit> {}, "endpoint-A").collect {} }
                val second = launch { InferenceAdmission.remoteFlow(flow<Unit> {}, "endpoint-B").collect {} }
                runCurrent()
                first.cancelAndJoin()
                runCurrent()
                otherWaiterVisible = InferenceAdmission.blockers.value.any { "remote:endpoint-B" in it.resourceKeys }
                second.cancelAndJoin()
            }
        }
        release.complete(Unit)
        benchmark.join()
        assertTrue("The surviving queued round must retain its own blocker observation", otherWaiterVisible)
        assertTrue(InferenceAdmission.blockers.value.isEmpty())
    }

    @Test
    fun detachedSameResourceRoundRetainsAdmissionAfterParentReturns() = kotlinx.coroutines.test.runTest {
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        lateinit var producerScope: CoroutineScope
        lateinit var producer: Job
        InferenceAdmission.shared(ResourceRequest.remote("parent", "endpoint")) {
            producerScope = CoroutineScope(currentCoroutineContext().minusKey(Job) + SupervisorJob())
            producer = producerScope.launch {
                InferenceAdmission.remoteFlow(
                    flow<Unit> {
                        started.complete(Unit)
                        finish.await()
                    },
                    "endpoint"
                ).collect {}
            }
            started.await()
        }
        var measured = false
        val benchmark = launch { InferenceAdmission.benchmark("successor", 10_000) { measured = true } }
        runCurrent()
        val measuredBeforeRetirement = measured
        finish.complete(Unit)
        producer.join()
        producerScope.cancel()
        benchmark.join()
        assertFalse("A detached producer must retain admission until it actually retires", measuredBeforeRetirement)
        assertTrue(measured)
    }

    @Test
    fun expiredInheritedLeaseCannotDispatchInsideAnotherMeasurement() = kotlinx.coroutines.test.runTest {
        lateinit var inheritedContext: CoroutineContext
        InferenceAdmission.shared(ResourceRequest.remote("old-parent", "endpoint")) {
            inheritedContext = currentCoroutineContext().minusKey(Job)
        }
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
        val producerScope = CoroutineScope(inheritedContext + SupervisorJob())
        val producer = producerScope.launch {
            InferenceAdmission.remoteFlow(flow<Unit> { dispatched = true }, "endpoint").collect {}
        }
        runCurrent()
        val dispatchedInsideMeasurement = dispatched
        release.complete(Unit)
        benchmark.join()
        producer.join()
        producerScope.cancel()
        assertFalse("A stale context cannot bypass a different measurement's live lease", dispatchedInsideMeasurement)
        assertTrue(dispatched)
    }

    @Test
    fun expiredOwnerCannotTrySharedOrReportLiveProvenance() = kotlinx.coroutines.test.runTest {
        lateinit var inheritedContext: CoroutineContext
        InferenceAdmission.shared(ResourceRequest.local("expired-local")) {
            inheritedContext = currentCoroutineContext().minusKey(Job)
        }
        val holding = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val benchmark = launch {
            InferenceAdmission.benchmark {
                holding.complete(Unit)
                release.await()
            }
        }
        holding.await()
        val result = withContext(inheritedContext) {
            InferenceAdmission.currentLease() to InferenceAdmission.tryShared { "dispatched" }
        }
        release.complete(Unit)
        benchmark.join()
        assertNull(result.first)
        assertNull(result.second)
    }

    @Test
    fun detachedEmptyKeyWrappersKeepTheInheritedLocalReservation() = kotlinx.coroutines.test.runTest {
        for (opportunistic in listOf(false, true)) {
            val started = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            lateinit var producerScope: CoroutineScope
            lateinit var producer: Job
            InferenceAdmission.shared(ResourceRequest.local("native-parent")) {
                producerScope = CoroutineScope(currentCoroutineContext().minusKey(Job) + SupervisorJob())
                producer = producerScope.launch {
                    val work: suspend () -> Unit = {
                        started.complete(Unit)
                        finish.await()
                    }
                    if (opportunistic) InferenceAdmission.tryShared(work) else InferenceAdmission.sharedFlow(flow<Unit> { work() }).collect {}
                }
                started.await()
            }
            val retainedLocalWork = InferenceAdmission.hasLocalRuntimeWork
            var successorStarted = false
            val successor = launch { InferenceAdmission.shared(ResourceRequest.local("native-successor")) { successorStarted = true } }
            runCurrent()
            val overlapped = successorStarted
            finish.complete(Unit)
            producer.join()
            producerScope.cancel()
            successor.join()
            assertTrue("An empty-key wrapper must retain inherited native ownership", retainedLocalWork)
            assertFalse("Parent completion must not release a live native child", overlapped)
            assertFalse(InferenceAdmission.hasLocalRuntimeWork)
        }
    }

    @Test
    fun detachedEmptyKeyWrapperKeepsMeasurementIsolationUntilCleanup() = kotlinx.coroutines.test.runTest {
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        lateinit var producerScope: CoroutineScope
        lateinit var producer: Job
        InferenceAdmission.benchmark("parent-measurement", 10_000) {
            producerScope = CoroutineScope(currentCoroutineContext().minusKey(Job) + SupervisorJob())
            producer = producerScope.launch {
                InferenceAdmission.sharedFlow(
                    flow<Unit> {
                        started.complete(Unit)
                        finish.await()
                    }
                ).collect {}
            }
            started.await()
        }
        val retainedIsolation = InferenceAdmission.isExclusiveBusy
        var externalStarted = false
        val states = mutableListOf<AdmissionOutcome>()
        val external = launch {
            InferenceAdmission.shared(ResourceRequest.remote("external", "endpoint"), { states += it }) { externalStarted = true }
        }
        runCurrent()
        val overlapped = externalStarted
        finish.complete(Unit)
        producer.join()
        producerScope.cancel()
        external.join()
        assertTrue("Detached cleanup must retain its measurement exclusion", retainedIsolation)
        assertFalse("Independent inference cannot overlap the measurement's live cleanup", overlapped)
        assertTrue(states.filterIsInstance<AdmissionOutcome.Waiting>().single().benchmarkBlocker)
        assertFalse(InferenceAdmission.isExclusiveBusy)
    }

    @Test
    fun queuedNestedWorkLosesBypassWhenItsParentRetires() = kotlinx.coroutines.test.runTest {
        val holdingEndpoint = CompletableDeferred<Unit>()
        val releaseEndpoint = CompletableDeferred<Unit>()
        val holder = launch {
            InferenceAdmission.shared(ResourceRequest.remote("endpoint-owner", "endpoint-B", concurrency = 1)) {
                holdingEndpoint.complete(Unit)
                releaseEndpoint.await()
            }
        }
        holdingEndpoint.await()
        val parentEntered = CompletableDeferred<Unit>()
        val startChild = CompletableDeferred<Unit>()
        val childQueued = CompletableDeferred<Unit>()
        val resumeBenchmark = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        val childWaits = mutableListOf<AdmissionOutcome.Waiting>()
        var childResources: Set<String>? = null
        lateinit var producerScope: CoroutineScope
        lateinit var producer: Job
        val parent = launch {
            InferenceAdmission.shared(ResourceRequest.remote("parent-owner", "endpoint-A", concurrency = 1)) {
                parentEntered.complete(Unit)
                startChild.await()
                producerScope = CoroutineScope(currentCoroutineContext().minusKey(Job) + SupervisorJob())
                producer = producerScope.launch {
                    InferenceAdmission.admit(ResourceRequest.remote("nested-child", "endpoint-B", concurrency = 1), {
                        if (it is AdmissionOutcome.Waiting) {
                            childWaits += it
                            childQueued.complete(Unit)
                        }
                    }) { lease ->
                        childResources = lease.resourceKeys
                        order += "child"
                    }
                }
                childQueued.await()
            }
        }
        parentEntered.await()
        val benchmark = launch {
            InferenceAdmission.benchmark("earlier-measurement", 10_000, { if (it is AdmissionOutcome.Waiting) resumeBenchmark.await() }) { order += "benchmark" }
        }
        runCurrent()
        startChild.complete(Unit)
        parent.join()
        runCurrent()
        val observationAfterParent = InferenceAdmission.blockers.value.single { it.ownerId == "nested-child" }.resourceKeys
        releaseEndpoint.complete(Unit)
        holder.join()
        runCurrent()
        val bypassedEarlierWaiter = order.isNotEmpty()
        resumeBenchmark.complete(Unit)
        benchmark.join()
        producer.join()
        producerScope.cancel()
        assertFalse("A retired parent's queued child must stop bypassing earlier independent work", bypassedEarlierWaiter)
        assertEquals(listOf("benchmark", "child"), order)
        assertEquals(setOf("remote:endpoint-A", "remote:endpoint-B"), childWaits.first().resourceKeys)
        assertEquals(setOf("remote:endpoint-B"), observationAfterParent)
        assertTrue(childWaits.any { it.resourceKeys == setOf("remote:endpoint-B") })
        assertEquals(setOf("remote:endpoint-B"), childResources)
    }

    @Test
    fun recursiveWrappersShareOneEndpointSlotWhileIndependentRootsRemainLimited() = kotlinx.coroutines.test.runTest {
        val nested = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val parent = launch {
            InferenceAdmission.shared(ResourceRequest.remote("parent", "endpoint", concurrency = 2)) {
                InferenceAdmission.shared(ResourceRequest.remote("nested", "endpoint", concurrency = 2)) {
                    nested.complete(Unit)
                    release.await()
                }
            }
        }
        nested.await()
        var independentStarted = false
        val independent = launch {
            InferenceAdmission.shared(ResourceRequest.remote("second-root", "endpoint", concurrency = 2)) {
                independentStarted = true
                release.await()
            }
        }
        runCurrent()
        var overflowStarted = false
        val overflow = launch { InferenceAdmission.shared(ResourceRequest.remote("third-root", "endpoint", concurrency = 2)) { overflowStarted = true } }
        runCurrent()
        val admittedSecondRoot = independentStarted
        val admittedOverflow = overflowStarted
        release.complete(Unit)
        parent.join()
        independent.join()
        overflow.join()
        assertTrue(admittedSecondRoot)
        assertFalse(admittedOverflow)
        assertTrue(overflowStarted)
    }

    @Test
    fun inheritedLimitsStayBoundToTheirOwnEndpoint() = kotlinx.coroutines.test.runTest {
        val nested = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val parent = launch {
            InferenceAdmission.shared(ResourceRequest.remote("parent", "endpoint-A", concurrency = 1)) {
                InferenceAdmission.shared(ResourceRequest.remote("nested", "endpoint-B", concurrency = 4)) {
                    nested.complete(Unit)
                    release.await()
                }
            }
        }
        nested.await()
        var admitted = 0
        val others = (1..4).map { index ->
            launch {
                InferenceAdmission.shared(ResourceRequest.remote("independent-$index", "endpoint-B", concurrency = 4)) {
                    admitted++
                    release.await()
                }
            }
        }
        runCurrent()
        val admittedBeforeRelease = admitted
        release.complete(Unit)
        parent.join()
        others.forEach { it.join() }
        assertEquals(3, admittedBeforeRelease)
        assertEquals(4, admitted)
    }
}
