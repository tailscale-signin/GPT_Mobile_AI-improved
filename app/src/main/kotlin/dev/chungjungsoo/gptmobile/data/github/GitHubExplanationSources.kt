package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** A projection of the frozen verifier result. It does not inspect drafts or verify new facts. */
internal object GitHubExplanationSources {
    enum class Kind { OBSERVATION, INTERPRETATION, RECOMMENDATION, LIMITATION }

    data class Reference(val receiptId: String, val pointer: String) {
        fun json() = buildJsonObject {
            put("receipt_id", receiptId)
            put("pointer", pointer)
        }
    }

    data class Finding(val kind: Kind, val statement: String, val evidence: List<Reference>, val uncertainty: String? = null) {
        val id: String get() = "finding_" + GitHubEvidenceBook.digest(json().toString())
        fun json() = buildJsonObject {
            put("kind", kind.name)
            put("statement", statement)
            put("evidence", JsonArray(evidence.map(Reference::json)))
            uncertainty?.let { put("uncertainty", it) }
        }
    }

    data class Projection(val findings: List<Finding>, val valid: Boolean = true)

    /** Null identifies an older report contract; malformed typed reports never take that fallback. */
    fun from(report: JsonObject): Projection? {
        if (report.text("schema") != "github.verification.v1" || fields.none(report::containsKey)) return null
        if (fields.any { it in report && report[it] !is JsonArray }) return Projection(emptyList(), valid = false)
        val arrays = fields.associateWith { (report[it] as? JsonArray).orEmpty() }
        if (arrays.values.any { rows -> rows.size > MAX_ROWS || rows.any { it !is JsonObject } }) return Projection(emptyList(), valid = false)
        val findings = mutableListOf<Finding>()
        for (value in arrays.getValue("claims")) {
            val claim = value as JsonObject
            val kind = claim.text("kind")
            val status = claim.text("status")
            when {
                kind in setOf("inferred", "recommendation") && status == "INFERRED" -> {
                    val text = claim.bounded("text", 1000) ?: continue
                    val sources = claim["sources"] as? JsonArray ?: continue
                    if (sources.size !in 1..8 || sources.any { it !is JsonObject || it.text("status") !in supported }) continue
                    val references = sources.mapNotNull { reference(it as JsonObject) }.distinct()
                    if (references.size != sources.map { (it as JsonObject).text("receipt_id") to it.text("pointer") }.distinct().size) continue
                    val historical = sources.any { (it as JsonObject).text("status") == "HISTORICAL" }
                    val uncertainty = if (historical) "Historical sources do not establish current state." else "Inference; not a confirmed diagnosis."
                    val findingKind = if (kind == "recommendation") Kind.RECOMMENDATION else Kind.INTERPRETATION
                    val label = if (findingKind == Kind.RECOMMENDATION) "Recommendation (inference)" else "Interpretation"
                    findings += Finding(findingKind, "**$label:** $text $uncertainty", references, uncertainty)
                }
                kind in setOf("fact", "excerpt") && status in supported -> {
                    val reference = reference(claim) ?: continue
                    val historical = status == "HISTORICAL"
                    val uncertainty = if (historical) "Historical observation; current state remains unverified." else null
                    val statement = if (kind == "excerpt") {
                        "Source excerpt at ${reference.pointer} is ${if (historical) "historical" else "verified"}."
                    } else {
                        val observed = claim["observed"] as? JsonPrimitive ?: continue
                        if (observed == JsonNull || observed.content.length > 512 || observed.content.any(Char::isISOControl)) continue
                        "${if (historical) "Historical observation" else "Observed value"} at ${reference.pointer}: $observed."
                    }
                    findings += Finding(Kind.OBSERVATION, statement + uncertainty?.let { " $it" }.orEmpty(), listOf(reference), uncertainty)
                }
                kind == "not_measured" && status == "NOT_MEASURED" -> {
                    claim.bounded("subject", 320)?.let { findings += Finding(Kind.LIMITATION, "Not measured: $it.", emptyList(), "No measurement establishes this scope.") }
                }
                status !in supported && status != "INFERRED" -> {
                    reference(claim)?.let { findings += Finding(Kind.LIMITATION, "The claim at ${it.pointer} is unverified; no current conclusion is established.", listOf(it), "The verifier did not establish a current supporting observation.") }
                }
            }
        }
        for (value in arrays.getValue("unmeasured_scope")) {
            val row = value as JsonObject
            row.bounded("subject", 320)?.let { findings += Finding(Kind.LIMITATION, "Not measured: $it.", emptyList(), "No measurement establishes this scope.") }
        }
        for (value in arrays.getValue("status_coverage")) {
            val row = value as JsonObject
            val item = row.bounded("item", 160) ?: continue
            val observed = (row["observed"] as? JsonPrimitive)?.booleanOrNull ?: continue
            val references = receiptReferences(row["receipt_ids"])
            if (observed && references.isNotEmpty()) {
                val summary = row.bounded("summary", 1000) ?: "$item: a scoped observation is retained."
                findings += Finding(Kind.OBSERVATION, summary, references)
            } else if (!observed) {
                val reason = row.bounded("reason", 800) ?: "A complete supporting observation is unavailable."
                findings += Finding(Kind.LIMITATION, "$item: $reason", references, reason)
            }
        }
        for (value in arrays.getValue("remaining_requirements")) {
            val row = value as JsonObject
            if (row.text("acceptance_state") == "PASS" || row.text("status") in setOf("PASSED", "NOT_APPLICABLE")) continue
            row.bounded("requirement", 800)?.let { requirement ->
                findings += Finding(Kind.LIMITATION, "Unresolved requirement: ${JsonPrimitive(requirement)}.", receiptReferences(row["evidence_receipt_ids"]), "The accepted requirement remains unresolved.")
            }
        }
        // Equal field names from different receipts may refer to different resources.
        // Deduplicate only an identical statement with the identical source identities.
        val merged = findings.map { it.copy(evidence = it.evidence.distinct().sortedWith(compareBy(Reference::receiptId, Reference::pointer))) }.distinct()
        val interpretations = merged.filter { it.kind in setOf(Kind.INTERPRETATION, Kind.RECOMMENDATION) }
        val limits = merged.filter { it.kind == Kind.LIMITATION }
        val observations = merged.filter { it.kind == Kind.OBSERVATION }
        return Projection((interpretations.take(1) + limits.take(1) + interpretations.drop(1) + limits.drop(1) + observations).take(64))
    }

    private fun reference(row: JsonObject): Reference? {
        val id = row.bounded("receipt_id", 256) ?: return null
        val pointer = row.bounded("pointer", 512)?.takeIf { it.startsWith("/") } ?: return null
        return Reference(id, pointer)
    }

    private fun receiptReferences(value: JsonElement?): List<Reference> {
        val rows = value as? JsonArray ?: return emptyList()
        if (rows.size > MAX_ROWS) return emptyList()
        return rows.mapNotNull { (it as? JsonPrimitive)?.takeIf { id -> id.isString && id.content.length in 1..256 && id.content.none(Char::isISOControl) }?.content?.let { id -> Reference(id, "") } }.distinct()
    }

    private fun JsonObject.text(key: String): String = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull.orEmpty()
    private fun JsonObject.bounded(key: String, maximum: Int): String? = text(key).takeIf { it.isNotBlank() && it.length <= maximum && it.none(Char::isISOControl) }
    private const val MAX_ROWS = 1024
    private val fields = setOf("claims", "unmeasured_scope", "status_coverage", "remaining_requirements")
    private val supported = setOf("VERIFIED", "HISTORICAL")
}
