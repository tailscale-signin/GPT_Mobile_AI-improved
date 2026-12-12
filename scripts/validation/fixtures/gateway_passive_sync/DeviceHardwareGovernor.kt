package dev.chungjungsoo.gptmobile.data.localruntime

import android.content.Context

/** Sensor adapter port only. The production policy consumes the whole DeviceHardwareState. */
object DeviceHardwareGovernor {
    @Volatile var current = DeviceHardwareState()

    @Volatile var failure: Exception? = null
    fun inspectHardwareState(context: Context): DeviceHardwareState {
        failure?.let { throw it }
        return current
    }
}
