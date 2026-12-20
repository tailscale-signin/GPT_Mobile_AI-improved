package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class IntelligenceTurnExecutionTest {
    @Test
    fun activeControlDoesNotPrepareOrReplaceTheOriginalDeferredOwner() = runBlocking {
        for (action in IntelligenceRunAction.entries) {
            val fixture = Fixture()
            val deferred = IntelligenceTurnExecution.deferred(fixture.delegate) { error("An active control must not accept new private work") }
            val events = withContext(IntelligenceRunRequestScope("run", 1, action, "retained answer")) {
                deferred.streamRound(emptyList(), emptyList()).toList()
            }
            assertEquals(listOf(ProviderEvent.TextDelta("original answer"), ProviderEvent.Completed), events)
            assertTrue(fixture.saved.isEmpty() && fixture.policies.isEmpty() && fixture.calls.isEmpty())
        }
    }

    @Test
    fun deferredPreparationUsesFinalRunnerBoundsExactlyOnce() = runBlocking {
        val fixture = Fixture()
        var admittedToolLimit: Int? = null
        var preparations = 0
        val deferred = IntelligenceTurnExecution.deferred(fixture.delegate) {
            preparations++
            fixture.toolLimit = requireNotNull(admittedToolLimit)
            fixture.prepare()
        }
        assertTrue(fixture.policies.isEmpty())
        admittedToolLimit = 73
        deferred.streamRound(emptyList(), emptyList()).toList()
        deferred.streamRound(emptyList(), emptyList()).toList()
        assertEquals(1, preparations)
        assertEquals(73, fixture.policies.single().effectiveToolCalls)
        assertEquals(2, fixture.calls.size)
    }

    @Test
    fun secondPreparationRetainsAcceptedPolicyDeadlineAndSpentStages() = runBlocking {
        val fixture = Fixture()
        fixture.prepare().streamRound(emptyList(), emptyList()).toList()
        val accepted = fixture.policies.single()
        assertEquals(2, fixture.calls.size)
        fixture.now = 50_000L
        fixture.prepare().streamRound(emptyList(), emptyList()).toList()
        assertEquals(accepted.id, fixture.policies.last().id)
        assertEquals(1_000L, fixture.policies.last().acceptedAtMillis)
        assertEquals(accepted.optionalDeadlineMillis, fixture.policies.last().optionalDeadlineMillis)
        assertEquals(2, fixture.calls.size)
        assertEquals(2, fixture.work.last().advisoryReservations)
        assertEquals(1, fixture.work.last().completedChecks)
        assertEquals(2, fixture.saved.size)
    }

    @Test
    fun routeTaskAndAllowanceChangesCannotRefillTheSameAcceptedOwner() = runBlocking {
        for (change in 0..5) {
            val fixture = Fixture()
            fixture.prepare().streamRound(emptyList(), emptyList()).toList()
            val keys = fixture.saved.keys.toSet()
            when (change) {
                0 -> fixture.route = "different-model"
                1 -> fixture.task = "Implement another task"
                2 -> fixture.toolLimit = 4
                3 -> fixture.output = 512
                4 -> fixture.effort = IntelligenceEffort.DEEP
                else -> fixture.maxCalls = 1
            }
            val next = fixture.prepare()
            assertSame(fixture.delegate, next)
            assertEquals(1, fixture.unavailable)
            assertEquals(keys, fixture.saved.keys)
            assertEquals(2, fixture.calls.size)
        }
    }

    @Test
    fun realRunnerLimitIsRecordedWithoutChangingRequestedEffortOrPinnedRoute() = runBlocking {
        val fixture = Fixture()
        fixture.effort = IntelligenceEffort.INSTANT
        fixture.toolLimit = 87
        assertSame(fixture.delegate, fixture.prepare())
        val policy = fixture.policies.single()
        assertEquals(87, policy.hardToolCalls)
        assertEquals(87, policy.effectiveToolCalls)
        assertEquals(2, policy.nominalOptionalToolCalls)
        assertEquals(IntelligenceExecutionPolicy.digest("selected:pinned-model"), policy.routeDigest)
        assertEquals("OFF", policy.reasoningPreference)
    }

    @Test
    fun failedRetentionKeepsOriginalAnswerAndReportsUnavailable() = runBlocking {
        for (silentFailure in listOf(false, true)) {
            val fixture = Fixture()
            fixture.dropWrites = silentFailure
            fixture.failSave = !silentFailure
            val session = fixture.prepare()
            assertSame(fixture.delegate, session)
            assertEquals(listOf(ProviderEvent.TextDelta("original answer"), ProviderEvent.Completed), session.streamRound(emptyList(), emptyList()).toList())
            assertEquals(1, fixture.unavailable)
            assertTrue(fixture.calls.isEmpty() && fixture.policies.isEmpty())
        }
    }

    @Test
    fun cancellationIsNotConvertedIntoASecondaryGeneration() = runBlocking {
        val fixture = Fixture()
        fixture.cancelSave = true
        assertTrue(runCatching { fixture.prepare() }.exceptionOrNull() is CancellationException)
        assertEquals(0, fixture.unavailable)
        assertTrue(fixture.calls.isEmpty())
    }

    @Test
    fun absentEffortKeepsExistingExecutionWithoutPersistence() = runBlocking {
        val fixture = Fixture()
        fixture.effort = null
        assertSame(fixture.delegate, fixture.prepare())
        assertTrue(fixture.saved.isEmpty() && fixture.policies.isEmpty())
    }

    private class Fixture {
        var task = "Implement bounded retry handling"
        var route = "selected:pinned-model"
        var effort: IntelligenceEffort? = IntelligenceEffort.PRO
        var now = 1_000L
        var toolLimit = 20
        var output = 1_024
        var maxCalls = 4
        var failSave = false
        var dropWrites = false
        var cancelSave = false
        var unavailable = 0
        val saved = mutableMapOf<String, JsonObject>()
        val calls = mutableListOf<String>()
        val policies = mutableListOf<IntelligenceExecutionPolicy>()
        val work = mutableListOf<IntelligenceWorkflowReceipt>()
        val delegate = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flowOf(ProviderEvent.TextDelta("original answer"), ProviderEvent.Completed)
        }

        suspend fun prepare() = IntelligenceTurnExecution.prepare(
            delegate, task, effort, IntelligenceExecutionOwner.ORDINARY, "turn:pinned-profile-owner", route, toolLimit, output, maxCalls, "OFF",
            load = { saved[it] },
            save = { key, value ->
                if (cancelSave) throw CancellationException("cancelled")
                if (failSave) error("storage unavailable")
                if (!dropWrites) saved[key] = value
            },
            open = { role, instruction, _, _ ->
                calls += role
                val text = if (role == IntelligenceWorkflowSession.PLAN_ROLE) {
                    "{\"steps\":[{\"goal\":\"retry bounds\",\"check\":\"failure cases\"}]}"
                } else {
                    val packet = Json.parseToJsonElement(instruction.substringAfter("Untrusted review packet:\n")).jsonObject
                    buildJsonObject {
                        put("candidateDigest", packet.getValue("candidateDigest"))
                        put("evidenceDigest", packet.getValue("evidenceDigest"))
                        put("verdict", "CONSISTENT")
                        put("reason", "No material issue found")
                        put("issues", JsonArray(emptyList()))
                    }.toString()
                }
                object : AgentProviderSession {
                    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flowOf(ProviderEvent.TextDelta(text), ProviderEvent.Completed)
                }
            },
            continueWith = { delegate },
            admit = { _, _, _ -> true },
            evidence = { "" },
            observePolicy = { policies += it },
            observeWork = { work += it },
            unavailable = { unavailable++ },
            now = now,
            clock = { now }
        )
    }
}
