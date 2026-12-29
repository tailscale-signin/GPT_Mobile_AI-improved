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

internal fun ResearchExecutionRecord.deliveryGuidance(): String? {
    if (attempt.state !in setOf(ResearchAttemptState.PARTIAL, ResearchAttemptState.FAILED_NO_EVIDENCE, ResearchAttemptState.FAILED_DELIVERY)) return null
    return dev.chungjungsoo.gptmobile.data.research.delivery.ResearchStatusReport.recoveryMessage(attempt.blockedReason)
}

internal fun ResearchExecutionRecord.runNotice(paused: Boolean, now: Long): String? = when {
    attempt.nextAction == ResearchNextAction.RECONCILE_REQUESTS ->
        "The provider may have accepted a request. Review it before authorizing another attempt."
    requiresFreshDraft(now) -> if (attempt.state == ResearchAttemptState.CANCELLED) {
        "This run was stopped. Start again with a new draft and time limit."
    } else {
        "The time limit has passed. Review a new draft to authorize more work."
    }
    deliveryGuidance() != null -> deliveryGuidance()
    attempt.state == ResearchAttemptState.FAILED_DELIVERY ->
        "Writing stopped. Retry writing starts a fresh time window with saved evidence and the remaining budget."
    attempt.state == ResearchAttemptState.FAILED_NO_EVIDENCE ->
        "No readable evidence was found. Try a narrower question or check source access."
    attempt.state == ResearchAttemptState.PARTIAL ->
        "The report has limited coverage. Review open questions and conflicting evidence before using the findings."
    paused && !attempt.state.terminal -> "Current requests can finish. Pausing does not extend the deadline."
    attempt.state == ResearchAttemptState.WAITING_RESOURCE -> "Waiting for the shared resource to become available."
    attempt.state == ResearchAttemptState.WAITING_PROVIDER_LIMIT -> "Waiting for the provider limit to reset. The time limit still applies."
    !attempt.state.terminal && writingRetryAtMillis() != null ->
        "Writing from saved evidence. No new searches will run."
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
    val reviewed = accepted.reviewedPlan?.questions?.associate { it.id to it.text }
    // A newer contributor cannot replace the approved questions by reusing their IDs.
    // Only an explicit saved scope revision can narrow the original plan.
    val plan = snapshots.filter { snapshot ->
        val rows = snapshot.questionPlan
        rows.isNotEmpty() &&
            rows.distinctBy { it.id }.size == rows.size &&
            (reviewed == null || rows.all { reviewed[it.id] == it.text } && (snapshot.questionScopeRevision > 0 || rows.size == reviewed.size))
    }.maxByOrNull { it.questionScopeRevision }
    val questions = plan?.questionPlan ?: reviewed.orEmpty().map { ResearchQuestion(it.key, it.value) }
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

/** Session siblings may reference the same saved work. Count its furthest verified progress once. */
internal fun researchTextProgress(sources: Collection<ResearchSource>): String? {
    val selected = sources.asSequence().filter { it.readable && it.isRetracted != true && it.savedCharacters > 0 }
        .sortedByDescending { it.analyzedCharacters }
        .distinctBy { it.equivalenceGroup.ifBlank { it.canonicalUrl } }
        .toList()
    if (selected.isEmpty()) return null
    val saved = selected.sumOf { it.savedCharacters.toLong() }
    val analyzed = selected.sumOf { it.analyzedCharacters.toLong() }
    return "$saved characters saved · $analyzed analyzed"
}

internal data class CompactResearchEvidence(val counts: ResearchProgressCounts, val finding: String?)

/** Resolve the same finding as the monitor. Bind every claim locally before combining counters. */
internal fun compactResearchEvidence(
    accepted: AcceptedResearchTask,
    sessions: List<ResearchSession>,
    policy: ResearchIntelligencePolicy?
): CompactResearchEvidence? {
    val owned = sessions.filter(accepted::ownsSession)
    val first = owned.firstOrNull()?.snapshot ?: return null
    val evidence = projectResearchRunEvidence(accepted, owned, policy)
    val questions = evidence.questions.associate { it.id to it.text }
    val bound = owned.flatMap { session ->
        val local = session.snapshot
        val localQuestions = local.questionPlan.associate { it.id to it.text }
        val captures = local.sources.groupBy { it.id }
        local.claims.filter { claim ->
            val question = questions[claim.questionId]
            question != null &&
                localQuestions[claim.questionId] == question &&
                captures[claim.sourceId].orEmpty().any { it.readable && researchClaimMatchesCapture(claim, it) }
        }
    }
    val counts = researchProgressCounts(first.copy(sources = evidence.sources, claims = bound))
    return CompactResearchEvidence(counts, evidence.finding?.first?.text?.take(400))
}
