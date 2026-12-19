package dev.chungjungsoo.gptmobile.data.research

/** Report validity, retained evidence and requested task coverage are independent completion gates. */
internal data class ResearchCompletionAssessment(
    val readableWorks: Int,
    val sourceGoalMet: Boolean,
    val questionsCovered: Boolean,
    val independentReviewMet: Boolean,
    val noPendingStage: Boolean,
    val reportAccepted: Boolean,
    val reportAttached: Boolean
) {
    val complete: Boolean get() = readableWorks > 0 && sourceGoalMet && questionsCovered && independentReviewMet && noPendingStage && reportAccepted && reportAttached
}

internal fun assessResearchCompletion(
    snapshot: ResearchSnapshot?,
    sourceGoal: Int,
    independentReviewRequired: Boolean,
    reportAccepted: Boolean,
    reportAttached: Boolean,
    automaticSourceGoal: Boolean = false
): ResearchCompletionAssessment {
    val sources = snapshot?.sources.orEmpty()
    val questions = snapshot?.questionPlan.orEmpty().ifEmpty { snapshot?.questions.orEmpty().mapIndexed { index, text -> ResearchQuestion("Q${index + 1}", text) } }
    val coverage = assessResearchCoverage(questions, snapshot?.claims.orEmpty(), sources, independentReviewRequired)
    val readable = sources.readableWorkCount()
    return ResearchCompletionAssessment(
        readableWorks = readable,
        sourceGoalMet = readable >= sourceGoal.coerceAtLeast(1) || automaticSourceGoal && readable > 0 && coverage.complete,
        questionsCovered = coverage.complete,
        independentReviewMet = !independentReviewRequired || coverage.independentReviewRequiredQuestionIds.isEmpty() && coverage.complete,
        noPendingStage = snapshot != null && snapshot.deferredStage == null && snapshot.complete,
        reportAccepted = reportAccepted,
        reportAttached = reportAttached
    )
}
