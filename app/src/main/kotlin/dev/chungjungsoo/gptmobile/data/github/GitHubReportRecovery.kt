package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Closed recovery descriptions identify a missing resource, never grant an attempt or tool authority. */
internal object GitHubReportRecovery {
    data class Guidance(val resource: String, val action: String, val description: String)

    fun guidance(code: String?, report: JsonObject? = null): Guidance? = when (code) {
        "REPLAY_EVIDENCE_REQUIRED", "REPLAY_EVIDENCE_NOT_DELIVERED" -> Guidance(
            "SAVED_PAGE_NOTES",
            "INSPECT_CHECKPOINTED_READING_NOTES",
            "Inspect the checkpointed page identities, note allowance and recorded reader failure. Resume only pending page delivery under its existing allowance; do not repeat completed repository operations."
        )
        "INVALID_ARGUMENTS", "ARGUMENT_REPAIR_EXHAUSTED", "DISCOVERY_ARGUMENTS_INVALID" -> Guidance(
            "TOOL_ARGUMENTS",
            "CORRECT_RECORDED_TOOL_SELECTOR",
            "Use the recorded rejected call and its exact authorized contract to correct the selector or argument types. An unchanged proposal cannot renew its repair allowance."
        )
        "REQUIRED_TOOL_CAPABILITY_UNAVAILABLE", "CATALOG_NO_GITHUB_CAPABILITIES" -> Guidance(
            "AUTHORIZED_TOOL_CAPABILITY",
            "RESTORE_REQUIRED_AUTHORIZED_CAPABILITY",
            "Inspect the selected connection's authorized, executable and advertised capability counts. Restore the missing prerequisite within the accepted task scope before resuming; a cached schema is not execution permission."
        )
        "CONTEXT_CAPACITY_EXCEEDED", "GITHUB_TOOL_CONTEXT_BUDGET", "UNDELIVERED_TOOL_RESULT_REPLAY_OVERFLOW", "REPLAY_CONTEXT_CAPACITY_EXCEEDED" -> Guidance(
            "CONTEXT_CAPACITY",
            "FIT_REQUIRED_CONTEXT_AND_EVIDENCE",
            "Inspect the measured context limit and required schema or pending result size. Fit optional context or admit a supported larger allowance while retaining exact pending evidence and authorization."
        )
        "GITHUB_EVIDENCE_REQUIRED", "GITHUB_EVIDENCE_INCOMPLETE", "GITHUB_TASK_INCOMPLETE", null -> {
            val pending = (report?.get("remaining_requirements") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            if (pending.any { it["acceptance_evaluator_branch"] == JsonPrimitive("ACCEPTANCE_MAPPING_REQUIRED") || it["acceptance_mismatch"] == JsonPrimitive("ACCEPTANCE_MAPPING_REQUIRED") }) {
                Guidance(
                    "ACCEPTANCE_MAPPING",
                    "MAP_ACCEPTED_CRITERION_TO_PROOF",
                    "Map the first unfinished accepted criterion to its exact source or execution proof, preserving its conditions and permissions. Keep verified criteria and receipts."
                )
            } else {
                Guidance(
                    "ACCEPTANCE_PROOF",
                    "CONTINUE_FROM_THE_FIRST_UNVERIFIED_CRITERION",
                    "Read or verify only the missing proof for the first unfinished criterion. Preserve successful observations; provider response completion does not complete the engineering task."
                )
            }
        }
        else -> null
    }

    fun diagnostics(guidance: Guidance?, report: JsonObject): JsonObject = buildJsonObject {
        put("state_scope", "TASK_ACCEPTANCE")
        put("resume_scope", "TASK_ACCEPTANCE")
        put("next_action_scope", "TASK_ACCEPTANCE")
        put("provider_output_evaluated", false)
        guidance?.let { put("blocking_resource", it.resource) }
        (report["remaining_requirements"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().firstOrNull()?.let { first ->
            (first["id"] as? JsonPrimitive)?.takeIf { it.isString && it.content.length in 1..160 }?.let { put("next_requirement_id", it) }
        }
    }
}
