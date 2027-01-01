package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject

/**
 * One GitHub issue without the parts that only address the API.
 *
 * GitHub starts an issue with nine API addresses and describes every account with twenty more. A saved issue was
 * read in small pages in that order, so three model rounds went by before the report itself was reached. The
 * report now comes first. Every fact stays, including fields that GitHub adds later.
 */
internal object GitHubIssueRecord {
    private val first = listOf("number", "title", "state", "state_reason", "body")
    private val accounts = setOf("user", "assignee", "closed_by")
    private val accountFields = setOf("id", "login", "type")
    private val dropped = setOf("node_id", "url", "reactions", "performed_via_github_app")

    fun compact(issue: JsonObject): JsonObject = buildJsonObject {
        // An unknown body stays visible as null; other empty fields say nothing.
        first.forEach { key -> issue[key]?.let { put(key, it) } }
        issue.forEach { (key, value) ->
            if (key in first || key in dropped || key.endsWith("_url") && key != "html_url" || value == JsonNull) return@forEach
            put(key, if (key in accounts) account(value) else compactField(key, value))
        }
    }

    private fun compactField(key: String, value: JsonElement): JsonElement = when {
        key == "assignees" && value is JsonArray -> JsonArray(value.map(::account))
        key == "labels" && value is JsonArray -> JsonArray(value.map(::plain))
        key == "milestone" || key == "type" -> plain(value)
        else -> value
    }

    /** Labels, milestones and types keep their names and text. */
    private fun plain(value: JsonElement): JsonElement {
        val record = value as? JsonObject ?: return value
        return buildJsonObject {
            record.forEach { (key, field) ->
                if (key in dropped || key.endsWith("_url") || field == JsonNull) return@forEach
                put(key, if (key == "creator") account(field) else field)
            }
        }
    }

    private fun account(value: JsonElement): JsonElement = (value as? JsonObject)?.let { JsonObject(it.filterKeys(accountFields::contains)) } ?: value
}
