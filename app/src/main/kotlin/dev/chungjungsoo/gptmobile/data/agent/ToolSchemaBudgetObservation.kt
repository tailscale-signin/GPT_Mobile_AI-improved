package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The consumed planning estimate, never serving-tokenizer usage or an execution grant. */
internal data class ToolSchemaBudgetObservation(
    val contextLimitTokens: Int,
    val inputTokens: Long,
    val replayTokens: Long,
    val replyReserveTokens: Int,
    val safetyReserveTokens: Int,
    val schemaAllowanceTokens: Long,
    val requiredSchemaTokens: Long,
    val admittedSchemaTokens: Long,
    val omittedSchemaTokens: Long,
    val admittedSchemaCount: Int,
    val omittedSchemaCount: Int,
    val baseOverrunTokens: Long,
    val configuredToolCallLimit: Int,
    val configuredToolOutputByteLimit: Int,
    val requiredSchemasFit: Boolean
) {
    val remainingSchemaTokens: Long get() = (schemaAllowanceTokens - admittedSchemaTokens).coerceAtLeast(0)

    fun receipt(): JsonObject = buildJsonObject {
        put("schema", "gptmobile.tool-schema-budget.v1")
        put("measurement", "UTF8_ESTIMATE")
        put("measurementScope", "PLANNING_ESTIMATE")
        put("contextLimitTokens", contextLimitTokens.takeUnless { it == Int.MAX_VALUE })
        put("inputTokens", inputTokens)
        put("replayTokens", replayTokens)
        put("replyReserveTokens", replyReserveTokens)
        put("safetyReserveTokens", safetyReserveTokens)
        put("schemaAllowanceTokens", schemaAllowanceTokens)
        put("requiredSchemaTokens", requiredSchemaTokens)
        put("admittedSchemaTokens", admittedSchemaTokens)
        put("optionalAdmittedSchemaTokens", (admittedSchemaTokens - requiredSchemaTokens).coerceAtLeast(0))
        put("omittedSchemaTokens", omittedSchemaTokens)
        put("remainingSchemaTokens", remainingSchemaTokens)
        put("admittedSchemaCount", admittedSchemaCount)
        put("omittedSchemaCount", omittedSchemaCount)
        put("baseOverrunTokens", baseOverrunTokens)
        put("configuredToolCallLimit", configuredToolCallLimit)
        put("configuredToolOutputByteLimit", configuredToolOutputByteLimit)
        put("requiredSchemasFit", requiredSchemasFit)
        put("executionAuthority", false)
    }
}
