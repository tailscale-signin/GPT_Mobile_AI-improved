package dev.chungjungsoo.gptmobile.data.research.delivery

import dev.chungjungsoo.gptmobile.data.research.assessResearchCoverage

internal object ResearchReportReviewStatus {
    fun status(packet: ResearchDeliveryPacket): ResearchReviewStatus {
        val claims = packet.claims.filter {
            it.exactQuoteVerified && it.relevance != "Irrelevant" && it.verdict in setOf("Supported", "Contradicted", "Insufficient")
        }
        val reviewed = claims.count(packet::verifiedIndependentReview)
        return when {
            claims.isEmpty() || reviewed == 0 -> ResearchReviewStatus.UNREVIEWED
            reviewed == claims.size -> ResearchReviewStatus.REVIEWED
            else -> ResearchReviewStatus.PARTIALLY_REVIEWED
        }
    }

    /** Evidence strength reflects only retained, question-bound passages. No score estimates truth. */
    fun confidence(packet: ResearchDeliveryPacket): String {
        val questions = packet.snapshot.questionPlan
        if (questions.isEmpty()) return ""
        val coverage = assessResearchCoverage(questions, packet.claims, packet.studies)
        val reviewed = coverage.relevantClaims.filter(packet::verifiedIndependentReview).map { it.questionId }.toSet()
        val contrary = packet.claims.any { it.verdict == "Contradicted" && it.exactQuoteVerified && it.relevance != "Irrelevant" }
        val strength = when {
            !coverage.complete || !packet.snapshot.complete -> "Limited"
            contrary -> "Mixed"
            reviewed.containsAll(coverage.coveredQuestionIds) -> "Independently reviewed"
            else -> "Passage support only"
        }
        val conflict = if (contrary) " Conflicting evidence was retained." else ""
        return "Evidence strength: $strength. ${coverage.coveredQuestionIds.size} of ${questions.size} questions have supporting passages. " +
            "${reviewed.size} have independently reviewed support.$conflict These checks do not establish factual accuracy."
    }

    /** Accept an explicit legacy unreviewed disclosure without rewriting retained report bytes. */
    fun hasDisclosure(text: String): Boolean =
        Regex("(?im)^Review status:\\s*(reviewed|partially reviewed|unreviewed)\\b").containsMatchIn(text) ||
            legacyUnreviewed.containsMatchIn(text)

    private val legacyUnreviewed = Regex("(?i)\\bindependent review (?:is |was |has )?(?:not (?:available|established|completed|complete)|unavailable|incomplete)\\b")

    fun disclose(text: String, packet: ResearchDeliveryPacket): String {
        val status = status(packet)
        val confidence = confidence(packet)
        val body = if (confidence.isBlank()) text else Regex("(?im)^Evidence strength:.*(?:\\r?\\n|$)").replace(text, "").trimStart()
        val prefix = if (confidence.isBlank()) "" else "$confidence\n\n"
        if (status == ResearchReviewStatus.UNREVIEWED && legacyUnreviewed.containsMatchIn(body) && !Regex("(?im)^Review status:").containsMatchIn(body)) return prefix + body
        val disclosure = when (status) {
            ResearchReviewStatus.REVIEWED -> "Review status: Reviewed; all retained source-bound claims have independent review."
            ResearchReviewStatus.PARTIALLY_REVIEWED -> "Review status: Partially reviewed; some retained claims have independent review and others remain unreviewed."
            ResearchReviewStatus.UNREVIEWED -> "Review status: Unreviewed; independent review is not established for retained claims."
        }
        val prior = Regex("(?im)^Review status:.*(?:\\r?\\n|$)")
        return prefix + if (prior.containsMatchIn(body)) prior.replace(body, disclosure + "\n") else "$disclosure\n\n$body"
    }
}
