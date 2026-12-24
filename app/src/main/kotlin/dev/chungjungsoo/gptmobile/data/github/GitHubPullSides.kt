package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The two sides of a pull request.
 *
 * GitHub repeats the complete repository, with about fifty URL templates, and the complete account on
 * each side. Together they are larger than the review and merge state that the read was made for. The
 * retained fields identify the side: its revision, its branch, the repository it lives in and its owner.
 */
internal object GitHubPullSides {
    private val sideFields = setOf("label", "ref", "sha")
    private val repositoryFields = setOf("id", "name", "full_name", "private", "fork", "archived", "default_branch", "html_url")
    private val accountFields = setOf("id", "login", "type")

    fun compact(pull: JsonObject): JsonObject = JsonObject(
        pull.mapValues { (key, value) -> if (key == "head" || key == "base") side(value) else value }
    )

    private fun side(value: JsonElement): JsonElement {
        val side = value as? JsonObject ?: return value
        return buildJsonObject {
            side.filterKeys(sideFields::contains).forEach { (key, field) -> put(key, field) }
            (side["repo"] as? JsonObject)?.let { repository ->
                put(
                    "repo",
                    JsonObject(
                        repository.filterKeys(repositoryFields::contains) + listOfNotNull((repository["owner"] as? JsonObject)?.let { "owner" to account(it) })
                    )
                )
            }
            (side["user"] as? JsonObject)?.let { put("user", account(it)) }
        }
    }

    private fun account(value: JsonObject) = JsonObject(value.filterKeys(accountFields::contains))
}
