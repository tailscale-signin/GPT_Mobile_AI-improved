package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.model.ResearchUserLimits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchRunLedgerTest {
    @Test fun acceptedStrategySurvivesRestartWithoutRefundingGapPasses() {
        val limits = ResearchUserLimits()
        val fast = ResearchRunLedger("fast", limits)
        fast.bindIntelligenceEffort(IntelligenceEffort.PRO, dev.chungjungsoo.gptmobile.data.model.RetrievalStrategy.FAST)
        assertFalse(fast.reserveOptionalPlanning("0".repeat(64)))
        val deep = ResearchRunLedger("deep", limits)
        deep.bindIntelligenceEffort(IntelligenceEffort.FAST, dev.chungjungsoo.gptmobile.data.model.RetrievalStrategy.DEEP)
        repeat(7) { assertTrue(deep.reserveOptionalPlanning(it.toString().repeat(64))) }
        val restored = ResearchRunLedger("deep", limits)
        restored.restore(deep.snapshot())
        assertTrue(restored.reserveOptionalPlanning("7".repeat(64)))
        assertFalse(restored.reserveOptionalPlanning("8".repeat(64)))
        assertTrue(runCatching { restored.bindIntelligenceEffort(IntelligenceEffort.FAST, dev.chungjungsoo.gptmobile.data.model.RetrievalStrategy.FAST) }.isFailure)
        assertTrue(restored.charge(physical = 1))
    }

    @Test fun failedEffortBindingLeavesTheAcceptedLedgerUnchangedAndCannotAdmitPlanning() {
        val ledger = ResearchRunLedger("accepted", ResearchUserLimits()) { error("disk full") }
        val original = ledger.snapshot()
        assertTrue(runCatching { ledger.bindIntelligenceEffort(IntelligenceEffort.PRO) }.isFailure)
        assertEquals(original, ledger.snapshot())
        assertTrue(runCatching { ledger.reserveOptionalPlanning("a".repeat(64)) }.isFailure)
        assertEquals(original, ledger.snapshot())
    }

    @Test fun optionalPlanningAdmissionSurvivesRestartWithoutChangingRequiredAllowances() {
        val writes = mutableListOf<ResearchRunLedger.State>()
        val limits = ResearchUserLimits(maxRequests = 100)
        val ledger = ResearchRunLedger("accepted-policy", limits, writes::add)
        ledger.configureAcquisition(20)
        ledger.bindIntelligenceEffort(IntelligenceEffort.FAST)
        assertTrue(ledger.charge(physical = 5, logical = 3))
        val before = ledger.snapshot()
        val readAllowance = ledger.acquisitionAvailable(ResearchRunLedger.AcquisitionLane.READ)
        assertTrue(ledger.reserveOptionalPlanning("a".repeat(64)))
        assertFalse(ledger.reserveOptionalPlanning("a".repeat(64)))
        assertFalse(ledger.reserveOptionalPlanning("b".repeat(64)))
        assertEquals(readAllowance, ledger.acquisitionAvailable(ResearchRunLedger.AcquisitionLane.READ))
        assertEquals(before.physical, ledger.snapshot().physical)
        assertEquals(before.logical, ledger.snapshot().logical)
        assertEquals(before.readingReservation, ledger.snapshot().readingReservation)
        assertEquals(before.metadataReservation, ledger.snapshot().metadataReservation)
        val restarted = ResearchRunLedger("accepted-policy", limits)
        restarted.restore(writes.last())
        restarted.bindIntelligenceEffort(IntelligenceEffort.FAST)
        assertFalse(restarted.reserveOptionalPlanning("c".repeat(64)))
        assertTrue(restarted.chargeAcquisition(ResearchRunLedger.AcquisitionLane.READ, 1))
        assertTrue(restarted.charge(logical = 1))
        assertTrue(runCatching { restarted.bindIntelligenceEffort(IntelligenceEffort.PRO) }.isFailure)
        assertEquals(IntelligenceEffort.FAST, restarted.snapshot().intelligenceEffort)
        assertEquals(limits, restarted.snapshot().limits)
        assertEquals("accepted-policy", restarted.snapshot().fingerprint)
    }

    @Test fun everyEffortLimitsOnlyOptionalGapPlanningAndPreservesRequiredWork() {
        // Persisted enum order places Medium last. Exercise all seven positions in the UI order.
        val levels = IntelligenceEffort.orderedLevels
        val allowances = listOf(0, 1, 2, 2, 4, 4, 8)
        assertEquals(IntelligenceEffort.entries.toSet(), levels.toSet())
        assertEquals(allowances.size, levels.size)
        for ((effort, expected) in levels.zip(allowances)) {
            val ledger = ResearchRunLedger("accepted-$effort", ResearchUserLimits(maxRequests = 10))
            ledger.bindIntelligenceEffort(effort)
            repeat(expected) { assertTrue(ledger.reserveOptionalPlanning(it.toString(16).padStart(64, '0'))) }
            assertFalse(ledger.reserveOptionalPlanning("f".repeat(64)))
            assertEquals(expected, ledger.snapshot().optionalPlanningAttempts.size)
            assertEquals(null, ledger.snapshot().limitReason)
            assertTrue(ledger.charge(physical = 10, logical = 10))
            assertFalse(ledger.charge(physical = 1))
            assertEquals("user_request_limit", ledger.snapshot().limitReason)
        }
    }

    @Test fun earlierProCheckpointsKeepTheirSpentPassesAndCanFinishRequiredWork() {
        val limits = ResearchUserLimits(maxRequests = 10)
        fun earlier(count: Int) = ResearchRunLedger.State(
            fingerprint = "restored-pro",
            limits = limits,
            intelligenceEffort = IntelligenceEffort.PRO,
            intelligenceEffortBound = true,
            optionalPlanningAttempts = (0 until count).map { it.toString().padStart(64, '0') }.toSet()
        )
        for (count in 5..8) {
            val ledger = ResearchRunLedger("restored-pro", limits)
            ledger.restore(earlier(count))
            assertEquals(earlier(count).optionalPlanningAttempts, ledger.snapshot().optionalPlanningAttempts)
            assertFalse(ledger.reserveOptionalPlanning("e".repeat(64)))
            assertTrue(ledger.chargeAcquisition(ResearchRunLedger.AcquisitionLane.READ, 1))
            assertTrue(ledger.charge(logical = 1))
        }
        val fresh = ResearchRunLedger("restored-pro", limits)
        for (invalid in listOf(
            earlier(9),
            earlier(5).copy(intelligenceEffort = IntelligenceEffort.DEEP),
            earlier(5).copy(planningStrategy = dev.chungjungsoo.gptmobile.data.model.RetrievalStrategy.FAST)
        )) {
            assertTrue(runCatching { fresh.restore(invalid) }.isFailure)
            assertTrue(fresh.snapshot().optionalPlanningAttempts.isEmpty())
        }
    }

    @Test fun optionalPlanningPersistenceFailureCannotAuthorizeARequestOrConsumeInMemoryAllowance() {
        var fail = false
        val writes = mutableListOf<ResearchRunLedger.State>()
        val ledger = ResearchRunLedger("accepted", ResearchUserLimits()) {
            if (fail) error("disk full")
            writes += it
        }
        ledger.bindIntelligenceEffort(IntelligenceEffort.FAST)
        fail = true
        assertTrue(runCatching { ledger.reserveOptionalPlanning("a".repeat(64)) }.isFailure)
        assertTrue(ledger.snapshot().optionalPlanningAttempts.isEmpty())
        assertTrue(writes.last().optionalPlanningAttempts.isEmpty())
        fail = false
        assertTrue(ledger.reserveOptionalPlanning("a".repeat(64)))
        assertEquals(setOf("a".repeat(64)), writes.last().optionalPlanningAttempts)
    }

    @Test fun legacyUntrackedRunsCannotMintMeasuredOptionalAllowanceButUnsetBehaviorIsPreserved() {
        val original = ResearchRunLedger.State(version = 5, fingerprint = "legacy", limits = ResearchUserLimits(), logical = 2)
        val selected = ResearchRunLedger("legacy", ResearchUserLimits())
        selected.restore(original)
        selected.bindIntelligenceEffort(IntelligenceEffort.PRO)
        assertFalse(selected.reserveOptionalPlanning("a".repeat(64)))
        assertTrue(selected.charge(physical = 1, logical = 1))
        val unset = ResearchRunLedger("legacy", ResearchUserLimits())
        unset.restore(original)
        unset.bindIntelligenceEffort(null)
        repeat(12) { assertTrue(unset.reserveOptionalPlanning(it.toString(16).padStart(64, '0'))) }
        assertTrue(unset.snapshot().optionalPlanningAttempts.isEmpty())
        assertTrue(unset.charge(physical = 1))
    }

    @Test fun corruptedOptionalPlanningStateIsRejectedBeforeReplacingRetainedState() {
        val ledger = ResearchRunLedger("accepted", ResearchUserLimits())
        ledger.bindIntelligenceEffort(IntelligenceEffort.INSTANT)
        val original = ledger.snapshot()
        for (invalid in listOf(
            original.copy(optionalPlanningAttempts = setOf("a".repeat(64))),
            original.copy(intelligenceEffortBound = false, intelligenceEffort = IntelligenceEffort.PRO),
            original.copy(intelligenceEffort = IntelligenceEffort.PRO, optionalPlanningAttempts = setOf("other-task")),
            original.copy(version = 5)
        )) {
            assertTrue(runCatching { ledger.restore(invalid) }.isFailure)
            assertEquals(original, ledger.snapshot())
        }
    }

    @Test fun protectedReadsRemainAvailableAfterOptionalDiscoveryStops() {
        val ledger = ResearchRunLedger("protected", ResearchUserLimits(maxRequests = 20))
        ledger.configureAcquisition(4)
        assertTrue(ledger.charge(physical = 15))
        assertFalse(ledger.discoveryAllowed())
        assertTrue(ledger.acquisitionAllowed())
        assertTrue(ledger.chargeAcquisition(ResearchRunLedger.AcquisitionLane.READ, 1))
        assertTrue(ledger.charge(physical = 4))
        assertFalse(ledger.acquisitionAllowed())
    }

    @Test fun sharedSafetyCeilingsSurviveRestoreAndReserveReview() {
        val ledger = ResearchRunLedger("policy", ResearchUserLimits())
        assertTrue(ledger.charge(physical = 1800))
        assertFalse(ledger.discoveryAllowed())
        assertTrue(ledger.charge(physical = 600))
        assertFalse(ledger.charge(physical = 1))
        assertEquals("safety_request_limit", ledger.snapshot().limitReason)
        val restored = ResearchRunLedger("policy", ResearchUserLimits())
        restored.restore(ledger.snapshot())
        assertFalse(restored.charge(physical = 1))
        assertEquals(2400L, restored.snapshot().physical)
    }

    @Test fun safetyBytesAndTimeCannotBeDisabledByAbsentUserLimits() {
        val bytes = ResearchRunLedger("bytes", ResearchUserLimits())
        assertFalse(bytes.charge(downloaded = ResearchRunLedger.SAFETY_BYTES + 1))
        assertEquals("safety_download_limit", bytes.snapshot().limitReason)
        val time = ResearchRunLedger("time", ResearchUserLimits())
        assertFalse(time.charge(activeMillis = ResearchRunLedger.SAFETY_MILLIS + 1))
        assertEquals("safety_time_limit", time.snapshot().limitReason)
    }

    @Test fun enabledUserLimitStaysStoppedAcrossRestore() {
        val limits = ResearchUserLimits(maxRequests = 2)
        val ledger = ResearchRunLedger("policy", limits)
        assertTrue(ledger.charge(physical = 2))
        assertFalse(ledger.charge(physical = 1))
        val restored = ResearchRunLedger("policy", limits)
        restored.restore(ledger.snapshot())
        assertFalse(restored.charge())
        assertEquals("user_request_limit", restored.snapshot().limitReason)
    }

    @Test fun corruptOrOverflowingAccountingCannotCreateANewAllowance() {
        val ledger = ResearchRunLedger("policy", ResearchUserLimits())
        assertTrue(runCatching { ledger.restore(ledger.snapshot().copy(physical = -1)) }.isFailure)
        assertTrue(runCatching { ledger.restore(ledger.snapshot().copy(version = 99)) }.isFailure)
        assertTrue(runCatching { ledger.restore(ledger.snapshot().copy(fingerprint = "other")) }.isFailure)
        val original = ledger.snapshot()
        assertTrue(runCatching { ledger.restore(original.copy(downloaded = Long.MAX_VALUE)) }.isFailure)
        assertEquals(original, ledger.snapshot())
        ledger.restore(original.copy(logical = Long.MAX_VALUE))
        assertTrue(runCatching { ledger.charge(logical = 1) }.isFailure)
        assertEquals(Long.MAX_VALUE, ledger.snapshot().logical)
    }

    @Test fun overflowingPhysicalByteAndTimeChargesPersistTheHardStopAtEveryEffort() {
        for (effort in IntelligenceEffort.orderedLevels) {
            for (userLimits in listOf(ResearchUserLimits(), ResearchUserLimits(10, 1024, 1000))) {
                for (dimension in listOf("request", "download", "time")) {
                    val writes = mutableListOf<ResearchRunLedger.State>()
                    val ledger = ResearchRunLedger("overflow", userLimits, writes::add)
                    ledger.bindIntelligenceEffort(effort)
                    assertTrue(ledger.charge(physical = 1, downloaded = 1, activeMillis = 1))
                    val original = ledger.snapshot()
                    val admitted = when (dimension) {
                        "request" -> ledger.charge(physical = Long.MAX_VALUE)
                        "download" -> ledger.charge(downloaded = Long.MAX_VALUE)
                        else -> ledger.charge(activeMillis = Long.MAX_VALUE)
                    }
                    assertFalse(admitted)
                    val prefix = if (userLimits.maxRequests == null) "safety" else "user"
                    val reason = "${prefix}_${dimension}_limit"
                    assertEquals(original.copy(limitReason = reason), ledger.snapshot())
                    assertEquals(reason, writes.last().limitReason)
                    val restarted = ResearchRunLedger("overflow", userLimits)
                    restarted.restore(writes.last())
                    assertEquals(effort, restarted.snapshot().intelligenceEffort)
                    assertFalse(restarted.charge(physical = 1))
                }
            }
        }
    }

    @Test fun failedReservationWritePreventsDispatch() {
        val ledger = ResearchRunLedger("policy", ResearchUserLimits()) { error("disk full") }
        assertTrue(runCatching { ledger.charge(physical = 1) }.isFailure)
        assertEquals(0L, ledger.snapshot().physical)
    }

    @Test fun byteChunksReserveAheadWithoutWritingEveryRead() {
        val writes = mutableListOf<ResearchRunLedger.State>()
        val ledger = ResearchRunLedger("p", ResearchUserLimits(), writes::add)
        repeat(100) { assertTrue(ledger.charge(downloaded = 1024)) }
        assertEquals(1, writes.size)
        assertEquals(102400L, ledger.snapshot().downloaded)
        assertEquals(262144L, writes.last().downloaded)
        val restored = ResearchRunLedger("p", ResearchUserLimits())
        restored.restore(writes.last())
        assertEquals(262144L, restored.snapshot().downloaded)
    }

    @Test fun overlappingWorkersChargeElapsedWallTimeOnce() {
        val ledger = ResearchRunLedger("p", ResearchUserLimits())
        ledger.beginActive(100)
        ledger.beginActive(100)
        ledger.tick(200)
        ledger.tick(200)
        ledger.tick(150)
        ledger.endActive(300)
        ledger.endActive(400)
        assertEquals(300L, ledger.snapshot().activeMillis)
        ledger.beginActive(1000)
        ledger.endActive(1100)
        assertEquals(400L, ledger.snapshot().activeMillis)
    }

    @Test fun reservationNeverExceedsUserLimitAndStopDoesNotRefundIt() {
        val writes = mutableListOf<ResearchRunLedger.State>()
        val ledger = ResearchRunLedger("p", ResearchUserLimits(maxDownloadedBytes = 10000), writes::add)
        assertTrue(ledger.charge(downloaded = 100))
        assertEquals(10000L, writes.last().downloaded)
        assertFalse(ledger.charge(downloaded = 10000))
        assertEquals(10000L, writes.last().downloaded)
        assertEquals("user_download_limit", writes.last().limitReason)
    }

    @Test fun delegationCountersAreDistinctIdempotentAndSurviveRestartWithoutMintingAllowance() {
        val writes = mutableListOf<ResearchRunLedger.State>()
        val ledger = ResearchRunLedger("p", ResearchUserLimits(), writes::add)
        repeat(16) { assertTrue(ledger.reserveDelegation("research_operations", "operation-$it", 16)) }
        repeat(24) { assertTrue(ledger.reserveDelegation("model_invocations", "model-$it", 48)) }
        assertTrue(ledger.reserveDelegation("model_invocations", "model-0", 48))
        assertEquals(24, ledger.snapshot().delegationReservations.getValue("model_invocations").size)
        val restarted = ResearchRunLedger("p", ResearchUserLimits())
        restarted.restore(writes.last())
        assertFalse(restarted.reserveDelegation("research_operations", "extra", 48))
        repeat(23) { assertTrue(restarted.reserveDelegation("model_invocations", "continued-$it", 48, reserveForReview = 1)) }
        assertFalse(restarted.reserveDelegation("model_invocations", "worker-overflow", 48, reserveForReview = 1))
        assertTrue(restarted.reserveDelegation("model_invocations", "independent-review", 48))
        assertFalse(restarted.reserveDelegation("model_invocations", "extra", 48))
        assertEquals(0L, restarted.snapshot().physical)
    }

    @Test fun delegationReservationCannotDispatchAfterPersistenceFailure() {
        val ledger = ResearchRunLedger("p", ResearchUserLimits()) { error("disk full") }
        assertTrue(runCatching { ledger.reserveDelegation("http_attempts", "attempt", 48) }.isFailure)
        assertTrue(ledger.snapshot().delegationReservations.isEmpty())
    }

    @Test fun repeatedRestoreCannotReplaceAcceptedEffortOrRefundOptionalPlanning() {
        val limits = ResearchUserLimits(maxRequests = 10)
        val first = "a".repeat(64)
        val second = "b".repeat(64)
        for ((effort, allowance) in IntelligenceEffort.orderedLevels.zip(listOf(0, 1, 2, 2, 4, 4, 8))) {
            val ledger = ResearchRunLedger("root-$effort", limits)
            val unbound = ledger.snapshot()
            ledger.bindIntelligenceEffort(effort)
            val bound = ledger.snapshot()
            val wrong = if (effort == IntelligenceEffort.PRO) IntelligenceEffort.INSTANT else IntelligenceEffort.PRO
            for (invalid in listOf(unbound, bound.copy(intelligenceEffort = wrong))) {
                assertTrue(runCatching { ledger.restore(invalid) }.isFailure)
                assertEquals(bound, ledger.snapshot())
            }
            if (allowance > 0) {
                assertTrue(ledger.reserveOptionalPlanning(first))
                val reserved = ledger.snapshot()
                for (invalid in listOf(bound, reserved.copy(optionalPlanningAttempts = setOf(second)))) {
                    assertTrue(runCatching { ledger.restore(invalid) }.isFailure)
                    assertEquals(reserved, ledger.snapshot())
                }
                assertFalse(ledger.reserveOptionalPlanning(first))
                if (allowance > 1) {
                    val newer = reserved.copy(optionalPlanningAttempts = setOf(first, second))
                    ledger.restore(newer)
                    assertEquals(newer, ledger.snapshot())
                    assertFalse(ledger.reserveOptionalPlanning(second))
                }
                val restarted = ResearchRunLedger("root-$effort", limits)
                restarted.restore(ledger.snapshot())
                assertEquals(ledger.snapshot(), restarted.snapshot())
                assertFalse(restarted.reserveOptionalPlanning(first))
            }
            assertTrue(ledger.charge(physical = 10))
            assertFalse(ledger.charge(physical = 1))
        }
    }

    @Test fun repeatedRestoreCannotChangeAcceptedUnsetOrReopenLegacyPlanning() {
        val limits = ResearchUserLimits()
        val unset = ResearchRunLedger("unset", limits)
        unset.bindIntelligenceEffort(null)
        val acceptedUnset = unset.snapshot()
        assertTrue(runCatching { unset.restore(acceptedUnset.copy(intelligenceEffort = IntelligenceEffort.PRO)) }.isFailure)
        assertEquals(acceptedUnset, unset.snapshot())
        assertTrue(unset.reserveOptionalPlanning("a".repeat(64)))

        val legacy = ResearchRunLedger("legacy", limits)
        legacy.restore(ResearchRunLedger.State(version = 5, fingerprint = "legacy", limits = limits))
        val migrated = legacy.snapshot()
        assertTrue(runCatching { legacy.restore(migrated.copy(legacyOptionalPlanningClosed = false)) }.isFailure)
        assertEquals(migrated, legacy.snapshot())
        legacy.bindIntelligenceEffort(IntelligenceEffort.PRO)
        val bound = legacy.snapshot()
        assertTrue(runCatching { legacy.restore(bound.copy(legacyOptionalPlanningClosed = false)) }.isFailure)
        assertEquals(bound, legacy.snapshot())
        assertFalse(legacy.reserveOptionalPlanning("a".repeat(64)))
        assertTrue(legacy.charge(physical = 1))
    }

    @Test fun repeatedRestoreCannotReopenStoppedExecutionAtAnyEffort() {
        for (effort in IntelligenceEffort.orderedLevels) {
            for (limits in listOf(ResearchUserLimits(maxRequests = 1), ResearchUserLimits())) {
                val ledger = ResearchRunLedger("stopped-$effort", limits)
                ledger.bindIntelligenceEffort(effort)
                val stale = ledger.snapshot()
                assertTrue(ledger.charge(physical = limits.maxRequests ?: ResearchRunLedger.SAFETY_REQUESTS))
                assertFalse(ledger.charge(physical = 1))
                val stopped = ledger.snapshot()
                for (invalid in listOf(stale, stopped.copy(limitReason = null))) {
                    assertTrue(runCatching { ledger.restore(invalid) }.isFailure)
                    assertEquals(stopped, ledger.snapshot())
                }
                assertFalse(ledger.reserveOptionalPlanning("a".repeat(64)))
                assertFalse(ledger.charge())
                ledger.restore(stopped)
                assertEquals(stopped, ledger.snapshot())
                val restarted = ResearchRunLedger("stopped-$effort", limits)
                restarted.restore(stopped)
                assertFalse(restarted.reserveOptionalPlanning("b".repeat(64)))
                assertFalse(restarted.charge())
            }
        }
    }

    @Test fun settlingOutstandingAcquisitionCannotEraseDurableHardStop() {
        for (limits in listOf(ResearchUserLimits(maxRequests = 2), ResearchUserLimits())) {
            val writes = mutableListOf<ResearchRunLedger.State>()
            val ledger = ResearchRunLedger("settled-stop", limits, writes::add)
            val cap = limits.maxRequests ?: ResearchRunLedger.SAFETY_REQUESTS
            assertTrue(ledger.reserveAcquisition("read", ResearchRunLedger.AcquisitionLane.READ, 1))
            assertTrue(ledger.charge(physical = cap - 1))
            assertFalse(ledger.charge(physical = 1))
            val reason = ledger.snapshot().limitReason
            assertEquals(if (limits.maxRequests == null) "safety_request_limit" else "user_request_limit", reason)
            ledger.settleAcquisition("read", 0)
            assertEquals(cap - 1, writes.last().physical)
            assertEquals(reason, writes.last().limitReason)
            val restarted = ResearchRunLedger("settled-stop", limits)
            restarted.restore(writes.last())
            assertFalse(restarted.charge(physical = 1))
            assertEquals(cap - 1, restarted.snapshot().physical)
        }
    }

    @Test fun repeatedRestoreCannotRefundDelegatedOrLogicalWorkAtAnyEffort() {
        for (effort in IntelligenceEffort.orderedLevels) {
            val limits = ResearchUserLimits()
            val ledger = ResearchRunLedger("delegation-$effort", limits)
            ledger.bindIntelligenceEffort(effort)
            val stale = ledger.snapshot()
            assertTrue(ledger.charge(logical = 1))
            assertTrue(ledger.reserveDelegation("model_invocations", "first", 3))
            val retained = ledger.snapshot()
            val invalidStates = listOf(
                stale,
                retained.copy(logical = 0),
                retained.copy(delegationLimits = mapOf("model_invocations" to 4)),
                retained.copy(delegationReservations = emptyMap()),
                retained.copy(delegationReservations = mapOf("model_invocations" to setOf("other")))
            )
            for (invalid in invalidStates) {
                assertTrue(runCatching { ledger.restore(invalid) }.isFailure)
                assertEquals(retained, ledger.snapshot())
            }
            val newer = retained.copy(
                logical = 2,
                delegationLimits = mapOf("model_invocations" to 2),
                delegationReservations = mapOf("model_invocations" to setOf("first", "second"))
            )
            ledger.restore(newer)
            assertEquals(newer, ledger.snapshot())
            assertFalse(ledger.reserveDelegation("model_invocations", "third", 48))
            val restarted = ResearchRunLedger("delegation-$effort", limits)
            restarted.restore(newer)
            assertEquals(newer, restarted.snapshot())
            assertFalse(restarted.reserveDelegation("model_invocations", "third", 48))
        }
    }

    @Test fun malformedAcquisitionAccountingCannotMintSettlementCreditAtAnyEffort() {
        for (effort in IntelligenceEffort.orderedLevels) {
            val limits = ResearchUserLimits(maxRequests = 10)
            val ledger = ResearchRunLedger("acquisition-$effort", limits)
            ledger.bindIntelligenceEffort(effort)
            val original = ledger.snapshot()
            val base = original.copy(physical = 4)
            val invalid = listOf(
                base.copy(acquisitionUsed = mapOf("READ" to Long.MAX_VALUE, "SEARCH" to 1L)),
                base.copy(
                    acquisitionUsed = mapOf("READ" to 2L),
                    acquisitionReservations = mapOf("read" to ("READ" to 3L))
                ),
                base.copy(
                    acquisitionUsed = mapOf("READ" to 3L),
                    acquisitionReservations = mapOf("a" to ("READ" to 2L), "b" to ("READ" to 2L))
                ),
                base.copy(
                    acquisitionUsed = mapOf("READ" to 4L),
                    acquisitionReservations = mapOf("search" to ("SEARCH" to 1L))
                ),
                base.copy(acquisitionUsed = mapOf("READ" to 3L, "SEARCH" to 2L))
            )
            for (checkpoint in invalid) {
                assertTrue(runCatching { ledger.restore(checkpoint) }.isFailure)
                assertEquals(original, ledger.snapshot())
                val fresh = ResearchRunLedger("acquisition-$effort", limits)
                assertTrue(runCatching { fresh.restore(checkpoint) }.isFailure)
                assertEquals(0L, fresh.snapshot().physical)
            }
        }
    }

    @Test fun validAcquisitionBalancesSurviveRestoreAndKnownSettlement() {
        for (effort in IntelligenceEffort.orderedLevels) {
            val limits = ResearchUserLimits(maxRequests = 10)
            val ledger = ResearchRunLedger("acquisition-$effort", limits)
            ledger.bindIntelligenceEffort(effort)
            assertTrue(ledger.charge(physical = 1))
            assertTrue(ledger.reserveAcquisition("a", ResearchRunLedger.AcquisitionLane.READ, 2))
            assertTrue(ledger.reserveAcquisition("b", ResearchRunLedger.AcquisitionLane.SEARCH, 1))
            val saved = ledger.snapshot()
            val restored = ResearchRunLedger("acquisition-$effort", limits)
            restored.restore(saved)
            restored.settleAcquisition("b", null)
            assertEquals(saved, restored.snapshot())
            restored.settleAcquisition("a", 1)
            assertEquals(3L, restored.snapshot().physical)
            assertEquals(mapOf("READ" to 1L, "SEARCH" to 1L), restored.snapshot().acquisitionUsed)
            assertEquals(mapOf("b" to ("SEARCH" to 1L)), restored.snapshot().acquisitionReservations)
            restored.settleAcquisition("a", 0)
            assertEquals(3L, restored.snapshot().physical)
            val restarted = ResearchRunLedger("acquisition-$effort", limits)
            restarted.restore(restored.snapshot())
            assertEquals(restored.snapshot(), restarted.snapshot())
            assertEquals(effort, restarted.snapshot().intelligenceEffort)
        }
    }

    @Test fun repeatedRestoreCannotRefundDurableByteOrTimeChunksAtAnyEffort() {
        for (effort in IntelligenceEffort.orderedLevels) {
            val limits = ResearchUserLimits(maxDownloadedBytes = 300000, maxActiveMillis = 1500)
            val writes = mutableListOf<ResearchRunLedger.State>()
            val ledger = ResearchRunLedger("reserved-$effort", limits, writes::add)
            ledger.bindIntelligenceEffort(effort)
            val stale = writes.last()
            assertTrue(ledger.charge(downloaded = 1, activeMillis = 1))
            val live = ledger.snapshot()
            val reserved = writes.last()
            assertEquals(262144L, reserved.downloaded)
            assertEquals(1000L, reserved.activeMillis)
            for (invalid in listOf(stale, live, reserved.copy(downloaded = 262143), reserved.copy(activeMillis = 999))) {
                assertTrue(runCatching { ledger.restore(invalid) }.isFailure)
                assertEquals(live, ledger.snapshot())
                assertEquals(reserved, writes.last())
            }
            ledger.restore(reserved)
            assertEquals(reserved, ledger.snapshot())
            assertTrue(ledger.charge(downloaded = 37856, activeMillis = 500))
            val capped = ledger.snapshot()
            assertEquals(300000L, capped.downloaded)
            assertEquals(1500L, capped.activeMillis)
            assertTrue(runCatching { ledger.restore(reserved) }.isFailure)
            assertEquals(capped, ledger.snapshot())
            val fresh = ResearchRunLedger("reserved-$effort", limits)
            fresh.restore(capped)
            assertEquals(capped, fresh.snapshot())
            assertFalse(fresh.charge(activeMillis = 1))
            assertEquals("user_time_limit", fresh.snapshot().limitReason)
        }
    }

    @Test
    fun restoredAccountingCannotExceedBuiltInCapsAtAnyEffort() {
        for (effort in IntelligenceEffort.orderedLevels) {
            for (limits in listOf(ResearchUserLimits(), ResearchUserLimits(Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE))) {
                val ledger = ResearchRunLedger("caps-$effort", limits)
                ledger.bindIntelligenceEffort(effort)
                val original = ledger.snapshot()
                val valid = original.copy(
                    physical = ResearchRunLedger.SAFETY_REQUESTS,
                    downloaded = ResearchRunLedger.SAFETY_BYTES,
                    activeMillis = ResearchRunLedger.SAFETY_MILLIS
                )
                for (invalid in listOf(
                    valid.copy(physical = valid.physical + 1),
                    valid.copy(downloaded = valid.downloaded + 1),
                    valid.copy(activeMillis = valid.activeMillis + 1)
                )) {
                    assertTrue(runCatching { ledger.restore(invalid) }.isFailure)
                    assertEquals(original, ledger.snapshot())
                    val fresh = ResearchRunLedger("caps-$effort", limits)
                    assertTrue(runCatching { fresh.restore(invalid) }.isFailure)
                    assertEquals(0L, fresh.snapshot().physical)
                }
                ledger.restore(valid)
                assertEquals(valid, ledger.snapshot())
                assertFalse(ledger.charge(physical = 1))
                assertEquals("safety_request_limit", ledger.snapshot().limitReason)
            }
        }
    }

    @Test
    fun restoredAcquisitionProtectionCannotBeClearedOrReallocatedAtAnyEffort() {
        for (effort in IntelligenceEffort.orderedLevels) {
            val limits = ResearchUserLimits(maxRequests = 10)
            val ledger = ResearchRunLedger("protected-$effort", limits)
            ledger.bindIntelligenceEffort(effort)
            assertTrue(ledger.charge(physical = 2))
            val stale = ledger.snapshot()
            ledger.configureAcquisition(5)
            val configured = ledger.snapshot()
            val lane = ResearchRunLedger.AcquisitionLane.SEARCH
            val before = ledger.acquisitionAvailable(lane)
            assertTrue(before < 8)
            for (invalid in listOf(
                stale,
                configured.copy(readingReservation = 0),
                configured.copy(metadataReservation = 0),
                configured.copy(readingReservation = Long.MAX_VALUE, metadataReservation = Long.MAX_VALUE),
                configured.copy(readingReservation = 7, metadataReservation = 4),
                configured.copy(acquisitionConfigured = false)
            )) {
                assertTrue(runCatching { ledger.restore(invalid) }.isFailure)
                assertEquals(configured, ledger.snapshot())
                assertEquals(before, ledger.acquisitionAvailable(lane))
            }
            val fresh = ResearchRunLedger("protected-$effort", limits)
            for (invalid in listOf(
                configured.copy(readingReservation = Long.MAX_VALUE, metadataReservation = Long.MAX_VALUE),
                configured.copy(readingReservation = 7, metadataReservation = 4),
                configured.copy(acquisitionConfigured = false)
            )) {
                assertTrue(runCatching { fresh.restore(invalid) }.isFailure)
                assertEquals(0L, fresh.snapshot().physical)
            }
            ledger.restore(configured)
            fresh.restore(configured)
            assertEquals(before, fresh.acquisitionAvailable(lane))
            assertEquals(configured, ledger.snapshot())
            assertTrue(fresh.chargeAcquisition(ResearchRunLedger.AcquisitionLane.READ, 1))
        }
    }

    @Test
    fun repeatedRestoreCannotRefundOrReclassifyPhysicalWorkAtAnyEffort() {
        for (effort in IntelligenceEffort.orderedLevels) {
            val limits = ResearchUserLimits(maxRequests = 10)
            val writes = mutableListOf<ResearchRunLedger.State>()
            val ledger = ResearchRunLedger("physical-$effort", limits, writes::add)
            ledger.bindIntelligenceEffort(effort)
            val stale = ledger.snapshot()
            assertTrue(ledger.charge(physical = 2))
            val direct = ledger.snapshot()
            for (invalid in listOf(stale, direct.copy(acquisitionUsed = mapOf("READ" to 2L)))) {
                assertTrue(runCatching { ledger.restore(invalid) }.isFailure)
                assertEquals(direct, ledger.snapshot())
                assertEquals(direct, writes.last())
            }
            assertTrue(ledger.reserveAcquisition("a", ResearchRunLedger.AcquisitionLane.READ, 2))
            assertTrue(ledger.reserveAcquisition("b", ResearchRunLedger.AcquisitionLane.SEARCH, 1))
            val retained = ledger.snapshot()
            for (invalid in listOf(
                direct,
                retained.copy(physical = 4),
                retained.copy(acquisitionReservations = mapOf("b" to ("SEARCH" to 1L))),
                retained.copy(acquisitionReservations = mapOf("other" to ("READ" to 2L), "b" to ("SEARCH" to 1L))),
                retained.copy(acquisitionUsed = mapOf("READ" to 2L, "SEARCH" to 2L))
            )) {
                assertTrue(runCatching { ledger.restore(invalid) }.isFailure)
                assertEquals(retained, ledger.snapshot())
                assertEquals(retained, writes.last())
            }
            ledger.restore(retained)
            assertEquals(retained, ledger.snapshot())
            val fresh = ResearchRunLedger("physical-$effort", limits)
            fresh.restore(retained)
            assertEquals(retained, fresh.snapshot())
            ledger.settleAcquisition("a", 0)
            val settled = ledger.snapshot()
            assertEquals(3L, settled.physical)
            assertTrue(runCatching { ledger.restore(retained) }.isFailure)
            assertEquals(settled, ledger.snapshot())
            assertEquals(settled, writes.last())
            ledger.settleAcquisition("b", null)
            assertEquals(settled, ledger.snapshot())
            val restarted = ResearchRunLedger("physical-$effort", limits)
            restarted.restore(settled)
            restarted.settleAcquisition("b", 1)
            assertEquals(3L, restarted.snapshot().physical)
            assertTrue(restarted.snapshot().acquisitionReservations.isEmpty())
        }
    }

    @Test
    fun repeatedRestoreCannotResurrectZeroCostSettlementAtAnyEffort() {
        for (effort in IntelligenceEffort.orderedLevels) {
            val limits = ResearchUserLimits(maxRequests = 10)
            val writes = mutableListOf<ResearchRunLedger.State>()
            val ledger = ResearchRunLedger("zero-$effort", limits, writes::add)
            ledger.bindIntelligenceEffort(effort)
            val pristine = ledger.snapshot()
            assertTrue(ledger.reserveAcquisition("zero", ResearchRunLedger.AcquisitionLane.READ, 1))
            val outstanding = ledger.snapshot()
            ledger.settleAcquisition("zero", 0)
            val settled = ledger.snapshot()
            assertEquals(0L, settled.physical)
            assertEquals(mapOf("READ" to 0L), settled.acquisitionUsed)
            for (invalid in listOf(pristine, outstanding)) {
                assertTrue(runCatching { ledger.restore(invalid) }.isFailure)
                assertEquals(settled, ledger.snapshot())
                assertEquals(settled, writes.last())
            }
            ledger.restore(settled)
            val fresh = ResearchRunLedger("zero-$effort", limits)
            fresh.restore(settled)
            assertTrue(runCatching { fresh.restore(outstanding) }.isFailure)
            assertEquals(settled, fresh.snapshot())
            assertTrue(fresh.reserveAcquisition("new", ResearchRunLedger.AcquisitionLane.READ, 1))
        }
    }

    @Test
    fun hardStopCannotReadmitDelegatedOrAcquisitionWorkAtAnyEffort() {
        for (effort in IntelligenceEffort.orderedLevels) {
            for (limits in listOf(ResearchUserLimits(), ResearchUserLimits(10, 1024, 1000))) {
                for (dimension in listOf("request", "download", "time")) {
                    val writes = mutableListOf<ResearchRunLedger.State>()
                    val ledger = ResearchRunLedger("stopped-admission", limits, writes::add)
                    ledger.bindIntelligenceEffort(effort)
                    val lane = ResearchRunLedger.AcquisitionLane.READ
                    val existing = ResearchRunLedger.DelegationReservation("model_invocations", "old", 3)
                    val additional = ResearchRunLedger.DelegationReservation("model_invocations", "new", 3)
                    assertTrue(ledger.reserveDelegationBatch(listOf(existing)))
                    assertTrue(ledger.reserveAcquisition("read", lane, 1))
                    assertTrue(ledger.reserveDelegationBatch(listOf(existing)))
                    assertTrue(ledger.reserveAcquisition("read", lane, 1))
                    val admitted = when (dimension) {
                        "request" -> ledger.charge(physical = Long.MAX_VALUE)
                        "download" -> ledger.charge(downloaded = Long.MAX_VALUE)
                        else -> ledger.charge(activeMillis = Long.MAX_VALUE)
                    }
                    assertFalse(admitted)
                    val stopped = ledger.snapshot()
                    val stoppedWriteCount = writes.size
                    val restarted = ResearchRunLedger("stopped-admission", limits)
                    restarted.restore(writes.last())
                    for (owner in listOf(ledger, restarted)) {
                        assertFalse(owner.reserveDelegationBatch(listOf(existing)))
                        assertFalse(owner.reserveDelegationBatch(listOf(existing, additional)))
                        assertFalse(owner.reserveAcquisition("read", lane, 1))
                        assertFalse(owner.reserveAcquisition("new", lane, 1))
                        assertEquals(stopped, owner.snapshot())
                    }
                    assertEquals(stoppedWriteCount, writes.size)
                    ledger.settleAcquisition("read", null)
                    assertEquals(stopped, ledger.snapshot())
                    ledger.settleAcquisition("read", 0)
                    assertEquals(stopped.limitReason, ledger.snapshot().limitReason)
                    assertEquals(0L, ledger.snapshot().physical)
                    assertFalse(ledger.reserveAcquisition("read", lane, 1))
                    assertFalse(ledger.reserveDelegationBatch(listOf(additional)))
                }
            }
        }
    }
}
