package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/** Preserve the local wait decision without copying request bodies or free-form failure text. */
internal fun localMemoryWaitDiagnosticFields(details: JsonObject?): Map<String, Any> = buildMap {
    fun text(key: String, values: Set<String>): String? =
        (details?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it in values }

    text("memory_wait_no_wait_reason", ProviderWaitSchedulingResult.noWaitReasons)?.let { put("memory_wait_no_wait_reason", it) }
    text("memory_wait_scheduler_state", ProviderWaitSchedulingResult.schedulerStates)?.let { put("memory_wait_scheduler_state", it) }
    (details?.get("memory_wait_persisted") as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull?.let { put("memory_wait_persisted", it) }
}
