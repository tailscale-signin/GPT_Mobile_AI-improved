package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.agent.StructuredTaskVerification
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** A local companion projection; the recorded model answer and its grade remain original. */
@Serializable
data class BenchmarkStructuredVerificationReceipt(
    val sourceRequestDigest: String,
    val originalAnswerDigest: String,
    val coverage: JsonObject,
    val projectedAnswer: String? = null,
    val projectedAnswerDigest: String? = null,
    val projectedAnswers: Map<String, Boolean> = emptyMap(),
    val projectedFormatCompliant: Boolean? = null,
    val projectedPassed: Boolean? = null,
    val correctedFields: Int = 0,
    val localDurationMs: Long = 0,
    val policy: String = StructuredTaskVerification.POLICY,
    val schema: String = "benchmark-structured-companion-v1",
    val providerRequests: Int = 0,
    val rawGradeRetained: Boolean = true
)

/** Expected answers are intentionally absent from this boundary. */
internal fun benchmarkStructuredVerification(
    request: String,
    originalAnswer: String,
    responseSchemaJson: String?,
    completed: Boolean,
    now: () -> Long
): BenchmarkStructuredVerificationReceipt? {
    val started = now()
    val schema = responseSchemaJson?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() }
    if (responseSchemaJson != null && schema == null) return null
    val assessment = StructuredTaskVerification.assess(request, originalAnswer, schema)
    if (assessment.mappingStatus == StructuredTaskVerification.MappingStatus.NOT_APPLICABLE) return null
    val projection = assessment.correctedAnswer.takeIf { completed }
    return BenchmarkStructuredVerificationReceipt(
        sourceRequestDigest = assessment.requestDigest,
        originalAnswerDigest = assessment.answerDigest,
        coverage = assessment.receipt(includeFieldNames = true),
        projectedAnswer = projection,
        projectedAnswerDigest = projection?.let(::benchmarkHash),
        correctedFields = if (projection == null) 0 else assessment.changedFields,
        localDurationMs = (now() - started).coerceAtLeast(0)
    )
}
