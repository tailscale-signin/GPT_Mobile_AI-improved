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

    @Test fun sixRunsShareOneFrozenProfileCorpusPermissionAndOutputCeiling() {
        val originalCases = cases.toMutableList()
        val batch = batch(cases = originalCases)
        originalCases.clear()
        assertEquals(6, batch.items.size)
        assertEquals(IntelligenceEffort.standardLevels, batch.items.map { it.effortTrial?.effort })
        assertEquals(6, batch.items.map { it.runId }.distinct().size)
        assertEquals(6, batch.items.map { it.configKey }.distinct().size)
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
        assertEquals(listOf(IntelligenceEffort.DEEP, IntelligenceEffort.PRO, IntelligenceEffort.INSTANT, IntelligenceEffort.FAST, IntelligenceEffort.MEDIUM, IntelligenceEffort.BALANCED), batch(startAt = 4).items.map { it.effortTrial?.effort })
    }

    @Test fun preferenceAndTaskChangesCannotJoinAnExistingInputCohort() {
        val first = batch().items.first().effortTrial!!
        val disabled = batch(preference.copy(mode = ReasoningMode.OFF)).items.first().effortTrial!!
        val changed = batch(cases = listOf(cases.single().copy(prompt = "Return TWO", expected = "TWO"))).items.first().effortTrial!!
        assertNotEquals(first.profileKey, disabled.profileKey)
        assertEquals(first.fixtureDigest, disabled.fixtureDigest)
        assertNotEquals(first.fixtureDigest, changed.fixtureDigest)
    }

    @Test fun scoreCohortsKeepEffortAndSavedReasoningButPoolIndependentRepeats() {
        val base = BenchmarkRun("run", profile.uid, profile.name, "OPENAI", profile.model, "same-config", false, BenchmarkMode.STANDARD, 100)
        val trials = batch().items.map { requireNotNull(it.effortTrial) }
        val baseline = DynamicScoreEngine.cohort(base)
        val cohorts = trials.map { DynamicScoreEngine.cohort(base.copy(effortTrial = it)) }
        assertEquals(6, cohorts.distinct().size)
        assertFalse(baseline.contains("effort-factor:"))
        assertTrue(cohorts.all { it.startsWith(baseline + "|effort-factor:") })
        val repeated = trials.first().copy(comparisonId = "independent-repeat")
        assertEquals(cohorts.first(), DynamicScoreEngine.cohort(base.copy(effortTrial = repeated)))
        val disabled = repeated.copy(profileReasoningPreference = preference.copy(mode = ReasoningMode.OFF))
        assertNotEquals(cohorts.first(), DynamicScoreEngine.cohort(base.copy(effortTrial = disabled)))
        assertNotEquals(cohorts.first(), DynamicScoreEngine.cohort(base.copy(effortTrial = repeated.copy(policy = "changed-policy"))))
        assertEquals(baseline, DynamicScoreEngine.cohort(base.copy(effortTrial = null)))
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

    @Test fun completedSixLevelSummaryRequiresMatchingInputsAndIndependentPhysicalWork() {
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
        assertEquals(6, complete.observations.size)
        assertEquals(List(6) { 2 }, complete.observations.map { it.physicalRequests })
        assertTrue(complete.observations.all { it.estimatedCostMicros == null })
        assertTrue(complete.limitations.any { "one run" in it })
        val identicalControls = projected.map { it.copy(observation = it.observation.copy(serializedReasoningControls = listOf("reasoning.enabled=false"))) }
        assertTrue(benchmarkEffortComparisonsFromProjections(identicalControls).single().limitations.any { "same provider reasoning controls" in it })
        val changedControls = identicalControls.dropLast(1) + identicalControls.last().let { it.copy(observation = it.observation.copy(serializedReasoningControls = listOf("reasoning.effort=high"))) }
        assertFalse(benchmarkEffortComparisonsFromProjections(changedControls).single().limitations.any { "same provider reasoning controls" in it })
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
        val metrics = BenchmarkTaskEfficiency(2, 1, 1, 0, 1, null, null, null, null, null, null, 0, 2, emptyMap(), true, allInElapsedMs = 9000, allInPhysicalRequests = 4, allInCostExclusions = mapOf("price_snapshot_missing" to 2, "multi_invocation_usage_incomplete" to 1))
        val result = requireNotNull(benchmarkEffortRunProjection(run, metrics, BenchmarkEffortQuality())).observation
        assertEquals(3, result.planned)
        assertEquals(2, result.executed)
        assertEquals(1, result.passed)
        assertEquals(1, result.failed)
        assertEquals(1, result.unattempted)
        assertEquals(4, result.physicalRequests)
        assertEquals(9000L, result.allInElapsedMs)
        assertNull(result.estimatedCostMicros)
        assertTrue(result.limitations.any { "frozen price snapshot" in it && "token usage is incomplete" in it })
        assertTrue(result.limitations.any { "no confirmed execution" in it })
        assertTrue(result.limitations.any { "not recorded on every" in it })
        assertTrue(result.limitations.any { "no recorded acknowledgement" in it })
        val disabled = requireNotNull(benchmarkEffortRunProjection(run.copy(effortTrial = trial.copy(profileReasoningPreference = preference.copy(mode = ReasoningMode.OFF))), metrics, BenchmarkEffortQuality())).observation
        assertTrue(disabled.limitations.any { "Saved reasoning preference is OFF" in it })
        assertFalse(result.limitations.any { "Saved reasoning preference is OFF" in it })
        assertEquals(preference, trial.profileReasoningPreference)
    }

    @Test fun scoredSampleCannotSubstituteForMissingTaskUsingWarmupManifestIdentity() {
        val manifest = cases + cases.single().copy(id = "warmup", warmup = true)
        val projections = batch(cases = manifest).items.map { item ->
            val sample = BenchmarkSample(
                "one",
                "One",
                "task",
                BenchmarkOutcome.PASSED,
                requestDispatched = true,
                terminalReceived = true,
                physicalRequestIds = listOf(item.runId)
            )
            val run = BenchmarkRun(
                item.runId, profile.uid, profile.name, "OPENAI", profile.model, "config", false, BenchmarkMode.STANDARD, 100,
                caseManifest = manifest, effortTrial = item.effortTrial, fixtureRotationSeed = item.effortTrial!!.fixtureRotationSeed,
                samples = listOf(sample)
            )
            val metrics = BenchmarkTaskEfficiency(
                1, 1, 0, 0, 0, null, null, null, null, null, null, 0, 1, emptyMap(), true,
                allInElapsedMs = 1000, allInPhysicalRequests = 1
            )
            val valid = requireNotNull(benchmarkEffortRunProjection(run, metrics, BenchmarkEffortQuality()))
            val invalid = requireNotNull(
                benchmarkEffortRunProjection(run.copy(samples = listOf(sample.copy(testId = "warmup"))), metrics, BenchmarkEffortQuality())
            )
            assertTrue(valid.corpusMatches)
            assertFalse(invalid.corpusMatches)
            assertEquals(1, invalid.observation.planned)
            assertEquals(1, invalid.observation.executed)
            valid to invalid
        }
        val valid = projections.map { it.first }
        assertTrue(benchmarkEffortComparisonsFromProjections(valid).single().matchedInputs)
        val contaminated = benchmarkEffortComparisonsFromProjections(valid.dropLast(1) + projections.last().second).single()
        assertFalse(contaminated.matchedInputs)
        assertFalse(contaminated.allFiveLevelsComplete)
        assertEquals(6, contaminated.observations.size)
        assertTrue(contaminated.levels.all { it.strictSuccessPercent.observedRuns == 0 })
    }

    @Test fun explicitFollowSliderConsentIsFrozenWithoutChangingTheSavedOffPreference() {
        val off = ProfileReasoningPreference(ReasoningMode.OFF, ReasoningPreferenceOrigin.USER)
        val preserved = batch(off)
        val experiment = benchmarkEffortComparisonBatch(profile, off, "environment", cases, 100, reasoningSelection = BenchmarkEffortReasoningSelection.FOLLOW_SLIDER_EXPERIMENT)
        assertEquals(off, preserved.items.first().effortTrial!!.profileReasoningPreference)
        assertEquals(off, experiment.effortComparisonPlan!!.savedPreference)
        assertEquals(ReasoningMode.AUTO, experiment.items.first().effortTrial!!.profileReasoningPreference.mode)
        assertEquals(off, experiment.items.first().effortTrial!!.savedReasoningPreference)
        assertFalse(profile.reasoning)
        assertNotEquals(benchmarkEffortFactorIdentity(preserved.items.first().effortTrial!!), benchmarkEffortFactorIdentity(experiment.items.first().effortTrial!!))
        val savedAuto = batch(preference)
        val selectedAuto = benchmarkEffortComparisonBatch(profile, preference, "environment", cases, 100, reasoningSelection = BenchmarkEffortReasoningSelection.FOLLOW_SLIDER_EXPERIMENT)
        assertNotEquals(savedAuto.items.first().effortTrial!!.acceptanceIdentity, selectedAuto.items.first().effortTrial!!.acceptanceIdentity)
        assertEquals(experiment, Json.decodeFromString(BenchmarkBatch.serializer(), Json.encodeToString(BenchmarkBatch.serializer(), experiment)))
        val changed = experiment.copy(effortComparisonPlan = experiment.effortComparisonPlan!!.copy(acceptedPreference = off))
        assertTrue(benchmarkEffortComparisonIssue(changed)!!.contains("consent"))
    }

    private fun repeatedBatch(): BenchmarkBatch {
        var serial = 0
        val corpora = (0..2).map { repeat -> BenchmarkEffortCorpus(900L + repeat, listOf(cases.single().copy(prompt = "Return $repeat", expected = repeat.toString()))) }
        return benchmarkEffortComparisonBatch(profile, preference, "environment", corpora.first().cases, 100, id = "paired", startAt = 5, repeatCorpora = corpora) { "paired-${serial++}" }
    }

    @Test fun threePairedRepeatsFreezeDistinctCorporaAndCounterbalanceStartingEffort() {
        val batch = repeatedBatch()
        assertEquals(18, batch.items.size)
        assertEquals(18, batch.items.map { it.runId }.distinct().size)
        assertEquals(listOf(IntelligenceEffort.PRO, IntelligenceEffort.INSTANT, IntelligenceEffort.FAST), batch.items.chunked(6).map { it.first().effortTrial!!.effort })
        assertEquals(3, batch.effortComparisonPlan!!.corpora.map { it.digest }.distinct().size)
        batch.items.chunked(6).forEachIndexed { repeat, pair ->
            assertEquals(IntelligenceEffort.standardLevels.toSet(), pair.map { it.effortTrial!!.effort }.toSet())
            assertEquals(setOf(900L + repeat), pair.map { it.effortTrial!!.fixtureRotationSeed }.toSet())
            assertEquals(1, pair.map { benchmarkEffortCaseManifest(batch, it) }.distinct().size)
            assertEquals(repeat.toString(), benchmarkEffortCaseManifest(batch, pair.first())!!.single().expected)
        }
        assertNull(benchmarkEffortComparisonIssue(batch))
        assertTrue(runCatching { benchmarkEffortCaseManifest(batch, batch.items.first().copy(runId = "unaccepted")) }.isFailure)
        val changed = batch.copy(items = batch.items.mapIndexed { index, item -> if (index == 6) item.copy(effortTrial = item.effortTrial!!.copy(fixtureRotationSeed = 900)) else item })
        assertTrue(benchmarkEffortComparisonIssue(changed)!!.contains("accepted plan"))
    }

    @Test fun repeatAdmissionRejectsUnboundedRepeatsDuplicateSeedsAndReusedRunIds() {
        assertTrue(runCatching { benchmarkEffortComparisonBatch(profile, preference, "environment", cases, 100, repeatCorpora = emptyList()) }.isFailure)
        assertTrue(runCatching { benchmarkEffortComparisonBatch(profile, preference, "environment", cases, 100, repeatCorpora = (0..30).map { BenchmarkEffortCorpus(it.toLong(), cases) }) }.isFailure)
        assertTrue(runCatching { benchmarkEffortComparisonBatch(profile, preference, "environment", cases, 100, repeatCorpora = List(2) { BenchmarkEffortCorpus(0, cases) }) }.isFailure)
        assertTrue(runCatching { benchmarkEffortComparisonBatch(profile, preference, "environment", cases, 100) { "reused" } }.isFailure)
    }

    @Test fun qualificationIsMatchedRandomizedBalancedAndReplayable() {
        val seeds = benchmarkEffortRepeatSeeds("qualification", 30, 3)
        assertEquals(30, seeds.distinct().size)
        val corpora = seeds.map { BenchmarkEffortCorpus(it, cases) }
        fun campaign(id: String) = benchmarkEffortComparisonBatch(profile, preference, "environment", cases, 100, id = id, repeatCorpora = corpora)
        val batch = campaign("one")
        assertNull(benchmarkEffortComparisonIssue(batch))
        assertEquals(180, batch.items.map { it.runId }.distinct().size)
        val order = batch.items.map { it.effortTrial!!.effort }
        assertEquals(order, campaign("one").items.map { it.effortTrial!!.effort })
        assertNotEquals(order, campaign("two").items.map { it.effortTrial!!.effort })
        val blocks = order.chunked(6)
        assertTrue(blocks.all { it.toSet() == IntelligenceEffort.standardLevels.toSet() })
        for (position in 0..5) assertEquals(setOf(5), blocks.groupingBy { it[position] }.eachCount().values.toSet())
    }

    @Test fun freshCampaignSeedsVisitDistinctBoundedFormsInsteadOfAccidentalSameRotation() {
        val seeds = benchmarkEffortRepeatSeeds("first-campaign", 3, 3)
        assertEquals(3, seeds.distinct().size)
        assertEquals(setOf(0L, 1L, 2L), seeds.map { Math.floorMod(it, 3L) }.toSet())
        assertTrue(seeds.all { it >= 0 })
        assertNotEquals(seeds, benchmarkEffortRepeatSeeds("second-campaign", 3, 3))
        assertTrue(runCatching { benchmarkEffortRepeatSeeds("first-campaign", 3, 2) }.isFailure)
    }

    @Test fun historicalTrialDecodesWithoutInventingConsentOrRepeatEvidence() {
        val legacy = BenchmarkEffortTrial("old", IntelligenceEffort.PRO, preference, "profile", "fixture")
        val restored = Json.decodeFromString(BenchmarkEffortTrial.serializer(), Json.encodeToString(BenchmarkEffortTrial.serializer(), legacy))
        assertEquals(1, restored.plannedRepeats)
        assertEquals(0, restored.repeatIndex)
        assertNull(restored.acceptanceIdentity)
        assertNull(restored.reasoningSelection)
        assertNull(restored.fixtureRotationSeed)
        assertEquals("five-level-effort-comparison-v1", restored.policy)
    }

    @Test fun repeatedSummaryUsesPairedIdentityAndReportsObservedVariationWithoutInventingIndependence() {
        val projected = repeatedBatch().items.map { item ->
            val trial = item.effortTrial!!
            val quality = BenchmarkEffortQuality(customScore = 70.0 + trial.repeatIndex * 10, questionsCorrect = 3, questionsGraded = 4, questionsPlanned = 4)
            BenchmarkEffortRunProjection(item.runId, profile.uid, trial, "repeat-${trial.repeatIndex}", true, setOf(item.runId), listOf("route"), listOf("model"), "uncached", BenchmarkEffortObservation(item.runId, trial.effort, true, 2, 2, 1, 1, 0, 1000L + 1000L * trial.repeatIndex, 2, null, null, null, null, emptyList(), emptyList(), repeatIndex = trial.repeatIndex, plannedRepeats = 3, quality = quality))
        }
        val summary = benchmarkEffortComparisonsFromProjections(projected).single()
        assertTrue(summary.matchedInputs)
        assertTrue(summary.allFiveLevelsComplete)
        assertEquals(3, summary.completePairedRepeats)
        assertEquals(18, summary.observations.size)
        val level = summary.levels.first()
        assertEquals(3, level.completedRuns)
        assertEquals(3, level.strictPassed)
        assertEquals(6, level.plannedCases)
        assertEquals(80.0, level.customScore.median!!, 0.0)
        assertEquals(10.0, level.customScore.sampleStandardDeviation!!, 0.0)
        assertEquals(75.0, level.questionAccuracyPercent.median!!, 0.0)
        assertTrue(summary.limitations.any { "correlated" in summary.scope || "share fixture families" in it })
        val lost = benchmarkEffortComparisonsFromProjections(projected.dropLast(1)).single()
        assertEquals(2, lost.completePairedRepeats)
        assertFalse(lost.allFiveLevelsComplete)
        assertTrue(lost.levels.all { it.customScore.observedRuns == 2 && it.customScore.median == 75.0 })
        assertTrue(lost.levels.all { it.allInElapsedMs.observedRuns == 2 && it.allInElapsedMs.median == 1500.0 })
        assertEquals(projected.size - 1, lost.observations.size)
        assertTrue(lost.limitations.any { "distributions exclude incomplete repeats" in it })
        val contaminated = projected.dropLast(1) + projected.last().copy(inputIdentity = "wrong-corpus")
        assertFalse(benchmarkEffortComparisonsFromProjections(contaminated).single().matchedInputs)
        assertNull(benchmarkEffortComparisonsFromProjections(contaminated).single().levels.first().customScore.median)
        val changedBuild = projected.map { if (it.trial.repeatIndex == 2) it.copy(sharedInputIdentity = "changed-build") else it }
        assertFalse(benchmarkEffortComparisonsFromProjections(changedBuild).single().matchedInputs)
        val replayed = projected.dropLast(1) + projected.last().copy(physicalOwners = projected.first().physicalOwners)
        assertFalse(benchmarkEffortComparisonsFromProjections(replayed).single().allFiveLevelsComplete)
        val unknownIdentity = projected.map { it.copy(physicalOwners = emptySet()) }
        val unknown = benchmarkEffortComparisonsFromProjections(unknownIdentity).single()
        assertFalse(unknown.allFiveLevelsComplete)
        assertTrue(unknown.levels.all { it.customScore.observedRuns == 0 && it.allInElapsedMs.median == null })
        assertEquals(18, unknown.observations.size)
        assertTrue(unknown.levels.all { it.completedRuns == 3 })
    }

    @Test fun incompleteOrUnattributedArmExcludesTheEntireRepeatFromPairedDistributions() {
        val projected = repeatedBatch().items.map { item ->
            val trial = requireNotNull(item.effortTrial)
            BenchmarkEffortRunProjection(
                item.runId, profile.uid, trial, "repeat-${trial.repeatIndex}", true, setOf(item.runId), listOf("route"), listOf("model"), "uncached",
                BenchmarkEffortObservation(
                    item.runId, trial.effort, true, 2, 2, 1, 1, 0, 1000L + trial.repeatIndex * 1000L, 2,
                    null, null, null, null, emptyList(), emptyList(), repeatIndex = trial.repeatIndex, plannedRepeats = 3,
                    quality = BenchmarkEffortQuality(customScore = 70.0 + trial.repeatIndex * 10)
                )
            )
        }
        val last = projected.last()
        val variants = listOf(
            last.copy(physicalOwners = emptySet()),
            last.copy(observation = last.observation.copy(finished = false)),
            last.copy(observation = last.observation.copy(executed = 1, unattempted = 1)),
            last.copy(observation = last.observation.copy(planned = 0, executed = 0, passed = 0, failed = 0)),
            last.copy(observation = last.observation.copy(executed = 3)),
            last.copy(observation = last.observation.copy(executed = 1, unattempted = 0)),
            last.copy(observation = last.observation.copy(executed = -1, unattempted = 0)),
            last.copy(observation = last.observation.copy(planned = -1, executed = -1))
        )
        for (variant in variants) {
            val result = benchmarkEffortComparisonsFromProjections(projected.dropLast(1) + variant).single()
            assertTrue(result.matchedInputs)
            assertFalse(result.allFiveLevelsComplete)
            assertEquals(2, result.completePairedRepeats)
            assertEquals(18, result.observations.size)
            assertTrue(result.levels.all { it.recordedRuns == 3 })
            val affected = result.levels.single { it.effort == last.trial.effort }
            assertEquals(if (variant.physicalOwners.isEmpty()) 3 else 2, affected.completedRuns)
            assertTrue(result.levels.filter { it.effort != last.trial.effort }.all { it.completedRuns == 3 })
            assertTrue(result.levels.all { it.customScore.observedRuns == 2 && it.customScore.median == 75.0 })
            assertTrue(result.levels.all { it.strictSuccessPercent.observedRuns == 2 })
            assertTrue(result.levels.all { it.allInElapsedMs.observedRuns == 2 && it.allInElapsedMs.median == 1500.0 })
        }
    }

    @Test fun missingMetricInOneArmExcludesThatMetricForAllEfforts() {
        val projected = repeatedBatch().items.map { item ->
            val trial = item.effortTrial!!
            BenchmarkEffortRunProjection(
                item.runId, profile.uid, trial, "repeat-${trial.repeatIndex}", true, setOf(item.runId), listOf("route"), listOf("model"), "uncached",
                BenchmarkEffortObservation(
                    item.runId, trial.effort, true, 2, 2, 1, 1, 0, 1000L + trial.repeatIndex * 1000L, 2,
                    null, null, null, null, emptyList(), emptyList(), repeatIndex = trial.repeatIndex, plannedRepeats = 3,
                    quality = BenchmarkEffortQuality(customScore = 70.0 + trial.repeatIndex * 10, questionsCorrect = 3, questionsGraded = 4, questionsPlanned = 4)
                )
            )
        }
        val last = projected.last()
        val variants = listOf(
            last.observation.copy(quality = null),
            last.observation.copy(quality = last.observation.quality!!.copy(customScore = null, questionsCorrect = null)),
            last.observation.copy(quality = last.observation.quality!!.copy(customScore = Double.NaN, questionsCorrect = 5))
        )
        for (variant in variants) {
            val result = benchmarkEffortComparisonsFromProjections(projected.dropLast(1) + last.copy(observation = variant)).single()
            assertTrue(result.allFiveLevelsComplete)
            assertEquals(3, result.completePairedRepeats)
            assertEquals(18, result.observations.size)
            assertTrue(result.levels.all { it.customScore.observedRuns == 2 && it.customScore.median == 75.0 })
            assertTrue(result.levels.all { it.questionAccuracyPercent.observedRuns == 2 && it.questionAccuracyPercent.median == 75.0 })
            assertTrue(result.levels.all { it.strictSuccessPercent.observedRuns == 3 && it.allInElapsedMs.observedRuns == 3 })
            assertTrue(result.limitations.any { "missing or invalid values" in it })
        }
        // An otherwise complete arm cannot contribute contradictory outcome counts.
        for (invalid in listOf(
            last.observation.copy(passed = -1),
            last.observation.copy(passed = 3),
            last.observation.copy(failed = -1),
            last.observation.copy(failed = 0),
            last.observation.copy(failed = 2)
        )) {
            val result = benchmarkEffortComparisonsFromProjections(
                projected.dropLast(1) + last.copy(observation = invalid)
            ).single()
            assertTrue(result.allFiveLevelsComplete)
            assertEquals(3, result.completePairedRepeats)
            assertEquals(18, result.observations.size)
            assertTrue(result.levels.all { it.strictSuccessPercent.observedRuns == 2 && it.strictSuccessPercent.median == 50.0 })
            assertTrue(result.levels.all { it.customScore.observedRuns == 3 && it.questionAccuracyPercent.observedRuns == 3 && it.allInElapsedMs.observedRuns == 3 })
            assertTrue(result.limitations.any { "missing or invalid values" in it })
        }
        for (elapsed in listOf(null, -1L)) {
            val result = benchmarkEffortComparisonsFromProjections(
                projected.dropLast(1) + last.copy(observation = last.observation.copy(allInElapsedMs = elapsed))
            ).single()
            assertTrue(result.allFiveLevelsComplete)
            assertTrue(result.levels.all { it.allInElapsedMs.observedRuns == 2 && it.allInElapsedMs.median == 1500.0 })
            assertTrue(result.levels.all { it.customScore.observedRuns == 3 && it.questionAccuracyPercent.observedRuns == 3 })
            assertEquals(18, result.observations.size)
        }
    }

    @Test fun oneObservationHasNoEstimatedVariationAndMissingValuesStayUnknown() {
        val single = benchmarkEffortVariation(listOf(3.0, Double.NaN))
        assertEquals(1, single.observedRuns)
        assertNull(single.sampleStandardDeviation)
        assertNull(benchmarkEffortVariation(emptyList()).median)
        val values = benchmarkEffortVariation(listOf(2.0, 4.0))
        assertEquals(3.0, values.median!!, 0.0)
        assertEquals(kotlin.math.sqrt(2.0), values.sampleStandardDeviation!!, 0.000001)
    }

    @Test fun genericRetryCannotReplaceOneFailedArmButDurableQueueResumeRemainsAvailable() {
        val batch = repeatedBatch().copy(state = BenchmarkBatchState.INTERRUPTED)
        assertTrue(batch.canResume)
        assertFalse(batch.supportsCurrentSuiteRetry())
        assertTrue(batch.retryCandidates(100).isEmpty())
        val result = runCatching { benchmarkRetryBatch(batch, listOf(batch.items.first()), 100, "environment", BenchmarkExecutionPolicy.INTELLIGENT_EXECUTION_V1) }
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("fresh paired effort experiment"))
        assertEquals(18, batch.items.size)
    }
}
