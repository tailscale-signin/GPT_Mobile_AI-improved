package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Public evidence summaries only. This is part of the existing verdict, never an execution plan. */
internal object GitHubDiagnosisLedger {
    const val KEY = "diagnosis_ledger"
    private const val SCHEMA = "github.diagnosis-ledger.v1"
    private const val MAX_ROWS = 32
    private const val MAX_BYTES = 64 * 1024
    private val kinds = setOf("OBSERVATION", "CORRELATION", "INFERENCE")
    private val sha = Regex("[a-fA-F0-9]{40}|[a-fA-F0-9]{64}")
    private val index = Regex("0|[1-9][0-9]*")
    private val invalidEscape = Regex("~(?![01])")
    private val baseFields = setOf("kind", "statement", "supporting_evidence", "basis", "source_scope")

    fun project(report: JsonObject, receipts: Map<String, JsonObject>, contract: JsonObject?, previous: JsonObject?, now: Long): JsonObject {
        val binding = contract.text("binding").ifBlank { report.text("binding") }
        val repository = contract.text("repository").ifBlank { report.text("repository") }
        val objective = buildJsonObject {
            put("binding", binding)
            put("repository", repository)
            contract?.let { source ->
                for (key in listOf("source_message_id", "requested_actions")) source[key]?.let { put(key, it) }
            }
        }
        val objectiveDigest = digest(objective.toString())
        val eligible = receipts.filter { (id, receipt) ->
            binding.isNotBlank() &&
                repository.isNotBlank() &&
                receipt["schema"] == JsonPrimitive("github.evidence.v1") &&
                receipt.text("receipt_id") == id &&
                receipt.text("binding") == binding &&
                receipt.text("repository").equals(repository, true) &&
                receipt["trusted"] == JsonPrimitive(true) &&
                receipt["success"] == JsonPrimitive(true) &&
                receipt["verification_eligible"] == JsonPrimitive(true)
        }
        val candidates = linkedMapOf<String, JsonObject>()
        val retainedOpposition = mutableMapOf<String, List<JsonObject>>()
        var dropped = 0
        fun add(kind: String, statement: String, references: List<JsonObject>, basis: String, scope: JsonObject = JsonObject(emptyMap())) {
            if (references.isEmpty() || references.size > 8 || statement.isBlank() || statement.length > 1200 || statement.any(Char::isISOControl)) return
            val base = buildJsonObject {
                put("kind", kind)
                put("statement", statement)
                put("supporting_evidence", JsonArray(references.distinct()))
                put("basis", basis)
                put("source_scope", scope)
            }
            val id = identity(base)
            if (id !in candidates && candidates.size >= MAX_ROWS * 4) {
                candidates.remove(candidates.keys.first())
                dropped++
            }
            candidates[id] = base
        }
        // Retain the same public hypothesis after an interrupted extraction. Its
        // evidence availability is recomputed below, never inherited as proof.
        if (previous?.get("schema") == JsonPrimitive(SCHEMA) && previous["objective_sha256"] == JsonPrimitive(objectiveDigest)) {
            val rows = previous["entries"] as? JsonArray
            if (rows != null && rows.size <= MAX_ROWS && previous.toString().encodeToByteArray().size <= MAX_BYTES) {
                rows.filterIsInstance<JsonObject>().forEach { row ->
                    val base = JsonObject(row.filterKeys { it in baseFields })
                    val refs = base["supporting_evidence"] as? JsonArray
                    if (base.text("kind") in kinds &&
                        base.text("statement").length in 1..1200 &&
                        base.text("statement").none(Char::isISOControl) &&
                        refs != null &&
                        refs.size in 1..8 &&
                        refs.all { it is JsonObject && validReference(it) } &&
                        base["source_scope"] is JsonObject &&
                        row["id"] == JsonPrimitive(identity(base))
                    ) {
                        candidates[identity(base)] = base
                        val opposing = row["opposing_evidence"] as? JsonArray
                        if (opposing != null && opposing.size <= 8 && opposing.all { it is JsonObject && validReference(it) }) {
                            retainedOpposition[identity(base)] = opposing.filterIsInstance<JsonObject>()
                        }
                    }
                }
            }
        }
        val claims = (report["claims"] as? JsonArray).orEmpty().take(128).filterIsInstance<JsonObject>()
        for (claim in claims) {
            when {
                claim.text("kind") == "fact" && claim.text("status") in setOf("VERIFIED", "HISTORICAL") -> {
                    val ref = claimReference(claim, eligible) ?: continue
                    val observed = claim["observed"] as? JsonPrimitive ?: continue
                    if (observed == JsonNull || observed.content.length > 256 || observed.content.any(Char::isISOControl)) continue
                    add("OBSERVATION", "${if (claim.text("status") == "HISTORICAL") "Historical observation" else "Observed value"} at ${claim.text("pointer")}: $observed.", listOf(ref), "VERIFIED_PUBLIC_CLAIM")
                }
                claim.text("kind") == "inferred" && claim.text("status") == "INFERRED" -> {
                    val sources = claim["sources"] as? JsonArray ?: continue
                    if (sources.size !in 1..8) continue
                    val refs = sources.mapNotNull { (it as? JsonObject)?.let { source -> claimReference(source, eligible) } }
                    if (refs.size == sources.size) add("INFERENCE", claim.text("text"), refs, "PUBLIC_INTERPRETATION_NOT_CONFIRMED_CAUSE")
                }
            }
        }
        // Native log classification is a useful hypothesis, not causal proof.
        for ((id, receipt) in eligible.entries.toList().takeLast(256)) {
            if (receipt.text("tool").substringBefore("__") != "github_ci" || receipt["shared_result"] == JsonPrimitive(true)) continue
            val (data, prefix) = source(receipt) ?: continue
            val diagnosis = (data["diagnosis"] as? JsonArray).orEmpty().take(30)
            for ((position, raw) in diagnosis.withIndex()) {
                val row = raw as? JsonObject ?: continue
                val confidence = row.text("confidence")
                val category = row.text("category").takeIf { it in setOf("INFRASTRUCTURE", "CODE_OR_TEST", "ACCESS_OR_CONFIGURATION", "UNKNOWN") }
                val scope = buildJsonObject {
                    put("repository", repository)
                    for (key in listOf("head_sha", "run_id", "run_attempt", "job_id")) (row[key] ?: data[key])?.let { put(key, it) }
                }
                val pointer = "$prefix/diagnosis/$position"
                val ref = reference(id, pointer, receipt) ?: continue
                if (confidence == "LOG_PATTERN_HYPOTHESIS_NOT_CONFIRMED_ROOT_CAUSE" && category != null) {
                    add("INFERENCE", "A retained log pattern suggests $category. Its cause has not been confirmed.", listOf(ref), "NATIVE_LOG_PATTERN", scope)
                    if ((row["matching_changed_paths"] as? JsonArray)?.isNotEmpty() == true) {
                        add("CORRELATION", "The retained log mentions a changed source path. This relationship does not establish that the change caused the failure.", listOf(ref), "NATIVE_PATH_CORRELATION", scope)
                    }
                } else if (confidence == "REPORTED_FAILURE_LOCATION") {
                    add("OBSERVATION", "Native check output reports a failure location; causal attribution is unverified.", listOf(ref), "NATIVE_FAILURE_LOCATION", scope)
                }
            }
        }
        val selected = candidates.entries.toList().takeLast(MAX_ROWS)
        val rows = mutableListOf<JsonObject>()
        var omitted = dropped + (candidates.size - selected.size).coerceAtLeast(0)
        for ((id, base) in selected) {
            val refs = (base.getValue("supporting_evidence") as JsonArray).filterIsInstance<JsonObject>()
            val available = refs.all { matches(it, eligible) }
            val observedOpposition = if (base.text("kind") != "OBSERVATION" && available) counterevidence(base, eligible) else emptyList()
            val opposition = (retainedOpposition[id].orEmpty() + observedOpposition).distinct().takeLast(8)
            val availableOpposition = opposition.filter { matches(it, eligible) }
            val row = JsonObject(
                base + buildJsonObject {
                    put("id", id)
                    put("source_evidence_available", available)
                    put("opposing_evidence", JsonArray(opposition))
                    put("opposing_evidence_available", availableOpposition.size)
                    put(
                        "state",
                        when {
                            !available -> "SOURCE_EVIDENCE_UNAVAILABLE"
                            availableOpposition.isNotEmpty() -> "COUNTEREVIDENCE_REQUIRES_REVIEW"
                            opposition.isNotEmpty() -> "COUNTEREVIDENCE_UNAVAILABLE_REQUIRES_REVIEW"
                            base.text("kind") == "OBSERVATION" -> "OBSERVED"
                            else -> "UNTESTED_HYPOTHESIS"
                        }
                    )
                    put("causal_reproduction", "NOT_ESTABLISHED")
                    put(
                        "disconfirming_check",
                        buildJsonObject {
                            put(
                                "state",
                                when {
                                    base.text("kind") == "OBSERVATION" -> "NOT_APPLICABLE"
                                    availableOpposition.isNotEmpty() -> "REPEATABILITY_COUNTEREVIDENCE_OBSERVED"
                                    opposition.isNotEmpty() -> "RECORDED_COUNTEREVIDENCE_UNAVAILABLE"
                                    else -> "REQUIRED_NOT_RUN"
                                }
                            )
                            put("receipt_ids", JsonArray(opposition.mapNotNull { it["receipt_id"] }.distinct()))
                            put("controlled_causal_comparison_complete", false)
                            if (base.text("kind") != "OBSERVATION") put("required_observation", "Check a plausible alternative and a controlled reproduction before claiming a cause. Another attempt alone does not identify the cause.")
                        }
                    )
                }
            )
            if (rows.sumOf { it.toString().encodeToByteArray().size } + row.toString().encodeToByteArray().size + 1024 > MAX_BYTES) omitted++ else rows += row
        }
        return buildJsonObject {
            put("schema", SCHEMA)
            put("binding", binding)
            put("objective_sha256", objectiveDigest)
            put("observed_at_ms", now)
            put("entries", JsonArray(rows))
            put("omitted_entries", omitted)
            put("native_receipt_scan_limit", 256)
            put("native_receipt_scan_limited", eligible.size > 256)
            put("public_claim_scan_limit", 128)
            put("public_claim_scan_limited", (report["claims"] as? JsonArray).orEmpty().size > 128)
            put("scope", "PUBLIC_VERIFIED_CLAIMS_AND_RETAINED_NATIVE_DIAGNOSIS")
            put("execution_authority", false)
            put("completeness_grant", false)
            put("qualification", "Observed facts, correlations and untested interpretations remain distinct. No log pattern, inferred explanation or alternate run establishes a reproduced cause.")
        }
    }

    /** A successful later attempt weakens repeatability; it cannot establish a causal fix. */
    private fun counterevidence(base: JsonObject, receipts: Map<String, JsonObject>): List<JsonObject> {
        val scope = base["source_scope"] as? JsonObject ?: return emptyList()
        val head = scope.text("head_sha").takeIf(sha::matches) ?: return emptyList()
        val run = scope.number("run_id")?.takeIf { it > 0 } ?: return emptyList()
        val attempt = scope.number("run_attempt")?.takeIf { it > 0 } ?: return emptyList()
        val result = mutableListOf<JsonObject>()
        for ((id, receipt) in receipts.entries.toList().takeLast(256)) {
            if (receipt.text("tool").substringBefore("__") != "github_ci" || receipt["shared_result"] == JsonPrimitive(true)) continue
            val (data, prefix) = source(receipt) ?: continue
            val values = when {
                data["workflow_runs"] is JsonArray -> (data["workflow_runs"] as JsonArray).take(100).mapIndexedNotNull { index, row -> (row as? JsonObject)?.let { it to "$prefix/workflow_runs/$index" } }
                data["workflow_run"] is JsonObject -> listOf((data["workflow_run"] as JsonObject) to "$prefix/workflow_run")
                else -> listOf(data to prefix)
            }
            for ((row, pointer) in values) {
                if (row.number("id") == run &&
                    row.text("head_sha").equals(head, true) &&
                    (row.number("run_attempt") ?: 0) > attempt &&
                    row.text("status") == "completed" &&
                    row.text("conclusion") == "success"
                ) {
                    reference(id, "$pointer/conclusion", receipt)?.let(result::add)
                    if (result.size == 8) return result
                }
            }
        }
        return result.distinct()
    }

    private fun claimReference(claim: JsonObject, receipts: Map<String, JsonObject>): JsonObject? {
        if (claim.text("status") !in setOf("VERIFIED", "HISTORICAL")) return null
        val id = claim.text("receipt_id")
        val receipt = receipts[id] ?: return null
        val pointer = claim.text("pointer")
        val value = at(receipt["result"], pointer) ?: return null
        if (claim["observed"] != value) return null
        return reference(id, pointer, receipt)
    }

    private fun reference(id: String, pointer: String, receipt: JsonObject): JsonObject? {
        val value = at(receipt["result"], pointer) ?: return null
        return buildJsonObject {
            put("receipt_id", id)
            put("pointer", pointer)
            put("value_sha256", digest(value.toString()))
        }
    }

    private fun matches(ref: JsonObject, receipts: Map<String, JsonObject>): Boolean =
        receipts[ref.text("receipt_id")]?.let { reference(ref.text("receipt_id"), ref.text("pointer"), it) == ref } == true

    private fun validReference(ref: JsonObject): Boolean = ref.keys == setOf("receipt_id", "pointer", "value_sha256") &&
        ref.text("receipt_id").length in 1..256 &&
        ref.text("receipt_id").none(Char::isISOControl) &&
        ref.text("pointer").length <= 512 &&
        ref.text("pointer").startsWith('/') &&
        ref.text("value_sha256").matches(Regex("[a-f0-9]{64}"))

    private fun source(receipt: JsonObject): Pair<JsonObject, String>? {
        val root = receipt["result"] as? JsonObject ?: return null
        return if (root["schema"] == JsonPrimitive("github.operation.v1") && root["data"] is JsonObject) (root["data"] as JsonObject) to "/data" else root to ""
    }

    private fun at(root: JsonElement?, pointer: String): JsonElement? {
        if (root == null || pointer.length > 512 || !pointer.startsWith('/') || pointer.any(Char::isISOControl)) return null
        val segments = pointer.drop(1).split('/')
        if (segments.size > 32 || segments.any(invalidEscape::containsMatchIn)) return null
        var current = root
        for (encoded in segments) {
            val part = encoded.replace("~1", "/").replace("~0", "~")
            current = when (val value = current) {
                is JsonObject -> value[part]
                is JsonArray -> part.takeIf(index::matches)?.toIntOrNull()?.let(value::getOrNull)
                else -> null
            } ?: return null
        }
        return current
    }

    private fun identity(base: JsonObject) = "diagnosis_" + digest(JsonObject(base.toSortedMap()).toString())
    private fun digest(value: String) = GitHubEvidenceBook.digest(value)
    private fun JsonObject?.text(key: String): String = (this?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull.orEmpty()
    private fun JsonObject.number(key: String): Long? = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
}
