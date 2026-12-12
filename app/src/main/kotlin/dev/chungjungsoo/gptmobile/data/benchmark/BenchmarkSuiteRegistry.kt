package dev.chungjungsoo.gptmobile.data.benchmark

/** Each accepted suite freezes its prompts and graders; nineteen adds explicit box labels and rain assertions. */
internal object BenchmarkSuiteRegistry {
    const val VERSION = 19
    const val MIN_TIMING_REFERENCE_UNITS = 128
    val quick: List<BenchmarkCase> by lazy { cases(BenchmarkMode.QUICK, 0) }
    val full: List<BenchmarkCase> by lazy { cases(BenchmarkMode.FULL, 0) }
    fun historical(mode: BenchmarkMode) = BenchmarkSuite7.historical(mode)
    fun legacyStandard(agent: Boolean) = BenchmarkSuite7.legacyStandard(agent)

    fun githubAuditCases(allActions: Boolean, fixtureExecutionPolicy: String = BENCHMARK_FIXTURE_EXECUTION_POLICY): List<BenchmarkCase> =
        (GitHubProfileAuditSuite.cases(allActions, fixtureExecutionPolicy) + GitHubEngineeringBenchmarkSuite.cases(autonomous = true, fixtureExecutionPolicy = fixtureExecutionPolicy))
            .map { it.copy(fixtureExecutionPolicy = fixtureExecutionPolicy) }

    fun cases(mode: BenchmarkMode, rotationSeed: Long): List<BenchmarkCase> =
        historicalV16Cases(mode, rotationSeed).map { original ->
            val test = if (original.workload == GitHubEngineeringBenchmarkSuite.WORKLOAD) {
                original.copy(fixtureRotationSeed = rotationSeed)
            } else {
                original.withTypedIntelligenceFields(BenchmarkAnswerContract.VERSION)
            }
            if (test.category == "speed" && test.workload != "visible_answer_canary_v1" && "180 to 220" in test.prompt) {
                test.copy(validatorVersion = BENCHMARK_RAIN_ASSERTION_VALIDATOR)
            } else {
                test
            }
        }

    fun historicalV18Cases(mode: BenchmarkMode, rotationSeed: Long): List<BenchmarkCase> =
        historicalV17Cases(mode, rotationSeed).map { test ->
            if (test.category == "speed" && test.workload != "visible_answer_canary_v1" && "180 to 220" in test.prompt) {
                test.copy(validatorVersion = BENCHMARK_RAIN_VALIDATOR)
            } else {
                test
            }
        }

    fun historicalV17Cases(mode: BenchmarkMode, rotationSeed: Long): List<BenchmarkCase> =
        historicalV16Cases(mode, rotationSeed).map { test ->
            if (test.workload == GitHubEngineeringBenchmarkSuite.WORKLOAD) test.copy(fixtureRotationSeed = rotationSeed) else test.withTypedIntelligenceFields()
        }

    fun historicalV16Cases(mode: BenchmarkMode, rotationSeed: Long): List<BenchmarkCase> =
        cases(mode, rotationSeed, historicalJson = false, fixtureExecutionPolicy = BENCHMARK_FIXTURE_EXECUTION_POLICY).map { it.copy(fixtureExecutionPolicy = BENCHMARK_FIXTURE_EXECUTION_POLICY) }

    fun historicalV15Cases(mode: BenchmarkMode, rotationSeed: Long): List<BenchmarkCase> = cases(mode, rotationSeed, historicalJson = false, fixtureExecutionPolicy = "fixture-execution-v2")

    fun historicalV14Cases(mode: BenchmarkMode, rotationSeed: Long): List<BenchmarkCase> = cases(mode, rotationSeed, historicalJson = true, fixtureExecutionPolicy = "fixture-execution-v2")

    private fun cases(mode: BenchmarkMode, rotationSeed: Long, historicalJson: Boolean, fixtureExecutionPolicy: String): List<BenchmarkCase> {
        if (mode == BenchmarkMode.STANDARD) return if (historicalJson) UnifiedProfileBenchmarkSuite.historicalV14Cases(rotationSeed) else UnifiedProfileBenchmarkSuite.cases(rotationSeed, fixtureExecutionPolicy)
        if (mode == BenchmarkMode.APP_AUDIT) return emptyList()
        if (mode == BenchmarkMode.GITHUB_INTEGRATION) return githubAuditCases(allActions = true, fixtureExecutionPolicy = fixtureExecutionPolicy)
        if (mode == BenchmarkMode.PERFORMANCE) return BenchmarkPerformanceSuite.cases()
        if (mode == BenchmarkMode.CPU_EXPERIMENT) return BenchmarkCpuExperiment.cases()
        if (mode == BenchmarkMode.DELEGATION) return delegationBenchmarkSuite()
        if (mode == BenchmarkMode.DIAGNOSTIC) return BenchmarkCapabilitySuiteV2.cases(rotationSeed)
        val intelligence = BenchmarkIntelligenceFixtures.batches(rotationSeed).associateBy { it.id }
        val base = if (mode == BenchmarkMode.QUICK) BenchmarkSuite9.quick else BenchmarkSuite9.full
        return base.map { test ->
            val schema = if (test.category != "json") {
                null
            } else if (historicalJson) {
                BenchmarkFixtureSchemas.LEGACY_BASIC_JSON
            } else {
                BenchmarkFixtureSchemas.jsonForCase(test.id)
            }
            intelligence[test.id] ?: test.copy(validatorVersion = "benchmark-validator-v5", responseSchemaJson = schema)
        }
    }
}

internal fun benchmarkSuiteForVersion(version: Int, mode: BenchmarkMode, rotationSeed: Long = 0): List<BenchmarkCase> = when {
    version > BenchmarkSuiteRegistry.VERSION -> emptyList()
    version == BenchmarkSuiteRegistry.VERSION -> BenchmarkSuiteRegistry.cases(mode, rotationSeed)
    version == 18 -> BenchmarkSuiteRegistry.historicalV18Cases(mode, rotationSeed)
    version == 17 -> BenchmarkSuiteRegistry.historicalV17Cases(mode, rotationSeed)
    version == 16 -> BenchmarkSuiteRegistry.historicalV16Cases(mode, rotationSeed)
    mode == BenchmarkMode.STANDARD && version < 14 -> emptyList()
    mode == BenchmarkMode.APP_AUDIT -> emptyList()
    mode == BenchmarkMode.GITHUB_INTEGRATION -> if (version <= 10) {
        GitHubProfileAuditSuite.cases(allActions = true, fixtureExecutionPolicy = "fixture-execution-v2")
    } else {
        val policy = if (version >= 16) BENCHMARK_FIXTURE_EXECUTION_POLICY else "fixture-execution-v2"
        GitHubProfileAuditSuite.cases(allActions = true, fixtureExecutionPolicy = policy) + GitHubEngineeringBenchmarkSuite.cases(legacy = version <= 11, autonomous = version >= 13, fixtureExecutionPolicy = policy)
    }
    mode == BenchmarkMode.CPU_EXPERIMENT && version >= 9 -> BenchmarkCpuExperiment.cases()
    version == 15 -> BenchmarkSuiteRegistry.historicalV15Cases(mode, rotationSeed)
    version in 10..14 -> BenchmarkSuiteRegistry.historicalV14Cases(mode, rotationSeed)
    version == 9 -> when (mode) {
        BenchmarkMode.QUICK -> BenchmarkSuite9.quick
        BenchmarkMode.DIAGNOSTIC -> BenchmarkCapabilitySuite.cases
        BenchmarkMode.DELEGATION -> delegationBenchmarkSuite()
        else -> BenchmarkSuite9.full
    }
    version == 8 -> when (mode) {
        BenchmarkMode.QUICK -> BenchmarkSuite8.quick
        BenchmarkMode.DIAGNOSTIC -> BenchmarkCapabilitySuite.cases
        BenchmarkMode.DELEGATION -> delegationBenchmarkSuite()
        else -> BenchmarkSuite8.full
    }
    version == 7 -> when (mode) {
        BenchmarkMode.QUICK -> BenchmarkSuite7.quick
        BenchmarkMode.DIAGNOSTIC -> BenchmarkCapabilitySuite.cases
        BenchmarkMode.DELEGATION -> delegationBenchmarkSuite()
        else -> BenchmarkSuite7.full
    }
    version == 6 -> BenchmarkSuite7.historical(mode)
    else -> emptyList()
}
