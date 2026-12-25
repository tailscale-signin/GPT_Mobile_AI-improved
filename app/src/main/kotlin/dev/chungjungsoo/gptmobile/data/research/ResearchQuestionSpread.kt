package dev.chungjungsoo.gptmobile.data.research

/** Give distinct unanswered questions an early reading opportunity. This never credits coverage. */
internal class ResearchQuestionSpread(questions: Map<String, Set<String>>) {
    private val targets: Map<String, Set<String>>

    init {
        val occurrences = questions.values.flatten().groupingBy { it }.eachCount()
        targets = questions.mapValues { (_, terms) -> terms.filterTo(hashSetOf()) { occurrences[it] == 1 } }
            .filterValues { it.isNotEmpty() }
    }

    fun matches(terms: Set<String>): Set<String> = targets.filterValues { target ->
        // Common subject words alone cannot distinguish two parts of the same request.
        target.count { it in terms } >= minOf(2, target.size)
    }.keys

    fun <T> prioritize(ranked: List<T>, matches: (T) -> Set<String>): List<T> {
        if (ranked.size <= 2 || targets.isEmpty()) return ranked
        val served = matches(ranked.first()).toMutableSet()
        val (newQuestions, others) = ranked.drop(1).partition { served.addAll(matches(it)) }
        return listOf(ranked.first()) + newQuestions + others
    }
}
