package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** Closed, receipt-bound diagnostic signatures. No additional raw log text leaves this projection. */
internal object GitHubCiDiagnosticEvidence {
    private val sha = Regex("[a-fA-F0-9]{40}")
    private val http = Regex("""(?i)\bHTTP/(?:1\.[01]|2|3)\s+(429|5\d\d)\b""")
    private val markers = listOf(
        "DNS_RESOLUTION" to Regex("""(?i)\bCould not resolve host\b"""),
        "DISK_FULL" to Regex("""(?i)\bNo space left on device\b"""),
        "NETWORK_TIMEOUT" to Regex("""(?i)\bconnection timed out\b"""),
        "RUNNER_DISCONNECTED" to Regex("""(?i)\brunner lost communication\b"""),
        "UNRESOLVED_REFERENCE" to Regex("""(?i)\bUnresolved reference\b"""),
        "ASSERTION_ERROR" to Regex("""(?i)\bAssertionError\b"""),
        "COMPILATION_FAILURE" to Regex("""(?i)\bCompilation (?:failed|error)\b"""),
        "TEST_FAILURE" to Regex("""(?i)\btests? failed\b"""),
        "CMAKE_ERROR" to Regex("""(?i)\bCMake Error at\b"""),
        "OUT_OF_MEMORY" to Regex("""(?i)\bOutOfMemoryError\b""")
    )

    private fun signatures(text: String): List<String> =
        (
            http.findAll(text).take(4).map { "HTTP_" + it.groupValues[1] }.toList() +
                markers.filter { (_, pattern) -> pattern.containsMatchIn(text) }.map { it.first }
            ).distinct()

    fun observe(receipt: JsonObject): JsonObject? {
        if (receipt["trusted"] != JsonPrimitive(true) ||
            receipt["success"] != JsonPrimitive(true) ||
            receipt["verification_eligible"] == JsonPrimitive(false) ||
            receipt.text("tool").githubOperationFamily() != "github_ci"
        ) {
            return null
        }
        val args = receipt["arguments"] as? JsonObject ?: return null
        if (args.text("action") != "logs" || "view_cursor" in args) return null
        val head = args.text("expected_head_sha").takeIf(sha::matches) ?: return null
        val runId = args.text("run_id").toLongOrNull()?.takeIf { it > 0 } ?: return null
        val jobId = args.text("job_id").toLongOrNull()?.takeIf { it > 0 } ?: return null
        val attempt = args.text("run_attempt").toIntOrNull()?.takeIf { it > 0 } ?: return null
        val repository = receipt.text("repository").takeIf { it.isNotBlank() } ?: return null
        val binding = receipt.text("binding").takeIf { it.isNotBlank() } ?: return null
        val source = receipt["result"] as? JsonObject
        val summary = receipt["semantic_summary"] as? JsonObject
        val recordedHead = receipt.text("source_head_sha")
        if (recordedHead.isNotBlank() && recordedHead != "null" && !recordedHead.equals(head, true)) return null
        val data = source?.takeUnless {
            it["observationTruncated"] == JsonPrimitive(true) ||
                it["schema"] == JsonPrimitive("github.repeat.v1") ||
                receipt["review_projection"] != null
        }?.let(GitHubSemanticSummary::data)
        fun matches(row: JsonObject) = row.text("head_sha").equals(head, true) &&
            row.text("run_id").toLongOrNull() == runId &&
            row.text("job_id").toLongOrNull() == jobId &&
            row.text("run_attempt").toIntOrNull() == attempt
        val excerpts: JsonArray
        val total: Int?
        if (data != null && matches(data)) {
            val digest = receipt.text("source_result_sha256")
            if (digest.isNotBlank() && digest != GitHubEvidenceBook.digest(source.toString())) return null
            excerpts = data["diagnostic_excerpts"] as? JsonArray ?: return null
            total = data.text("total_lines").toIntOrNull()
        } else {
            // Compacted results may only reuse an exact, digest-bound semantic receipt.
            if (data != null ||
                summary == null ||
                summary.text("schema") != "github.semantic-summary.v1" ||
                summary.text("operation") != "github_ci" ||
                summary.text("action") != "logs"
            ) {
                return null
            }
            val digest = summary.text("source_result_sha256")
            if (!digest.matches(Regex("[a-f0-9]{64}")) || digest != receipt.text("source_result_sha256")) return null
            val log = summary["ci_log_observation"] as? JsonObject ?: return null
            if (!matches(log) ||
                log.text("scope") != "CAPTURED_LOG_ONLY" ||
                log["failure_cause_verified"] != JsonPrimitive(false)
            ) {
                return null
            }
            excerpts = summary["diagnostic_excerpts"] as? JsonArray ?: return null
            total = log.text("captured_total_lines").toIntOrNull()
        }
        if (total == null || total <= 0) return null
        val first = args.text("start_line").ifBlank { "1" }.toIntOrNull()?.takeIf { it > 0 } ?: return null
        val last = args.text("end_line").ifBlank { minOf(Int.MAX_VALUE.toLong(), first.toLong() + 199).toString() }.toIntOrNull()?.takeIf { it >= first } ?: return null
        val offset = args.text("start_offset").ifBlank { "0" }.toIntOrNull()?.takeIf { it >= 0 } ?: return null
        if (last.toLong() - first >= 2000) return null
        val rows = excerpts.filterIsInstance<JsonObject>().take(4).flatMap { excerpt ->
            val line = excerpt.text("line").toIntOrNull()?.takeIf { it in first..minOf(last, total) && (it != first || offset == 0) } ?: return@flatMap emptyList()
            if (excerpt.text("start_offset").toIntOrNull() != 0) return@flatMap emptyList()
            val text = excerpt.text("text").takeIf { it.isNotBlank() && it.length <= 2048 } ?: return@flatMap emptyList()
            signatures(text).map { signature ->
                buildJsonObject {
                    put("signature", signature)
                    put("line", line)
                }
            }
        }.distinct().take(12)
        if (rows.isEmpty()) return null
        return buildJsonObject {
            put("repository", repository)
            put("binding", binding)
            put("head_sha", head)
            put("run_id", runId)
            put("run_attempt", attempt)
            put("job_id", jobId)
            receipt["observed_at_ms"]?.let { put("observed_at_ms", it) }
            put("signatures", JsonArray(rows))
            put("scope", "CAPTURED_DIAGNOSTIC_EXCERPTS_ONLY")
            put("failure_cause_verified", false)
            put("test_execution_verified", false)
        }
    }

    fun ledger(receipts: Map<String, JsonObject>): JsonObject {
        val rows = receipts.entries.mapNotNull { (id, receipt) ->
            observe(receipt)?.let { JsonObject(it + ("receipt_id" to JsonPrimitive(id))) }
        }
        return buildJsonObject {
            put("schema", "github.ci-diagnostic-evidence.v1")
            put("total", rows.size)
            put("retained", minOf(rows.size, 24))
            put("truncated", rows.size > 24)
            put("observations", JsonArray(rows.takeLast(24)))
            put("scope", "Receipt-linked historical observations only; no requirement, root cause or test outcome is verified by this projection.")
        }
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
