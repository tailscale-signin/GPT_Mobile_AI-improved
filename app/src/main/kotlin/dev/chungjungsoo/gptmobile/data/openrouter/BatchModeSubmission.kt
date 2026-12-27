package dev.chungjungsoo.gptmobile.data.openrouter

import dev.chungjungsoo.gptmobile.domain.model.OpenRouterSettings

/** The price the user reviewed belongs to one verified account and one exact offer. */
internal data class BatchModeReview(
    val revision: String,
    val settingsRevision: Long,
    val model: BatchModeModel,
    val jobs: Int = 1,
    val alerts: Boolean = false,
    val level: Int = 0
)

internal suspend fun submitReviewedBatch(
    review: BatchModeReview,
    text: String,
    settings: OpenRouterSettings,
    currentRevision: String?,
    models: List<OpenRouterModelItem>,
    enabled: Boolean,
    spendLimitActive: Boolean,
    send: suspend (String, List<NativeBatchRequest>) -> BatchMeta
): BatchMeta {
    require(enabled && !spendLimitActive)
    require(review.revision == currentRevision && review.settingsRevision == settings.revision)
    batchModeBlockReason(settings)?.let { throw IllegalArgumentException(it) }
    require(review.model in batchModeModels(models))
    val requests = batchModeRequests(text, settings.batchSize)
    val result = send(review.model.id.removeSuffix(":batch"), requests)
    // An empty acknowledgement can mean a paid request was accepted. Never replay it.
    check(result.id.isNotBlank() && result.status !in setOf("", "unknown"))
    return result
}
