package dev.chungjungsoo.gptmobile.data.voice

import android.app.ActivityManager
import android.content.Context
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Download ownership and verified-file leases are shared with the existing speech installer. */
class PortugueseSpeechModelStore internal constructor(
    private val store: LocalVoiceModelStore,
    private val memoryCheck: () -> Unit = {},
    private val enhancedStore: LocalVoiceModelStore? = null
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
        },
        enhancedLocalStore(File(context.applicationContext.noBackupFilesDir, "voice-models"))
    )

    val state = store.state
    private val unavailableEnhanced = MutableStateFlow(
        LocalVoiceModelState(LocalVoiceModelStatus.NOT_INSTALLED, totalBytes = ENHANCED_TOTAL_BYTES)
    ).asStateFlow()
    val enhancedState: StateFlow<LocalVoiceModelState> get() = enhancedStore?.state ?: unavailableEnhanced
    fun stateForVoice(voiceId: String): StateFlow<LocalVoiceModelState> =
        if (PortugueseSpeechCatalog.model(voiceId) == PortugueseSpeechCatalog.Model.LEGACY) state else enhancedState

    fun isReady(voiceId: String = PortugueseSpeechCatalog.DEFAULT_VOICE): Boolean = selectedStore(voiceId)?.isInstalled() == true
    fun modelDirectory(voiceId: String = PortugueseSpeechCatalog.DEFAULT_VOICE): File = requireStore(voiceId).modelDirectory()
    suspend fun refresh(forceVerification: Boolean = false) {
        store.refresh(forceVerification)
        enhancedStore?.refresh(forceVerification)
    }
    suspend fun refreshVoice(voiceId: String, forceVerification: Boolean = false) = requireStore(voiceId).refresh(forceVerification)

    /** Optional verification must not steal a user's explicit download tap. */
    suspend fun install(voiceId: String = PortugueseSpeechCatalog.DEFAULT_VOICE) = requireStore(voiceId).install(waitForOwner = true)
    fun cancelInstall() {
        store.cancelInstall()
        enhancedStore?.cancelInstall()
    }
    suspend fun remove(voiceId: String = PortugueseSpeechCatalog.DEFAULT_VOICE) = requireStore(voiceId).remove()
    internal fun requireMemoryForLoad() = memoryCheck()

    internal fun acquire(voiceId: String = PortugueseSpeechCatalog.DEFAULT_VOICE): ModelLease? {
        val selected = selectedStore(voiceId) ?: return null
        return if (selected.acquireUse()) ModelLease(selected.modelDirectory(), selected::releaseUse) else null
    }

    private fun selectedStore(voiceId: String): LocalVoiceModelStore? =
        if (PortugueseSpeechCatalog.model(voiceId) == PortugueseSpeechCatalog.Model.LEGACY) store else enhancedStore

    private fun requireStore(voiceId: String): LocalVoiceModelStore =
        checkNotNull(selectedStore(voiceId)) { "The selected Portuguese voice pack is unavailable." }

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
        const val ENHANCED_MODEL_REVISION = "faba20309ed835125782d9fd72f70de0c0da9a63"
        const val ENHANCED_MODEL_SHA256 = "5e535a01cd7690cd7525e408257f6e304b9f0506705ba201f92c4331f584209a"
        const val ENHANCED_CONFIG_SHA256 = "1582809ad7c34321a9452a33fcaf743c1b9117e61fc0f82d6934a3a258b6413a"
        const val ENHANCED_TOTAL_BYTES = 41_293_058L

        // Conservative admission headroom, not a measured peak-RSS or device-performance claim.
        const val REQUIRED_AVAILABLE_BYTES = 384L * 1024 * 1024
        private const val MIRROR = "https://huggingface.co/joserui/tiny-voca-pt-pt/resolve/$MODEL_REVISION/"
        private const val ENHANCED_MIRROR = "https://huggingface.co/joserui/tiny-voca-pt-pt/resolve/$ENHANCED_MODEL_REVISION/"

        internal val MODEL_ASSETS = listOf(
            LocalVoiceAsset(MODEL_FILE, 21_368_660L, MODEL_SHA256, listOf(MIRROR + "onnx/model.onnx")),
            LocalVoiceAsset("config.json", 679L, CONFIG_SHA256, listOf(MIRROR + "config.json")),
            LocalVoiceAsset("MODEL_CARD.md", 4_347L, "aa8953c5b1f67d42274c0b75d7e9bac6918a96716cd81f0004a599ef01af06dd", listOf(MIRROR + "README.md"))
        )
        internal val ENHANCED_MODEL_ASSETS = listOf(
            LocalVoiceAsset(MODEL_FILE, 41_277_639L, ENHANCED_MODEL_SHA256, listOf(ENHANCED_MIRROR + "onnx/tiny-voca-pt-pt-2.1.onnx")),
            LocalVoiceAsset("config.json", 1_945L, ENHANCED_CONFIG_SHA256, listOf(ENHANCED_MIRROR + "onnx/tiny-voca-pt-pt-2.1.json")),
            LocalVoiceAsset("MODEL_CARD.md", 13_474L, "8261ef7629cd3006340e2495dbe468027f5d2f06472855f525ee27ec8fd9e865", listOf(ENHANCED_MIRROR + "README.md"))
        )

        internal fun modelSha256(voiceId: String): String =
            if (PortugueseSpeechCatalog.model(voiceId) == PortugueseSpeechCatalog.Model.LEGACY) MODEL_SHA256 else ENHANCED_MODEL_SHA256

        internal fun localStore(root: File, sourceFactory: () -> LocalVoiceAssetSource = { HttpsVoiceAssetSource() }): LocalVoiceModelStore =
            LocalVoiceModelStore(
                root = File(root, "portuguese-speech-$MODEL_SHA256"),
                assets = MODEL_ASSETS,
                revision = "${PortugueseSpeechCatalog.IMPLEMENTATION_ID}:$MODEL_REVISION:$CONFIG_SHA256",
                sourceFactory = sourceFactory
            )

        internal fun enhancedLocalStore(root: File, sourceFactory: () -> LocalVoiceAssetSource = { HttpsVoiceAssetSource() }): LocalVoiceModelStore =
            LocalVoiceModelStore(
                root = File(root, "portuguese-speech-$ENHANCED_MODEL_SHA256"),
                assets = ENHANCED_MODEL_ASSETS,
                revision = "${PortugueseSpeechCatalog.ENHANCED_IMPLEMENTATION_ID}:$ENHANCED_MODEL_REVISION:$ENHANCED_CONFIG_SHA256",
                sourceFactory = sourceFactory
            )
    }
}
