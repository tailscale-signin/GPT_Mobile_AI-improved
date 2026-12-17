package dev.chungjungsoo.gptmobile.data.repository

import dev.chungjungsoo.gptmobile.data.dto.ApiState
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Failures before dispatch carry their own cause without exposing credential material. */
internal enum class ProviderReadinessFailure(val guidance: String, val action: String) {
    PROVIDER_CONNECTION_MISSING("The selected provider connection is missing. Select or restore its connection in Settings.", "RESELECT_CONNECTION"),
    CREDENTIAL_REFERENCE_MISSING("The provider connection has no saved credential. Add a credential in Settings.", "REPLACE_CREDENTIAL"),
    CREDENTIAL_VAULT_UNAVAILABLE("Secure credential storage could not be read. Retry after secure storage is available or review the connection.", "RETRY_SECURE_STORAGE"),
    PROVIDER_CONFIGURATION_UNVERIFIED("The provider configuration could not be loaded. Review the connection settings before retrying.", "REVIEW_PROVIDER_SETTINGS")
}

internal class ProviderReadinessException(
    val reason: ProviderReadinessFailure,
    cause: Throwable? = null
) : IllegalStateException(reason.guidance, cause) {
    fun asApiError(runId: String): ApiState.Error = ApiState.Error(
        message = reason.guidance,
        errorCode = reason.name,
        failureDetails = buildJsonObject {
            put("run_id", runId)
            put("failed_stage", "provider_admission")
            put("dispatched", false)
            put("remote_acceptance", "NO")
            put("retryable", reason == ProviderReadinessFailure.CREDENTIAL_VAULT_UNAVAILABLE)
            put("resume_allowed", false)
            put("requires_reconciliation", false)
            put("recovery_action", reason.action)
        }
    )
}
