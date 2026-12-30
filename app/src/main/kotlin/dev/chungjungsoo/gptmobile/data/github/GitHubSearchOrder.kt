package dev.chungjungsoo.gptmobile.data.github

import java.net.URLEncoder
import java.util.Locale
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
    const val VERSION = "hinted-source-first-v2"
    private const val MIN_HINTED_CANDIDATES = 400

    /** GitHub returns old reports before source. All hits are taken so that the source files among them can go first. */
    private const val MAX_HINTS = 100

    /**
     * Path searches read no source, so they keep plain path order. Within one tier, files whose name shares
     * a word with the query come first: CHAT_FAILED is more likely in ChatFailure.kt than in the first file
     * of the alphabet.
     */
    fun sort(candidates: List<JsonObject>, mode: String, hinted: Set<String>, query: String = ""): List<JsonObject> {
        if (mode == "paths") return candidates.sortedBy(::path)
        val words = words(query)
        // Each rank is computed once. A phone sorts the whole inventory for every page.
        return candidates.map { row ->
            val path = path(row)
            Ranked(row, path, if (path in hinted) 0 else 1, tier(path), -relevance(path, words))
        }.sortedWith(compareBy(Ranked::hint, Ranked::tier, Ranked::relevance, Ranked::path)).map(Ranked::row)
    }

    /**
     * The shared order puts README and build files first because it prepares a repository map. A content
     * search looks for code, so those files wait with the other documents.
     */
    private fun tier(path: String): Int {
        val shared = RepositorySourcePriority.tier(path)
        return when {
            shared > 1 -> shared
            PhoneRepositorySourceIndex.supports(path) && !path.endsWith(".md", ignoreCase = true) -> 2
            else -> 3
        }
    }

    /** The file name says more about the content than a folder that hundreds of files share. */
    private fun relevance(path: String, words: Set<String>): Int {
        if (words.isEmpty()) return 0
        val name = path.substringAfterLast('/').lowercase(Locale.ROOT)
        val folder = path.substringBeforeLast('/', "").lowercase(Locale.ROOT)
        return words.sumOf { word -> (if (word in name) 2 else 0) + if (word in folder) 1 else 0 }
    }

    private fun words(query: String): Set<String> = query.replace(camelCase, "$1 $2").lowercase(Locale.ROOT)
        .split(separator).filter { it.length >= 4 }.take(8).toSet()

    /** Null when a small repository, a path or pattern search or an unsuitable query needs no hint. */
    fun hintPath(owner: String, repo: String, mode: String, query: String, fuzzy: Boolean, candidates: Int): String? {
        if (mode in setOf("paths", "patterns") || fuzzy || candidates < MIN_HINTED_CANDIDATES) return null
        val literal = query.replace(unsupported, " ").trim()
        if (literal.length !in 3..128 || literal.none(Char::isLetterOrDigit)) return null
        // Without fork:true, GitHub answers a search in a forked repository with zero files.
        val scoped = "\"$literal\" repo:$owner/$repo fork:true"
        return "/search/code?q=${URLEncoder.encode(scoped, "UTF-8")}&per_page=$MAX_HINTS"
    }

    fun hintedPaths(response: JsonElement): List<String> = ((response as? JsonObject)?.get("items") as? JsonArray).orEmpty()
        .mapNotNull { ((it as? JsonObject)?.get("path") as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.contentOrNull }
        .filter(String::isNotBlank).distinct().take(MAX_HINTS)

    private data class Ranked(val row: JsonObject, val path: String, val hint: Int, val tier: Int, val relevance: Int)

    private val camelCase = Regex("([a-z0-9])([A-Z])")
    private val separator = Regex("[^\\p{L}\\p{N}]+")
    private val unsupported = Regex("""["\\\p{Cntrl}]""")
    private fun path(row: JsonObject) = (row["path"] as? JsonPrimitive)?.contentOrNull.orEmpty()
}
