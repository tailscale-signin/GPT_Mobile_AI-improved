package dev.chungjungsoo.gptmobile.data.localruntime

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log

object DeviceHardwareGovernor {
    private const val TAG = "DeviceHardwareGov"
    private const val HARDWARE_STATE_CACHE_MS = 2_000L
    private val forecastSampler = ThermalForecastSampler()

    @Volatile private var cachedHardwareState: DeviceHardwareState? = null

    @Volatile private var cachedHardwareStateAtMs: Long = Long.MIN_VALUE

    fun inspectHardwareState(context: Context): DeviceHardwareState {
        val now = SystemClock.elapsedRealtime()
        cachedHardwareState?.takeIf { now - cachedHardwareStateAtMs in 0 until HARDWARE_STATE_CACHE_MS }?.let { return it }
        return synchronized(this) {
            val lockedNow = SystemClock.elapsedRealtime()
            cachedHardwareState?.takeIf { lockedNow - cachedHardwareStateAtMs in 0 until HARDWARE_STATE_CACHE_MS }?.let { return@synchronized it }

            val thermalState = inspectThermalState(context)
            val (batteryPct, isCharging) = inspectBattery(context)
            val isPowerSaveMode = inspectPowerSaveMode(context)
            val forecast = forecastSampler.read(SystemClock.elapsedRealtime()) {
                val manager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                ThermalForecast(
                    headroom = manager?.getThermalHeadroom(10),
                    moderateThreshold = if (Build.VERSION.SDK_INT >= 35) {
                        runCatching { manager?.thermalHeadroomThresholds?.get(PowerManager.THERMAL_STATUS_MODERATE) }.getOrNull()
                    } else {
                        null
                    }
                )
            }

            DeviceHardwareState(
                thermalState = thermalState,
                batteryPct = batteryPct,
                isCharging = isCharging,
                isPowerSaveMode = isPowerSaveMode,
                thermalHeadroom = forecast.headroom,
                moderateThermalThreshold = forecast.moderateThreshold
            ).also {
                cachedHardwareState = it
                cachedHardwareStateAtMs = lockedNow
            }
        }
    }

    fun computeThrottlingPolicy(
        hardwareState: DeviceHardwareState,
        isHighRamDevice: Boolean
    ): AdaptiveThrottlingPolicy = deviceThrottlingPolicy(hardwareState, isHighRamDevice)

    private fun inspectThermalState(context: Context): DeviceThermalState {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                val status = powerManager?.currentThermalStatus ?: return DeviceThermalState.UNKNOWN
                return when (status) {
                    PowerManager.THERMAL_STATUS_NONE -> DeviceThermalState.NORMAL
                    PowerManager.THERMAL_STATUS_LIGHT -> DeviceThermalState.LIGHT
                    PowerManager.THERMAL_STATUS_MODERATE -> DeviceThermalState.MODERATE
                    PowerManager.THERMAL_STATUS_SEVERE -> DeviceThermalState.SEVERE
                    PowerManager.THERMAL_STATUS_CRITICAL,
                    PowerManager.THERMAL_STATUS_EMERGENCY,
                    PowerManager.THERMAL_STATUS_SHUTDOWN -> DeviceThermalState.CRITICAL
                    else -> DeviceThermalState.UNKNOWN
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed reading thermal status: ${e.message}")
            }
        }
        return DeviceThermalState.UNKNOWN
    }

    private fun inspectBattery(context: Context): Pair<Int?, Boolean?> {
        try {
            val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            val intent = context.registerReceiver(null, filter)
            if (intent != null) {
                val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
                val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                val isCharging = when (status) {
                    BatteryManager.BATTERY_STATUS_CHARGING, BatteryManager.BATTERY_STATUS_FULL -> true
                    BatteryManager.BATTERY_STATUS_DISCHARGING, BatteryManager.BATTERY_STATUS_NOT_CHARGING -> false
                    else -> null
                }
                val batteryPct = observedBatteryPercent(level, scale)
                return Pair(batteryPct, isCharging)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed reading battery state: ${e.message}")
        }
        return Pair(null, null)
    }

    private fun inspectPowerSaveMode(context: Context): Boolean? = try {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        powerManager?.isPowerSaveMode
    } catch (e: Exception) {
        null
    }

    /**
     * Enhanced hardware state inspection with additional diagnostics for QNN performance
     */
    fun inspectHardwareStateForQnn(context: Context): DeviceHardwareState {
        val baseState = inspectHardwareState(context)

        // Additional QNN-specific diagnostics
        val qnnReady = QnnEnvironment.isEnvironmentConfigured()
        Log.d(TAG, "QNN environment configured: $qnnReady")

        return baseState.copy(
            // Add any QNN-specific state if needed
        )
    }
}
