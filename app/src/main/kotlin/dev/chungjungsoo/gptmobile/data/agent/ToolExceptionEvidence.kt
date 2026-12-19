package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportContext
import dev.chungjungsoo.gptmobile.data.diagnostics.captureIssueReport
import dev.chungjungsoo.gptmobile.data.network.sanitizedCauseTypes
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Actual caught exception evidence only; no message, arguments, dispatch or replay authority. */
internal object ToolExceptionEvidence {
    fun attach(result: AgentToolResult, error: Throwable, observedStage: String): AgentToolResult {
        // Keep the first caught cause when outer wrappers see the same failure.
        val prior = result.executionReceipt.orEmpty()
        val observed = fields(error).filterKeys { it !in prior }
        return result.copy(executionReceipt = JsonObject(observed + mapOf("failed_stage" to JsonPrimitive(observedStage)) + prior))
    }

    fun fields(error: Throwable): JsonObject = captureIssueReport {
        buildJsonObject {
            put("cause_types", JsonArray(sanitizedCauseTypes(error).map(::JsonPrimitive)))
            IssueReportContext.exceptionFingerprint(error)?.let { put("exception_fingerprint", it) }
        }
    } ?: JsonObject(emptyMap())
}
