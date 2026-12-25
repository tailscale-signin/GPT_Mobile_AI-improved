package dev.chungjungsoo.gptmobile.data.accounting

import dev.chungjungsoo.gptmobile.data.agent.CombinedBudgetExceeded
import dev.chungjungsoo.gptmobile.data.agent.CombinedExecutionContext
import dev.chungjungsoo.gptmobile.data.agent.CombinedPolicyResolver
import dev.chungjungsoo.gptmobile.data.agent.CombinedReservationStatus
import dev.chungjungsoo.gptmobile.data.agent.CombinedTurnBudgetStore
import dev.chungjungsoo.gptmobile.data.context.CapacityProvenance
import dev.chungjungsoo.gptmobile.data.context.RequestAdmissionReceipt
import dev.chungjungsoo.gptmobile.data.context.RuntimeFingerprint
import dev.chungjungsoo.gptmobile.data.context.TokenMeasurementKind
import dev.chungjungsoo.gptmobile.data.model.ConversationCombinedSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CombinedInvocationAccountingTest {
    @Test
    fun actualFirstReservationReplacesEstimateAndRetryReservesDailyBudgetAgain() = runBlocking {
        val fixture = fixture(dailyLimit = 60)
        fixture.dao.reserve(fixture.logical, Int.MAX_VALUE, fixture.spend)
        fixture.accounting.reserve("physical-one", receipt())
        assertEquals(35L, fixture.dao.dailyCost(0, "USD"))
        assertTrue(runCatching { fixture.accounting.reserve("physical-two", receipt()) }.exceptionOrNull() is SpendAllowanceReached)
        fixture.accounting.finish(fixture.logical.copy(status = "FAILED"), null)
        assertEquals(35L, fixture.dao.dailyCost(0, "USD"))
        assertEquals(CombinedReservationStatus.RELEASED, fixture.store.open(fixture.context).snapshot().reservations["physical-two"]?.status)
        assertEquals("NOT_DISPATCHED", fixture.dao.rows["physical-two"]?.status)
    }

    @Test
    fun aggregatedRetryUsageNeverRefundsUnseparatedPhysicalAttempts() = runBlocking {
        val fixture = fixture(dailyLimit = 100)
        fixture.dao.reserve(fixture.logical, Int.MAX_VALUE, fixture.spend)
        fixture.accounting.reserve("one", receipt())
        fixture.accounting.reserve("two", receipt())
        fixture.accounting.finish(fixture.logical.copy(status = "COMPLETED", observedInputTokens = 10, observedOutputTokens = 5, inputTokenSource = "provider_reported", outputTokenSource = "provider_reported"), null)
        assertEquals(70L, fixture.dao.dailyCost(0, "USD"))
        assertEquals(70L, fixture.store.open(fixture.context).snapshot().costMicros)
        assertEquals(2, fixture.dao.rows.size)
        assertTrue(fixture.dao.rows.values.all { it.observedInputTokens == null && it.inputTokenSource == "reserved_unknown" })
    }

    @Test
    fun oneMeasuredPhysicalAttemptRefundsOnlyItsKnownUnusedReservation() = runBlocking {
        val fixture = fixture(dailyLimit = 60)
        fixture.dao.reserve(fixture.logical, Int.MAX_VALUE, fixture.spend)
        fixture.accounting.reserve("one", receipt())
        fixture.accounting.finish(fixture.logical.copy(status = "COMPLETED", observedInputTokens = 12, observedOutputTokens = 3, inputTokenSource = "runtime_reported", outputTokenSource = "runtime_reported"), 1)
        assertEquals(15L, fixture.dao.dailyCost(0, "USD"))
        val snapshot = fixture.store.open(fixture.context).snapshot()
        assertEquals(15L, snapshot.costMicros)
        assertEquals(CombinedReservationStatus.SETTLED, snapshot.reservations["one"]?.status)
        assertEquals(1L, snapshot.reservations["one"]?.usage?.reasoningOutputTokens)
    }

    @Test
    fun confirmedPreDispatchFailureReleasesBudgetAndUnboundedTransportNeverStarts() = runBlocking {
        val fixture = fixture(dailyLimit = 60)
        fixture.dao.reserve(fixture.logical, Int.MAX_VALUE, fixture.spend)
        fixture.accounting.reserve("one", receipt())
        fixture.accounting.notDispatched("one")
        assertTrue(runCatching { fixture.accounting.reserve("unbounded", receipt().copy(outputTokens = null)) }.exceptionOrNull() is CombinedBudgetExceeded)
        fixture.accounting.finish(fixture.logical.copy(status = "FAILED"), null)
        assertEquals(0L, fixture.dao.dailyCost(0, "USD"))
        assertEquals(0L, fixture.store.open(fixture.context).snapshot().charged.generatedTokens)
        assertEquals("NOT_DISPATCHED", fixture.dao.rows[fixture.logical.id]?.status)
    }

    @Test
    fun delayedPreparationAndWallClockChangeKeepLogicalAndPhysicalOriginsSeparate() = runBlocking {
        val clock = TestClock()
        val fixture = fixture(dailyLimit = 100, clock = clock)
        fixture.accounting.bindLogicalClock(clock.nanos)
        clock.advance(38_558)
        fixture.accounting.reserve("physical", receipt())
        val reservedAt = clock.wallMillis
        clock.wallMillis -= 3_600_000
        clock.advance(29_338)
        fixture.accounting.finish(
            fixture.logical.copy(
                status = "COMPLETED",
                durationMs = 67_896,
                firstTokenMs = 67_865,
                observedInputTokens = 12,
                observedOutputTokens = 3,
                inputTokenSource = "provider_reported",
                outputTokenSource = "provider_reported",
                usageEvidenceJson = """{"invocation_id":"logical","input":{"source":"provider_reported","observations":[{"value":12}]},"output":{"source":"provider_reported","observations":[{"value":3}]},"failure":{"code":"PROVIDER_OUTPUT_PARTIAL"}}"""
            ),
            null
        )
        val saved = requireNotNull(fixture.dao.rows["logical"])
        assertEquals(reservedAt, saved.startedAt)
        assertEquals(29_338L, saved.durationMs)
        assertEquals(29_307L, saved.firstTokenMs)
        val evidence = Json.parseToJsonElement(requireNotNull(saved.usageEvidenceJson)) as JsonObject
        val timing = evidence["timing"] as JsonObject
        assertEquals(67_896L, timing["logical_duration_millis"]!!.jsonPrimitive.long)
        assertEquals(67_865L, timing["logical_first_text_millis"]!!.jsonPrimitive.long)
        assertEquals(38_558L, timing["logical_to_reservation_millis"]!!.jsonPrimitive.long)
        assertEquals(JsonNull, timing["physical_transport_completion_millis"])
        assertEquals("physical", evidence["physical_attempt_id"]!!.jsonPrimitive.content)
        assertEquals("PROVIDER_OUTPUT_PARTIAL", (evidence["failure"] as JsonObject)["code"]!!.jsonPrimitive.content)
        assertTrue((evidence["input"] as JsonObject).containsKey("observations"))
        assertEquals("TOKEN_PRICE_ESTIMATE", evidence["cost_state"]!!.jsonPrimitive.content)
        assertEquals(JsonPrimitive(false), evidence["cost_confirmed"])
        assertEquals(JsonNull, evidence["cost_measured_micros"])
        assertEquals(JsonPrimitive(saved.costMicros), evidence["cost_estimated_micros"])
    }

    @Test
    fun retryAggregateKeepsUsageAtLogicalOwnerAndLeavesPhysicalFirstTextUnknown() = runBlocking {
        val clock = TestClock()
        val fixture = fixture(dailyLimit = 100, clock = clock)
        fixture.accounting.bindLogicalClock(clock.nanos)
        clock.advance(10)
        fixture.accounting.reserve("one", receipt())
        clock.advance(10)
        fixture.accounting.reserve("two", receipt())
        clock.advance(10)
        fixture.accounting.finish(
            fixture.logical.copy(
                durationMs = 30,
                firstTokenMs = 25,
                status = "COMPLETED",
                observedInputTokens = 12,
                observedOutputTokens = 3,
                inputTokenSource = "provider_reported",
                outputTokenSource = "provider_reported",
                usageEvidenceJson = """{"invocation_id":"logical","input":{"source":"provider_reported"},"output":{"source":"provider_reported"},"final_usage_complete":true,"cost_confirmed":true}"""
            ),
            null
        )
        val evidence = fixture.dao.rows.values.map { Json.parseToJsonElement(requireNotNull(it.usageEvidenceJson)) as JsonObject }
        assertTrue(fixture.dao.rows.values.all { it.firstTokenMs == null && it.observedInputTokens == null })
        assertEquals(1, evidence.count { it.containsKey("logical_usage_evidence") })
        assertEquals(setOf("one", "two"), evidence.map { it["physical_attempt_id"]!!.jsonPrimitive.content }.toSet())
        assertTrue(evidence.all { it["cost_confirmed"]!!.jsonPrimitive.content == "false" })
        assertTrue(evidence.all { it["cost_state"]!!.jsonPrimitive.content == "RESERVED_UNRESOLVED" })
        assertTrue(evidence.all { (it["input"] as JsonObject)["source"]!!.jsonPrimitive.content == "reserved_unknown" })
    }

    @Test
    fun repeatedPhysicalReservationAndSettlementAreIdempotent() = runBlocking {
        val fixture = fixture(dailyLimit = 100)
        fixture.accounting.reserve("one", receipt())
        fixture.accounting.reserve("one", receipt())
        assertEquals(1, fixture.dao.rows.size)
        assertEquals(35L, fixture.dao.dailyCost(0, "USD"))
        assertTrue(runCatching { fixture.accounting.reserve("one", receipt().copy(outputTokens = 19)) }.exceptionOrNull() is IllegalArgumentException)
        val observed = fixture.logical.copy(status = "COMPLETED", observedInputTokens = 12, observedOutputTokens = 3, inputTokenSource = "runtime_reported", outputTokenSource = "runtime_reported")
        fixture.accounting.finish(observed, null)
        val saved = fixture.dao.rows.toMap()
        fixture.accounting.finish(observed.copy(observedInputTokens = 99), null)
        assertEquals(saved, fixture.dao.rows)
        assertEquals(15L, fixture.store.open(fixture.context).snapshot().costMicros)
        assertTrue(runCatching { fixture.accounting.reserve("late", receipt()) }.exceptionOrNull() is IllegalStateException)
    }

    @Test
    fun invalidOrUnattributedTimingNeverInventsAFirstTextEvent() {
        val invalid = combinedInvocationTiming(0, 5_000_000, 10_000_000, 10, 15, true)
        assertEquals(15L, invalid.logicalFirstTextMillis)
        assertNull(invalid.physicalFirstTextMillis)
        assertEquals("LOGICAL_TIMING_ORDER_INVALID", invalid.exclusionReason)
        val missingOrigin = combinedInvocationTiming(null, 5_000_000, 10_000_000, 10, 8, true)
        assertNull(missingOrigin.physicalFirstTextMillis)
        assertEquals("MONOTONIC_ORIGIN_UNAVAILABLE", missingOrigin.exclusionReason)
    }

    @Test
    fun unknownPriceAndEstimatedUsageRemainExplicitlyUnknown() {
        val logical = ModelInvocation("logical", "run", "root", "provider", "model", "contributor", 12, 3, usageEvidenceJson = """{"invocation_id":"logical","input":{"source":"estimated"},"output":{"source":"estimated"}}""")
        val physical = logical.copy(inputTokenSource = "reserved_unknown", outputTokenSource = "reserved_unknown")
        val evidence = Json.parseToJsonElement(combinedInvocationUsageEvidence(logical, physical, "one", 1, false, combinedInvocationTiming(0, 0, 10_000_000, 10, null, true))) as JsonObject
        assertEquals("estimated", (evidence["input"] as JsonObject)["source"]!!.jsonPrimitive.content)
        assertEquals("UNKNOWN_PRICE", evidence["cost_state"]!!.jsonPrimitive.content)
        assertEquals(JsonNull, evidence["cost_measured_micros"])
        assertEquals(JsonNull, evidence["cost_reserved_unresolved_micros"])
        assertFalse(evidence["cost_confirmed"]!!.jsonPrimitive.content.toBoolean())
    }

    private fun fixture(dailyLimit: Long, clock: TestClock? = null): Fixture {
        val requested = CombinedPolicyResolver.accept(ConversationCombinedSettings(), listOf("a"), mapOf("a" to "model"), "Answer the question", acceptedAtMillis = 1)
        val context = CombinedExecutionContext(requested, CombinedPolicyResolver.resolve(requested), "root-${java.util.UUID.randomUUID()}", profileUid = "a", persistBudget = false)
        val store = CombinedTurnBudgetStore.inMemory()
        val dao = MemoryDao()
        val logical = ModelInvocation("logical", "run", context.rootBudgetId, "provider", "model", "contributor", 5, 20, startedAt = clock?.wallMillis ?: System.currentTimeMillis(), costMicros = 25, currency = "USD")
        val spend = SpendBudgetSettings(perDayMicros = dailyLimit)
        val price = ModelPrice("model", 1_000_000, 1_000_000, "test quote", System.currentTimeMillis())
        val accounting = if (clock == null) CombinedInvocationAccounting(context, store, price, dao, logical, Int.MAX_VALUE, spend) else CombinedInvocationAccounting(context, store, price, dao, logical, Int.MAX_VALUE, spend, { clock.nanos }, { clock.wallMillis })
        return Fixture(context, store, dao, logical, spend, accounting)
    }

    private class TestClock(var nanos: Long = 7_000_000_000L, var wallMillis: Long = 1_000_000L) {
        fun advance(millis: Long) {
            nanos += millis * 1_000_000
            wallMillis += millis
        }
    }

    private fun receipt() = RequestAdmissionReceipt("contributor", "test", RuntimeFingerprint("connection", "route", "credential", "model", "model", "runtime", "template", "allocation"), "grants", 10, 20, 5, 1000, CapacityProvenance.DECLARED, TokenMeasurementKind.SERVING_TOKENIZER, true)

    private data class Fixture(val context: CombinedExecutionContext, val store: CombinedTurnBudgetStore, val dao: MemoryDao, val logical: ModelInvocation, val spend: SpendBudgetSettings, val accounting: CombinedInvocationAccounting)

    private class MemoryDao : InvocationDao {
        val rows = linkedMapOf<String, ModelInvocation>()
        override suspend fun save(invocation: ModelInvocation) {
            rows[invocation.id] = invocation
        }
        override suspend fun byId(id: String): ModelInvocation? = rows[id]
        override suspend fun byIds(ids: List<String>): List<ModelInvocation> = ids.mapNotNull(rows::get)
        override suspend fun forChat(chatId: Int): List<ModelInvocation> = rows.values.toList()
        override fun observeForChat(chatId: Int): Flow<List<ModelInvocation>> = flowOf(rows.values.toList())
        override fun recent(): Flow<List<ModelInvocation>> = flowOf(rows.values.toList())
        override fun statistics(): Flow<List<ModelInvocation>> = recent()
        override suspend fun committedTokens(turnKey: String): Long = rows.values.filter { it.turnKey == turnKey }.sumOf { it.inputTokens.toLong() + it.outputTokens }
        override suspend fun recover() = Unit
        override suspend fun clear() {
            rows.clear()
        }
        override suspend fun turnCost(turnKey: String, currency: String): Long = rows.values.filter { it.turnKey == turnKey && it.currency == currency }.sumOf { it.costMicros ?: 0 }
        override suspend fun dailyCost(start: Long, currency: String): Long = rows.values.filter { it.startedAt >= start && it.currency == currency }.sumOf { it.costMicros ?: 0 }
        override suspend fun forRootBudget(turnKey: String): List<ModelInvocation> = rows.values.filter { it.turnKey == turnKey }
        override suspend fun forRun(turnKey: String, runId: String): List<ModelInvocation> = forRootBudget(turnKey).filter { it.parentRunId == runId }
        override suspend fun sourceDeliveryForRun(turnKey: String, runId: String, limit: Int): List<String> =
            forRootBudget(turnKey).filter { it.parentRunId == runId }.sortedByDescending { it.startedAt }.mapNotNull { it.usageEvidenceJson }.filter { "\"github_source_delivery\":" in it }.take(limit)
        override suspend fun rootExecutionPolicy(turnKey: String): String? = forRootBudget(turnKey).firstNotNullOfOrNull { it.executionPolicyJson }
    }
}
