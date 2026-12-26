package dev.chungjungsoo.gptmobile.data.network.gateway

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.diagnostics.reportedModelIdentifier
import dev.chungjungsoo.gptmobile.data.github.GatewayChatProfilePolicy
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement

/** An explicit inference lock is inherited by child model requests. GitHub API reads are separate. */
internal class LocalGatewayTurn(private val uid: String, private val endpoint: String, private val model: String) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<LocalGatewayTurn> {
        fun eligible(profile: PlatformV2): Boolean = profile.compatibleType in setOf(ClientType.LLAMA, ClientType.OLLAMA, ClientType.CUSTOM) &&
            GatewayChatProfilePolicy.configured(profile) &&
            reportedModelIdentifier(profile.model) != null &&
            profile.model.lowercase() !in setOf("auto", "automatic")
    }

    fun requireProfile(profile: PlatformV2) {
        check(eligible(profile) && uid == profile.uid && endpoint == profile.apiUrl && model == profile.model) {
            "Local-only inference is locked to the selected Gateway profile, address and model. No substitute was sent."
        }
    }

    fun requireRoute(config: ProviderRequestConfig, requested: String) {
        check(
            config.gatewayExecutionTelemetry &&
                config.profileUid == uid &&
                config.apiUrl == endpoint &&
                requested == model &&
                config.freeProvider == null
        ) { "Local-only inference requires a compatible Gateway at the original address and the exact selected model. Update the Gateway or check this profile." }
    }
}

@Serializable
internal data class GatewayExecution(
    val version: Int,
    val gatewayId: String,
    val provider: String,
    val localBackend: Boolean,
    val state: String,
    val executionId: String? = null,
    val model: String? = null,
    val inputTokens: Long? = null,
    val outputTokens: Long? = null,
    val promptTps: Double? = null,
    val generationTps: Double? = null,
    val gpuPercent: Double? = null,
    val vramUsedMiB: Long? = null,
    val vramTotalMiB: Long? = null,
    val temperatureC: Double? = null,
    val powerW: Double? = null,
    /** A loopback URL can be a relay. Only the local-only contract checks local model weights. */
    val localOnly: Boolean = false
) {
    fun confirms(requested: String): Boolean = state == "VERIFIED" && !executionId.isNullOrBlank() && !model.isNullOrBlank() && (requested.isBlank() || model == requested)

    fun confirmsLocal(requested: String): Boolean = localBackend && localOnly && confirms(requested)

    companion object {
        private val codec = Json { ignoreUnknownKeys = true }
        private val identity = Regex("(?:gw_)?[0-9a-f]{32}")
        private val execution = Regex("[0-9a-f]{32}|[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")
        private val engine = Regex("[a-zA-Z0-9_. -]{1,64}")
        private val states = setOf("IDLE", "ADMITTED", "DISPATCHED", "VERIFIED", "MISMATCH", "UNVERIFIED", "FAILED")

        fun parse(body: String, requestId: String? = null, expectedGateway: String? = null): GatewayExecution? {
            if (body.length > 8192) return null
            val sample = runCatching {
                val payload = codec.parseToJsonElement(body) as? JsonObject ?: return null
                for (key in listOf("localBackend", "localOnly")) {
                    if (key in payload && payload[key] !in setOf(JsonPrimitive(true), JsonPrimitive(false))) return null
                }
                codec.decodeFromJsonElement<GatewayExecution>(payload)
            }.getOrNull() ?: return null
            with(sample) {
                if (version != 1 || !identity.matches(gatewayId) || !engine.matches(provider) || state !in states) return null
                if (expectedGateway != null && expectedGateway != gatewayId) return null
                if (state == "VERIFIED" && localOnly && !localBackend) return null
                if (executionId != null && !execution.matches(executionId)) return null
                if ((state != "IDLE" && executionId == null) || (requestId != null && executionId != requestId)) return null
                if (model != null && reportedModelIdentifier(model) == null) return null
                if (listOfNotNull(inputTokens, outputTokens, vramTotalMiB, vramUsedMiB).any { it < 0 }) return null
                if (vramUsedMiB != null && vramTotalMiB != null && vramUsedMiB > vramTotalMiB) return null
                if ((gpuPercent != null && gpuPercent !in 0.0..100.0) || (temperatureC != null && temperatureC !in -50.0..200.0)) return null
                if (listOfNotNull(promptTps, generationTps, powerW).any { !it.isFinite() || it < 0 }) return null
            }
            return sample
        }
    }
}

/** Ephemeral only. Keys are run and attempt IDs, never the model name or latest machine-wide request. */
internal object GatewayLiveExecutions {
    data class Attempt(val runId: String, val requested: String, val execution: GatewayExecution)
    private val values = MutableStateFlow<Map<String, Attempt>>(emptyMap())
    val active = values.asStateFlow()

    fun update(runId: String, requested: String, sample: GatewayExecution) {
        val id = sample.executionId ?: return
        values.update { it + (id to Attempt(runId, requested, sample)) }
    }

    fun remove(id: String) = values.update { it - id }
}
