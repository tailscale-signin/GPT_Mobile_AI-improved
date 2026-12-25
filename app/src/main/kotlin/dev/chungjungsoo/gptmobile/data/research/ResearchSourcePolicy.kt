package dev.chungjungsoo.gptmobile.data.research

/** Describes observed metadata, not an independent verification of authorship or accuracy. */
enum class ResearchSourceRole { DECLARED_PRIMARY, DECLARED_SECONDARY, INFERRED_PRIMARY, INFERRED_SECONDARY, UNKNOWN }

fun ResearchSource.sourceRole(): ResearchSourceRole {
    val type = publicationType.lowercase().replace('_', ' ').replace('-', ' ')
    val designs = studyDesigns.map { it.uppercase() }.toSet()
    val inferred = "publication_type:title_inference" in metadataProvenance
    if (Regex("review|meta analys|editorial|commentary|news report").containsMatchIn(type)) return if (inferred) ResearchSourceRole.INFERRED_SECONDARY else ResearchSourceRole.DECLARED_SECONDARY
    if (Regex("original research|randomi[sz]ed|controlled (?:trial|study)|observational|cohort|case control|prevalence study|empirical study|clinical trial|experiment|dataset|official documentation|first party documentation").containsMatchIn(type)) return if (inferred) ResearchSourceRole.INFERRED_PRIMARY else ResearchSourceRole.DECLARED_PRIMARY
    val secondary = designs.intersect(setOf("SYSTEMATIC_REVIEW", "META_ANALYSIS"))
    val primary = designs.intersect(setOf("RANDOMIZED_TRIAL", "CONTROLLED_TRIAL", "OBSERVATIONAL", "COHORT", "CASE_CONTROL", "CROSS_SECTIONAL", "PREVALENCE"))
    fun inferredDesign(values: Set<String>) = values.all { "study_design:title_inference:$it" in metadataProvenance }
    if (secondary.isNotEmpty()) return if (inferredDesign(secondary)) ResearchSourceRole.INFERRED_SECONDARY else ResearchSourceRole.DECLARED_SECONDARY
    if (primary.isNotEmpty()) return if (inferredDesign(primary)) ResearchSourceRole.INFERRED_PRIMARY else ResearchSourceRole.DECLARED_PRIMARY
    return ResearchSourceRole.UNKNOWN
}

/** Live/current answers cannot treat a day-old capture as a current observation. */
internal fun researchFreshnessWindowMillis(task: String): Long = when {
    Regex("(?i)\\b(?:live|right now|breaking|real[ -]time)\\b").containsMatchIn(task) -> 5 * 60_000L
    Regex("(?i)\\b(?:current|currently|today|latest|up[ -]to[ -]date|as of now)\\b").containsMatchIn(task) -> 15 * 60_000L
    else -> 86_400_000L
}
