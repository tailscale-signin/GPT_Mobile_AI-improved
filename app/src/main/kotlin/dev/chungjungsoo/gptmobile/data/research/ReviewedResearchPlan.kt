package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection
import kotlinx.serialization.Serializable

/** Only this closed set of instructions may enter the writer's trusted prompt. */
@Serializable
enum class ResearchOutputFormat(val label: String, val instruction: String) {
    FULL_REPORT("Full report", "Write a full report. Lead with the answer and cover every reviewed research question, including evidence gaps."),
    DECISION_BRIEF("Decision brief", "Write a concise decision brief. Lead with the recommended action, decisive evidence, tradeoffs and remaining uncertainty. Keep required citations, limitations and references."),
    COMPARISON_TABLE("Comparison table", "Lead with a Markdown comparison table. Compare options against the same criteria, cite each evidence row and mark missing values unknown. Follow with the key tradeoff, limitations and references.")
}

/** Search only the local authorized archive. Bounded terms keep long prompts from issuing unbounded DAO requests. */
internal fun archiveResearchTerms(task: String): List<String> {
    val filler = setOf("the", "and", "for", "from", "into", "are", "how", "why", "with", "please", "what", "about", "this", "give", "compare", "research", "which", "where", "when", "does", "that", "can", "find", "their", "have", "evidence", "sources")
    val terms = Regex("""[\p{L}\p{N}][\p{L}\p{N}.-]*""").findAll(task)
        .map { it.value.trimEnd('.', '-').lowercase() }
        .filter { it.length in 2..64 && it !in filler }
        .distinct().toList()
    if (terms.size <= 8) return terms
    return (0..7).map { terms[(it.toLong() * terms.lastIndex / 7).toInt()] }
}

/** Local, editable suggestions only. No model, tool, attachment or previous chat is consulted. */
fun suggestResearchQuestions(prompt: String): List<ResearchQuestion> {
    val request = prompt.trim().replace(Regex("\\s+"), " ").trimEnd { it.isHighSurrogate() || it in ".!? " }
    val subject = if (request.length <= 360) {
        request
    } else {
        val anchors = archiveResearchTerms(request).joinToString(" ").take(100).trimEnd { it.isHighSurrogate() }
        val first = request.take(125).trimEnd { it.isHighSurrogate() }
        val last = request.takeLast(125).trimStart { it.isLowSurrogate() }
        "$first … $anchors … $last"
    }
    if (subject.isEmpty()) return emptyList()
    val comparison = Regex("(?i)\\b(compare|comparison|versus|vs|between|better|which)\\b").containsMatchIn(request)
    val cause = Regex("(?i)\\b(why|cause|causes|failure|spike|debug)\\b").containsMatchIn(request)
    val angles = when {
        comparison -> listOf("Which criteria matter most?", "How do the options compare on those criteria?", "When would the recommendation change?")
        cause -> listOf("What observations explain the problem?", "Which alternative causes fit the evidence?", "What test would distinguish them?")
        Regex("(?i)\\b(cost|budget|price|pricing|free|license|licensing)\\b").containsMatchIn(request) ->
            listOf("What costs and usage limits are documented?", "Which restrictions or exceptions apply?", "What changes the total cost under the requested conditions?")
        Regex("(?i)\\b(latency|speed|performance|benchmark|fps|memory)\\b").containsMatchIn(request) ->
            listOf("Which measurements match the requested conditions?", "How were the results measured?", "What bottlenecks or conflicting results affect the conclusion?")
        else -> listOf("What does the strongest evidence show?", "Where do sources disagree?", "Which limits or gaps could change the conclusion?")
    }
    return angles.mapIndexed { index, angle -> ResearchQuestion("Q${index + 1}", "$subject — $angle") }
}

@Serializable
data class ReviewedResearchQuestion(val id: String, val text: String)

/** Stored with one accepted turn, never as conversation settings or a grant to access evidence. */
@Serializable
data class ReviewedResearchPlan(
    val questionDigest: String,
    val questions: List<ReviewedResearchQuestion>,
    val format: ResearchOutputFormat
) {
    fun matches(prompt: String): Boolean = questionDigest == researchHash(prompt.trim())

    internal fun contract(prompt: String): ResearchPlanContract {
        require(prompt.isNotBlank() && matches(prompt)) { "The question changed. Review its plan again." }
        require(questions.size in 1..12) { "Select between 1 and 12 research questions." }
        require(questions.all { it.id.matches(Regex("[A-Za-z0-9_-]{1,48}")) && it.text.isNotBlank() && it.text.length <= 500 }) {
            "Each research question needs 1 to 500 characters."
        }
        require(questions.distinctBy { it.id }.size == questions.size && questions.distinctBy { it.text.trim().lowercase() }.size == questions.size) {
            "Keep each research question only once."
        }
        val rows = questions.map { ResearchQuestion(it.id, it.text, "Find evidence for this objective within the original request and its exclusions.") }
        val plan = ResearchPlanContract(rows, rows.map { ResearchQuery("search_${it.id}", ResearchSubject.searchText(it.text), listOf(it.id)) })
        plan.validateTask(prompt)
        require(plan.json().toString().toByteArray().size <= 64 * 1024) { "Shorten the questions to fit the research plan." }
        return plan
    }

    companion object {
        fun approve(prompt: String, rows: List<ResearchQuestion>, format: String): ReviewedResearchPlan {
            val selected = requireNotNull(ResearchOutputFormat.entries.singleOrNull { it.label == format }) { "Choose a report format." }
            return ReviewedResearchPlan(
                researchHash(prompt.trim()),
                rows.map { ReviewedResearchQuestion(it.id, it.text.trim()) },
                selected
            ).also { it.contract(prompt) }
        }
    }
}

/** Two presets share 100 sources. Never silently convert a saved Ultra report to PRO. */
internal fun restoredResearchEffort(saved: IntelligenceEffort?, target: Int): IntelligenceEffort? =
    saved ?: IntelligenceEffort.entries.singleOrNull { MultiSearchResearchSelection().withEffortPreset(it).presetSourceTarget == target }
