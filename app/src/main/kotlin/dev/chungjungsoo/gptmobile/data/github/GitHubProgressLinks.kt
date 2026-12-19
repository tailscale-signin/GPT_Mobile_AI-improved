package dev.chungjungsoo.gptmobile.data.github

import java.net.URI

/** Source links stay on the connection's configured web origin, including Enterprise. */
internal class GitHubProgressLinks(endpoint: String?, private val sourceRepository: String) {
    private val origin = GitHubApiOrigins.fromEndpoint(endpoint).authorization
    private val authority = URI(origin).rawAuthority

    fun accepts(url: String): Boolean = runCatching {
        val uri = URI(url)
        uri.scheme == "https" &&
            uri.rawAuthority == authority &&
            uri.userInfo == null &&
            url.none { it.code < 32 || it.code == 127 } &&
            '\\' !in url
    }.getOrDefault(false)

    fun source(path: String, revision: String): String? {
        if (!validRepository() || !GitHubProgressLoader.safePath(path) || !GitHubProgressLoader.validSha(revision)) return null
        return "$origin/$sourceRepository/blob/$revision/${path.split('/').joinToString("/") { GitHubProgressLoader.segment(it) }}"
    }

    fun compare(before: String, after: String): String? {
        if (!validRepository() || !GitHubProgressLoader.validSha(before) || !GitHubProgressLoader.validSha(after)) return null
        return "$origin/$sourceRepository/compare/$before...$after"
    }

    private fun validRepository(): Boolean = runCatching {
        val parts = sourceRepository.split('/')
        require(parts.size == 2)
        GitHubProgressLoader.root(parts[0], parts[1])
        true
    }.getOrDefault(false)
}
