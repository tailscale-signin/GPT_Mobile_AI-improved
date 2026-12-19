package dev.chungjungsoo.gptmobile.data.github

/** Proof classification is retained with the accepted clause; it cannot authorize a mutation. */
internal enum class GitHubAcceptanceKind {
    GENERAL,
    EXISTING_FIXTURE_INSPECTION,
    FIXTURE_LIFECYCLE;

    companion object {
        private val fixture = Regex("(?i)\\b(?:fixtures?|disposable)\\b")
        private val quoted = Regex("(?s)```.*?(?:```|\\z)|~~~.*?(?:~~~|\\z)|`[^`\\r\\n]*`|\"(?:\\\\.|[^\"\\\\])*\"|“[^”]*”")
        private val prohibition = Regex("(?i)\\b(?:without|do not|don't|don’t|never|no)\\s+(?:(?:performing|making|any|new|creating|doing|permitted)\\s+)*[^.;\\n]*")
        private val lifecycle = Regex("(?i)\\b(?:mutations?|writes?|cleanup|clean[- ]?up|delet(?:e|ing|ion)|creat(?:e|ing|ion)|modif(?:y|ying|ication)|publish(?:ing)?)\\b")
        private val inspection = Regex("(?i)\\b(?:inspect|read|existing|observe|inventory|classify|report|reuse)\\b")

        fun fromCriterion(text: String): GitHubAcceptanceKind {
            val plain = text.replace(quoted) { " ".repeat(it.value.length) }
            if (!fixture.containsMatchIn(plain)) return GENERAL
            val positive = plain.replace(prohibition, "")
            return when {
                lifecycle.containsMatchIn(positive) -> FIXTURE_LIFECYCLE
                inspection.containsMatchIn(positive) -> EXISTING_FIXTURE_INSPECTION
                else -> GENERAL
            }
        }

        /** Retained kinds belong to their exact accepted clause; legacy clauses compile once here. */
        fun fromContract(text: String, contract: kotlinx.serialization.json.JsonObject?): GitHubAcceptanceKind {
            val original = (contract?.get("text") as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
            val retained = (contract?.get("acceptance_kind") as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
            return entries.firstOrNull { original == text && it.name == retained } ?: fromCriterion(text)
        }
    }
}
