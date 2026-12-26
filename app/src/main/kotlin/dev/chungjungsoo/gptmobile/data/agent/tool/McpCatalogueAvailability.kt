package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.CompiledToolContracts
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** Knowing a schema does not prove that its remote execution endpoint is currently usable. */
data class McpCatalogueAvailability(
    val schemaKnown: Boolean,
    val authorized: Boolean?,
    val connectionHealthy: Boolean,
    /** Admission only: a usable catalogue is not a successful tool execution. */
    val executionAvailable: Boolean,
    val refreshing: Boolean,
    val observedAtMonotonicMs: Long?,
    val executionVerified: Boolean? = null,
    val executionObservedAtMs: Long? = null
)

/** Emitted only by local admission checks before any tools/call request is made. */
internal class McpLocalToolRejection(val code: String, message: String, val phase: String = "catalog") : IllegalStateException(message)

/** A later continuation was blocked after an earlier tools/call already reached the server. */
internal class McpContinuationAdmissionRejected(val code: String, message: String) : IllegalStateException(message)

/** A server response failed its live output contract after the request was dispatched. */
internal class McpOutputContractRejected(val result: io.modelcontextprotocol.kotlin.sdk.types.CallToolResult, message: String) : IllegalStateException(message)

/** Use the same bounded input and output dialect for model selection and live dispatch.
 * A successful check does not replace current authorization or live argument validation. */
internal fun mcpContractSupported(input: JsonObject, output: JsonElement?): Boolean = try {
    CompiledToolContracts.compile(input)
    if (output != null) {
        require(output is JsonObject)
        CompiledToolContracts.compile(output)
    }
    true
} catch (_: IllegalArgumentException) {
    false
} catch (_: IllegalStateException) {
    false
}

/** Validate before publishing a successful discovery receipt; a malformed list must never be ready. */
internal fun validateMcpCatalogue(tools: List<io.modelcontextprotocol.kotlin.sdk.types.Tool>): Int {
    val bytes = tools.sumOf { it.toString().toByteArray(Charsets.UTF_8).size.toLong() }
    require(tools.size <= 2048 && bytes <= 4 * 1024 * 1024) { "MCP catalogue exceeds metadata bounds." }
    require(tools.all { it.name.isNotBlank() }) { "MCP tool names must not be blank." }
    require(tools.map { it.name }.distinct().size == tools.size) { "Duplicate MCP tool names." }
    return bytes.toInt()
}
