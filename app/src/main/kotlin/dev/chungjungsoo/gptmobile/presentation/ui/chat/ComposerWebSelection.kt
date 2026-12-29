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
    val options = if (translationOnly) null else when (val mode = requestedWebMode(instruction)) {
        null -> selected
        WebSearchMode.OFF -> WebSearchOptions(mode = mode)
        else -> (selected ?: defaults ?: WebSearchOptions()).let { saved ->
            if (saved.mode == WebSearchMode.OFF || saved.mode == WebSearchMode.LINKS_ONLY) saved else saved.copy(mode = mode)
        }
    }

    fun includeLinks(profileUsesLinksOnly: Boolean): Boolean =
        !translationOnly && (options?.mode == WebSearchMode.LINKS_ONLY || options == null && profileUsesLinksOnly)

    /** Only the successful admission of this turn can consume its one-message preference. */
    fun accepted() {
        composer.compareAndSet(selected, null)
    }
}

// Match explicit instructions at the start of a turn, never commands quoted inside a document.
internal fun requestedWebMode(text: String): WebSearchMode? {
    val request = text.trimStart().take(512).lowercase().replace('’', '\'').removePrefix("please ")
    return when {
        noWeb.containsMatchIn(request) -> WebSearchMode.OFF
        linksOnly.containsMatchIn(request) -> WebSearchMode.LINKS_ONLY
        useWeb.containsMatchIn(request) -> WebSearchMode.SEARCH
        else -> null
    }
}

private val noWeb = Regex("""^(?:(?:do not|don't|never) (?:use|search|browse|check) (?:the )?(?:web|internet|online sources)|no web search|use only (?:this conversation|my documents))\b""")
private val linksOnly = Regex("""^(?:use|read|open) only (?:these|the following) (?:links|urls)\b""")
private val useWeb = Regex("""^(?:search (?:the )?(?:web|internet)|browse (?:the )?web|look (?:this )?up online|use web search)\b""")
