package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** A measured preparation assessment, never a replacement for capability acceptance. */
internal object GitHubConformanceFeasibility {
    fun snapshot(
        dependencies: JsonObject,
        budget: JsonObject,
        remainingCalls: Int?,
        readyReadCount: Int,
        fixtureStartMinimum: Int,
        fixtureAdmissible: Boolean,
        workflowObservation: String?,
        fixtureStepPrepared: Boolean = false
    ): JsonObject {
        val nodes = (dependencies["nodes"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val pending = nodes.filter { it["required"] == JsonPrimitive(true) && it.text("readiness") !in setOf("ALREADY_OBSERVED", "EXCLUDED") }
        val blocked = pending.filter { it.text("readiness") != "READY_NOW" }
        val fixtureRequired = pending.any { it.text("required_fixture") != "NOT_REQUIRED" }
        val cleanup = budget.number("cleanup_reserve") ?: 0
        val verification = budget.number("verification_reserve") ?: 0
        val reads = readyReadCount.coerceAtLeast(0)
        val readAllowance = remainingCalls?.let { (it.toLong() - cleanup - verification).coerceAtLeast(0) }
        val fixtureShortfall = remainingCalls?.let { (fixtureStartMinimum.toLong() - it).coerceAtLeast(0) }
        val state = when {
            budget.text("stop_reason") == "ACCEPTED_TASK_DEADLINE_REACHED" -> "ACCEPTED_WINDOW_EXPIRED"
            remainingCalls == 0 -> "ACCEPTED_CALLS_EXHAUSTED"
            pending.isEmpty() -> "NO_PENDING_CAPABILITY_PREREQUISITES"
            reads > 0 && readAllowance != 0L -> "INDEPENDENT_READS_AVAILABLE"
            fixtureAdmissible || fixtureStepPrepared -> "OWNED_FIXTURE_STEP_AVAILABLE"
            readAllowance == 0L -> "RESERVED_OBLIGATIONS_ONLY"
            blocked.isNotEmpty() && blocked.all { it.text("readiness") in setOf("REQUIRES_CONTINUATION", "REQUIRES_READ_IDENTIFIER") } -> "DEPENDENCY_READS_REQUIRED"
            blocked.isNotEmpty() && blocked.all { it.text("readiness") == "REQUIRES_RECOVERY" } -> "RECOVERY_REQUIRED"
            else -> "EXTERNAL_PREREQUISITES_REQUIRED"
        }
        return buildJsonObject {
            put("schema", "github.conformance-feasibility.v1")
            put("state", state)
            put("accepted_mode", dependencies["mode"] ?: JsonNull)
            put("accepted_scope_unchanged", true)
            put("execution_verified", false)
            put("remaining_calls_known", remainingCalls != null)
            put("remaining_calls", remainingCalls?.let(::JsonPrimitive) ?: JsonNull)
            put("ready_read_call_lower_bound", reads)
            put("read_allowance_after_reserves", readAllowance?.let(::JsonPrimitive) ?: JsonNull)
            put("ready_read_call_shortfall", readAllowance?.let { JsonPrimitive((reads.toLong() - it).coerceAtLeast(0)) } ?: JsonNull)
            put("cleanup_reserve", cleanup)
            put("verification_reserve", verification)
            put("fixture_required", fixtureRequired)
            put("fixture_start_minimum", fixtureStartMinimum)
            put("fixture_call_shortfall", if (fixtureRequired) fixtureShortfall?.let(::JsonPrimitive) ?: JsonNull else JsonPrimitive(0))
            put("fixture_creation_admissible", fixtureAdmissible)
            put("owned_fixture_step_prepared", fixtureStepPrepared)
            put("required_pending_count", pending.size)
            put("externally_blocked_count", blocked.count { it.text("readiness") !in setOf("PAUSED_BY_ACCEPTED_BUDGET", "REQUIRES_CONTINUATION", "REQUIRES_RECOVERY") })
            put("prerequisite_counts", buildJsonObject { blocked.groupingBy { it.text("readiness") }.eachCount().forEach { (state, count) -> put(state, count) } })
            put("blocked_capabilities", JsonArray(blocked.mapNotNull { it["capability"] }))
            workflowObservation?.let { put("workflow_dependency_observation", it) }
            put("full_qualification_requires", "The unchanged requested scope, complete authoritative denominator, qualifying execution receipts, and verified owned cleanup. Ready recipes and HTTP success do not satisfy these obligations.")
            put("minimum_cost_scope", "One call per distinct currently prepared read; required discovery, future dependencies and retries may cost more. Fixture cost is a separate guarded lifecycle minimum and is not added twice to read obligations.")
        }
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.intOrNull?.coerceAtLeast(0)
}
