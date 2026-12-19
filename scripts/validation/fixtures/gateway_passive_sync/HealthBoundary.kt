package dev.chungjungsoo.gptmobile.data.network

import java.util.concurrent.atomic.AtomicLong

enum class ConnectionHealth { UNKNOWN }
object LocalServiceHealth {
    private val epoch = AtomicLong()
    val networkEpoch: Long get() = epoch.get()

    fun networkChanged() {
        epoch.incrementAndGet()
    }

    fun classify(failure: Exception) = ConnectionHealth.UNKNOWN
}
