package dev.chungjungsoo.gptmobile.data.context

import kotlinx.serialization.Serializable

@Serializable
enum class ToolExecutionMode { NATIVE, PROMPT_BRIDGE, NONE, UNKNOWN }

/** Content-free observations from one physical request; preferences never establish capacity. */
@Serializable
data class ExecutionRequestDetails(
    val invocationId: String,
    val role: String,
    val physicalRound: Int,
    val runtime: String? = null,
    val accelerator: String? = null,
    val onDevice: Boolean = false,
    val contextTokens: Long? = null,
    val outputTokens: Long? = null,
    val promptTokens: Long? = null,
    val safetyTokens: Long? = null,
    val configuredOutputTokens: Int? = null,
    val capacityProvenance: String? = null,
    val tokenMeasurement: String? = null,
    val toolMode: ToolExecutionMode = ToolExecutionMode.UNKNOWN,
    val admitted: Boolean,
    val blocker: String? = null,
    val taskObjective: kotlinx.serialization.json.JsonObject? = null
) {
    /** Labels describe admission only. A successful admission is not execution or tool qualification. */
    fun presentation(): List<String> = buildList {
        add("${if (onDevice) "On-device model request" else "Provider model request"} · ${role.replace('-', ' ')} · round $physicalRound")
        runtime?.let { add("Runtime: $it${accelerator?.let { value -> " · $value" }.orEmpty()}") }
        add(
            contextTokens?.let {
                "Context: $it tokens (${when (capacityProvenance) {
                    "VERIFIED_ROUTE" -> "verified route"
                    "DECLARED" -> "declared limit"
                    "CONSERVATIVE_POLICY" -> "conservative policy"
                    else -> "unverified limit"
                }})"
            } ?: "Context: no serving limit was verified"
        )
        add(outputTokens?.let { "Admitted output cap: $it tokens".takeIf { admitted } ?: "Planned output cap: $it tokens" } ?: "Output cap: not observed")
        configuredOutputTokens?.let { preference ->
            if (preference.toLong() != outputTokens) add("Profile output preference: $preference tokens")
        }
        promptTokens?.let { add("Input: $it ${if (tokenMeasurement == "SERVING_TOKENIZER") "measured" else "estimated"} tokens · safety and result reserve: ${safetyTokens ?: 0}") }
        add(
            "Tool mode: ${when (toolMode) {
                ToolExecutionMode.NATIVE -> "native schema calls"
                ToolExecutionMode.PROMPT_BRIDGE -> "prompt bridge"
                ToolExecutionMode.NONE -> "no tools mounted"
                ToolExecutionMode.UNKNOWN -> "not observed"
            }}"
        )
        if (!admitted) add("Rejected before inference${blocker?.let { ": $it" }.orEmpty()}")
    }
}
