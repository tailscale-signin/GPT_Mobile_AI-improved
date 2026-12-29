package dev.chungjungsoo.gptmobile.data.crawl

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import kotlinx.coroutines.currentCoroutineContext

/**
 * The effort and answer length for a new message do not revoke a saved crawl.
 * Keep identity, deletion state, budgets, profile permissions and all other settings bound.
 * New jobs still use the actual effort to select limits before they are submitted.
 */
private fun AppFeatureSettings.withoutComposerChoices(): AppFeatureSettings = copy(
    conversationIntelligenceEffort = emptyMap(),
    conversationAnswerDetail = emptyMap(),
    deferredConversationIntelligenceEffort = emptyMap(),
    deferredConversationAnswerDetail = emptyMap()
)

internal fun AppFeatureSettings.sameCrawlerAccessAs(other: AppFeatureSettings): Boolean =
    this == other || withoutComposerChoices() == other.withoutComposerChoices()

internal suspend fun AppFeatureSettings.crawlerAccessSettings(profile: PlatformV2?): AppFeatureSettings {
    // A pre-upgrade job can retain its old namespace only under its exact original settings.
    // The normal evidence scope checks still bind the chat, selected profile and persistence.
    val saved = currentCoroutineContext()[CrawlerRunContext]
    if (saved != null && saved.revision == crawlHash(toString() + profile.toString())) return this
    return withoutComposerChoices()
}
