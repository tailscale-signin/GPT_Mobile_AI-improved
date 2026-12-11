package dev.chungjungsoo.gptmobile.data.benchmark

internal const val BENCHMARK_RAIN_CONCEPT_VERSION = "rain-concept-wordforms-v1"

/** Diagnostic concept-term evidence. Historical answer grading owns its separate policy. */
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
