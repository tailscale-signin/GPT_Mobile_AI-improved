package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.model.ResearchReviewRequirement
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileMode
import dev.chungjungsoo.gptmobile.data.research.AcceptedResearchTask
import dev.chungjungsoo.gptmobile.data.research.ResearchAcceptedRoute
import dev.chungjungsoo.gptmobile.data.research.ResearchAttemptState
import dev.chungjungsoo.gptmobile.data.research.ResearchClaim
import dev.chungjungsoo.gptmobile.data.research.ResearchExecutionRecord
import dev.chungjungsoo.gptmobile.data.research.ResearchIntelligencePolicy
import dev.chungjungsoo.gptmobile.data.research.ResearchNextAction
import dev.chungjungsoo.gptmobile.data.research.ResearchQuestion
import dev.chungjungsoo.gptmobile.data.research.ResearchSession
import dev.chungjungsoo.gptmobile.data.research.ResearchSource
import dev.chungjungsoo.gptmobile.data.research.ResearchVerificationState
import dev.chungjungsoo.gptmobile.data.research.assessResearchCoverage
import dev.chungjungsoo.gptmobile.data.research.researchClaimMatchesCapture
import dev.chungjungsoo.gptmobile.data.research.researchIndependentReviewStatus

internal enum class ResearchRunStage(val shortName: String, val heading: String) {
    SEARCH("Search", "Finding sources"),
    READ("Read", "Reading sources"),
    COMPARE("Compare", "Comparing evidence"),
    WRITE("Write", "Writing the report"),
    CHECK("Check", "Checking the report")
}

internal fun ResearchAttemptState.runStage() = when (this) {
    ResearchAttemptState.SEARCHING -> ResearchRunStage.SEARCH
    ResearchAttemptState.FETCHING -> ResearchRunStage.READ
    ResearchAttemptState.ANALYZING -> ResearchRunStage.COMPARE
    ResearchAttemptState.SYNTHESIZING -> ResearchRunStage.WRITE
    ResearchAttemptState.VALIDATING -> ResearchRunStage.CHECK
    else -> null
}

internal fun ResearchAcceptedRoute.routeName(profiles: Map<String, String>): String = when (selection.mode) {
    RetrievalProfileMode.GATEWAY -> "Gateway"
    RetrievalProfileMode.ACTIVE_CHAT -> "Chat profile"
    RetrievalProfileMode.DEVICE_LOCAL -> "On device"
    RetrievalProfileMode.SAVED_PROFILE -> profiles[profileUid] ?: "Saved profile unavailable"
}

internal fun ResearchExecutionRecord.runNotice(paused: Boolean, now: Long): String? = when {
    attempt.nextAction == ResearchNextAction.RECONCILE_REQUESTS ->
        "The provider may have accepted a request. Review it before authorizing another attempt."
    requiresFreshDraft(now) -> if (attempt.state == ResearchAttemptState.CANCELLED) {
        "This run was stopped. Start again with a new draft and time limit."
    } else {
        "The time limit has passed. Review a new draft to authorize more work."
    }
    attempt.state == ResearchAttemptState.FAILED_DELIVERY ->
        "Writing stopped. Retained evidence is available for another writing attempt."
    attempt.state == ResearchAttemptState.FAILED_NO_EVIDENCE ->
        "No readable evidence was found. Try a narrower question or check source access."
    attempt.state == ResearchAttemptState.PARTIAL ->
        "The report has limited coverage. Review open questions and conflicting evidence before using the findings."
    paused && !attempt.state.terminal -> "Current requests can finish. Pausing does not extend the deadline."
    attempt.state == ResearchAttemptState.WAITING_RESOURCE -> "Waiting for the shared resource to become available."
    attempt.state == ResearchAttemptState.WAITING_PROVIDER_LIMIT -> "Waiting for the provider limit to reset. The time limit still applies."
    attempt.state == ResearchAttemptState.COMPLETED -> null
    else -> researchFailureAction(attempt.blockedReason)
}

internal fun AcceptedResearchTask.ownsSession(session: ResearchSession): Boolean {
    val snapshot = session.snapshot
    return session.chatId == chatId &&
        (snapshot.taskChatId == 0 || snapshot.taskChatId == chatId) &&
        (snapshot.taskId.isBlank() || snapshot.taskId == taskId) &&
        (snapshot.originatingUserMessageId == 0 || snapshot.originatingUserMessageId == originatingUserMessageId) &&
        snapshot.rootWorkId.ifBlank { session.turnId } == rootWorkId
}

internal data class ResearchRunEvidence(
    val questions: List<ResearchQuestion>,
    val covered: Set<String>,
    val awaitingReview: Set<String>,
    val missingMetadata: Set<String>,
    val finding: Pair<ResearchClaim, ResearchSource>?,
    val sources: List<ResearchSource>
)

/** IDs may repeat across profiles. Bind the passage inside the contributing session first.
 * Newer saved scope revisions take precedence over the original draft, even after a restart. */
internal fun projectResearchRunEvidence(
    accepted: AcceptedResearchTask,
    sessions: List<ResearchSession>,
    policy: ResearchIntelligencePolicy?
): ResearchRunEvidence {
    val snapshots = sessions.filter(accepted::ownsSession).map { it.snapshot }.sortedByDescending { it.updatedAt }
    val plan = snapshots.filter { it.questionPlan.isNotEmpty() }.maxByOrNull { it.questionScopeRevision }
    val questions = plan?.questionPlan ?: accepted.reviewedPlan?.questions.orEmpty().map { ResearchQuestion(it.id, it.text) }
    val covered = mutableSetOf<String>()
    val awaitingReview = mutableSetOf<String>()
    val metadata = mutableSetOf<String>()
    val independent = policy?.reviewRequirement == ResearchReviewRequirement.REQUIRED_INDEPENDENT
    var finding: Pair<ResearchClaim, ResearchSource>? = null
    for (snapshot in snapshots) {
        val local = snapshot.questionPlan.associateBy { it.id }
        val applicable = questions.filter { local[it.id]?.text == it.text }
        val coverage = assessResearchCoverage(applicable, snapshot.claims, snapshot.sources, independent)
        covered += coverage.coveredQuestionIds
        awaitingReview += coverage.independentReviewRequiredQuestionIds
        metadata += coverage.metadataRequiredQuestionIds
        if (finding == null) {
            val claim = coverage.relevantClaims.lastOrNull {
                it.questionId in coverage.coveredQuestionIds &&
                    (!independent || researchIndependentReviewStatus(it) == ResearchVerificationState.VERIFIED)
            }
            if (claim != null) {
                val source = snapshot.sources.firstOrNull { researchClaimMatchesCapture(claim, it) }
                if (source != null) finding = claim to source
            }
        }
    }
    return ResearchRunEvidence(
        questions,
        covered,
        awaitingReview - covered,
        metadata - covered,
        finding,
        snapshots.flatMap { it.sources }.sortedByDescending { it.retrievedAt }
    )
}
