package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal data class LocalToolHealthState(
    val contextTokens: Int = 0,
    val selected: List<String> = emptyList(),
    val omitted: List<String> = emptyList(),
    val evidenceBytes: Int = 0,
    val lastTool: String = "None",
    val lastStatus: String = "No execution yet",
    val lastError: String? = null,
    val dispatched: Boolean = false,
    val compacted: Boolean = false,
    val retainedBytes: Int? = null,
    val admittedBytes: Int? = null,
    val supportingEvidence: Boolean = false
)

/** Operational metadata only. No arguments, locations, credentials or result bodies. */
internal object LocalToolHealth {
    private val mutable = MutableStateFlow(LocalToolHealthState())
    val state = mutable.asStateFlow()
    fun planned(context: Int, selected: List<String>, omitted: List<String>, evidenceBytes: Int) {
        mutable.value = LocalToolHealthState(context, selected, omitted, evidenceBytes)
    }
    fun completed(tool: String, result: AgentToolResult) {
        val admitted = inspect(result.content)
        val retained = result.retainedContent?.let(::inspect) ?: admitted
        val status = when (result.errorCode) {
            "MODEL_EVIDENCE_LIMIT", "BUDGET_EXHAUSTED" -> "Blocked by app allowance; provider not implicated"
            "INVALID_ARGUMENTS", "UNKNOWN_TOOL", "REPEATED_FAILURE", "RECONCILIATION_REQUIRED" -> "Blocked before dispatch: ${result.errorCode}"
            "AUTH_REQUIRED" -> "Permission or authentication required"
            "TIMEOUT_OUTCOME_UNKNOWN" -> "Dispatched outcome unknown; reconciliation required"
            else -> if (result.isError) "Provider execution failed" else "Completed"
        }
        mutable.update { previous ->
            previous.copy(
                lastTool = tool,
                lastStatus = status,
                lastError = result.errorCode,
                dispatched = result.dispatched,
                compacted = result.retainedContent != null,
                retainedBytes = retained.bytes,
                admittedBytes = admitted.bytes,
                supportingEvidence = previous.supportingEvidence || (!result.isError && admitted.supportsEvidence)
            )
        }
    }

    internal data class Observation(val bytes: Int?, val supportsEvidence: Boolean)

    /** Optional UI health must not hydrate or serialize a large result just to count it. */
    internal fun inspect(content: ToolResultContent): Observation {
        if (content is ToolResultContent.ResourceLinks) {
            // Match the model envelope's URL/name representation one row at a time.
            var bytes = 2L
            var first = true
            for (link in content.links) {
                val row = buildJsonObject {
                    put("url", link.uri)
                    link.name?.let { put("name", it) }
                }
                bytes += ReplayJsonBytes.countUpTo(row, Int.MAX_VALUE) + if (first) 0 else 1
                first = false
                if (bytes > Int.MAX_VALUE) return Observation(null, false)
            }
            return Observation(bytes.toInt(), true)
        }
        if (content is ToolResultContent.Text && !ToolObservationRetention.structuredTextCanBeParsed(content.text)) {
            // The prior byte count was for the parsed/quoted model representation,
            // not raw text. A refused parse cannot provide that exact count.
            return Observation(null, false)
        }
        val value = ToolResultEnvelope.element(content)
        val bytes = ReplayJsonBytes.countUpTo(value, Int.MAX_VALUE)
        if (bytes > Int.MAX_VALUE) return Observation(null, false)
        var remaining = 16_384
        fun supports(element: JsonElement): Boolean {
            if (--remaining < 0) return false
            return when (element) {
                is JsonObject -> element["evidenceOmitted"] != JsonPrimitive(true) && element.values.all(::supports)
                is JsonArray -> element.all(::supports)
                is JsonPrimitive -> true
            }
        }
        // The measurement already rejected excessive nesting. A large tree that
        // exceeds the bounded flag inspection is not positive evidence.
        return Observation(bytes.toInt(), supports(value))
    }
}
