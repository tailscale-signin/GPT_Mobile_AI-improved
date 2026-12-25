package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolMetadataBudgetTest {
    @Test fun recreatedOwnersCannotRenewRequestsOrTheOriginalDeadline() = runBlocking {
        var now = 1000L
        var row: JsonObject? = null
        val checkpoint = ToolCallBudgetCheckpoint("metadata-root", { row }, { row = it })
        checkpoint.initialize(4)
        val first = ToolMetadataBudget(2, 2000, checkpoint) { now }
        first.reserveRequest()
        now = 1500
        val recovered = ToolMetadataBudget(256, 30_000, checkpoint) { now }
        assertEquals(3000L, recovered.snapshot().deadlineAtMillis)
        assertEquals(2, recovered.reserveRequest().used)
        assertEquals("TOOL_METADATA_REQUEST_LIMIT", (runCatching { first.reserveRequest() }.exceptionOrNull() as ToolMetadataBudgetExceeded).code)
        assertEquals(0, checkpoint.initialize(100))
        assertEquals(1, checkpoint.acquire(4))
        assertEquals(2, recovered.snapshot().used)
        assertEquals(JsonPrimitive(2), row!!.getValue("metadata_requests").jsonObject["requests_reserved"])
    }

    @Test fun narrowedAcceptedDeadlineFencesEveryPreviouslyOpenedOwner() = runBlocking {
        var now = 1000L
        var row: JsonObject? = null
        val checkpoint = ToolCallBudgetCheckpoint("metadata-clock", { row }, { row = it })
        checkpoint.initialize(4)
        val original = ToolMetadataBudget(8, 20_000, checkpoint) { now }
        original.reserveRequest()
        now = 1500
        val recovered = ToolMetadataBudget(8, 60_000, checkpoint) { now }
        recovered.narrowDeadline(500)
        assertEquals(2000L, original.snapshot().deadlineAtMillis)
        now = 2000
        assertEquals("TOOL_METADATA_DEADLINE_REACHED", (runCatching { original.reserveRequest() }.exceptionOrNull() as ToolMetadataBudgetExceeded).code)
        recovered.narrowDeadline(100_000)
        assertEquals(2000L, recovered.snapshot().deadlineAtMillis)
        assertEquals(1, recovered.snapshot().used)
    }

    @Test fun rejectedReservationPersistsNarrowedLimitForEveryOwner() = runBlocking {
        var row: JsonObject? = null
        val checkpoint = ToolCallBudgetCheckpoint("metadata-refused-limit", { row }, { row = it })
        checkpoint.initialize(4)
        val original = ToolMetadataBudget(8, 20_000, checkpoint) { 1000 }
        original.reserveRequest()
        val narrowed = ToolMetadataBudget(1, 20_000, checkpoint) { 1000 }
        assertEquals("TOOL_METADATA_REQUEST_LIMIT", (runCatching { narrowed.reserveRequest() }.exceptionOrNull() as ToolMetadataBudgetExceeded).code)
        assertEquals(1, original.snapshot().limit)
        assertEquals(1, original.snapshot().used)
        assertEquals("TOOL_METADATA_REQUEST_LIMIT", (runCatching { original.reserveRequest() }.exceptionOrNull() as ToolMetadataBudgetExceeded).code)
        assertEquals(0, checkpoint.initialize(4))
    }

    @Test fun rejectedReservationPersistsExpiredWindowWithoutChargingAnotherRequest() = runBlocking {
        var now = 1000L
        var row: JsonObject? = null
        val checkpoint = ToolCallBudgetCheckpoint("metadata-refused-window", { row }, { row = it })
        checkpoint.initialize(4)
        val original = ToolMetadataBudget(8, 20_000, checkpoint) { now }
        original.reserveRequest()
        now = 1500
        val expired = ToolMetadataBudget(8, 0, checkpoint) { now }
        assertEquals("TOOL_METADATA_DEADLINE_REACHED", (runCatching { expired.reserveRequest() }.exceptionOrNull() as ToolMetadataBudgetExceeded).code)
        assertEquals(1500L, original.snapshot().deadlineAtMillis)
        assertEquals(1, original.snapshot().used)
        assertEquals("TOOL_METADATA_DEADLINE_REACHED", (runCatching { original.reserveRequest() }.exceptionOrNull() as ToolMetadataBudgetExceeded).code)
        assertEquals(0, checkpoint.initialize(4))
    }

    @Test fun concurrentConnectionsShareOneMetadataLimitAndCannotSpendLogicalCalls() = runBlocking {
        var row: JsonObject? = null
        val checkpoint = ToolCallBudgetCheckpoint("metadata-concurrent", { row }, { row = it })
        checkpoint.initialize(1)
        val owners = List(4) { ToolMetadataBudget(3, 10_000, checkpoint) { 1000 } }
        val reservations = (0 until 20).map { index -> async { runCatching { owners[index % owners.size].reserveRequest() } } }.awaitAll()
        assertEquals(3, reservations.count { it.isSuccess })
        assertEquals(listOf(1, 2, 3), reservations.mapNotNull { it.getOrNull()?.used }.sorted())
        assertTrue(reservations.filter { it.isFailure }.all { it.exceptionOrNull() is ToolMetadataBudgetExceeded })
        assertEquals(0, checkpoint.initialize(1))
    }

    @Test fun storageFailureAndMalformedRetainedCountersCannotCreateFreshMetadataAllowance() = runBlocking {
        var row: JsonObject? = null
        var failWrites = false
        val checkpoint = ToolCallBudgetCheckpoint("metadata-storage", { row }, { if (failWrites) error("storage unavailable") else row = it })
        checkpoint.initialize(3)
        val owner = ToolMetadataBudget(3, 10_000, checkpoint) { 1000 }
        owner.reserveRequest()
        assertEquals(JsonPrimitive(2), row!!["version"])
        failWrites = true
        assertTrue(runCatching { owner.reserveRequest() }.isFailure)
        failWrites = false
        assertEquals(1, owner.snapshot().used)
        row = JsonObject(row!! + ("metadata_requests" to JsonPrimitive("unreadable")))
        assertTrue(runCatching { ToolMetadataBudget(256, 60_000, checkpoint) { 1000 }.reserveRequest() }.isFailure)
        row = JsonObject(row!!.filterKeys { it != "metadata_requests" })
        assertTrue(runCatching { ToolMetadataBudget(256, 60_000, checkpoint) { 1000 }.reserveRequest() }.isFailure)
    }

    @Test fun explicitRenewalCreatesOneNewAllowanceButOrdinaryCheckpointRestoreDoesNot() = runBlocking {
        var row: JsonObject? = null
        var now = 1000L
        val checkpoint = ToolCallBudgetCheckpoint("metadata-renewal", { row }, { row = it })
        checkpoint.initialize(1)
        ToolMetadataBudget(1, 1000, checkpoint) { now }.reserveRequest()
        now = 2000
        checkpoint.initialize(99)
        assertTrue(runCatching { ToolMetadataBudget(99, 60_000, checkpoint) { now }.reserveRequest() }.isFailure)
        checkpoint.initialize(2, explicitRenewalId = "accepted-new-allowance")
        val renewed = ToolMetadataBudget(2, 1000, checkpoint) { now }
        assertEquals(1, renewed.reserveRequest().used)
        checkpoint.initialize(2, explicitRenewalId = "accepted-new-allowance")
        assertEquals(1, renewed.snapshot().used)
        assertEquals(3000L, renewed.snapshot().deadlineAtMillis)
    }

    @Test fun resultCounterUpgradeCannotEraseMetadataDebtOrItsInitializationState() = runBlocking {
        var row: JsonObject? = null
        val checkpoint = ToolCallBudgetCheckpoint("metadata-result-upgrade", { row }, { row = it })
        checkpoint.initialize(3)
        val owner = ToolMetadataBudget(2, 10_000, checkpoint) { 1000 }
        owner.reserveRequest()
        checkpoint.withResultAllowance(512) { Unit to 200 }
        assertEquals(JsonPrimitive(3), row!!["version"])
        assertEquals(1, owner.snapshot().used)
        assertEquals(312, checkpoint.remainingResultBytes(4096))
        val valid = row!!
        row = JsonObject(valid.filterKeys { it != "metadata_requests" })
        assertTrue(runCatching { ToolMetadataBudget(256, 60_000, checkpoint) { 1000 }.reserveRequest() }.isFailure)
        assertTrue(runCatching { checkpoint.remainingResultBytes(4096) }.isFailure)
        row = JsonObject(valid.filterKeys { it != "result_bytes" })
        assertTrue(runCatching { checkpoint.acquire(3) }.isFailure)
    }

    @Test fun resultOnlyCheckpointCanInitializeMetadataExactlyOnceWithoutRenewingBytes() = runBlocking {
        var row: JsonObject? = null
        val checkpoint = ToolCallBudgetCheckpoint("metadata-after-result", { row }, { row = it })
        checkpoint.initialize(3)
        checkpoint.withResultAllowance(512) { Unit to 200 }
        val owner = ToolMetadataBudget(1, 1000, checkpoint) { 1000 }
        assertEquals(1, owner.reserveRequest().used)
        assertEquals(312, checkpoint.remainingResultBytes(4096))
        assertTrue(runCatching { ToolMetadataBudget(256, 60_000, checkpoint) { 1000 }.reserveRequest() }.isFailure)
        assertEquals(JsonPrimitive(3), row!!["version"])
    }
}
