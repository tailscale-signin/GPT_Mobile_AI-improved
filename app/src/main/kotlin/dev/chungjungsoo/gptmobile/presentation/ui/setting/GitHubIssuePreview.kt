package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.github.GitHubIssueIntelligence
import java.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** A bounded, read-only projection of the current turn. No issue body or suggested action is rendered. */
internal data class GitHubIssuePreview(
    val number: Int,
    val title: String,
    val priority: Int?,
    val closed: Boolean,
    val inspected: Boolean,
    val updated: Instant,
    val receipt: String,
    val repair: Repair? = null
) {
    val priorityLabel: String
        get() = when (priority) {
            0 -> "Critical"
            1 -> "High"
            2 -> "Medium"
            3 -> "Low"
            else -> "Unrated"
        }

    data class Repair(val revision: String, val testsPassed: Boolean) {
        fun summary(head: String): String {
            val commit = revision.take(12)
            val status = if (testsPassed) "Tests passed" else "Tests unverified"
            return if (revision.equals(head, true)) {
                "Change committed · $commit · $status"
            } else {
                "Recorded change · $commit · $status on that commit"
            }
        }
    }

    companion object {
        private val sha = Regex("[a-fA-F0-9]{40}")

        /** Consume the app's protected acceptance ledger for this run, never verification claims in tool output. */
        fun repairs(report: JsonObject?, repository: String): Map<Int, Repair> {
            if (report?.get("evidence_retention_complete") != JsonPrimitive(true)) return emptyMap()
            val ledger = report["acceptance_ledger"] as? JsonObject ?: return emptyMap()
            val rows = ledger["requirements"] as? JsonArray ?: return emptyMap()
            val grouped = rows.filterIsInstance<JsonObject>().groupBy { it["issue_number"] }
            return buildMap {
                for ((number, items) in grouped) {
                    val issue = (number as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it > 0 } ?: continue
                    val row = items.singleOrNull() ?: continue
                    if (row["required"] != JsonPrimitive(true) || row.text("evaluation_state") == "INVALIDATED") continue
                    val repair = row["repair_verification"] as? JsonObject ?: continue
                    val resolution = row["issue_resolution"] as? JsonObject ?: continue
                    if (repair.text("schema") != "github.repair-verification-ledger.v1" ||
                        resolution.text("schema") != "github.issue-resolution.v1" ||
                        resolution.text("basis") != "REVALIDATED_ISSUE_PHASES_AND_LINKED_RECEIPTS" ||
                        listOf(repair, resolution).any { it["issue_number"] != number || !repository.equals(it.text("repository"), true) } ||
                        repair.text("source_change") != "PASS"
                    ) {
                        continue
                    }
                    val revision = ((repair["fix_revisions"] as? JsonArray)?.singleOrNull() as? JsonPrimitive)
                        ?.takeIf { it.isString && sha.matches(it.content) }?.content ?: continue
                    val recorded = ((row["issue_revisions"] as? JsonArray)?.singleOrNull() as? JsonPrimitive)?.content
                    if (!revision.equals(recorded, true)) continue
                    val ids = (row["receipt_ids"] as? JsonArray)?.toSet() ?: continue
                    val commits = resolution["published_commits"] as? JsonArray ?: continue
                    fun linked(value: Any?) = value is JsonPrimitive && value.isString && value.content.isNotBlank() && value in ids
                    if (commits.none { it is JsonObject && revision.equals(it.text("commit_sha"), true) && linked(it["receipt_id"]) }) continue
                    val tests = resolution["verified_test_receipts"] as? JsonArray
                    val passed = repair.text("exact_revision_tests") == "PASS" && !tests.isNullOrEmpty() && tests.all(::linked)
                    put(issue, Repair(revision, passed))
                }
            }
        }

        private fun JsonObject.text(field: String) = (get(field) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

        fun read(checkpoint: String, repository: String, receipt: String, repairs: Map<Int, Repair> = emptyMap()): List<GitHubIssuePreview> {
            if (checkpoint.length > 256 * 1024 || receipt.isBlank()) return emptyList()
            val root = runCatching { Json.parseToJsonElement(checkpoint) as? JsonObject }.getOrNull() ?: return emptyList()
            val execution = root["execution"] as? JsonObject ?: return emptyList()
            val resource = execution["resource_context"] as? JsonObject ?: return emptyList()
            if (execution.text("schema") != "github.dispatch.v1" ||
                execution.text("phase") != "OBSERVED" ||
                execution["parent_result_successful"] != JsonPrimitive(true) ||
                execution["requires_reconciliation"] == JsonPrimitive(true) ||
                !"${resource.text("owner") ?: return emptyList()}/${resource.text("repo") ?: return emptyList()}".equals(repository, true)
            ) {
                return emptyList()
            }
            val payload = root.text("payload") ?: return emptyList()
            val raw = runCatching { Json.parseToJsonElement(payload) as? JsonObject }.getOrNull() ?: return emptyList()
            val data = (raw["data"] as? JsonObject) ?: raw
            val detail = data["issue"] as? JsonObject
            val rows = when {
                detail != null -> listOf(detail)
                data.text("resource_type") == "issue" -> (data["items"] as? JsonArray).orEmpty().take(100).filterIsInstance<JsonObject>()
                else -> return emptyList()
            }
            return rows.mapNotNull { row ->
                if ("pull_request" in row || row.text("resource_type") == "pull_request") return@mapNotNull null
                val number = (row["number"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it > 0 } ?: return@mapNotNull null
                if (detail != null && resource["issue_number"] != JsonPrimitive(number)) return@mapNotNull null
                val time = row.text("updated_at") ?: return@mapNotNull null
                val updated = runCatching { Instant.parse(time) }.getOrNull() ?: return@mapNotNull null
                val state = row.text("state")?.takeIf { it == "open" || it == "closed" } ?: return@mapNotNull null
                val title = row.text("title")?.take(180)?.replace(Regex("[\\p{Cc}\\p{Cf}]"), " ")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                GitHubIssuePreview(number, title, GitHubIssueIntelligence.rank(row), state == "closed", detail != null, updated, receipt, repairs[number])
            }
        }

        fun latest(rows: List<GitHubIssuePreview>): List<GitHubIssuePreview> = rows.groupBy { it.number }.values.map { observations ->
            observations.maxWith(compareBy(GitHubIssuePreview::updated, GitHubIssuePreview::inspected))
        }.sortedWith(compareBy({ it.closed }, { it.priority ?: Int.MAX_VALUE }, { it.number }))
    }
}
