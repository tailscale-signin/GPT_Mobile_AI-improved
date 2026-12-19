package dev.chungjungsoo.gptmobile.data.agent.tool

/** Optional PRO discovery and presentation guidance. Sources remain subject to evidence checks. */
internal object ProResearchPresentation {
    private val speculation = Regex("""(?i)\b(?:speculat\w*|theor\w*|predic\w*|forecast\w*|likely|future|outlook|why|causes?|implications?|analysis|analy[sz]e)\b""")
    private val event = Regex("""(?i)\b(?:death|dead|died|incident|event|investigation)\b""")

    fun directions(task: String, existing: List<String>): List<String> {
        if (existing.isEmpty()) return existing
        val extra = buildList {
            add("established specialist blogs expert commentary analysis")
            if (speculation.containsMatchIn(task) || event.containsMatchIn(task)) {
                add("reported theories uncertainty expert responses evidence against")
            }
        }
        return existing.take(2) + extra + existing.drop(2)
    }

    fun guidance(task: String): String = buildString {
        append("For PRO, cover all distinct relevant findings in the retained evidence, including useful specialist blogs and established commentators when available. ")
        append("Assess expertise, attribution and original reporting; popularity alone does not establish reliability. Cite commentary as opinion and link primary evidence for factual claims. ")
        append("Organize the answer with a direct summary, descriptive headings, concise paragraphs and tables for useful comparisons. Avoid repeating the same fact across sources. ")
        if (speculation.containsMatchIn(task) || event.containsMatchIn(task)) {
            append("Where relevant, include a clearly labeled discussion of reported theories or plausible interpretations, their supporting and opposing evidence, attribution and uncertainty. Never present speculation as established fact or invent motives or medical causes. ")
        }
        append("Respect explicit brevity and format requests.\n")
    }
}
