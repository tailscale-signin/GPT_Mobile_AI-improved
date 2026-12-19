package dev.chungjungsoo.gptmobile.data.assist

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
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

class AssistCoordinatorTest {
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun optionalWaitDetachesSlowProducerAndKeepsOriginalEvidence() = kotlinx.coroutines.test.runTest {
        val states = mutableListOf<AssistTaskState>()
        var generated = 0
        val assist = AssistCoordinator(
            "goal",
            { true },
            {
                generated++
                kotlinx.coroutines.delay(39_000)
                "[0]"
            },
            {},
            policy = LocalAssistPolicy(taskTimeoutSeconds = 60, optionalWaitSeconds = 1),
            turnId = java.util.UUID.randomUUID().toString(),
            status = { states += it }
        )
        val result = assist.bind(tool()).execute("slow", JsonObject(emptyMap()))
        assertEquals(1, generated)
        assertTrue(testScheduler.currentTime in 1L..1000L)
        assertEquals(ToolResultContent.Json(payload), result.content)
        assertTrue(result.assistMetadata.isEmpty())
        assertEquals(AssistExecution.TIMED_OUT, states.last().execution)
        assertEquals("OPTIONAL_WAIT_DEADLINE", states.last().reason)
        testScheduler.advanceUntilIdle()
    }

    private val records = JsonArray(
        (0..8).map { id ->
            buildJsonObject {
                put("id", id)
                put("mass", "12 kg")
                put("approval", "NOT approved")
                put("source", "https://example.org/$id")
                put("padding", "context ".repeat(90))
            }
        }
    )
    private val payload = buildJsonObject {
        put("results", records)
        put("notice", "Conflicting public observations; dates unconfirmed")
    }
    private fun tool() = object : AgentTool {
        override val definition = AgentToolDefinition("web_search", "Search", buildJsonObject {})
        override suspend fun execute(callId: String, arguments: JsonObject) = AgentToolResult(callId, ToolResultContent.Json(payload), false)
    }

    @Test
    fun selectedRecordsAreCopiedExactlyWithQualifications() = runBlocking {
        val assist = AssistCoordinator("Find evidence", { true }, { "[0,2]" }, {})
        val result = assist.bind(tool()).execute("call", buildJsonObject {})
        val data = result.assistMetadata.single()
        assertEquals(payload, (result.content as ToolResultContent.Json).value)
        assertEquals(JsonArray(listOf(records[0], records[2])), data["assistSelectedRecords"])
        assertEquals(payload["notice"], ((result.content as ToolResultContent.Json).value as JsonObject)["notice"])
        assertEquals(JsonPrimitive(true), data["assistSelection"])
        assertFalse(result.isError)
    }

    @Test
    fun invalidModelIndicesCannotInventEvidence() = runBlocking {
        val assist = AssistCoordinator("Find evidence", { true }, { "[999]" }, {})
        val result = assist.bind(tool()).execute("call", buildJsonObject {})
        assertEquals(payload, (result.content as ToolResultContent.Json).value)
    }

    @Test
    fun coldOrBusyWorkerIsBypassed() = runBlocking {
        var workerCalls = 0
        val assist = AssistCoordinator("Find evidence", { false }, {
            workerCalls++
            "[0]"
        }, {})
        assist.bind(tool()).execute("call", buildJsonObject {})
        assertEquals(0, workerCalls)
    }

    @Test fun combinedProfilesShareOnlySameAuthorityAndCurrentTurnResults() = runBlocking {
        var generated = 0
        val turn = java.util.UUID.randomUUID().toString()
        fun coordinator() = AssistCoordinator("same goal", { true }, {
            generated++
            "[0,2]"
        }, {}, turnId = turn)
        val first = coordinator().bind(tool(), "account-a").execute("first", buildJsonObject {})
        val second = coordinator().bind(tool(), "account-a").execute("second", buildJsonObject {})
        assertEquals(first.content, second.content)
        assertEquals("second", second.callId)
        assertEquals(1, generated)
        coordinator().bind(tool(), "account-b").execute("private", buildJsonObject {})
        assertEquals(2, generated)
    }

    @Test fun revocationDuringInferencePreservesOriginalContent() = runBlocking {
        var enabled = true
        val assist = AssistCoordinator("goal", { true }, {
            enabled = false
            "[0]"
        }, {}, stillEnabled = { enabled })
        val result = assist.bind(tool()).execute("call", buildJsonObject {})
        assertEquals(ToolResultContent.Json(payload), result.content)
    }

    @Test fun oneTurnSharesTheAttemptLimitAcrossCoordinators() = runBlocking {
        var generated = 0
        val turn = java.util.UUID.randomUUID().toString()
        repeat(3) { index ->
            val assist = AssistCoordinator("goal $index", { true }, {
                dev.chungjungsoo.gptmobile.data.context.PhysicalAttemptBoundary.dispatch()
                generated++
                "[0]"
            }, {}, policy = LocalAssistPolicy(maxAttempts = 1), turnId = turn)
            assist.bind(tool()).execute("call$index", buildJsonObject {})
        }
        assertEquals(1, generated)
    }

    @Test fun rejectedPreparationDoesNotSpendPhysicalAllowance() = runBlocking {
        val states = mutableListOf<AssistTaskState>()
        var preparations = 0
        var dispatched = 0
        val assist = AssistCoordinator("goal", { true }, {
            preparations++
            if (preparations == 1) error("admission rejected before dispatch")
            dev.chungjungsoo.gptmobile.data.context.PhysicalAttemptBoundary.dispatch()
            dispatched++
            "[0]"
        }, {}, policy = LocalAssistPolicy(maxAttempts = 1), status = { states += it })
        val wrapped = assist.bind(tool())
        wrapped.execute("rejected", JsonObject(emptyMap()))
        assertEquals(0, states.last().physicalAttempts)
        wrapped.execute("admitted", JsonObject(emptyMap()))
        wrapped.execute("exhausted", JsonObject(emptyMap()))
        assertEquals(1, dispatched)
        assertEquals(1, states.last().physicalAttempts)
        assertEquals("PHYSICAL_ATTEMPT_ALLOWANCE", states.last().reason)
    }

    @Test fun permissionsAreCheckedAfterQueueAndBeforeCharging() = runBlocking {
        var enabled = true
        val states = mutableListOf<AssistTaskState>()
        var dispatched = false
        val assist = AssistCoordinator("goal", { true }, {
            enabled = false
            dev.chungjungsoo.gptmobile.data.context.PhysicalAttemptBoundary.dispatch()
            dispatched = true
            "[0]"
        }, {}, stillEnabled = { enabled }, status = { states += it })
        assist.bind(tool()).execute("call", JsonObject(emptyMap()))
        assertFalse(dispatched)
        assertEquals(0, states.last().physicalAttempts)
        assertEquals("PERMISSION_OR_RUNTIME_CHANGED", states.last().reason)
    }

    @Test fun expiryAfterQueueBeforePhysicalDispatchDoesNotChargeOrLoseSource() = runBlocking {
        var open = true
        val states = mutableListOf<AssistTaskState>()
        var dispatched = false
        val assist = AssistCoordinator(
            "goal",
            { true },
            {
                open = false
                dev.chungjungsoo.gptmobile.data.context.PhysicalAttemptBoundary.dispatch()
                dispatched = true
                "[0]"
            },
            {},
            status = { states += it },
            optionalAdmissionOpen = { open }
        )
        val result = assist.bind(tool()).execute("call", JsonObject(emptyMap()))
        assertFalse(dispatched)
        assertEquals(ToolResultContent.Json(payload), result.content)
        assertTrue(result.assistMetadata.isEmpty())
        assertEquals(0, states.last().physicalAttempts)
        assertEquals("OPTIONAL_EFFORT_WINDOW_EXPIRED", states.last().reason)
    }

    @Test fun liveOptionalPowerCeilingPreservesAlreadyDispatchedEvidenceAndStopsFurtherWork() = runBlocking {
        var cap = 4
        var dispatched = 0
        val states = mutableListOf<AssistTaskState>()
        val assist = AssistCoordinator(
            "goal",
            { true },
            {
                dev.chungjungsoo.gptmobile.data.context.PhysicalAttemptBoundary.dispatch()
                dispatched++
                cap = 1
                "[0]"
            },
            {},
            policy = LocalAssistPolicy(maxAttempts = 4),
            status = { states += it },
            optionalAttemptCeiling = { cap }
        )
        val wrapped = assist.bind(tool())
        val first = wrapped.execute("first", JsonObject(emptyMap()))
        assertTrue(first.assistMetadata.isNotEmpty())
        assertEquals(ToolResultContent.Json(payload), first.content)
        val second = wrapped.execute("second", JsonObject(emptyMap()))
        assertEquals(ToolResultContent.Json(payload), second.content)
        assertTrue(second.assistMetadata.isEmpty())
        assertEquals(1, dispatched)
        assertEquals(1, states.last().physicalAttempts)
        assertEquals("PHYSICAL_ATTEMPT_ALLOWANCE", states.last().reason)
    }

    @Test fun liveOptionalCeilingIsRecheckedAtPhysicalDispatchAndCannotExpandHardLimit() = runBlocking {
        var cap = 4
        var prepared = 0
        var dispatched = 0
        val states = mutableListOf<AssistTaskState>()
        val assist = AssistCoordinator(
            "goal",
            { true },
            {
                prepared++
                if (prepared == 2) cap = 1
                dev.chungjungsoo.gptmobile.data.context.PhysicalAttemptBoundary.dispatch()
                dispatched++
                "[0]"
            },
            {},
            policy = LocalAssistPolicy(maxAttempts = 2),
            status = { states += it },
            optionalAttemptCeiling = { cap }
        )
        val wrapped = assist.bind(tool())
        wrapped.execute("first", JsonObject(emptyMap()))
        val second = wrapped.execute("second", JsonObject(emptyMap()))
        assertEquals(2, prepared)
        assertEquals(1, dispatched)
        assertEquals(ToolResultContent.Json(payload), second.content)
        assertTrue(second.assistMetadata.isEmpty())
        assertEquals(1, states.last().physicalAttempts)
        assertEquals("PHYSICAL_ATTEMPT_ALLOWANCE", states.last().reason)
        cap = Int.MAX_VALUE
        wrapped.execute("third", JsonObject(emptyMap()))
        wrapped.execute("fourth", JsonObject(emptyMap()))
        assertEquals(2, dispatched)
        assertEquals(3, prepared)
    }

    @Test
    fun readinessSuspensionCannotStartOptionalPlanningAfterAdmissionCloses() = runBlocking {
        for (reason in listOf("PERMISSION_REVOKED", "OPTIONAL_EFFORT_WINDOW_EXPIRED", "PHYSICAL_ATTEMPT_ALLOWANCE")) {
            var enabled = true
            var open = true
            var cap = 4
            var contextReads = 0
            var generated = 0
            val states = mutableListOf<AssistTaskState>()
            val assist = AssistCoordinator(
                "goal",
                {
                    when (reason) {
                        "PERMISSION_REVOKED" -> enabled = false
                        "OPTIONAL_EFFORT_WINDOW_EXPIRED" -> open = false
                        else -> cap = 0
                    }
                    true
                },
                {
                    generated++
                    "[0]"
                },
                {},
                policy = LocalAssistPolicy(maxAttempts = 4),
                stillEnabled = { enabled },
                contextTokens = {
                    contextReads++
                    2048
                },
                status = { states += it },
                optionalAdmissionOpen = { open },
                optionalAttemptCeiling = { cap }
            )
            val result = assist.bind(tool()).execute("prepared", JsonObject(emptyMap()))
            assertEquals(ToolResultContent.Json(payload), result.content)
            assertTrue(result.assistMetadata.isEmpty())
            assertEquals(0, contextReads)
            assertEquals(0, generated)
            assertEquals(0, states.last().physicalAttempts)
            assertEquals(AssistExecution.SKIPPED, states.last().execution)
            assertEquals(reason, states.last().reason)
        }
    }

    @Test fun admittedPhysicalAttemptMayFinishWithoutArtificialDelayOrDiscard() = runBlocking {
        var open = true
        val assist = AssistCoordinator(
            "goal",
            { true },
            {
                dev.chungjungsoo.gptmobile.data.context.PhysicalAttemptBoundary.dispatch()
                open = false
                "[0]"
            },
            {},
            optionalAdmissionOpen = { open }
        )
        val result = assist.bind(tool()).execute("call", JsonObject(emptyMap()))
        assertEquals(ToolResultContent.Json(payload), result.content)
        assertTrue(result.assistMetadata.isNotEmpty())
    }

    @Test
    fun exhaustedOptionalChunkTraversalRetainsAcceptedEvidenceAndExactSkippedIds() = runBlocking {
        for (expireWindow in listOf(false, true)) {
            var open = true
            var cap = 4
            var dispatched = 0
            val states = mutableListOf<AssistTaskState>()
            val assist = AssistCoordinator(
                "goal",
                { true },
                {
                    dev.chungjungsoo.gptmobile.data.context.PhysicalAttemptBoundary.dispatch()
                    dispatched++
                    if (expireWindow) open = false else cap = 1
                    "[0]"
                },
                {},
                policy = LocalAssistPolicy(maxAttempts = 4),
                contextTokens = { 2048 },
                status = { states += it },
                optionalAdmissionOpen = { open },
                optionalAttemptCeiling = { cap }
            )
            val result = assist.bind(tool()).execute("chunked", JsonObject(emptyMap()))
            val reason = if (expireWindow) "OPTIONAL_EFFORT_WINDOW_EXPIRED" else "PHYSICAL_ATTEMPT_ALLOWANCE"
            val skipped = states.filter { it.taskType == "SELECT_RECORDS" && it.reason == reason }
            assertEquals(1, dispatched)
            assertEquals(ToolResultContent.Json(payload), result.content)
            assertEquals(JsonArray(listOf(records[0])), result.assistMetadata.single()["assistSelectedRecords"])
            assertEquals(1, skipped.size)
            assertEquals((1..8).map { "record:$it" }, skipped.single().unprocessedSpanIds)
            assertTrue(skipped.single().examinedSpanIds.isEmpty())
            assertEquals(1, skipped.single().physicalAttempts)
        }
    }

    @Test
    fun exhaustedRecordsDoNotPlanLaterOptionalPhasesOrLoseValidatedEvidence() = runBlocking {
        for (expireWindow in listOf(false, true)) {
            var open = true
            var cap = 4
            var contextReads = 0
            var dispatched = 0
            val states = mutableListOf<AssistTaskState>()
            val assist = AssistCoordinator(
                "goal",
                { true },
                {
                    dev.chungjungsoo.gptmobile.data.context.PhysicalAttemptBoundary.dispatch()
                    dispatched++
                    if (expireWindow) open = false else cap = 1
                    "[0]"
                },
                {},
                policy = LocalAssistPolicy(maxAttempts = 4, summarizeRetrievedText = true, proposeQueries = true),
                contextTokens = {
                    contextReads++
                    2048
                },
                status = { states += it },
                optionalAdmissionOpen = { open },
                optionalAttemptCeiling = { cap }
            )
            val result = assist.bind(tool()).execute("phases", JsonObject(emptyMap()))
            val reason = if (expireWindow) "OPTIONAL_EFFORT_WINDOW_EXPIRED" else "PHYSICAL_ATTEMPT_ALLOWANCE"
            val later = states.filter { it.taskType in setOf("SELECT_PASSAGES", "QUERY_PLAN") }
            assertEquals(1, contextReads)
            assertEquals(1, dispatched)
            assertEquals(ToolResultContent.Json(payload), result.content)
            assertEquals(JsonArray(listOf(records[0])), result.assistMetadata.single()["assistSelectedRecords"])
            assertEquals(listOf("SELECT_PASSAGES", "QUERY_PLAN"), later.map { it.taskType })
            for (state in later) {
                assertEquals(AssistExecution.SKIPPED, state.execution)
                assertEquals(reason, state.reason)
                assertEquals(1, state.physicalAttempts)
                assertTrue(state.examinedSpanIds.isEmpty())
                assertTrue(state.unprocessedSpanIds.isEmpty())
            }
        }
    }

    @Test fun explicitProbeUsesProductionSelectionAndKeepsSyntheticOriginals() = runBlocking {
        val probe = AssistTestFixture.tool()
        val original = probe.execute("probe", JsonObject(emptyMap()))
        val assist = AssistCoordinator("water bottles", { true }, { "[0,2,4]" }, {})
        val selected = assist.bind(probe).execute("probe", JsonObject(emptyMap()))
        assertEquals(original.content, selected.content)
        val payload = selected.assistMetadata.single()
        assertEquals(JsonPrimitive(true), payload["assistSelection"])
        assertEquals(3, (payload["assistSelectedRecords"] as JsonArray).size)
    }

    @Test fun cachedSelectionCannotSurviveRuntimeReadinessRevocation() = runBlocking {
        var ready = true
        val assist = AssistCoordinator("goal", { ready }, { "[0]" }, {}, turnId = java.util.UUID.randomUUID().toString())
        val wrapped = assist.bind(tool(), "same-authority")
        wrapped.execute("first", JsonObject(emptyMap()))
        ready = false
        assertEquals(ToolResultContent.Json(payload), wrapped.execute("second", JsonObject(emptyMap())).content)
    }

    @Test
    fun progressPublicationCannotStartReadinessAfterOptionalWindowCloses() = runBlocking {
        var open = true
        var readinessCalls = 0
        var generationCalls = 0
        val states = mutableListOf<AssistTaskState>()
        val assist = AssistCoordinator(
            "goal",
            {
                readinessCalls++
                true
            },
            {
                generationCalls++
                "[0]"
            },
            {},
            status = {
                states += it
                if (it.reason == "CHECKING_RUNTIME_READINESS") open = false
            },
            optionalAdmissionOpen = { open }
        )
        val result = assist.bind(tool()).execute("expired", JsonObject(emptyMap()))
        assertEquals(ToolResultContent.Json(payload), result.content)
        assertTrue(result.assistMetadata.isEmpty())
        assertEquals(0, readinessCalls)
        assertEquals(0, generationCalls)
        assertEquals(0, states.last().physicalAttempts)
        assertEquals("OPTIONAL_EFFORT_WINDOW_EXPIRED", states.last().reason)
    }

    @Test
    fun expiredSharedSubscriptionDoesNotCreateOrJoinOptionalProducer() = runBlocking {
        var open = true
        var expireAtSubscription = true
        var fingerprints = 0
        var readinessCalls = 0
        var generationCalls = 0
        val states = mutableListOf<AssistTaskState>()
        val assist = AssistCoordinator(
            "goal",
            {
                readinessCalls++
                true
            },
            {
                dev.chungjungsoo.gptmobile.data.context.PhysicalAttemptBoundary.dispatch()
                generationCalls++
                "[0]"
            },
            {},
            turnId = java.util.UUID.randomUUID().toString(),
            runtimeFingerprint = {
                fingerprints++
                "stable-runtime"
            },
            status = {
                states += it
                if (expireAtSubscription && it.reason == "SHARED_PRODUCER_SUBSCRIBED") open = false
            },
            optionalAdmissionOpen = { open }
        )
        val wrapped = assist.bind(tool(), "same-authority")
        val expired = wrapped.execute("expired", JsonObject(emptyMap()))
        assertEquals(ToolResultContent.Json(payload), expired.content)
        assertTrue(expired.assistMetadata.isEmpty())
        assertEquals(1, fingerprints)
        assertEquals(0, readinessCalls)
        assertEquals(0, generationCalls)
        assertEquals(2, states.size)
        assertEquals(states.first().subscriberId, states.last().subscriberId)
        assertEquals(AssistExecution.SKIPPED, states.last().execution)
        assertEquals("OPTIONAL_EFFORT_WINDOW_EXPIRED", states.last().reason)
        assertEquals(0, states.last().physicalAttempts)

        open = true
        expireAtSubscription = false
        val admitted = wrapped.execute("admitted", JsonObject(emptyMap()))
        assertEquals(ToolResultContent.Json(payload), admitted.content)
        assertTrue(admitted.assistMetadata.isNotEmpty())
        assertEquals(1, generationCalls)
    }

    @Test
    fun cacheReadinessCannotPublishOptionalReuseAfterWindowCloses() = runBlocking {
        var open = true
        var expireDuringReadiness = false
        var readinessCalls = 0
        var generationCalls = 0
        val states = mutableListOf<AssistTaskState>()
        val assist = AssistCoordinator(
            "goal",
            {
                readinessCalls++
                if (expireDuringReadiness) open = false
                true
            },
            {
                dev.chungjungsoo.gptmobile.data.context.PhysicalAttemptBoundary.dispatch()
                generationCalls++
                "[0]"
            },
            {},
            turnId = java.util.UUID.randomUUID().toString(),
            status = { states += it },
            optionalAdmissionOpen = { open }
        )
        val wrapped = assist.bind(tool(), "same-authority")
        val first = wrapped.execute("first", JsonObject(emptyMap()))
        assertTrue(first.assistMetadata.isNotEmpty())
        val cached = wrapped.execute("cached", JsonObject(emptyMap()))
        assertEquals(first.assistMetadata, cached.assistMetadata)
        assertEquals(1, generationCalls)
        val before = readinessCalls
        states.clear()
        expireDuringReadiness = true
        val expired = wrapped.execute("expired", JsonObject(emptyMap()))
        assertEquals(ToolResultContent.Json(payload), expired.content)
        assertTrue(expired.assistMetadata.isEmpty())
        assertEquals(before + 1, readinessCalls)
        assertEquals(1, generationCalls)
        assertFalse(states.any { it.reason == "SHARED_ARTIFACT_REUSED" })
        assertTrue(states.any { it.reason == "OPTIONAL_EFFORT_WINDOW_EXPIRED" })
    }
}
