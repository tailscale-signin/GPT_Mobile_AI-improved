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
    private const val SCHEMA = "github.causal-failure.v1"
    private val identifier = Regex("[A-Za-z0-9_:-]{1,100}")

    fun capture(report: JsonObject): JsonObject? {
        val original = report["original_failure"] as? JsonObject
        val verification = report["verification_failure"] as? JsonObject
        val code = original.field("code").ifBlank { report.field("failure_code") }.ifBlank { verification.field("code") }
            .takeIf(identifier::matches) ?: return null
        val source = if (original.field("code") == code) original else verification?.takeIf { it.field("code") == code }
        val originalIsPrimary = original != null && original.field("code") == code
        val stage = source.field("failed_stage").ifBlank { if (originalIsPrimary) "stage_not_recorded" else report.field("failed_stage") }
            .takeIf(identifier::matches) ?: "task_acceptance"
        val decision = GitHubEffectiveRecovery.resolve(report)
        val layers = listOfNotNull(report, source)
        val retryable = code != GitHubVerificationFault.CODE &&
            layers.none { it["retryable"] == JsonPrimitive(false) || it["retryable_without_new_input"] == JsonPrimitive(false) } &&
            layers.any { it["retryable"] == JsonPrimitive(true) || it["retryable_without_new_input"] == JsonPrimitive(true) }
        return buildJsonObject {
            put("schema", SCHEMA)
            put("code", code)
            put("failed_stage", stage)
            put("recovery_action", decision.action)
            put("retryable", retryable && decision.continueWork)
            put("user_verification_retry_allowed", decision.verificationOnly)
            put("request_replay_allowed", false)
            put("resume_allowed", decision.continueWork)
            if (layers.any { it["requires_reconciliation"] == JsonPrimitive(true) }) put("requires_reconciliation", true)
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
        return JsonObject(value.filterKeys { it in setOf("schema", "code", "failed_stage", "recovery_action", "retryable", "resume_allowed", "user_verification_retry_allowed", "request_replay_allowed", "requires_reconciliation") })
    }

    fun text(value: JsonObject?, key: String): String? = retained(value)?.field(key)?.takeIf(String::isNotBlank)

    private fun JsonObject?.field(key: String) = (this?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull.orEmpty()
}
