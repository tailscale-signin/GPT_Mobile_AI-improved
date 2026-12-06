package dev.chungjungsoo.gptmobile.data.github

import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * A bounded, task-bound projection of existing durable evidence, not a second
 * source store or a new acceptance evaluator. Links never authorize execution.
 */
internal object GitHubRepositoryKnowledge {
    private const val MAX_RECEIPTS = 12
    private const val MAX_CRITERION_LINKS = 16
    private val sha = Regex("[a-fA-F0-9]{40}")
    private val digestPattern = Regex("[a-f0-9]{64}")
    private val receiptPattern = Regex("ev_[a-f0-9]{24}")

    private enum class Kind { REPOSITORY, COMMIT, TOOL_RECEIPT, PATH, SOURCE_RANGE, CRITERION }
    private enum class Relation { CONTAINS_COMMIT, OBSERVED_AT, CONTAINS_PATH, PROVIDES_RANGE, RANGE_OF, LINKED_CRITERION }
    private enum class Evidence { RETAINED_IDENTITY, RETAINED_OBSERVATION, PINNED_SOURCE, LEDGER_LINK }
    private enum class Eligibility { ELIGIBLE_FOR_REVIEW, EXCLUDED, FAILED_OBSERVATION, RECONCILIATION_REQUIRED }

    private data class Scope(val repository: String, val revision: String, val binding: String) {
        val identity = GitHubEvidenceBook.digest(JsonArray(listOf(repository, revision, binding).map(::JsonPrimitive)).toString())
        val repositoryIdentity = GitHubEvidenceBook.digest(repository)
    }

    private data class Observation(val id: String, val receipt: JsonObject, val scope: Scope, val resultHash: String)

    private fun observation(id: String, receipt: JsonObject): Observation? {
        if (!receiptPattern.matches(id) || receipt["receipt_id"] != JsonPrimitive(id) || receipt["trusted"] != JsonPrimitive(true)) return null
        val repository = receipt.string("repository").lowercase(Locale.ROOT)
        val revision = receipt.string("source_head_sha").lowercase(Locale.ROOT)
        val binding = receipt.string("binding")
        val resultHash = receipt.string("source_result_sha256").ifBlank { receipt.string("result_sha256") }
        if (!repository.matches(Regex("[a-z0-9_.-]+/[a-z0-9_.-]+")) || !sha.matches(revision) || binding.isBlank() || !digestPattern.matches(resultHash)) return null
        return Observation(id, receipt, Scope(repository, revision, binding), resultHash)
    }

    fun snapshot(ledger: JsonObject, receipts: Map<String, JsonObject>): JsonObject {
        val eligible = receipts.mapNotNull { (id, receipt) -> observation(id, receipt) }
        val criteria = ((ledger["requirements"] as? JsonArray).orEmpty() + (ledger["capabilities"] as? JsonArray).orEmpty())
            .filterIsInstance<JsonObject>()
            .filter { it.string("id").isNotBlank() && it.string("kind") in setOf("REQUIREMENT", "CAPABILITY") }
        val priorities = mutableMapOf<String, Int>()
        for (row in criteria) {
            val priority = if (row["required"] == JsonPrimitive(true)) 2 else 1
            for (reference in (row["receipt_ids"] as? JsonArray).orEmpty().filterIsInstance<JsonPrimitive>()) {
                if (reference.isString && receiptPattern.matches(reference.content)) {
                    priorities[reference.content] = maxOf(priority, priorities[reference.content] ?: 0)
                }
            }
        }
        // First preserve coverage of distinct required criteria, so a noisy
        // criterion cannot consume the entire bounded projection. This is
        // observation coverage only; it does not change acceptance eligibility.
        val ranked = eligible.asReversed().sortedByDescending { priorities[it.id] ?: 0 }
        val selectedIds = linkedSetOf<String>()
        val required = criteria.filter { it["required"] == JsonPrimitive(true) }
            .sortedByDescending { it.string("kind") == "REQUIREMENT" }
        for (row in required) {
            if (selectedIds.size >= MAX_RECEIPTS) break
            val references = (row["receipt_ids"] as? JsonArray).orEmpty().filterIsInstance<JsonPrimitive>()
                .filter { it.isString && receiptPattern.matches(it.content) }
                .map { it.content }.toSet()
            if (references.any { it in selectedIds }) continue
            ranked.firstOrNull { it.id in references }?.let { selectedIds.add(it.id) }
        }
        for (observation in ranked) {
            if (selectedIds.size >= MAX_RECEIPTS) break
            selectedIds.add(observation.id)
        }
        val selected = eligible.filter { it.id in selectedIds }
        val nodes = linkedMapOf<String, JsonObject>()
        val edges = linkedMapOf<String, JsonObject>()
        fun node(scope: Scope, kind: Kind, key: String, evidence: Evidence, details: JsonObject = JsonObject(emptyMap())): String {
            val id = GitHubEvidenceBook.digest("${scope.identity}|${kind.name}|$key")
            nodes.putIfAbsent(
                id,
                buildJsonObject {
                    put("id", id)
                    put("kind", kind.name)
                    put("scope", scope.identity)
                    put("revision", scope.revision)
                    put("evidence", evidence.name)
                    details.forEach { (name, value) -> put(name, value) }
                }
            )
            return id
        }
        fun link(scope: Scope, from: String, to: String, relation: Relation, evidence: Evidence) {
            val id = GitHubEvidenceBook.digest("${scope.identity}|$from|$to|${relation.name}")
            edges.putIfAbsent(
                id,
                buildJsonObject {
                    put("source", from)
                    put("target", to)
                    put("relation", relation.name)
                    put("scope", scope.identity)
                    put("revision", scope.revision)
                    put("evidence", evidence.name)
                    put("mutation_authority", false)
                }
            )
        }

        val receiptNodes = linkedMapOf<String, Pair<Scope, String>>()
        for (observation in selected) {
            val scope = observation.scope
            val receipt = observation.receipt
            val eligibility = when {
                receipt["verification_eligible"] == JsonPrimitive(false) -> Eligibility.EXCLUDED
                (receipt["execution"] as? JsonObject)?.get("requires_reconciliation") == JsonPrimitive(true) -> Eligibility.RECONCILIATION_REQUIRED
                receipt["success"] != JsonPrimitive(true) -> Eligibility.FAILED_OBSERVATION
                else -> Eligibility.ELIGIBLE_FOR_REVIEW
            }
            val repository = node(scope, Kind.REPOSITORY, scope.repositoryIdentity, Evidence.RETAINED_IDENTITY, buildJsonObject { put("repository_sha256", scope.repositoryIdentity) })
            val commit = node(scope, Kind.COMMIT, scope.revision, Evidence.RETAINED_IDENTITY)
            link(scope, repository, commit, Relation.CONTAINS_COMMIT, Evidence.RETAINED_OBSERVATION)
            val receiptNode = node(
                scope,
                Kind.TOOL_RECEIPT,
                observation.id,
                Evidence.RETAINED_OBSERVATION,
                buildJsonObject {
                    put("receipt_id", observation.id)
                    put("result_sha256", observation.resultHash)
                    put("eligibility", eligibility.name)
                    put("immutable_read", receipt["immutable"] == JsonPrimitive(true))
                    (receipt["observed_at_ms"] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 }?.let { put("observed_at_ms", it) }
                }
            )
            receiptNodes[observation.id] = scope to receiptNode
            link(scope, receiptNode, commit, Relation.OBSERVED_AT, Evidence.RETAINED_OBSERVATION)
            if (eligibility != Eligibility.ELIGIBLE_FOR_REVIEW || receipt.string("tool").githubOperationFamily() != "github_read") continue
            // Only a retained, exact source excerpt may create a source range.
            // One range per receipt keeps checkpoint size independent of file size.
            val excerpt = GitHubEvidenceExcerpts.collect(receipt).entries.firstOrNull { (pointer, row) ->
                row.string("revision").equals(scope.revision, true) &&
                    row["truncated"] != JsonPrimitive(true) &&
                    digestPattern.matches(row.string("source_row_sha256")) &&
                    (row["source_offset_utf16"] as? JsonPrimitive)?.longOrNull?.let { it >= 0 } == true &&
                    GitHubEvidenceExcerpts.pinnedSource(receipt, pointer)
            }?.value ?: continue
            val path = excerpt.string("resource").takeIf(String::isNotBlank) ?: continue
            val start = (excerpt["start_line"] as? JsonPrimitive)?.intOrNull ?: continue
            val end = (excerpt["end_line"] as? JsonPrimitive)?.intOrNull ?: continue
            if (start <= 0 || end < start) continue
            val pathHash = GitHubEvidenceBook.digest(path)
            val rangeHash = GitHubEvidenceBook.digest(excerpt.string("value"))
            val pathNode = node(scope, Kind.PATH, pathHash, Evidence.PINNED_SOURCE, buildJsonObject { put("path_sha256", pathHash) })
            val rangeNode = node(
                scope,
                Kind.SOURCE_RANGE,
                "$pathHash|$start|$end|$rangeHash",
                Evidence.PINNED_SOURCE,
                buildJsonObject {
                    put("start_line", start)
                    put("end_line", end)
                    put("content_sha256", rangeHash)
                    put("source_row_sha256", excerpt.string("source_row_sha256"))
                }
            )
            link(scope, commit, pathNode, Relation.CONTAINS_PATH, Evidence.PINNED_SOURCE)
            link(scope, receiptNode, rangeNode, Relation.PROVIDES_RANGE, Evidence.PINNED_SOURCE)
            link(scope, rangeNode, pathNode, Relation.RANGE_OF, Evidence.PINNED_SOURCE)
        }
        var criterionLinks = 0
        var omittedLinks = 0
        for (row in criteria.sortedByDescending { it["required"] == JsonPrimitive(true) }) {
            val key = row.string("id").takeIf(String::isNotBlank) ?: continue
            val kind = row.string("kind").takeIf { it in setOf("REQUIREMENT", "CAPABILITY") } ?: continue
            for (reference in (row["receipt_ids"] as? JsonArray).orEmpty().filterIsInstance<JsonPrimitive>().distinct()) {
                val target = receiptNodes[reference.content] ?: continue
                if (criterionLinks >= MAX_CRITERION_LINKS) {
                    omittedLinks++
                    continue
                }
                val (scope, receiptNode) = target
                val criterion = node(
                    scope,
                    Kind.CRITERION,
                    "$kind|$key",
                    Evidence.LEDGER_LINK,
                    buildJsonObject {
                        put("criterion_sha256", GitHubEvidenceBook.digest(key))
                        put("criterion_kind", kind)
                    }
                )
                // A link only says the criterion references the receipt.
                // It is deliberately not a VERIFIED_BY edge.
                link(scope, criterion, receiptNode, Relation.LINKED_CRITERION, Evidence.LEDGER_LINK)
                criterionLinks++
            }
        }
        return buildJsonObject {
            put("schema", "github.repository-knowledge.v1")
            put("projection_only", true)
            put("current_revision_verified", false)
            put("acceptance_authority", false)
            put("total_receipts", receipts.size)
            put("scope_bound_receipts", eligible.size)
            put("retained_receipts", selected.size)
            put("scope_unavailable_receipts", receipts.size - eligible.size)
            put("truncated", eligible.size > selected.size || omittedLinks > 0)
            put("selection_policy", "REQUIRED_CRITERION_COVERAGE_THEN_LINKED_THEN_RECENT")
            put("source_range_limit_per_receipt", 1)
            put("nodes", JsonArray(nodes.values.toList()))
            put("edges", JsonArray(edges.values.toList()))
        }
    }

    private fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
}
