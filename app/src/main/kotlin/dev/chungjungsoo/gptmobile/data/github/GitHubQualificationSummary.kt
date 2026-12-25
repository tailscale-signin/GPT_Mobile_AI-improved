package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Capability counts describe the accepted qualification scope, never overall task completion. */
internal object GitHubQualificationSummary {
    fun scope(task: String): String = when {
        GitHubIntegrationTestMode.selected(task) == GitHubIntegrationTestMode.FIXTURE -> "SUPPORTED_FIXTURE_QUALIFICATION"
        GitHubIntegrationTestMode.selected(task) == GitHubIntegrationTestMode.MUTATION -> "EXACT_MUTATION_QUALIFICATION"
        GitHubIntegrationTestMode.selected(task) == GitHubIntegrationTestMode.PROTECTED_RESOURCE -> "PROTECTED_RESOURCE_QUALIFICATION"
        GitHubChecklistScope.readOnly(task) -> "READ_ONLY_INSPECTION"
        GitHubChecklistScope.supportedFixturePlan(task) -> "SUPPORTED_FIXTURE_QUALIFICATION"
        else -> "FULL_LIVE_QUALIFICATION"
    }

    fun scopeLabel(task: String): String = when (scope(task)) {
        "READ_ONLY_INSPECTION" -> "Read-only inspection"
        "SUPPORTED_FIXTURE_QUALIFICATION" -> "Supported fixture qualification"
        "EXACT_MUTATION_QUALIFICATION" -> "Exact approved mutation qualification"
        "PROTECTED_RESOURCE_QUALIFICATION" -> "Separately approved protected-resource qualification"
        else -> "Full live qualification"
    }

    fun snapshot(task: String, capabilities: JsonArray): JsonObject {
        val rows = capabilities.filterIsInstance<JsonObject>()
        val required = rows.filter { it["required"] == JsonPrimitive(true) }
        val outcomes = required.groupingBy { row ->
            when {
                row.text("acceptance_state") == "PASS" -> "passed"
                row.text("status") == "FAILED" -> "failed"
                row.text("status") in setOf("BLOCKED", "CONDITIONAL", "WAITING_FOR_APPROVAL", "PREFLIGHT_REJECTED") -> "blocked"
                else -> "untested"
            }
        }.eachCount()
        return buildJsonObject {
            put("scope", scope(task))
            put("scope_label", scopeLabel(task))
            put("required", required.size)
            put("excluded", rows.size - required.size)
            for (state in listOf("passed", "failed", "blocked", "untested")) put(state, outcomes.getOrDefault(state, 0))
            put("remaining", required.size - outcomes.getOrDefault("passed", 0))
            put("scope_authority", "ACCEPTED_TASK")
            put("counts_basis", "REQUIRED_CAPABILITY_ACCEPTANCE")
            put("task_criteria_are_separate", true)
            put("permissions_changed", false)
            put("capability_states", capabilityStates(capabilities))
        }
    }

    /** Availability, an attempt and verified behavior have different denominators. */
    fun capabilityStates(capabilities: JsonArray): JsonObject {
        val rows = capabilities.filterIsInstance<JsonObject>()
        val terminal = rows.groupingBy { row ->
            when {
                row["required"] != JsonPrimitive(true) || row.text("status") in setOf("OUT_OF_SCOPE", "NOT_REQUESTED", "SKIPPED_UNSAFE") -> "policy_skipped"
                row.text("acceptance_state") == "PASS" -> "verified"
                row.text("status") in setOf("FAILED", "CLEANUP_FAILED") -> "execution_failed"
                row.text("status") in setOf("BLOCKED", "CONDITIONAL", "WAITING_FOR_APPROVAL", "PREFLIGHT_REJECTED", "BLOCKED_PREREQUISITE", "NOT_AUTHORIZED") -> "prerequisite_blocked"
                else -> "not_verified"
            }
        }.eachCount()
        return buildJsonObject {
            put("catalog_rows_available", rows.size)
            put("attempted", rows.count { ((it["attempted"] as? JsonPrimitive)?.intOrNull ?: 0) > 0 })
            for (state in listOf("verified", "policy_skipped", "prerequisite_blocked", "execution_failed", "not_verified")) put(state, terminal.getOrDefault(state, 0))
            put("terminal_states_disjoint", true)
            put("attempted_overlaps_terminal_states", true)
            put("availability_is_execution_proof", false)
            put("scope", "Authorized catalog rows; policy_skipped includes capabilities outside the accepted sample/read-only scope. Attempts are retained observations and can stop before remote dispatch. Only verified rows satisfy capability acceptance.")
        }
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
