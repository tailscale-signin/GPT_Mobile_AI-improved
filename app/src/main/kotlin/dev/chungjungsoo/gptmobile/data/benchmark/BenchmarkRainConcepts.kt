package dev.chungjungsoo.gptmobile.data.benchmark

internal const val BENCHMARK_RAIN_CONCEPT_VERSION = "rain-concept-wordforms-v1"

internal const val BENCHMARK_RAIN_VALIDATOR = "benchmark-validator-v6-rain"

/** Keep the historical literal grader available for replaying previously accepted suites. */
internal fun benchmarkRainGradeConcepts(test: BenchmarkCase, answer: String): Map<String, Boolean> = when {
    test.category != "speed" || test.workload == "visible_answer_canary_v1" || "180 to 220" !in test.prompt -> emptyMap()
    test.validatorVersion == BENCHMARK_RAIN_VALIDATOR -> benchmarkRainConceptWordForms(answer)
    else -> rainConceptWordForms.keys.associateWith { answer.contains(it, true) }
}

private val rainConceptWordForms = mapOf(
    "evaporation" to "evaporat(?:e|es|ed|ing|ion)",
    "condensation" to "condens(?:e|es|ed|ing|ation)",
    "cloud" to "clouds?",
    "precipitation" to "precipitat(?:e|es|ed|ing|ion)"
).mapValues { (_, form) -> Regex("(?i)(?<![\\p{L}\\p{N}])(?:$form)(?![\\p{L}\\p{N}])") }

internal fun benchmarkRainConceptWordForms(answer: String): Map<String, Boolean> {
    val bounded = answer.take(16_384)
    return rainConceptWordForms.mapValues { (_, pattern) -> pattern.containsMatchIn(bounded) }
}
