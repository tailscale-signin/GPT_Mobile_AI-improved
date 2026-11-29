package dev.chungjungsoo.gptmobile.data.voice

import android.content.Context
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/** Verified acoustic weights are independent of the microphone and legacy English caption packs. */
class PocketForcedAlignmentModelStore internal constructor(private val store: LocalVoiceModelStore) {
    constructor(context: Context) : this(
        localStore(File(context.applicationContext.noBackupFilesDir, "voice-models"))
    )

    val state = store.state
    fun isReady(): Boolean = store.isInstalled()
    fun modelDirectory(): File = store.modelDirectory()
    suspend fun refresh(forceVerification: Boolean = true) = store.refresh(forceVerification)
    suspend fun refreshIfIdle(forceVerification: Boolean = true): Boolean = store.refreshIfIdle(forceVerification)
    suspend fun install() = store.install(waitForOwner = false)
    suspend fun remove() = store.remove()
    fun cancelInstall() = store.cancelInstall()

    internal fun acquire(): ModelLease? =
        if (store.acquireUse()) ModelLease(store.modelDirectory(), store::releaseUse) else null

    internal class ModelLease(val directory: File, private val release: () -> Unit) : AutoCloseable {
        private val closed = AtomicBoolean()
        override fun close() {
            if (closed.compareAndSet(false, true)) release()
        }
    }

    companion object {
        const val IMPLEMENTATION_ID = "omnilingual-ctc-v2-known-text-v1"
        const val MODEL_NAME = "Multilingual word alignment"
        const val MODEL_REVISION = "2f9e1a61183194f4902b340bc70cac619977dea7"
        const val MODEL_FILE = "model.int8.onnx"
        const val TOKENS_FILE = "tokens.txt"
        const val MODEL_SHA256 = "41c9f319e8e157514be67a3d06e16a16bbae8d4fef5dc94849e4aec395b3bd82"
        const val TOKENS_SHA256 = "7d99997ef207ff14c2cfe825f2aa037528ea250113cc3c6392bfe49326884ba6"
        const val TOTAL_BYTES = 328_184_981L
        private const val MIRROR = "https://huggingface.co/clairemcw/omnilingual-asr-300M-ctc-v2-int8/resolve/$MODEL_REVISION/"
        val SUPPORTED_LANGUAGES: Set<String> = setOf("en", "fr", "de", "es", "it", "pt", "nl")

        fun supportsLanguage(tag: String): Boolean =
            Locale.forLanguageTag(tag.replace('_', '-')).language in SUPPORTED_LANGUAGES

        internal fun localStore(
            root: File,
            sourceFactory: () -> LocalVoiceAssetSource = { HttpsVoiceAssetSource() }
        ): LocalVoiceModelStore = LocalVoiceModelStore(
            root = File(root, "pocket-forced-captions-$MODEL_SHA256"),
            assets = MODEL_ASSETS,
            revision = "$IMPLEMENTATION_ID:$MODEL_REVISION:$TOKENS_SHA256",
            sourceFactory = sourceFactory
        )

        // Publisher LFS identities and token bytes independently verified before integration.
        // Apache-2.0 weights; provenance and attribution are recorded in docs/licenses.
        internal val MODEL_ASSETS = listOf(
            LocalVoiceAsset(MODEL_FILE, 328_094_351L, MODEL_SHA256, listOf(MIRROR + MODEL_FILE)),
            LocalVoiceAsset(TOKENS_FILE, 90_630L, TOKENS_SHA256, listOf(MIRROR + TOKENS_FILE))
        )
    }
}
