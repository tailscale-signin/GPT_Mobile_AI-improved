package dev.chungjungsoo.gptmobile.data.diagnostics

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** Index retained public report references for one observed run. Each source keeps its own phase and cause. */
internal object IssueReportCausalIndex {
    private val digest = Regex("[0-9a-f]{64}")
    private val publicId = Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")

    fun project(runId: String?, reports: List<JsonObject>?): JsonObject {
        val run = IssueReportContext.identifierHash("run", runId)
        fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        val groups = reports.orEmpty().take(64).filter { it.text("reportId")?.matches(publicId) == true }.groupBy { it.getValue("reportId") }
        val rows = groups.values.mapNotNull { group ->
            val report = group.distinct().singleOrNull() ?: return@mapNotNull null
            val context = report["context"] as? JsonObject ?: return@mapNotNull null
            if (run == null || context.text("runIdHash") != run) return@mapNotNull null
            buildJsonObject {
                put("report_id", report.getValue("reportId"))
                for ((source, target) in listOf("callIdHash" to "call_hash", "invocationIdHash" to "invocation_hash", "jobIdHash" to "job_hash")) {
                    context.text(source)?.takeIf(digest::matches)?.let { put(target, it) }
                }
                context.text("stage")?.takeIf { it in IssueReportContext.stages }?.let { put("stage", it) }
                report.text("errorCode")?.takeIf { it in IssueReportCodes.allowed }?.let { put("reported_code", it) }
                context.text("originalFailureCode")?.takeIf { it in IssueReportCodes.allowed }?.let { put("original_code", it) }
            }
        }
        return buildJsonObject {
            put("kind", "run_causal_index")
            put("schema", "github.intelligence.causal-index.v1")
            put(
                "status",
                when {
                    run == null -> "NO_RUN_IDENTITY"
                    reports == null -> "UNAVAILABLE"
                    rows.isEmpty() -> "NO_MATCHING_RETAINED_REPORTS"
                    else -> "OBSERVED_REPORT_LINKS"
                }
            )
            run?.let { put("run_hash", it) }
            put("report_count", rows.size)
            put("reports", JsonArray(rows))
        }
    }
}
