package dev.chungjungsoo.gptmobile.data.assist

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalAssistToolBinderTest {
    private val helper = PlatformV2(uid = "helper", name = "Helper", compatibleType = ClientType.LITERT_LM, model = "fixture")

    @Test fun automaticAllowanceNeverExpandsConfiguredBudgetOrReducesExplicitPlanning() {
        val policy = LocalAssistPolicy(maxAttempts = 8)
        assertEquals(
            listOf(0, 1, 2, 2, 4, 8, 8),
            IntelligenceEffort.orderedLevels.map { LocalAssistToolBinder.automaticAttemptLimit(policy, it, false) }
        )
        assertEquals(
            listOf(0, 1, 1, 1, 1, 1, 1),
            IntelligenceEffort.orderedLevels.map { LocalAssistToolBinder.automaticAttemptLimit(policy, it, true) }
        )
        assertEquals(3, LocalAssistToolBinder.automaticAttemptLimit(policy.copy(maxAttempts = 3), IntelligenceEffort.PRO, false))
        assertEquals(8, LocalAssistToolBinder.automaticAttemptLimit(policy, null, true))
        assertEquals(8, LocalAssistToolBinder.automaticAttemptLimit(policy.copy(perTurnQueryPlanning = true), IntelligenceEffort.INSTANT, true))
    }

    @Test fun livePowerConstraintOnlyNarrowsAcceptedAutomaticAllowanceAndStaysNarrowed() {
        val policy = LocalAssistPolicy(maxAttempts = 3)
        for (effort in IntelligenceEffort.entries) {
            var power = false
            val limit = LocalAssistToolBinder.liveAttemptCeiling(policy, effort, false) { power }
            val admitted = LocalAssistToolBinder.automaticAttemptLimit(policy, effort, false)
            assertEquals(admitted, limit())
            power = true
            assertEquals(minOf(admitted, 1), limit())
            power = false
            assertEquals(minOf(admitted, 1), limit())
            assertEquals(minOf(admitted, 1), LocalAssistToolBinder.liveAttemptCeiling(policy, effort, true) { false }())
        }
        assertEquals(3, LocalAssistToolBinder.liveAttemptCeiling(policy, null, true) { error("Legacy work must not read optional power") }())
        assertEquals(3, LocalAssistToolBinder.liveAttemptCeiling(policy.copy(perTurnQueryPlanning = true), IntelligenceEffort.PRO, true) { error("Explicit planning must not read optional power") }())
    }

    @Test fun instantSkipsOnlyAutomaticEnrichmentAndRetainsOriginalAuthorizedTool() = runTest {
        val source = AssistTestFixture.tool()
        val original = ResolvedAgentTool(source, null, "fixture", source.definition.name, source.definition.name, shareableReadOnly = true)
        val states = mutableListOf<AssistTaskState>()
        val bound = LocalAssistToolBinder.bind(
            tools = listOf(original),
            candidates = listOf(helper),
            enabled = true,
            policy = LocalAssistPolicy(shareDerivedEvidence = true, profileUid = helper.uid),
            goal = "goal",
            turnId = "instant",
            eligible = { error("Instant must not prepare the optional worker") },
            profileAllowed = { error("Instant must not resolve the optional worker") },
            generate = { _, _, _ -> error("Instant must not run optional inference") },
            notice = {},
            stillEnabled = { true },
            status = { states += it },
            automaticEffort = IntelligenceEffort.INSTANT
        )
        assertSame(original, bound.single())
        val expected = source.execute("source", JsonObject(emptyMap()))
        val actual = bound.single().tool.execute("source", JsonObject(emptyMap()))
        assertEquals(expected.content, actual.content)
        assertEquals(expected.isError, actual.isError)
        assertTrue(actual.assistMetadata.isEmpty())
        assertEquals(AssistExecution.SKIPPED, states.single().execution)
        assertEquals("OPTIONAL_EFFORT_ALLOWANCE", states.single().reason)
    }

    @Test fun routineRequestsSkipAutomaticEnrichmentAtEveryEffortWithoutChangingAcquisition() = runTest {
        val source = AssistTestFixture.tool()
        val original = ResolvedAgentTool(source, null, "fixture", source.definition.name, source.definition.name, shareableReadOnly = true)
        for (effort in IntelligenceEffort.entries) {
            for (goal in listOf("Hello!", "Rewrite: Thank you for your help.", "Translate into French: Hello.")) {
                val states = mutableListOf<AssistTaskState>()
                val bound = LocalAssistToolBinder.bind(
                    tools = listOf(original),
                    candidates = listOf(helper),
                    enabled = true,
                    policy = LocalAssistPolicy(shareDerivedEvidence = true, profileUid = helper.uid),
                    goal = goal,
                    turnId = "routine",
                    eligible = { error("Routine optional work must not prepare a worker") },
                    profileAllowed = { error("Routine optional work must not resolve a worker") },
                    generate = { _, _, _ -> error("Routine optional work must not generate") },
                    notice = {},
                    stillEnabled = { true },
                    status = { states += it },
                    automaticEffort = effort
                )
                assertSame(original, bound.single())
                val expected = source.execute("source", JsonObject(emptyMap()))
                val actual = bound.single().tool.execute("source", JsonObject(emptyMap()))
                assertEquals(expected, actual)
                assertEquals(AssistExecution.SKIPPED, states.single().execution)
                assertEquals(0, states.single().physicalAttempts)
                assertEquals(
                    if (effort == IntelligenceEffort.INSTANT) "OPTIONAL_EFFORT_ALLOWANCE" else "OPTIONAL_EFFORT_ROUTINE_REQUEST",
                    states.single().reason
                )
            }
        }
    }

    @Test fun routineClassificationDoesNotOverrideExplicitPlanningLegacyOrNonRoutineRequests() = runTest {
        suspend fun offered(goal: String, effort: IntelligenceEffort?, planning: Boolean): Pair<Int, List<ResolvedAgentTool>> {
            var resolved = 0
            val bound = LocalAssistToolBinder.bind(
                tools = emptyList(),
                candidates = listOf(helper),
                enabled = true,
                policy = LocalAssistPolicy(shareDerivedEvidence = true, profileUid = helper.uid, perTurnQueryPlanning = planning),
                goal = goal,
                turnId = "routine-exclusions",
                eligible = { error("Binding must not prepare a runtime") },
                profileAllowed = {
                    resolved++
                    true
                },
                generate = { _, _, _ -> error("Binding must not generate") },
                notice = {},
                stillEnabled = { true },
                allowPerTurnTool = true,
                automaticEffort = effort
            )
            return resolved to bound
        }
        assertEquals("local_assist_plan", offered("Hello!", IntelligenceEffort.INSTANT, true).second.single().modelToolName)
        assertEquals(1, offered("Hello!", null, false).first)
        for (effort in IntelligenceEffort.entries.filterNot { it == IntelligenceEffort.INSTANT }) {
            val nonRoutine = listOf(
                "Explain quantum mechanics",
                "Rewrite: Is this medication safe?",
                "Hello, what is the latest news?",
                "Rewrite the attached document: please",
                "Rewrite: Hello. Send it to my colleague.",
                "Translate into French: Hello\nBook a flight.",
                "Proofread: I am ready and publish the result.",
                "Rewrite: Hello. What is the population of France?"
            )
            for (goal in nonRoutine) {
                assertEquals(goal, 1, offered(goal, effort, false).first)
            }
        }
    }

    @Test fun elapsedOptionalWindowDoesNotStopAuthorizedAcquisitionOrStartHelper() = runTest {
        val source = AssistTestFixture.tool()
        val original = ResolvedAgentTool(source, null, "fixture", source.definition.name, source.definition.name, shareableReadOnly = true)
        val states = mutableListOf<AssistTaskState>()
        var now = 10_000_000_000L
        val bound = LocalAssistToolBinder.bind(
            tools = listOf(original),
            candidates = listOf(helper),
            enabled = true,
            policy = LocalAssistPolicy(shareDerivedEvidence = true, profileUid = helper.uid),
            goal = "goal",
            turnId = "elapsed-window",
            eligible = { error("Expired optional work must not prepare the runtime") },
            profileAllowed = { true },
            generate = { _, _, _ -> error("Expired optional work must not generate") },
            notice = {},
            stillEnabled = { true },
            status = { states += it },
            automaticEffort = IntelligenceEffort.FAST,
            monotonicNanos = { now }
        )
        now += IntelligenceEffort.FAST.targetSeconds.last * 1_000_000_000L
        val expected = source.execute("source", JsonObject(emptyMap()))
        val actual = bound.single().tool.execute("source", JsonObject(emptyMap()))
        assertEquals(expected.content, actual.content)
        assertEquals(expected.callId, actual.callId)
        assertEquals(expected.isError, actual.isError)
        assertTrue(actual.assistMetadata.isEmpty())
        assertEquals("OPTIONAL_EFFORT_WINDOW_EXPIRED", states.last().reason)
        assertEquals(AssistExecution.SKIPPED, states.last().execution)
        assertEquals(0, states.last().physicalAttempts)
    }

    @Test fun planningRequiresOptInRuntimeAndLiveProcessingPermission() = runTest {
        suspend fun offered(optIn: Boolean = true, permitted: Boolean = true, runtime: Boolean = true, toolsAllowed: Boolean = true, researchOwns: Boolean = false) = LocalAssistToolBinder.bind(
            tools = emptyList(), candidates = listOf(helper), enabled = true,
            policy = LocalAssistPolicy(shareDerivedEvidence = true, profileUid = helper.uid, perTurnQueryPlanning = optIn), goal = "goal", turnId = "turn",
            eligible = { true }, profileAllowed = { permitted }, generate = { _, _, _ -> error("Binding must not run inference") },
            notice = {}, stillEnabled = { true }, supportsPrimaryRuntime = runtime, allowPerTurnTool = toolsAllowed, workflowOwnsAssistance = researchOwns
        )
        assertTrue(offered(optIn = false).isEmpty())
        assertTrue(offered(permitted = false).isEmpty())
        assertTrue(offered(runtime = false).isEmpty())
        assertTrue(offered(toolsAllowed = false).isEmpty())
        assertTrue(offered(researchOwns = true).isEmpty())
        assertEquals("local_assist_plan", offered().single().modelToolName)
    }

    @Test fun planningUsesCurrentGoalAndReturnsValidatedProposalsWithoutSearching() = runTest {
        var calls = 0
        var admissions = 0
        val tools = LocalAssistToolBinder.bind(
            tools = emptyList(), candidates = listOf(helper), enabled = true,
            policy = LocalAssistPolicy(shareDerivedEvidence = true, profileUid = helper.uid, perTurnQueryPlanning = true), goal = "original complete goal", turnId = java.util.UUID.randomUUID().toString(),
            eligible = { true }, profileAllowed = { true }, generate = { _, prompt, _ ->
                assertTrue(prompt.contains("original complete goal"))
                calls++
                """{"queries":["safe proposal"]}"""
            }, notice = {}, stillEnabled = { true }, allowPerTurnTool = true,
            admitPerTurnTool = {
                admissions++
                it
            },
            automaticEffort = IntelligenceEffort.INSTANT,
            powerConstrained = true
        )
        val result = tools.single().tool.execute("plan", JsonObject(emptyMap()))
        assertEquals(1, admissions)
        assertEquals(1, calls)
        assertFalse(result.isError)
        assertEquals(1, result.assistMetadata.size)
        assertTrue(result.assistMetadata.single().containsKey("proposedQueries"))
        assertFalse(result.assistMetadata.single().containsKey("assistExtracts"))
    }
}
