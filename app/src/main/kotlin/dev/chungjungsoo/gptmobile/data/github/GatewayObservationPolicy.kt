package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.localruntime.DeviceHardwareState
import dev.chungjungsoo.gptmobile.data.localruntime.DeviceThermalState

/** Phone work observes durable server state; it never takes ownership of inference. */
internal object GatewayObservationPolicy {
    const val SLICE_MILLIS = 45_000L
    const val MAX_IMMEDIATE_RETRIES = 3
    const val NORMAL_INTERVAL_MILLIS = 60_000L
    const val CONSERVING_INTERVAL_MILLIS = 300_000L

    enum class Next { OBSERVED, RETRY, KEEP_CHECKPOINT }

    enum class Reason { READY, NETWORK_UNAVAILABLE, NETWORK_UNKNOWN, METERED_NETWORK, METERING_UNKNOWN, BATTERY_SAVER, DEVICE_PRESSURE, HARDWARE_UNKNOWN, FOREGROUND_ACTIVE, OBSERVER_ACTIVE, CADENCE }

    enum class Status { IDLE, OBSERVED, DEFERRED, FAILED }

    data class Decision(val reason: Reason, val nextCheckMillis: Long, val maxJobs: Int, val maxPages: Int, val sliceMillis: Long) {
        val allowed: Boolean get() = maxJobs > 0
    }

    data class Observation(val status: Status, val nextCheckMillis: Long, val reason: Reason = Reason.READY, val attempted: Int = 0, val failure: Exception? = null) {
        val pending: Boolean get() = status != Status.IDLE
        val observed: Boolean get() = status in setOf(Status.IDLE, Status.OBSERVED)
    }

    /** Accepted work still gets small status reads on metered networks or Battery Saver. */
    fun lowHeap(maximum: Long, allocated: Long, free: Long): Boolean {
        if (maximum <= 0 || allocated !in 0..maximum || free !in 0..allocated) return true
        return maximum - (allocated - free) < minOf(32L * 1024 * 1024, maximum / 8)
    }

    fun evaluate(routeAvailable: Boolean?, metered: Boolean?, hardware: DeviceHardwareState, lowMemory: Boolean = false): Decision {
        if (routeAvailable == true && lowMemory) return Decision(Reason.DEVICE_PRESSURE, CONSERVING_INTERVAL_MILLIS, 0, 0, 15_000L)
        val reason = when {
            routeAvailable == null -> Reason.NETWORK_UNKNOWN
            !routeAvailable -> Reason.NETWORK_UNAVAILABLE
            hardware.thermalState >= DeviceThermalState.SEVERE ||
                hardware.thermalHeadroom?.let { it.isFinite() && it >= 1f } == true ||
                hardware.isCharging == false &&
                hardware.batteryPct?.let { it in 0..5 } == true -> Reason.DEVICE_PRESSURE
            hardware.isPowerSaveMode == true -> Reason.BATTERY_SAVER
            hardware.isModeratePressure || hardware.isThrottlingRequired -> Reason.DEVICE_PRESSURE
            !hardware.telemetryAvailable -> Reason.HARDWARE_UNKNOWN
            metered == null -> Reason.METERING_UNKNOWN
            metered -> Reason.METERED_NETWORK
            else -> Reason.READY
        }
        val unavailable = routeAvailable != true ||
            hardware.thermalState >= DeviceThermalState.SEVERE ||
            hardware.thermalHeadroom?.let { it.isFinite() && it >= 1f } == true ||
            hardware.isCharging == false &&
            hardware.batteryPct?.let { it in 0..5 } == true
        return when {
            unavailable -> Decision(reason, CONSERVING_INTERVAL_MILLIS, 0, 0, 15_000L)
            reason != Reason.READY -> Decision(reason, CONSERVING_INTERVAL_MILLIS, 4, 1, 15_000L)
            else -> Decision(reason, NORMAL_INTERVAL_MILLIS, 16, 2, SLICE_MILLIS)
        }
    }

    fun deferred(reason: Reason) = Observation(Status.DEFERRED, CONSERVING_INTERVAL_MILLIS, reason)

    /** Visible surfaces stay responsive while automatic transfers conserve the phone's resources. */
    fun visibleInterval(observation: Observation, active: Boolean): Long = when {
        observation.reason == Reason.CADENCE -> observation.nextCheckMillis.coerceAtLeast(1)
        observation.reason == Reason.OBSERVER_ACTIVE -> if (active) 5_000L else 30_000L
        observation.status == Status.DEFERRED -> 60_000L
        observation.reason != Reason.READY -> if (active) 30_000L else 60_000L
        observation.status == Status.FAILED -> 30_000L
        else -> if (active) 5_000L else 30_000L
    }

    fun isActiveState(state: String?, acceptedOwner: Boolean = false, controlStatus: GatewayEngineeringControlPolicy.Status? = null): Boolean = when {
        state?.uppercase() in setOf("COMPLETED", "CANCELLED", "FAILED") -> false
        acceptedOwner && controlStatus == GatewayEngineeringControlPolicy.Status.PAUSED -> false
        controlStatus in setOf(GatewayEngineeringControlPolicy.Status.PAUSE_PENDING, GatewayEngineeringControlPolicy.Status.UNCONFIRMED) -> true
        else -> state == null || state.uppercase() in setOf("QUEUED", "ACCEPTED", "STARTING", "RUNNING", "PLAN", "READ", "IMPLEMENT", "REVIEW", "TEST", "COMMIT", "OPEN_PR", "CI", "WAIT_CI", "PROMOTE", "MERGE", "VERIFY", "CANCELLING")
    }

    /** Local resource deferral does not spend the transport failure retry allowance. */
    fun next(observation: Observation, runAttemptCount: Int): Next = when (observation.status) {
        Status.IDLE, Status.OBSERVED -> Next.OBSERVED
        Status.DEFERRED -> Next.KEEP_CHECKPOINT
        Status.FAILED -> next(false, runAttemptCount)
    }

    fun next(synchronized: Boolean, runAttemptCount: Int): Next = when {
        synchronized -> Next.OBSERVED
        runAttemptCount < MAX_IMMEDIATE_RETRIES -> Next.RETRY
        else -> Next.KEEP_CHECKPOINT
    }
}
