package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.localruntime.DeviceHardwareState
import dev.chungjungsoo.gptmobile.data.localruntime.DeviceThermalState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayObservationPagesTest {
    private val healthy = DeviceHardwareState(DeviceThermalState.NORMAL, 80, false, false)

    @Test fun healthyAndConservingConditionsBoundTheActualPageCallbacks() = runTest {
        for ((metered, expected) in listOf(false to 2, true to 1)) {
            var committedCursor = 17
            GatewayObservationPages.read(10, { GatewayObservationPolicy.evaluate(true, metered, healthy) }) {
                committedCursor++
                true
            }
            assertEquals(17 + expected, committedCursor)
        }
    }

    @Test fun aReceivedPageCommitsBeforeResourceChangesSuppressTheNextRead() = runTest {
        var decision = GatewayObservationPolicy.evaluate(true, false, healthy)
        var committedCursor = 17
        GatewayObservationPages.read(10, { decision }) {
            decision = GatewayObservationPolicy.evaluate(true, false, healthy.copy(thermalState = DeviceThermalState.SEVERE))
            committedCursor++
            true
        }
        assertEquals(18, committedCursor)
        decision = GatewayObservationPolicy.evaluate(true, true, healthy)
        GatewayObservationPages.read(10, { decision }) {
            committedCursor++
            false
        }
        assertEquals(19, committedCursor)
    }

    @Test fun meteringChangeShrinksTheRemainingContinuationAllowance() = runTest {
        var metered = false
        var requests = 0
        GatewayObservationPages.read(10, { GatewayObservationPolicy.evaluate(true, metered, healthy) }) {
            requests++
            metered = true
            true
        }
        assertEquals(1, requests)
    }

    @Test fun missingRouteDoesNotInvokeTheTransportButExplicitReadsKeepTheirBudget() = runTest {
        var reads = 0
        GatewayObservationPages.read(10, { GatewayObservationPolicy.evaluate(null, null, healthy) }) {
            reads++
            true
        }
        assertEquals(0, reads)
        GatewayObservationPages.read(4) {
            reads++
            true
        }
        assertEquals(4, reads)
    }

    @Test fun transportFailureAndLifecycleCancellationAreNotConvertedToACompletedPage() = runTest {
        for (failure in listOf(java.io.IOException("unavailable"), CancellationException("surface closed"))) {
            var reads = 0
            val caught = runCatching {
                GatewayObservationPages.read(10) {
                    reads++
                    throw failure
                }
            }.exceptionOrNull()
            assertSame(failure, caught)
            assertEquals(1, reads)
        }
    }

    @Test fun terminalPageEndsTheLoopWithoutAnExtraRequest() = runTest {
        var read = false
        GatewayObservationPages.read(10) {
            check(!read)
            read = true
            false
        }
        assertTrue(read)
    }
}
