package dev.chungjungsoo.gptmobile.data.benchmark

/** Version fifteen uses explicit JSON fixture contracts; earlier manifests keep their original schema. */
internal object BenchmarkSuiteRegistry {
    const val VERSION = 15
    const val MIN_TIMING_REFERENCE_UNITS = 128
    val quick: List<BenchmarkCase> by lazy { cases(BenchmarkMode.QUICK, 0) }
    val full: List<BenchmarkCase> by lazy { cases(BenchmarkMode.FULL, 0) }
    fun historical(mode: BenchmarkMode) = BenchmarkSuite7.historical(mode)
    fun legacyStandard(agent: Boolean) = BenchmarkSuite7.legacyStandard(agent)

    fun githubAuditCases(allActions: Boolean): List<BenchmarkCase> = GitHubProfileAuditSuite.cases(allActions) + GitHubEngineeringBenchmarkSuite.cases(autonomous = true)

    fun cases(mode: BenchmarkMode, rotationSeed: Long): List<BenchmarkCase> = cases(mode, rotationSeed, historicalJson = false)

    fun historicalV14Cases(mode: BenchmarkMode, rotationSeed: Long): List<BenchmarkCase> = cases(mode, rotationSeed, historicalJson = true)

    private fun cases(mode: BenchmarkMode, rotationSeed: Long, historicalJson: Boolean): List<BenchmarkCase> {
        if (mode == BenchmarkMode.STANDARD) return if (historicalJson) UnifiedProfileBenchmarkSuite.historicalV14Cases(rotationSeed) else UnifiedProfileBenchmarkSuite.cases(rotationSeed)
        if (mode == BenchmarkMode.APP_AUDIT) return emptyList()
        if (mode == BenchmarkMode.GITHUB_INTEGRATION) return githubAuditCases(allActions = true)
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
    mode == BenchmarkMode.STANDARD && version < 14 -> emptyList()
    mode == BenchmarkMode.APP_AUDIT -> emptyList()
    mode == BenchmarkMode.GITHUB_INTEGRATION -> if (version <= 10) {
        GitHubProfileAuditSuite.cases(allActions = true)
    } else {
        GitHubProfileAuditSuite.cases(allActions = true) + GitHubEngineeringBenchmarkSuite.cases(legacy = version <= 11, autonomous = version >= 13)
    }
    mode == BenchmarkMode.CPU_EXPERIMENT && version >= 9 -> BenchmarkCpuExperiment.cases()
    version == 15 -> BenchmarkSuiteRegistry.cases(mode, rotationSeed)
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
