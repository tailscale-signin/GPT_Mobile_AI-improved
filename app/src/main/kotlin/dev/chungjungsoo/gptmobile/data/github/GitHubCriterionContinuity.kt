package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** A failed later stage cannot erase qualified criteria; changed proof cannot inherit a pass. */
internal object GitHubCriterionContinuity {
    const val KEY = "criterion_continuity"
    private const val SCHEMA = "github.criterion-continuity.v1"
    private val proofFields = listOf("evidence_receipt_ids", "receipt_ids", "implementation_receipts", "test_receipts", "operation_receipts", "verification_receipts")
    private val qualified = setOf("PASS", "PASSED", "RECOVERED", "FAIL", "FAILED")

    /** The same transitive receipt policy governs retained and newly evaluated proof. */
    fun eligibleSupport(id: String, report: JsonObject, receipts: Map<String, JsonObject>, now: Long, epoch: Long, currentContext: (JsonObject) -> Boolean = { true }): Boolean =
        supportClosure(setOf(id), receipts)?.all { receiptFailure(receipts[it], report, receipts, now, epoch) == null && currentContext(receipts.getValue(it)) } == true

    /** Called only after native acceptance evaluation, before retaining that exact report. */
    fun record(report: JsonObject, receipts: Map<String, JsonObject>, context: JsonObject, now: Long, epoch: Long): JsonObject {
        if (!taskIdentity(report)) return report
        val rows = rows(report) ?: return report
        val fingerprints = mutableMapOf<String, String>()
        return replace(
            report,
            rows.map { row ->
                if (state(row) !in qualified || row.text("evaluation_state") == "NOT_REEVALUATED") return@map row
                val ids = support(row)?.let { supportClosure(it, receipts) } ?: return@map row
                if (ids.isEmpty() || ids.any { id -> receiptFailure(receipts[id], report, receipts, now, epoch) != null }) return@map row
                val basis = buildJsonObject {
                    put("schema", SCHEMA)
                    put("binding", report.getValue("binding"))
                    put("request_digest", report.getValue("request_digest"))
                    put("context_sha256", GitHubReceiptLedger.fingerprint(context))
                    put("criterion_sha256", criterionDigest(row))
                    put("assessed_at_ms", now)
                    put(
                        "receipt_fingerprints",
                        buildJsonObject {
                            ids.sorted().forEach { id -> put(id, fingerprints.getOrPut(id) { GitHubReceiptLedger.fingerprint(receipts.getValue(id)) }) }
                        }
                    )
                    put("authorization", "EVIDENCE_ONLY")
                }
                JsonObject(row.filterKeys { it !in setOf("retained_assessment", "current_evaluation_reason", "retention_scope", "invalidation_reason", "last_qualified_assessment") } + mapOf(KEY to basis, "evaluation_state" to JsonPrimitive("EVALUATED")))
            }
        )
    }

    /** Applies only to an explicitly unevaluated progress checkpoint, never a new native verdict. */
    fun preserve(previous: JsonObject?, progress: JsonObject, receipts: Map<String, JsonObject>, context: JsonObject, now: Long, epoch: Long): JsonObject {
        if (previous == null || !taskIdentity(progress)) return progress
        val previousRows = rows(previous) ?: return progress
        val currentRows = rows(progress) ?: return progress
        val prior = previousRows.groupBy { it.text("id") }
        val fingerprints = mutableMapOf<String, String>()
        val contextDigest = GitHubReceiptLedger.fingerprint(context)
        val retained = currentRows.map { row ->
            if (state(row) in qualified) return@map row
            val earlier = prior[row.text("id")]?.singleOrNull() ?: return@map row
            if (state(earlier) !in qualified) return@map row
            val basis = earlier[KEY] as? JsonObject
            val ids = support(earlier)?.let { supportClosure(it, receipts) }
            val links = basis?.get("receipt_fingerprints") as? JsonObject
            val reason = when {
                previous["binding"] != progress["binding"] || previous["request_digest"] != progress["request_digest"] -> "TASK_SCOPE_CHANGED"
                criterionDigest(earlier) != criterionDigest(row) -> "CRITERION_CHANGED"
                basis == null || basis["schema"] != JsonPrimitive(SCHEMA) || basis["authorization"] != JsonPrimitive("EVIDENCE_ONLY") -> "QUALIFICATION_BASIS_UNAVAILABLE"
                basis["binding"] != progress["binding"] || basis["request_digest"] != progress["request_digest"] || basis.text("criterion_sha256") != criterionDigest(row) -> "QUALIFICATION_BASIS_MISMATCH"
                basis.text("context_sha256") != contextDigest -> "SOURCE_OR_POLICY_CHANGED"
                (basis["assessed_at_ms"] as? JsonPrimitive)?.longOrNull?.let { it > 0 && it <= now } != true -> "QUALIFICATION_TIME_INVALID"
                ids.isNullOrEmpty() || links == null || ids != links.keys || ids.size > 4096 -> "SUPPORT_LINKS_CHANGED"
                else -> ids.firstNotNullOfOrNull { id ->
                    receiptFailure(receipts[id], progress, receipts, now, epoch)
                        ?: if (links.text(id) != fingerprints.getOrPut(id) { GitHubReceiptLedger.fingerprint(receipts.getValue(id)) }) "SUPPORT_RECEIPT_CHANGED" else null
                }
            }
            if (reason == null) {
                JsonObject(
                    earlier + buildJsonObject {
                        put("evaluation_state", "NOT_REEVALUATED")
                        put("retained_assessment", true)
                        put("current_evaluation_reason", row.text("acceptance").take(512))
                        put("retention_scope", "The prior criterion assessment remains bound to identical eligible source and policy evidence; no new evaluation or execution authority is implied.")
                    }
                )
            } else {
                JsonObject(
                    row + buildJsonObject {
                        put("evaluation_state", if (reason == "QUALIFICATION_BASIS_UNAVAILABLE") "NOT_REEVALUATED" else "INVALIDATED")
                        put("invalidation_reason", reason)
                        put(
                            "last_qualified_assessment",
                            buildJsonObject {
                                put("state", state(earlier))
                                put("criterion_sha256", criterionDigest(earlier))
                                basis?.get("assessed_at_ms")?.let { put("assessed_at_ms", it) }
                                put("current_acceptance", false)
                            }
                        )
                    }
                )
            }
        }
        return replace(progress, retained)
    }

    private fun receiptFailure(receipt: JsonObject?, report: JsonObject, receipts: Map<String, JsonObject>, now: Long, epoch: Long): String? = when {
        receipt == null -> "SUPPORT_RECEIPT_MISSING"
        receipt["trusted"] != JsonPrimitive(true) || receipt["success"] != JsonPrimitive(true) || receipt["verification_eligible"] == JsonPrimitive(false) -> "SUPPORT_RECEIPT_INELIGIBLE"
        receipt["binding"] != report["binding"] -> "SUPPORT_SCOPE_CHANGED"
        else -> {
            val observed = (receipt["observed_at_ms"] as? JsonPrimitive)?.longOrNull ?: 0L
            val immutable = GitHubEvidencePolicy.immutable(receipt, receipts)
            when {
                observed > now || !immutable && observed <= 0 -> "OBSERVATION_TIME_INVALID"
                !immutable && (now - observed > GitHubEvidencePolicy.MAX_AGE_MS || receipt["epoch"] != JsonPrimitive(epoch)) -> "MUTABLE_EVIDENCE_EXPIRED_OR_REVISION_CHANGED"
                else -> null
            }
        }
    }

    private fun replace(report: JsonObject, rows: List<JsonObject>): JsonObject = JsonObject(
        report + buildJsonObject {
            put("requirements", JsonArray(rows))
            put("remaining_requirements", JsonArray(rows.filter { it["required"] != JsonPrimitive(false) && it.text("status") !in setOf("OUT_OF_SCOPE", "NOT_REQUESTED") && state(it) !in setOf("PASS", "PASSED", "RECOVERED") }))
            put(
                "criterion_continuity_summary",
                buildJsonObject {
                    put("retained_assessments", rows.count { it["retained_assessment"] == JsonPrimitive(true) })
                    put("not_reevaluated", rows.count { it.text("evaluation_state") == "NOT_REEVALUATED" })
                    put("invalidated", rows.count { it.text("evaluation_state") == "INVALIDATED" })
                    put("execution_authority", false)
                }
            )
        }
    )

    private fun rows(report: JsonObject): List<JsonObject>? {
        val array = report["requirements"] as? JsonArray ?: return null
        val rows = array.filterIsInstance<JsonObject>()
        return rows.takeIf { it.size == array.size && it.size <= 4096 && it.all { row -> row.text("id").isNotBlank() } && it.map { row -> row.text("id") }.distinct().size == it.size }
    }

    private fun support(row: JsonObject): Set<String>? {
        val links = proofFields.flatMap { field ->
            val value = row[field] ?: return@flatMap emptyList()
            (value as? JsonArray)?.map { (it as? JsonPrimitive)?.takeIf { id -> id.isString }?.content ?: return null } ?: return null
        }
        return links.toSet().takeIf { it.size <= 4096 && it.all { id -> id.matches(Regex("[A-Za-z0-9_.:-]{1,128}")) } }
    }

    private fun supportClosure(roots: Set<String>, receipts: Map<String, JsonObject>): Set<String>? {
        val retained = linkedSetOf<String>()
        val pending = ArrayDeque(roots)
        while (pending.isNotEmpty()) {
            val id = pending.removeFirst()
            if (!retained.add(id)) continue
            if (retained.size > 4096) return null
            val receipt = receipts[id] ?: return null
            val parent = receipt.text("source_observation_receipt_id")
            if (parent.isNotBlank()) {
                if (!parent.matches(Regex("[A-Za-z0-9_.:-]{1,128}"))) return null
                pending.addLast(parent)
            }
        }
        return retained
    }

    private fun criterionDigest(row: JsonObject) = GitHubReceiptLedger.fingerprint(JsonObject(row.filterKeys { it in setOf("id", "requirement", "criterion_contract") }))
    private fun taskIdentity(report: JsonObject) = report.text("binding").isNotBlank() && report.text("request_digest").matches(Regex("[a-f0-9]{64}"))
    private fun state(row: JsonObject) = row.text("acceptance_state").ifBlank { row.text("status") }
    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull.orEmpty()
}
