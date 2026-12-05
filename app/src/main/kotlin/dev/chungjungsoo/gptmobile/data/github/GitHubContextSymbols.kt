package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** Search tokens and exact declaration names serve different retrieval purposes. */
internal object GitHubContextSymbols {
    fun retain(index: JsonObject, existing: JsonObject? = null, fillOnly: Boolean = false): JsonObject {
        val names = index.names("definitions", 2000)
        val declaredNames = names.asSequence().filter(::validName).distinct().take(256).toList()
        val documentation = index.text("documentation").take(1200)
            .ifBlank { existing?.text("documentation").orEmpty().take(1200) }
        if (fillOnly && existing != null) {
            return JsonObject(
                existing + buildJsonObject {
                    // An older catalog cannot reconstruct exact names from its
                    // lowercased search terms. Only a retained source index can.
                    if ("declared_names" !in existing) put("declared_names", JsonArray(declaredNames.map(::JsonPrimitive)))
                    if (documentation.isNotBlank()) put("documentation", documentation)
                    put("ranking_fields", GitHubRankingField.metadata(existing.text("definitions"), documentation, existing["ranking_fields"] as? JsonObject))
                }
            )
        }
        val definitions = GitHubContextTerms.terms(names.joinToString(" "), 2048).joinToString(" ").take(8192)
        return buildJsonObject {
            put("definitions", definitions)
            put("ranking_fields", GitHubRankingField.metadata(definitions, documentation, existing?.get("ranking_fields") as? JsonObject))
            put("declared_names", JsonArray(declaredNames.map(::JsonPrimitive)))
            put("references", index.names("references", 6000).filter { it.length > 2 }.distinct().take(2048).joinToString("\n").take(16_384))
            if (documentation.isNotBlank()) put("documentation", documentation)
            put("compiler_resolution", false)
        }
    }

    fun file(path: String, blobSha: String, size: Long, catalog: JsonElement?): GitHubContextFile {
        val record = catalog as? JsonObject
        return GitHubContextFile(
            path,
            blobSha,
            size,
            record?.text("definitions") ?: (catalog as? JsonPrimitive)?.content.orEmpty(),
            record?.text("references").orEmpty(),
            record?.text("documentation").orEmpty().take(1200),
            (record?.get("declared_names") as? JsonArray).orEmpty().asSequence()
                .mapNotNull { (it as? JsonPrimitive)?.takeIf { name -> name.isString }?.contentOrNull }
                .filter(::validName).distinct().take(256).toList(),
            record?.get("ranking_fields") as? JsonObject
        )
    }

    private fun validName(name: String): Boolean = name.length in 3..160 && name.none(Char::isISOControl)
    private fun JsonObject.names(field: String, limit: Int): List<String> =
        (get(field) as? JsonArray).orEmpty().take(limit).mapNotNull { (it as? JsonObject)?.text("name") }
    private fun JsonObject.text(field: String): String = (get(field) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
