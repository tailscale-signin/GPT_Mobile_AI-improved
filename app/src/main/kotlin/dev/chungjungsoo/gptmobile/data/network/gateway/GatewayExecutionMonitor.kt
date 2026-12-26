package dev.chungjungsoo.gptmobile.data.network.gateway

import dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import dev.chungjungsoo.gptmobile.data.network.boundedMetadata
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.http.HttpStatusCode
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToJsonElement

/** A monitor owns exactly one physical POST. Observing it must never retry the POST. */
internal class GatewayExecutionMonitor private constructor(
    private val config: ProviderRequestConfig,
    private val requested: String,
    private val dispatch: RequestDispatchContext?,
    private val http: HttpClient,
    private val pairedRequests: GatewayPairedRequestSource?,
    private val strict: Boolean,
    logicalAttempt: String
) {
    private val id = UUID.randomUUID().toString()

    // The observation key only exists for this attempt and is never included in saved evidence.
    private val observationKey = UUID.randomUUID().toString().replace("-", "")

    @Volatile private var gateway: String? = null

    @Volatile private var acknowledged = false
    val headers = buildMap {
        // Identical prompts on different turns must not hit a previous generation's replay cache.
        // Existing delegated attempts keep their original identity across transport reconnects.
        if (config.extraHeaders.keys.none { it.equals("X-Gateway-Attempt-ID", true) }) {
            put("X-Gateway-Attempt-ID", logicalAttempt)
        }
        put("X-Nexus-Execution-ID", id)
        put("X-Nexus-Observation-Key", observationKey)
        if (strict) put("X-Nexus-Local-Only", "1")
    }

    fun acknowledge(server: String?) {
        acknowledged = server != null && server.matches(Regex("(?:gw_)?[a-f0-9]{32}")) && (gateway == null || gateway == server)
        if (acknowledged) gateway = server
        check(!strict || acknowledged) { "The selected Gateway did not acknowledge the local inference request." }
    }

    private suspend fun sample(): GatewayExecution? = try {
        withTimeoutOrNull(1_800L) {
            val signed = if (config.gatewayExclusiveLevel != null && config.requiresPairedGateway) {
                pairedRequests.ownerRequest(config, "GET", "/gateway/telemetry")
            } else {
                null
            }
            signed.withConnection {
                (signed?.http ?: http).prepareGet(signed?.endpoint ?: config.buildEndpoint("gateway/telemetry")) {
                    val auth = config.extraHeaders.filterKeys { key ->
                        key.equals("X-Gateway-Principal-ID", true) || key.equals("X-Gateway-Installation-ID", true)
                    }
                    (signed?.token ?: config.token)?.takeIf(String::isNotBlank)?.let { bearerAuth(it) }
                    (signed?.requestHeaders(auth) ?: auth).forEach { (key, value) -> header(key, value) }
                    header("X-Nexus-Execution-ID", id)
                    header("X-Nexus-Observation-Key", observationKey)
                    timeout { requestTimeoutMillis = 1_600L }
                }.execute { response ->
                    if (response.status == HttpStatusCode.OK) GatewayExecution.parse(response.boundedMetadata(8192), id, gateway) else null
                }
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private fun record(sample: GatewayExecution?) {
        val runId = dispatch?.diagnosticRunId ?: return
        if (sample == null || sample.state == "IDLE" || sample.executionId != id || (strict && !sample.localBackend)) {
            GatewayLiveExecutions.remove(id)
            return
        }
        val observation = when {
            sample.state == "VERIFIED" && !sample.confirms(requested) -> sample.copy(state = "MISMATCH")
            sample.state == "VERIFIED" && strict && !sample.confirmsLocal(requested) -> sample.copy(state = "UNVERIFIED")
            sample.state == "VERIFIED" && (!acknowledged || sample.gatewayId != gateway) -> sample.copy(state = "UNVERIFIED")
            else -> sample
        }
        GatewayLiveExecutions.update(runId, requested, observation)
        if (acknowledged && sample.gatewayId == gateway) dispatch.gatewayExecution = Json.encodeToJsonElement(observation)
    }

    suspend fun observe(send: suspend () -> Unit) = coroutineScope {
        val poll = launch {
            while (isActive) {
                delay(1_000L)
                record(sample())
            }
        }
        try {
            send()
            poll.cancelAndJoin()
            if (acknowledged) record(sample())
        } finally {
            withContext(NonCancellable) { poll.cancelAndJoin() }
            GatewayLiveExecutions.remove(id)
        }
    }

    companion object {
        suspend fun prepare(
            config: ProviderRequestConfig,
            requested: String,
            http: () -> HttpClient,
            pairedRequests: GatewayPairedRequestSource?,
            logicalAttempt: String
        ): GatewayExecutionMonitor? {
            val context = currentCoroutineContext()
            val lock = context[LocalGatewayTurn]
            val dispatch = context[RequestDispatchContext]
            dispatch?.gatewayExecution = null
            dispatch?.gatewayReceiptExpected = config.gatewayExecutionTelemetry
            lock?.requireRoute(config, requested)
            if (!config.gatewayExecutionTelemetry || (dispatch == null && lock == null)) return null
            val monitor = GatewayExecutionMonitor(config, requested, dispatch, http(), pairedRequests, lock != null, logicalAttempt)
            if (lock != null) {
                val idle = monitor.sample()
                check(idle?.localBackend == true && idle.state == "IDLE") {
                    "Local-only inference could not confirm a local Gateway backend. Check the selected Gateway. No prompt was sent."
                }
                monitor.gateway = idle.gatewayId
            }
            return monitor
        }
    }
}
