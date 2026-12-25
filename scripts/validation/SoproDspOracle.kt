package dev.chungjungsoo.gptmobile.data.voice

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Host-only bridge that executes the production Kotlin DSP on a normalized fixture. */
fun main(args: Array<String>) {
    require(args.size == 4)
    val dsp = SoproReferenceDsp.open(File(args[0]))
    val pcmBytes = File(args[1]).readBytes()
    require(pcmBytes.size == 240_000 * 4)
    val buffer = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
    val pcm = FloatArray(240_000) { buffer.float }
    require(pcm.all(Float::isFinite))
    val wav16 = dsp.resampleForParity(pcm) {}
    val features = dsp.prepareNormalized(pcm) {}
    val rawBytes = File(args[3]).readBytes()
    require(rawBytes.size % 4 == 0)
    val rawBuffer = ByteBuffer.wrap(rawBytes).order(ByteOrder.LITTLE_ENDIAN)
    val raw = FloatArray(rawBytes.size / 4) { rawBuffer.float }
    val postprocessed = SoproPcmPostprocess.apply(raw, -19.8) {}
    write(File(args[2], "postprocess.f32"), postprocessed)
    write(File(args[2], "wav16.f32"), wav16)
    write(File(args[2], "speaker.f32"), features.speaker)
    write(File(args[2], "semantic.f32"), features.semantic)
    write(File(args[2], "acoustic.f32"), features.acoustic)
}

private fun write(file: File, values: FloatArray) {
    val buffer = ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN)
    values.forEach { buffer.putFloat(it) }
    file.writeBytes(buffer.array())
}
