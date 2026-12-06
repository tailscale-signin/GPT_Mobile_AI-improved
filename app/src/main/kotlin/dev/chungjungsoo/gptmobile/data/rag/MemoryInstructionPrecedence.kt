package dev.chungjungsoo.gptmobile.data.rag

/** Current explicit response instructions override saved style preferences for this turn only. */
internal object MemoryInstructionPrecedence {
    private val directive = Regex(
        "(?im)(?:^|[.!?;]\\s*|\\n)(?:please\\s+)?(?:(?:can|could|would|will)\\s+you\\s+)?(?:give|provide|write|include|show|make|return|produce|answer|reply|respond|explain|describe|elaborate|expand|tell|keep|be|i want|i need|i would like|i['’]d like)\\b[^.!?;\\n]{0,180}"
    )
    private val detailed = Regex("(?i)\\b(?:detailed|comprehensive|thorough|in detail|step[ -]by[ -]step|at length)\\b")
    private val concise = Regex("(?i)\\b(?:concise|concisely|brief|briefly|short|succinct|succinctly|brevity)\\b")
    private val response = Regex("(?i)\\b(?:answers?|replies|reply|responses?|explanations?|spoken|voice|writing)\\b")
    private val negated = Regex("(?i)\\b(?:not|never|avoid|without|don['’]t|do not)\\b")

    fun conflicts(currentStyle: Int?, fact: VaultFact): Boolean {
        if (currentStyle == null) return false
        if (fact.fact.entity.id != "user" || fact.fact.relation.relationType !in setOf("PREFERS", "AVOIDS")) return false
        val preference = fact.fact.target.name
        if (!response.containsMatchIn(preference) || negated.containsMatchIn(preference)) return false
        val stored = when {
            detailed.containsMatchIn(preference) && !concise.containsMatchIn(preference) -> 1
            concise.containsMatchIn(preference) && !detailed.containsMatchIn(preference) -> -1
            else -> return false
        } * if (fact.fact.relation.relationType == "AVOIDS") -1 else 1
        return currentStyle != stored
    }

    fun requestedStyle(query: String): Int? {
        val instructions = query.take(16000)
            .replace(Regex("(?s)```.*?(?:```|$)|~~~.*?(?:~~~|$)"), " ")
            .replace(Regex("(?m)^\\s*>.*$"), " ")
            .replace(Regex("`[^`]*`|\"[^\"]*\"|“[^”]*”"), " ")
        return directive.findAll(instructions).mapNotNull { match ->
            val text = match.value
            if (negated.containsMatchIn(text)) return@mapNotNull null
            val long = detailed.findAll(text).lastOrNull()
            val short = concise.findAll(text).lastOrNull()
            // A historical preference can itself contain a style word. Other history
            // questions still honor an explicit current instruction to explain in detail.
            val preference = Regex("(?i)\\b(?:preferences?|habits?|defaults?)\\b").find(text)
            val firstStyle = listOfNotNull(long?.range?.first, short?.range?.first).minOrNull()
            if (preference != null && firstStyle != null && firstStyle > preference.range.first && MemoryRecallPolicy.requestsHistory(text) && !Regex("(?i)\\b(?:in detail|briefly|concisely|step[ -]by[ -]step)\\b").containsMatchIn(text)) return@mapNotNull null
            when {
                long == null && short == null -> null
                short == null || long != null && long.range.first > short.range.first -> 1
                else -> -1
            }
        }.lastOrNull()
    }
}
