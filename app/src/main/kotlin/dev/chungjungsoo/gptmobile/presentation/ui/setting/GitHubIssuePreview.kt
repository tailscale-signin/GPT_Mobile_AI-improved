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
    val receipt: String
) {
    val priorityLabel: String
        get() = when (priority) {
            0 -> "Critical"
            1 -> "High"
            2 -> "Medium"
            3 -> "Low"
            else -> "Unrated"
        }

    companion object {
        private fun JsonObject.text(field: String) = (get(field) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

        fun read(checkpoint: String, repository: String, receipt: String): List<GitHubIssuePreview> {
            if (checkpoint.length > 256 * 1024 || receipt.isBlank()) return emptyList()
            val root = runCatching { Json.parseToJsonElement(checkpoint) as? JsonObject }.getOrNull() ?: return emptyList()
            val execution = root["execution"] as? JsonObject ?: return emptyList()
            val resource = execution["resource_context"] as? JsonObject ?: return emptyList()
            if (execution.text("schema") != "github.dispatch.v1" ||
                execution.text("phase") != "OBSERVED" ||
                execution["parent_result_successful"] != JsonPrimitive(true) ||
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
                GitHubIssuePreview(number, title, GitHubIssueIntelligence.rank(row), state == "closed", detail != null, updated, receipt)
            }
        }

        fun latest(rows: List<GitHubIssuePreview>): List<GitHubIssuePreview> = rows.groupBy { it.number }.values.map { observations ->
            observations.maxWith(compareBy(GitHubIssuePreview::updated, GitHubIssuePreview::inspected))
        }.sortedWith(compareBy({ it.closed }, { it.priority ?: Int.MAX_VALUE }, { it.number }))
    }
}
