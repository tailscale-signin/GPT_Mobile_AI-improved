package dev.chungjungsoo.gptmobile.data.github

import java.net.URI
import java.net.URLDecoder
import java.util.IdentityHashMap
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Retain Link metadata with the exact parsed body; never execute an upstream URL as an instruction. */
internal class GitHubRestPagination {
    private data class Page(val current: Int, val size: Int, val next: Int?, val invalid: Boolean)
    private val observations = IdentityHashMap<JsonElement, Page>()
    private val order = ArrayDeque<JsonElement>()

    @Synchronized fun observe(body: JsonElement, origin: String, path: String, link: String?) {
        // A missing header keeps the conservative length-based fallback. An explicit
        // Link header is authoritative only for this same origin, endpoint and query.
        if (link == null) return
        val current = runCatching { URI(origin + path) }.getOrNull() ?: return
        val args = query(current) ?: return
        val number = args["page"]?.singleOrNull()?.toIntOrNull() ?: 1
        val size = args["per_page"]?.singleOrNull()?.toIntOrNull() ?: 30
        if (number !in 1..1000 || size !in 1..100) return
        val links = if (link.length <= 8192) NEXT.findAll(link).toList() else emptyList()
        val entries = links.filter { it.groupValues[2].split(' ').any { relation -> relation.equals("next", true) } }
        val unparsed = if (link.length <= 8192) NEXT.replace(link, "").any { !it.isWhitespace() && it != ',' } else true
        var invalid = link.length > 8192 || entries.size > 1 || unparsed || links.isEmpty() && link.isNotBlank()
        val next = entries.singleOrNull()?.let { entry ->
            val target = runCatching { URI(entry.groupValues[1]) }.getOrNull()
            val params = target?.let(::query)
            val page = params?.get("page")?.singleOrNull()?.toIntOrNull()
            val same = target != null &&
                target.scheme == current.scheme &&
                target.rawAuthority == current.rawAuthority &&
                target.rawUserInfo == null &&
                target.rawFragment == null &&
                target.rawPath == current.rawPath &&
                params?.minus("page") == args.minus("page") &&
                page == number + 1 &&
                page in 1..1000
            if (!same) invalid = true
            page.takeIf { same }
        }
        observations[body] = Page(number, size, next, invalid)
        order.removeAll { it === body }
        order.addLast(body)
        while (order.size > 256) observations.remove(order.removeFirst())
    }

    @Synchronized fun fields(body: JsonElement, page: Int, size: Int): JsonObject? = observations[body]?.takeIf { it.current == page && it.size == size }?.let { observed ->
        buildJsonObject {
            put("pagination_source", "GITHUB_LINK_HEADER")
            put("has_more", !observed.invalid && observed.next != null)
            if (observed.invalid) {
                put("pagination_inconsistent", true)
                put("complete", false)
                put("pagination_link_status", "INVALID_NEXT_LINK")
            } else {
                put("pagination_link_status", "VERIFIED_SAME_QUERY")
                observed.next?.let { put("next_page", it) }
            }
        }
    }

    private fun query(uri: URI): Map<String, List<String>>? = runCatching {
        uri.rawQuery.orEmpty().split('&').filter(String::isNotEmpty).map { part ->
            URLDecoder.decode(part.substringBefore('='), "UTF-8") to URLDecoder.decode(part.substringAfter('=', ""), "UTF-8")
        }.groupBy({ it.first }, { it.second })
    }.getOrNull()

    companion object {
        private val NEXT = Regex("<([^>]+)>\\s*;\\s*rel=\"([^\"]+)\"", RegexOption.IGNORE_CASE)
    }
}
