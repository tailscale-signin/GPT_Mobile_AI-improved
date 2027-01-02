package dev.chungjungsoo.gptmobile.data.agent

internal enum class ProviderWaitWakeResult { COMPLETE, RETRY }

/** Settling an expired wait does not require permission to start foreground inference. */
internal suspend fun providerWaitWake(
    settleExpiredMemory: suspend () -> Boolean,
    canStart: () -> Boolean,
    resume: suspend () -> Unit
): ProviderWaitWakeResult {
    if (settleExpiredMemory()) return ProviderWaitWakeResult.COMPLETE
    if (!canStart()) return ProviderWaitWakeResult.RETRY
    resume()
    return ProviderWaitWakeResult.COMPLETE
}
