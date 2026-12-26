package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.context.CapturedProviderAuthority
import dev.chungjungsoo.gptmobile.data.context.ConfiguredDispatchAuthority
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** A length claim is durable before this plan is created. Tool wakes and transport resumes are separate. */
internal data class GitHubSynthesisPlan(val attempt: Int, val limit: Int, val lengthClaim: Boolean) {
    init {
        require(attempt in 0..limit && (!lengthClaim || attempt > 0))
    }

    fun instruction(visibleTokens: Int, request: String, draft: String): String {
        if (!lengthClaim || draft.isBlank()) {
            return "Continue the accepted GitHub task from confirmed results. Request the next indispensable authorized action directly or finish with the supported answer and any unresolved requirement. Do not replay completed work."
        }
        val final = attempt == limit
        val goal = LongResponsePolicy.requestedWords(request)
        val structured = ToolControlOutput.requestedJson(request) || draft.trimStart().startsWith('{') || draft.trimStart().startsWith('[')
        val target = minOf(if (final) 192 else 480, (visibleTokens / 4).coerceAtLeast(1))
        return buildString {
            append("Output continuation $attempt of $limit. Continue at the exact stopping point of the private draft. ")
            if (final) append("This is the last length request. Finish now. ")
            if (structured) {
                append("Complete the requested structure without adding prose or repeating its prefix. ")
            } else {
                if (goal == null) {
                    append("Aim for at most $target additional words. ")
                } else {
                    append("Keep the requested $goal-word goal across the whole answer within the remaining allowance. ")
                }
                append("Finish the open paragraph or table. Skip repeated sections and new appendices. ")
                append("Prioritize missing requirements. Cite exact receipt IDs and observation times. Separate observations, inferences and recommendations. ")
                append("Respect the recorded comparison scope. Distinguish file inventory, source inspected and tests executed. Correct conflicting draft claims. ")
            }
            append("State any remaining gaps. Never claim unverified completion. If an essential authorized operation is missing, request it directly without repeating completed work.")
        }
    }

    companion object {
        /** Compare the accepted policy apart from the knobs that determine the output window.
         * Each dispatch still validates the entire current authority, including inherited grants.
         */
        fun capacityScope(authority: CapturedProviderAuthority?, features: AppFeatureSettings): String? {
            val owner = authority ?: return null
            val profile = owner.profileWithoutOutputLimitRevision ?: return null
            val budget = owner.acceptedTokenBudget ?: return null
            val accepted = features.copy(tokenBudget = budget)
            if (ConfiguredDispatchAuthority.policyRevision(accepted, owner.profileUid, owner.chatId) != owner.policyRevision) return null
            val fixed = budget.copy(contextTokens = Int.MAX_VALUE, outputTokens = 0, profileContextCeilings = emptyMap())
            val policy = ConfiguredDispatchAuthority.policyRevision(accepted.copy(tokenBudget = fixed), owner.profileUid, owner.chatId)
            val parents = owner.parents.map { capacityScope(it, features) ?: return null }
            return researchHash("$profile|${owner.chatId}|${owner.routeRevision}|$policy|${owner.permissionRevision}|$parents")
        }

        /** Capacity changes can revise the tool journal key. They cannot select a different task or route. */
        fun canResume(saved: JsonObject, current: JsonObject): Boolean {
            val old = saved["context"] as? JsonObject ?: return false
            fun capacity(row: JsonObject) = (row["continuation_capacity"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: 0
            val scope = (old["capacity_scope"] as? JsonPrimitive)?.content ?: return false
            val variable = setOf("continuation_capacity", "tool_checkpoint_binding")
            return scope.matches(Regex("[a-f0-9]{64}")) &&
                old["task_binding"] != null &&
                old - variable == current - variable &&
                capacity(old) > 0 &&
                capacity(current) > capacity(old) &&
                saved["resume_kind"] == JsonPrimitive("OUTPUT_CONTINUATION") &&
                saved["draft_kind"] == JsonPrimitive("UNVERIFIED_VISIBLE_DRAFT") &&
                !(saved["draft"] as? JsonPrimitive)?.takeIf { it.isString }?.content.isNullOrBlank() &&
                saved["pending_calls"] == null &&
                saved["requires_reconciliation"] != JsonPrimitive(true)
        }
    }
}
