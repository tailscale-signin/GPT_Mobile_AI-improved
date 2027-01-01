package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.network.SearchEvidenceSource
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
    fun ultraStartsOnlyAfterAdmissionAndOnlyWithAnAllowance() = runBlocking {
        for (effort in IntelligenceEffort.entries.take(6)) {
            for (limit in listOf(0, 4)) {
                for (failed in listOf(false, true)) {
                    val fixture = Fixture()
                    fixture.effort = effort
                    fixture.maxCalls = limit
                    fixture.failSave = failed
                    var opened = 0
                    fixture.prepare { primary ->
                        assertTrue(fixture.saved.isNotEmpty())
                        assertTrue("ULTRA_PARALLEL" in fixture.policies.single().limitReasons)
                        opened++
                        primary
                    }
                    assertEquals(if (effort == IntelligenceEffort.ULTRA && limit > 0 && !failed) 1 else 0, opened)
                }
            }
        }
    }

    @Test
    fun currentTurnCitationWarningsReachAllSixEffortsWithoutExtraReviewerCalls() = runBlocking {
        val passage = "The survey covered 80 participants."
        val url = "https://study.example/survey"
        val source = SearchEvidenceSource.capture("S1", url, passage, passage, "PAGE_EXCERPT", true, "[S1] $url $passage")
        for (effort in IntelligenceEffort.entries.take(6)) {
            for (correct in listOf(false, true)) {
                val fixture = Fixture()
                fixture.effort = effort
                fixture.maxCalls = effort.budget.advisoryCalls
                fixture.task = "Research the survey results"
                fixture.sources = listOf(source)
                fixture.draft = (if (correct) passage else passage.replace("80", "120")) + " [study]($url)"
                val events = fixture.prepare().streamRound(emptyList(), emptyList()).toList()
                val warnings = events.filterIsInstance<ProviderEvent.Notice>().filter { it.message == ClaimCitationCheck.NOTICE }
                assertEquals(effort.name, if (correct) 0 else 1, warnings.size)
                assertEquals(fixture.draft, events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
                assertEquals(ProviderEvent.Completed, events.last())
                assertTrue(fixture.calls.size <= fixture.maxCalls)
                if (effort == IntelligenceEffort.INSTANT) assertTrue(fixture.calls.isEmpty())
            }
        }
    }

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
        var draft = "original answer"
        var sources = emptyList<SearchEvidenceSource>()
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
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flowOf(ProviderEvent.TextDelta(draft), ProviderEvent.Completed)
        }

        suspend fun prepare(team: ((AgentProviderSession) -> AgentProviderSession)? = null) = IntelligenceTurnExecution.prepare(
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
            evidence = { sources.joinToString("\n") { it.renderedRecord } },
            citationSources = { sources },
            ultraTeam = team,
            observePolicy = { policies += it },
            observeWork = { work += it },
            unavailable = { unavailable++ },
            now = now,
            clock = { now }
        )
    }
}
