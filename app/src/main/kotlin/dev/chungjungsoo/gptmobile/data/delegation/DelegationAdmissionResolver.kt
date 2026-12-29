package dev.chungjungsoo.gptmobile.data.delegation

import dev.chungjungsoo.gptmobile.data.agent.tool.reservedReviewer
import dev.chungjungsoo.gptmobile.data.agent.tool.reviewerEligible
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ModelDelegationSettings
import kotlinx.serialization.Serializable

@Serializable
enum class DelegationReviewMode { OFF, BEST_EFFORT, REQUIRED }

data class DelegationAdmission(val worker: PlatformV2?, val reviewer: PlatformV2?, val blocked: Boolean, val explanation: String, val warning: String? = null)

/** No network probes or native loads. Readiness is unknown until independently qualified. */
object DelegationAdmissionResolver {
    /** A required custom plan cannot return partial work. Reject only known shortfalls. */
    internal fun requiredPlanIssue(policy: ModelDelegationSettings): String? {
        val plan = policy.taskPlan
        if (!policy.enabled || plan.ultra || plan.steps.isEmpty() || policy.reviewMode != DelegationReviewMode.REQUIRED) return null
        if (plan.steps.size > 12) return "Custom plans support up to 12 steps."
        val ordered = try {
            plan.ordered()
        } catch (_: IllegalArgumentException) {
            return "Check the dependencies in your custom plan."
        }
        val researchSteps = ordered.count { it.role == DelegationTemplate.Role.RESEARCH }
        if (researchSteps > 0 && !policy.researchEnabled) {
            return "Your custom plan needs Specialist web research. Enable it in Research and workload or change the research steps."
        }
        val requests = policy.effectiveResearchCalls()
        if (researchSteps > requests) {
            return "Your custom plan needs $researchSteps research requests. The limit is $requests. Check Calls and tokens."
        }
        // A retained research handoff may only spend one review call. Each step still
        // needs two free slots when it starts, including the final research step.
        var spent = 0
        var minimum = 0
        for (step in ordered) {
            minimum = spent + 2
            spent += if (step.role == DelegationTemplate.Role.RESEARCH) 1 else 2
        }
        val calls = policy.effectiveLocalModelCalls()
        if (calls < minimum) {
            return "Your custom plan needs at least $minimum specialist calls with required review. The limit is $calls. Check Calls and tokens."
        }
        return null
    }

    /** Custom steps choose their own helper before reserving a reviewer. Generated teams review the critic only. */
    fun resolvePreparation(config: ModelDelegationSettings, profiles: List<PlatformV2>, primary: PlatformV2): DelegationAdmission {
        val policy = config.normalized()
        val plan = policy.taskPlan
        if (!policy.enabled || plan.ultra || plan.steps.isEmpty()) return resolve(policy, profiles, primary)
        val required = policy.reviewerEnabled && policy.reviewMode == DelegationReviewMode.REQUIRED
        try {
            plan.validate()
        } catch (_: IllegalArgumentException) {
            return DelegationAdmission(null, null, required, "Invalid task plan. Check the steps and their dependencies.")
        }
        requiredPlanIssue(policy)?.let { return DelegationAdmission(null, null, true, it) }
        val automatic by lazy { resolve(policy, profiles, primary) }
        val steps = plan.steps.map { step ->
            if (step.workerUid.isBlank()) return@map automatic
            // Changing targetProfileUid first would let a saved step bypass a narrower approved list.
            val target = profiles.singleOrNull { it.uid == step.workerUid }
            val restrictions = target?.let { DelegationPolicyResolver.workerReasons(it, policy, primary) }
            if (target == null || !restrictions.isNullOrEmpty()) {
                val reason = "Helper unavailable · ${restrictions?.joinToString() ?: "MISSING_PROFILE"}"
                DelegationAdmission(null, null, required, reason, reason.takeIf { policy.reviewerEnabled && !required })
            } else {
                resolve(DelegationPolicyResolver.forPlanStep(policy, step, target), profiles, primary)
            }
        }
        val summary = steps.mapIndexed { index, roles ->
            val helper = roles.worker
            val detail = when {
                helper == null -> roles.explanation
                policy.reviewerEnabled && roles.reviewer == null -> "${helper.name} · ${roles.explanation}"
                else -> "Helper ${helper.name} · Review ${roles.reviewer?.name ?: "off"}"
            }
            "Step ${index + 1} · $detail"
        }
        // Preview numbers follow the editor, while the first dispatch must have no prerequisites.
        val first = steps[plan.steps.indexOfFirst { it.dependsOn.isEmpty() }]
        val blocked = steps.any { it.blocked }
        val issues = summary.filterIndexed { index, _ -> steps[index].warning != null }
        return DelegationAdmission(
            first.worker,
            first.reviewer,
            blocked,
            summary.joinToString("\n"),
            issues.takeIf { it.isNotEmpty() && !blocked }?.joinToString("\n")
        )
    }

    fun resolve(config: ModelDelegationSettings, profiles: List<PlatformV2>, primary: PlatformV2): DelegationAdmission {
        val policy = config.normalized()
        val reserved = reservedReviewer(policy, profiles, primary)
        val candidates = DelegationPolicyResolver.ranked(profiles, policy, primary, reserved)
        val worker = DelegationPolicyResolver.preferredWorker(candidates, policy)
        val reviewer = reserved?.takeIf {
            worker != null && reviewerEligible(it, policy, primary, worker)
        }
        val required = policy.reviewerEnabled && policy.reviewMode == DelegationReviewMode.REQUIRED
        val reason = when {
            !policy.enabled -> "ULTRA is off."
            worker == null -> {
                val selected = profiles.firstOrNull { it.uid == policy.targetProfileUid }
                val details = selected?.let { DelegationPolicyResolver.reasons(it, policy, primary, reserved).joinToString { reason -> reason.name } }
                    ?: if (policy.targetProfileUid.isNotBlank()) "MISSING_PROFILE" else "NO_ELIGIBLE_CANDIDATE"
                "No eligible helper under the current primary, privacy, and profile restrictions: $details."
            }
            policy.reviewerEnabled && reviewer == null -> {
                val details = reserved?.let {
                    (
                        DelegationPolicyResolver.reasons(it, policy.copy(approvedWorkerUids = null), primary).map { reason -> reason.name } +
                            when {
                                CanonicalModelIdentity.independence(it, primary) == ModelIndependence.UNKNOWN || CanonicalModelIdentity.independence(it, worker) == ModelIndependence.UNKNOWN -> listOf("MODEL_INDEPENDENCE_UNKNOWN")
                                CanonicalModelIdentity.independence(it, worker) == ModelIndependence.SAME -> listOf("HELPER_CONFLICT")
                                it.model.isBlank() -> listOf("MISSING_MODEL")
                                else -> emptyList()
                            }
                        ).distinct().joinToString()
                }.orEmpty().ifBlank { "REVIEWER_MISSING_OR_CONFLICTING" }
                "Independent reviewer unavailable: $details. ${if (required) "Preparation paused." else "Preparation may proceed with unverified evidence."}"
            }
            else -> "Helper: ${worker.name}; reviewer: ${reviewer?.name ?: "off"}; generation readiness: unknown."
        }
        return DelegationAdmission(worker, reviewer, required && (worker == null || reviewer == null), reason, reason.takeIf { policy.reviewerEnabled && reviewer == null && !required })
    }
}
