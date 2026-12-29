package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.model.WebSearchMode
import dev.chungjungsoo.gptmobile.data.model.WebSearchOptions
import kotlinx.coroutines.flow.MutableStateFlow

/** Keep what the user selected separate from what this send may transmit. */
internal class ComposerWebSelection(
    private val composer: MutableStateFlow<WebSearchOptions?>,
    private val translationOnly: Boolean
) {
    private val selected = composer.value
    val options = selected.takeUnless { translationOnly }

    fun includeLinks(profileUsesLinksOnly: Boolean): Boolean =
        !translationOnly && (options?.mode == WebSearchMode.LINKS_ONLY || options == null && profileUsesLinksOnly)

    /** Only the successful admission of this turn can consume its one-message preference. */
    fun accepted() {
        composer.compareAndSet(selected, null)
    }
}
