package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.ReplayJsonBytes
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

internal object GitHubEngineeringMemoryPolicy {
    fun scope(connection: String, revision: Long, profile: String, repository: String, branch: String, permission: String = "") = "github:" + GitHubEvidenceBook.digest(JsonArray(listOf(connection, revision.toString(), profile, repository.lowercase(java.util.Locale.ROOT), branch, permission).map(::JsonPrimitive)).toString())
    fun terms(text: String) = text.lowercase().split(Regex("[^\\p{L}\\p{N}_]+")).filter { it.length >= 3 }.toSet()
    fun checkpoint(verdict: JsonObject): JsonObject? {
        if (verdict["schema"] != JsonPrimitive("github.verification.v1") || (verdict["task"] as? JsonPrimitive)?.content.isNullOrBlank()) return null
        return buildJsonObject {
            put("task", verdict["task"] ?: JsonPrimitive(""))
            put("task_outcome", verdict["task_outcome"] ?: JsonPrimitive("PARTIAL"))
            put("operation_coverage", verdict["operation_coverage"] ?: JsonArray(emptyList()))
            verdict["test_checklist"]?.let { put("test_checklist", it) }
            verdict["requirements"]?.let { put("requirements", it) }
            verdict["remaining_requirements"]?.let { put("remaining_requirements", it) }
            val findings = boundedFindings((verdict["claims"] as? JsonArray).orEmpty())
            if (findings.isNotEmpty()) put("retained_findings", JsonArray(findings))
            listOf("recovery_action", "retryable_without_new_input", "approval_state", "stop_code").forEach { key -> verdict[key]?.let { put(key, it) } }
            (verdict["remaining_requirements"] as? JsonArray)?.filterIsInstance<JsonObject>()?.firstOrNull()?.let { requirement ->
                put("next_requirement", JsonObject(requirement.filterKeys { it in setOf("id", "requirement_id", "requirement", "status", "blocker", "reason", "acceptance") }))
            }
            put("completion_verified", false)
            put("evidence_scope", "HISTORICAL_ORIENTATION_NOT_CURRENT_PROOF")
            put("next_action", "Follow the recorded recovery action and next unresolved requirement, preserving completed groups and their receipt references. Refresh only mutable or missing evidence. Source reads are not test execution; do not repeat a completed mutation or treat this checkpoint as authority.")
        }
    }

    /** The canonical checkpoint remains in protected storage. Resume with whole fields and visible omissions. */
    fun resumeBrief(checkpoint: JsonObject): JsonObject = buildJsonObject {
        val remaining = checkpoint["remaining_requirements"] as? JsonArray
        remaining?.let { put("remaining_count", it.size) }
        val next = checkpoint["next_requirement"] as? JsonObject ?: remaining?.firstOrNull() as? JsonObject
        next?.let {
            put(
                "next_requirement",
                buildJsonObject {
                    for (key in listOf("id", "requirement_id", "requirement", "status", "reason", "blocker", "acceptance")) {
                        val value = (next[key] as? JsonPrimitive)?.contentOrNull ?: continue
                        if (value.length <= 280) {
                            put(key, value)
                        } else {
                            put("${key}_excerpt", value.take(280))
                            put("${key}_excerpt_complete", false)
                        }
                    }
                }
            )
        }
        listOf("task_outcome", "recovery_action", "retryable_without_new_input", "approval_state", "stop_code").forEach { key ->
            val value = checkpoint[key] as? JsonPrimitive
            if (value != null && value.content.length <= 96) put(key, value)
        }
        put("completion_verified", false)
    }

    /** Model-facing orientation only; durable receipts and approval/ownership fences remain authoritative. */
    fun workingBrief(task: String, context: GitHubConversationContext?, receipts: Map<String, JsonObject>): String =
        workingBrief(task, context, receipts, emptySet())

    fun workingBrief(task: String, context: GitHubConversationContext?, receipts: Map<String, JsonObject>, linked: Set<String>): String {
        val comparison = GitHubReviewComparison.plan(task, emptyList(), receipts, acquireSource = false)?.checkpoint
        val selected = buildJsonObject {
            context?.let {
                put("repository", "${it.owner}/${it.repo}")
                put("selected_ref", it.ref)
                put("recorded_head_sha", it.commitSha)
            }
            // The selected branch can differ from both endpoints of an incident review.
            // Keep the native comparison even when every optional observation is evicted.
            if (comparison != null && (context == null || comparison["repository"] == JsonPrimitive("${context.owner}/${context.repo}"))) {
                put("review", reviewScope(comparison))
            }
        }
        val relevance = GitHubEvidenceRelevance(task)
        val recent = receipts.entries.toList().asReversed()
        val ordered = recent.filter { it.key in linked } + recent.filterNot { it.key in linked }
        val seen = hashSetOf<List<JsonElement?>>()
        val eligible = ordered.filter { (_, receipt) ->
            receipt["trusted"] == JsonPrimitive(true) &&
                receipt["success"] == JsonPrimitive(true) &&
                receipt["verification_eligible"] != JsonPrimitive(false) &&
                (receipt["semantic_summary"] as? JsonObject)?.get("schema") == JsonPrimitive("github.semantic-summary.v1")
        }.filter { (id, receipt) ->
            // Scope duplicate summaries to the accepted binding, observation epoch
            // and complete selector identity. Explicit proof links retain their IDs.
            val summary = receipt["semantic_summary"] as JsonObject
            val key = listOf(
                receipt["binding"],
                receipt["repository"],
                receipt["repository_role"],
                receipt["source_head_sha"],
                receipt["epoch"],
                receipt["arguments"],
                summary["operation"],
                summary["action"],
                summary["source_result_sha256"] ?: JsonPrimitive(id)
            )
            val distinct = seen.add(key)
            id in linked || distinct
        }.map { entry ->
            val summary = entry.value["semantic_summary"] as JsonObject
            val score = relevance.score(entry.value["arguments"] as? JsonObject, summary)
            val evidenceType = when {
                "resource_observations" in summary -> 3
                "source_excerpts" in summary || "search_observations" in summary || "path_observations" in summary || "branch_observations" in summary -> 2
                "check_counts" in summary -> 1
                else -> 0
            }
            entry to (score * 4 + evidenceType)
        }.sortedWith(
            compareByDescending<Pair<Map.Entry<String, JsonObject>, Int>> { it.first.key in linked }
                .thenByDescending { it.second }
        ).map { it.first }
        // Project only the small candidate slice, not every archived summary.
        val candidates = eligible.take(32).map { (id, receipt) ->
            buildJsonObject {
                put("receipt_id", id)
                listOf("repository", "branch", "repository_role", "source_head_sha", "epoch", "observed_at_ms", "immutable").forEach { key -> receipt[key]?.let { put(key, it) } }
                put("observations", GitHubSemanticSummary.bounded(receipt["semantic_summary"] as JsonObject, 1400))
            }
        }
        val base = buildJsonObject {
            put("schema", "github.working-brief.v1")
            put("goal_excerpt", task.take(800))
            put("goal_excerpt_complete", task.length <= 800)
            put("selection", selected)
            put("scope", "Retained observations, not current proof or authorization. The full original request remains the task. Follow exact pending tool pairs and recorded recovery decisions; retrieve an original receipt only for missing detail, and never replay a completed mutation.")
        }
        val retained = mutableListOf<JsonObject>()
        for (candidate in candidates) {
            if (retained.size >= 8) break
            val next = JsonObject(base + ("findings" to JsonArray(retained + candidate)))
            if (next.toString().length <= 5800) retained += candidate
        }
        return JsonObject(base + mapOf("findings" to JsonArray(retained), "omitted_observations" to JsonPrimitive(eligible.size - retained.size))).toString()
    }

    private fun reviewScope(checkpoint: JsonObject) = buildJsonObject {
        val fields = listOf(
            "state", "comparison_policy", "comparison_scope", "pull_number", "base_sha", "head_sha", "pr_base_sha",
            "comparison_verified", "source_review_verified", "whole_pr_inventory_verified", "whole_pr_review_verified",
            "head_observation_receipt_id", "comparison_receipt_count"
        )
        for (key in fields) (checkpoint[key] as? JsonPrimitive)?.takeIf { it.content.length <= 96 }?.let { put(key, it) }
        val ids = (checkpoint["comparison_receipt_ids"] as? JsonArray).orEmpty().filterIsInstance<JsonPrimitive>()
        put("comparison_receipt_sample", JsonArray(ids.filter { it.isString && it.content.length in 1..96 }.take(3)))
        val counts = setOf("pages_complete", "changed_files_observed", "changed_file_metadata_presented", "changed_files_with_source_observation", "changed_files_without_source_observation")
        (checkpoint["comparison_coverage"] as? JsonObject)?.let { coverage ->
            put("coverage", JsonObject(coverage.filter { (key, value) -> key in counts && value is JsonPrimitive && !value.isString }))
        }
    }

    /** The highest-ranked finding is mandatory; a caller must replan or refuse if it cannot fit. */
    fun fitWorkingBrief(brief: String, fits: (String) -> Boolean): String {
        if (brief.isBlank() || fits(brief)) return brief
        val data = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(brief) as? JsonObject }.getOrNull() ?: return brief
        if (data["schema"] != JsonPrimitive("github.working-brief.v1")) return brief
        val findings = data["findings"] as? JsonArray ?: return brief
        val omitted = (data["omitted_observations"] as? JsonPrimitive)?.content?.toIntOrNull() ?: return brief
        for (keep in findings.size - 1 downTo 1) {
            val smaller = JsonObject(data + mapOf("findings" to JsonArray(findings.take(keep)), "omitted_observations" to JsonPrimitive(omitted + findings.size - keep))).toString()
            if (fits(smaller)) return smaller
        }
        return minimumWorkingBrief(brief)
    }

    /** Avoid spending a small context on a duplicated goal and explanatory boilerplate. */
    fun minimumWorkingBrief(brief: String): String {
        if (brief.isBlank()) return brief
        val data = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(brief) as? JsonObject }.getOrNull() ?: return brief
        if (data["schema"] != JsonPrimitive("github.working-brief.v1")) return brief
        val findings = data["findings"] as? JsonArray ?: return brief
        val omitted = (data["omitted_observations"] as? JsonPrimitive)?.content?.toIntOrNull() ?: return brief
        return buildJsonObject {
            put("schema", "github.working-brief.v1")
            data["selection"]?.let { put("selection", it) }
            put("scope", "Historical observations, not current proof or authorization.")
            put("findings", JsonArray(findings.take(1)))
            put("omitted_observations", omitted + (findings.size - 1).coerceAtLeast(0))
        }.toString()
    }

    private fun boundedFindings(claims: List<JsonElement>): List<JsonObject> {
        val retained = mutableListOf<JsonObject>()
        val seen = mutableSetOf<List<JsonElement?>>()
        // Account for the array brackets and separators before admitting whole findings.
        // Never stringify an oversized nested observation just to discover it cannot fit.
        var bytes = 2L
        for (element in claims) {
            val claim = element as? JsonObject ?: continue
            if (claim["status"] !in setOf(JsonPrimitive("VERIFIED"), JsonPrimitive("HISTORICAL")) || claim["kind"] !in setOf(JsonPrimitive("fact"), JsonPrimitive("excerpt"))) continue
            if ((claim["receipt_id"] as? JsonPrimitive)?.contentOrNull.isNullOrBlank()) continue
            val item = buildJsonObject {
                listOf("kind", "status", "receipt_id", "pointer", "observed_at_ms", "resource_type", "field_type").forEach { field -> claim[field]?.let { put(field, it) } }
                val observed = claim["observed"] as? JsonPrimitive
                if (observed != null && observed.isString && observed.content.length > 480) {
                    put("observed_excerpt", observed.content.take(480))
                    put("excerpt_complete", false)
                } else {
                    claim["observed"]?.let { put("observed", it) }
                }
            }
            val separator = if (retained.isEmpty()) 0 else 1
            val available = (6000L - bytes - separator).coerceAtLeast(0).toInt()
            val itemBytes = ReplayJsonBytes.countUpTo(item, available)
            if (itemBytes > available) continue
            // Only hash and retain keys for candidates that fit. Omitted nested
            // values cannot grow a separate deduplication index.
            val key = listOf(claim["receipt_id"], claim["pointer"], claim["observed"])
            if (!seen.add(key)) continue
            retained += item
            bytes += separator + itemBytes
            if (retained.size >= 12) break
        }
        return retained
    }

    fun requirements(task: String): JsonArray {
        val lines = GitHubRequestCompletion.requirements(task)
        // A long task remains one exact requirement; it is never silently truncated to the first N bullets.
        val items = if (lines.size in 1..64) lines else listOf(task)
        return JsonArray(
            items.map { value ->
                buildJsonObject {
                    put("id", GitHubEvidenceBook.digest(value).take(24))
                    put("requirement", value)
                    put("status", "PLANNED")
                    put("acceptance", "Not available / Not measured until bound to explicit changed-path and test evidence")
                }
            }
        )
    }
}
