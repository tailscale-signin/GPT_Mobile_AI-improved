package dev.chungjungsoo.gptmobile.data.network.gateway

import dev.chungjungsoo.gptmobile.data.model.EndpointLocality
import dev.chungjungsoo.gptmobile.data.network.ConnectionHealth
import dev.chungjungsoo.gptmobile.data.network.LocalServiceUnavailableException
import java.io.EOFException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.channels.UnresolvedAddressException
import java.security.cert.CertificateException
import java.util.Collections
import java.util.IdentityHashMap
import javax.net.ssl.SSLException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Capability-read evidence only. Never copy the endpoint, response, field path or exception message. */
internal object GatewayCapabilityFailureEvidence {
    const val FEATURE = "GATEWAY_CAPABILITY_EVIDENCE_V1"
    const val KIND = "gateway_capability_failure_kind"
    const val DECODE_REASON = "gateway_capability_decode_reason"
    const val COOLDOWN = "gateway_capability_cooldown"
    const val REQUESTED = "gateway_capability_requested_identity"
    const val WAIT_SCOPE = "gateway_capability_wait_scope"
    const val WAIT_INELIGIBLE = "gateway_capability_wait_ineligible"
    const val INITIAL_WAIT = "INITIAL_NEVER_DISPATCHED_WITH_BOUND_MODEL"
    val waitPrerequisites = setOf("BOUND_MODEL_REQUIRED", "PRIMARY_INVOCATION_REQUIRED")

    // The receiver's V1 report contract contains only the closed failure cause.
    // Wait ownership and route observations remain local runtime evidence.
    val reportFields = setOf(KIND, DECODE_REASON)
    val fields = reportFields + setOf(COOLDOWN, REQUESTED, WAIT_SCOPE, WAIT_INELIGIBLE)
    val codes = setOf("GATEWAY_CAPABILITY_UNAVAILABLE", "GATEWAY_ISOLATION_UNAVAILABLE")
    val kinds = setOf("CONNECT_TIMEOUT", "TIMEOUT", "DNS", "TLS", "CONNECTION", "CONNECTION_CLOSED", "HTTP_REJECTED", "DECODE_REJECTED", "ISOLATION_UNVERIFIED", "UNKNOWN")
    val decodeReasons = setOf("MALFORMED_JSON", "SCHEMA_MISMATCH", "NULL_NOT_ALLOWED", "EXPECTED_BOOLEAN", "EXPECTED_INTEGER", "EXPECTED_STRING", "EXPECTED_OBJECT", "MISSING_REQUIRED_FIELD", "EXPECTED_ARRAY")

    fun failureDetails(error: GatewayCapabilityDiscoveryException, partialOutput: Boolean): JsonObject = buildJsonObject {
        put("code", error.code)
        put("failed_stage", "connection_preflight")
        // The owning transport supplies dispatch facts. This preflight failure
        // cannot establish the outcome of earlier work in the retained run.
        put("repair", "CHECK_CONNECTION")
        put("retryable", false)
        put("request_replay_allowed", false)
        put("logical_continuation_allowed", false)
        put("partial_output_preserved", partialOutput)
        error.httpStatus?.let { put("http_status", it) }
        val identity = error.requestedIdentity
        put(WAIT_SCOPE, INITIAL_WAIT)
        identity?.takeIf(::validIdentity)?.let {
            put(REQUESTED, it)
            when {
                it["model_selection"] == JsonPrimitive("GATEWAY_DEFAULT") -> put(WAIT_INELIGIBLE, "BOUND_MODEL_REQUIRED")
                it["purpose"] != JsonPrimitive("primary") -> put(WAIT_INELIGIBLE, "PRIMARY_INVOCATION_REQUIRED")
            }
        }
        cooldown(error)?.let { observation ->
            val requested = identity?.takeIf(::validIdentity)?.let {
                dev.chungjungsoo.gptmobile.data.network.LocalServiceProbeIdentity(
                    text(it["route_digest"]).orEmpty(),
                    text(it["profile_digest"]),
                    "admission",
                    text(it["purpose"]) ?: "unspecified"
                )
            }
            put(COOLDOWN, observation.copy(requested = requested ?: observation.requested).json())
        }
        val kind = kind(error)
        put(KIND, kind)
        error.decodeReason?.takeIf { kind == "DECODE_REJECTED" && it in decodeReasons }?.let { put(DECODE_REASON, it) }
    }

    /** The shared route is already waiting out an earlier failed probe. */
    fun coolingDown(error: GatewayCapabilityDiscoveryException): Boolean = cooldown(error) != null

    private fun cooldown(error: GatewayCapabilityDiscoveryException) =
        generateSequence<Throwable>(error) { it.cause?.takeUnless { next -> next === it } }.take(16)
            .filterIsInstance<LocalServiceUnavailableException>().firstNotNullOfOrNull { it.cooldown }

    fun eligibleForWait(error: GatewayCapabilityDiscoveryException): Boolean {
        if (error.code != "GATEWAY_CAPABILITY_UNAVAILABLE") return false
        val failureKind = kind(error)
        if (failureKind == "HTTP_REJECTED") return error.httpStatus == 503
        return failureKind in setOf("CONNECT_TIMEOUT", "TIMEOUT", "DNS", "CONNECTION", "CONNECTION_CLOSED")
    }

    private fun kind(error: GatewayCapabilityDiscoveryException): String {
        if (error.code == "GATEWAY_ISOLATION_UNAVAILABLE") return "ISOLATION_UNVERIFIED"
        if (error.decodeReason in decodeReasons) return "DECODE_REJECTED"
        if (error.httpStatus in 400..599) return "HTTP_REJECTED"
        val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
        val causes = generateSequence<Throwable>(error) { it.cause }.takeWhile(seen::add).take(16).toList()
        return when {
            causes.any { it is SSLException || it is CertificateException } -> "TLS"
            causes.any { it is UnknownHostException || it is UnresolvedAddressException } -> "DNS"
            causes.any { it.javaClass.name == "io.ktor.client.network.sockets.ConnectTimeoutException" } -> "CONNECT_TIMEOUT"
            causes.any { it is SocketTimeoutException || it.javaClass.name in setOf("io.ktor.client.plugins.HttpRequestTimeoutException", "io.ktor.client.network.sockets.SocketTimeoutException") } -> "TIMEOUT"
            causes.any { it is EOFException } -> "CONNECTION_CLOSED"
            causes.any { it is ConnectException || it is NoRouteToHostException || it is SocketException } -> "CONNECTION"
            else -> {
                val local = causes.filterIsInstance<LocalServiceUnavailableException>().firstOrNull() ?: return "UNKNOWN"
                // A cached preflight failure may have no socket exception. It establishes a local
                // connectivity failure, without proving that GitHub or the Gateway received a request.
                when (local.health) {
                    ConnectionHealth.DNS_FAILED, ConnectionHealth.DNS_RECOVERY -> "DNS"
                    ConnectionHealth.TLS_FAILED -> "TLS"
                    ConnectionHealth.CONNECT_TIMEOUT -> "CONNECT_TIMEOUT"
                    ConnectionHealth.REQUEST_TIMEOUT, ConnectionHealth.STREAM_IDLE_TIMEOUT -> "TIMEOUT"
                    else -> "CONNECTION"
                }
            }
        }
    }

    fun valid(values: Map<String, JsonElement>): Boolean {
        if (fields.none { it in values }) return true
        val code = text(values["provider_failure_code"])
        val kind = text(values[KIND])
        if (code !in codes || kind !in kinds || (kind == "ISOLATION_UNVERIFIED") != (code == "GATEWAY_ISOLATION_UNAVAILABLE")) return false
        if (WAIT_SCOPE in values && values[WAIT_SCOPE] != JsonPrimitive(INITIAL_WAIT)) return false
        if (WAIT_INELIGIBLE in values && text(values[WAIT_INELIGIBLE]) !in waitPrerequisites) return false
        if (COOLDOWN in values && (values[COOLDOWN] as? JsonObject)?.let { dev.chungjungsoo.gptmobile.data.network.LocalServiceCooldownObservation.valid(it) } != true) return false
        if (REQUESTED in values && (values[REQUESTED] as? JsonObject)?.let(::validIdentity) != true) return false
        return DECODE_REASON !in values || kind == "DECODE_REJECTED" && text(values[DECODE_REASON]) in decodeReasons
    }

    fun retained(code: String, details: JsonObject?): Map<String, JsonElement> {
        val selected = details.orEmpty().filterKeys { it in fields }
        return selected.takeIf { valid(it + ("provider_failure_code" to JsonPrimitive(code))) }.orEmpty()
    }

    private fun validIdentity(value: JsonObject): Boolean =
        value["schema"] == JsonPrimitive("provider.prepared-route.v1") &&
            listOf("profile_digest", "route_digest", "requested_model_digest").all { text(value[it])?.matches(Regex("[a-f0-9]{64}")) == true } &&
            text(value["model_selection"]) in setOf("GATEWAY_DEFAULT", "EXPLICIT") &&
            ("destination" !in value || EndpointLocality.entries.any { it.name == text(value["destination"]) }) &&
            text(value["purpose"])?.matches(Regex("[a-zA-Z0-9_-]{1,100}")) == true &&
            value["evidence_scope"] == JsonPrimitive("PREPARED_NOT_DISPATCHED") &&
            (value["network_epoch"] as? JsonPrimitive)?.longOrNull?.let { it >= 0 } == true &&
            value.keys.all { it in setOf("schema", "profile_digest", "route_digest", "requested_model_digest", "model_selection", "destination", "purpose", "network_epoch", "evidence_scope") }

    private fun text(value: JsonElement?): String? = (value as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
}
