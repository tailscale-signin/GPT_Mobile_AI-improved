package dev.chungjungsoo.gptmobile.data.rag

/** Classify before consulting permissions. Relationship learning never authorizes another category. */
internal fun FactVaultSettings.acceptsCapture(relation: String, kind: String?): Boolean = when (relation) {
    "PREFERS", "AVOIDS", "RESPONSE_LANGUAGE" -> learnPreferences
    "DISCUSSES" -> learnRecurringTopics
    "INTERESTED_IN" -> learnInterests
    "CONSTRAINT", "REQUIREMENT" -> learnConstraints
    "GOAL", "WORKING_ON", "INTENT", "DECISION" -> learnDecisions
    "FAILURE" -> learnFailures
    "MEMORY_EPISODE" ->
        meaningAwareMemory &&
            when (kind) {
                "FAILURE" -> learnFailures
                "REQUIREMENT" -> learnConstraints
                "CORRECTION" -> learnDecisions && learnFailures && learnConstraints
                else -> learnDecisions
            }
    "PROFILE", "NAMED", "PRONOUNS", "OCCUPATION", "LOCATED_IN", "TIMEZONE", "OWNS", "USES", "TEACHES", "REMEMBERS", "OBSERVATION" -> learnProfileFacts
    else -> learnRelationships
}

internal fun FactVaultSnapshot.hasScheduledChange(id: String, now: Long = System.currentTimeMillis()): Boolean =
    facts.any { (it.validFromMillis ?: 0L) > now && it.scheduledReplacements.isNotEmpty() && (it.id == id || id in it.scheduledReplacements) }

internal fun VaultFact.inPeriod(now: Long) = (validFromMillis == null || validFromMillis <= now) && (validUntilMillis == null || validUntilMillis > now)

internal enum class LibrarySection { SAVED, REVIEW, ARCHIVED, HISTORY, SCHEDULED }

internal fun VaultFact.librarySection(now: Long): LibrarySection = when {
    supersededBy != null || validUntilMillis != null && validUntilMillis <= now -> LibrarySection.HISTORY
    awaitingReview || pendingReplacements.isNotEmpty() -> LibrarySection.REVIEW
    !enabled -> LibrarySection.ARCHIVED
    validFromMillis != null && validFromMillis > now -> LibrarySection.SCHEDULED
    else -> LibrarySection.SAVED
}
