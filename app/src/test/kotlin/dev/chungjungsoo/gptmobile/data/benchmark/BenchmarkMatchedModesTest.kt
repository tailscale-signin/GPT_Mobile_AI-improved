package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.context.ToolExecutionMode
import dev.chungjungsoo.gptmobile.data.network.ProviderServingRouteEvidence
import dev.chungjungsoo.gptmobile.data.network.ProviderServingRouteStatus
import dev.chungjungsoo.gptmobile.data.network.ReasoningDecisionEvidence
import dev.chungjungsoo.gptmobile.data.network.ReasoningDecisionReason
import dev.chungjungsoo.gptmobile.data.network.ResolvedReasoningPolicy
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkMatchedModesTest {
    private val native = BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1
    private val assisted = BenchmarkExecutionPolicy.INTELLIGENT_EXECUTION_V1
    private fun trial(policy: BenchmarkExecutionPolicy, index: Int): BenchmarkModeTrial {
        val id = "${policy.name}-$index"
        return BenchmarkModeTrial(id, "same-fixture", policy, "same-serving-conditions", setOf("request" to id), 100L * index, 2)
    }

    @Test fun matchedRepeatsReportMedianAndP95OnlyFromIndependentObservations() {
        val both = listOf(native, assisted).flatMap { mode -> (1..3).map { trial(mode, it) } }
        val summary = benchmarkMatchedModes(both).single().jsonObject
        val strata = summary.getValue("strata").jsonArray.single().jsonObject
        for (mode in listOf(native, assisted)) {
            val row = strata.getValue(mode.name).jsonObject
            assertEquals(JsonPrimitive(200.0), row["medianMs"])
            assertEquals(JsonPrimitive(300.0), row["p95Ms"])
        }
        val shared = both.last().copy(physicalOwners = both.first().physicalOwners)
        val disputed = benchmarkMatchedModes(both.dropLast(1) + shared).single().jsonObject
        assertEquals(2, disputed.getValue("excludedRuns").jsonArray.size)
        assertEquals(JsonNull, disputed.getValue("strata").jsonArray.single().jsonObject.getValue(native.name).jsonObject["medianMs"])
    }

    @Test fun missingRoutesDuplicateRunsAndDifferentFixturesCannotEstablishComparability() {
        val a = trial(native, 1)
        val b = trial(assisted, 1)
        assertTrue(benchmarkMatchedModes(listOf(a, b.copy(population = "other"))).isEmpty())
        for (values in listOf(listOf(a, b.copy(observedConditions = null)), listOf(a, b.copy(observedConditions = "other")), listOf(a, a.copy(allInMs = 999), b))) {
            val result = benchmarkMatchedModes(values).single().jsonObject
            assertTrue(result.getValue("strata").jsonArray.isEmpty())
        }
    }

    @Test fun equalExportCopiesDoNotIncreaseIndependentRepeatsAndFailedTrialsRemainVisible() {
        val a = trial(native, 1).copy(strictPassed = 1, strictTotal = 2)
        val b = trial(assisted, 1).copy(strictPassed = 2, strictTotal = 2)
        val summary = benchmarkMatchedModes(listOf(a, a, b)).single().jsonObject
        assertEquals(JsonPrimitive(2), summary["eligibleRuns"])
        assertEquals(JsonNull, summary.getValue("strata").jsonArray.single().jsonObject.getValue(native.name).jsonObject["medianMs"])
        assertEquals(JsonPrimitive(1), summary.getValue("allEnrolledOutcomes").jsonObject.getValue(native.name).jsonObject["strictFailed"])
        val blocked = benchmarkMatchedModes(listOf(a, b.copy(enrollmentIssues = setOf("FULL_QUALIFICATION_REQUIRED")))).single().jsonObject
        assertTrue(blocked.getValue("exclusionReasons").toString().contains("FULL_QUALIFICATION_REQUIRED"))
    }

    @Test fun currentSuiteCanEnrollButRubricChangesRemainSeparatePopulations() {
        val run = BenchmarkRun(
            "run", "profile", "Profile", "OPENAI", "model", "config", false, BenchmarkMode.STANDARD, 0,
            suiteVersion = BenchmarkSuiteRegistry.VERSION, executionPolicy = native, matchedProfileKey = "profile-binding", fixtureManifestHash = "manifest", fixtureRotationSeed = 42
        )
        val effort = BenchmarkTaskEfficiency(0, 0, 0, 0, 0, null, null, null, null, null, null, 0, 0, emptyMap(), true)
        val current = benchmarkModeTrial(run, effort)
        assertNotNull(current)
        assertNotEquals(current?.population, benchmarkModeTrial(run.copy(suiteVersion = 17), effort)?.population)
        assertNotEquals(current?.population, benchmarkModeTrial(run.copy(scoringVersion = run.scoringVersion + 1), effort)?.population)
        assertTrue(current!!.enrollmentIssues.contains("SOURCE_OR_INSTALLED_ARTIFACT_UNKNOWN"))
    }

    private fun reasoningRun(enabled: Boolean, observedRoute: Boolean = true): BenchmarkRun {
        val id = if (enabled) "enabled" else "off"
        val invocation = benchmarkHash("invocation-$id")
        val response = benchmarkHash("response-$id")
        val profile = BenchmarkProfileSettings("model", 0f, 1f, null, 64, enabled, true, "system", true, null, "options")
        val decision = ReasoningDecisionEvidence(
            if (enabled) ResolvedReasoningPolicy.AUTO else ResolvedReasoningPolicy.OFF, !enabled,
            if (enabled) ReasoningDecisionReason.SERIALIZED_CONTROL else ReasoningDecisionReason.SERIALIZED_DISABLE,
            "OPENROUTER", "endpoint", "model", "AVAILABLE", null, null, false, false, null, false, null
        )
        val controls = BenchmarkReasoningControlEvidence(
            invocation, benchmarkHash("physical-$id"), benchmarkHash("request-$id"), response,
            !enabled, if (enabled) "reasoning.effort=medium" else "reasoning.enabled=false", !enabled,
            "UNVERIFIED", "AUTO", enabled,
            JsonObject(mapOf(if (enabled) "reasoning.effort" to JsonPrimitive("medium") else "reasoning.enabled" to JsonPrimitive(false))),
            null, decision = decision
        )
        val timing = BenchmarkProviderTimingReceipt(
            invocation,
            benchmarkHash("request-$id"),
            response,
            1,
            2,
            3,
            200,
            if (observedRoute) ProviderServingRouteEvidence(ProviderServingRouteStatus.OBSERVED, "DeepInfra", response) else null,
            benchmarkHash("physical-$id")
        )
        val round = BenchmarkRoundMetrics(
            0, 4, 8, false, "stop", true, providerTimingObservations = listOf(timing), reportedModelIds = listOf("served-model"),
            requestSettings = listOf(BenchmarkRoundSettingsObservation(1, mapOf("serializedOutputTokens" to "64"), ToolExecutionMode.NATIVE)),
            reasoningControls = listOf(controls)
        )
        val sample = BenchmarkSample(
            "speed", "Speed", "speed", BenchmarkOutcome.PASSED, durationMs = 100,
            physicalRequestIds = listOf("physical-$id"), invocationIds = listOf("invocation-$id"), requestDispatched = true, terminalReceived = true,
            rounds = listOf(round), timingEligible = true, reportedCachedPromptTokens = 0,
            settingsReceipt = BenchmarkSettingsReceipt(BenchmarkExecutionPolicy.PROFILE_SETTINGS_V1, profile, profile, emptySet(), null)
        )
        return BenchmarkRun(
            id, "profile", "Profile", "OPENROUTER", "model", "config-$id", false, BenchmarkMode.STANDARD, 0,
            suiteVersion = BenchmarkSuiteRegistry.VERSION, executionPolicy = BenchmarkExecutionPolicy.PROFILE_SETTINGS_V1,
            matchedProfileKey = "different-profile-setting-$id", reasoningComparisonKey = "neutral-profile", savedReasoningSetting = enabled,
            fixtureManifestHash = "manifest", fixtureRotationSeed = 42, appCommit = "a".repeat(40), installedApkSetSha256 = "b".repeat(64),
            caseManifest = listOf(BenchmarkCase("speed", "Speed", "speed", "A fixture")), samples = listOf(sample), finished = true
        )
    }

    private fun measuredEffort() = BenchmarkTaskEfficiency(1, 1, 0, 0, 0, 100, 100.0, 0, null, null, null, 0, 0, emptyMap(), true, allInElapsedMs = 1000, allInPhysicalRequests = 1)

    @Test fun savedProfileReasoningPairsEnrollWithoutEnablingProfileSettingsModeComparisons() {
        val off = reasoningRun(false)
        val on = reasoningRun(true)
        assertNull(benchmarkModeTrial(off, measuredEffort()))
        val a = requireNotNull(benchmarkReasoningTrial(off, measuredEffort()))
        val b = requireNotNull(benchmarkReasoningTrial(on, measuredEffort()))
        assertEquals(a.population, b.population)
        assertEquals(a.observedConditions, b.observedConditions)
        assertTrue(a.enrollmentIssues.isEmpty())
        assertTrue(b.enrollmentIssues.isEmpty())
        val summary = benchmarkMatchedModes(listOf(a, b)).single().jsonObject
        assertEquals(JsonPrimitive(2), summary["eligibleRuns"])
        assertEquals(1, summary.getValue("strata").jsonArray.size)
        assertNotEquals(a.population, benchmarkReasoningTrial(on.copy(executionPolicy = assisted), measuredEffort())?.population)
    }

    @Test fun missingRoutesAndUnpairedReasoningTrialsRemainVisibleAsExclusions() {
        val a = requireNotNull(benchmarkReasoningTrial(reasoningRun(false), measuredEffort()))
        val missing = requireNotNull(benchmarkReasoningTrial(reasoningRun(true, false), measuredEffort()))
        val summary = benchmarkMatchedModes(listOf(a, missing)).single().jsonObject
        assertTrue(summary.getValue("exclusionReasons").toString().contains("SERVING_PROVIDER_NOT_OBSERVED_FOR_EVERY_RESPONSE"))
        assertTrue(summary.getValue("strata").jsonArray.isEmpty())
        val unpaired = benchmarkMatchedModes(listOf(a)).single().jsonObject
        assertTrue(unpaired.getValue("exclusionReasons").toString().contains("PAIRED_REASONING_SETTING_NOT_OBSERVED"))
        assertEquals(JsonPrimitive(0), unpaired["eligibleRuns"])
    }

    @Test fun sharedResponseBodyIdentityCannotCreateIndependentReasoningTrials() {
        fun sameResponse(run: BenchmarkRun) = run.copy(
            samples = run.samples.map { sample ->
                sample.copy(
                    rounds = sample.rounds.map { round ->
                        round.copy(
                            reasoningControls = round.reasoningControls.map { it.copy(generationIdHash = null) },
                            providerTimingObservations = round.providerTimingObservations.map {
                                it.copy(generationIdHash = null, servingRoute = it.servingRoute?.copy(responseIdHash = benchmarkHash("same-body-response")))
                            }
                        )
                    }
                )
            }
        )
        val values = listOf(false, true).map { requireNotNull(benchmarkReasoningTrial(sameResponse(reasoningRun(it)), measuredEffort())) }
        assertTrue(values.all { it.enrollmentIssues.isEmpty() })
        val summary = benchmarkMatchedModes(values).single().jsonObject
        assertEquals(JsonPrimitive(0), summary["eligibleRuns"])
        assertTrue(summary.getValue("exclusionReasons").toString().contains("SHARED_PHYSICAL_EXECUTION"))
    }
}
