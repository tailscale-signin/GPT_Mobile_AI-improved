package dev.chungjungsoo.gptmobile.data.diagnostics

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Scalar projection only. The caller must first prove the current run/message ownership fence. */
internal object DiagnosticMemoryWait {
    /** Keep only observed scalar counters, never arbitrary retained payload fields. */
    fun retainedEviction(eviction: JsonObject?): JsonObject? {
        eviction ?: return null
        fun number(key: String): Long? = (eviction[key] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
        val owners = number("owners_visited")?.takeIf { it in 1..Int.MAX_VALUE.toLong() } ?: return null
        val estimate = number("estimated_released_bytes")?.takeIf { it >= 0 } ?: return null
        val before = number("java_headroom_before_bytes")?.takeIf { it >= 0 } ?: return null
        val after = number("java_headroom_after_bytes")?.takeIf { it >= 0 } ?: return null
        if (number("observed_java_headroom_delta_bytes") != after - before ||
            eviction["attribution"] != JsonPrimitive("PROCESS_WIDE_CORRELATED_NOT_EXCLUSIVE")
        ) {
            return null
        }
        return HeapEvictionObservation(owners.toInt(), estimate, before, after).json()
    }

    fun project(runId: String, chatId: Int, runStatus: String, scope: String, checkpoint: JsonObject, terminalError: String? = null): JsonObject? {
        if (runStatus == "BLOCKED" && terminalError == "LOCAL_MEMORY_RESUME_BLOCKED" && checkpoint["chatId"] == JsonPrimitive(chatId)) {
            val recovery = (checkpoint["recoveryFailure"] as? JsonObject)?.takeIf {
                it["failure_origin"] == JsonPrimitive("LOCAL_RESOURCE") && it["code"] == JsonPrimitive("LOCAL_MEMORY_RESUME_BLOCKED")
            } ?: return null
            return buildJsonObject {
                put("failure_code", "LOCAL_MEMORY_RESUME_BLOCKED")
                put("failure_origin", "LOCAL_RESOURCE")
                put("task_state", "BLOCKED")
                put("task_outcome", "BLOCKED")
                put("next_action", "REVIEW_SAVED_RECOVERY")
                put("request_replay_allowed", false)
                (recovery["failed_stage"] as? JsonPrimitive)?.takeIf { it.isString && it.content.matches(Regex("[a-z][a-z0-9_]{0,95}")) }?.let { put("failed_stage", it) }
                (recovery["memory_resume_reason"] as? JsonPrimitive)?.takeIf { it.isString && it.content.matches(Regex("[A-Z][A-Z0-9_]{1,95}")) }?.let { put("memory_resume_reason", it) }
                put("scope", "Exact owned local recovery refusal; invalid wait mode or scope is not a new wait or replay grant. Earlier allocation numbers are not current failure measurements.")
            }
        }
        if (runStatus != "WAITING_MEMORY" ||
            scope != "local-memory:$runId" ||
            checkpoint["mode"] != JsonPrimitive("LOCAL_MEMORY") ||
            checkpoint["chatId"] != JsonPrimitive(chatId) ||
            checkpoint["decision"] != null &&
            checkpoint["decision"] != JsonNull
        ) {
            return null
        }
        val memory = checkpoint["localMemory"] as? JsonObject ?: return null
        val operation = (memory["operation"] as? JsonPrimitive)?.takeIf { it.isString && it.content.matches(Regex("[a-z][a-z0-9_]{0,95}")) }?.content ?: return null
        fun JsonObject.number(key: String): Long? = (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
        val required = memory.number("requiredHeadroomBytes")?.takeIf { it > 0 } ?: return null
        val allocation = memory.number("estimatedAllocationBytes")?.takeIf { it > 0 } ?: return null
        val observed = memory.number("observedHeadroomBytes")?.takeIf { it >= 0 } ?: return null
        val created = memory.number("createdAtMillis")?.takeIf { it >= 0 } ?: return null
        val deadline = memory.number("taskDeadlineMillis")?.takeIf { it >= created } ?: return null
        val attempts = memory.number("attempts")?.takeIf { it in 0..8 } ?: return null
        val recovery = (checkpoint["recoveryFailure"] as? JsonObject)?.takeIf {
            it["failure_origin"] == JsonPrimitive("LOCAL_RESOURCE") &&
                it["code"] == JsonPrimitive("JAVA_HEAP_WORK_DEFERRED") &&
                it["failed_stage"] == JsonPrimitive(operation) &&
                it.number("required_headroom_bytes") == required &&
                it.number("estimated_allocation_bytes") == allocation &&
                it.number("observed_headroom_bytes") == observed
        }
        return buildJsonObject {
            put("failure_code", "JAVA_HEAP_WORK_DEFERRED")
            put("failure_origin", "LOCAL_RESOURCE")
            put("failed_stage", operation)
            put("task_state", "WAITING_MEMORY")
            put("task_outcome", "WAITING_FOR_MEMORY")
            put("next_action", "WAIT_FOR_MEMORY")
            put("request_replay_allowed", false)
            put("required_headroom_bytes", required)
            put("estimated_allocation_bytes", allocation)
            put("observed_headroom_bytes", observed)
            recovery?.number("reserved_bytes")?.takeIf { it >= 0 }?.let { put("reserved_bytes", it) }
            retainedEviction(recovery?.get("optional_cache_eviction") as? JsonObject)?.let { put("optional_cache_eviction", it) }
            put("memory_wait_created_at_millis", created)
            put("memory_wait_deadline_millis", deadline)
            put("memory_wait_attempts", attempts)
            put("scope", "Retained local allocation refusal; no provider rate limit, dispatch state or resume authorization is inferred")
        }
    }
}
