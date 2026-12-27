package dev.chungjungsoo.gptmobile.data.photos

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.model.WebPhotoMode
import dev.chungjungsoo.gptmobile.data.model.WebSearchOptions

/** A gallery is a single application reply for Combined. A broadcast retains each recipient's grants. */
internal data class FreePhotoRoute(
    val recipients: List<String>,
    val blocked: String? = null
) {
    companion object {
        fun resolve(
            prompt: String,
            effort: IntelligenceEffort,
            recipients: List<String>,
            options: (String) -> WebSearchOptions,
            enabled: Boolean,
            privateChat: Boolean = false,
            gatewayOnly: Boolean = false,
            combined: Boolean = false,
            owner: String? = null,
            translation: Boolean = false,
            protectedWorkflow: Boolean = false,
            textOnly: Boolean = false
        ): FreePhotoRoute? {
            if (translation || textOnly || recipients.isEmpty()) return null
            val selected = if (combined) listOf(owner?.takeIf { it in recipients } ?: recipients.first()) else recipients
            val preferences = selected.map(options)
            val explicit = preferences.any { it.photoMode == WebPhotoMode.PHOTOS }
            if (!explicit &&
                (!enabled || protectedWorkflow || preferences.all { it.photoMode == WebPhotoMode.OFF } || FreePhotoPlan.topics(prompt, effort).isEmpty())
            ) {
                return null
            }
            val blocker = when {
                privateChat -> "Private chat keeps online tools off. Open a public chat to find photos."
                gatewayOnly -> "This chat requires its Gateway. Open an Android chat to use free photo search."
                protectedWorkflow -> "Use a separate photo request outside this workflow."
                !enabled -> "Turn on Free photo search in Web Search to use Photos."
                else -> null
            }
            return FreePhotoRoute(selected, blocker)
        }
    }
}
