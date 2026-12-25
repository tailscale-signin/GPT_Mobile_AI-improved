package dev.chungjungsoo.gptmobile.data.readiness

object StartupRecoveryGate {
    suspend fun await() = Unit
    suspend fun awaitReady() = Unit
}
