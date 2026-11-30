package dev.chungjungsoo.gptmobile.data.voice

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Host-only bridge that executes the production Kotlin DSP on a normalized fixture. */
fun main(args: Array<String>) {
    require(args.size == 3)
    val dsp = SoproReferenceDsp.open(File(args[0]))
    val raw = File(args[1]).readBytes()
    require(raw.size == 240_000 * 4)
    val buffer = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
    val pcm = FloatArray(240_000) { buffer.float }
    require(pcm.all(Float::isFinite))
    val wav16 = dsp.resampleForParity(pcm) {}
    val features = dsp.prepareNormalized(pcm) {}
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
