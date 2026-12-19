package dev.chungjungsoo.gptmobile.caption

/**
 * Exact cumulative rational resampling map. Tempo/trim transforms need their own observed map;
 * this class deliberately cannot infer a nonlinear transform from a requested speech rate.
 */
class CaptionFrameMapping(val sourceRate: Int, val playbackRate: Int) {
    init {
        require(sourceRate in 1..384_000 && playbackRate in 1..384_000)
    }

    fun map(source: SynthesisFrame): PlaybackFrame {
        val whole = source.value / sourceRate
        val rest = source.value % sourceRate
        require(whole <= Long.MAX_VALUE / playbackRate) { "CAPTION_FRAME_OVERFLOW" }
        val main = whole * playbackRate
        val fraction = rest * playbackRate / sourceRate
        require(main <= Long.MAX_VALUE - fraction) { "CAPTION_FRAME_OVERFLOW" }
        return PlaybackFrame(main + fraction)
    }

    fun chunkFrames(sourceStart: SynthesisFrame, sourceEnd: SynthesisFrame): Long {
        require(sourceEnd.value >= sourceStart.value)
        return map(sourceEnd).value - map(sourceStart).value
    }

    companion object {
        fun framesFromSamples(samples: Long, channels: Int): PlaybackFrame {
            require(samples >= 0 && channels in 1..32 && samples % channels == 0L)
            return PlaybackFrame(samples / channels)
        }

        fun framesFromBytes(bytes: Long, channels: Int, bytesPerSample: Int): PlaybackFrame {
            require(bytes >= 0 && channels in 1..32 && bytesPerSample in 1..8)
            val bytesPerFrame = channels * bytesPerSample
            require(bytes % bytesPerFrame == 0L)
            return PlaybackFrame(bytes / bytesPerFrame)
        }
    }
}
