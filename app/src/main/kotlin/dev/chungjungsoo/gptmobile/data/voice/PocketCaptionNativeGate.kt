package dev.chungjungsoo.gptmobile.data.voice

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
}
