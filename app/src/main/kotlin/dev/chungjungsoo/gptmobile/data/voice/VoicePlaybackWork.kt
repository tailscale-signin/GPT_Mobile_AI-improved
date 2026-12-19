package dev.chungjungsoo.gptmobile.data.voice

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Advisory background-work yielding; this does not grant audio or inference ownership. */
internal object VoicePlaybackWork {
    private val owners = AtomicInteger()

    fun hasActiveWork(): Boolean = owners.get() > 0

    fun acquire(): AutoCloseable {
        owners.incrementAndGet()
        val closed = AtomicBoolean()
        return AutoCloseable {
            if (closed.compareAndSet(false, true)) {
                owners.decrementAndGet()
                dev.chungjungsoo.gptmobile.data.diagnostics.BackgroundPreparationSignal.changed()
            }
        }
    }
}
