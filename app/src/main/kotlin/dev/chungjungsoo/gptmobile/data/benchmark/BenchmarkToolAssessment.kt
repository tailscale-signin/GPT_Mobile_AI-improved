package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

@Serializable
data class BenchmarkToolAssessment(
    val toolSelectionCorrect: Boolean?,
    val argumentsCorrect: Boolean?,
    val executionSuccessful: Boolean?,
    val resultUsed: Boolean?,
    val finalFormatCompliant: Boolean?,
    val progressProtocolCompliant: Boolean?,
    val expectedRetryObserved: Boolean?,
    val callLimitRespected: Boolean?,
    val attemptedCalls: Int,
    val successfulCalls: Int,
    val expectedErrorCalls: Int,
    val policy: String = "benchmark-tool-dimensions-v1",
    // Optional so persisted benchmark exports from earlier app builds remain readable.
    val argumentEvidence: BenchmarkToolArgumentEvidence? = null,
    /** Never conflate a fixture pass with a live repository or Copilot run. */
    val evidenceClass: String = "OFFLINE_TOOL_CONTRACT",
    val workflowCompleted: Boolean? = null
)

/** Field identity only. Never persists model-proposed argument values or private strings. */
@Serializable
data class BenchmarkToolArgumentEvidence(
    val expectedToolSelected: Boolean,
    val schemaValid: Boolean,
    val exactArguments: Boolean,
    val observedFieldNames: List<String>,
    val missingFieldNames: List<String>,
    val additionalFieldNames: List<String>,
    val changedFieldNames: List<String>,
    val policy: String = "benchmark-argument-evidence-v1"
)

/** Only declared field identities are retained; argument values are never stored here. */
@Serializable
data class BenchmarkFixtureCallReceipt(
    val ordinal: Int,
    val round: Int,
    val callIdHash: String,
    val toolName: String?,
    val schemaValid: Boolean?,
    val missingFields: List<String> = emptyList(),
    val unexpectedFieldCount: Int? = null,
    val disposition: String = "REQUESTED",
    val errorCode: String? = null
)

internal const val BENCHMARK_FIXTURE_EXECUTION_POLICY = "fixture-execution-v2"
internal const val BENCHMARK_TOOL_CALL_LIMIT = "MODEL_TOOL_CALL_LIMIT"
internal const val BENCHMARK_TOOL_NO_PROGRESS = "MODEL_TOOL_NO_PROGRESS"

/** Never retain raw argument values or block an intentional retry after an expected fixture error. */
internal class BenchmarkFixtureProgressGuard(private val maxRepairAttempts: Int) {
    private val unsuccessful = mutableSetOf<String>()
    private var consecutiveFailedRounds = 0

    private fun canonical(value: JsonElement): JsonElement = when (value) {
        is JsonObject -> JsonObject(value.toSortedMap().mapValues { canonical(it.value) })
        is JsonArray -> JsonArray(value.map(::canonical))
        else -> value
    }

    private fun key(name: String, arguments: JsonObject) = benchmarkHash(name + "\u0000" + canonical(arguments))

    fun repeatedFailure(name: String, arguments: JsonObject): Boolean = key(name, arguments) in unsuccessful

    fun recordFailure(name: String, arguments: JsonObject) {
        unsuccessful.add(key(name, arguments))
    }

    fun finishRound(advanced: Boolean): Boolean {
        if (advanced) {
            unsuccessful.clear()
            consecutiveFailedRounds = 0
        } else {
            consecutiveFailedRounds++
        }
        // The first unsuccessful round is not itself a repair attempt.
        return consecutiveFailedRounds > maxRepairAttempts
    }
}

/** Physical dispatch fence shared by host execution and internally handled fixture callbacks. */
internal class BenchmarkFixtureDispatchGate(private val limit: Int) {
    private val admitted = mutableSetOf<String>()
    private val denied = mutableSetOf<String>()

    @Synchronized
    fun reserve(callId: String): Boolean {
        if (callId in admitted || callId in denied || admitted.size >= limit) {
            denied.add(callId)
            return false
        }
        admitted.add(callId)
        return true
    }

    @Synchronized
    fun wasAdmitted(callId: String): Boolean = callId in admitted

    @Synchronized
    fun wasDenied(callId: String): Boolean = callId in denied

    fun wrap(tool: AgentTool): AgentTool = object : AgentTool by tool {
        override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
            if (!reserve(callId)) {
                return AgentToolResult(
                    callId,
                    ToolResultContent.Text("Fixture tool budget exhausted or call identity already used; do not repeat the operation."),
                    true,
                    errorCode = BENCHMARK_TOOL_CALL_LIMIT
                )
            }
            return tool.execute(callId, arguments)
        }
    }
}

internal fun benchmarkFixtureCallReceipt(
    ordinal: Int,
    round: Int,
    callId: String,
    definition: AgentToolDefinition?,
    arguments: JsonObject
): BenchmarkFixtureCallReceipt {
    val schema = definition?.inputSchema
    val required = (schema?.get("required") as? JsonArray).orEmpty().mapNotNull {
        (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.content
    }
    val properties = (schema?.get("properties") as? JsonObject)?.keys
    return BenchmarkFixtureCallReceipt(
        ordinal,
        round,
        benchmarkHash(callId),
        definition?.name,
        schema?.let { ToolArgumentValidator.errors(arguments, it).isEmpty() },
        required.filter { it !in arguments }.sorted().take(32),
        properties?.let { (arguments.keys - it).size }
    )
}
