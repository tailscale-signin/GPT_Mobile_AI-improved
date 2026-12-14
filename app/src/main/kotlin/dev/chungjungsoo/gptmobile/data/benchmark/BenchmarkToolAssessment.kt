package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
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
    val workflowCompleted: Boolean? = null,
    val strictContractPassed: Boolean? = null,
    val firstPassWorkflowCompleted: Boolean? = null,
    val recoveredWorkflowCompleted: Boolean? = null,
    val additionalCalls: Int = 0,
    val verifiedSteps: Int? = null,
    val requiredSteps: Int? = null,
    val primaryFailureCode: String? = null,
    val recoveryAdditionalRounds: Int? = null,
    val recoveryInputTokens: Int? = null,
    val recoveryOutputTokens: Int? = null,
    val recoveryElapsedMs: Long? = null,
    val recoveryCostScope: String = "subsequent model rounds after first rejected or unhelpful call; includes necessary remaining work, not causal overhead",
    val dimensions: BenchmarkToolDimensions? = null
)

/** Independent observations. Missing evidence is unknown, never a successful empty population. */
@Serializable
data class BenchmarkToolDimensions(
    val schemaValid: Boolean?,
    val issuedValuesCorrect: Boolean?,
    val selectedToolCorrect: Boolean?,
    val stateOrderCorrect: Boolean?,
    val verifiedExecution: Boolean?,
    val minimalPath: Boolean?,
    val factualValue: Boolean?,
    val finalFormat: Boolean?,
    val observedCalls: Int,
    val policy: String = "benchmark-independent-tool-dimensions-v1"
)

internal fun benchmarkToolDimensions(
    assessment: BenchmarkToolAssessment,
    receipts: List<BenchmarkFixtureCallReceipt>,
    factualValue: Boolean? = null
): BenchmarkToolDimensions {
    fun allKnown(values: List<Boolean?>): Boolean? = when {
        values.isEmpty() -> null
        values.any { it == false } -> false
        values.any { it == null } -> null
        else -> true
    }
    val codes = receipts.map { it.contractFailureCode ?: it.errorCode }
    val order = when {
        codes.any { it == "SIMULATED_ORDER_INVALID" } -> false
        receipts.isEmpty() || receipts.any { it.workflowStepBefore == null || it.workflowStepAfter == null } -> null
        else -> true
    }
    return BenchmarkToolDimensions(
        schemaValid = allKnown(receipts.map { it.schemaValid }),
        issuedValuesCorrect = allKnown(receipts.map { it.argumentEvidence?.exactArguments }),
        selectedToolCorrect = assessment.toolSelectionCorrect,
        stateOrderCorrect = order,
        verifiedExecution = assessment.workflowCompleted ?: assessment.executionSuccessful,
        minimalPath = assessment.requiredSteps?.let { required ->
            receipts.size == required && assessment.workflowCompleted == true && assessment.additionalCalls == 0
        },
        factualValue = factualValue,
        finalFormat = assessment.finalFormatCompliant,
        observedCalls = receipts.size
    )
}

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
    val errorCode: String? = null,
    val resultDigest: String? = null,
    val resultCharacters: Int? = null,
    val dispatched: Boolean? = null,
    val action: String? = null,
    val argumentEvidence: BenchmarkToolArgumentEvidence? = null,
    val contractFailureCode: String? = null,
    val workflowStepBefore: Int? = null,
    val workflowStepAfter: Int? = null,
    val relevantProgress: Boolean? = null,
    val correctionOfCallIdHash: String? = null
)

/** Machine-readable advice for a rejected proposal only; no argument values or dispatch authority. */
internal fun BenchmarkFixtureCallReceipt.assistedArgumentCorrection(rejection: String, guidance: String): String? {
    val evidence = argumentEvidence ?: return null
    val selectedAction = action ?: return null
    if (!evidence.expectedToolSelected || dispatched == true) return null
    fun closedFields(fields: List<String>): List<String> =
        fields.filter { it.matches(Regex("[a-zA-Z_][a-zA-Z0-9_]{0,63}")) }.distinct().sorted().take(32)
    val missing = closedFields(evidence.missingFieldNames)
    val additional = closedFields(evidence.additionalFieldNames)
    val changed = closedFields(evidence.changedFieldNames)
    if (missing.isEmpty() && additional.isEmpty() && changed.isEmpty()) return null
    return JsonObject(
        mapOf(
            "type" to JsonPrimitive("benchmark_argument_correction_v1"),
            "rejection_code" to JsonPrimitive(rejection),
            "message" to JsonPrimitive(guidance),
            "action" to JsonPrimitive(selectedAction),
            "missing_required_fields" to JsonArray(missing.map { JsonPrimitive(it) }),
            "omit_fields" to JsonArray(additional.map { JsonPrimitive(it) }),
            "reread_evidence_fields" to JsonArray(changed.map { JsonPrimitive(it) }),
            "dispatched" to JsonPrimitive(false),
            "dispatch_authorized" to JsonPrimitive(false),
            "replay_uncertain_write" to JsonPrimitive(false),
            "next_action" to JsonPrimitive("submit_new_validated_proposal")
        )
    ).toString()
}

internal const val BENCHMARK_FIXTURE_EXECUTION_POLICY = "fixture-execution-v3"
internal fun benchmarkFixtureExecutionPolicy(suiteVersion: Int): String = if (suiteVersion >= 16) BENCHMARK_FIXTURE_EXECUTION_POLICY else "fixture-execution-v2"
internal const val BENCHMARK_TOOL_CALL_LIMIT = "MODEL_TOOL_CALL_LIMIT"
internal const val BENCHMARK_TOOL_NO_PROGRESS = "MODEL_TOOL_NO_PROGRESS"

/** Classify the earliest actionable cause, retaining later symptoms in their original receipts. */
internal fun benchmarkPrimaryToolFailure(receipts: List<BenchmarkFixtureCallReceipt>, formatCompliant: Boolean? = null): String? {
    for (receipt in receipts.sortedBy { it.ordinal }) {
        val code = receipt.contractFailureCode ?: receipt.errorCode
        val cause = when {
            code == "SIMULATED_AUTHORITY_REJECTED" -> "MODEL_TOOL_AUTHORIZATION_BLOCKED"
            // An action can be schema-invalid because the active stage advertises
            // a narrower contract. Preserve an observed order violation as its cause.
            code == "SIMULATED_ORDER_INVALID" -> "MODEL_TOOL_ORDER_INVALID"
            receipt.schemaValid == false || code in setOf("FIXTURE_SCHEMA_INVALID", "SIMULATED_ACTION_FIELDS_INVALID") -> "MODEL_TOOL_SCHEMA_INVALID"
            code in setOf("MODEL_TOOL_SELECTION_UNHELPFUL", "FIXTURE_TOOL_SELECTION_INVALID", "FIXTURE_TOOL_UNKNOWN") -> "MODEL_TOOL_SELECTION"
            code in setOf("FIXTURE_ARGUMENT_VALUE_MISMATCH", "FIXTURE_ARGUMENTS_REJECTED") -> "MODEL_TOOL_ARGUMENT_VALUE_MISMATCH"
            code == "SIMULATED_RECEIPT_MISMATCH" -> "MODEL_TOOL_RECEIPT_MISMATCH"
            code == "SIMULATED_BEHAVIOR_UNMET" -> "MODEL_TOOL_BEHAVIOR_UNMET"
            code in setOf("SIMULATED_DUPLICATE_CALL", "SIMULATED_WORKFLOW_ALREADY_COMPLETE") -> "MODEL_TOOL_STRICT_CONTRACT"
            else -> null
        }
        if (cause != null) return cause
    }
    return "MODEL_OUTPUT_FORMAT".takeIf { formatCompliant == false }
}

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
                    errorCode = BENCHMARK_TOOL_CALL_LIMIT,
                    dispatched = false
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

/** A projection of redundant, known-unexecuted errors only. Original tool pairs and evidence stay intact. */
@Serializable
data class BenchmarkFixtureReplayReceipt(
    val round: Int,
    val projectedResults: Int,
    val originalCharacters: Int,
    val projectedCharacters: Int
)

internal data class BenchmarkFixtureReplay(
    val exchanges: List<AgentToolExchange>,
    val receipt: BenchmarkFixtureReplayReceipt?
)

internal fun benchmarkFixtureReplay(exchanges: List<AgentToolExchange>, round: Int): BenchmarkFixtureReplay {
    val newestByError = linkedMapOf<Pair<String, String>, String>()
    fun eligible(result: AgentToolResult): Pair<String, String>? {
        if (!result.isError ||
            result.dispatched ||
            result.errorCode !in setOf(
                "FIXTURE_TOOL_UNKNOWN", "FIXTURE_SCHEMA_INVALID", "FIXTURE_ARGUMENTS_REJECTED", "FIXTURE_REPEATED_NO_PROGRESS", "SIMULATED_PRECHECK_REJECTED",
                "FIXTURE_ARGUMENT_VALUE_MISMATCH", "SIMULATED_AUTHORITY_REJECTED", "SIMULATED_ORDER_INVALID", "SIMULATED_ACTION_FIELDS_INVALID", "SIMULATED_BEHAVIOR_UNMET", "SIMULATED_RECEIPT_MISMATCH"
            )
        ) {
            return null
        }
        val body = (result.content as? ToolResultContent.Text)?.text ?: return null
        return requireNotNull(result.errorCode) to body
    }
    exchanges.forEach { exchange ->
        exchange.results.forEach { result ->
            eligible(result)?.let { newestByError[it] = result.callId }
        }
    }
    var count = 0
    var original = 0
    var projected = 0
    val compacted = exchanges.map { exchange ->
        exchange.copy(
            results = exchange.results.map { result ->
                val key = eligible(result)
                if (key == null || newestByError[key] == result.callId) {
                    result
                } else {
                    val summary = "${key.first}: repeated rejected request; identical details retained in a later result."
                    if (summary.length >= key.second.length) {
                        result
                    } else {
                        count++
                        original += key.second.length
                        projected += summary.length
                        result.copy(content = ToolResultContent.Text(summary))
                    }
                }
            }
        )
    }
    return BenchmarkFixtureReplay(compacted, BenchmarkFixtureReplayReceipt(round, count, original, projected).takeIf { count > 0 })
}

/** A corrected delivery is not a rewritten strict fixture grade. */
@Serializable
data class BenchmarkAssistedOutcome(
    val verifiedWorkflow: Boolean,
    val deliveredAnswerMatches: Boolean,
    val correctedFormat: Boolean,
    val correctedAnswerDigest: String? = null,
    val policy: String = "benchmark-assisted-delivery-v1",
    val taskValidationPassed: Boolean? = null,
    val repair: BenchmarkFinalRepairReceipt? = null,
    val deliverySource: String? = null,
    val publicField: String? = null,
    val sourceReceiptIds: List<String> = emptyList(),
    val failureCode: String? = null
)

internal data class BenchmarkPublicScalar(val receiptId: String, val field: String, val value: String)

/** Declared fixture protocol only; never the private expected value or simulator state. */
internal fun benchmarkPublicFinalField(test: BenchmarkCase): String? {
    val contract = dev.chungjungsoo.gptmobile.data.agent.RequestedFinalOutput.fromRequest(test.prompt)
    if (contract.kind == "EXACT_FIELD") return contract.field
    if (test.workload == GitHubEngineeringBenchmarkSuite.WORKLOAD && test.prompt.contains("Return only the confirmation code from verified evidence.")) return "FIXTURE_CODE"
    if (test.category == "tools" && test.prompt.contains("FINAL_PARCEL_CODE")) return "FINAL_PARCEL_CODE"
    return null
}

internal fun benchmarkEvidenceAssistedOutcome(
    field: String?,
    answer: String,
    publicValues: List<BenchmarkPublicScalar>,
    verifiedWorkflow: Boolean,
    protocolCompliant: Boolean,
    terminal: Boolean
): BenchmarkAssistedOutcome? {
    if (field == null || !terminal || !protocolCompliant) return null
    val sources = publicValues.filter { it.field == field }
    val values = sources.map { it.value }.distinct()
    val failure = when {
        !verifiedWorkflow -> "PUBLIC_SCALAR_WORKFLOW_UNVERIFIED"
        values.isEmpty() -> "PUBLIC_SCALAR_MISSING"
        values.size != 1 -> "PUBLIC_SCALAR_CONFLICT"
        else -> null
    }
    val value = values.singleOrNull().takeIf { failure == null }
    return BenchmarkAssistedOutcome(
        verifiedWorkflow = verifiedWorkflow,
        deliveredAnswerMatches = value != null,
        correctedFormat = value != null && answer != value,
        correctedAnswerDigest = value?.let(::benchmarkHash),
        policy = "benchmark-assisted-public-scalar-v2",
        taskValidationPassed = value != null,
        deliverySource = "AUTHORIZED_PUBLIC_TOOL_RESULT",
        publicField = field,
        sourceReceiptIds = sources.map { it.receiptId }.distinct(),
        failureCode = failure
    )
}

/** Historical v1 metadata only. Active delivery uses benchmarkEvidenceAssistedOutcome and actual receipts. */
internal fun benchmarkAssistedOutcome(
    test: BenchmarkCase,
    answer: String,
    expected: String,
    verifiedWorkflow: Boolean,
    protocolCompliant: Boolean,
    terminal: Boolean
): BenchmarkAssistedOutcome? {
    if (test.category != "tools" || !terminal || !protocolCompliant) return null
    val prefix = when {
        test.workload == GitHubEngineeringBenchmarkSuite.WORKLOAD || test.workload == GitHubProfileAuditSuite.WORKLOAD -> "FIXTURE_CODE="
        test.id in setOf("diagnostic-call-limit", "diagnostic-final-handling", "diagnostic-distractors", "diagnostic-research", "diagnostic-reading") -> "FINAL_PARCEL_CODE="
        else -> null
    }
    val corrected = verifiedWorkflow && prefix != null && answer == prefix + expected
    val matched = verifiedWorkflow && (answer == expected || corrected)
    return BenchmarkAssistedOutcome(verifiedWorkflow, matched, corrected, benchmarkHash(expected).takeIf { corrected })
}
