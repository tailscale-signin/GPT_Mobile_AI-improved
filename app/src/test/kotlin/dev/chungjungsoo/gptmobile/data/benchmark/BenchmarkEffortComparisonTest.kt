package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPreference
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.context.ReasoningPreferenceOrigin
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkEffortComparisonTest {
    private val profile = PlatformV2(name = "Selected", uid = "profile", model = "unchanged", token = "credential", maxTokens = 777, reasoning = false)
    private val preference = ProfileReasoningPreference(ReasoningMode.AUTO, ReasoningPreferenceOrigin.USER)
    private val cases = listOf(BenchmarkCase("one", "One", "task", "Return ONE", "ONE"))
    private fun batch(preference: ProfileReasoningPreference = this.preference, startAt: Int = 0, cases: List<BenchmarkCase> = this.cases): BenchmarkBatch {
        var serial = 0
        return benchmarkEffortComparisonBatch(profile, preference, "environment", cases, 100L, id = "comparison", startAt = startAt) { "run-${serial++}" }
    }

    @Test fun fiveRunsShareOneFrozenProfileCorpusPermissionAndOutputCeiling() {
        val originalCases = cases.toMutableList()
        val batch = batch(cases = originalCases)
        originalCases.clear()
        assertEquals(5, batch.items.size)
        assertEquals(IntelligenceEffort.entries, batch.items.map { it.effortTrial?.effort })
        assertEquals(5, batch.items.map { it.runId }.distinct().size)
        assertEquals(5, batch.items.map { it.configKey }.distinct().size)
        assertEquals(1, batch.items.map { it.effortTrial?.profileKey }.distinct().size)
        assertEquals(1, batch.items.map { it.effortTrial?.fixtureDigest }.distinct().size)
        assertEquals(cases, batch.caseManifest)
        for (item in batch.items) {
            assertNull(item.profile.token)
            assertEquals(profile.copy(token = null), item.profile)
            assertEquals(777, item.profile.maxTokens)
            assertEquals(preference, item.effortTrial?.profileReasoningPreference)
        }
        assertEquals("credential", profile.token)
        assertFalse(profile.reasoning)
        assertEquals(listOf(IntelligenceEffort.DEEP, IntelligenceEffort.PRO, IntelligenceEffort.INSTANT, IntelligenceEffort.FAST, IntelligenceEffort.BALANCED), batch(startAt = 3).items.map { it.effortTrial?.effort })
    }

    @Test fun preferenceAndTaskChangesCannotJoinAnExistingInputCohort() {
        val first = batch().items.first().effortTrial!!
        val disabled = batch(preference.copy(mode = ReasoningMode.OFF)).items.first().effortTrial!!
        val changed = batch(cases = listOf(cases.single().copy(prompt = "Return TWO", expected = "TWO"))).items.first().effortTrial!!
        assertNotEquals(first.profileKey, disabled.profileKey)
        assertEquals(first.fixtureDigest, disabled.fixtureDigest)
        assertNotEquals(first.fixtureDigest, changed.fixtureDigest)
    }

    @Test fun frozenTrialSurvivesSerializationAndPreservesRequestConstraints() {
        val batch = batch(preference.copy(mode = ReasoningMode.OFF))
        assertEquals(batch, Json.decodeFromString(BenchmarkBatch.serializer(), Json.encodeToString(BenchmarkBatch.serializer(), batch)))
        val original = BenchmarkRequestContext(
            executionPolicy = BenchmarkExecutionPolicy.INTELLIGENT_EXECUTION_V1,
            responseSchemaJson = "{\"type\":\"object\"}",
            requestDeadlineMs = 12000,
            readinessProbe = true,
            plannedRequestCategories = setOf("task"),
            outputBudgetPolicy = "fixed"
        )
        val bound = original.withEffortTrial(batch.items.last().effortTrial)
        assertEquals(IntelligenceEffort.PRO, bound.intelligenceEffort)
        assertEquals(ReasoningMode.OFF, bound.profileReasoningPreference?.mode)
        assertEquals(original.responseSchemaJson, bound.responseSchemaJson)
        assertEquals(original.requestDeadlineMs, bound.requestDeadlineMs)
        assertEquals(original.readinessProbe, bound.readinessProbe)
        assertEquals(original.outputBudgetPolicy, bound.outputBudgetPolicy)
        assertEquals(original.plannedRequestCategories, bound.plannedRequestCategories)
        assertNull(original.intelligenceEffort)
        assertSame(original, original.withEffortTrial(null))
    }

    @Test fun completedFiveLevelSummaryRequiresMatchingInputsAndIndependentPhysicalWork() {
        val projected = batch().items.map { item ->
            val trial = requireNotNull(item.effortTrial)
            BenchmarkEffortRunProjection(
                item.runId, profile.uid, trial, "same-inputs", true, setOf(item.runId), listOf("route"), listOf("model"), "uncached",
                BenchmarkEffortObservation(item.runId, trial.effort, true, 1, 1, 1, 0, 0, 1000, 2, null, null, null, null, emptyList(), listOf("Cost is unknown."))
            )
        }
        val complete = benchmarkEffortComparisonsFromProjections(projected + projected.first()).single()
        assertTrue(complete.matchedInputs)
        assertTrue(complete.allFiveLevelsComplete)
        assertEquals(5, complete.observations.size)
        assertEquals(List(5) { 2 }, complete.observations.map { it.physicalRequests })
        assertTrue(complete.observations.all { it.estimatedCostMicros == null })
        val shared = projected.dropLast(1) + projected.last().copy(physicalOwners = projected.first().physicalOwners)
        assertFalse(benchmarkEffortComparisonsFromProjections(shared).single().allFiveLevelsComplete)
        val changed = projected.dropLast(1) + projected.last().copy(inputIdentity = "changed-input")
        assertFalse(benchmarkEffortComparisonsFromProjections(changed).single().matchedInputs)
        val corpus = projected.dropLast(1) + projected.last().copy(corpusMatches = false)
        assertFalse(benchmarkEffortComparisonsFromProjections(corpus).single().matchedInputs)
        assertFalse(benchmarkEffortComparisonsFromProjections(projected.dropLast(1)).single().allFiveLevelsComplete)
        val routed = projected.dropLast(1) + projected.last().copy(observedRoutes = listOf("other"), cacheRegime = "unknown")
        assertTrue(benchmarkEffortComparisonsFromProjections(routed).single().limitations.any { "routes changed" in it })
        assertTrue(benchmarkEffortComparisonsFromProjections(routed).single().limitations.any { "cache conditions changed" in it })
    }

    @Test fun incompleteExecutionAndUnknownCostsRemainVisibleWithoutInflatedQuality() {
        val manifest = cases + cases.single().copy(id = "two") + cases.single().copy(id = "three")
        val trial = batch(cases = manifest).items.first().effortTrial!!
        val run = BenchmarkRun(
            "run", profile.uid, profile.name, "OPENAI", profile.model, "config", false, BenchmarkMode.STANDARD, 100,
            caseManifest = manifest, effortTrial = trial,
            samples = listOf(
                BenchmarkSample("one", "One", "task", BenchmarkOutcome.PASSED, requestDispatched = true, terminalReceived = true, physicalRequestIds = listOf("request-one")),
                BenchmarkSample("two", "Two", "task", BenchmarkOutcome.ERROR, requestDispatched = true, terminalReceived = true, physicalRequestIds = listOf("request-two")),
                BenchmarkSample("three", "Three", "task", BenchmarkOutcome.SKIPPED, requestDispatched = false, dispositionOnly = true)
            )
        )
        val metrics = BenchmarkTaskEfficiency(2, 1, 1, 0, 1, null, null, null, null, null, null, 0, 2, emptyMap(), true, allInElapsedMs = 9000, allInPhysicalRequests = 4)
        val result = requireNotNull(benchmarkEffortRunProjection(run, metrics)).observation
        assertEquals(3, result.planned)
        assertEquals(2, result.executed)
        assertEquals(1, result.passed)
        assertEquals(1, result.failed)
        assertEquals(1, result.unattempted)
        assertEquals(4, result.physicalRequests)
        assertEquals(9000L, result.allInElapsedMs)
        assertNull(result.estimatedCostMicros)
        assertTrue(result.limitations.any { "no confirmed execution" in it })
        assertTrue(result.limitations.any { "not recorded on every" in it })
    }
}
