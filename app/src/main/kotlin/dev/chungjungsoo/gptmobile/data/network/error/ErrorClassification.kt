package dev.chungjungsoo.gptmobile.data.network.error

/**
 * Severity level of an error according to the resilient error handling architecture.
 */
enum class ErrorSeverity {
    LOW,
    MEDIUM,
    HIGH,
    CRITICAL
}

/**
 * High-level error classification categories.
 */
enum class ErrorCategory {
    INVALID_OUTPUT_CAP,
    POLICY_STALE,
    PROVIDER_PRIVACY_RESTRICTED,
    SAVED_POLICY_UNAVAILABLE,
    MEMORY_STALE,
    PERMISSION_REQUIRED,
    RESOURCE_DEADLINE,
    LOCAL_INITIALIZATION_FAILED,
    REASONING_BUDGET_EXHAUSTED,
    NO_VISIBLE_ANSWER,
    TOOL_CHOICE_MISMATCH,
    PROVIDER_PAYLOAD_ERROR,
    REMOTE_OUTCOME_UNKNOWN,
    OUTPUT_PROTOCOL_INVALID,
    NETWORK_TIMEOUT,
    NETWORK_DISCONNECTED,
    RATE_LIMIT_EXCEEDED,
    AUTHENTICATION_FAILED,
    ACCESS_FORBIDDEN,
    BUDGET_RESTRICTED,
    CONTEXT_WINDOW_EXCEEDED,
    SERVICE_UNAVAILABLE,
    CIRCUIT_BREAKER_OPEN,
    SERIALIZATION_ERROR,
    LOCAL_STORAGE_FAILURE,
    CONTENT_POLICY_REFUSAL,
    REQUEST_REJECTED,
    CLIENT_CANCELLED,
    UNKNOWN
}

/**
 * Result of classifying an error with recovery guidance.
 */
data class ClassifiedError(
    val category: ErrorCategory,
    val severity: ErrorSeverity,
    val isRetryable: Boolean,
    val suggestedBackoffMs: Long,
    val userMessage: String,
    val originalThrowable: Throwable? = null,
    val connectionHealth: dev.chungjungsoo.gptmobile.data.network.ConnectionHealth? = null,
    val probeAttempts: Int? = null,
    val errorCode: String = category.name
)

/**
 * Classifier to translate raw network, API, or runtime throwables into actionable classified errors.
 */
object ErrorClassification {

    fun classify(throwable: Throwable): ClassifiedError {
        val causes = mutableListOf<Throwable>()
        val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Throwable, Boolean>())
        var next: Throwable? = throwable
        while (next != null && causes.size < 16 && seen.add(next)) {
            causes += next
            next = next.cause
        }
        val msg = causes.joinToString(" ") { it.message.orEmpty() }.lowercase()
        val dnsFailure = causes.any { it is java.net.UnknownHostException } || "unable to resolve host" in msg || "dns_recovery" in msg
        val githubCode = dev.chungjungsoo.gptmobile.data.github.GitHubFailurePolicy.recordedCode(msg)
        val contract = ProviderContractFailure.find(msg)
        val gatewayAdmission = causes.filterIsInstance<dev.chungjungsoo.gptmobile.data.github.GatewayAdmissionException>().firstOrNull()
        val githubProfileSelection = causes.filterIsInstance<dev.chungjungsoo.gptmobile.data.context.GitHubProfileSelectionRejected>().firstOrNull()
        val githubCooldown = causes.filterIsInstance<dev.chungjungsoo.gptmobile.data.github.GitHubCooldownActive>().firstOrNull()
        val typedRecovery = causes.filterIsInstance<dev.chungjungsoo.gptmobile.data.agent.ProviderRecoveryFailure>().firstOrNull()
        val requestBytes = causes.filterIsInstance<dev.chungjungsoo.gptmobile.data.network.RequestByteLimitException>().firstOrNull()
        val recoveryCheckpointCode = causes.filterIsInstance<IllegalStateException>().mapNotNull { it.message }
            .firstOrNull { it in setOf("PROVIDER_WAIT_CHECKPOINT_CHANGED", "RESEARCH_RECOVERY_ACTION_CHANGED") }

        val localFailure = causes.firstNotNullOfOrNull { cause ->
            when (cause) {
                is dev.chungjungsoo.gptmobile.data.network.gateway.GatewayTurnRejected -> ErrorCategory.REQUEST_REJECTED to cause.reason.guidance
                is dev.chungjungsoo.gptmobile.data.network.gateway.GatewayReservationFailure -> ErrorCategory.LOCAL_STORAGE_FAILURE to cause.message.orEmpty()
                is dev.chungjungsoo.gptmobile.data.network.FreeAttachmentsRejected -> ErrorCategory.REQUEST_REJECTED to cause.message.orEmpty()
                is dev.chungjungsoo.gptmobile.data.network.QueueHttpRejection -> ErrorCategory.REQUEST_REJECTED to cause.rejection.message()
                is dev.chungjungsoo.gptmobile.data.network.QueueTerminalFailure -> when {
                    cause.remoteTerminal != true -> ErrorCategory.NETWORK_DISCONNECTED to "QUEUE_STREAM_DISCONNECTED: The saved reply and receipt are retained. This stream cannot resume automatically."
                    cause.quota -> ErrorCategory.BUDGET_RESTRICTED to "HOSTED_GENERATION_FAILED: Provider quota reached. This job cannot resume."
                    else -> ErrorCategory.REQUEST_REJECTED to "HOSTED_GENERATION_FAILED: This job cannot resume. No more specific reason is available for display."
                }
                is dev.chungjungsoo.gptmobile.data.context.DispatchPolicyChangedException -> ErrorCategory.POLICY_STALE to cause.recoveryMessage()
                is IllegalStateException -> when (cause.message?.substringBefore(':')?.take(64)) {
                    "DISPATCH_POLICY_CHANGED" -> ErrorCategory.POLICY_STALE to "DISPATCH_POLICY_CHANGED: Permissions changed. Review the saved job before continuing."
                    "QUEUE_RECEIPT_REVIEW_REQUIRED" -> ErrorCategory.REQUEST_REJECTED to "QUEUE_RECEIPT_REVIEW_REQUIRED: Review the saved job before starting another generation."
                    "QUEUE_RECEIPT_NOT_RESUMABLE" -> ErrorCategory.REQUEST_REJECTED to "QUEUE_RECEIPT_NOT_RESUMABLE: This job cannot be resumed. Start a new generation explicitly."
                    else -> null
                }
                else -> null
            }
        }

        return when {
            throwable is kotlinx.coroutines.CancellationException -> ClassifiedError(ErrorCategory.CLIENT_CANCELLED, ErrorSeverity.LOW, false, 0, "Request was cancelled.", throwable)
            localFailure != null -> ClassifiedError(localFailure.first, ErrorSeverity.MEDIUM, false, 0, localFailure.second, throwable)
            causes.any { it is android.database.sqlite.SQLiteException } -> ClassifiedError(
                ErrorCategory.LOCAL_STORAGE_FAILURE,
                ErrorSeverity.HIGH,
                false,
                0,
                "The app could not read or save local data. Check available device storage before trying again.",
                throwable
            )
            causes.any { it is kotlinx.serialization.SerializationException } -> ClassifiedError(
                ErrorCategory.SERIALIZATION_ERROR,
                ErrorSeverity.MEDIUM,
                false,
                0,
                "The app could not read the response format. Review the selected model and try again.",
                throwable
            )
            msg.contains("the provider declined this request under its content policy") -> ClassifiedError(
                ErrorCategory.CONTENT_POLICY_REFUSAL,
                ErrorSeverity.LOW,
                false,
                0,
                "The provider declined this request under its content policy. Edit the request before sending again.",
                throwable
            )
            "gateway_outcome_unknown" in msg -> ClassifiedError(ErrorCategory.REMOTE_OUTCOME_UNKNOWN, ErrorSeverity.HIGH, false, 0, "The gateway may already have performed actions. Reconcile the saved job and remote results before resuming; do not repeat this request.", throwable, errorCode = "GATEWAY_OUTCOME_UNKNOWN")
            dev.chungjungsoo.gptmobile.data.agent.ToolResultEnvelope.unknownOutcomeCodes.any { msg.contains(it.lowercase(java.util.Locale.ROOT)) } -> ClassifiedError(ErrorCategory.REMOTE_OUTCOME_UNKNOWN, ErrorSeverity.HIGH, false, 0, "A dispatched operation has an unknown outcome. Reconcile the exact saved result before another write; do not repeat the request.", throwable, errorCode = "RECONCILIATION_REQUIRED")
            gatewayAdmission != null -> ClassifiedError(ErrorCategory.REQUEST_REJECTED, ErrorSeverity.HIGH, false, 0, requireNotNull(gatewayAdmission.message), throwable, errorCode = "GATEWAY_${gatewayAdmission.reason.name}")
            typedRecovery != null -> ClassifiedError(ErrorCategory.REQUEST_REJECTED, ErrorSeverity.HIGH, false, 0, typedRecovery.event().message, throwable, errorCode = typedRecovery.code)
            recoveryCheckpointCode != null -> ClassifiedError(ErrorCategory.POLICY_STALE, ErrorSeverity.HIGH, false, 0, "$recoveryCheckpointCode: The saved recovery checkpoint changed. Reconcile the retained results and current task settings before resuming. Automatic retry has stopped; completed actions remain recorded.", throwable, errorCode = "POLICY_STALE")
            githubProfileSelection != null -> ClassifiedError(ErrorCategory.REQUEST_REJECTED, ErrorSeverity.MEDIUM, false, 0, requireNotNull(githubProfileSelection.message), throwable, errorCode = githubProfileSelection.errorCode)
            githubCooldown != null -> ClassifiedError(ErrorCategory.RATE_LIMIT_EXCEEDED, ErrorSeverity.MEDIUM, false, githubCooldown.delayMillis, requireNotNull(githubCooldown.message), throwable, errorCode = githubCooldown.errorCode)
            requestBytes != null -> ClassifiedError(ErrorCategory.REQUEST_REJECTED, ErrorSeverity.MEDIUM, false, 0, requireNotNull(requestBytes.message), throwable, errorCode = dev.chungjungsoo.gptmobile.data.network.RequestByteBudget.CODE)
            contract != null -> when (contract.code) {
                "OUTPUT_CAPACITY_EXCEEDED" -> ClassifiedError(
                    ErrorCategory.INVALID_OUTPUT_CAP,
                    ErrorSeverity.MEDIUM,
                    false,
                    0,
                    contract.message,
                    throwable,
                    errorCode = contract.code
                )
                "INPUT_CAPACITY_EXCEEDED", "CONTEXT_CAPACITY_EXCEEDED", "CONTEXT_BUDGET_EXCEEDED" -> ClassifiedError(
                    ErrorCategory.CONTEXT_WINDOW_EXCEEDED,
                    ErrorSeverity.MEDIUM,
                    false,
                    0,
                    contract.message,
                    throwable,
                    errorCode = contract.code
                )
                else -> ClassifiedError(ErrorCategory.REQUEST_REJECTED, ErrorSeverity.HIGH, false, 0, contract.message, throwable, errorCode = contract.code)
            }
            githubCode != null -> ClassifiedError(
                category = when {
                    githubCode == "AUTH_REQUIRED" -> ErrorCategory.AUTHENTICATION_FAILED
                    githubCode in setOf("PERMISSION_DENIED", "PERMISSION_REVOKED", "GITHUB_SSO_REQUIRED", "GITHUB_ENDPOINT_PERMISSION_REQUIRED") -> ErrorCategory.PERMISSION_REQUIRED
                    dev.chungjungsoo.gptmobile.data.github.GitHubFailurePolicy.isRateLimited(githubCode) -> ErrorCategory.RATE_LIMIT_EXCEEDED
                    githubCode == "GITHUB_TRANSIENT_SERVER" -> ErrorCategory.SERVICE_UNAVAILABLE
                    else -> ErrorCategory.REQUEST_REJECTED
                },
                severity = ErrorSeverity.MEDIUM,
                isRetryable = false,
                suggestedBackoffMs = 0,
                userMessage = dev.chungjungsoo.gptmobile.data.github.GitHubFailurePolicy.recoveryHint(githubCode),
                originalThrowable = throwable,
                errorCode = githubCode
            )
            causes.any { it is dev.chungjungsoo.gptmobile.data.network.LocalServiceUnavailableException } -> {
                val failure = causes.filterIsInstance<dev.chungjungsoo.gptmobile.data.network.LocalServiceUnavailableException>().first()
                ClassifiedError(
                    category = ErrorCategory.NETWORK_DISCONNECTED,
                    severity = ErrorSeverity.MEDIUM,
                    isRetryable = false,
                    suggestedBackoffMs = failure.retryAfterMillis,
                    userMessage = "LOCAL_SERVICE_UNREACHABLE: ${failure.health}; connection recovery stopped after ${failure.probeAttempts} checks. Verify the configured server and resume after connectivity recovers. HTTP/model readiness is unverified.",
                    originalThrowable = throwable,
                    connectionHealth = failure.health,
                    probeAttempts = failure.probeAttempts,
                    errorCode = "LOCAL_SERVICE_UNREACHABLE"
                )
            }
            "local_service_unreachable" in msg -> ClassifiedError(ErrorCategory.NETWORK_DISCONNECTED, ErrorSeverity.MEDIUM, false, 0, "Local connection recovery stopped. Verify the configured server and resume after connectivity recovers. HTTP/model readiness is unverified.", throwable, errorCode = "LOCAL_SERVICE_UNREACHABLE")
            "memory_stale" in msg || "memory changed before sending" in msg -> ClassifiedError(ErrorCategory.MEMORY_STALE, ErrorSeverity.MEDIUM, false, 0, "Memory changed before sending. Retry to prepare with current authorized memory, or disable recall for this profile and retry.", throwable)
            "policy_snapshot_" in msg -> ClassifiedError(ErrorCategory.SAVED_POLICY_UNAVAILABLE, ErrorSeverity.HIGH, false, 0, "The saved request policy is unavailable or could not be validated. Restore the original backup or start a new request. The app cannot safely resume using a replacement policy.", throwable)
            "research_attempt_superseded" in msg -> ClassifiedError(ErrorCategory.POLICY_STALE, ErrorSeverity.LOW, false, 0, "This queued request belongs to an earlier Research attempt. Continue from the current attempt; this request was not sent.", throwable)
            causes.any { it is dev.chungjungsoo.gptmobile.data.context.DispatchPolicyChangedException } -> {
                val fields = causes.filterIsInstance<dev.chungjungsoo.gptmobile.data.context.DispatchPolicyChangedException>().first().fields.joinToString(", ")
                ClassifiedError(ErrorCategory.POLICY_STALE, ErrorSeverity.MEDIUM, false, 0, "Request settings changed: $fields. Resume the unfinished task to revalidate saved results. Completed actions remain recorded.", throwable)
            }
            "policy_restricted" in msg || "no endpoints found matching your data policy" in msg -> ClassifiedError(ErrorCategory.PROVIDER_PRIVACY_RESTRICTED, ErrorSeverity.MEDIUM, false, 0, "No provider endpoint matches this model and your privacy requirements. Choose a compatible model or endpoint while keeping your existing privacy policy. Repeating this request unchanged will not help.", throwable)
            "research_configuration_changed" in msg || "dispatch_policy_changed" in msg || "profile_configuration_changed" in msg || "request_identity_changed" in msg -> ClassifiedError(ErrorCategory.POLICY_STALE, ErrorSeverity.MEDIUM, false, 0, "Permissions, budgets or profile settings changed. Review the settings and resume the saved task. Completed operations remain recorded.", throwable)
            "source_permission_revoked" in msg || "blocked_permission" in msg -> ClassifiedError(ErrorCategory.PERMISSION_REQUIRED, ErrorSeverity.MEDIUM, false, 0, "Saved evidence permission is missing. Restore its source/tool grants in Plugins/Tools and retry, or start a fresh request without protected evidence. Completed actions will not be replayed.", throwable)
            "admission_expired" in msg -> ClassifiedError(ErrorCategory.RESOURCE_DEADLINE, ErrorSeverity.MEDIUM, false, 0, "The accepted deadline expired while waiting for an inference resource. No provider request was dispatched. Resume when the resource is available.", throwable)
            causes.any { it is dev.chungjungsoo.gptmobile.data.localruntime.GgufInitializationTimeoutException } || "gguf_initialization_timeout" in msg || "load_deadline_exceeded" in msg || "gguf initialization timed out" in msg -> ClassifiedError(ErrorCategory.LOCAL_INITIALIZATION_FAILED, ErrorSeverity.HIGH, false, 0, "The local model did not finish initialization. Wait for worker cleanup, then retry with CPU or review the recorded initialization stage.", throwable)
            "reasoning_budget_exhausted" in msg || "combined_writer_stalled" in msg -> ClassifiedError(ErrorCategory.REASONING_BUDGET_EXHAUSTED, ErrorSeverity.MEDIUM, false, 0, "The provider used the output allowance for reasoning without delivering an answer. Review reasoning and output settings or choose another writer.", throwable)
            "no_visible_answer" in msg || "combined_empty_output" in msg -> ClassifiedError(ErrorCategory.NO_VISIBLE_ANSWER, ErrorSeverity.MEDIUM, false, 0, "The provider completed its response without a visible answer. Review its generation settings or choose another model before retrying.", throwable)
            "tool_choice_mismatch" in msg -> ClassifiedError(ErrorCategory.TOOL_CHOICE_MISMATCH, ErrorSeverity.MEDIUM, false, 0, "The provider attempted tool use even though this request did not allow it. Review the model's tool support and settings before retrying.", throwable)
            "provider_payload_error" in msg -> ClassifiedError(ErrorCategory.PROVIDER_PAYLOAD_ERROR, ErrorSeverity.MEDIUM, false, 0, "The provider returned a generation error inside a successful HTTP response. Review the provider error or choose another model.", throwable)
            isOutputProtocolFailure(msg) -> ClassifiedError(ErrorCategory.OUTPUT_PROTOCOL_INVALID, ErrorSeverity.MEDIUM, false, 0, "The writer returned an invalid or incomplete answer format. Usable passages are retained. Explicitly retry the writer or choose another one.", throwable)
            "research_output_budget_insufficient" in msg -> ClassifiedError(ErrorCategory.INVALID_OUTPUT_CAP, ErrorSeverity.MEDIUM, false, 0, "RESEARCH_OUTPUT_BUDGET_INSUFFICIENT: The admitted output allowance cannot hold this scientific artifact. Resume with smaller validated parts or a higher-capacity model.", throwable)
            "combined_output_allowance_changed" in msg -> ClassifiedError(ErrorCategory.INVALID_OUTPUT_CAP, ErrorSeverity.MEDIUM, false, 0, "The route reduced the frozen Combined answer allowance. The writer was not dispatched. Review the writer and output limits before starting another generation.", throwable)
            "output_capacity_exceeded" in msg || "invalid_output_cap" in msg -> ClassifiedError(ErrorCategory.INVALID_OUTPUT_CAP, ErrorSeverity.MEDIUM, false, 0, "The output allowance exceeds this route. Lower the profile output limit or retry with automatic limits; retain the full request for continuation.", throwable)
            Regex("(?i)\\b(?:http|status(?: code)?)\\s*[:=]?\\s*(?:409|422)\\b").containsMatchIn(msg) -> ClassifiedError(ErrorCategory.REQUEST_REJECTED, ErrorSeverity.MEDIUM, false, 0, "The provider rejected the request. Correct its saved validation error before retrying.", throwable)
            msg.contains("402") || msg.contains("budget or credit restriction") -> ClassifiedError(ErrorCategory.BUDGET_RESTRICTED, ErrorSeverity.HIGH, false, 0, "The provider reported a budget or credit restriction.", throwable)
            msg.contains("403") -> ClassifiedError(ErrorCategory.ACCESS_FORBIDDEN, ErrorSeverity.HIGH, false, 0, "HTTP 403: access forbidden. The provider's specific cause is unavailable.", throwable)
            throwable is CircuitBreakerOpenException -> ClassifiedError(
                category = ErrorCategory.CIRCUIT_BREAKER_OPEN,
                severity = ErrorSeverity.HIGH,
                isRetryable = false,
                suggestedBackoffMs = throwable.cooldownRemainingMs,
                userMessage = "Service temporarily unavailable due to high error rates. Please wait a moment before trying again.",
                originalThrowable = throwable
            )

            msg.contains("timeout") || msg.contains("timed out") || throwable is java.net.SocketTimeoutException -> ClassifiedError(
                category = ErrorCategory.NETWORK_TIMEOUT,
                severity = ErrorSeverity.MEDIUM,
                isRetryable = true,
                suggestedBackoffMs = 2_000L,
                userMessage = "Connection timed out. Retrying may resolve the issue.",
                originalThrowable = throwable
            )

            causes.any { it is java.io.IOException && it.message?.contains("connection reset", ignoreCase = true) == true } ->
                ClassifiedError(ErrorCategory.NETWORK_DISCONNECTED, ErrorSeverity.MEDIUM, true, 2_000L, "Connection reset before the response finished.", throwable)

            dnsFailure || msg.contains("network is unreachable") || causes.any { it is java.net.ConnectException } -> ClassifiedError(
                category = ErrorCategory.NETWORK_DISCONNECTED,
                severity = ErrorSeverity.MEDIUM,
                isRetryable = true,
                suggestedBackoffMs = 5_000L,
                userMessage = if (dnsFailure) "DNS resolution failed for this endpoint. Check its address and network DNS settings." else "This endpoint is unreachable. Check its address, service and network connection.",
                originalThrowable = throwable
            )

            msg.contains("429") || msg.contains("rate limit") || msg.contains("too many requests") -> ClassifiedError(
                category = ErrorCategory.RATE_LIMIT_EXCEEDED,
                severity = ErrorSeverity.HIGH,
                isRetryable = true,
                suggestedBackoffMs = 10_000L,
                userMessage = "Rate limit reached. Please wait a few moments before sending another message.",
                originalThrowable = throwable
            )

            msg.contains("401") || msg.contains("unauthorized") || msg.contains("invalid api key") -> ClassifiedError(
                category = ErrorCategory.AUTHENTICATION_FAILED,
                severity = ErrorSeverity.CRITICAL,
                isRetryable = false,
                suggestedBackoffMs = 0L,
                userMessage = "Authentication failed. Please verify your API key in Settings.",
                originalThrowable = throwable
            )

            msg.contains("maximum context length") || msg.contains("context_length_exceeded") || msg.contains("too many tokens") -> ClassifiedError(
                category = ErrorCategory.CONTEXT_WINDOW_EXCEEDED,
                severity = ErrorSeverity.MEDIUM,
                isRetryable = false,
                suggestedBackoffMs = 0L,
                userMessage = "Conversation context limit exceeded. Consider starting a new conversation or summarizing previous messages.",
                originalThrowable = throwable
            )

            msg.contains("500") || msg.contains("502") || msg.contains("503") || msg.contains("504") || msg.contains("overloaded") -> ClassifiedError(
                category = ErrorCategory.SERVICE_UNAVAILABLE,
                severity = ErrorSeverity.HIGH,
                isRetryable = true,
                suggestedBackoffMs = 5_000L,
                userMessage = "The AI service is currently experiencing issues. Retrying shortly.",
                originalThrowable = throwable
            )

            else -> ClassifiedError(
                category = ErrorCategory.UNKNOWN,
                severity = ErrorSeverity.MEDIUM,
                isRetryable = false,
                suggestedBackoffMs = 1_000L,
                userMessage = "The request stopped unexpectedly. Review the task details before retrying.",
                originalThrowable = throwable
            )
        }
    }
}
