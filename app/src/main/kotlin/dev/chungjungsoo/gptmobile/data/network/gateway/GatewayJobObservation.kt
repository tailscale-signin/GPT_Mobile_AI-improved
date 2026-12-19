package dev.chungjungsoo.gptmobile.data.network.gateway

/**
 * Read-only local projection. Ages are measured since local receipt, not server task age.
 * A heartbeat proves liveness, never progress or completion; terminal describes the saved envelope, not success.
 */
data class GatewayJobObservation(
    val progressRevision: Int? = null,
    val generationHash: String? = null,
    val heartbeatAgeMillis: Long? = null,
    val progressAgeMillis: Long? = null,
    val waitReason: GatewayJobWaitReason = GatewayJobWaitReason.UNOBSERVED,
    val streamState: GatewayJobStreamState = GatewayJobStreamState.NOT_ATTEMPTED,
    val nextObservationDelayMillis: Long = 0,
    val nextObservationAtMillis: Long? = null,
    val resultReadDeferred: Boolean = false,
    val terminal: Boolean = false
)

enum class GatewayJobWaitReason { UNOBSERVED, READING, STREAMING, RETRY_AFTER, POLL_INTERVAL, TRANSPORT_BACKOFF, SAVED_RESULT, CLIENT_TOOL, TERMINAL, INVALIDATED, RESULT_EXPIRED }

enum class GatewayJobStreamState { NOT_ATTEMPTED, CONNECTING, ACTIVE, UNSUPPORTED, CAPABILITY_UNAVAILABLE, ENDED, LOST, SLICE_COMPLETE, CANCELLED, AUTHORITY_CHANGED }

/** A changed local authority cannot be treated as a recoverable network interruption. */
internal class GatewayJobObservationAuthorityException(cause: Exception) : IllegalStateException("The saved job connection or permission changed during observation.", cause)
