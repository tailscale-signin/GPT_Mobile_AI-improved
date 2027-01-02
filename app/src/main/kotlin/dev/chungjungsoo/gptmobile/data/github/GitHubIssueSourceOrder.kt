package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Scheduling only. The native reader still validates each recipe and its original receipt. */
internal object GitHubIssueSourceOrder {
    /**
     * Give every complete issue its first distinct signal before returning to
     * secondary errors in a batch. Equal codes share a lookup, never a verdict.
     * The accepted cohort and diagnostic parser bound the input (256 × 13).
     */
    fun interleave(issues: List<List<String>>): Set<String> {
        val queues = issues.map { it.distinct() }
        return buildSet {
            repeat(queues.maxOfOrNull { it.size } ?: 0) { round ->
                for (signals in queues) signals.getOrNull(round)?.let { add(it) }
            }
        }
    }

    /**
     * Give untouched signals their first lookup before spending the remaining
     * calls paging through an empty search. Break ties in original case order.
     * A pending hit is handled by the caller before any of these lookups.
     */
    fun lookups(codes: Set<String>, attempts: Map<String, Map<String, JsonObject>>, allowPaging: Boolean): List<String> {
        if (!allowPaging) return codes.filterNot(attempts::containsKey)
        if (attempts.isEmpty()) return codes.toList()
        return codes.sortedBy { attempts[it]?.size ?: 0 }
    }

    /**
     * An unrelated branch's literal search cannot spend this branch's allowance.
     * Uncertain or malformed identity stays in the retry history. It cannot
     * supply read authority. The caller checks all unresolved effects first.
     */
    fun appliesToRevision(row: JsonObject, head: String): Boolean {
        val args = row["arguments"] as? JsonObject ?: return true
        val requested = (args["commit_sha"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return true
        if (!revision.matches(requested) || requested.equals(head, ignoreCase = true)) return true
        return row["source_head_sha"] != JsonPrimitive(requested) ||
            row["trusted"] != JsonPrimitive(true) ||
            row["success"] != JsonPrimitive(true) ||
            row["verification_eligible"] == JsonPrimitive(false) ||
            row["remote_mutation"] == JsonPrimitive(true) ||
            row["requires_reconciliation"] == JsonPrimitive(true)
    }

    private val revision = Regex("[a-fA-F0-9]{40}")
}
