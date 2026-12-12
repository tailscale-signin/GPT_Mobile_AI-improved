package dev.chungjungsoo.gptmobile.data.localruntime

/** UNKNOWN is not a temperature measurement and sorts below observed thermal pressure. */
enum class DeviceThermalState { UNKNOWN, NORMAL, LIGHT, MODERATE, SEVERE, CRITICAL }

/** Missing readings stay missing in admission, presentation and exported measurements. */
data class DeviceHardwareState(
    val thermalState: DeviceThermalState = DeviceThermalState.UNKNOWN,
    val batteryPct: Int? = null,
    val isCharging: Boolean? = null,
    val isPowerSaveMode: Boolean? = null,
    val thermalHeadroom: Float? = null,
    val moderateThermalThreshold: Float? = null
) {
    val unavailableReadings: List<String>
        get() = buildList {
            if (thermalState == DeviceThermalState.UNKNOWN) add("temperature")
            if (batteryPct == null || batteryPct !in 0..100) add("battery level")
            if (isCharging == null) add("charging state")
            if (isPowerSaveMode == null) add("Battery Saver")
        }

    val telemetryAvailable: Boolean
        get() = thermalState != DeviceThermalState.UNKNOWN && batteryPct != null && batteryPct in 0..100 && isCharging != null && isPowerSaveMode != null

    val isThrottlingRequired: Boolean
        get() = thermalState >= DeviceThermalState.SEVERE ||
            thermalHeadroom?.let { it.isFinite() && it >= 1f } == true ||
            isPowerSaveMode == true ||
            (isCharging != true && batteryPct?.let { it in 0..15 } == true)

    val isModeratePressure: Boolean
        get() = thermalState == DeviceThermalState.MODERATE ||
            (isCharging != true && batteryPct?.let { it in 0..25 } == true) ||
            thermalHeadroom?.let { headroom ->
                moderateThermalThreshold?.let { threshold ->
                    headroom.isFinite() && threshold.isFinite() && threshold > 0f && threshold <= 1f && headroom >= threshold
                }
            } == true

    /** Optional preparation and measurements wait; explicit user requests keep their own admission. */
    val allowsOptionalWork: Boolean get() = telemetryAvailable && !isModeratePressure && !isThrottlingRequired

    fun summary(): String = "Thermal: ${thermalState.name.lowercase()} · Battery: ${batteryPct?.takeIf { it in 0..100 }?.let { "$it%" } ?: "unknown"} · " +
        when (isCharging) {
            true -> "charging"
            false -> "unplugged"
            null -> "charging unknown"
        } + " · Battery Saver: " +
        when (isPowerSaveMode) {
            true -> "on"
            false -> "off"
            null -> "unknown"
        }
}

data class AdaptiveThrottlingPolicy(
    val streamPublishIntervalMillis: Long,
    val topKReductionRatio: Float = 1.0f,
    val maxTokensClamp: Int? = null,
    val isCooperativeYieldAggressive: Boolean = false
)

/** UI cadence never changes the accepted sampling or context, including when sensors are absent. */
internal fun deviceThrottlingPolicy(hardware: DeviceHardwareState, isHighRamDevice: Boolean): AdaptiveThrottlingPolicy = when {
    hardware.isThrottlingRequired -> AdaptiveThrottlingPolicy(250L, isCooperativeYieldAggressive = true)
    hardware.isModeratePressure || !hardware.telemetryAvailable -> AdaptiveThrottlingPolicy(33L)
    else -> AdaptiveThrottlingPolicy(if (isHighRamDevice) 8L else 33L)
}

internal fun observedBatteryPercent(level: Int, scale: Int): Int? =
    if (scale > 0 && level in 0..scale) (level.toLong() * 100 / scale).toInt() else null
