package dev.chungjungsoo.gptmobile.data.openrouter

import dev.chungjungsoo.gptmobile.data.privacy.PrivacyAuthorityUnavailable
import dev.chungjungsoo.gptmobile.data.privacy.UnverifiedServiceTransport
import dev.chungjungsoo.gptmobile.domain.model.OpenRouterSettings

/** The price the user reviewed belongs to one verified account and one exact offer. */
internal data class BatchModeReview(
    val revision: String,
    val settingsRevision: Long,
    val model: BatchModeModel,
    val jobs: Int = 1,
    val alerts: Boolean = false,
    val level: Int = 0,
    val execution: BatchExecution = BatchExecution.PRIVATE,
    val name: String = "",
    val outputTokens: Int = 512,
    val planner: Boolean = false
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
    if (review.execution == BatchExecution.PRIVATE) {
        require(settings.noRemoteResponseStorage && !settings.responseCachingEnabled)
        require(settings.routing?.zdr == true && settings.routing.dataCollection == "deny")
        executionBlock(settings, review.execution)?.let { throw IllegalArgumentException(it.message) }
    } else {
        batchModeBlockReason(settings)?.let { throw IllegalArgumentException(it) }
    }
    require(review.model in batchModeModels(models, review.execution))
    val requests = batchModeRequests(text, settings.batchSize)
    val result = send(review.model.id.removeSuffix(":batch"), requests)
    // An empty acknowledgement can mean a paid request was accepted. Never replay it.
    check(result.id.isNotBlank() && result.status !in setOf("", "unknown"))
    return result
}

internal data class BatchSubmissionFailure(val notice: String, val unconfirmedRequests: Int)

internal fun batchSubmissionFailure(error: Exception, dispatched: Int): BatchSubmissionFailure = when {
    dispatched == 0 && error is PrivateBatchCapacityExceeded ->
        BatchSubmissionFailure("This would exceed the $MAX_BATCH_JOBS-job limit for Private Batch. Export results you need, then delete finished private jobs in Jobs. Unsent prompts are still in Create.", 0)
    dispatched == 0 && (error is UnverifiedServiceTransport || error is PrivacyAuthorityUnavailable) ->
        BatchSubmissionFailure("Privacy protection stopped this job before sending. Your remaining prompts are still in Create.", 0)
    dispatched == 0 ->
        BatchSubmissionFailure("Stopped before sending the next job. Review the remaining prompts in Create.", 0)
    error is BatchHttpException && error.status in 400..499 && error.status != 408 ->
        BatchSubmissionFailure("OpenRouter declined this batch (HTTP ${error.status}). Check your model, key and credits.", 0)
    else ->
        BatchSubmissionFailure("Submission status unknown. Refresh jobs and check OpenRouter before submitting again.", dispatched)
}
