package dev.chungjungsoo.gptmobile.data.agent.tool

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Value-free advice from current, versioned observations. It never supplies arguments or a grant. */
internal object ProfileToolFailureKnowledge {
    const val VERSION = 1
    const val MAX_AGE_MS = 24 * 60 * 60_000L

    /**
     * Instance-owned local planning observations share the contract-bound, expiring
     * failure-knowledge policy. Keys are hashes of current task/scope, authority,
     * runtime, capacity and contracts; values cannot grant authority or supply facts.
     */
    class PlanningMemory(private val now: () -> Long = System::currentTimeMillis) {
        private data class Failure(val key: String, val schemas: String, val component: String, val at: Long)
        private val observations = ArrayDeque<Failure>()

        @Synchronized
        fun rejected(key: String, schemas: String, component: String) {
            require(key.matches(Regex("[a-f0-9]{64}")) && schemas.matches(Regex("[a-f0-9]{64}")))
            expire()
            observations.removeAll { it.key == key && it.schemas == schemas }
            observations.addLast(Failure(key, schemas, component.takeIf { it.matches(Regex("[a-z_]{1,64}")) } ?: "unknown", now()))
            while (observations.size > 32) observations.removeFirst()
        }

        @Synchronized
        fun failed(key: String, schemas: String): Boolean {
            expire()
            return observations.any { it.key == key && it.schemas == schemas }
        }

        private fun expire() {
            val time = now()
            observations.removeAll { time - it.at !in 0 until MAX_AGE_MS }
        }
    }

    enum class Remedy(val guidance: String) {
        REPAIR_ARGUMENTS("Read the selected action's current required fields and repair only the rejected constraint."),
        REFRESH_CONTRACT("Refresh this source's current declaration before proposing another call."),
        READ_PREREQUISITE("Read the current prerequisite state before proposing the dependent action."),
        RECONCILE_OUTCOME("Reconcile the original operation identity; do not replay an uncertain mutation."),
        CHECK_AUTHORITY("Recheck current authorization; historical success cannot grant access."),
        WAIT_FOR_CAPACITY("Honor the current retry time and shared request budget before retrying.")
    }

    data class Observation(
        val fingerprint: String,
        val action: String?,
        val error: String?,
        val at: Long,
        val version: Int = VERSION,
        val sequence: Long = 0
    )

    data class Lesson(val fingerprint: String, val action: String?, val remedy: Remedy, val failures: Int, val lastAt: Long) {
        fun receipt(now: Long): JsonObject = buildJsonObject {
            put("schema", "profile.tool-failure-knowledge.v$VERSION")
            put("tool_contract_sha256", fingerprint)
            action?.let { put("action", it) }
            put("remedy", remedy.name)
            put("guidance", remedy.guidance)
            put("observed_failures", failures)
            put("observed_at", lastAt)
            put("expires_at", lastAt + MAX_AGE_MS)
            put("age_ms", (now - lastAt).coerceAtLeast(0))
            put("execution_authority", false)
        }
    }

    /** Closed categories prevent persisted provider text, arguments, credentials or guessed repairs. */
    fun remedy(error: String?): Remedy? = when (error) {
        "INVALID_ARGUMENTS", "MODEL_TOOL_ARGUMENTS_INVALID", "SCHEMA_VALIDATION_FAILED", "SAVED_VIEW_WRONG_OPERATION", "SAVED_VIEW_CURSOR_ALTERED" -> Remedy.REPAIR_ARGUMENTS
        "UNKNOWN_TOOL", "MCP_DISCOVERY_REQUIRED", "MCP_SCHEMA_CHANGED", "UNSUPPORTED_TOOL_SCHEMA" -> Remedy.REFRESH_CONTRACT
        "PRECONDITION_FAILED", "GITHUB_PRECONDITION_FAILED", "SIMULATED_PRECHECK_REJECTED", "STALE_HEAD", "EXPECTED_HEAD_MISMATCH" -> Remedy.READ_PREREQUISITE
        "REMOTE_OUTCOME_UNKNOWN", "TOOL_OUTCOME_UNKNOWN", "UNKNOWN_REMOTE_OUTCOME", "DISPATCH_OUTCOME_UNKNOWN", "TIMEOUT_OUTCOME_UNKNOWN", "TOOL_RESULT_ID_MISMATCH", "RECONCILIATION_REQUIRED", "GATEWAY_OUTCOME_UNKNOWN", "GATEWAY_TOOL_OUTCOME_UNKNOWN" -> Remedy.RECONCILE_OUTCOME
        "TOOL_AUTHORITY_CHANGED", "MCP_CONNECTION_UNAVAILABLE", "PERMISSION_DENIED", "PERMISSION_REVOKED", "AUTHENTICATION_REQUIRED", "AUTH_REQUIRED", "AUTH_FAILED", "UNAUTHORIZED", "FORBIDDEN", "AUTHENTICATION_FAILED", "ACCESS_FORBIDDEN", "GITHUB_COPILOT_DISABLED", "GITHUB_PROFILE_LOCKED" -> Remedy.CHECK_AUTHORITY
        "RATE_LIMITED", "MCP_BACKOFF_ACTIVE", "MCP_RATE_LIMITED", "TOOL_TIMEOUT", "PROVIDER_RATE_LIMITED" -> Remedy.WAIT_FOR_CAPACITY
        else -> null
    }

    /** Later success clears only its exact action; another action cannot erase an unresolved lesson. */
    fun lessons(observations: List<Observation>, currentFingerprints: Set<String>, now: Long): List<Lesson> = observations
        .filter { it.version == VERSION && it.fingerprint in currentFingerprints && now - it.at in 0 until MAX_AGE_MS }
        .groupBy { it.fingerprint to it.action }
        .flatMap { (key, rows) ->
            val lastSuccess = rows.filter { it.error == null }.maxWithOrNull(compareBy<Observation> { it.at }.thenBy { it.sequence })
            rows.filter {
                it.error != null &&
                    (lastSuccess == null || it.at > lastSuccess.at || it.at == lastSuccess.at && (it.sequence > lastSuccess.sequence || it.sequence == 0L && lastSuccess.sequence == 0L))
            }
                .mapNotNull { row -> remedy(row.error)?.let { it to row } }
                .groupBy({ it.first }, { it.second })
                .map { (remedy, failures) -> Lesson(key.first, key.second, remedy, failures.size, failures.maxOf { it.at }) }
        }.sortedWith(compareByDescending<Lesson> { it.lastAt }.thenBy { it.fingerprint }.thenBy { it.action.orEmpty() })
        .take(32)
}
