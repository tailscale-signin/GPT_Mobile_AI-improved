package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityObservation
import dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityStatus
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.context.isSelectedModelBlocker
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import java.net.URI

internal const val PROVIDER_ALLOWANCE_GUIDANCE = "Check this profile’s API quota, spending limits, account, project and key configuration, or choose another profile. Other replies and tool results remain saved."

internal enum class ProfileRecoveryKind {
    NONE,
    MODEL,
    REASONING,
    BILLING,
    SETTINGS,
    CHECKPOINT;

    val requiresModelRecheck: Boolean get() = this == MODEL || this == REASONING
}

internal fun profileRecoveryKind(category: String, details: String): ProfileRecoveryKind = when {
    ResponseStatusPolicy.setup(category) != null -> ProfileRecoveryKind.SETTINGS
    dev.chungjungsoo.gptmobile.data.github.ExecutionRecoveryGuidance.from(category, details)?.action == dev.chungjungsoo.gptmobile.data.github.ExecutionRecoveryGuidance.Action.SETTINGS -> ProfileRecoveryKind.SETTINGS
    dev.chungjungsoo.gptmobile.data.github.ExecutionRecoveryGuidance.from(category, details) != null -> ProfileRecoveryKind.CHECKPOINT
    category in setOf("BILLING_UNAVAILABLE", "SOURCE_PAYMENT_REQUIRED") || Regex("\\bBILLING_UNAVAILABLE\\b").containsMatchIn(details) -> ProfileRecoveryKind.BILLING
    dev.chungjungsoo.gptmobile.data.repository.ProviderReadinessFailure.entries.any { it.name == category } -> ProfileRecoveryKind.SETTINGS
    category == "GITHUB_TOOL_CONTEXT_BUDGET" -> ProfileRecoveryKind.SETTINGS
    category.isSelectedModelBlocker() -> ProfileRecoveryKind.MODEL
    Regex("\\bREASONING_(?:ON_UNSUPPORTED|OFF_UNSUPPORTED|CAPABILITY_[A-Z_]+)\\b").containsMatchIn(details) -> ProfileRecoveryKind.REASONING
    Regex("\\bGATEWAY_(?:REMOTE_SURFACE_NOT_ADMITTED|MISSING_SCOPE|TRANSPORT_IDENTITY_REQUIRED|IDENTITY_MISMATCH|UNSUPPORTED_CONTRACT|INVALID_RESPONSE|INVALID_CONNECTION|SOURCE_MISMATCH|HTTP_REJECTED)\\b").containsMatchIn(details) -> ProfileRecoveryKind.SETTINGS
    category in setOf("ROUTE_UNAVAILABLE", "SAMPLING_PARAMETER_REJECTED", "OUTPUT_LIMIT", "REASONING_BUDGET_EXHAUSTED") -> ProfileRecoveryKind.SETTINGS
    category in setOf("INCOMPATIBLE_CONFIGURATION", "ENDPOINT_RETIRED", "MODEL_UNAVAILABLE", "REQUEST_REJECTED", "POLICY_STALE", "DISPATCH_POLICY_CHANGED", "PRIVACY_CONFIGURATION", "AUTHENTICATION_FAILED", "ACCESS_FORBIDDEN") -> ProfileRecoveryKind.SETTINGS
    else -> ProfileRecoveryKind.NONE
}

/** A protocol-compatible proxy may have a different billing account. Never infer it from a name/model. */
internal fun profileBillingUrl(profile: PlatformV2?): String? {
    profile ?: return null
    val endpoint = runCatching { URI(profile.apiUrl) }.getOrNull() ?: return null
    if (!endpoint.scheme.equals("https", true) || endpoint.userInfo != null || endpoint.port !in setOf(-1, 443)) return null
    return when {
        profile.compatibleType == ClientType.ANTHROPIC && endpoint.host.equals("api.anthropic.com", true) -> "https://platform.claude.com/settings/billing"
        profile.compatibleType == ClientType.OPENAI && endpoint.host.equals("api.openai.com", true) -> "https://platform.openai.com/account/billing/overview"
        profile.compatibleType in setOf(ClientType.OPENROUTER, ClientType.OPENAI) && endpoint.host.equals("openrouter.ai", true) -> "https://openrouter.ai/settings/credits"
        else -> null
    }
}

data class ReasoningRecoveryUiState(
    val checking: Boolean = false,
    val requested: ReasoningMode? = null,
    val status: ReasoningCapabilityStatus? = null,
    val qualified: Boolean = false,
    val frozenRequest: Boolean = false,
    val qualifiedAtMillis: Long? = null,
    val routeVerified: Boolean? = null,
    val detailMessage: String? = null
)

internal data class ReasoningRecoveryRequest(val profile: PlatformV2, val mode: ReasoningMode, val requireRouteReady: Boolean = false)

/** Process-local proof only. A retained failure has no recorded configuration revision: restart requires recheck. */
internal class ReasoningRecoveryGate(private val now: () -> Long = System::currentTimeMillis) {
    private data class Proof(val request: ReasoningRecoveryRequest, val observation: ReasoningCapabilityObservation, val networkEpoch: Long)
    private val proofs = mutableMapOf<String, Proof>()

    fun record(attemptId: String, request: ReasoningRecoveryRequest, observation: ReasoningCapabilityObservation): Boolean {
        proofs.remove(attemptId)
        if ((request.requireRouteReady || request.mode != ReasoningMode.AUTO) && !observation.routeVerified) return false
        if (observation.profileUid != request.profile.uid || observation.model != request.profile.model || observation.requested != request.mode || !observation.permitsRequest) return false
        proofs[attemptId] = Proof(request, observation, dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.networkEpoch)
        return permits(attemptId, request)
    }

    fun permits(attemptId: String, request: ReasoningRecoveryRequest): Boolean {
        val proof = proofs[attemptId] ?: return false
        val age = now() - proof.observation.observedAtMillis
        return proof.request == request && proof.networkEpoch == dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.networkEpoch && proof.observation.permitsRequest && age in 0 until 20_000L
    }

    fun invalidate(attemptId: String) {
        proofs.remove(attemptId)
    }
}

@Composable
internal fun ProfileRecoveryActions(
    kind: ProfileRecoveryKind,
    profileName: String,
    state: ReasoningRecoveryUiState?,
    canManageBilling: Boolean,
    onSettings: () -> Unit,
    onBilling: () -> Unit,
    onRecheck: () -> Unit,
    onSwitchToAuto: () -> Unit,
    onRetry: () -> Unit,
    enabled: Boolean = true,
    failureDetail: String = "",
    failureCategory: String? = null,
    showSetupExplanation: Boolean = true,
    onInspectCheckpoint: (() -> Unit)? = null
) {
    val now by dev.chungjungsoo.gptmobile.presentation.common.freeProviderClock()
    val qualified = state?.qualified == true && state.qualifiedAtMillis?.let { now - it in 0 until 20_000L } == true
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        when (kind) {
            ProfileRecoveryKind.MODEL -> {
                if (state?.checking == true) {
                    Text("Checking the selected model…", style = MaterialTheme.typography.bodySmall)
                } else if (qualified) {
                    Text("The selected model is ready.", style = MaterialTheme.typography.bodySmall)
                }
                state?.detailMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                TextButton(onClick = onRecheck, enabled = enabled && state?.checking != true) { Text("Load and recheck model") }
                TextButton(onClick = onSettings, enabled = enabled) { Text("Choose model") }
                if (qualified) TextButton(onClick = onRetry, enabled = enabled && state?.checking != true) { Text("Retry with checked model") }
            }
            ProfileRecoveryKind.REASONING -> {
                val mode = state?.requested?.name?.lowercase()?.replaceFirstChar { it.uppercase() }
                Text(
                    when {
                        state?.checking == true -> "Checking ${mode ?: "reasoning"} support for this model and route…"
                        state?.status == ReasoningCapabilityStatus.SUPPORTED && qualified -> "${mode ?: "Reasoning"} support verified. Retry is available for this checked configuration."
                        state?.status == ReasoningCapabilityStatus.UNSUPPORTED -> "${mode ?: "This reasoning mode"} is unsupported by the current model and template."
                        state?.status == ReasoningCapabilityStatus.UNVERIFIED -> "Support could not be verified. The saved reasoning setting has not changed."
                        state?.qualified == true -> "The support check expired. Recheck the exact model and reasoning setting before retrying."
                        else -> "This saved failure has no recorded configuration identity. Recheck the exact model and reasoning setting before retrying."
                    },
                    style = MaterialTheme.typography.bodySmall
                )
                if (qualified && state?.routeVerified == false) Text("The selected reasoning setting is supported; the inference route is not verified as ready.", style = MaterialTheme.typography.bodySmall)
                if (state?.frozenRequest == true) Text("This turn keeps its accepted settings. Changing the profile applies to a new request; saved replies remain.", style = MaterialTheme.typography.bodySmall)
                state?.detailMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                TextButton(onClick = onRecheck, enabled = enabled && state?.checking != true) { Text("Recheck support for $profileName") }
                TextButton(onClick = onSettings, enabled = enabled) { Text("Change settings for $profileName") }
                if (state?.requested != ReasoningMode.AUTO) TextButton(onClick = onSwitchToAuto, enabled = enabled && state?.checking != true) { Text("Switch $profileName to Auto") }
                if (qualified) TextButton(onClick = onRetry, enabled = enabled && state?.checking != true) { Text("Retry checked configuration") }
            }
            ProfileRecoveryKind.BILLING -> {
                Text(PROVIDER_ALLOWANCE_GUIDANCE, style = MaterialTheme.typography.bodySmall)
                if (canManageBilling) TextButton(onClick = onBilling, enabled = enabled) { Text("Manage billing for $profileName") }
                TextButton(onClick = onSettings, enabled = enabled) { Text("Change settings for $profileName") }
            }
            ProfileRecoveryKind.SETTINGS -> {
                val advice = dev.chungjungsoo.gptmobile.data.github.ExecutionRecoveryGuidance.from(failureCategory, failureDetail)
                val setup = ResponseStatusPolicy.setup(failureCategory)
                if (setup == null || showSetupExplanation) {
                    Text(setup?.guidance ?: advice?.explanation ?: "Change the rejected configuration before starting a new request. Saved replies and tool results remain.", style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = onSettings, enabled = enabled) { Text("Change settings for $profileName") }
            }
            ProfileRecoveryKind.CHECKPOINT -> {
                val advice = dev.chungjungsoo.gptmobile.data.github.ExecutionRecoveryGuidance.from(failureCategory, failureDetail)
                Text(advice?.title ?: "Review saved work", style = MaterialTheme.typography.labelMedium)
                Text(advice?.explanation ?: "Inspect the retained task and its supported recovery action before continuing.", style = MaterialTheme.typography.bodySmall)
                onInspectCheckpoint?.let { inspect -> TextButton(onClick = inspect, enabled = enabled) { Text("Inspect saved task") } }
            }
            ProfileRecoveryKind.NONE -> Unit
        }
    }
}
