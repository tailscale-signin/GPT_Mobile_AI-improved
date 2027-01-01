package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Select relevant evidence, with explicit omission counts. The full encrypted receipts remain authoritative. */
internal object GitHubVerificationCatalog {
    private val words = Regex("[a-zA-Z_][a-zA-Z0-9_]{2,}")
    private val useful = setOf("full_name", "name", "title", "path", "status", "state", "conclusion", "sha", "base_sha", "head_sha", "commit_sha", "draft", "merged", "number", "count", "total_count", "files_total", "has_more", "complete", "html_url", "default_branch", "head_branch", "user_answer", "cancelled")
    private val required = setOf("base_sha", "head_sha", "commit_sha", "files_total", "total_files", "has_more", "complete", "page", "per_page", "terminal_page", "user_answer", "cancelled")
    private val internal = setOf("node_id", "external_id", "avatar_url", "gravatar_id", "url", "schema", "operation")

    enum class Kind { CI_RUN, CI_JOBS, CI_LOG, SOURCE, INVENTORY, OBSERVATION }

    data class Reservation(val entries: List<JsonObject>, val coverage: JsonArray)

    private val revision = Regex("[a-fA-F0-9]{40}")

    // A small result can retain the operation envelope, while a paged
    // presentation keeps its full, unwrapped source in the evidence book.
    private fun reviewObservation(row: JsonObject): JsonElement? {
        val args = row["arguments"] as? JsonObject ?: return null
        val raw = row["result"] as? JsonObject ?: return null
        if ((row["tool"] as? JsonPrimitive)?.contentOrNull?.githubOperationFamily() != "github_pr" ||
            args["verify_live"] != JsonPrimitive(true) ||
            "view_cursor" in args ||
            "source_observation_receipt_id" in row ||
            row["trusted"] != JsonPrimitive(true) ||
            row["success"] != JsonPrimitive(true) ||
            row["verification_eligible"] != JsonPrimitive(true) ||
            row["immutable"] != JsonPrimitive(false) ||
            row["shared_result"] == JsonPrimitive(true) ||
            row["dispatched"] == JsonPrimitive(false) ||
            ("evidence_origin" in row && row["evidence_origin"] != JsonPrimitive("LIVE")) ||
            raw["observationTruncated"] == JsonPrimitive(true) ||
            raw["replay_compacted"] == JsonPrimitive(true) ||
            raw["page_capacity_exceeded"] == JsonPrimitive(true)
        ) {
            return null
        }
        val result = if (raw["schema"] == JsonPrimitive("github.operation.v1")) {
            if ((raw["operation"] as? JsonPrimitive)?.contentOrNull?.githubOperationFamily() != "github_pr" ||
                raw["local_page_complete"] != JsonPrimitive(true) ||
                "remote_continuations" in raw &&
                raw["remote_continuations"] != JsonArray(emptyList())
            ) {
                return null
            }
            raw["data"] as? JsonObject ?: return null
        } else {
            raw
        }
        if (result["pagination_inconsistent"] == JsonPrimitive(true) || result["observationTruncated"] == JsonPrimitive(true)) return null
        return when (args["action"]) {
            JsonPrimitive("list") -> {
                if (result["complete"] != JsonPrimitive(true) || result["has_more"] != JsonPrimitive(false)) return null
                if ("items" in result && "pull_requests" in result) return null
                val rows = (result["pull_requests"] ?: result["items"]) as? JsonArray ?: return null
                if ("total_count" in result && result["total_count"] != JsonPrimitive(rows.size)) return null
                rows.takeIf { it.isNotEmpty() && it.all { item -> item is JsonObject } }
            }
            JsonPrimitive("context") -> {
                // Only the metadata-only PR read may be retired. A matching
                // head does not supersede independent file or check evidence.
                val pull = result["pull_request"] as? JsonObject ?: return null
                val number = (args["pull_number"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull ?: return null
                if (number <= 0 ||
                    pull["number"] != JsonPrimitive(number) ||
                    args["include_files"] != JsonPrimitive(false) ||
                    args["include_checks"] != JsonPrimitive(false) ||
                    result["files_included"] != JsonPrimitive(false) ||
                    result["checks_included"] != JsonPrimitive(false) ||
                    result["has_more"] == JsonPrimitive(true) ||
                    result["complete"] == JsonPrimitive(false)
                ) {
                    return null
                }
                for (side in listOf("head", "base")) {
                    val sha = (pull[side] as? JsonObject)?.get("sha") as? JsonPrimitive ?: return null
                    if (!sha.isString || !revision.matches(sha.content) || sha != result["${side}_sha"]) return null
                }
                result
            }
            else -> null
        }
    }

    /** Prefer the explicit live refresh during extraction only. Never rewrite a claim or the ledger. */
    fun currentReviewReceipts(receipts: Map<String, JsonObject>, now: Long): Map<String, JsonObject> {
        val superseded = mutableSetOf<String>()
        val scope = listOf("binding", "repository", "epoch", "tool", "arguments", "repository_role")
        val optionalScope = listOf("branch", "workspace_branch", GitHubPolicyReadRecovery.AUTHORITY, GitHubIntegrationRunContext.AUTHORIZATION_IDENTITY)
        val refresh = JsonPrimitive("MUTABLE_OBSERVATION_REFRESH")
        for ((freshId, fresh) in receipts) {
            if (freshId in superseded || fresh["repeat_reason"] != refresh) continue
            val timestamp = (fresh["observed_at_ms"] as? JsonPrimitive)?.longOrNull ?: continue
            if (timestamp <= 0 || timestamp > now || now - timestamp > GitHubEvidencePolicy.MAX_AGE_MS) continue
            val latest = reviewObservation(fresh) ?: continue
            // The book records only the immediate predecessor. A long review can
            // outlive several refreshes. Follow each identical link once, stopping
            // at any change in order, data, authority or observation chronology.
            val pending = ArrayDeque<JsonObject>()
            pending.add(fresh)
            while (pending.isNotEmpty()) {
                val current = pending.removeFirst()
                val currentTime = (current["observed_at_ms"] as? JsonPrimitive)?.longOrNull ?: continue
                for (previous in (current["previous_attempt_ids"] as? JsonArray).orEmpty()) {
                    val id = (previous as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: continue
                    if (id in superseded) continue
                    val old = receipts[id] ?: continue
                    val observed = (old["observed_at_ms"] as? JsonPrimitive)?.longOrNull ?: continue
                    if (observed <= 0 || observed >= currentTime || scope.any { fresh[it] == null || fresh[it] != old[it] }) continue
                    if (optionalScope.any { fresh[it] != old[it] } || latest != reviewObservation(old)) continue
                    superseded += id
                    if (old["repeat_reason"] == refresh) pending.add(old)
                }
            }
        }
        return if (superseded.isEmpty()) receipts else receipts.filterKeys { it !in superseded }
    }

    /** Only invalidate batches that actually cite a replaced receipt. */
    fun citesSuperseded(batch: JsonObject, superseded: Set<String>): Boolean {
        if (superseded.isEmpty()) return false
        fun replaced(row: JsonObject) = (row["receipt_id"] as? JsonPrimitive)?.contentOrNull in superseded
        val staleClaim = (batch["claims"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().any { claim ->
            replaced(claim) || (claim["sources"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().any(::replaced)
        }
        // Validated acceptance groups can cite receipts independently of claims.
        if (staleClaim) return true
        return (batch["acceptance"] as? JsonObject).orEmpty().values.filterIsInstance<JsonObject>().any { groups ->
            groups.values.filterIsInstance<JsonArray>().any { ids ->
                ids.any { (it as? JsonPrimitive)?.contentOrNull in superseded }
            }
        }
    }

    fun claimSelection(requirements: List<String>): String {
        val general = "Map each listed ID in requirement_claims to its exact claim indexes. Use minimal evidence-backed claims or explicit not_measured for gaps within the claim limit."
        if (requirements.none { it.startsWith("Recommendations are clearly labeled", true) }) return general
        return "$general Map the recommendation criterion to a separate kind=recommendation claim with actionable text and exact sources. " +
            "File paths alone cannot satisfy it. Prefer the latest matching observation for current PR facts. " +
            "Keep unrelated not_measured items out of supported findings. Leave unsupported criteria open."
    }

    fun kind(row: JsonObject): Kind {
        (row["evidence_kind"] as? JsonPrimitive)?.contentOrNull?.let { stored -> Kind.entries.firstOrNull { it.name == stored }?.let { return it } }
        val tool = (row["tool"] as? JsonPrimitive)?.contentOrNull.orEmpty().githubOperationFamily()
        val action = ((row["arguments"] as? JsonObject)?.get("action") as? JsonPrimitive)?.contentOrNull
        return when {
            tool == "github_ci" && action in setOf("logs", "failure") -> Kind.CI_LOG
            tool == "github_ci" && action in setOf("jobs", "job") -> Kind.CI_JOBS
            tool == "github_ci" && action in setOf("run", "runs") -> Kind.CI_RUN
            tool == "github_read" -> Kind.SOURCE
            tool == "github_pr" && action in setOf("context", "files", "diff") -> Kind.SOURCE
            tool == "github_context" && action == "changes" -> Kind.SOURCE
            tool == "github_ci" && action == "definitions" -> Kind.SOURCE
            action in setOf("checks", "status", "workflows", "tree", "branches") -> Kind.INVENTORY
            else -> Kind.OBSERVATION
        }
    }

    /** A retained view inherits its native source's type, never a label guessed from quoted text. */
    fun receiptKind(receipt: JsonObject, receipts: Map<String, JsonObject>): Kind {
        var current = receipt
        val visited = hashSetOf<String>()
        repeat(32) {
            val args = current["arguments"] as? JsonObject ?: return Kind.OBSERVATION
            if ("view_cursor" !in args) return kind(JsonObject(current - "evidence_kind"))
            val id = (current["source_observation_receipt_id"] as? JsonPrimitive)?.contentOrNull ?: return Kind.OBSERVATION
            if (!visited.add(id)) return Kind.OBSERVATION
            val source = receipts[id] ?: return Kind.OBSERVATION
            val execution = current["execution"] as? JsonObject ?: return Kind.OBSERVATION
            val sourceHash = execution["saved_view_source_sha256"] ?: return Kind.OBSERVATION
            if (source["trusted"] != JsonPrimitive(true) ||
                source["success"] != JsonPrimitive(true) ||
                source["verification_eligible"] == JsonPrimitive(false) ||
                source["binding"] != current["binding"] ||
                source["repository"] != current["repository"] ||
                source["tool"] != current["tool"] ||
                sourceHash != source["source_result_sha256"] &&
                sourceHash != (source["execution"] as? JsonObject)?.get("saved_view_source_sha256")
            ) {
                return Kind.OBSERVATION
            }
            current = source
        }
        return Kind.OBSERVATION
    }

    /** No unbounded execution envelope is sent to the verifier. The original remains in the book. */
    fun identity(row: JsonObject): JsonObject = JsonObject(
        row.filterKeys { it in setOf("id", "receipt_id", "tool", "arguments", "trusted", "immutable", "observed_at_ms", "source_head_sha", "repository", "branch", "error_code", "success") } +
            ("evidence_kind" to JsonPrimitive(kind(row).name))
    )

    private fun score(path: String, value: JsonElement, terms: Set<String>): Int {
        val key = path.substringAfterLast('/')
        val text = "$path $value".lowercase()
        val diagnostic = (value as? JsonObject)?.get("diagnostic") == JsonPrimitive(true)
        val failure = key == "conclusion" && (value as? JsonPrimitive)?.contentOrNull in setOf("failure", "timed_out", "cancelled", "action_required", "startup_failure")
        return (
            if (diagnostic) {
                192
            } else if (failure) {
                128
            } else if (required(path)) {
                64
            } else if (key in useful) {
                16
            } else {
                0
            }
            ) -
            (if (key in internal) 24 else 0) + terms.count { it in text }.coerceAtMost(16)
    }

    /** Essential slots are selected before optional lexical matches, with an honest slot for every criterion. */
    fun reserve(catalog: JsonArray, requirements: List<String>, review: JsonObject? = null): Reservation {
        val selected = mandatory(catalog, review).associateByTo(linkedMapOf()) { it["receipt_id"] }
        val rows = catalog.filterIsInstance<JsonObject>()
        val coverage = requirements.map { requirement ->
            val focus = requirement.lowercase()
            val kinds = buildSet {
                if (Regex("workflow|attempt|revision|\\bci\\b").containsMatchIn(focus)) add(Kind.CI_RUN)
                if (Regex("job|step|\\bci\\b|failure").containsMatchIn(focus)) add(Kind.CI_JOBS)
                if (Regex("log|hypothes|diagnos|failure|infrastructure").containsMatchIn(focus)) add(Kind.CI_LOG)
                if (Regex("source|code|repair|recommend|correctness|fix").containsMatchIn(focus)) add(Kind.SOURCE)
            }.ifEmpty { setOf(Kind.OBSERVATION) }
            val slots = kinds.map { wanted ->
                val candidates = rows.filter { row ->
                    (wanted == Kind.OBSERVATION || kind(row) == wanted) && row["trusted"] != JsonPrimitive(false) && row["success"] != JsonPrimitive(false)
                }
                val row = select(JsonArray(candidates), requirement).firstOrNull()
                if (row != null) {
                    val id = row["receipt_id"]
                    val facts = (row["facts"] as? JsonObject).orEmpty()
                    // Preserve a failing conclusion together with that same row's identity/name.
                    val essential = facts.entries.take(12).associate { it.toPair() }.toMutableMap()
                    if (wanted == Kind.CI_LOG) {
                        val originalFacts = rows.firstOrNull { it["receipt_id"] == id }?.get("facts") as? JsonObject
                        originalFacts.orEmpty().filterKeys { path ->
                            path.substringAfterLast('/') in setOf("source_sha256", "head_sha", "run_id", "run_attempt", "job_id", "sanitizer_policy", "redaction_complete") &&
                                path.split('/').drop(1).dropLast(1).all { it == "data" }
                        }.forEach { (key, value) -> essential[key] = value }
                    }
                    facts.entries.filter { it.key.substringAfterLast('/') == "conclusion" }.take(3).forEach { conclusion ->
                        val prefix = conclusion.key.substringBeforeLast('/') + "/"
                        facts.filterKeys { it.startsWith(prefix) && it.substringAfterLast('/') in setOf("id", "name", "number", "status") }.forEach { (key, value) -> essential[key] = value }
                    }
                    val compact = JsonObject(row + mapOf("facts" to JsonObject(essential), "omitted_fact_count" to JsonPrimitive(((row["omitted_fact_count"] as? JsonPrimitive)?.content?.toIntOrNull().orZero() + facts.size - essential.size).coerceAtLeast(0))))
                    selected[id] = selected[id]?.let { old ->
                        enrichReserved(old, compact)
                    } ?: compact
                }
                buildJsonObject {
                    put("evidence_kind", wanted.name)
                    put("availability", if (row == null) "UNAVAILABLE_IN_RETAINED_EVIDENCE" else "SELECTED_OBSERVATION_NOT_VERIFIED")
                    row?.get("receipt_id")?.let { put("receipt_id", it) }
                }
            }
            buildJsonObject {
                put("requirement_id", GitHubRequestCompletion.id(requirement))
                put("evidence_slots", JsonArray(slots))
            }
        }
        return Reservation(selected.values.toList(), JsonArray(coverage))
    }

    /**
     * Expand a reserved observation without dropping its mandatory pointers or
     * creating a second receipt entry. Both projections must identify the same
     * retained receipt. Omission counts describe the union, not the last slice.
     */
    fun enrichReserved(reserved: JsonObject, ranked: JsonObject): JsonObject {
        if (reserved["receipt_id"] == null || identity(reserved) != identity(ranked)) return reserved
        val additions = mutableMapOf<String, JsonElement>()
        for ((field, omitted) in listOf("facts" to "omitted_fact_count", "excerpts" to "omitted_excerpt_count")) {
            val before = (reserved[field] as? JsonObject).orEmpty()
            val after = (ranked[field] as? JsonObject).orEmpty()
            // A conflicting value must never replace an existing exact pointer.
            if (before.any { (pointer, value) -> pointer in after && after[pointer] != value }) return reserved
            val merged = before + after
            val beforeTotal = before.size + ((reserved[omitted] as? JsonPrimitive)?.content?.toIntOrNull().orZero()).coerceAtLeast(0)
            val afterTotal = after.size + ((ranked[omitted] as? JsonPrimitive)?.content?.toIntOrNull().orZero()).coerceAtLeast(0)
            additions[field] = JsonObject(merged)
            additions[omitted] = JsonPrimitive((maxOf(beforeTotal, afterTotal) - merged.size).coerceAtLeast(0))
        }
        return JsonObject(reserved + additions)
    }

    private fun Int?.orZero() = this ?: 0

    private fun required(path: String) = path.substringAfterLast('/') in required &&
        path.split('/').drop(1).dropLast(1).all { it in setOf("data", "metadata", "pagination_progress") }

    /** Reserve compact, exact facts before optional excerpts or lexical ranking. */
    fun mandatory(catalog: JsonArray, review: JsonObject?): List<JsonObject> {
        if (review == null) return emptyList()
        val comparisonIds = (review["comparison_receipt_ids"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        val ids = listOfNotNull(
            (review["baseline_decision_receipt_id"] as? JsonPrimitive)?.contentOrNull,
            (review["head_observation_receipt_id"] as? JsonPrimitive)?.contentOrNull,
            comparisonIds.firstOrNull(),
            comparisonIds.lastOrNull()
        ).distinct()
        val byId = catalog.filterIsInstance<JsonObject>().associateBy { (it["receipt_id"] as? JsonPrimitive)?.contentOrNull }
        return ids.mapNotNull { id ->
            val row = byId[id] ?: return@mapNotNull null
            val facts = (row["facts"] as? JsonObject).orEmpty()
            val selected = facts.filterKeys(::required)
            JsonObject(
                identity(row) + mapOf(
                    "facts" to JsonObject(selected),
                    "excerpts" to JsonObject(emptyMap()),
                    "omitted_fact_count" to JsonPrimitive(facts.size - selected.size),
                    "omitted_excerpt_count" to JsonPrimitive((row["excerpts"] as? JsonObject).orEmpty().size)
                )
            )
        }
    }

    fun select(catalog: JsonArray, focus: String): List<JsonObject> {
        val terms = words.findAll(focus.lowercase()).map { it.value }.toSet()
        val excerptLimit = if (GitHubTaskCoverage.matches(focus)) 0 else 2
        // Score each observation once. Sorting comparators must not repeatedly
        // serialize source values or recompute the same lexical matches.
        val ranked = catalog.mapNotNull { it as? JsonObject }.map { receipt ->
            val facts = receipt["facts"] as? JsonObject ?: JsonObject(emptyMap())
            val excerpts = receipt["excerpts"] as? JsonObject ?: JsonObject(emptyMap())
            val scoredFacts = facts.entries.map { it to score(it.key, it.value, terms) }
                .sortedByDescending { it.second }.take(32)
            val selectedFacts = scoredFacts.associate { it.first.toPair() }
            val selectedExcerpts = if (excerptLimit == 0) {
                emptyMap()
            } else {
                excerpts.entries
                    .map { it to score(it.key, it.value, terms) }
                    .sortedByDescending { it.second }.take(excerptLimit).associate { it.first.toPair() }
            }
            JsonObject(
                identity(receipt) + mapOf(
                    "facts" to JsonObject(selectedFacts),
                    "excerpts" to JsonObject(selectedExcerpts),
                    "omitted_fact_count" to JsonPrimitive(facts.size - selectedFacts.size),
                    "omitted_excerpt_count" to JsonPrimitive(excerpts.size - selectedExcerpts.size)
                )
            ) to (scoredFacts.firstOrNull()?.second ?: 0)
        }.sortedWith(
            compareByDescending<Pair<JsonObject, Int>> { it.second }
                .thenByDescending { (it.first["observed_at_ms"] as? JsonPrimitive)?.longOrNull ?: 0L }
        ).map { it.first }
        // Preserve the most relevant representative of each operation, then
        // prioritize distinct pinned resources ahead of repeated ranges.
        val groups = ranked.groupBy { "${it["tool"]}:${(it["arguments"] as? JsonObject)?.get("action")}" }
        val first = groups.values.map { it.first() }
        val remaining = groups.values.flatMap { it.drop(1) }
        fun resource(row: JsonObject): List<JsonElement?>? {
            val args = row["arguments"] as? JsonObject ?: return null
            val selector = listOf("path", "paths", "issue_number", "pull_number", "run_id", "job_id", "workflow_id")
                .firstOrNull { args[it] != null } ?: return null
            return listOf(row["tool"], args["action"], row["repository"], row["source_head_sha"], JsonPrimitive(selector), args[selector])
        }
        val seen = first.mapNotNull(::resource).toMutableSet()
        val distinct = mutableListOf<JsonObject>()
        val repeated = mutableListOf<JsonObject>()
        for (row in remaining) {
            val key = resource(row)
            if (key == null || seen.add(key)) distinct += row else repeated += row
        }
        return first + distinct + repeated
    }
}
