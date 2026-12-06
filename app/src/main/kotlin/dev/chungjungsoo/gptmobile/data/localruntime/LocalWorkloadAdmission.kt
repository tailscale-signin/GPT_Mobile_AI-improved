package dev.chungjungsoo.gptmobile.data.localruntime

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import dev.chungjungsoo.gptmobile.data.diagnostics.JavaHeapWorkGate

internal enum class LocalAdmissionReason { THERMAL, MEMORY, PRESSURE, TELEMETRY_UNAVAILABLE, RECOVERING }
internal data class LocalAdmissionRejection(val reason: LocalAdmissionReason, val message: String, val recoveryCause: LocalAdmissionReason? = null, val remainingMillis: Long? = null)

/** Main-process admission owns optional work. Native contexts are never silently resized. */
class LocalWorkloadAdmission(private val clock: () -> Long = SystemClock::elapsedRealtime) {
    private var recoveredAt: Long? = null
    private var recoveringFromPressure = false
    private var recoveryCause: LocalAdmissionReason? = null
    private var recoveryDetail: String = ""

    fun rejection(hardware: DeviceHardwareState, availableBytes: Long?, requiredBytes: Long, reserveBytes: Long, optional: Boolean): String? =
        evaluate(hardware, availableBytes, requiredBytes, reserveBytes, optional)?.message

    @Synchronized
    internal fun evaluate(hardware: DeviceHardwareState, availableBytes: Long?, requiredBytes: Long, reserveBytes: Long, optional: Boolean, javaReservedBytes: Long = JavaHeapWorkGate.reservedBytes): LocalAdmissionRejection? {
        if (hardware.thermalState >= DeviceThermalState.SEVERE || hardware.thermalHeadroom?.let { it.isFinite() && it >= 1f } == true) {
            recoveredAt = null
            recoveringFromPressure = true
            recoveryCause = LocalAdmissionReason.THERMAL
            recoveryDetail = "thermal=${hardware.thermalState}; headroom=${hardware.thermalHeadroom}"
            return LocalAdmissionRejection(LocalAdmissionReason.THERMAL, "Device is too hot for a new local request. Let it cool and retry.")
        }
        val unreservedBytes = unreservedLocalMemoryBytes(availableBytes, javaReservedBytes)
        if (LocalMemoryBudget(requiredBytes, reserveBytes, unreservedBytes).hasShortfall) {
            recoveredAt = null
            recoveringFromPressure = true
            recoveryCause = LocalAdmissionReason.MEMORY
            recoveryDetail = "availableBytes=$availableBytes; javaReservedBytes=$javaReservedBytes; effectiveAvailableBytes=$unreservedBytes; requiredBytes=$requiredBytes; reserveBytes=$reserveBytes"
            return LocalAdmissionRejection(LocalAdmissionReason.MEMORY, "Not enough available memory for this model and context. Release another model or choose a smaller profile.")
        }
        if (!optional) return null
        if (!hardware.telemetryAvailable || availableBytes == null) {
            recoveredAt = null
            recoveringFromPressure = true
            recoveryCause = LocalAdmissionReason.TELEMETRY_UNAVAILABLE
            recoveryDetail = (hardware.unavailableReadings + listOfNotNull("available memory".takeIf { availableBytes == null })).joinToString(", ")
            return LocalAdmissionRejection(LocalAdmissionReason.TELEMETRY_UNAVAILABLE, "Optional local work is waiting for device readings: $recoveryDetail. Refresh hardware readings and retry.")
        }
        if (hardware.isModeratePressure || hardware.isThrottlingRequired) {
            recoveredAt = null
            recoveringFromPressure = true
            recoveryCause = LocalAdmissionReason.PRESSURE
            recoveryDetail = listOfNotNull("thermal=${hardware.thermalState}".takeIf { hardware.isModeratePressure }, "Battery Saver".takeIf { hardware.isPowerSaveMode == true }, "battery=${hardware.batteryPct}%; unplugged".takeIf { hardware.isCharging == false && hardware.batteryPct?.let { it <= 25 } == true }, "headroom=${hardware.thermalHeadroom}").joinToString("; ")
            return LocalAdmissionRejection(LocalAdmissionReason.PRESSURE, "Optional local work is paused under device pressure: $recoveryDetail")
        }
        if (!recoveringFromPressure) return null
        val now = clock()
        val since = recoveredAt ?: now.also { recoveredAt = it }
        val remaining = (30_000 - (now - since).coerceAtLeast(0)).coerceAtLeast(0)
        if (remaining > 0) return LocalAdmissionRejection(LocalAdmissionReason.RECOVERING, "Waiting for stable device headroom: ${(remaining + 999) / 1000}s remaining; cause=$recoveryCause ($recoveryDetail)", recoveryCause, remaining)
        recoveringFromPressure = false
        return null
    }

    companion object {
        fun memorySnapshot(context: Context): LocalSystemMemorySnapshot? {
            val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return null
            val memory = ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
            JavaHeapWorkGate.observeSystemHeadroom((memory.availMem - memory.threshold).coerceAtLeast(0))
            return LocalSystemMemorySnapshot(memory.availMem, memory.totalMem, memory.threshold, memory.lowMemory)
        }

        fun availableMemory(context: Context): Long? {
            val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return null
            val memory = ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
            JavaHeapWorkGate.observeSystemHeadroom((memory.availMem - memory.threshold).coerceAtLeast(0))
            return memory.availMem
        }
    }
}
