package dev.chungjungsoo.gptmobile.data.github

import java.net.URLEncoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * The order in which a content search reads files. In path order, a search of a 15,000-file repository
 * spent 23 calls on its first 94 files and never reached the app's own source.
 */
internal object GitHubSearchOrder {
    const val VERSION = "hinted-source-first-v1"
    private const val MIN_HINTED_CANDIDATES = 400
    private const val MAX_HINTS = 30

    /** Path searches read no source, so they keep plain path order. */
    fun sort(candidates: List<JsonObject>, mode: String, hinted: Set<String>): List<JsonObject> {
        if (mode == "paths") return candidates.sortedBy(::path)
        // Each tier is computed once. A phone sorts the whole inventory for every page.
        return candidates.map { row ->
            val path = path(row)
            Ranked(row, path, if (path in hinted) 0 else 1, RepositorySourcePriority.tier(path))
        }.sortedWith(compareBy(Ranked::hint, Ranked::tier, Ranked::path)).map(Ranked::row)
    }

    /** Null when a small repository, a path or pattern search or an unsuitable query needs no hint. */
    fun hintPath(owner: String, repo: String, mode: String, query: String, fuzzy: Boolean, candidates: Int): String? {
        if (mode in setOf("paths", "patterns") || fuzzy || candidates < MIN_HINTED_CANDIDATES) return null
        val literal = query.replace(unsupported, " ").trim()
        if (literal.length !in 3..128 || literal.none(Char::isLetterOrDigit)) return null
        val scoped = "\"$literal\" repo:$owner/$repo"
        return "/search/code?q=${URLEncoder.encode(scoped, "UTF-8")}&per_page=$MAX_HINTS"
    }

    fun hintedPaths(response: JsonElement): List<String> = ((response as? JsonObject)?.get("items") as? JsonArray).orEmpty()
        .mapNotNull { ((it as? JsonObject)?.get("path") as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.contentOrNull }
        .filter(String::isNotBlank).distinct().take(MAX_HINTS)

    private data class Ranked(val row: JsonObject, val path: String, val hint: Int, val tier: Int)

    private val unsupported = Regex("""["\\\p{Cntrl}]""")
    private fun path(row: JsonObject) = (row["path"] as? JsonPrimitive)?.contentOrNull.orEmpty()
}
