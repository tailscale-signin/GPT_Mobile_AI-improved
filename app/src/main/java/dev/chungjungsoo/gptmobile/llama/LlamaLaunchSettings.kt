package dev.chungjungsoo.gptmobile.llama

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Local editor for the four resource settings accepted by the Windows launcher.
 * This export is deliberately separate from provider payloads and performance headers. */
internal data class LlamaLaunchSettings(
    val gpuLayers: String,
    val fitTarget: String,
    val parallel: String,
    val perSlot: String,
    val includePerSlot: Boolean
) {
    val layerCount: Int? = when (gpuLayers.trim().lowercase()) {
        "auto" -> -1
        "all" -> -2
        else -> gpuLayers.trim().toIntOrNull()?.takeIf { it >= 0 }
    }
    private val margins = fitTarget.split(',').map { it.trim().toIntOrNull() }
    private val slots = parallel.trim().toIntOrNull()
    private val cap = perSlot.trim().toIntOrNull()
    val error: String? = when {
        layerCount == null -> "GPU layers must be auto, all or a nonnegative integer."
        margins.size > 16 || margins.any { it == null || it < 0 } -> "Use one to 16 nonnegative MiB amounts separated by commas."
        slots == null || (slots != -1 && slots !in 1..64) -> "Enter 1 to 64 slots or −1 for automatic selection."
        includePerSlot && (cap == null || cap <= 0) -> "Enter a positive token limit for each slot."
        includePerSlot && cap != null && cap.toLong() * maxOf(slots, 1) > Int.MAX_VALUE -> "The shared context would exceed 2,147,483,647 tokens. Reduce the slot count or limit."
        else -> null
    }

    fun export(): String = gatewayValue().toString()

    fun gatewayValue(): JsonObject {
        require(error == null) { error.orEmpty() }
        return buildJsonObject {
            when (layerCount) {
                -1 -> put("gpu_layers", "auto")
                -2 -> put("gpu_layers", "all")
                else -> put("gpu_layers", checkNotNull(layerCount))
            }
            if (margins.size == 1) {
                put("fit_target", checkNotNull(margins.single()))
            } else {
                put("fit_target", JsonArray(margins.map { JsonPrimitive(checkNotNull(it)) }))
            }
            put("parallel", checkNotNull(slots))
            if (includePerSlot) put("kv_unified_per_slot", checkNotNull(cap))
        }
    }

    companion object {
        private val fields = setOf("gpu_layers", "fit_target", "parallel", "kv_unified_per_slot")

        /** Only accept the startup resource schema. Empty objects are explicit resets, never editable values. */
        fun fromGateway(value: JsonObject): LlamaLaunchSettings? {
            if (value.size !in 3..4 || value.keys.any { it !in fields }) return null
            val gpu = value["gpu_layers"] as? JsonPrimitive ?: return null
            if (gpu.isString && gpu.content !in setOf("auto", "all")) return null
            if (!gpu.isString && integer(gpu) == null) return null
            val parallel = integer(value["parallel"]) ?: return null
            val perSlot = if ("kv_unified_per_slot" in value) integer(value["kv_unified_per_slot"]) ?: return null else null
            val reserves = when (val target = value["fit_target"]) {
                is JsonArray -> {
                    if (target.size !in 1..16) return null
                    target.map { integer(it) ?: return null }.joinToString(",")
                }
                else -> integer(target) ?: return null
            }
            return LlamaLaunchSettings(gpu.content, reserves, parallel, perSlot.orEmpty(), perSlot != null).takeIf { it.error == null }
        }

        private fun integer(value: JsonElement?): String? = (value as? JsonPrimitive)
            ?.takeIf { !it.isString && it.content.toIntOrNull()?.toString() == it.content }?.content
    }
}
