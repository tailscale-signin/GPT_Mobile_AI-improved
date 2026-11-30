package dev.chungjungsoo.gptmobile.data.voice

import android.app.ActivityManager
import android.content.Context
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** Download ownership and verified-file leases are shared with the existing speech installer. */
class PortugueseSpeechModelStore internal constructor(
    private val store: LocalVoiceModelStore,
    private val memoryCheck: () -> Unit = {}
) {
    constructor(context: Context) : this(
        localStore(File(context.applicationContext.noBackupFilesDir, "voice-models")),
        {
            val manager = context.applicationContext.getSystemService(ActivityManager::class.java)
            if (manager != null) {
                val info = ActivityManager.MemoryInfo()
                manager.getMemoryInfo(info)
                check(!info.lowMemory && (info.availMem <= 0 || info.availMem >= REQUIRED_AVAILABLE_BYTES)) {
                    "There is not enough free memory to load Portuguese speech. Close another large model and try again."
                }
            }
        }
    )

    val state = store.state
    fun isReady(): Boolean = store.isInstalled()
    fun modelDirectory(): File = store.modelDirectory()
    suspend fun refresh(forceVerification: Boolean = false) = store.refresh(forceVerification)

    /** Optional verification must not steal a user's explicit download tap. */
    suspend fun install() = store.install(waitForOwner = true)
    fun cancelInstall() = store.cancelInstall()
    suspend fun remove() = store.remove()
    internal fun requireMemoryForLoad() = memoryCheck()

    internal fun acquire(): ModelLease? =
        if (store.acquireUse()) ModelLease(store.modelDirectory(), store::releaseUse) else null

    internal class ModelLease(val directory: File, private val release: () -> Unit) : AutoCloseable {
        private val closed = AtomicBoolean()
        override fun close() {
            if (closed.compareAndSet(false, true)) release()
        }
    }

    companion object {
        const val MODEL_NAME = "Portuguese voices"
        const val MODEL_REVISION = "9d547821151d1f009eada6f49b5be73af77ae245"
        const val MODEL_FILE = "model.onnx"
        const val MODEL_SHA256 = "bf12f20419b6485d986063348c497ad99bc0bf3d64339c8429e3c078ed0abf88"
        const val CONFIG_SHA256 = "55bda62f6e259a346d865f143af0e020cc21a5f9144adfcded553a1c4d753913"
        const val TOTAL_BYTES = 21_373_686L

        // Conservative admission headroom, not a measured peak-RSS or device-performance claim.
        const val REQUIRED_AVAILABLE_BYTES = 384L * 1024 * 1024
        private const val MIRROR = "https://huggingface.co/joserui/tiny-voca-pt-pt/resolve/$MODEL_REVISION/"

        internal val MODEL_ASSETS = listOf(
            LocalVoiceAsset(MODEL_FILE, 21_368_660L, MODEL_SHA256, listOf(MIRROR + "onnx/model.onnx")),
            LocalVoiceAsset("config.json", 679L, CONFIG_SHA256, listOf(MIRROR + "config.json")),
            LocalVoiceAsset("MODEL_CARD.md", 4_347L, "aa8953c5b1f67d42274c0b75d7e9bac6918a96716cd81f0004a599ef01af06dd", listOf(MIRROR + "README.md"))
        )

        internal fun localStore(root: File, sourceFactory: () -> LocalVoiceAssetSource = { HttpsVoiceAssetSource() }): LocalVoiceModelStore =
            LocalVoiceModelStore(
                root = File(root, "portuguese-speech-$MODEL_SHA256"),
                assets = MODEL_ASSETS,
                revision = "${PortugueseSpeechCatalog.IMPLEMENTATION_ID}:$MODEL_REVISION:$CONFIG_SHA256",
                sourceFactory = sourceFactory
            )
    }
}
