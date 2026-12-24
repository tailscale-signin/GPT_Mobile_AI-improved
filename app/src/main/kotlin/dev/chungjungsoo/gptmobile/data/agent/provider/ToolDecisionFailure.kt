package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * A text-only route could not read the model's tool decision. Nothing was dispatched.
 *
 * The typed kind names the cause without the malformed text. The runner may ask for the decision
 * once more, because the text before a tool decision is not a finished answer.
 */
internal object ToolDecisionFailure {
    const val CODE = "OUTPUT_PROTOCOL_INVALID"
    const val KIND = "tool_protocol_frame_kind"
    private const val STAGE = "tool_decision"
    private val parserKinds = mapOf(
        "ambiguous_call" to "AMBIGUOUS_CALL",
        "unsupported_format" to "UNSUPPORTED_FORMAT",
        "malformed_call" to "MALFORMED_JSON",
        "malformed_arguments" to "NON_OBJECT_ARGUMENTS",
        "tool_unavailable" to "UNKNOWN_TOOL",
        "tools_disabled" to "TOOLS_DISABLED"
    )
    val kinds = parserKinds.values.toSet() + setOf("UNEXPECTED_NATIVE_CALL", "UNFINISHED_STREAM", "MISSING_FUNCTION_NAME")

    fun rejected(reason: String): ProviderEvent.Failed = failed("The provider did not return a valid authorized tool call.", parserKinds[reason] ?: "MALFORMED_JSON")
    fun unexpectedNativeCall(): ProviderEvent.Failed = failed("The text-only route returned an unexpected native tool call.", "UNEXPECTED_NATIVE_CALL")
    fun interrupted(): ProviderEvent.Failed = failed("The provider stopped before completing its tool decision.", "UNFINISHED_STREAM")

    /**
     * The report service accepts a closed list of kinds. A decision that is not one readable call is
     * MALFORMED_JSON there. A kind without a true equivalent stays in the local log only.
     */
    fun reportedKind(kind: String): String = if (kind in setOf("AMBIGUOUS_CALL", "UNSUPPORTED_FORMAT")) "MALFORMED_JSON" else kind

    /** Only this route's own evidence qualifies. Another delivery failure with the same code does not. */
    fun matches(errorCode: String?, details: JsonObject?): Boolean = errorCode == CODE &&
        details?.get("failed_stage") == JsonPrimitive(STAGE) &&
        (details[KIND] as? JsonPrimitive)?.contentOrNull in kinds

    private fun failed(message: String, kind: String) = ProviderEvent.Failed(
        message,
        errorCode = CODE,
        failureDetails = buildJsonObject {
            put("failed_stage", STAGE)
            put(KIND, kind)
            put("tool_dispatched", false)
        }
    )
}
