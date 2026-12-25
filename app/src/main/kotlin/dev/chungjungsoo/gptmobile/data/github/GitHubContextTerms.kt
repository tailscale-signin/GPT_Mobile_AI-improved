package dev.chungjungsoo.gptmobile.data.github

import java.util.Locale

/** Shared bounded tokenization for task retrieval and retained-metadata ranking. */
internal object GitHubContextTerms {
    private val word = Regex("[\\p{L}\\p{N}]+")
    private val camelBoundary = Regex("([a-z0-9])([A-Z])")
    private val ignoredTerms = setOf("the", "this", "that", "with", "from", "and", "for", "please", "fix", "improve", "implement", "feature", "code", "file", "files", "github", "repo", "repository", "all", "can", "how", "what", "does", "should", "would")

    fun terms(text: String, limit: Int = 256): Set<String> = word.findAll(text.replace(camelBoundary, "$1 $2").lowercase(Locale.ROOT))
        .map { it.value }.filter { it.length > 2 && it !in ignoredTerms }.distinct().take(limit).toSet()
}
