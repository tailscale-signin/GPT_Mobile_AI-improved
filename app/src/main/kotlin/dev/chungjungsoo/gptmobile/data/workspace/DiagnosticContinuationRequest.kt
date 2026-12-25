package dev.chungjungsoo.gptmobile.data.workspace

import dev.chungjungsoo.gptmobile.data.diagnostics.diagnosticJsonShapeFailure
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The diagnostic review UI accepts only an exported link, never a tool call or execution grant. */
internal suspend fun readDiagnosticContinuationRequest(
    chatId: Int?,
    encoded: String,
    offset: Int,
    expectedValueSha256: String? = null,
    load: suspend (Int, JsonObject, Int) -> JsonObject?
): JsonObject? {
    if (chatId == null || chatId <= 0 || encoded.length !in 1..16_384 || offset !in 0..1_500_000 || diagnosticJsonShapeFailure(encoded) != null) return null
    val reference = runCatching { Json.parseToJsonElement(encoded) as? JsonObject }.getOrNull() ?: return null
    if (reference["kind"] !in setOf(JsonPrimitive("protected_criterion_references"), JsonPrimitive("protected_continuation_reference"))) return null
    if (reference["parent_table"] != JsonPrimitive("workspace_records")) return null
    if (listOf("parent_source_sha256", "parent_record_id_sha256").any { (reference[it] as? JsonPrimitive)?.contentOrNull?.matches(Regex("[a-f0-9]{64}")) != true }) return null
    if (offset > 0 && expectedValueSha256?.matches(Regex("[a-f0-9]{64}")) != true) return null
    val scoped = JsonObject(reference - "expected_value_sha256" + listOfNotNull(expectedValueSha256?.let { "expected_value_sha256" to JsonPrimitive(it) }).toMap())
    return load(chatId, scoped, offset)
}
