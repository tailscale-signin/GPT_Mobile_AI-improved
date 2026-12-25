package dev.chungjungsoo.gptmobile.data.workspace

import dev.chungjungsoo.gptmobile.data.github.GitHubAcceptanceDiagnostics
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Safe fixed vocabulary and digests, separate from the omitted protected checkpoint. */
internal data class WorkspaceDiagnosticCriteria(
    val sourceSha256: String,
    val criteriaSha256: String?,
    val expectedCount: Int?,
    val rows: List<JsonObject>,
    val omissionReason: String? = null,
    val references: WorkspaceDiagnosticReferences? = null
) {
    private val hasRootContinuation get() = omissionReason != null || references?.sourceComplete == false
    fun summary(): JsonObject = buildJsonObject {
        put("schema", "gptmobile.protected-criterion-index.v1")
        put("source_sha256", sourceSha256)
        criteriaSha256?.let { put("criteria_sha256", it) }
        expectedCount?.let { put("criterion_count", it) }
        put("included_count", rows.size)
        put("complete", omissionReason == null)
        put(
            "receipt_reference_coverage",
            if (omissionReason == null && references?.completeFor(rows) == true) {
                "COMPLETE_WITH_AUTHENTICATED_CONTINUATIONS"
            } else if (omissionReason == null && rows.all(::completeReceiptReferences)) {
                "COMPLETE"
            } else {
                "PARTIAL"
            }
        )
        put("reference_resolution", "Inline pages retain every admitted digest; authenticated source continuations resolve the exact protected criterion and recovery data with current authorization. Changed or missing source cannot resolve.")
        put("continuation_review", "Workspaces > Evidence > Read diagnostic continuation; select the original conversation and paste the reference record.")
        put("recovery_continuation_count", (references?.continuations?.size ?: 0) + if (hasRootContinuation) 1 else 0)
        put(
            "recovery_cursor_coverage",
            if (hasRootContinuation) {
                "ROOT_SOURCE_CONTINUATION"
            } else if (references?.sourceComplete == true) {
                "AUTHENTICATED_SOURCE_CONTINUATIONS"
            } else {
                "NOT_ESTABLISHED"
            }
        )
        omissionReason?.let { put("reason", it) }
        put("scope", "Completeness describes criterion identities and states. Receipt and dependency reference coverage are separate; the omitted checkpoint is not reconstructed or available for resume.")
    }

    /** Deterministic child identities permit exact joins even across archive parts. */
    fun records(parentRowId: Long, parentRecordIdSha256: String): Sequence<JsonObject> = sequence {
        fun envelope(kind: String, fields: JsonObject) = buildJsonObject {
            put("kind", kind)
            put("parent_table", "workspace_records")
            put("parent_row_id", parentRowId)
            put("parent_record_id_sha256", parentRecordIdSha256)
            put("parent_source_sha256", sourceSha256)
            put("source_authorization", "CURRENT_ROW_CHECKED_AFTER_DECRYPTION")
            if (kind == "protected_criterion") put("receipt_references_complete", completeReceiptReferences(fields))
            put("fields", fields)
        }
        yield(envelope("protected_criterion_index", summary()))
        rows.forEach { row -> yield(envelope("protected_criterion", row)) }
        references?.records()?.forEach { (kind, fields) -> yield(envelope(kind, fields)) }
        if (omissionReason != null && references?.sourceComplete != false) yield(envelope("protected_continuation_reference", WorkspaceDiagnosticReferences.rootContinuation()))
        yield(
            envelope(
                "protected_criterion_index_coverage",
                buildJsonObject {
                    criteriaSha256?.let { put("criteria_sha256", it) }
                    put("emitted_criteria", rows.size)
                    put("complete", omissionReason == null)
                    put("reference_coverage_complete", omissionReason == null && references?.completeFor(rows) == true)
                    references?.let {
                        put("reference_manifest_count", it.criteria.size)
                        put("recovery_continuation_count", it.continuations.size + if (hasRootContinuation) 1 else 0)
                        put("reference_index_sha256", dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticRecordChunks.sha256(JsonArray(it.criteria + it.continuations + if (hasRootContinuation) listOf(WorkspaceDiagnosticReferences.rootContinuation()) else emptyList()).toString()))
                    }
                }
            )
        )
    }

    companion object {
        const val MAXIMUM_CHARACTERS = 256 * 1024
        const val MAXIMUM_PAGES = 16

        private fun completeReceiptReferences(row: JsonObject): Boolean =
            (row["evidence_receipt_count"] as? JsonPrimitive)?.intOrNull == (row["evidence_receipt_digests"] as? JsonArray)?.size

        fun fromSource(sourceSha256: String, ledger: JsonObject?, references: WorkspaceDiagnosticReferences?): WorkspaceDiagnosticCriteria? {
            ledger?.let { from(sourceSha256, it, references) }?.let { return it }
            if (references == null || references.sourceComplete && references.criteria.isEmpty() && references.continuations.isEmpty()) return null
            return WorkspaceDiagnosticCriteria(sourceSha256, null, null, emptyList(), "PROTECTED_CRITERIA_NOT_RECORDED", references)
        }

        fun from(sourceSha256: String, ledger: JsonObject, references: WorkspaceDiagnosticReferences? = null): WorkspaceDiagnosticCriteria? {
            val pages = ledger["diagnostic_pages"] as? JsonArray
            val projection = ledger["diagnostic_projection"] as? JsonObject
            if (pages == null && projection == null) return null
            val first = pages?.firstOrNull() as? JsonObject ?: projection
            val expected = (first?.get("criterion_count") as? JsonPrimitive)?.intOrNull?.takeIf { it >= 0 }
            val digest = (first?.get("criteria_sha256") as? JsonPrimitive)?.contentOrNull?.takeIf { it.matches(Regex("[a-f0-9]{64}")) }
            val objects = pages?.filterIsInstance<JsonObject>().orEmpty()
            val reason = when {
                pages == null -> "PROTECTED_CRITERIA_PAGES_MISSING"
                pages.size > MAXIMUM_PAGES || pages.toString().length > MAXIMUM_CHARACTERS -> "PROTECTED_CRITERIA_INDEX_LIMIT"
                pages.isEmpty() && expected == 0 && GitHubAcceptanceDiagnostics.valid(projection) -> null
                objects.size != pages.size || objects.any { !GitHubAcceptanceDiagnostics.valid(it) } -> "PROTECTED_CRITERIA_PAGE_INVALID"
                !GitHubAcceptanceDiagnostics.validPages(objects) -> "PROTECTED_CRITERIA_PAGES_INCOMPLETE"
                else -> null
            }
            val rows = if (reason == null) objects.flatMap { (it.getValue("criteria") as JsonArray).filterIsInstance<JsonObject>() } else emptyList()
            return WorkspaceDiagnosticCriteria(sourceSha256, digest, expected, rows, reason, references)
        }
    }
}
