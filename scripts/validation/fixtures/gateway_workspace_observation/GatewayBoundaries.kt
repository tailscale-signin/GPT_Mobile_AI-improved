package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** DTO dependencies not exercised by these tests; request/job/binding declarations are exact source slices. */
@Serializable enum class GitHubEngineeringMemoryMode { HYBRID }

@Serializable enum class GitHubContextVariant { DEFAULT }

@Serializable enum class GitHubNextActionMode { DEFAULT }

@Serializable class GatewayEngineeringBudget

@Serializable class GitHubDraftRepair

@Serializable class GitHubSamplingSettings

@Serializable class GatewayExecutionBudgetReceipt

@Serializable class GatewayJobRetry

@Serializable class GatewayContinuousProgress

@Serializable class GatewayExecutionSelection

@Serializable class GatewayEngineeringBudgetSelection

@Serializable class GatewayPullRequestAdoption

@Serializable data class GatewayExecutionAdmission(val binding: JsonObject, val evidence: JsonObject = JsonObject(emptyMap())) {
    val bindingId: String get() = error("New-job admission is outside this host route fixture")
    fun verify(selection: GatewayExecutionSelection): Unit = error("New-job admission is outside this host route fixture")
}

@Serializable data class GitHubConversationContext(val connectionUid: String, val owner: String, val repo: String, val ref: String, val mainProfileUid: String)

/** Route/profile and local Room-binding lookups are explicit boundary ports, never HTTP implementations. */
internal data class GatewayJobRoute(val configurationRevision: String?)
class GatewayJobRepository(var configurationRevision: String? = "b".repeat(64)) {
    var available = true
    var expectedProfile = "original-profile"
    var expectedEndpoint = "http://gateway/v1"
    var reads = 0
    internal suspend fun originalRoute(profileUid: String, endpoint: String): GatewayJobRoute {
        reads++
        check(available && profileUid == expectedProfile && endpoint == expectedEndpoint)
        return GatewayJobRoute(configurationRevision)
    }
}
class GatewayHistoryUnsupported(surface: GatewayAdmissionSurface, status: Int, direct: Boolean) : GatewayAdmissionException(GatewayAdmissionReason.UNSUPPORTED_CONTRACT, status, null, surface)
class GatewayCursorExpired(surface: GatewayAdmissionSurface, status: Int, code: String?) : GatewayAdmissionException(GatewayAdmissionReason.CURSOR_EXPIRED, status, code, surface)
