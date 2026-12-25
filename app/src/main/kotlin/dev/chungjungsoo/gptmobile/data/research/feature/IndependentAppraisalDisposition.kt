package dev.chungjungsoo.gptmobile.data.research.feature

import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal enum class IndependentAppraisalDisposition { NOT_REQUESTED, PASSED, REJECTED, INCOMPLETE, UNAVAILABLE }

/** Review receipts are excluded from the reviewed object; every substantive field remains bound. */
internal fun independentAppraisalArtifactJson(appraisal: EvidenceAppraisal): String = Json.encodeToString(appraisal.copy(independentReview = "not_requested", reviewedRevision = null))
internal fun independentAppraisalArtifactHash(appraisal: EvidenceAppraisal): String = researchHash(independentAppraisalArtifactJson(appraisal))

/** A negative review is a completed judgment. It lowers coverage instead of generating another request. */
internal fun independentAppraisalDisposition(required: Boolean, expected: List<EvidenceAppraisal>, reports: List<IndependentAppraisalReport>, source: ResearchWorkVersion? = null, sourceText: String? = null): IndependentAppraisalDisposition {
    if (!required && reports.isEmpty()) return IndependentAppraisalDisposition.NOT_REQUESTED
    if (expected.isEmpty()) return IndependentAppraisalDisposition.UNAVAILABLE
    val sourceBound = source != null && sourceText != null && source.contentHash == researchHash(sourceText)
    val bound = expected.map { appraisal ->
        reports.singleOrNull { report ->
            report.appraisalId == appraisal.appraisalId &&
                report.artifactHash == appraisal.reviewedRevision &&
                report.artifactHash == independentAppraisalArtifactHash(appraisal) &&
                report.reviewerProfileUid.isNotBlank() &&
                report.reviewerModel.isNotBlank() &&
                report.invocationIds.isNotEmpty() &&
                report.invocationIds.all(String::isNotBlank) &&
                dev.chungjungsoo.gptmobile.data.research.researchCanonicalModelKnown(report.producerCanonicalModel.orEmpty()) &&
                dev.chungjungsoo.gptmobile.data.research.researchCanonicalModelKnown(report.reviewerCanonicalModel.orEmpty()) &&
                report.producerCanonicalModel != report.reviewerCanonicalModel &&
                sourceBound &&
                source != null &&
                sourceText != null &&
                report.sourceVersionId == source.versionId &&
                appraisal.versionId == source.versionId &&
                report.sourceContentHash == source.contentHash &&
                report.sourceContentHash?.isNotBlank() == true &&
                report.chunkStart != null &&
                report.chunkEnd != null &&
                report.chunkStart >= 0 &&
                report.chunkEnd > report.chunkStart &&
                report.chunkEnd <= sourceText.length &&
                report.chunkHash == researchHash(sourceText.substring(report.chunkStart, report.chunkEnd))
        }
    }
    return when {
        bound.any { it?.verdict == "rejected" } -> IndependentAppraisalDisposition.REJECTED
        bound.any { it == null } -> IndependentAppraisalDisposition.UNAVAILABLE
        bound.any { it?.verdict != "passed" } -> IndependentAppraisalDisposition.INCOMPLETE
        else -> IndependentAppraisalDisposition.PASSED
    }
}
