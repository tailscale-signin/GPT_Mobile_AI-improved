package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.agent.CombinedCollectionPolicy
import dev.chungjungsoo.gptmobile.data.agent.ProviderWaitDeadline
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.network.error.ProviderBudgetKind
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** One decision queue derived from durable current attempts; successful replies are never replaced. */
data class CombinedProfileFailure(
    val userMessageId: Int,
    val profileUid: String,
    val profileName: String,
    val model: String,
    val attemptId: String?,
    val reason: String,
    val details: String,
    val retryAllowed: Boolean,
    val applicationFailure: Boolean = false,
    val retryAfterMillis: Long? = null,
    val category: String = "INCOMPLETE",
    val retrying: Boolean = false,
    val waitingForApproval: Boolean = false,
    val budgetKind: ProviderBudgetKind? = null
)

// Older saved runs have only the terminal message. A bare 402 or billing category
// does not distinguish an account balance from a key or request-level limit.
private val legacyCreditDenial = Regex(
    """\b(?:credit balance (?:is |was )?too low|no credits remaining|insufficient credits|account credits cannot cover this request)\b""",
    RegexOption.IGNORE_CASE
)

internal fun CombinedProfileFailure.shortStatus(now: Long): String {
    if (!retrying) ResponseStatusPolicy.setup(category)?.let { return it.title }
    return shortStatusWithoutSetup(now)
}

private fun CombinedProfileFailure.shortStatusWithoutSetup(now: Long): String = when {
    category == "LOCAL_MEMORY_WAIT" -> "Waiting for memory"
    retrying -> "Retrying…"
    category == "WAITING_FOR_APPROVAL" -> "Waiting for approval"
    category == "ENDPOINT_RETIRED" -> "Endpoint retired"
    category == "ROUTE_UNAVAILABLE" -> "No matching provider endpoint"
    category == "SAMPLING_PARAMETER_REJECTED" -> "Sampling setting rejected"
    category == "OUTPUT_LIMIT" -> "Output limit reached"
    category == "MODEL_UNAVAILABLE" -> "Model not available"
    category == CombinedCollectionPolicy.CONTENT_FILTERED -> "Reply filtered"
    category == "BILLING_UNAVAILABLE" -> when (budgetKind) {
        ProviderBudgetKind.ACCOUNT_CREDITS -> "Provider credits unavailable"
        null, ProviderBudgetKind.UNKNOWN -> if (legacyCreditDenial.containsMatchIn(details)) "Provider credits unavailable" else "Provider allowance unavailable"
        else -> "Provider allowance unavailable"
    }
    category == "QUEUED_JOB" -> "Waiting for remote job"
    category == "CACHED_UNUSABLE_RESPONSE" -> "Cached answer unavailable"
    category == "HOSTED_GENERATION_FAILED" -> "Provider generation failed"
    category == "PROVIDER_PAYLOAD_ERROR" -> "Invalid provider response"
    category == "STREAM_DEGRADED" -> "Reply partially recovered"
    category == "NO_VISIBLE_ANSWER" -> "No answer returned"
    category == "REASONING_BUDGET_EXHAUSTED" -> "No answer within output allowance"
    category == "GITHUB_TOOL_CONTEXT_BUDGET" -> "Context too small for required tools"
    category == "SAVED_POLICY_UNAVAILABLE" -> "Saved request unavailable"
    applicationFailure -> "App paused"
    (retryAfterMillis ?: 0) > now -> {
        val remaining = (retryAfterMillis!! - now).coerceAtLeast(1)
        val seconds = remaining / 1000 + if (remaining % 1000 > 0) 1 else 0
        val countdown = when {
            seconds >= 3600 -> "${seconds / 3600}h ${(seconds % 3600) / 60}m"
            seconds >= 60 -> "${(seconds + 59) / 60}m"
            else -> "${seconds}s"
        }
        "Rate limited · $countdown left"
    }
    category == "RATE_LIMIT" && retryAfterMillis != null -> "Retry available"
    category == "RATE_LIMIT" -> "Paused by provider limit"
    !retryAllowed -> "Not supported"
    category.contains("INCOMPLETE") || category.contains("OUTPUT") || reason.contains("incomplete", true) -> "Reply incomplete"
    else -> "Unavailable"
}

internal fun combinedProfileFailures(
    userMessageId: Int,
    request: String,
    responses: List<MessageV2>,
    runs: Map<String, AgentRun>,
    names: Map<String, String>,
    models: Map<String, String>,
    waitDeadlines: Map<String, ProviderWaitDeadline> = emptyMap()
): List<CombinedProfileFailure> = responses.mapNotNull { message ->
    val uid = message.platformType ?: return@mapNotNull null
    if (message.isCombinedSynthesis()) return@mapNotNull null
    val run = runs[message.currentRunId] ?: return@mapNotNull null
    if (run.status in setOf(AgentRunStatus.QUEUED, AgentRunStatus.RUNNING)) return@mapNotNull null
    if (run.status == AgentRunStatus.WAITING_MEMORY) {
        return@mapNotNull CombinedProfileFailure(
            userMessageId = userMessageId,
            profileUid = uid,
            profileName = names[uid]?.takeIf { it.isNotBlank() } ?: "Saved profile",
            model = models[uid] ?: run.modelSnapshot,
            attemptId = message.currentRunId,
            reason = "Saved work will resume when enough memory is available. You can combine other completed replies while this profile waits.",
            details = "The saved task is paused while the app waits for available memory.",
            retryAllowed = false,
            category = "LOCAL_MEMORY_WAIT"
        )
    }
    val waitingForLimit = run.status == AgentRunStatus.WAITING_PROVIDER_LIMIT
    val waitingForApproval = run.status == AgentRunStatus.WAITING_FOR_APPROVAL
    val generation = message.timeline.lastOrNull { it.generation != null }?.generation
    if (run.status == AgentRunStatus.COMPLETED && generation?.finishReason.equals("content_filter", ignoreCase = true)) {
        val reason = "The provider filtered this reply."
        return@mapNotNull CombinedProfileFailure(
            userMessageId, uid, names[uid]?.takeIf(String::isNotBlank) ?: "Saved profile",
            models[uid] ?: run.modelSnapshot, run.runId, reason, reason, retryAllowed = false,
            category = CombinedCollectionPolicy.CONTENT_FILTERED
        )
    }
    val content = CombinedContributionQuality.sanitizeContribution(message.content)
    val demo = uid == "builtin-free-porchlm" || names[uid]?.contains("PorchLM", true) == true || models[uid]?.contains("porch", true) == true
    val assessed = CombinedContributionUsability.assess(run.status, content, allowPartial = true, request = request, demo = demo, finishReason = generation?.finishReason, outputTokens = generation?.outputTokens, outputAllowance = generation?.outputAllowance ?: 256.takeIf { uid == "builtin-free-ai_horde" })
    if (run.status == AgentRunStatus.COMPLETED && assessed.admitted && !assessed.usablePartial) return@mapNotNull null
    val details = run.terminalError ?: when {
        waitingForLimit -> "Provider rate limit. This profile is paused and has not completed its contribution."
        waitingForApproval -> "The saved GitHub task is paused until its existing approval card is resolved."
        else -> assessed.reason ?: "Incomplete contribution"
    }
    val savedPolicyUnavailable = details.contains("POLICY_SNAPSHOT_", ignoreCase = true)
    val terminalClassification = dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord.classify(details, demoExcluded = demo)
    val classified = message.timeline.lastOrNull { it.profileFailure != null }?.profileFailure
        ?.takeUnless {
            demo ||
                savedPolicyUnavailable ||
                terminalClassification.category in setOf("ENDPOINT_RETIRED", "MODEL_UNAVAILABLE") ||
                terminalClassification.category == "BILLING_UNAVAILABLE" &&
                (it.category != "BILLING_UNAVAILABLE" || it.retryAllowed)
        } ?: terminalClassification
    // Verification has its own task continuation. A provider answered successfully
    // even when the requested repository work still lacks acceptance evidence.
    if (classified.isUserInputRequired) return@mapNotNull null
    if (!waitingForApproval && (classified.isTaskVerification || !waitingForLimit && message.timeline.lastOrNull { it.profileFailure != null || it.taskVerificationFailure != null }?.taskVerificationFailure != null)) return@mapNotNull null
    val appFailure = !waitingForLimit && !waitingForApproval && (classified.category in setOf("APP_EXECUTION", "SAVED_POLICY_UNAVAILABLE") || savedPolicyUnavailable)
    val permanentUnavailable = classified.category in setOf("ENDPOINT_RETIRED", "BILLING_UNAVAILABLE")
    val incompatible = !classified.retryAllowed && (!waitingForLimit || permanentUnavailable)
    val savedDeadline = waitDeadlines[run.runId]?.takeIf {
        waitingForLimit &&
            it.runId == run.runId &&
            it.fence == run.ownershipFence &&
            it.fence == message.ownershipFence &&
            run.assistantMessageId == message.id &&
            run.chatId == message.chatId &&
            it.retryAt > 0
    }
    val budgetName = (classified.providerFailure?.get("provider_budget_kind") as? JsonPrimitive)?.contentOrNull
    val budgetKind = budgetName?.let { name -> ProviderBudgetKind.entries.firstOrNull { it.name == name } }
    val retryAt = savedDeadline?.effectiveRetryAt ?: classified.retryAfterMillis
    val reason = when {
        classified.category == "ENDPOINT_RETIRED" -> "The provider retired this endpoint. Update the endpoint or model before starting a new turn."
        classified.category == "ROUTE_UNAVAILABLE" -> "No endpoint matched this model and request. Check provider availability and routing requirements."
        classified.category == "SAMPLING_PARAMETER_REJECTED" -> "The model rejected a sampling setting. Check Top P and temperature for this model."
        classified.category == "OUTPUT_LIMIT" -> "The response reached its output limit. Check the profile’s maximum output size."
        classified.category == "REASONING_BUDGET_EXHAUSTED" -> "Reasoning used the output allowance. Reduce reasoning or raise the profile’s output limit."
        classified.category == "MODEL_UNAVAILABLE" -> "The provider does not offer this model to your account. Choose another model in the profile, or check the model and privacy settings at the provider."
        classified.category == "BILLING_UNAVAILABLE" && budgetKind == ProviderBudgetKind.PROVIDER_QUOTA -> "This profile has insufficient API quota. Check its API usage limit and billing, or choose another profile. Other replies and tool results remain saved."
        classified.category == "BILLING_UNAVAILABLE" -> PROVIDER_ALLOWANCE_GUIDANCE
        waitingForLimit -> "This profile is paused by a provider limit. Wait for its allowance or combine the available replies without this profile for this turn."
        waitingForApproval -> "This GitHub task is paused until you resolve its existing Approve & Commit card. Generic Continue is disabled while the approval is pending."
        run.status == AgentRunStatus.WAITING_REMOTE_JOB || classified.category == "QUEUED_JOB" -> "The remote job is still queued or generating. Check its saved status or continue without this profile."
        classified.category == "CACHED_UNUSABLE_RESPONSE" -> "The provider replayed the same cached generation without an answer. Choose a different model, supported settings or provider."
        savedPolicyUnavailable || classified.category == "SAVED_POLICY_UNAVAILABLE" -> "Saved request data is unavailable. Restore its complete backup or start a new request; other replies are saved."
        appFailure -> "App execution paused. Open the app to resume."
        classified.category == "GITHUB_TOOL_CONTEXT_BUDGET" -> "The required tool definitions do not fit the context allowance remaining after input and reserved tokens. Review this profile's supported context or reduce the included input, then start a new request. Saved replies and tool results remain."
        Regex("REASONING_(?:ON|OFF)_UNSUPPORTED", RegexOption.IGNORE_CASE).containsMatchIn(details) -> "Choose Auto in this profile’s reasoning settings, or change to a profile with a verified reasoning toggle. Completed tool results are saved. Retry after changing the configuration."
        incompatible -> "This model or configuration is incompatible. Change it before retrying."
        details.contains("Tool choice is none", true) -> "The provider returned a tool call although tools were disabled."
        details.contains("DNS", true) -> "DNS could not reach the provider. Check the connection before retrying."
        Regex("\\b50[234]\\b").containsMatchIn(details) -> "The provider is temporarily unavailable. Retry this profile."
        details.contains("timeout", true) || details.contains("timed out", true) -> "The provider did not finish in time. Retry this profile."
        retryAt != null -> "Provider rate limit. Retry after ${java.time.Instant.ofEpochMilli(retryAt).atZone(java.time.ZoneId.systemDefault()).format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss z"))}."
        details.contains("429") || details.contains("cooldown", true) || details.contains("rate limit", true) -> "Provider rate limit. Retry after its cooldown."
        !run.terminalError.isNullOrBlank() -> details.take(180)
        content.isBlank() -> "No answer returned."
        assessed.usablePartial -> "The answer is incomplete."
        else -> details.take(180)
    }
    val retryAllowed = ResponseStatusPolicy.setup(classified.category) == null && !waitingForApproval && !incompatible && run.status != AgentRunStatus.WAITING_REMOTE_JOB && (!waitingForLimit || retryAt != null)
    val category = if (permanentUnavailable) {
        classified.category
    } else {
        when (run.status) {
            AgentRunStatus.WAITING_PROVIDER_LIMIT -> "RATE_LIMIT"
            AgentRunStatus.WAITING_REMOTE_JOB -> "QUEUED_JOB"
            AgentRunStatus.WAITING_FOR_APPROVAL -> "WAITING_FOR_APPROVAL"
            else -> classified.category
        }
    }
    CombinedProfileFailure(userMessageId, uid, names[uid]?.takeIf { it.isNotBlank() } ?: "Saved profile", models[uid] ?: run.modelSnapshot, message.currentRunId, reason, details, retryAllowed, appFailure, retryAt, category, waitingForApproval = waitingForApproval, budgetKind = budgetKind)
}
