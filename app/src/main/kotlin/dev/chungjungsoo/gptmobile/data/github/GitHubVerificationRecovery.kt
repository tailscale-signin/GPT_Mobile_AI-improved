package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.ToolFailureMetadata
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Corrective guidance is derived from the observed stage; a rejection is never a sent write. */
internal object GitHubVerificationRecovery {
    private val policyFields = setOf(
        "budget", "spend", "profile", "plugins", "tools", "remoteMcp", "location", "assist", "assistPolicy", "delegation",
        "conversationDelegation", "conversationResearch", "conversationGateway", "researchEnabled", "researchReviewer", "reasoning",
        "githubProfileSelection", "githubProfileOverride", "githubProfileOverride.intelligenceLevel", "githubProfileOverride.contextVariant", "engineering", "llamaReasoning"
    ) + setOf(
        "removed", "id", "uid", "name", "compatibleType", "enabled", "apiUrl", "token", "secretRef", "model", "temperature",
        "topP", "topK", "maxTokens", "accelerator", "systemPrompt", "stream", "reasoning", "timeout", "maxToolCalls",
        "harassmentSafetyThreshold", "hateSpeechSafetyThreshold", "sexuallyExplicitSafetyThreshold", "dangerousContentSafetyThreshold",
        "openRouterRouting", "disableAllTools", "disableRemoteTools", "disableLocalTools", "ollamaOptions", "labels", "isFavorite",
        "batchMode", "batchApiUrl", "providerConnectionUid"
    ).map { "profile.$it" }

    fun authorizationBlocked(code: String): Boolean = code in ToolFailureMetadata.authorityInvalidationCodes ||
        code in setOf("AUTH_REQUIRED", "AUTH_FAILED", "AUTH_FAILURE", "GITHUB_SSO_REQUIRED") ||
        code.contains("PERMISSION") ||
        code.contains("AUTHORIZATION") ||
        code.contains("SCOPE_MISMATCH")

    fun advice(failures: List<JsonObject>): String {
        val codes = failures.map { it.text("error_code") }.toSet()
        return when {
            failures.any { (it["execution"] as? JsonObject)?.get("index_outcome_unknown") == JsonPrimitive(true) && it.text("tool").githubOperationFamily() == "repository_graph" } ->
                "Check the original index attempt with graph status on the same Gateway and revision. Continue the saved audit once that attempt is confirmed."
            failures.any { it.text("error_code") in dev.chungjungsoo.gptmobile.data.agent.ToolResultEnvelope.unknownOutcomeCodes || it.text("error_code") == "UNKNOWN_OUTCOME" || (it["execution"] as? JsonObject)?.get("requires_reconciliation") == JsonPrimitive(true) } ->
                "Reconcile the exact uncertain remote operation from its saved receipt before another mutation; a lost response is not permission to repeat a write. Resolve any separate access or rate-limit failure after preserving this recovery requirement."
            codes.any { it in ToolFailureMetadata.authorityInvalidationCodes } -> policyAdvice(failures)
            "AUTH_REQUIRED" in codes && failures.filter { it.text("error_code") == "AUTH_REQUIRED" }.all { it["dispatched"] == JsonPrimitive(false) } ->
                "Authentication/permission was rejected before dispatch. Review this tool's selected connection and conversation source/destination grants. The legacy AUTH_REQUIRED label alone does not prove a GitHub token expired. Do not repeat the unchanged request."
            codes.any(::authorizationBlocked) ->
                "Review the selected connection, repository access and tool grants; reconnect the same GitHub account only when a remote authentication rejection or expired credential is established. Unchanged authorization failures are not retried."
            "REPOSITORY_GRAPH_UNAVAILABLE" in codes ->
                "Check graph readiness on the selected gateway: its host GitHub connection, durable storage, graph service and protocol. Use separately authorized native repository reads while unavailable; their receipts do not prove graph coverage. Retry graph status only after recovery, never replay graph writes."
            "GRAPH_CONFIGURATION_REQUIRED" in codes ->
                "Configure the selected private gateway profile, persistent engineering memory and graph service in GitHub settings. No profile substitution or automatic permission change is allowed."
            codes.any { it.startsWith("SAVED_VIEW_") || it == "RETAINED_RESULT_CAPACITY" } ->
                "Use the exact retained read-only recovery recipe once; retain the unavailable result if reopening fails. Never replay a write to recover its output."
            "INVALID_ARGUMENTS" in codes ->
                "Use identifiers and required fields from the matching inventory and current tool schema; retry only corrected read arguments."
            codes.any { it in setOf("GITHUB_NOT_FOUND_OR_HIDDEN", "GITHUB_NOT_FOUND_OR_INACCESSIBLE") } ->
                "Check the observed resource, permissions and retention; a missing response does not prove deletion. Log sampling permits one different executed job."
            codes.any { it.contains("RATE_LIMIT") } ->
                "Wait until the recorded retry deadline before an authorized read."
            failures.any(GitHubTransportRecovery::retryable) ->
                "Resume the exact operation after GitHub transport recovers. The saved receipt confirms no mutation was sent."
            codes.any { it in GitHubFailurePolicy.codes } -> codes.filter { it in GitHubFailurePolicy.codes }.sorted().joinToString(" ") { GitHubFailurePolicy.recoveryHint(it) }
            else -> "Inspect the retained error, exact resource and recorded dispatch stage; correct its cause before retrying. A failed read is not an uncertain write."
        }
    }

    fun watchPlanningChange(receipt: JsonObject): Boolean {
        if (receipt.text("tool").githubOperationFamily() != "github_watch_checks" || receipt.text("error_code") != "DISPATCH_POLICY_CHANGED") return false
        val execution = receipt["execution"] as? JsonObject ?: return false
        if (execution["requires_reconciliation"] == JsonPrimitive(true)) return false
        val fields = (execution["changed_policy_fields"] as? JsonArray)?.map { (it as? JsonPrimitive)?.contentOrNull }?.toSet() ?: return false
        return "githubProfileOverride.intelligenceLevel" in fields && fields.all { it in setOf("githubProfileOverride", "githubProfileOverride.intelligenceLevel") }
    }

    private fun policyAdvice(failures: List<JsonObject>): String {
        val fields = failures.filter { it.text("error_code") in ToolFailureMetadata.authorityInvalidationCodes }.flatMap {
            (((it["execution"] as? JsonObject)?.get("changed_policy_fields") as? JsonArray).orEmpty())
                .mapNotNull { field -> (field as? JsonPrimitive)?.contentOrNull?.takeIf(policyFields::contains) }
        }.distinct().sorted()
        return buildString {
            append("Execution settings changed. ")
            if (fields.isNotEmpty()) append("Recorded fields: ").append(fields.joinToString(", ")).append(". ")
            append("Review the selected profile, connection and tool grants, then resume the saved task to validate the current settings. ")
            append("An authorized read rejected before dispatch can receive one fresh attempt under the new authorization revision; unchanged rejections stay recorded. ")
            append("Completed writes and uncertain outcomes retain their original receipts and are not replayed by this recovery.")
        }
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
