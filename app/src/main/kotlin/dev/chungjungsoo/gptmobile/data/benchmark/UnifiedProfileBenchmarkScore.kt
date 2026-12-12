package dev.chungjungsoo.gptmobile.data.benchmark

import kotlinx.serialization.Serializable

@Serializable
enum class UnifiedBenchmarkCategory(val label: String, val weight: Int) {
    REASONING("General reasoning", 15),
    INSTRUCTIONS("Instruction following", 10),
    TOOLS("Tool selection and execution", 10),
    RESEARCH("Research and factual accuracy", 10),
    REPOSITORY("GitHub repository understanding", 10),
    CODING("GitHub coding and repair", 15),
    AUTONOMY("GitHub autonomous execution", 10),
    RECOVERY("Verification and recovery", 15),
    EFFICIENCY("Speed and efficiency", 5)
}

/** Operational counts are case counts, not question counts or semantic grades. */
@Serializable
data class UnifiedCategoryExecution(
    val plannedCases: Int,
    val executedCases: Int,
    val passedCases: Int,
    val unsuccessfulCases: Int,
    val notStartedCases: Int,
    val unknownCases: Int
)

@Serializable
data class UnifiedBenchmarkCategoryScore(
    val category: UnifiedBenchmarkCategory,
    val score: Double?,
    val evaluated: Int,
    val planned: Int,
    val execution: UnifiedCategoryExecution? = null
) {
    val complete: Boolean get() = planned > 0 && evaluated == planned
}

/** Each tier reports its own fixture observations, never implied live permissions. */
@Serializable
data class BenchmarkCapabilityTier(
    val level: Int,
    val label: String,
    val status: String,
    val required: Int,
    val passed: Int,
    val failed: Int,
    val ungraded: Int
)

@Serializable
data class UnifiedProfileBenchmarkScore(
    val runId: String,
    val categories: List<UnifiedBenchmarkCategoryScore>,
    val overall: Double?,
    val evaluated: Int,
    val planned: Int,
    val comparable: Boolean,
    val coveragePercent: Double,
    val policy: String = "unified-profile-score-v1",
    val evidenceScope: String = UnifiedProfileBenchmarkSuite.SCOPE,
    val limitation: String = UnifiedProfileBenchmarkSuite.LIMITATION,
    val capabilityTiers: List<BenchmarkCapabilityTier> = emptyList(),
    val outcomes: BenchmarkOutcomeSummary? = null,
    /** Null only for legacy serialized scores that did not record the comparison decision. */
    val comparisonBlockers: List<String>? = null,
    val population: BenchmarkScorePopulation? = null
)

/**
 * Derive scores only from the exact run's retained validator observations. Unsupported,
 * interrupted, missing and duplicate samples stay unknown. No best-of history selection.
 */
internal fun unifiedProfileBenchmarkScore(run: BenchmarkRun): UnifiedProfileBenchmarkScore? {
    if (run.mode != BenchmarkMode.STANDARD || run.suiteVersion !in 14..BenchmarkSuiteRegistry.VERSION) return null
    val expected = BenchmarkWorkloadPlanner.adapt(benchmarkSuiteForVersion(run.suiteVersion, run.mode, run.fixtureRotationSeed ?: 0), run.fixtureContextTokens, 1280)
    val manifest = run.caseManifest.orEmpty()
    val validManifest = manifest.size == expected.size && manifest.associateBy { it.id } == expected.associateBy { it.id }
    val byId = manifest.groupBy { it.id }
    val samples = run.samples.groupBy { it.testId }
    val observations = UnifiedBenchmarkCategory.entries.associateWith { mutableListOf<Double?>() }
    val categoryCases = UnifiedBenchmarkCategory.entries.associateWith { linkedSetOf<BenchmarkCase>() }

    fun matchingSample(test: BenchmarkCase): BenchmarkSample? {
        val accepted = byId[test.id]?.singleOrNull() ?: return null
        // The retained plan and receipt must both match the canonical versioned
        // fixture. Matching a changed receipt to a changed imported plan is insufficient.
        if (accepted != test) return null
        val evidenceScope = if (test.workload == GitHubEngineeringBenchmarkSuite.WORKLOAD) {
            "OFFLINE_ENGINEERING_SIMULATION"
        } else {
            "SYNTHETIC_BENCHMARK"
        }
        return samples[test.id]?.singleOrNull()?.takeIf {
            it.fixtureContentHash == accepted.contentHash &&
                it.validatorVersion == accepted.validatorVersion &&
                !it.warmup &&
                it.category == accepted.category &&
                it.workload == accepted.workload &&
                (it.dispositionOnly && it.requestDispatched == false || it.evidenceScope == evidenceScope)
        }
    }

    fun sample(test: BenchmarkCase): BenchmarkSample? = matchingSample(test)?.takeIf {
        !it.dispositionOnly &&
            it.outcome in setOf(BenchmarkOutcome.PASSED, BenchmarkOutcome.FAILED) &&
            it.terminalReceived == true &&
            it.knownExecuted()
    }
    fun Boolean?.points(): Double? = this?.let { if (it) 100.0 else 0.0 }
    fun grade(test: BenchmarkCase, observed: BenchmarkSample?): Double? = observed?.validation
        ?.takeIf { it.validatorVersion == test.validatorVersion }
        ?.gradePassed.points()
    fun add(test: BenchmarkCase, category: UnifiedBenchmarkCategory, value: Double?) {
        observations.getValue(category).add(value)
        categoryCases.getValue(category).add(test)
    }

    expected.filterNot { it.warmup }.forEach { test ->
        val observed = sample(test)
        when {
            test.category == IntelligenceBenchmark.CATEGORY -> {
                val evidence = observed?.intelligenceSemantics?.takeIf { it.fixtureVersion == test.fixtureSetVersion }
                test.intelligenceQuestions.forEach { question ->
                    val correct = evidence?.takeIf {
                        it.questionDigests[question.id] == question.contentDigest && it.questionDomains[question.id] == question.domain
                    }?.perQuestion?.get(question.id)
                    add(
                        test,
                        if (question.domain in setOf("Knowledge", "Grounded reasoning")) UnifiedBenchmarkCategory.RESEARCH else UnifiedBenchmarkCategory.REASONING,
                        correct.points()
                    )
                }
                add(test, UnifiedBenchmarkCategory.INSTRUCTIONS, evidence?.formatCompliant.points())
            }
            test.category in setOf("task", "json") -> add(test, UnifiedBenchmarkCategory.INSTRUCTIONS, grade(test, observed))
            test.id in UnifiedProfileBenchmarkSuite.toolCaseIds -> add(test, UnifiedBenchmarkCategory.TOOLS, grade(test, observed?.takeIf { it.toolAssessment != null }))
            test.id == "diagnostic-research" -> add(test, UnifiedBenchmarkCategory.RESEARCH, grade(test, observed?.takeIf { it.toolAssessment != null }))
            test.id in UnifiedProfileBenchmarkSuite.recoveryCaseIds -> add(test, UnifiedBenchmarkCategory.RECOVERY, grade(test, observed?.takeIf { it.toolAssessment != null }))
            test.workload == GitHubEngineeringBenchmarkSuite.WORKLOAD -> {
                val category = when (test.id.substringAfterLast(':')) {
                    "release-gate", "security-review" -> UnifiedBenchmarkCategory.CODING
                    "pagination" -> UnifiedBenchmarkCategory.REPOSITORY
                    "copilot-handshake", "agent-merge" -> UnifiedBenchmarkCategory.AUTONOMY
                    else -> UnifiedBenchmarkCategory.RECOVERY
                }
                add(test, category, grade(test, observed?.takeIf { it.toolAssessment?.workflowCompleted != null }))
            }
            test.category == "speed" -> {
                // Fixed, disclosed anchors; no changing leaderboard population. Invalid answers
                // receive no speed reward. Missing execution/latency is not a zero score.
                val valid = grade(test, observed)
                val first = observed?.firstTextMs?.takeIf { it >= 0 }
                val duration = observed?.durationMs?.takeIf { it > 0 && first != null && it >= first }
                val efficiency = when {
                    valid == null || first == null || duration == null -> null
                    valid == 0.0 -> 0.0
                    else -> 50.0 * (1_000.0 / maxOf(1_000L, first)) + 50.0 * (20_000.0 / maxOf(20_000L, duration))
                }
                add(test, UnifiedBenchmarkCategory.EFFICIENCY, efficiency)
            }
        }
    }
    val categories = observations.map { (category, values) ->
        val known = values.filterNotNull()
        val plannedCases = categoryCases.getValue(category)
        val retained = plannedCases.mapNotNull(::matchingSample)
        val executed = retained.filter { !it.dispositionOnly && it.knownExecuted() }
        val notStarted = retained.count { it.requestDispatched == false && !it.knownExecuted() }
        UnifiedBenchmarkCategoryScore(
            category,
            known.takeIf { it.isNotEmpty() }?.average(),
            known.size,
            values.size,
            UnifiedCategoryExecution(
                plannedCases.size,
                executed.size,
                executed.count { it.outcome == BenchmarkOutcome.PASSED && it.terminalReceived == true },
                executed.count { it.outcome != BenchmarkOutcome.PASSED || it.terminalReceived != true },
                notStarted,
                (plannedCases.size - executed.size - notStarted).coerceAtLeast(0)
            )
        )
    }
    val tiers = listOf(
        "Basic response" to expected.filter { it.category == "task" },
        "Structured output" to expected.filter { it.category == "json" },
        "Single tool and result" to expected.filter { it.id in setOf("diagnostic-selection", "diagnostic-reading", "diagnostic-final-handling", "diagnostic-distractors") },
        "Typed tool arguments" to expected.filter { it.id == "diagnostic-arguments" },
        "Multi-step orchestration" to expected.filter { it.id == "diagnostic-research" },
        "Recovery and pagination" to expected.filter { it.id in UnifiedProfileBenchmarkSuite.recoveryCaseIds || it.id.endsWith(":pagination") },
        "Engineering verification" to expected.filter { it.id.endsWith(":release-gate") || it.id.endsWith(":security-review") },
        "Autonomy and uncertain outcomes" to expected.filter { it.id.substringAfterLast(':') in setOf("copilot-handshake", "agent-merge", "unknown-dispatch", "copilot-default-off") }
    ).mapIndexed { index, (label, fixtures) ->
        val grades = fixtures.map { fixture ->
            val observed = sample(fixture)
            val eligible = if (fixture.category != "tools") {
                observed
            } else if (fixture.workload == GitHubEngineeringBenchmarkSuite.WORKLOAD) {
                observed?.takeIf { it.toolAssessment?.workflowCompleted != null }
            } else {
                observed?.takeIf { it.toolAssessment != null }
            }
            grade(fixture, eligible)
        }
        val passes = grades.count { it == 100.0 }
        val failures = grades.count { it == 0.0 }
        val unknown = grades.count { it == null }
        val status = when {
            failures > 0 -> "FAILED"
            grades.isEmpty() || unknown == grades.size -> "NOT_VERIFIED"
            unknown > 0 -> "PARTIAL"
            else -> "VERIFIED"
        }
        BenchmarkCapabilityTier(index + 1, label, status, fixtures.size, passes, failures, unknown)
    }
    val evaluated = categories.sumOf { it.evaluated }
    val planned = categories.sumOf { it.planned }
    val comparisonBlockers = buildList {
        if (run.targetedRetestOfRunId != null) add("TARGETED_WORKLOAD_RETEST_NOT_RANKED")
        if (run.setupMode != BenchmarkSetupMode.FULL_QUALIFICATION || run.readiness?.reuse != null) add("QUICK_RETEST_REQUIRES_FULL_QUALIFICATION")
        if (!validManifest) add("NONCANONICAL_FIXTURE_MANIFEST")
        if (!run.finished) add("INCOMPLETE_RUN")
        if (run.canceled) add("USER_CANCELED_RUN")
        if (run.resumedFromCheckpoint) add("RESUMED_FROM_CHECKPOINT")
        if (run.stoppedReason != null) add("RUN_STOPPED_WITH_RETAINED_EVIDENCE")
        if (run.fixtureExecutionPolicy == "mixed-legacy-fixture-execution") add("MIXED_LEGACY_FIXTURE_EXECUTION")
        categories.filterNot { it.complete }.forEach { add("INCOMPLETE_CATEGORY:${it.category.name}") }
    }
    val complete = comparisonBlockers.isEmpty()
    return UnifiedProfileBenchmarkScore(
        run.id,
        categories,
        if (complete) categories.sumOf { requireNotNull(it.score) * it.category.weight } / 100.0 else null,
        evaluated,
        planned,
        complete,
        if (planned == 0) 0.0 else evaluated * 100.0 / planned,
        capabilityTiers = tiers,
        outcomes = benchmarkOutcomeSummary(run),
        comparisonBlockers = comparisonBlockers,
        population = benchmarkScorePopulation(run)
    )
}
