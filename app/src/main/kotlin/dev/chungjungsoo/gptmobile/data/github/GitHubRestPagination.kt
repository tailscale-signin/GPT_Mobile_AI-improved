package dev.chungjungsoo.gptmobile.data.github

import java.net.URI
import java.net.URLDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Retain Link metadata with the exact parsed body; never execute an upstream URL as an instruction. */
internal class GitHubRestPagination {
    private data class Page(val current: Int, val size: Int, val next: Int?, val invalid: Boolean)
    private val observations = WeakIdentityObservations<JsonElement, Page>(256)
    private val repositories = linkedMapOf<String, Long>()

    /** Only a successful authenticated read of the named repository may establish its numeric alias. */
    @Synchronized fun observeRepository(body: JsonElement, origin: String, path: String, authentication: String?) {
        if (authentication.isNullOrBlank()) return
        val repository = REPOSITORY.matchEntire(path)?.groupValues?.get(1) ?: return
        val value = body as? JsonObject ?: return
        val fullName = (value["full_name"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return
        val id = (value["id"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it > 0 } ?: return
        if (!repository.equals(fullName, ignoreCase = true)) return
        repositories[repositoryKey(origin, authentication, repository)] = id
        while (repositories.size > 256) repositories.remove(repositories.keys.first())
    }

    /** Request metadata through the fixed named endpoint, never through an unverified Link URL. */
    @Synchronized fun repositoryToVerify(origin: String, path: String, link: String?, authentication: String?): String? {
        if (authentication.isNullOrBlank() || link == null || link.length > 8192) return null
        val repository = NAMED_ENDPOINT.matchEntire(path.substringBefore('?')) ?: return null
        val name = repository.groupValues[1]
        if (repositoryKey(origin, authentication, name) in repositories) return null
        val links = NEXT.findAll(link).toList()
        if (NEXT.replace(link, "").any { !it.isWhitespace() && it != ',' }) return null
        val next = links.filter { it.groupValues[2].split(' ').any { relation -> relation.equals("next", true) } }.singleOrNull() ?: return null
        val current = runCatching { URI(origin + path) }.getOrNull() ?: return null
        val target = runCatching { URI(next.groupValues[1]) }.getOrNull() ?: return null
        val args = query(current) ?: return null
        val number = positiveArgument(args, "page", 1) ?: return null
        val params = query(target) ?: return null
        val page = params["page"]?.singleOrNull()?.toIntOrNull()
        if (!sameOrigin(current, target) || params.minus("page") != args.minus("page") || page != number + 1 || page !in 1..1000) return null
        val base = URI(origin).rawPath
        val canonical = CANONICAL_ENDPOINT.matchEntire(target.rawPath.takeIf { it.startsWith("$base/") }?.removePrefix(base) ?: return null) ?: return null
        if (canonical.groupValues[2] != repository.groupValues[2]) return null
        return "/repos/$name"
    }

    @Synchronized fun observe(body: JsonElement, origin: String, path: String, link: String?, authentication: String? = null) {
        // A response object can be reused by a cache or adapter. Discard its
        // previous header before assessing this observation, including absent
        // headers and invalid request metadata.
        observations.remove(body)
        // A missing header keeps the conservative length-based fallback. An explicit
        // Link header is authoritative only for this same origin, endpoint and query.
        if (link == null) return
        val current = runCatching { URI(origin + path) }.getOrNull() ?: return
        val args = query(current) ?: return
        val number = positiveArgument(args, "page", 1) ?: return
        val size = positiveArgument(args, "per_page", 30) ?: return
        if (number !in 1..1000 || size !in 1..100) return
        val links = if (link.length <= 8192) NEXT.findAll(link).toList() else emptyList()
        val entries = links.filter { it.groupValues[2].split(' ').any { relation -> relation.equals("next", true) } }
        val lastEntries = links.filter { it.groupValues[2].split(' ').any { relation -> relation.equals("last", true) } }
        val unparsed = if (link.length <= 8192) NEXT.replace(link, "").any { !it.isWhitespace() && it != ',' } else true
        var invalid = link.length > 8192 || entries.size > 1 || lastEntries.size > 1 || unparsed || links.isEmpty() && link.isNotBlank()
        val next = entries.singleOrNull()?.let { entry ->
            val target = runCatching { URI(entry.groupValues[1]) }.getOrNull()
            val params = target?.let(::query)
            val page = params?.get("page")?.singleOrNull()?.toIntOrNull()
            val same = target != null &&
                sameOrigin(current, target) &&
                sameEndpoint(current, target, origin, authentication) &&
                params?.minus("page") == args.minus("page") &&
                page == number + 1 &&
                page in 1..1000
            if (!same) invalid = true
            page.takeIf { same }
        }
        // A last-page relation may not invent a next-page recipe, but it can
        // disprove a terminal claim or contradict an otherwise valid next link.
        // A previous-page link is also evidence about the current collection.
        // Reject contradictory or foreign navigation rather than treating it as
        // a terminal observation when no next link is present.
        val previousEntries = links.filter { it.groupValues[2].split(' ').any { relation -> relation.equals("prev", true) } }
        if (previousEntries.size > 1) invalid = true
        previousEntries.singleOrNull()?.let { entry ->
            val target = runCatching { URI(entry.groupValues[1]) }.getOrNull()
            val params = target?.let(::query)
            val previous = params?.get("page")?.singleOrNull()?.toIntOrNull() ?: if (params != null && "page" !in params) 1 else null
            if (target == null ||
                !sameOrigin(current, target) ||
                !sameEndpoint(current, target, origin, authentication) ||
                params?.minus("page") != args.minus("page") ||
                number <= 1 ||
                previous != number - 1
            ) {
                invalid = true
            }
        }
        lastEntries.singleOrNull()?.let { entry ->
            val target = runCatching { URI(entry.groupValues[1]) }.getOrNull()
            val params = target?.let(::query)
            val last = params?.get("page")?.singleOrNull()?.toIntOrNull()
            if (target == null ||
                !sameOrigin(current, target) ||
                !sameEndpoint(current, target, origin, authentication) ||
                params?.minus("page") != args.minus("page") ||
                last == null ||
                last < 1 ||
                (next == null && last != number) ||
                (next != null && last < next)
            ) {
                invalid = true
            }
        }
        observations[body] = Page(number, size, next, invalid)
    }

    @Synchronized fun clear() {
        observations.clear()
        repositories.clear()
    }

    private fun sameOrigin(current: URI, target: URI): Boolean =
        target.scheme == current.scheme && target.rawAuthority == current.rawAuthority && target.rawUserInfo == null && target.rawFragment == null

    private fun sameEndpoint(current: URI, target: URI, origin: String, authentication: String?): Boolean {
        if (current.rawPath == target.rawPath) return true
        if (authentication.isNullOrBlank()) return false
        val base = URI(origin).rawPath
        val named = NAMED_ENDPOINT.matchEntire(current.rawPath.removePrefix(base)) ?: return false
        val id = repositories[repositoryKey(origin, authentication, named.groupValues[1])] ?: return false
        return target.rawPath == "$base/repositories/$id${named.groupValues[2]}"
    }

    private fun repositoryKey(origin: String, authentication: String, repository: String): String = "$origin|$authentication|${repository.lowercase()}"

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

    private fun positiveArgument(args: Map<String, List<String>>, key: String, default: Int): Int? =
        if (key !in args) default else args[key]?.singleOrNull()?.toIntOrNull()?.takeIf { it > 0 }

    private fun query(uri: URI): Map<String, List<String>>? = runCatching {
        uri.rawQuery.orEmpty().split('&').filter(String::isNotEmpty).map { part ->
            URLDecoder.decode(part.substringBefore('='), "UTF-8") to URLDecoder.decode(part.substringAfter('=', ""), "UTF-8")
        }.groupBy({ it.first }, { it.second })
    }.getOrNull()

    companion object {
        private val NEXT = Regex("<([^>]+)>\\s*;\\s*rel=\"([^\"]+)\"", RegexOption.IGNORE_CASE)
        private val REPOSITORY = Regex("/repos/([A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+)")
        private val NAMED_ENDPOINT = Regex("/repos/([A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+)(/.*)")
        private val CANONICAL_ENDPOINT = Regex("/repositories/([1-9][0-9]*)(/.*)")
    }
}
