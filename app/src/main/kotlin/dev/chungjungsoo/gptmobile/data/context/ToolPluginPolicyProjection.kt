package dev.chungjungsoo.gptmobile.data.context

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Hash effective grants as JSON values, without serializing a JVM SortedMap subtype. */
internal object ToolPluginPolicyProjection {
    fun overrides(states: Map<String, Boolean>, optInServices: Set<String>): Map<String, Boolean> =
        states.filter { (id, enabled) -> enabled != (id !in optInServices) }.toSortedMap()

    fun project(states: Map<String, Boolean>, optInServices: Set<String>): JsonObject = buildJsonObject {
        overrides(states, optInServices).forEach { (id, enabled) -> put(id, enabled) }
    }
}
