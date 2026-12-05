package dev.chungjungsoo.gptmobile.data.voice

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Serializes native inference, stream teardown and model construction; idle resident models may coexist. */
internal object VoiceNativeEngineGate {
    private val lock = ReentrantLock(true)
    val hasActiveWork: Boolean get() = lock.isLocked || lock.hasQueuedThreads()
    fun <T> exclusive(block: () -> T): T = try {
        lock.withLock(block)
    } finally {
        dev.chungjungsoo.gptmobile.data.diagnostics.BackgroundPreparationSignal.changed()
    }
}
