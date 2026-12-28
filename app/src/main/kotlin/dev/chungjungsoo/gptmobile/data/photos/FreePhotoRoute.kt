package dev.chungjungsoo.gptmobile.data.photos

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.model.WebPhotoMode
import dev.chungjungsoo.gptmobile.data.model.WebSearchMode
import dev.chungjungsoo.gptmobile.data.model.WebSearchOptions

/** A gallery is a single application reply for Combined. A broadcast retains each recipient's grants. */
internal data class FreePhotoRoute(
    val recipients: List<String>,
    val blocked: String? = null,
    val explicit: Boolean = false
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
            textOnly: Boolean = false,
            research: Boolean = false,
            canSearch: (String) -> Boolean = { true }
        ): FreePhotoRoute? {
            if (translation || textOnly || recipients.isEmpty()) return null
            val selected = if (combined) listOf(owner?.takeIf { it in recipients } ?: recipients.first()) else recipients
            val preferences = selected.map(options)
            val explicit = preferences.any { it.photoMode == WebPhotoMode.PHOTOS }
            if (!explicit) {
                // A direct gallery persists only its owner. Keep the contributor roster and
                // research review intact unless the user explicitly chose Photos.
                if (combined || research || !enabled || protectedWorkflow || privateChat || gatewayOnly) return null
                if (FreePhotoPlan.topics(prompt, effort).isEmpty()) return null
                if (preferences.any { it.photoMode == WebPhotoMode.OFF || it.mode == WebSearchMode.OFF || it.mode == WebSearchMode.LINKS_ONLY }) return null
                if (preferences.any { !it.includeUndated || "builtin-duckduckgo" in it.avoidEngines }) return null
                if (!selected.all(canSearch)) return null
            }
            val blocker = when {
                privateChat -> "Private chat keeps online tools off. Open a public chat to find photos."
                gatewayOnly -> "This chat requires its Gateway. Open an Android chat to use free photo search."
                protectedWorkflow -> "Use a separate photo request outside this workflow."
                !enabled -> "Turn on Free photo search in Web Search to use Photos."
                else -> null
            }
            return FreePhotoRoute(selected, blocker, explicit)
        }
    }
}
