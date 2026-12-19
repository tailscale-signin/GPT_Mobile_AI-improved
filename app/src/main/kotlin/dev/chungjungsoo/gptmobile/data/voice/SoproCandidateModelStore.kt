package dev.chungjungsoo.gptmobile.data.voice

import android.app.ActivityManager
import android.content.Context
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** Explicit candidate download only. Acquisition never initiates network access. */
internal class SoproCandidateModelStore internal constructor(
    private val store: LocalVoiceModelStore,
    private val memoryCheck: (Long) -> Unit
) {
    constructor(context: Context) : this(
        localStore(File(context.applicationContext.noBackupFilesDir, "voice-models")),
        { required ->
            val manager = context.applicationContext.getSystemService(ActivityManager::class.java)
            check(manager != null) { "SOPRO_MEMORY_UNKNOWN" }
            val info = ActivityManager.MemoryInfo()
            manager.getMemoryInfo(info)
            check(!info.lowMemory && info.availMem >= required) { "SOPRO_MEMORY_ADMISSION" }
        }
    )

    val state = store.state
    fun isReady() = store.isInstalled()
    suspend fun refresh(forceVerification: Boolean = false) = store.refresh(forceVerification)
    suspend fun install() = store.install(waitForOwner = true)
    fun cancelInstall() = store.cancelInstall()
    suspend fun remove() = store.remove()

    /** Explicit audition only; production voice selection does not call this factory. */
    fun createEngine(
        context: Context,
        threads: Int,
        authorizedReference: FloatArray,
        seed: Long,
        onCleanupFailure: (Any) -> Unit,
        externalCheckActive: () -> Unit = {},
        onSegmentTrace: (SoproSegmentTrace) -> Unit = {}
    ): SoproCandidatePhraseEngine {
        externalCheckActive()
        check(store.acquireUse()) { "SOPRO_MODEL_NOT_VERIFIED" }
        val lease = ModelLease(store::releaseUse)
        try {
            externalCheckActive()
            return SoproLiteRtCandidateSession.createEngine(
                context,
                store.modelDirectory(),
                threads,
                authorizedReference,
                lease,
                memoryCheck,
                onCleanupFailure,
                seed,
                externalCheckActive,
                onSegmentTrace
            )
        } catch (error: Throwable) {
            // createEngine does not open native graphs; ownership has not transferred on failure.
            lease.close()
            throw error
        }
    }

    private class ModelLease(private val release: () -> Unit) : AutoCloseable {
        private val closed = AtomicBoolean()
        override fun close() {
            if (closed.compareAndSet(false, true)) release()
        }
    }

    companion object {
        const val REVISION = "a92f0dda86b17e3976756743af3a60fa81f7acc2"
        const val BASE_CONTRACT_REVISION = "b1d2073b8111950ebf35614f4fd70b01ddaac3fb"
        const val TOTAL_BYTES = 474_013_319L
        private const val MIRROR = "https://huggingface.co/litert-community/sopro-v2-turbo/resolve/"

        private fun asset(
            path: String,
            bytes: Long,
            sha: String,
            source: String,
            revision: String = REVISION
        ) = LocalVoiceAsset(path, bytes, sha, listOf(MIRROR + revision + "/" + source))

        internal val ASSETS = listOf(
            asset("contract.json", 98_047L, "e4ea40c95fd2d3bbc937377e5f3734b89771b3c55fe4f778821a4d77a8442a6f", "contract.json", BASE_CONTRACT_REVISION),
            asset("contract_r6.json", 93_961L, "6fbc6bb3e96ba84d8a0e0ebb11668e15062cf9c76d56dde13f5ac12665bd4820", "contract_r6.json"),
            asset("contract_r9.json", 2_383L, "ac8d892dac48d546ebe36220fee693e176bef78437bb32f91b33ed486321abbe", "contract_r9.json"),
            asset("host_assets/ar_tables_fp32.bin", 25_741_312L, "9c6c89d2af9efffbf3c0a486acbd1f708c610b5cd0d67ab338abce0841f3b88a", "host_assets/ar_tables_fp32.bin"),
            asset("host_assets/ar_tables_fp32.json", 801L, "9b42a5f8923891627a6c36b151ebc0c9153221939f01a5c46bf1a57282f8349f", "host_assets/ar_tables_fp32.json"),
            asset("host_assets/dsp_constants_fp32.bin", 446_224L, "d52b5b6dacba6ba21a6e0d44578575211f13d0711bbebeb5c06e0c6656ede574", "host_assets/dsp_constants_fp32.bin"),
            asset("host_assets/host_assets.json", 6_665L, "68e37b921b8a91d578ef157092427a4bd691354e543f82c40dee91efae3ac16e", "host_assets/host_assets.json"),
            asset("host_assets/tokenizer.model", 370_821L, "2d76e7a4e8dbd0a4d2137c13200ac9710ad3fd93fad20a61f71102ab7bae754d", "host_assets/tokenizer.model"),
            asset("r6/int8/sopro_ar_merged_i8native.tflite", 55_249_192L, "3d80c19472006c6e6602977629f6419c33903fd12a12924c65407b03cf941f2e", "int8/sopro_ar_merged_r6_int8.tflite"),
            asset("r6/wfp16/sopro_acoustic_condition_t4096_wfp16.tflite", 50_820_160L, "23e6866a3f1c0f016999e21f288481e31574ee0da1ce3cf2336ffb0c87550add", "wfp16/sopro_acoustic_condition_t4096_r6_wfp16.tflite"),
            asset("r6/wfp16/sopro_acoustic_condition_wfp16.tflite", 50_820_160L, "ad5ef423f523dc903e5909b2310bd82311f4a972b82c4a0c145d255999eb7d0e", "wfp16/sopro_acoustic_condition_r6_wfp16.tflite"),
            asset("r6/wfp16/sopro_acoustic_velocity_t4096_wfp16.tflite", 65_712_384L, "51aa464fbca8240b906621ba334d8891835d12c51ccc95a76b4ec6a2775e54c6", "wfp16/sopro_acoustic_velocity_t4096_r6_wfp16.tflite"),
            asset("r6/wfp16/sopro_acoustic_velocity_wfp16.tflite", 64_655_616L, "8b78862126487e49fffefbfa1aed5b28c4f9eb45384f224023706514352f6a7b", "wfp16/sopro_acoustic_velocity_r6_wfp16.tflite"),
            asset("r6/wfp16/sopro_semantic_encoder_wfp16.tflite", 41_371_840L, "0b1af43d356f225b3707746364b23187b18fcdb59318c0369a5596482d431484", "wfp16/sopro_semantic_encoder_r6_wfp16.tflite"),
            asset("r9/fp32/sopro_style_prefix_fp32.tflite", 3_193_116L, "5dbe43a551015ab2a03451a015918dfeaa550e9456f0d277a7646db92769eaf5", "fp32/sopro_style_prefix_r9_fp32.tflite"),
            asset("wfp16/sopro_speaker_encoder_wfp16.tflite", 6_516_144L, "39f46f2b66bc6c3f73b48f69faf7e480efc72d3a20a5a0cca8b4ee325ecabd0e", "wfp16/sopro_speaker_encoder_wfp16.tflite"),
            asset("wfp16/sopro_vocoder_stream_flush_wfp16.tflite", 27_246_640L, "adb45a266fc98e69d3731cd2ebf8db47ff692feaf1fda35b4cc53a18e4e9e4d3", "wfp16/sopro_vocoder_stream_flush_wfp16.tflite"),
            asset("wfp16/sopro_vocoder_stream_start_wfp16.tflite", 27_250_512L, "5da076e8414f62db2bf99357495be848c87fe5921608b32ff38e39e59811d65f", "wfp16/sopro_vocoder_stream_start_wfp16.tflite"),
            asset("wfp16/sopro_vocoder_stream_step_wfp16.tflite", 27_247_488L, "8657d179710ffba7d0a5dec3227226c93c8b7868bc51cd34ae19d8eb9ecf634a", "wfp16/sopro_vocoder_stream_step_wfp16.tflite"),
            asset("wfp16/sopro_vocoder_wfp16.tflite", 27_158_496L, "ef807881576945d7f2415990ffbf0f6a22626a8b2ecf3cd826e4707d0bbf2ee4", "wfp16/sopro_vocoder_wfp16.tflite"),
            asset("LICENSE", 11_357L, "c71d239df91726fc519c6eb72d318ec65820627232b2f796219e87dcf35d0ab4", "LICENSE")
        )

        internal fun localStore(root: File, sourceFactory: () -> LocalVoiceAssetSource = { HttpsVoiceAssetSource() }) =
            LocalVoiceModelStore(
                root = File(root, "sopro-litert-$REVISION"),
                assets = ASSETS,
                revision = "sopro-litert-android-candidate-v1:$REVISION:$BASE_CONTRACT_REVISION",
                sourceFactory = sourceFactory
            )
    }
}
