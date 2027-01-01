package dev.chungjungsoo.gptmobile.data.diagnostics

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JavaHeapWorkGateTest {
    @Test fun pressureDeferralKeepsItsResourceRequirementWithoutLeakingAReservation() = runBlocking {
        val before = JavaHeapWorkGate.reservedBytes
        JavaHeapWorkGate.observeSystemHeadroom(0)
        try {
            val failure = runCatching {
                JavaHeapWorkGate.run("tool_replay", minimumHeadroomBytes = MIB, estimatedAllocationBytes = 2 * MIB) { error("must not allocate") }
            }.exceptionOrNull() as JavaHeapWorkDeferred
            assertEquals("tool_replay", failure.operation)
            assertEquals(MIB, failure.requiredHeadroomBytes)
            assertEquals(2 * MIB, failure.estimatedAllocationBytes)
            assertEquals(0L, failure.observedHeadroomBytes)
            assertEquals(kotlinx.serialization.json.JsonPrimitive("LOCAL_RESOURCE"), failure.details()["failure_origin"])
            assertEquals(kotlinx.serialization.json.JsonPrimitive(false), failure.details()["request_replay_allowed"])
            assertFalse(JavaHeapWorkGate.canResume(MIB, 2 * MIB))
            assertEquals(before, JavaHeapWorkGate.reservedBytes)
        } finally {
            JavaHeapWorkGate.observeSystemHeadroom(Long.MAX_VALUE)
        }
        assertTrue(JavaHeapWorkGate.canResume(MIB, 2 * MIB))
    }

    @Test fun evictionWeightIsDistinctFromObservedHeapChangeAndAbsentWhenUnmeasured() {
        val observation = HeapEvictionObservation(2, 64 * MIB, 32 * MIB, 24 * MIB)
        val failure = JavaHeapWorkDeferred(operation = "tool_replay", cacheEviction = observation)
        val record = failure.details()["optional_cache_eviction"] as JsonObject
        assertEquals(JsonPrimitive(2), record["owners_visited"])
        assertEquals(JsonPrimitive(64 * MIB), record["estimated_released_bytes"])
        assertEquals(JsonPrimitive(-8 * MIB), record["observed_java_headroom_delta_bytes"])
        assertEquals(JsonPrimitive("PROCESS_WIDE_CORRELATED_NOT_EXCLUSIVE"), record["attribution"])
        assertNull(JavaHeapWorkDeferred().details()["optional_cache_eviction"])
    }

    @Test fun preparationReservesItsWorkingSetAndReleasesExactlyOnce() {
        val before = JavaHeapWorkGate.reservedBytes
        val lease = requireNotNull(JavaHeapWorkGate.tryPreparation { true })
        try {
            assertTrue(JavaHeapWorkGate.reservedBytes > before)
            assertTrue(JavaHeapWorkGate.activeOperations.contains("repository_preparation"))
        } finally {
            lease.close()
            lease.close()
        }
        assertEquals(before, JavaHeapWorkGate.reservedBytes)
        assertFalse(JavaHeapWorkGate.activeOperations.contains("repository_preparation"))
    }

    @Test fun conditionalPreparationRejectionReturnsItsBytesAndPermit() {
        val before = JavaHeapWorkGate.reservedBytes
        var checks = 0
        assertNull(JavaHeapWorkGate.tryPreparation { ++checks < 3 })
        assertEquals(3, checks)
        assertEquals(before, JavaHeapWorkGate.reservedBytes)
        requireNotNull(JavaHeapWorkGate.tryPreparation { true }).close()
    }

    @Test fun throwingPreparationRechecksReturnAllAcquiredResources() {
        val before = JavaHeapWorkGate.reservedBytes
        for (throwAt in listOf(2, 3)) {
            var checks = 0
            val failure = IllegalStateException("readiness changed")
            val caught = runCatching {
                JavaHeapWorkGate.tryPreparation {
                    if (++checks == throwAt) throw failure
                    true
                }?.close()
            }.exceptionOrNull()
            assertEquals(failure, caught)
            assertEquals(throwAt, checks)
            assertEquals(before, JavaHeapWorkGate.reservedBytes)
            assertFalse(JavaHeapWorkGate.activeOperations.contains("repository_preparation"))
            requireNotNull(JavaHeapWorkGate.tryExclusive("after_throwing_preparation")).close()
        }
        requireNotNull(JavaHeapWorkGate.tryPreparation { true }).close()
    }

    @Test fun nestedParsingKeepsThePreparationReservationAndReleasesItsAdditionalWeight() = runBlocking {
        val before = JavaHeapWorkGate.reservedBytes
        withTimeout(2000) {
            requireNotNull(JavaHeapWorkGate.tryPreparation { true }).use { preparation ->
                val parent = JavaHeapWorkGate.reservedBytes
                preparation.run {
                    val completed = JavaHeapWorkGate.prepare({ true }) {
                        JavaHeapWorkGate.run("nested_parser", minimumHeadroomBytes = MIB, estimatedAllocationBytes = MIB) {
                            assertEquals(parent + MIB, JavaHeapWorkGate.reservedBytes)
                        }
                        assertEquals(parent, JavaHeapWorkGate.reservedBytes)
                        true
                    }
                    assertEquals(true, completed)
                }
            }
        }
        assertEquals(before, JavaHeapWorkGate.reservedBytes)
    }

    @Test fun nativeHeadroomLimitsPreparationAndParsingBeforeEitherStarts() = runBlocking {
        val before = JavaHeapWorkGate.reservedBytes
        JavaHeapWorkGate.observeSystemHeadroom(0)
        try {
            assertNull(JavaHeapWorkGate.tryPreparation { true })
            val rejected = runCatching {
                JavaHeapWorkGate.run("blocked_parser", minimumHeadroomBytes = MIB, estimatedAllocationBytes = MIB) {
                    error("Parser must not start while native admission reports no headroom")
                }
            }.exceptionOrNull()
            assertTrue(rejected is JavaHeapWorkDeferred)
            assertEquals(before, JavaHeapWorkGate.reservedBytes)
        } finally {
            JavaHeapWorkGate.observeSystemHeadroom(Long.MAX_VALUE)
        }
        requireNotNull(JavaHeapWorkGate.tryPreparation { true }).close()
    }

    @Test fun smallEstimatedWorkRunsWhileWorkOfUnknownSizeStillWaits() = runBlocking {
        val before = JavaHeapWorkGate.reservedBytes
        // The run of 2026-12-29 parked six times on this read, with exactly this much heap free.
        val allocation = 1_943_496L
        val free = minOf(31_806_720L, Runtime.getRuntime().maxMemory() / 8 - 1)
        JavaHeapWorkGate.headroomObservation = { free }
        try {
            assertEquals("read", JavaHeapWorkGate.run("profile_inventory_decode", estimatedAllocationBytes = allocation) { "read" })
            val unknown = runCatching { JavaHeapWorkGate.run("academic_parse") { error("must not allocate") } }.exceptionOrNull() as JavaHeapWorkDeferred
            assertTrue(unknown.requiredHeadroomBytes > free)
            val large = runCatching { JavaHeapWorkGate.run("tool_replay", estimatedAllocationBytes = free) { error("must not allocate") } }.exceptionOrNull() as JavaHeapWorkDeferred
            assertEquals(free, large.estimatedAllocationBytes)

            // The safety reserve stays untouched.
            JavaHeapWorkGate.headroomObservation = { 17 * MIB }
            val tight = runCatching { JavaHeapWorkGate.run("profile_inventory_decode", estimatedAllocationBytes = allocation) { error("must not allocate") } }.exceptionOrNull() as JavaHeapWorkDeferred
            assertEquals(16 * MIB + allocation, tight.requiredHeadroomBytes)
        } finally {
            JavaHeapWorkGate.headroomObservation = JavaHeapWorkGate::observedHeadroom
        }
        assertEquals(before, JavaHeapWorkGate.reservedBytes)
    }

    @Test fun weightedReservationsPreventTwoIndividuallyFittingParsersFromOvercommitting() {
        val reservations = HeapReservations()
        assertTrue(reservations.tryAcquire(60, 100, 10))
        assertFalse(reservations.tryAcquire(40, 100, 10))
        assertTrue(reservations.tryAcquire(20, 100, 10))
        assertEquals(80L, reservations.reservedBytes)
        reservations.release(60)
        assertTrue(reservations.tryAcquire(40, 100, 10))
        reservations.release(60)
        assertEquals(0L, reservations.reservedBytes)
    }

    @Test fun concurrentExclusiveCapturesCompleteWithoutSplittingThePermitPool() = runBlocking {
        val active = AtomicInteger()
        val completed = AtomicInteger()
        withTimeout(10_000) {
            List(32) {
                async(Dispatchers.Default) {
                    JavaHeapWorkGate.exclusive("concurrent_capture") {
                        val count = active.incrementAndGet()
                        try {
                            assertEquals(1, count)
                            yield()
                            completed.incrementAndGet()
                        } finally {
                            active.decrementAndGet()
                        }
                    }
                }
            }.awaitAll()
        }
        assertEquals(32, completed.get())
        assertEquals(0, active.get())
        requireNotNull(JavaHeapWorkGate.tryExclusive("after_concurrent_capture")).close()
    }

    @Test fun cancellingExclusiveAdmissionReturnsAnyPartiallyAcquiredPermits() = runBlocking {
        val before = JavaHeapWorkGate.reservedBytes
        val preparation = requireNotNull(JavaHeapWorkGate.tryPreparation { true })
        try {
            val pending = async(start = CoroutineStart.UNDISPATCHED) {
                JavaHeapWorkGate.exclusive("cancelled_capture") {
                    error("Capture must wait while a preparation lease is held")
                }
            }
            assertFalse(pending.isCompleted)
            pending.cancelAndJoin()
        } finally {
            preparation.close()
        }
        assertEquals(before, JavaHeapWorkGate.reservedBytes)
        withTimeout(2000) {
            JavaHeapWorkGate.exclusive("after_cancelled_capture") { Unit }
        }
        requireNotNull(JavaHeapWorkGate.tryExclusive("after_cancelled_capture")).close()
    }

    @Test fun waitsForAnInFlightCollectorBeforeDeferringBoundedWork() = runBlocking {
        var samples = 0
        val admitted = awaitJavaHeapHeadroom(
            requiredBytes = 32,
            waitMillis = 200,
            pollMillis = 25
        ) {
            samples++
            if (samples < 4) 8 else 64
        }

        assertTrue(admitted)
        assertEquals(4, samples)
    }

    @Test fun stillDefersWhenHeapCapacityDoesNotRecoverWithinTheBound() = runBlocking {
        var samples = 0
        val started = System.nanoTime()
        val admitted = awaitJavaHeapHeadroom(
            requiredBytes = 32,
            waitMillis = 50,
            pollMillis = 25
        ) {
            samples++
            8
        }
        val elapsedMillis = (System.nanoTime() - started) / 1_000_000

        assertFalse(admitted)
        assertEquals(3, samples)
        assertTrue(elapsedMillis < 500)
    }

    companion object {
        private const val MIB = 1024L * 1024
    }
}
