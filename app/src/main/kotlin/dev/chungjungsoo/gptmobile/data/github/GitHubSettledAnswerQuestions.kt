package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Optional answer questions cannot reopen a target or intake already proved for this accepted task. */
internal object GitHubSettledAnswerQuestions {
    enum class Scope { TARGET, COHORT }
    private val whitespace = Regex("\\s+")
    private const val PULL = "(?:PR|pull request) #?[1-9][0-9]*"
    private val targetChoices = Regex(
        """(?i)Should (?:the )?(?:fixes|changes|implementation|work) target $PULL(?:, $PULL)*,? or (?:$PULL|a new branch|a newly published branch)\?"""
    )
    private val targetQuestion = Regex(
        """(?i)Which (?:PR|pull request)(?: branch)? should (?:I|we) use for (?:the )?(?:fixes|changes|implementation|work)\?"""
    )
    private val cohortQuestion = Regex(
        """(?i)Which (?:observed |frozen |accepted )?(?:open )?issue cohort should be used for (?:closure verification|the fixes|this task)\?"""
    )

    fun selectionScope(question: String): Scope? {
        if (question.length > 512) return null
        val normalized = question.trim().replace(whitespace, " ")
        return when {
            targetQuestion.matches(normalized) || targetChoices.matches(normalized) -> Scope.TARGET
            cohortQuestion.matches(normalized) -> Scope.COHORT
            else -> null
        }
    }

    fun unresolved(
        questions: List<String>,
        task: String,
        contract: JsonObject?,
        receipts: Map<String, JsonObject>,
        issueWork: GitHubIssueRemediation.Context?
    ): List<String> {
        val candidates = questions.map(::selectionScope)
        if (candidates.all { it == null }) return questions
        val accepted = GitHubTaskTarget.project(contract, null) ?: return questions
        if (accepted["selector"] != JsonPrimitive("LATEST_OPEN_PR")) return questions
        // Presentation must not hide an unsettled execution or a consent decision.
        if (receipts.values.any {
                GitHubExecutionLedger.receiptState(it) in setOf(
                    GitHubExecutionLedger.ReceiptState.UNKNOWN_OUTCOME,
                    GitHubExecutionLedger.ReceiptState.DISPATCHED,
                    GitHubExecutionLedger.ReceiptState.WAITING_FOR_APPROVAL
                )
            }
        ) {
            return questions
        }
        val binding = accepted.text("binding")
        val repository = accepted.text("repository")
        val source = GitHubReviewComparison.taskSourceBinding(task, receipts, repository = repository, binding = binding) ?: return questions
        if ("additional_read_sources" in source) return questions
        val target = GitHubTaskTarget.project(contract, source)?.takeIf {
            it["state"] == JsonPrimitive("BOUND") && it["source"] == JsonPrimitive("VERIFIED_PULL_SELECTION")
        } ?: return questions
        if (GitHubSettledTargetTool.answer(target)?.get("authority_granted") != JsonPrimitive(false)) return questions
        val cohortSettled = issueWork?.cohort?.let { cohort ->
            if (!GitHubIssueRemediation.valid(cohort, task, binding, repository)) return@let false
            val ids = (cohort["inventory_receipt_ids"] as? JsonArray).orEmpty()
                .mapNotNull { (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.contentOrNull }
            if (ids.isEmpty() || ids.distinct().size != ids.size || ids.any { it !in receipts }) return@let false
            val frozen = GitHubIssueRemediation.freeze(task, binding, repository, ids.associateWith(receipts::getValue))
            // Match the same compatibility rule as the issue acceptance owner.
            if (cohort["work_kind"] == null) frozen?.filterKeys { it !in setOf("work_kind", "closure_policy") } == cohort else frozen == cohort
        } == true
        if (Scope.COHORT in candidates && !cohortSettled) return questions
        return questions.filterIndexed { index, _ ->
            candidates[index] == null
        }
    }

    private fun JsonObject.text(key: String): String = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
