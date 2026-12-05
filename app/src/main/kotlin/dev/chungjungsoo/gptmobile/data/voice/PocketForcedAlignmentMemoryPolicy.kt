package dev.chungjungsoo.gptmobile.data.voice

import android.app.ActivityManager
import android.content.Context

/** Admission reserves for CPU alignment, not an Android peak-memory measurement. */
internal class PocketForcedAlignmentMemoryPolicy(context: Context) {
    private val application = context.applicationContext

    fun admit(resident: Boolean): Boolean = runCatching {
        val manager = application.getSystemService(ActivityManager::class.java) ?: return false
        val info = ActivityManager.MemoryInfo()
        manager.getMemoryInfo(info)
        canAlign(info.availMem, info.lowMemory, resident)
    }.getOrDefault(false)

    companion object {
        private const val MIB = 1024L * 1024
        const val LOAD_RESERVE_BYTES = 1536 * MIB
        const val RESIDENT_RESERVE_BYTES = 384 * MIB

        // Missing or invalid observations cannot establish capacity. The larger
        // load reserve includes transient ORT graph/weight copies alongside TTS.
        fun canAlign(availableBytes: Long?, lowMemory: Boolean, resident: Boolean): Boolean =
            !lowMemory && availableBytes != null && availableBytes >= if (resident) RESIDENT_RESERVE_BYTES else LOAD_RESERVE_BYTES
    }
}
