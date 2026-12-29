package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.model.WebSearchMode
import dev.chungjungsoo.gptmobile.data.model.WebSearchOptions
import kotlinx.coroutines.flow.MutableStateFlow

/** Keep what the user selected separate from what this send may transmit. */
internal class ComposerWebSelection(
    private val composer: MutableStateFlow<WebSearchOptions?>,
    private val translationOnly: Boolean,
    instruction: String = "",
    defaults: WebSearchOptions? = null
) {
    private val selected = composer.value
    val options = when {
        translationOnly -> null
        else -> resolveWebOptions(requestedWebMode(instruction), selected, defaults)
    }

    fun includeLinks(profileUsesLinksOnly: Boolean): Boolean =
        !translationOnly && (options?.mode == WebSearchMode.LINKS_ONLY || options == null && profileUsesLinksOnly)

    /** Only the successful admission of this turn can consume its one-message preference. */
    fun accepted() {
        composer.compareAndSet(selected, null)
    }
}

private fun resolveWebOptions(
    mode: WebSearchMode?,
    selected: WebSearchOptions?,
    defaults: WebSearchOptions?
): WebSearchOptions? {
    if (mode == null) return selected
    if (mode == WebSearchMode.OFF) return WebSearchOptions(mode = mode)
    val saved = selected ?: defaults ?: WebSearchOptions()
    return when {
        defaults?.mode == WebSearchMode.OFF -> defaults
        saved.mode == WebSearchMode.OFF -> saved
        defaults?.mode == WebSearchMode.LINKS_ONLY -> defaults
        saved.mode == WebSearchMode.LINKS_ONLY -> saved
        else -> saved.copy(mode = mode)
    }
}

// Match explicit instructions at the start of a turn, never commands quoted inside a document.
internal fun requestedWebMode(text: String): WebSearchMode? {
    val request = text.trimStart().take(512).lowercase().replace('’', '\'').replace(spacing, " ").removePrefix("please ")
    return when {
        noWeb.containsMatchIn(request) -> WebSearchMode.OFF
        linksOnly.containsMatchIn(request) -> WebSearchMode.LINKS_ONLY
        useWeb.containsMatchIn(request) -> WebSearchMode.SEARCH
        else -> null
    }
}

private val spacing = Regex("""\s+""")
private val noWeb = Regex("""^(?:(?:do not|don't|never) (?:use|search|browse|check) (?:the )?(?:web|internet|online sources)|(?:do not|don't|never) (?:go online|search online|use online search)|no web search|(?:use only|only use) (?:this conversation|my documents|the attached files))\b""")
private val linksOnly = Regex("""^(?:use|read|open) only (?:these|the following) (?:links|urls)\b""")
private val useWeb = Regex("""^(?:search (?:the )?(?:web|internet)|browse (?:the )?web|look (?:this )?up online|use web search)\b""")
