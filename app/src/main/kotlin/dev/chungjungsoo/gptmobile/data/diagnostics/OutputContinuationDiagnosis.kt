package dev.chungjungsoo.gptmobile.data.diagnostics

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Same-verdict observations shared by the durable verification event and both diagnostic windows. */
internal object OutputContinuationDiagnosis {
    const val FAILURE = "OUTPUT_CONTINUATION_BUDGET_EXHAUSTED"
    const val STOP = "OUTPUT_LENGTH_CONTINUATION_LIMIT"
    const val STAGE = "final_synthesis"
    const val ACTION = "UPDATE_OUTPUT_CAPACITY_OR_REMAINING_REQUEST"
    private val recoveryActions = setOf(ACTION, "RECONCILE_REMOTE_OUTCOME", "RESTORE_AUTHORIZED_CONFIGURATION", "WAITING_FOR_APPROVAL", "AUTHORIZE_NEW_TIME_WINDOW", "INSPECT_EXECUTION_FAILURE")

    /** Never copy the draft, provider text, free-form stop detail or credentials to a transition. */
    fun project(row: JsonObject): JsonObject? {
        val stop = (row["stop_reason"] as? JsonObject)?.get("code") ?: row["stop_code"]
        if (row["failure_code"] != JsonPrimitive(FAILURE) ||
            stop != JsonPrimitive(STOP) ||
            row["task_outcome"] != JsonPrimitive("BLOCKED") ||
            row["completion_verified"] != JsonPrimitive(false)
        ) {
            return null
        }
        fun count(key: String) = (row[key] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
        val used = count("continuations_used")
        val limit = count("continuation_limit")
        return buildJsonObject {
            put("stop_code", STOP)
            if (row["failed_stage"] == JsonPrimitive(STAGE)) put("failed_stage", STAGE)
            (row["recovery_action"] as? JsonPrimitive)?.takeIf { it.isString && it.content in recoveryActions }?.let { put("recovery_action", it) }
            if (row["failed_stage_dispatched"] == JsonPrimitive(false)) put("failed_stage_dispatched", false)
            (row["remote_acceptance"] as? JsonPrimitive)?.takeIf { it.isString && it.content in setOf("YES", "NO", "UNKNOWN") }?.let { put("remote_acceptance", it) }
            if (row["request_replay_allowed"] == JsonPrimitive(false)) put("request_replay_allowed", false)
            // The GitHub output owner permits zero to four requests. A partial,
            // mismatched or malformed pair cannot prove an exhausted allowance.
            if (used != null && used in 0..4 && used == limit) {
                put("continuations_used", used)
                put("continuation_limit", used)
            }
        }
    }
}
