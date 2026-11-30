package dev.chungjungsoo.gptmobile.data.voice

import android.content.Context
import java.io.File

/**
 * Real LiteRT CPU acoustic and vocoder invocations, not a registered voice engine.
 * Model memory admission, asset leases and native retirement quarantine are the
 * responsibility of the eventual session owner.
 */
internal class SoproLiteRtAcousticVocoder(
    private val context: Context,
    private val directory: File,
    private val threads: Int
) {
    private val conditionShort = SoproGraphPin("r6/wfp16/sopro_acoustic_condition_wfp16.tflite", 50820160L, "ad5ef423f523dc903e5909b2310bd82311f4a972b82c4a0c145d255999eb7d0e")
    private val conditionLong = SoproGraphPin("r6/wfp16/sopro_acoustic_condition_t4096_wfp16.tflite", 50820160L, "23e6866a3f1c0f016999e21f288481e31574ee0da1ce3cf2336ffb0c87550add")
    private val velocityShort = SoproGraphPin("r6/wfp16/sopro_acoustic_velocity_wfp16.tflite", 64655616L, "8b78862126487e49fffefbfa1aed5b28c4f9eb45384f224023706514352f6a7b")
    private val velocityLong = SoproGraphPin("r6/wfp16/sopro_acoustic_velocity_t4096_wfp16.tflite", 65712384L, "51aa464fbca8240b906621ba334d8891835d12c51ccc95a76b4ec6a2775e54c6")
    private val offline = SoproGraphPin("wfp16/sopro_vocoder_wfp16.tflite", 27158496L, "ef807881576945d7f2415990ffbf0f6a22626a8b2ecf3cd826e4707d0bbf2ee4")
    private val start = SoproGraphPin("wfp16/sopro_vocoder_stream_start_wfp16.tflite", 27250512L, "5da076e8414f62db2bf99357495be848c87fe5921608b32ff38e39e59811d65f")
    private val step = SoproGraphPin("wfp16/sopro_vocoder_stream_step_wfp16.tflite", 27247488L, "8657d179710ffba7d0a5dec3227226c93c8b7868bc51cd34ae19d8eb9ecf634a")
    private val flush = SoproGraphPin("wfp16/sopro_vocoder_stream_flush_wfp16.tflite", 27246640L, "adb45a266fc98e69d3731cd2ebf8db47ff692feaf1fda35b4cc53a18e4e9e4d3")

    init {
        require(threads in 1..8)
    }

    fun solve(
        plan: SoproHostContract.AcousticPlan,
        reference: FloatArray,
        condition: FloatArray,
        noise: FloatArray,
        checkActive: () -> Unit
    ): FloatArray {
        require(condition.size == 512 && condition.all(Float::isFinite))
        val t = plan.frameCapacity
        val n = plan.tokenCapacity
        require(t == 2_048 && n == 512 || t == 4_096 && n == 1_024)
        require(noise.size == 100 * t && noise.all(Float::isFinite))
        val padded = plan.padReferenceMel(reference)
        val conditionPin = if (t == 2_048) conditionShort else conditionLong
        val velocityPin = if (t == 2_048) velocityShort else velocityLong
        val mu = graph(conditionPin, SoproCpuFloatGraph.R6_CONTRACT, listOf(n * SoproHostContract.ACOUSTIC_TOKEN_ROWS, n, t * n), listOf(100 * t), checkActive).use {
            plan.maskCondition(it.invoke(listOf(plan.tokenOneHot(checkActive), plan.tokenMask, plan.frameOneHot(checkActive)), checkActive).single())
        }
        checkActive()
        return graph(velocityPin, SoproCpuFloatGraph.R6_CONTRACT, listOf(100 * t, 1, 100 * t, 512, 100 * t, t, t), listOf(100 * t), checkActive).use {
            SoproHostContract.solve(plan, noise, reference, checkActive) { state, time ->
                it.invoke(listOf(state, floatArrayOf(time), mu, condition, padded, plan.conditionMask, plan.keyBias), checkActive).single()
            }
        }
    }

    fun decode(mel: FloatArray, frames: Int, checkActive: () -> Unit): FloatArray {
        require(frames in 36..2_848 && mel.size == 100 * frames && mel.all(Float::isFinite))
        val contract = SoproCpuFloatGraph.BASE_CONTRACT
        val width = SoproVocoderHost.FEATURES
        val features = if (frames < 128) {
            val padded = SoproVocoderHost.offlineInput(mel, frames)
            graph(offline, contract, listOf(100 * 1_024, 1_024), listOf(1_024 * width), checkActive).use {
                it.invoke(listOf(padded.mel, padded.mask), checkActive).single().copyOf(frames * width)
            }
        } else {
            val states = listOf(600, 24_576, 12_288)
            graph(start, contract, listOf(6_400), listOf(37 * width) + states, checkActive).use { first ->
                graph(step, contract, listOf(6_400) + states, listOf(64 * width) + states, checkActive).use { next ->
                    graph(flush, contract, states, listOf(27 * width), checkActive).use { last ->
                        SoproVocoderHost.streamFeatures(mel, frames, checkActive) { mode, inputs ->
                            when (mode) {
                                SoproVocoderHost.Mode.START -> first.invoke(inputs, checkActive)
                                SoproVocoderHost.Mode.STEP -> next.invoke(inputs, checkActive)
                                SoproVocoderHost.Mode.FLUSH -> last.invoke(inputs, checkActive)
                            }
                        }
                    }
                }
            }
        }
        return SoproVocoderHost.generatedAudio(features, frames, checkActive)
    }

    private fun graph(pin: SoproGraphPin, contract: SoproGraphPin, inputs: List<Int>, outputs: List<Int>, checkActive: () -> Unit) =
        SoproCpuFloatGraph.open(context, directory, pin, contract, threads, inputs, outputs, checkActive)
}
