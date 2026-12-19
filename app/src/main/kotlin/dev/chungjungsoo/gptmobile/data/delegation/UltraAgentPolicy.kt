package dev.chungjungsoo.gptmobile.data.delegation

import dev.chungjungsoo.gptmobile.data.agent.tool.reservedReviewer
import dev.chungjungsoo.gptmobile.data.agent.tool.reviewerEligible
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ModelDelegationSettings
import dev.chungjungsoo.gptmobile.data.model.UltraAgentSettings
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Child-only restriction inherited by the provider session, never an authorization grant. */
internal class UltraAgentDispatch : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<UltraAgentDispatch>
}

/** The team is a conversation preparation plan. The original profile still owns tools and the answer. */
internal object UltraAgentPolicy {
    data class Admission(val policy: ModelDelegationSettings, val problem: String? = null, val stop: Boolean = false)

    fun resolve(
        original: ModelDelegationSettings,
        settings: UltraAgentSettings?,
        primary: PlatformV2,
        profiles: List<PlatformV2>
    ): Admission {
        if (settings?.enabled != true || !original.enabled) return Admission(original)
        val policy = original.normalized()
        fun blocked(message: String) = Admission(
            policy.copy(enabled = false),
            message,
            stop = policy.reviewMode == DelegationReviewMode.REQUIRED || policy.processingOwnership == 0
        )
        if (!policy.enabled || !policy.researchEnabled || !policy.automaticResearch || policy.processingOwnership >= 100) {
            return blocked("Enable automatic preparation and allow helper work in ULTRA settings.")
        }
        val team = settings.normalized()
        val agents = listOfNotNull(team.plannerUid.takeIf { it.isNotBlank() }, team.analystUid, team.criticUid)
        if (agents.any { it.isBlank() }) return blocked("Choose both an analyst and a critic.")
        val calls = agents.size + if (policy.reviewerEnabled) 1 else 0
        if (calls > policy.effectiveLocalModelCalls()) return blocked("This team needs $calls model calls. Reduce the team or adjust the global limit.")
        if (policy.maxOutputTokens < 128) return blocked("The global output limit must allow at least 128 tokens per agent.")
        val selected = agents.map { uid ->
            val profile = profiles.singleOrNull { it.uid == uid } ?: return blocked("An assigned profile is missing. Choose another profile.")
            if (profile.model.isBlank() || DelegationPolicyResolver.reasons(profile, policy, primary).isNotEmpty()) {
                return blocked("An assigned model is unavailable under the current permissions.")
            }
            profile
        }
        if (selected.indices.any { i -> selected.take(i).any { DelegationPolicyResolver.sameModel(it, selected[i]) } }) {
            return blocked("Choose distinct models for the team roles.")
        }
        val output = minOf(team.outputTokens, policy.maxOutputTokens)
        val steps = buildList<DelegationPlanStep> {
            fun stage(id: String, uid: String, instruction: String) {
                add(
                    DelegationPlanStep(
                        id = id,
                        role = DelegationTemplate.Role.STRUCTURED_COMPARISON,
                        instruction = instruction,
                        workerUid = uid,
                        dependsOn = map { it.id },
                        outputTokens = output,
                        contract = DelegationStepContract(maximumDurationSeconds = policy.maxDelegateRuntimeSeconds)
                    )
                )
            }
            if (team.plannerUid.isNotBlank()) {
                stage("planner", team.plannerUid, "Identify the requested deliverables, constraints, evidence gaps and a short verification plan. Do not draft the answer.")
            }
            stage("analyst", team.analystUid, "Develop a candidate solution. Tie claims to supplied facts, show calculations where useful and identify assumptions that need checking.")
            stage("critic", team.criticUid, "Challenge the candidate against each user requirement. Check contradictions, counterexamples and missing evidence. Return a corrected synthesis brief with caveats and any unresolved disagreements.")
        }
        val candidate = policy.copy(
            taskPlan = DelegationTaskPlan(steps = steps, ultra = true),
            selectionMode = WorkerSelectionMode.FIXED,
            targetProfileUid = agents.first(),
            approvedWorkerUids = agents,
            fallbackPolicy = DelegationFallback.NONE,
            fallbackToAnotherProfile = false,
            templateRole = null,
            maxOutputTokens = output,
            maxLocalModelCalls = calls,
            maxConcurrentDelegates = 1,
            compactToolResults = false,
            preparationTimeoutSeconds = minOf(team.timeoutSeconds, policy.preparationTimeoutSeconds),
            localRetryLimit = 0,
            reviewerRetryLimit = 0
        )
        val reviewer = reservedReviewer(candidate, profiles, primary)
        if (policy.reviewMode == DelegationReviewMode.REQUIRED &&
            (reviewer == null || !reviewerEligible(reviewer, candidate, primary) || selected.any { CanonicalModelIdentity.independence(it, reviewer) != ModelIndependence.DIFFERENT })
        ) {
            return blocked("Choose an eligible independent reviewer outside this team.")
        }
        if (reviewer != null && selected.any { DelegationPolicyResolver.sameModel(it, reviewer) }) {
            return blocked("The reviewer cannot also occupy a team role.")
        }
        return Admission(candidate)
    }

    /** Never switch assignments or spend a larger allowance mid-turn after settings change. */
    fun stillAllowed(admitted: ModelDelegationSettings, live: ModelDelegationSettings, team: UltraAgentSettings?): Boolean {
        if (!admitted.taskPlan.ultra) return true
        if (team?.enabled != true || !live.enabled || !live.researchEnabled || !live.automaticResearch || live.processingOwnership >= 100) return false
        val workers = admitted.taskPlan.steps.map { it.workerUid }
        if (workers != listOfNotNull(team.plannerUid.takeIf { it.isNotBlank() }, team.analystUid, team.criticUid)) return false
        return workers.all { live.approvedWorkerUids == null || it in live.approvedWorkerUids || it == live.targetProfileUid } &&
            admitted.maxOutputTokens <= minOf(team.outputTokens, live.maxOutputTokens) &&
            admitted.preparationTimeoutSeconds <= minOf(team.timeoutSeconds, live.preparationTimeoutSeconds) &&
            admitted.maxLocalModelCalls <= live.effectiveLocalModelCalls() &&
            admitted.maxInputTokensPerDelegate <= live.maxInputTokensPerDelegate &&
            admitted.maxDelegateRuntimeSeconds <= live.maxDelegateRuntimeSeconds &&
            admitted.reviewerProfileUid == live.reviewerProfileUid &&
            admitted.reviewMode == live.reviewMode &&
            (live.reviewerEnabled == admitted.reviewerEnabled || admitted.processingOwnership == 0 && live.processingOwnership > 0 && admitted.reviewerEnabled)
    }

    fun handoff(steps: List<DelegationStepCheckpoint>, maxCharacters: Int): String {
        val complete = steps.all { it.status == PlanStepState.COMPLETE }
        val header = if (complete) {
            "ULTRA 1.0 · Advisory drafts only. Synthesize the answer, resolve conflicts and verify claims against original evidence. Agent agreement proves nothing."
        } else {
            "[UNVERIFIED] ULTRA 1.0 · Incomplete team. Check the following partial drafts independently. Do not claim verification."
        }
        val labels = steps.map { "\n" + it.id + " · " + it.status + "\n" }
        val room = (maxCharacters - header.length - labels.sumOf { it.length }).coerceAtLeast(0)
        var remaining = room
        var count = steps.count { it.output.isNotEmpty() }
        return buildString {
            append(header)
            steps.forEachIndexed { index, step ->
                append(labels[index])
                if (step.output.isNotEmpty()) {
                    val allowance = remaining / count--
                    val text = if (step.output.length <= allowance) {
                        step.output
                    } else {
                        val cut = (allowance - 1).coerceAtLeast(0)
                        step.output.take(cut).dropLastWhile { it.isHighSurrogate() } + "…".take(allowance)
                    }
                    append(text)
                    remaining -= text.length
                }
            }
        }.take(maxCharacters)
    }
}
