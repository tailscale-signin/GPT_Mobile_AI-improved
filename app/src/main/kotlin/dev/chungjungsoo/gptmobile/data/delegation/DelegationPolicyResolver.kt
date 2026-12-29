package dev.chungjungsoo.gptmobile.data.delegation

import dev.chungjungsoo.gptmobile.data.agent.CombinedExecutionContext
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.ConversationDelegationSettings
import dev.chungjungsoo.gptmobile.data.model.ModelDelegationSettings
import dev.chungjungsoo.gptmobile.data.model.delegationFor
import dev.chungjungsoo.gptmobile.data.model.excludesMemory
import dev.chungjungsoo.gptmobile.data.model.isPrivateDestination
import kotlinx.serialization.Serializable

@Serializable
enum class ScopedPermission { INHERIT, ALLOW, DENY }

@Serializable
enum class WorkerSelectionMode { INHERIT, AUTOMATIC, FIXED }

@Serializable
enum class DelegationFallback { NONE, ASK, APPROVED_ORDER }

enum class DelegationBlockReason {
    DISABLED,
    PRIMARY_CONFLICT,
    REVIEWER_CONFLICT,
    PRIVACY_RESTRICTED,
    CLOUD_DENIED,
    LOCAL_RUNTIME_BUSY,
    NOT_APPROVED,
    MISSING_PROFILE,
    MISSING_MODEL,
    MODEL_INDEPENDENCE_UNKNOWN
}

/** Metadata inspection only: no network, native load, or billable request. */
object DelegationPolicyResolver {
    /** Explicit policy and narrower pinned-helper consent must both permit an automatic switch. */
    fun allowsAutomaticFallback(config: ModelDelegationSettings): Boolean =
        config.fallbackPolicy !in setOf(DelegationFallback.NONE, DelegationFallback.ASK) &&
            (config.targetProfileUid.isBlank() || config.fallbackToAnotherProfile)

    fun resolve(features: AppFeatureSettings, primaryUid: String, chat: ConversationDelegationSettings?, combined: CombinedExecutionContext? = null): ModelDelegationSettings {
        val defaults = features.delegationFor(primaryUid).normalized()
        return suppressForCombined(chat?.applyTo(defaults) ?: defaults, combined)
    }

    /** Apply after normalization/research selection: normalization can enable automatic research. */
    fun suppressForCombined(config: ModelDelegationSettings, combined: CombinedExecutionContext?): ModelDelegationSettings =
        if (combined == null) config else config.copy(enabled = false, reviewerEnabled = false, automaticResearch = false, processingOwnership = 100)

    fun reasons(candidate: PlatformV2, config: ModelDelegationSettings, primary: PlatformV2? = null, reviewer: PlatformV2? = null): List<DelegationBlockReason> = buildList {
        if (!candidate.enabled) add(DelegationBlockReason.DISABLED)
        // Existing private LLAMA and Ollama profiles can ask their server for its default model.
        val serverDefault = candidate.model.isEmpty() &&
            (candidate.compatibleType == ClientType.LLAMA || candidate.compatibleType == ClientType.OLLAMA) &&
            candidate.isPrivateDestination()
        if (candidate.model.isBlank() && !serverDefault) {
            add(DelegationBlockReason.MISSING_MODEL)
        } else if (config.reviewerEnabled && config.reviewMode == DelegationReviewMode.REQUIRED && CanonicalModelIdentity.resolve(candidate).canonical == null) {
            add(DelegationBlockReason.MODEL_INDEPENDENCE_UNKNOWN)
        }
        if (candidate.uid == primary?.uid || sameModel(candidate, primary)) add(DelegationBlockReason.PRIMARY_CONFLICT)
        if (sameModel(candidate, reviewer)) add(DelegationBlockReason.REVIEWER_CONFLICT)
        if (candidate.excludesMemory() || config.reservedForGateway(candidate)) add(DelegationBlockReason.PRIVACY_RESTRICTED)
        if (!config.remoteWorkersAllowed() && !candidate.isPrivateDestination()) add(DelegationBlockReason.CLOUD_DENIED)
        if (primary?.compatibleType == ClientType.LITERT_LM && candidate.compatibleType == ClientType.LITERT_LM) add(DelegationBlockReason.LOCAL_RUNTIME_BUSY)
        if (config.approvedWorkerUids != null && candidate.uid !in config.approvedWorkerUids && candidate.uid != config.targetProfileUid) add(DelegationBlockReason.NOT_APPROVED)
    }

    /** Exact duplicate deployments share a reserved role even when their model alias is unresolved. */
    fun sameModel(first: PlatformV2?, second: PlatformV2?): Boolean = first != null &&
        second != null &&
        (
            CanonicalModelIdentity.independence(first, second) == ModelIndependence.SAME ||
                CanonicalModelIdentity.resolve(first).deployment == CanonicalModelIdentity.resolve(second).deployment
            )

    /** An admitted self-check can use the exact primary deployment. All other restrictions remain live. */
    internal fun workerReasons(candidate: PlatformV2, config: ModelDelegationSettings, primary: PlatformV2?, reviewer: PlatformV2? = null): List<DelegationBlockReason> {
        val reasons = reasons(candidate, config, primary, reviewer)
        if (primary == null || !config.taskPlan.usesSelectedProfile(candidate.uid, primary.uid)) return reasons
        if (CanonicalModelIdentity.resolve(candidate).deployment != CanonicalModelIdentity.resolve(primary).deployment) return reasons
        return reasons - DelegationBlockReason.PRIMARY_CONFLICT
    }

    fun ranked(profiles: List<PlatformV2>, config: ModelDelegationSettings, primary: PlatformV2? = null, reviewer: PlatformV2? = null): List<PlatformV2> =
        profiles.filter { workerReasons(it, config, primary, reviewer).isEmpty() }.sortedWith(
            compareBy<PlatformV2> { config.approvedWorkerUids?.indexOf(it.uid)?.takeIf { index -> index >= 0 } ?: Int.MAX_VALUE }
                .thenBy {
                    if (it.compatibleType == ClientType.LITERT_LM) {
                        0
                    } else if (it.isPrivateDestination()) {
                        1
                    } else {
                        2
                    }
                }
                .thenBy { it.uid }
        )

    internal fun preferredWorker(candidates: List<PlatformV2>, policy: ModelDelegationSettings): PlatformV2? {
        if (policy.targetProfileUid.isBlank()) {
            return candidates.firstOrNull().takeUnless { policy.selectionMode == WorkerSelectionMode.FIXED }
        }
        return candidates.firstOrNull { it.uid == policy.targetProfileUid }
            ?: candidates.firstOrNull()?.takeIf { allowsAutomaticFallback(policy) }
    }

    /** Use only after checking the worker under the original policy. A pin cannot grant approval. */
    internal fun forPlanStep(config: ModelDelegationSettings, step: DelegationPlanStep, target: PlatformV2): ModelDelegationSettings = config.copy(
        taskPlan = if (config.taskPlan.ultra) config.taskPlan else DelegationTaskPlan(),
        targetProfileUid = target.uid,
        selectionMode = WorkerSelectionMode.FIXED,
        fallbackPolicy = DelegationFallback.NONE,
        fallbackToAnotherProfile = false,
        maxOutputTokens = minOf(step.outputTokens, config.maxOutputTokens),
        maxLocalModelCalls = config.effectiveLocalModelCalls()
    )

    fun preview(config: ModelDelegationSettings, profiles: List<PlatformV2>, primary: PlatformV2? = null): String {
        val policy = config.normalized()
        val custom = policy.taskPlan.steps.isNotEmpty() && !policy.taskPlan.ultra
        val admission = primary?.let { DelegationAdmissionResolver.resolvePreparation(policy, profiles, it) }
        return buildString {
            appendLine("Configuration preview · no requests made")
            if (primary == null) appendLine("Primary not selected here; role conflicts and independence must be checked for the actual chat.")
            when {
                !policy.enabled -> appendLine("ULTRA is off.")
                custom -> appendLine(admission?.explanation ?: DelegationAdmissionResolver.requiredPlanIssue(policy) ?: "Select a primary profile to check helpers and review for each step.")
                else -> {
                    val selected = if (admission != null) {
                        appendLine(admission.explanation)
                        admission.worker
                    } else {
                        val reviewer = profiles.firstOrNull { policy.reviewerEnabled && it.uid == policy.reviewerProfileUid }
                        preferredWorker(ranked(profiles, policy, reviewer = reviewer), policy)
                    }
                    appendLine(if (selected == null) "Blocked: choose an eligible helper." else "Helper: ${selected.name} · ${selected.model}")
                }
            }
            appendLine("Data: ${if (policy.remoteWorkersAllowed()) "Cloud helpers permitted by the resolved policy" else "On device / private server only"}")
            appendLine("Private-server forwarding and readiness require separate verification.")
            appendLine("Input: ${policy.maxInputTokensPerDelegate} requested → ${policy.effectiveLocalInputTokens()} token estimate ceiling")
            appendLine("Logical research operations: ${policy.maxCallsPerTurn} requested → ${policy.effectiveResearchCalls()} ceiling")
            appendLine("Physical model sessions: ${policy.maxLocalModelCalls} requested → ${policy.effectiveLocalModelCalls()} ceiling")
            val research = dev.chungjungsoo.gptmobile.data.model.effectiveResearchPlan(policy.deepResearch)
            appendLine("Research depth: ${policy.deepResearch.effort}; effective source goal: ${research.sourceGoal}; helper depth: ${policy.strategy}. Source collection does not imply question coverage.")
            appendLine("Output: ${policy.maxOutputTokens} tokens; provider/profile may lower this.")
            appendLine("Preparation: ${policy.preparationTimeoutSeconds}s; retries share the deadline.")
            appendLine("Tools: intersection of parent, profile, conversation and current authorization.")
            if (primary == null && !custom && policy.reviewMode == DelegationReviewMode.REQUIRED) {
                appendLine("Select a primary profile to check independent review.")
            }
            append("Changes apply to the next response. Stop and permission revocation remain live.")
        }
    }
}
