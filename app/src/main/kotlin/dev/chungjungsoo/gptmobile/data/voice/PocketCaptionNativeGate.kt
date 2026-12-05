package dev.chungjungsoo.gptmobile.data.voice

import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Caption models own independent CPU sessions. Serialize their allocation, inference and
 * retirement without occupying the speech gate: a slow alignment must never prevent the
 * synthesis owner from reading its next PCM packet or joining a retiring caption worker.
 * Each model retains its own lease, memory admission and operation ownership.
 */
internal object PocketCaptionNativeGate {
    private val lock = ReentrantLock(true)
    fun <T> exclusive(block: () -> T): T = lock.withLock(block)

    /** A superseded queued operation leaves without waiting for another model's native return. */
    fun <T> cancellable(checkActive: () -> Unit, phase: PocketCaptionWorkPhase, block: () -> T): T {
        while (true) {
            checkActive()
            if (lock.tryLock(25, TimeUnit.MILLISECONDS)) break
        }
        val observer = checkActive as? PocketCaptionWorkGuard
        var entered = false
        return try {
            checkActive()
            observer?.nativeEntered(phase)
            entered = true
            block()
        } finally {
            try {
                if (entered) observer?.nativeLeft()
            } finally {
                lock.unlock()
            }
        }
    }
}
