package dev.chungjungsoo.gptmobile.data.benchmark

import java.text.Normalizer

/** Canonical Unicode equivalence only, for explicitly owned enum vocabularies. */
internal fun benchmarkMultilingualEnumDiagnostic(
    choices: List<String>,
    expected: String,
    observed: String
): Pair<Boolean?, String> {
    if (choices.size != 2 || expected !in choices) return null to "UNQUALIFIED_MULTILINGUAL_CONTRACT"
    if (observed.length > 128) return false to "VALUE_OR_FORMAT_MISMATCH"
    val normalized = Normalizer.normalize(observed.trim(), Normalizer.Form.NFC)
    val choice = choices.singleOrNull { choice ->
        choice.length == normalized.length &&
            choice.indices.all { index ->
                val letter = choice[index]
                normalized[index] == letter || normalized[index] == letter.lowercaseChar()
            }
    }
        ?: return false to "INCORRECT_OR_AMBIGUOUS_MULTILINGUAL_ENUM"
    val same = choice == expected
    return same to if (same) "MULTILINGUAL_ENUM_REPRESENTATION_MISMATCH" else "INCORRECT_VALUE"
}
