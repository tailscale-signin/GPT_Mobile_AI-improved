package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** Bounded failure identity shared by the durable verdict, run assessment and terminal presentation. */
internal object GitHubCausalFailure {
    const val KEY = "causal_failure"
    val uncertainOutcomeCodes = setOf("GATEWAY_OUTCOME_UNKNOWN", "TOOL_OUTCOME_UNKNOWN", "GATEWAY_TOOL_OUTCOME_UNKNOWN", "REMOTE_OUTCOME_UNKNOWN", "RECONCILIATION_REQUIRED", "UNKNOWN_WRITE_RESULT", "EXECUTION_OPERATION_UNKNOWN_OUTCOME", "GATEWAY_ADMISSION_UNCONFIRMED", "PROVIDER_WAIT_OUTCOME_UNKNOWN", "DISPATCH_OUTCOME_UNKNOWN")
    private const val SCHEMA = "github.causal-failure.v1"
    private val identifier = Regex("[A-Za-z0-9_:-]{1,100}")
    private val gatewayFailures = mapOf(
        "MUTATION_OUTCOME" to ("UNKNOWN" to "RECONCILE_REMOTE_OUTCOME"),
        "HOST_LIFECYCLE" to ("TEMPORARY" to "RESUME_SAVED_STAGE"),
        "PROVIDER_QUOTA" to ("TEMPORARY" to "WAIT_FOR_PROVIDER_CAPACITY"),
        "MODEL_READINESS" to ("TEMPORARY" to "WAIT_FOR_SELECTED_MODEL"),
        "INFERENCE_TRANSPORT" to ("TEMPORARY" to "WAIT_FOR_SELECTED_BACKEND"),
        "DURABLE_STORAGE" to ("PREREQUISITE" to "RESTORE_DURABLE_STORAGE"),
        "AUTHENTICATION" to ("PREREQUISITE" to "RESTORE_SELECTED_ACCOUNT_AUTHENTICATION"),
        "PROVIDER_CREDITS" to ("PREREQUISITE" to "RESTORE_PROVIDER_CREDITS"),
        "AUTHORIZATION" to ("PREREQUISITE" to "REVIEW_CURRENT_EXECUTION_AUTHORITY"),
        "EXECUTION_INTERRUPTED" to ("PREREQUISITE" to "REVIEW_CANCELLATION_AND_LIMITS"),
        "TRANSPORT" to ("TEMPORARY" to "RETRY_ORIGINAL_STAGE_WITHIN_BUDGET"),
        "INFERENCE_ADMISSION" to ("PREREQUISITE" to "REVIEW_SELECTED_MODEL_CAPACITY"),
        "EXECUTION_CONTRACT" to ("PREREQUISITE" to "REVIEW_BOUND_EXECUTION_CONTRACT"),
        "INPUT_CONTRACT" to ("PERMANENT" to "REVIEW_REJECTED_STAGE_INPUTS"),
        "UNCLASSIFIED" to ("PREREQUISITE" to "REVIEW_RETAINED_EVIDENCE")
    )

    /** Gateway recovery v1 is diagnostic data, never a retry grant or server-provided command. */
    fun gatewayClassification(value: JsonObject?): JsonObject? {
        val category = value.field("category")
        val expected = gatewayFailures[category] ?: return null
        if (value?.get("schema_version") != JsonPrimitive(1) ||
            value.field("condition") != expected.first ||
            value.field("recovery_action") != expected.second ||
            value["requires_reconciliation"] != JsonPrimitive(category == "MUTATION_OUTCOME") ||
            value["authorizes_retry"] != JsonPrimitive(false) ||
            value["requires_original_criterion_verification"] != JsonPrimitive(true)
        ) {
            return null
        }
        return JsonObject(value.filterKeys { it in setOf("schema_version", "category", "condition", "recovery_action", "requires_reconciliation", "authorizes_retry", "requires_original_criterion_verification") })
    }

    fun capture(report: JsonObject): JsonObject? {
        val original = (report["original_failure"] as? JsonObject) ?: (report["blocked_reason"] as? JsonObject)
        val verification = report["verification_failure"] as? JsonObject
        val code = original.failureCode().ifBlank { report.field("failure_code") }.ifBlank { report.field("error_code") }.ifBlank { verification.failureCode() }
            .takeIf(identifier::matches) ?: return null
        val source = if (original.failureCode() == code) original else verification?.takeIf { it.failureCode() == code }
        val originalIsPrimary = original != null && original.failureCode() == code
        val stage = source.field("failed_stage").ifBlank { if (originalIsPrimary) "stage_not_recorded" else report.field("failed_stage") }
            .takeIf(identifier::matches) ?: "task_acceptance"
        val decision = GitHubEffectiveRecovery.resolve(report)
        val layers = listOfNotNull(report, source)
        val classification = gatewayClassification((source ?: report)["failure_classification"] as? JsonObject)
        val diagnosticOnly = classification != null || code in GatewayEngineeringPrerequisites.taskCodes
        val retryable = code != GitHubVerificationFault.CODE &&
            layers.none { it["retryable"] == JsonPrimitive(false) || it["retryable_without_new_input"] == JsonPrimitive(false) } &&
            layers.any { it["retryable"] == JsonPrimitive(true) || it["retryable_without_new_input"] == JsonPrimitive(true) }
        return buildJsonObject {
            put("schema", SCHEMA)
            put("code", code)
            put("failed_stage", stage)
            put("recovery_action", decision.action)
            put("retryable", !diagnosticOnly && retryable && decision.continueWork)
            put("user_verification_retry_allowed", !diagnosticOnly && decision.verificationOnly)
            put("request_replay_allowed", false)
            put("resume_allowed", !diagnosticOnly && decision.continueWork)
            classification?.let { put("failure_classification", it) }
            if (layers.any { it["requires_reconciliation"] == JsonPrimitive(true) } || decision.kind == GitHubEffectiveRecovery.Kind.RECONCILE_REMOTE_OUTCOME) put("requires_reconciliation", true)
        }
    }

    fun retained(value: JsonObject?): JsonObject? {
        if (value?.get("schema") != JsonPrimitive(SCHEMA) ||
            !identifier.matches(value.field("code")) ||
            !identifier.matches(value.field("failed_stage")) ||
            !identifier.matches(value.field("recovery_action")) ||
            value["request_replay_allowed"] != JsonPrimitive(false) ||
            value["requires_reconciliation"]?.let { it !in setOf(JsonPrimitive(true), JsonPrimitive(false)) } == true ||
            listOf("retryable", "resume_allowed", "user_verification_retry_allowed").any { (value[it] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull == null }
        ) {
            return null
        }
        val classification = if ("failure_classification" in value) gatewayClassification(value["failure_classification"] as? JsonObject) ?: return null else null
        if ((classification != null || value.field("code") in GatewayEngineeringPrerequisites.taskCodes) &&
            listOf("retryable", "resume_allowed", "user_verification_retry_allowed").any { value[it] != JsonPrimitive(false) }
        ) {
            return null
        }
        if (classification?.get("requires_reconciliation") == JsonPrimitive(true) && value["requires_reconciliation"] != JsonPrimitive(true)) return null
        return JsonObject(
            value.filterKeys { it in setOf("schema", "code", "failed_stage", "recovery_action", "retryable", "resume_allowed", "user_verification_retry_allowed", "request_replay_allowed", "requires_reconciliation") } +
                if (classification == null) emptyMap() else mapOf("failure_classification" to classification)
        )
    }

    fun text(value: JsonObject?, key: String): String? = retained(value)?.field(key)?.takeIf(String::isNotBlank)

    private fun JsonObject?.failureCode() = field("code").ifBlank { field("error_code") }

    private fun JsonObject?.field(key: String) = (this?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull.orEmpty()
}
