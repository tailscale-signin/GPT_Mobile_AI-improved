package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.accounting.InvocationDao
import dev.chungjungsoo.gptmobile.data.accounting.InvocationReplayBudget
import dev.chungjungsoo.gptmobile.data.accounting.ModelInvocation
import dev.chungjungsoo.gptmobile.data.accounting.TokenAllowanceReached
import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubFinalizationReservationSessionTest {
    private var accepted: JsonObject? = contract()
    private val dao = MemoryDao()
    private var dispatched = 0
    private var counter = 0
    private val ceilings = mutableListOf<Int>()

    @Test fun cumulativeOptionalConsumptionLeavesActualVerificationAndDeliveryCapacity() = runBlocking {
        val optional = session("primary", input = 100, output = 200)
        repeat(2) { assertTrue(optional.streamRound(emptyList(), emptyList()).toList().last() is ProviderEvent.Completed) }
        assertEquals(600L, dao.committedTokens("turn"))
        val held = optional.streamRound(emptyList(), emptyList()).toList().single() as ProviderEvent.Failed
        assertEquals("GITHUB_FINALIZATION_RESERVE_REACHED", held.errorCode)
        assertEquals("PARTIAL", held.taskOutcome)
        assertEquals(JsonPrimitive(false), held.failureDetails?.get("dispatched"))
        assertEquals(2, dispatched)
        assertEquals(600L, dao.committedTokens("turn"))
        assertTrue(session("github-claim-extraction", 120, 80).streamRound(emptyList(), emptyList()).toList().last() is ProviderEvent.Completed)
        assertTrue(session("github-final-explanation", 100, 100).streamRound(emptyList(), emptyList()).toList().last() is ProviderEvent.Completed)
        assertEquals(1000L, dao.committedTokens("turn"))
        assertEquals(listOf(600, 600, 1000, 1000), ceilings)
        val beyondHardLimit = session("github-final-explanation", 1, 0).streamRound(emptyList(), emptyList()).toList().single() as ProviderEvent.Failed
        assertEquals("TOKEN_ALLOWANCE_REACHED", beyondHardLimit.errorCode)
        assertEquals(4, dispatched)
        assertEquals(1000L, dao.committedTokens("turn"))
    }

    @Test fun atomicLedgerRechecksConcurrentReservationsEvenIfPreflightSawOlderConsumption() = runBlocking {
        dao.save(invocation("other", 500, 100))
        val events = session("primary", 1, 0, observed = { 0L }).streamRound(emptyList(), emptyList()).toList()
        assertEquals("TOKEN_ALLOWANCE_REACHED", (events.single() as ProviderEvent.Failed).errorCode)
        assertEquals(0, dispatched)
        assertEquals(600L, dao.committedTokens("turn"))
        assertEquals(listOf(600), ceilings)
    }

    @Test fun contractInstalledAfterSessionConstructionStillProtectsCapacity() = runBlocking {
        accepted = null
        val optional = session("primary", 500, 200)
        accepted = contract()
        val failure = optional.streamRound(emptyList(), emptyList()).toList().single() as ProviderEvent.Failed
        assertEquals("GITHUB_FINALIZATION_RESERVE_REACHED", failure.errorCode)
        assertEquals(0, dispatched)
        assertTrue(ceilings.isEmpty())
    }

    @Test fun replayedToolArgumentsConsumeTheSameProtectedAllowance() = runBlocking {
        val exchange = AgentToolExchange(listOf(ProviderEvent.ToolCall("call", "github_read", buildJsonObject { put("query", "source".repeat(200)) })), emptyList())
        val events = session("primary", 100, 200).streamRound(emptyList(), listOf(exchange)).toList()
        assertEquals("GITHUB_FINALIZATION_RESERVE_REACHED", (events.single() as ProviderEvent.Failed).errorCode)
        assertEquals(0, dispatched)
        assertEquals(0L, dao.committedTokens("turn"))
    }

    @Test fun legacyAndUnlimitedContractsRetainTheirExistingAdmissionCeilings() = runBlocking {
        accepted = JsonObject(contract() - GitHubVerificationExecution.POLICY)
        assertTrue(session("primary", 500, 200).streamRound(emptyList(), emptyList()).toList().last() is ProviderEvent.Completed)
        assertEquals(listOf(1000), ceilings)
        accepted = contract()
        assertTrue(session("primary", 500, 200, total = Int.MAX_VALUE).streamRound(emptyList(), emptyList()).toList().last() is ProviderEvent.Completed)
        assertEquals(listOf(1000, Int.MAX_VALUE), ceilings)
        assertEquals(1400L, dao.committedTokens("turn"))
    }

    @Test fun reserveLargerThanHardLimitDoesNotDenyFinalizationOrRaiseTheHardLimit() = runBlocking {
        val failure = session("primary", 0, 1, total = 200).streamRound(emptyList(), emptyList()).toList().single() as ProviderEvent.Failed
        assertEquals("GITHUB_FINALIZATION_RESERVE_REACHED", failure.errorCode)
        assertTrue(session("github-final-explanation", 100, 100, total = 200).streamRound(emptyList(), emptyList()).toList().last() is ProviderEvent.Completed)
        assertEquals(200L, dao.committedTokens("turn"))
        assertFalse(session("github-claim-extraction", 1, 0, total = 200).streamRound(emptyList(), emptyList()).toList().any { it is ProviderEvent.Completed })
    }

    private fun session(role: String, input: Int, output: Int, total: Int = 1000, observed: suspend () -> Long = { dao.committedTokens("turn") }): AgentProviderSession {
        val idle = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = error("Only the metered session may dispatch")
        }
        return GitHubFinalizationReservationSession(idle, total, role, input, output, { accepted }, { 400 }, observed) { ceiling ->
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
                    ceilings += ceiling
                    val replay = InvocationReplayBudget.estimate(exchanges).toInt()
                    try {
                        // This is the production InvocationDao.reserve default body, not a replacement budget predicate.
                        dao.reserve(invocation("request-${counter++}", input + replay, output), ceiling)
                    } catch (_: TokenAllowanceReached) {
                        emit(ProviderEvent.Failed("Hard limit reached", errorCode = "TOKEN_ALLOWANCE_REACHED"))
                        return@flow
                    }
                    dispatched++
                    emit(ProviderEvent.Completed)
                }
            }
        }
    }

    private fun invocation(id: String, input: Int, output: Int) = ModelInvocation(id, "run", "turn", "OPENAI", "model", "test", input, output)

    private fun contract(): JsonObject = buildJsonObject {
        put(GitHubVerificationExecution.POLICY, requireNotNull(GitHubVerificationExecution.accepted(IntelligenceEffort.PRO, 40, JsonArray(emptyList()))))
    }

    private class MemoryDao : InvocationDao {
        private val rows = linkedMapOf<String, ModelInvocation>()
        override suspend fun save(invocation: ModelInvocation) {
            rows[invocation.id] = invocation
        }
        override suspend fun byId(id: String) = rows[id]
        override suspend fun committedTokens(turnKey: String) = rows.values.filter { it.turnKey == turnKey }.sumOf { it.inputTokens.toLong() + it.outputTokens }
        override suspend fun turnCost(turnKey: String, currency: String) = 0L
        override suspend fun dailyCost(start: Long, currency: String) = 0L
        override suspend fun forChat(chatId: Int): List<ModelInvocation> = error("Unused query")
        override fun observeForChat(chatId: Int): Flow<List<ModelInvocation>> = error("Unused query")
        override suspend fun byIds(ids: List<String>): List<ModelInvocation> = error("Unused query")
        override fun recent(): Flow<List<ModelInvocation>> = flowOf(rows.values.toList())
        override fun statistics(): Flow<List<ModelInvocation>> = error("Unused query")
        override suspend fun recover() = error("Unused query")
        override suspend fun clear() {
            rows.clear()
        }
        override suspend fun forRootBudget(turnKey: String): List<ModelInvocation> = error("Unused query")
        override suspend fun forRun(turnKey: String, runId: String): List<ModelInvocation> = error("Unused query")
        override suspend fun sourceDeliveryForRun(turnKey: String, runId: String, limit: Int): List<String> = error("Unused query")
        override suspend fun rootExecutionPolicy(turnKey: String): String? = error("Unused query")
    }
}
