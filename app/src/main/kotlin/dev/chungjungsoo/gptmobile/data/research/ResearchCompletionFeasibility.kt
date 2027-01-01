package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.accounting.ModelPrice
import dev.chungjungsoo.gptmobile.data.context.TokenBudgetSettings
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.delegation.CanonicalModelIdentity
import dev.chungjungsoo.gptmobile.data.delegation.ModelIndependence
import dev.chungjungsoo.gptmobile.data.model.ResearchReviewRequirement
import kotlinx.serialization.Serializable

/** A protected planning floor, not a physical charge or a promise that an unknown corpus is complete. */
@Serializable
internal data class ResearchCompletionFeasibility(
    val schemaVersion: Int = 1,
    val policyDigest: String,
    val writerReserveMicros: Long = 0,
    val requiredReviewReserveMicros: Long = 0,
    val completionWindowMillis: Long = 0,
    val writerEnvelopeDigest: String? = null,
    val reviewEnvelopeDigest: String? = null,
    val writerEvidenceTokens: Int = 0,
    val reviewEvidenceTokens: Int = 0,
    val blocker: String? = null,
    val attemptId: String? = null,
    val attemptGeneration: Long = 0,
    val writerOutputTarget: Int = 2048
) {
    val totalReserveMicros: Long get() = Math.addExact(writerReserveMicros, requiredReviewReserveMicros)

    fun validate(expectedPolicyDigest: String) {
        require(schemaVersion == 1 && policyDigest == expectedPolicyDigest && policyDigest.matches(Regex("[a-f0-9]{64}")))
        require(writerReserveMicros >= 0 && requiredReviewReserveMicros >= 0 && completionWindowMillis in 0..86_400_000L)
        require(writerOutputTarget in 512..8192)
        require(writerEvidenceTokens >= 0 && reviewEvidenceTokens >= 0 && attemptGeneration >= 0)
        require(attemptId == null || attemptId.isNotBlank() && attemptId.length <= 256)
        require(attemptGeneration == 0L || attemptId != null)
        require(listOfNotNull(writerEnvelopeDigest, reviewEnvelopeDigest).all { it.matches(Regex("[a-f0-9]{64}")) })
        require(blocker == null || blocker in setOf("RESEARCH_POLICY_DISABLED", "RESEARCH_WORKER_UNAVAILABLE", "RESEARCH_WRITER_UNAVAILABLE", "RESEARCH_INDEPENDENT_REVIEWER_UNAVAILABLE", "RESEARCH_COMPLETION_DEADLINE_UNFUNDED", "RESEARCH_COMPLETION_CONTEXT_UNFUNDED", "RESEARCH_COMPLETION_PRICE_UNKNOWN", "RESEARCH_COMPLETION_BUDGET_UNFUNDED", "RESEARCH_COMPLETION_PRICE_OVERFLOW", "RESEARCH_WORKER_PRICE_UNKNOWN"))
        totalReserveMicros
    }
}

internal data class ResearchCompletionRoute(val profile: PlatformV2, val local: Boolean, val price: ModelPrice?, val capacity: ResearchContextCapacity? = null) {
    fun priced(nowMillis: Long): Boolean = local ||
        price != null &&
        price.model == profile.model &&
        price.source.isNotBlank() &&
        price.checkedAt > 0 &&
        nowMillis - price.checkedAt in 0..30L * 86_400_000L &&
        price.inputMicrosPerMillion >= 0 &&
        price.outputMicrosPerMillion >= 0
}

/** Necessary conditions checked before optional preparation; later exact envelopes still need admission. */
internal object ResearchCompletionPlanner {
    /** Only journaled, authorized non-model acquisition may continue under these blockers. */
    fun allowsSourceCollection(blocker: String?): Boolean =
        blocker == "RESEARCH_WRITER_UNAVAILABLE" || blocker == "RESEARCH_COMPLETION_PRICE_UNKNOWN"

    private const val MIN_EVIDENCE_TOKENS = 512
    private const val COMPLETION_STAGE_WINDOW_MS = 90_000L

    /** The caller resolves both routes under the same frozen permissions. No speculative fallback lookup. */
    suspend fun selectWorker(primary: ResearchCompletionRoute?, fallback: suspend () -> ResearchCompletionRoute?, now: () -> Long = System::currentTimeMillis): ResearchCompletionRoute? {
        if (primary?.priced(now()) == true) return primary
        return fallback() ?: primary
    }

    fun assess(
        policy: ResearchIntelligencePolicy,
        task: String,
        worker: PlatformV2?,
        writer: ResearchCompletionRoute?,
        reviewer: ResearchCompletionRoute?,
        settings: TokenBudgetSettings,
        reportPacketTokens: Int,
        remainingCloudMicros: Long,
        nowMillis: Long,
        reportOutputTarget: Int = 2048,
        writingRetryAtMillis: Long? = null
    ): ResearchCompletionFeasibility {
        val requiredReview = policy.reviewRequirement == ResearchReviewRequirement.REQUIRED_INDEPENDENT
        var receipt = ResearchCompletionFeasibility(policyDigest = policy.digest(), completionWindowMillis = COMPLETION_STAGE_WINDOW_MS * if (requiredReview) 2 else 1)
        fun blocked(reason: String) = receipt.copy(blocker = reason)
        if (!policy.enabled) return blocked("RESEARCH_POLICY_DISABLED")
        if (worker == null || listOfNotNull(policy.worker, policy.fallback).none { it.currentProfile(listOf(worker)) != null }) return blocked("RESEARCH_WORKER_UNAVAILABLE")
        if (requiredReview && (reviewer == null || policy.reviewer?.currentProfile(listOf(reviewer.profile)) == null || CanonicalModelIdentity.independence(worker, reviewer.profile) != ModelIndependence.DIFFERENT)) return blocked("RESEARCH_INDEPENDENT_REVIEWER_UNAVAILABLE")
        // The runtime attests the attempt and owner before supplying this start time.
        // Never renew the original duration on a price refresh or a queued dispatch.
        val deadline = if (writingRetryAtMillis == null) {
            policy.deadlineAtMillis
        } else {
            val duration = policy.deadlineAtMillis - policy.acceptedAtMillis
            if (writingRetryAtMillis !in policy.acceptedAtMillis..nowMillis || duration <= 0 || writingRetryAtMillis > Long.MAX_VALUE - duration) {
                return blocked("RESEARCH_COMPLETION_DEADLINE_UNFUNDED")
            }
            writingRetryAtMillis + duration
        }
        if (nowMillis < policy.acceptedAtMillis || nowMillis > deadline || deadline - nowMillis < receipt.completionWindowMillis) return blocked("RESEARCH_COMPLETION_DEADLINE_UNFUNDED")

        if (writer == null || policy.writer.currentProfile(listOf(writer.profile)) == null) return blocked("RESEARCH_WRITER_UNAVAILABLE")

        data class Planned(val envelope: CompiledResearchEnvelope, val evidenceTokens: Int, val cost: Long)
        fun plan(route: ResearchCompletionRoute, stage: ResearchModelStage, requested: Int, evidenceTarget: Int): Planned {
            val instruction = if (stage == ResearchModelStage.REPORT) {
                "Accepted task:\n$task\n\nWrite a complete source-cited report from retained evidence. Disclose missing criteria, unavailable independent review, negative findings and limitations. No evidence has been supplied to this feasibility check."
            } else {
                "Accepted task:\n$task\n\nReview one complete claim with its exact source version, quote, numerical relations and task question. Return a bounded verdict and relevance with missing coverage explicit. No claim has been supplied to this feasibility check."
            }
            val envelope = ResearchProviderBudget.compile(route.profile, stage, instruction, requested, settings, route.capacity)
            val available = (envelope.effectiveContextTokens.toLong() - envelope.totalReservedTokens).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
            val evidence = minOf(evidenceTarget.coerceAtLeast(MIN_EVIDENCE_TOKENS), available)
            check(evidence >= MIN_EVIDENCE_TOKENS) { "RESEARCH_COMPLETION_CONTEXT_UNFUNDED" }
            val price = route.price
            check(route.priced(nowMillis)) { "RESEARCH_COMPLETION_PRICE_UNKNOWN" }
            val input = envelope.inputTokens.toLong() + evidence + envelope.wrapperTokens + envelope.safetyTokens
            val cost = if (route.local) 0L else requireNotNull(price).cost(input, envelope.outputTokens.toLong())
            return Planned(envelope, evidence, cost)
        }
        return try {
            if (requiredReview) {
                val review = plan(requireNotNull(reviewer), ResearchModelStage.REVIEW, 512, 2048)
                receipt = receipt.copy(requiredReviewReserveMicros = review.cost, reviewEnvelopeDigest = review.envelope.digest, reviewEvidenceTokens = review.evidenceTokens)
            }
            // A longer answer may use spare capacity. It cannot displace the
            // protected evidence window, required review or a configured ceiling.
            var target = 2048
            var report = plan(writer, ResearchModelStage.REPORT, target, reportPacketTokens)
            val ceiling = minOf(remainingCloudMicros, policy.cloudBudgetMicros) - receipt.requiredReviewReserveMicros
            for (candidate in listOf(6144, 4096)) {
                if (candidate > reportOutputTarget) continue
                val expanded = try {
                    plan(writer, ResearchModelStage.REPORT, candidate, reportPacketTokens)
                } catch (_: IllegalArgumentException) {
                    continue
                } catch (_: IllegalStateException) {
                    continue
                } catch (_: ArithmeticException) {
                    continue
                }
                if (expanded.cost <= ceiling && expanded.evidenceTokens >= report.evidenceTokens && expanded.envelope.outputTokens > report.envelope.outputTokens) {
                    target = candidate
                    report = expanded
                    break
                }
            }
            receipt = receipt.copy(writerReserveMicros = report.cost, writerEnvelopeDigest = report.envelope.digest, writerEvidenceTokens = report.evidenceTokens, writerOutputTarget = target)
            if (receipt.totalReserveMicros > remainingCloudMicros || receipt.totalReserveMicros > policy.cloudBudgetMicros) blocked("RESEARCH_COMPLETION_BUDGET_UNFUNDED") else receipt
        } catch (_: ArithmeticException) {
            receipt.copy(writerReserveMicros = 0, requiredReviewReserveMicros = 0, blocker = "RESEARCH_COMPLETION_PRICE_OVERFLOW")
        } catch (failure: IllegalStateException) {
            blocked(if (failure.message == "RESEARCH_COMPLETION_PRICE_UNKNOWN") "RESEARCH_COMPLETION_PRICE_UNKNOWN" else "RESEARCH_COMPLETION_CONTEXT_UNFUNDED")
        } catch (_: IllegalArgumentException) {
            blocked("RESEARCH_COMPLETION_CONTEXT_UNFUNDED")
        }
    }
}
