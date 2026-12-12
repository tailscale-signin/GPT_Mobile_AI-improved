package dev.chungjungsoo.gptmobile.data.network

import java.util.concurrent.atomic.AtomicLong

/** Network epoch is a declared host event port; production control freshness executes unchanged. */
object LocalServiceHealth {
    private val epoch = AtomicLong()
    val networkEpoch: Long get() = epoch.get()
    fun networkChanged() {
        epoch.incrementAndGet()
    }
}
