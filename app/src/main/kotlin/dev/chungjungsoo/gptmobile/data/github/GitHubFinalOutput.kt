package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.RequestedFinalOutput
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** Final delivery projection over already verified, current receipts. It grants no execution authority. */
internal object GitHubFinalOutput {
    data class Projection(val text: String?, val diagnostic: JsonObject?, val failure: String?, val modelDraft: Boolean = false)

    fun project(
        accepted: JsonObject?,
        report: JsonObject,
        receipts: Map<String, JsonObject>,
        epoch: Long,
        draft: String?,
        verifiedText: String
    ): Projection {
        if (accepted == null || "final_output_contract" !in accepted) return Projection(null, null, null)
        val output = RequestedFinalOutput.fromJson(accepted["final_output_contract"] as? JsonObject) ?: RequestedFinalOutput("UNRESOLVED")
        if (output.kind == "FREE_FORM") return Projection(null, null, null)
        val originalDigest = draft?.let(GitHubEvidenceBook::digest)
        fun result(text: String?, failure: String?, sources: List<String> = emptyList()): Projection {
            val modelDraft = text != null && output.kind != "EXACT_FIELD" && draft?.trim() == text
            return Projection(
                text,
                buildJsonObject {
                    put("schema", "github.final-output.v1")
                    put("kind", output.kind)
                    put("status", if (failure == null) "SATISFIED" else "UNRESOLVED")
                    put(
                        "owner",
                        if (modelDraft) {
                            "VALIDATED_MODEL_DRAFT"
                        } else if (output.kind == "EXACT_FIELD") {
                            "APPLICATION_RECEIPT_PROJECTION"
                        } else {
                            "VERIFIED_REPORT_FORMAT_VALIDATION"
                        }
                    )
                    put("verified_report_sha256", GitHubEvidenceBook.digest(report.toString()))
                    put("verification_epoch", epoch)
                    originalDigest?.let { put("original_draft_sha256", it) }
                    accepted?.get("request_digest")?.let { put("accepted_request_sha256", it) }
                    accepted?.get("binding")?.let { put("binding", it) }
                    accepted?.get("current_head_sha")?.let { put("source_head_sha", it) }
                    output.field?.let { put("field", it) }
                    put("source_receipt_ids", JsonArray(sources.map(::JsonPrimitive)))
                    failure?.let { put("failure_code", it) }
                },
                failure,
                modelDraft
            )
        }
        if (output.kind == "UNRESOLVED") return result(null, "FINAL_OUTPUT_CONTRACT_UNRESOLVED")
        if (!GitHubAcceptanceWork.verifiedComplete(report)) return result(null, "FINAL_OUTPUT_TASK_UNVERIFIED")
        val binding = accepted?.get("binding") ?: return result(null, "FINAL_OUTPUT_TASK_IDENTITY_MISSING")
        val repository = accepted["repository"] ?: return result(null, "FINAL_OUTPUT_TASK_IDENTITY_MISSING")
        val head = (accepted["current_head_sha"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.matches(Regex("[a-fA-F0-9]{40}")) }
        val current = receipts.filter { (id, receipt) ->
            head != null &&
                receipt["receipt_id"] == JsonPrimitive(id) &&
                receipt["binding"] == binding &&
                receipt["repository"] == repository &&
                receipt["epoch"] == JsonPrimitive(epoch) &&
                receipt["source_head_sha"] == JsonPrimitive(head) &&
                receipt["success"] == JsonPrimitive(true) &&
                receipt["trusted"] == JsonPrimitive(true) &&
                receipt["verification_eligible"] == JsonPrimitive(true)
        }
        if (output.kind != "EXACT_FIELD") {
            val text = draft?.trim()?.takeIf(String::isNotBlank) ?: if (output.kind == "JSON_OBJECT") report.toString() else verifiedText.trim()
            val failure = output.failure(text)
            if (failure != null) return result(null, failure)
            // A shaped draft is deliverable only when its facts are already frozen in the native report
            // or a current receipt. Model prose cannot supply its own verification authority.
            val used = linkedSetOf<String>()
            fun fieldSupported(key: String, value: kotlinx.serialization.json.JsonElement): Boolean {
                val observed = current.mapNotNull { (id, receipt) -> (receipt["result"] as? JsonObject)?.get(key)?.let { id to it } }
                val values = listOfNotNull(report[key]) + observed.map { it.second }
                val supported = values.distinct().singleOrNull() == value
                if (supported) used.addAll(observed.filter { it.second == value }.map { it.first })
                return supported
            }
            val grounded = when (output.kind) {
                "JSON_OBJECT" -> (Json.parseToJsonElement(text) as JsonObject).let { value -> value.isNotEmpty() && value.all { (key, field) -> fieldSupported(key, field) } }
                "MARKDOWN_TABLE" -> {
                    val rows = text.lines().map { it.trim().trim('|').split('|').map(String::trim) }
                    val headers = rows.first()
                    fun cell(key: String, value: String): Boolean {
                        val observed = current.mapNotNull { (id, receipt) -> (receipt["result"] as? JsonObject)?.get(key)?.let { id to it } }
                        val values = listOfNotNull(report[key]) + observed.map { it.second }
                        val selected = values.distinct().singleOrNull()
                        val supported = selected?.let { (it as? JsonPrimitive)?.contentOrNull ?: it.toString() } == value
                        if (supported) used.addAll(observed.filter { it.second == selected }.map { it.first })
                        return supported
                    }
                    if (headers.map { it.lowercase() } == listOf("field", "value")) {
                        rows.drop(2).all { row -> row.size == 2 && cell(row[0], row[1]) }
                    } else {
                        rows.drop(2).all { row -> row.size == headers.size && row.withIndex().all { (index, value) -> cell(headers[index], value) } }
                    }
                }
                "CONSTRAINED_PROSE" -> {
                    fun statements(value: String) = value.split(Regex("(?<=[.!?])\\s+|\\n+")).map { it.trim().replace(Regex("\\s+"), " ") }.filter(String::isNotEmpty)
                    val source = statements(verifiedText).toSet()
                    statements(text).all { it in source }
                }
                else -> false
            }
            return if (grounded) result(text, null, used.sorted()) else result(null, "FINAL_OUTPUT_DRAFT_FACTS_UNVERIFIED")
        }
        if (head == null) return result(null, "FINAL_OUTPUT_SOURCE_REVISION_MISSING")
        val candidates = current.mapNotNull { (id, receipt) ->
            val body = receipt["result"] ?: return@mapNotNull null
            val values = RequestedFinalOutput.publicValues(requireNotNull(output.field), body)
            (id to values).takeIf { values.isNotEmpty() }
        }
        val values = candidates.flatMap { it.second }.distinct()
        return when (values.size) {
            0 -> result(null, "FINAL_OUTPUT_PUBLIC_VALUE_MISSING")
            1 -> result(values.single(), null, candidates.map { it.first }.sorted())
            else -> result(null, "FINAL_OUTPUT_PUBLIC_VALUE_CONFLICT", candidates.map { it.first }.sorted())
        }
    }
}
