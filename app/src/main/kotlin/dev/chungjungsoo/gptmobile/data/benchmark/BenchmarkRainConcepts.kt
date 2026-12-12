package dev.chungjungsoo.gptmobile.data.benchmark

internal const val BENCHMARK_RAIN_CONCEPT_VERSION = "rain-concept-wordforms-v1"

internal const val BENCHMARK_RAIN_VALIDATOR = "benchmark-validator-v6-rain"
internal const val BENCHMARK_RAIN_ASSERTION_VALIDATOR = "benchmark-validator-v7-rain"

/** Keep the historical literal grader available for replaying previously accepted suites. */
internal fun benchmarkRainGradeConcepts(test: BenchmarkCase, answer: String): Map<String, Boolean> = when {
    test.category != "speed" || test.workload == "visible_answer_canary_v1" || "180 to 220" !in test.prompt -> emptyMap()
    test.validatorVersion in setOf(BENCHMARK_RAIN_VALIDATOR, BENCHMARK_RAIN_ASSERTION_VALIDATOR) -> benchmarkRainConceptWordForms(answer)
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

/** Closed contradiction controls, not a general semantic grader. Unrecognized explanations remain unverified. */
internal fun benchmarkRainContradictions(test: BenchmarkCase, answer: String): List<String> {
    if (test.validatorVersion != BENCHMARK_RAIN_ASSERTION_VALIDATOR) return emptyList()
    val sentences = answer.take(16_384).split(Regex("[.!?;\\n]+"))
    val denied = Regex("(?i)\\b(evaporation|condensation|precipitation)\\s+(?:(?:does|can)\\s+not|never|cannot)\\s+(?:occur|happen|exist)\\s*$")
    val reversed = mapOf(
        "EVAPORATION_DIRECTION_REVERSED" to Regex("(?i)\\bevaporation\\s+(?:turns|converts|changes)\\s+(?:water\\s+)?(?:vapou?r|gas)\\s+(?:back\\s+)?(?:in)?to\\s+(?:liquid\\s+)?water\\s*$"),
        "CONDENSATION_DIRECTION_REVERSED" to Regex("(?i)\\bcondensation\\s+(?:turns|converts|changes)\\s+(?:liquid\\s+)?water\\s+(?:in)?to\\s+(?:water\\s+)?(?:vapou?r|gas)\\s*$"),
        "CLOUDS_DENIED" to Regex("(?i)^\\s*(?:rain|precipitation)\\s+(?:always\\s+)?(?:forms|occurs|happens)\\s+without\\s+clouds\\s*$")
    )
    return buildList {
        for (sentence in sentences) {
            denied.find(sentence)?.let { add("DENIED_" + it.groupValues[1].uppercase(java.util.Locale.ROOT)) }
            reversed.forEach { (reason, pattern) -> if (pattern.containsMatchIn(sentence)) add(reason) }
        }
    }.distinct()
}
