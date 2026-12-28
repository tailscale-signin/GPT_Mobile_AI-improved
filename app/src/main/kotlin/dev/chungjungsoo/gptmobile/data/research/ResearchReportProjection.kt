package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.model.AnswerDatasetProjection
import dev.chungjungsoo.gptmobile.data.research.delivery.ResearchReportReferences
import dev.chungjungsoo.gptmobile.data.research.feature.ResearchArchiveIngestor

internal fun SavedResearchReport.document(): ResearchReportDocument {
    require(receipt.matchesRevision(text)) { "Research report revision changed" }
    require(snapshot.rootWorkId.isBlank() || snapshot.rootWorkId == rootWorkId)
    require(snapshot.taskChatId == 0 || snapshot.taskChatId == chatId)
    val works = snapshot.sources.readableWorkCount()
    val goal = snapshot.targetSources
    val registered = receipt.sourceIds.toSet()
    val byId = snapshot.sources.groupBy { it.id }.mapValues { it.value.singleOrNull() }
    val unresolved = registered.count { byId[it] == null }
    val finished = complete && receipt.accepted && works >= goal.coerceAtLeast(1) && unresolved == 0
    val summary = if (finished) "Complete" else "Partial report"
    val count = if (goal > 0) "$works of $goal sources read" else "$works sources read"
    val limitations = buildList {
        if (works < goal) add("The source target was not met. ${goal - works} more distinct sources are needed.")
        if (!receipt.accepted) add("This revision did not pass all report checks.")
        if (unresolved > 0) add("Saved evidence is missing or ambiguous for $unresolved references.")
        if (!finished && isEmpty()) add("Some research requirements remain open.")
        if (!receipt.semanticCoverageVerified) add("Passage checks do not verify every conclusion in this report.")
    }
    val claims = receipt.claimIds.toSet()
    val checks = snapshot.claims.filter { researchHash(it.sourceId + it.text + it.quote) in claims }.distinct().map { claim ->
        val source = byId[claim.sourceId]?.takeIf { it.id in registered }
        val question = snapshot.questionPlan.singleOrNull { it.id == claim.questionId }
        val verification = researchClaimVerification(claim, source, question)
        val anchored = verification.quoteAnchoring == ResearchVerificationState.VERIFIED
        val verdict = when {
            !anchored || claim.reviewInvocationId.isBlank() -> "Unchecked"
            source?.isRetracted == true || verification.relevance == "Irrelevant" || verification.sourceSuitability == ResearchRequirementResult.UNSUITABLE -> "Insufficient"
            claim.verdict in setOf("Supported", "Contradicted", "Insufficient") -> claim.verdict
            else -> "Unchecked"
        }
        ReportCheck(
            sourceId = claim.sourceId,
            text = claim.text,
            result = verdict,
            quote = claim.quote.takeIf { anchored },
            independent = verdict != "Unchecked" && verification.independentReview == ResearchVerificationState.VERIFIED,
            rationale = claim.rationale.takeIf { anchored }.orEmpty(),
            counterEvidence = claim.counterEvidence.takeIf { anchored }.orEmpty()
        )
    }
    val sources = snapshot.sources.filter { it.id in registered || it.readable }.map { source ->
        val state = when {
            source.isRetracted == true -> "Retraction reported"
            !source.readable -> "Unread lead"
            source.isPreprint == true -> "Preprint"
            else -> source.status
        }
        ReportReference(
            id = source.id,
            title = source.title.ifBlank { source.host.ifBlank { source.id } },
            url = source.url.takeIf { ResearchArchiveIngestor.publicUrl(it) },
            description = if (source.id in registered) state else "$state · Outside the report packet",
            passage = if (source.readable) (listOf(source.passage) + source.supportingExcerpts.toSortedMap().values).joinToString("\n\n…\n\n") else "",
            version = capturedResearchVersion(source),
            published = source.publishedAt.ifBlank { source.publicationYear?.toString().orEmpty() },
            registered = source.id in registered
        )
    }
    return ResearchReportDocument(
        title = question,
        status = "$summary · v$revision · $count",
        revisionId = receipt.revisionId,
        blocks = reportBlocks(AnswerDatasetProjection.markdown(ResearchReportReferences.normalize(text))),
        limitations = limitations,
        sources = sources,
        checks = checks
    )
}
