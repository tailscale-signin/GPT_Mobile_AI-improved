package dev.chungjungsoo.gptmobile.studio

internal object ImageDiffusion {
    // Loaded only inside the image worker process after the plugin is available.
    fun load() = System.loadLibrary("gptmobile_diffusion")

    external fun generate(
        model: ByteArray,
        prompt: ByteArray,
        negative: ByteArray,
        input: IntArray?,
        width: Int,
        height: Int,
        steps: Int,
        seed: Long,
        strength: Float
    ): IntArray?
}
