package dev.chungjungsoo.gptmobile.caption

/** A single host-acknowledged pre-play allowance. Requests and retries cannot replenish it. */
class CaptionStartupBudget(private val identity: CaptionIdentity, allowanceMs: Int = 250) {
    private val allowanceNanos = allowanceMs.toLong() * 1_000_000
    private var startedAtNanos: Long? = null
    private var retired = false

    init {
        require(allowanceMs in 0..250)
    }

    fun request(identity: CaptionIdentity, nowNanos: Long, alignerResident: Boolean, playbackStarted: Boolean): Long {
        if (identity != this.identity || retired) return 0
        if (playbackStarted) {
            retired = true
            return 0
        }
        if (!alignerResident) return 0
        if (startedAtNanos == null) startedAtNanos = nowNanos
        return remaining(identity, nowNanos)
    }

    fun remaining(identity: CaptionIdentity, nowNanos: Long): Long {
        if (identity != this.identity || retired) return 0
        val start = startedAtNanos ?: return 0
        if (nowNanos < start) {
            retired = true
            return 0
        }
        val elapsed = nowNanos - start
        if (elapsed < 0 || elapsed >= allowanceNanos) {
            retired = true
            return 0
        }
        return allowanceNanos - elapsed
    }

    fun release(identity: CaptionIdentity) {
        if (identity == this.identity) retired = true
    }
}
