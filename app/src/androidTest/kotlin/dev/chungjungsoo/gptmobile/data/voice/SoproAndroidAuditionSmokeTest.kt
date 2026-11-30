package dev.chungjungsoo.gptmobile.data.voice

import android.app.ActivityManager
import android.os.Build
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.chungjungsoo.gptmobile.BuildConfig
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Explicit, local-only, source-bound model execution; never a human listening or playback claim. */
@RunWith(AndroidJUnit4::class)
class SoproAndroidAuditionSmokeTest {
    @Test(timeout = 1_800_000)
    fun verifiedCpuModelProducesFixedPortugueseAuditions() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        val runId = args.getString("soproSmokeRunId")
        assumeTrue("Provision the pinned model and authorized reference in app-private cache, then opt in with soproSmokeRunId.", runId != null)
        val id = requireNotNull(runId)
        require(id.matches(Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")))
        require(args.getString("soproSmokeReferenceAuthorized") == "true") { "Explicit reference permission is required." }
        val expectedCommit = requireNotNull(args.getString("soproSmokeCommit"))
        require(expectedCommit.matches(Regex("[0-9a-f]{40}")))
        assertEquals(expectedCommit, BuildConfig.APP_COMMIT)
        val expectedReference = requireNotNull(args.getString("soproSmokeReferenceSha256"))
        require(expectedReference.matches(Regex("[0-9a-f]{64}")))
        val context = instrumentation.targetContext
        val staging = File(context.cacheDir, "sopro-smoke-input/$id")
        require(staging.isDirectory && !Files.isSymbolicLink(staging.toPath()))
        val resultDir = File(context.filesDir, "sopro-smoke/$id")
        check(!resultDir.exists() && resultDir.mkdirs()) { "A run ID cannot overwrite previous evidence." }
        val receiptFile = File(resultDir, "receipt.json")
        val cases = JSONArray()
        val receipt = JSONObject()
            .put("schema", "sopro-android-audition-smoke-v2")
            .put("signal_domain", "exported_pcm16")
            .put("scope", "actual_android_candidate_cpu_inference")
            .put("status", "RUNNING")
            .put("run_id", id)
            .put("app_commit", BuildConfig.APP_COMMIT)
            .put("model_revision", SoproCandidateModelStore.REVISION)
            .put("expected_asset_bytes", SoproCandidateModelStore.TOTAL_BYTES)
            .put("reference_sha256", expectedReference)
            .put("requested_backend", "CPU")
            .put("kernel_placement", "NOT_MEASURED")
            .put("physical_playback", "NOT_TESTED")
            .put("translation", "NOT_TESTED")
            .put("word_alignment", "NOT_TESTED")
            .put("native_listener", "NOT_TESTED")
            .put("sample_rate_hz", 24_000)
            .put("android_sdk", Build.VERSION.SDK_INT)
            .put("cases", cases)
        fun publish() {
            val temporary = File(resultDir, "receipt.json.part")
            temporary.writeText(receipt.toString(2))
            check(temporary.renameTo(receiptFile))
        }
        publish()
        val deadline = SystemClock.elapsedRealtime() + 1_700_000
        fun checkActive() {
            if (Thread.currentThread().isInterrupted || SystemClock.elapsedRealtime() >= deadline) throw CancellationException("Sopro device smoke deadline")
        }
        var reference: FloatArray? = null
        try {
            val referenceFile = File(staging, "reference.wav")
            require(referenceFile.isFile && !Files.isSymbolicLink(referenceFile.toPath()) && referenceFile.length() in 44L..1_048_576L)
            val referenceBytes = referenceFile.readBytes()
            assertEquals(expectedReference, sha256(referenceBytes))
            val pcm = SoproAuditionWav.readReference(referenceBytes.inputStream(), ::checkActive)
            reference = pcm
            referenceBytes.fill(0)
            val assets = SoproCandidateModelStore.ASSETS.associateBy { it.urls.single() }
            val local = SoproCandidateModelStore.localStore(File(resultDir, "isolated-models")) {
                object : LocalVoiceAssetSource {
                    override fun open(url: String): LocalVoiceAssetStream {
                        checkActive()
                        val asset = assets.getValue(url)
                        val file = File(staging, asset.name)
                        require(file.isFile && !Files.isSymbolicLink(file.toPath()) && file.length() == asset.bytes)
                        require(file.canonicalPath.startsWith(staging.canonicalPath + File.separator))
                        return LocalVoiceAssetStream(file.inputStream(), file.length())
                    }

                    override fun cancel() = Unit
                }
            }
            val store = SoproCandidateModelStore(local) { required ->
                checkActive()
                val info = ActivityManager.MemoryInfo()
                requireNotNull(context.getSystemService(ActivityManager::class.java)).getMemoryInfo(info)
                check(!info.lowMemory && info.availMem >= required) { "SOPRO_MEMORY_ADMISSION" }
            }
            runBlocking { store.install() }
            assertTrue("The staged model inventory must verify through the production installer.", store.isReady())
            assertTrue(local.verifyInstalledFiles())
            receipt.put("asset_integrity", "VERIFIED")
            publish()
            for ((phraseId, _) in SoproAudition.phrases) {
                checkActive()
                val audio = SoproAudition.run(context, store, pcm, phraseId, ::checkActive)
                val metrics = audio.metrics
                assertTrue(metrics.frames in 1..720_000)
                assertTrue(metrics.acRms >= 1e-5 && metrics.peak in 0f..<1f)
                assertTrue(audio.firstPcmMs in 0..audio.elapsedMs)
                val output = File(resultDir, "$phraseId.wav")
                output.writeBytes(audio.wav)
                cases.put(
                    JSONObject()
                        .put("id", phraseId)
                        .put("file", output.name)
                        .put("sha256", sha256(audio.wav))
                        .put("bytes", audio.wav.size)
                        .put("frames", metrics.frames)
                        .put("duration_ms", metrics.durationMs)
                        .put("elapsed_ms", audio.elapsedMs)
                        .put("first_pcm_ms", audio.firstPcmMs)
                        .put("real_time_factor", metrics.realTimeFactor(audio.elapsedMs))
                        .put("rms", metrics.rms)
                        .put("ac_rms", metrics.acRms)
                        .put("dc", metrics.dc)
                        .put("peak", metrics.peak)
                        .put("near_clipped_frames", metrics.nearClippedFrames)
                        .put("max_sample_jump", metrics.maxSampleJump)
                        .put("internal_quiet_frames", metrics.internalQuietFrames)
                        .put("longest_internal_quiet_frames", metrics.longestInternalQuietFrames)
                )
                publish()
            }
            // This assertion uses the production lease, not a synthetic release flag.
            runBlocking { store.remove() }
            assertTrue("All model leases must retire after successful inference.", !store.isReady() && !local.modelDirectory().exists())
            receipt.put("status", "PASSED").put("model_retired", true)
            publish()
        } catch (error: Throwable) {
            // Preserve incomplete receipts and model storage on failure; do not unlink a
            // possibly live native model. Never serialize the supplied reference or text.
            receipt.put("status", "FAILED").put("failure_type", error.javaClass.simpleName)
            error.message?.takeIf { it.matches(Regex("SOPRO_[A-Z0-9_]+")) }?.let { receipt.put("failure_code", it) }
            publish()
            throw error
        } finally {
            reference?.fill(0f)
        }
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
