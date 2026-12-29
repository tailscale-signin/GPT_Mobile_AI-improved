package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.database.entity.CombinedModelResponse
import kotlinx.serialization.Serializable

@Serializable
data class CombinedAnswerCheck(
    val id: String,
    val category: String,
    val result: String,
    val material: Boolean = false,
    val claimIds: Set<String> = emptySet(),
    val message: String = ""
)

internal data class CombinedFinalAssessment(
    val checks: List<CombinedAnswerCheck>,
    val decisions: List<CombinedClaimReview>,
    val receipts: List<CombinedVerificationReceipt>,
    val supportEdges: List<CombinedSupportEdge>,
    val verificationNeeds: List<CombinedVerificationNeed>,
    val coverage: CombinedCoverageSummary = CombinedCoverageSummary(),
    val unlinkedDeclarations: Int = 0
) {
    val issues: List<String> get() = checks.filter { it.result in setOf("FAIL", "NEEDS_VERIFICATION") }.map { it.id }.distinct()
    val correctionRequired: Boolean get() = checks.any { it.material && it.result == "FAIL" }
    val requiredFailures: List<String> get() = checks.filter { it.result == "FAIL" && (it.material || it.category in setOf("REQUEST", "SCOPE", "RESEARCH_SCOPE")) }.map { it.id }
    val hardFailures: List<String> get() = checks.filter { it.result == "FAIL" }.map { it.id }
}

/** Live delivery uses the same claim inventory as synthesis; no independent, unenforced sidecar. */
internal object CombinedFinalCheck {
    private fun duplicateStructureChecks(answer: String): List<CombinedAnswerCheck> {
        val checks = mutableListOf<CombinedAnswerCheck>()
        val paragraphs = answer.split(Regex("\\n\\s*\\n+"))
            .map { CombinedContentCoverage.normalized(it) }
            .filter { it.split(' ').size >= 12 }
        if (paragraphs.size != paragraphs.distinct().size) {
            checks += CombinedAnswerCheck(
                "DUPLICATE_FINAL_PARAGRAPH",
                "STRUCTURE",
                "FAIL",
                material = true,
                message = "The final answer repeats a substantive paragraph."
            )
        }
        val headings = Regex("(?m)^\\s{0,3}#{1,6}\\s+(.+?)\\s*#*\\s*$")
            .findAll(answer)
            .map { CombinedContentCoverage.normalized(it.groupValues[1]) }
            .filter(String::isNotBlank)
            .toList()
        if (headings.size != headings.distinct().size) {
            checks += CombinedAnswerCheck(
                "DUPLICATE_FINAL_HEADING",
                "STRUCTURE",
                "FAIL",
                material = true,
                message = "The final answer repeats a section heading."
            )
        }
        return checks
    }

    private fun sentencesWithSpans(answer: String, start: Int = 0, end: Int = answer.length, scoped: Boolean = false): List<Pair<String, CombinedCoverageLink>> {
        val body = answer.substring(start, end)
        if (scoped) return CombinedSourceClaims.units(body).map { unit -> unit.text to CombinedCoverageLink(start + unit.start, start + unit.end, dev.chungjungsoo.gptmobile.data.research.researchHash(body.substring(unit.start, unit.end))) }
        var cursor = 0
        val spans = CombinedTextSpanIndex(body)
        return CombinedContentCoverage.sentences(body).mapNotNull { text ->
            val span = spans.find(text, cursor) ?: return@mapNotNull null
            cursor = span.endUtf16
            text to span.copy(startUtf16 = start + span.startUtf16, endUtf16 = start + span.endUtf16)
        }
    }

    fun check(
        answer: String,
        sources: List<CombinedModelResponse>,
        evidence: CombinedEvidenceLedger,
        policy: CombinedAnswerPolicy,
        passages: List<CombinedPassageRecord> = emptyList(),
        declarations: List<CombinedClaimReview> = emptyList(),
        revisionId: String = "",
        verification: CombinedEvidenceVerifier.Window = CombinedEvidenceVerifier.Window()
    ): CombinedFinalAssessment {
        val checks = mutableListOf<CombinedAnswerCheck>()
        checks += duplicateStructureChecks(answer)
        if (AnswerCompletionChecks.conflictingRecommendations(answer)) {
            checks += CombinedAnswerCheck("CONFLICTING_RECOMMENDATIONS", "CONSISTENCY", "FAIL", material = true, message = "Attribute opposing recommendations to their sources and state any conditions that distinguish them.")
        }
        dev.chungjungsoo.gptmobile.data.model.NumericalClaimCheck.failure(answer)?.let { failure ->
            checks += CombinedAnswerCheck(failure, "CONSISTENCY", "FAIL", material = true, message = "The stated result disagrees with the supplied operands. Recalculate the value or correct the comparison.")
        }
        // Match a global retrieval statement, not an attributed contributor's
        // failure ("Profile A could not retrieve any sources").
        val sourceDenial = Regex("(?i)^(?:(?:I|we|the synthesis)\\s+)?(?:no (?:live |external |online )?sources? (?:were |was )?(?:retriev\\w*|available)|(?:could not|unable to) (?:retrieve|access|find) any (?:live |external )?sources?)")
        val deniesSources = sentencesWithSpans(answer).any { (text, _) -> sourceDenial.containsMatchIn(text.trim()) }
        if (deniesSources && evidence.records.any { it.retainedExcerpts.any { excerpt -> excerpt.readable } }) {
            checks += CombinedAnswerCheck(
                "SOURCE_STATUS_CONTRADICTS_EVIDENCE",
                "EVIDENCE",
                "FAIL",
                material = true,
                message = "Describe retrieval per source; a URL alone does not establish successful retrieval."
            )
        }
        val receipts = mutableListOf<CombinedVerificationReceipt>()
        val edges = mutableListOf<CombinedSupportEdge>()
        val needs = mutableListOf<CombinedVerificationNeed>()
        if (policy.requiresOfficialPrices) checks += CombinedPricingContract.check(answer, evidence, policy)
        val contracts = policy.violations(answer)
        checks += CombinedAnswerCheck("ANSWER_CONTRACT", "REQUEST", if (contracts.isEmpty()) "PASS" else "FAIL", message = contracts.joinToString(", "))
        checks += contracts.map { CombinedAnswerCheck(it, "REQUEST", "FAIL", material = it == "TASK_SUBJECT_MISMATCH") }
        if (policy.repeatsProse(answer)) {
            checks += CombinedAnswerCheck("DUPLICATE_SENTENCES", "LAYOUT", "NOTE")
        }
        if (policy.task?.historicalSurvey == true && (policy.targetWords ?: policy.maximumWords ?: 500) >= 150) {
            val available = sources.flatMap { CombinedContentCoverage.sentences(it.content) }.filter(CombinedHistoryOutline::substantive).flatMap { CombinedHistoryOutline.periods(it) }.toSet()
            val covered = CombinedHistoryOutline.periods(answer)
            (available - covered).forEach { period ->
                checks += CombinedAnswerCheck("TASK_COVERAGE_UNMET:${CombinedHistoryOutline.labels[period]}", "SCOPE", "FAIL", true, message = "Retained contributions cover this requested historical period, but the answer does not.")
            }
        }
        val completeInventory = CombinedClaimSemantics.records(sources)
        val inventory = CombinedEditorialInventory.select(
            completeInventory,
            policy.task?.request.orEmpty(),
            policy
        )
        val index = CombinedContentIndexes.get(sources)
        val byId = index.byId
        val scoped = sources.any { it.claimExtractionVersion >= 2 }
        val destinations = if (passages.isEmpty()) sentencesWithSpans(answer, scoped = scoped) else passages.filter { it.matches(answer) }.flatMap { sentencesWithSpans(answer, it.start, it.end, scoped) }
        if (passages.any { !it.matches(answer) }) checks += CombinedAnswerCheck("STALE_PASSAGE_REVISION", "PROVENANCE", "FAIL", true)

        val sourceAssessments = inventory.associate { claim -> claim.id to CombinedEvidenceVerifier.assessClaim(claim, evidence, verification) }
        val mappingClaims = inventory.flatMapTo(linkedSetOf()) { claim ->
            claim.candidateIds + claim.id + claim.canonicalId
        }
        val mapping = CombinedAnswerMappings.get(answer, sources, mappingClaims)
        val mapped = mapping.claims.associateBy { it.claimId }
        val matches = inventory.associate { claim -> claim.id to mapped[claim.id]?.takeIf { it.fullyLinked }?.links.orEmpty() }

        val corrections = inventory.associate { claim ->
            claim.id to if (sourceAssessments[claim.id]?.result == "CONFLICTING_PASSAGES") {
                destinations.filter { (text, _) ->
                    CombinedClaimMatcher.possibleConflict(CombinedClaimMatcher.fingerprint(claim.proposition), CombinedClaimMatcher.fingerprint(text)) &&
                        CombinedEvidenceVerifier.assess(claim.id, text, evidence, window = verification).result == "TEXT_SUPPORTED_WITH_LIMITS"
                }.map { it.second }
            } else {
                emptyList()
            }
        }
        val destinationPrints by lazy { destinations.map { (text, _) -> CombinedClaimMatcher.fingerprint(text) } }
        val coverage = CombinedCoverageModel.assess(
            answer,
            completeInventory,
            { index.fingerprints[it.proposition] ?: CombinedClaimMatcher.fingerprint(it.proposition) },
            linked = matches.filterValues { it.isNotEmpty() }.keys + corrections.filterValues { it.isNotEmpty() }.keys,
            answerWords = policy.maximumWords ?: policy.targetWords,
            singleExample = policy.singleExample
        )
        val reviewed = declarations.map { declaration ->
            val claim = byId[declaration.claimId]
            val correctedOrDisputed = if (claim != null && declaration.disposition in setOf("CORRECTED", "DISPUTED")) {
                destinations.filter { (text, _) ->
                    val aligned = CombinedClaimMatcher.fingerprint(claim.proposition).terms.intersect(CombinedClaimMatcher.fingerprint(text).terms).size >= 3
                    if (declaration.disposition == "CORRECTED") {
                        aligned &&
                            sourceAssessments[claim.id]?.result == "CONFLICTING_PASSAGES" &&
                            CombinedEvidenceVerifier.assess(claim.id, text, evidence, window = verification).result == "TEXT_SUPPORTED_WITH_LIMITS"
                    } else {
                        aligned &&
                            CombinedClaimMatcher.relationRolesCompatible(CombinedClaimMatcher.fingerprint(claim.proposition), CombinedClaimMatcher.fingerprint(text)) &&
                            Regex("(?i)\\b(?:disputed|claims?|asserted|reported|disagree|contradict|uncertain)\\b").containsMatchIn(text)
                    }
                }.map { it.second }
            } else {
                emptyList()
            }
            val outputs = (claim?.let { matches[it.id] }.orEmpty() + correctedOrDisputed).distinct().filter { span ->
                declaration.finalQuote.isBlank() ||
                    answer.substring(span.startUtf16, span.endUtf16).contains(declaration.finalQuote) ||
                    answer.lastIndexOf(declaration.finalQuote, span.startUtf16).let { quoteStart -> quoteStart >= 0 && quoteStart + declaration.finalQuote.length >= span.endUtf16 }
            }
            val linksRequired = declaration.disposition in setOf("INCLUDED", "MERGED", "QUALIFIED", "DISPUTED", "CORRECTED")
            if (claim == null || linksRequired && outputs.isEmpty() || declaration.disposition == "MERGED" && declaration.finalQuote.isBlank()) {
                val issue = if (claim == null) "UNKNOWN_CLAIM_DECISION:${declaration.claimId}" else "UNTRUTHFUL_${declaration.disposition}_DISPOSITION:${declaration.claimId}"
                checks += CombinedAnswerCheck(issue, "FAIRNESS", "FAIL", claimIds = setOf(declaration.claimId))
                declaration.copy(disposition = "UNRESOLVED", semanticStatus = "UNESTABLISHED", failedChecks = listOf(issue))
            } else if (linksRequired) {
                declaration.copy(finalSpans = outputs, semanticStatus = "CONSERVATIVE_PROPOSITION_AND_QUALIFIER_CHECKED")
            } else if (declaration.disposition == "OMITTED_DUPLICATE" &&
                claim != null &&
                completeInventory.none { other ->
                    other.id != claim.id &&
                        CombinedClaimMatcher.match(claim.proposition, other.proposition) >= CombinedClaimMatcher.Match.PARAPHRASE &&
                        CombinedClaimMatcher.match(other.proposition, claim.proposition) >= CombinedClaimMatcher.Match.PARAPHRASE
                } &&
                claim.candidateIds.size < 2
            ) {
                val issue = "UNESTABLISHED_DUPLICATE_EXCLUSION:${declaration.claimId}"
                checks += CombinedAnswerCheck(issue, "FAIRNESS", "FAIL", claimIds = setOf(declaration.claimId))
                declaration.copy(disposition = "UNRESOLVED", semanticStatus = "UNESTABLISHED", failedChecks = listOf(issue))
            } else {
                declaration.copy(semanticStatus = "REASON_RECORDED_NOT_FACTUALLY_CERTIFIED")
            }
        }.toMutableList()
        // The writer names the points it used in each passage. A point that was rephrased keeps no literal
        // link. That limits source colours, and it says nothing about the quality of the answer.
        val corrected = reviewed.filter { it.disposition in setOf("CORRECTED", "DISPUTED") && it.finalSpans.isNotEmpty() }.mapTo(hashSetOf()) { it.claimId }
        var declaredLinks = 0
        val unlinked = linkedSetOf<String>()
        var unlinkedDeclarations = 0
        passages.filter { it.matches(answer) }.forEach { passage ->
            passage.claimIds.forEach { id ->
                declaredLinks++
                val claim = byId[id]
                val linked = claim != null && matches[claim.id].orEmpty().any { it.startUtf16 >= passage.start && it.endUtf16 <= passage.end }
                if (!linked && id !in corrected) {
                    unlinkedDeclarations++
                    if (unlinked.size < CombinedVerdict.MAX_CLAIM_IDS) unlinked += id
                }
            }
        }
        if (unlinkedDeclarations > 0) {
            checks += CombinedAnswerCheck(
                CombinedVerdict.UNLINKED_DECLARATIONS,
                "PROVENANCE",
                "NOTE",
                claimIds = unlinked,
                message = "$unlinkedDeclarations of $declaredLinks points named by the writer are rephrased, so they have no wording link to a reply."
            )
        }
        // A linked inclusion is recorded even when the model emits no redundant decision record.
        inventory.forEach { claim ->
            val outputs = matches[claim.id].orEmpty()
            claim.candidateIds.filter { id -> reviewed.none { it.claimId == id } }.forEach { id ->
                reviewed += if (outputs.isNotEmpty()) {
                    CombinedClaimReview(id, "INCLUDED", "Identified final span retains the proposition and extracted qualifiers.", outputs, "CONSERVATIVE_PROPOSITION_AND_QUALIFIER_CHECKED")
                } else if (mapped[claim.id]?.status == "PARTIAL") {
                    CombinedClaimReview(id, "PARTIALLY_REPRESENTED", "Only part of the proposition has an established text link; this is not proof that the rest was omitted.", mapped.getValue(claim.id).links, "CONSERVATIVE_FRAGMENT_LINK_CHECKED")
                } else if (corrections[claim.id].orEmpty().isNotEmpty()) {
                    CombinedClaimReview(id, "CORRECTED", "An inspected passage contradicts the original claim and supports the aligned replacement with its qualifiers.", corrections[claim.id].orEmpty(), "RETAINED_PASSAGE_CORRECTION_WITH_LIMITS")
                } else if (claim.id in coverage.covered) {
                    CombinedClaimReview(id, "REPHRASED", "The answer deals with this point in other words. Its exact wording and truth are not verified.", semanticStatus = "SUBJECT_COVERED")
                } else {
                    CombinedClaimReview(id, "UNRESOLVED", "No established inclusion or stated exclusion; lexical absence alone does not prove a material omission.")
                }
            }
            if (outputs.isEmpty() && claim.id !in coverage.covered && corrections[claim.id].orEmpty().isEmpty() && (claim.qualifiers.uncertainty.isNotEmpty() || claim.qualifiers.outcome in setOf("NULL_EFFECT", "INSUFFICIENT_EVIDENCE"))) {
                val original = CombinedClaimMatcher.fingerprint(claim.proposition)
                val related = destinationPrints.filter { target ->
                    original.terms.intersect(target.terms).size >= 3 &&
                        CombinedClaimSemantics.applicabilityConflicts(claim.qualifiers, target.qualifiers).isEmpty()
                }
                if (related.isNotEmpty()) {
                    val grounded = sourceAssessments[claim.id]?.result == "TEXT_SUPPORTED_WITH_LIMITS"
                    checks += CombinedAnswerCheck("MATERIAL_QUALIFIER_UNRESOLVED:${claim.id}", "QUALIFICATIONS", if (grounded) "FAIL" else "NEEDS_VERIFICATION", grounded, claim.candidateIds, "A relevant minority qualification or null finding has no established final span.")
                    needs += CombinedVerificationNeed(claim.id, claim.proposition, "Retain or resolve the missing qualification against exact evidence", qualifiers = claim.qualifiers)
                }
            }
        }

        // A nonempty response is not sufficient evidence of successful synthesis. The answer must deal
        // with a fair share of the points and with every contributor. Single points may be left
        // out: a merge of several long replies is shorter than their sum, and rewording is its purpose.
        val coverageDecisions = reviewed.associateBy { it.claimId }
        // A user who explicitly asks for one example/fact accepts a deliberate choice
        // among relevant candidates. All other requests still require every selected
        // in-scope contribution to have a checked destination or explicit resolution.
        val singleExampleCovered = policy.singleExample &&
            inventory.any { claim ->
                matches[claim.id].orEmpty().isNotEmpty() || corrections[claim.id].orEmpty().isNotEmpty()
            }
        val unresolvedContributions = inventory.flatMap { claim ->
            claim.candidateIds.filter { candidateId ->
                if (singleExampleCovered && matches[claim.id].orEmpty().isEmpty() && corrections[claim.id].orEmpty().isEmpty()) return@filter false
                // A malformed model declaration cannot invalidate an independently established text link.
                if (claim.id in coverage.covered || matches[claim.id].orEmpty().isNotEmpty() || corrections[claim.id].orEmpty().isNotEmpty()) return@filter false
                val decision = coverageDecisions[candidateId] ?: return@filter true
                when (decision.disposition) {
                    "INCLUDED", "MERGED", "QUALIFIED", "DISPUTED", "CORRECTED" ->
                        decision.finalSpans.isEmpty() || decision.semanticStatus == "UNESTABLISHED"
                    "OMITTED_SCOPE" -> !(singleExampleCovered && decision.reason.isNotBlank())
                    "OMITTED_DUPLICATE" -> {
                        val hasEquivalentClaim = completeInventory.any { other ->
                            other.id != claim.id &&
                                CombinedClaimMatcher.match(claim.proposition, other.proposition) >= CombinedClaimMatcher.Match.PARAPHRASE &&
                                CombinedClaimMatcher.match(other.proposition, claim.proposition) >= CombinedClaimMatcher.Match.PARAPHRASE
                        }
                        !hasEquivalentClaim || decision.reason.isBlank() || decision.semanticStatus == "UNESTABLISHED"
                    }
                    else -> true
                }
            }
        }.distinct()
        val coverageAccepted = coverage.summary.sufficient || singleExampleCovered || unresolvedContributions.isEmpty()
        if (coverage.summary.selected > 0) {
            checks += CombinedAnswerCheck(
                CombinedVerdict.COVERAGE,
                "SCOPE",
                if (coverageAccepted) "PASS" else "FAIL",
                message = CombinedVerdict.coverageMessage(coverage.summary, sources)
            )
        }
        if (!coverageAccepted) {
            unresolvedContributions.take(CombinedVerdict.MAX_CLAIM_IDS).forEach { candidateId ->
                checks += CombinedAnswerCheck(
                    "${CombinedVerdict.UNRESOLVED_POINT}$candidateId",
                    "SCOPE",
                    "FAIL",
                    message = "The answer does not deal with this point from a contributor."
                )
            }
        }

        destinations.forEachIndexed { index, (text, span) ->
            val id = "F${index + 1}"
            val cited = passages.filter { span.startUtf16 >= it.start && span.endUtf16 <= it.end }.flatMapTo(linkedSetOf()) { it.sourceIds }
            // A table's generated column labels help semantic mapping, but a
            // receipt must be re-verifiable from the exact displayed span.
            val assessment = CombinedEvidenceVerifier.assess(id, answer.substring(span.startUtf16, span.endUtf16), evidence, cited, verification)
            edges += assessment.edges
            receipts += CombinedEvidenceVerifier.receipt(answer, revisionId, id, span, assessment)
            checks += assessment.issues.map { CombinedAnswerCheck(it, "EVIDENCE", "FAIL", assessment.material, setOf(id)) }
            val citedWithoutSupport = assessment.result == "CITED_UNVERIFIED" && !CombinedSourceClaims.structuralHeading(text) && CombinedSourceClaims.material(text)
            val needsSupport = CombinedClaimSemantics.consequential(text) ||
                citedWithoutSupport ||
                policy.requiresCurrentEvidence &&
                CombinedSourceClaims.material(text) &&
                !CombinedSourceClaims.structuralHeading(text)
            if (assessment.result != "TEXT_SUPPORTED_WITH_LIMITS" && needsSupport) {
                // Hedged, honestly attributed limitations do not become confident conclusions merely because they are delivered.
                val qualifiers = CombinedClaimSemantics.qualifiers(text)
                val limited = qualifiers.outcome == "INSUFFICIENT_EVIDENCE" || Regex("(?i)\\b(?:unverified|unable to verify|could not verify|not confirmed|evidence (?:is |remains )?(?:limited|inconsistent|unavailable))\\b").containsMatchIn(text)
                if (!limited || assessment.material) {
                    val missing = if (citedWithoutSupport) "CITED_CLAIM_NEEDS_EVIDENCE" else "CONSEQUENTIAL_CLAIM_NEEDS_EVIDENCE"
                    val reason = if (citedWithoutSupport) "The cited passages do not establish this assertion" else "Consequential assertion lacks inspected support"
                    needs += CombinedVerificationNeed(id, text, assessment.issues.joinToString("; ").ifBlank { reason }, cited, qualifiers)
                    checks += CombinedAnswerCheck("$missing:$id", "EVIDENCE", "NEEDS_VERIFICATION", claimIds = setOf(id))
                }
            }
        }
        policy.requiredTopics.forEach { topic ->
            val terms = CombinedClaimMatcher.fingerprint(topic).terms
            if (terms.isNotEmpty() && !CombinedCoverageModel.mentions(answer, terms)) {
                needs += CombinedVerificationNeed("requested-topic:" + dev.chungjungsoo.gptmobile.data.research.researchHash(topic), topic, "Explicit requested topic lacks a final answer span; address it or disclose the evidence limitation")
                checks += CombinedAnswerCheck("REQUIRED_TOPIC_UNRESOLVED:$topic", "SCOPE", "NEEDS_VERIFICATION", message = "Explicit requested topic lacks an established final span")
            }
        }
        if (policy.requestedLanguage != null) checks += CombinedAnswerCheck("LANGUAGE:${policy.requestedLanguage}", "REQUEST", "NEEDS_REVIEW", message = "Requested language is preserved in the frozen contract; deterministic lexical checks do not certify language")
        // A result under a different intervention or population heading is not
        // competing evidence. Keep legacy extraction for pre-scope revisions.
        val finalVersion = if (sources.isNotEmpty() && sources.all { it.claimExtractionVersion >= 5 }) 5 else 1
        val finalConflicts = CombinedConflictDetector.scan(listOf(CombinedModelResponse("final", "Final", content = answer, claimExtractionVersion = finalVersion)))
        finalConflicts.candidates.forEach { conflict ->
            // Explicitly qualified disagreements are legitimate. Unresolved aligned
            // conflicts block checked publication without inventing a factual correction.
            val explained = Regex("(?i)\\b(?:conflicts?|conflicting|disagrees?|disagreement|disputed|contradicts?|contradictory|uncertain|unresolved|regional|varies|exceptions)\\b").containsMatchIn(conflict.leftText + " " + conflict.rightText)
            if (!explained) {
                checks += CombinedAnswerCheck("FINAL_ALIGNED_CONFLICT:${conflict.leftClaimId}:${conflict.rightClaimId}", "CONFLICT", "FAIL", material = true, message = conflict.kind)
                needs += CombinedVerificationNeed(conflict.leftClaimId, conflict.leftText + "\n" + conflict.rightText, "State the ${conflict.kind.lowercase()} disagreement explicitly and identify the source for each side without picking a winner")
            }
        }
        if (!finalConflicts.complete) checks += CombinedAnswerCheck("CONFLICT_SCAN_INCOMPLETE", "CONFLICT", "FAIL", material = true)
        return CombinedFinalAssessment(checks.distinctBy { it.id }, reviewed, receipts, edges.distinctBy { it.id }, needs.distinctBy { it.proposition to it.reason }, coverage.summary, unlinkedDeclarations)
    }
}
