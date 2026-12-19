package dev.chungjungsoo.gptmobile.data.github

/** Recheck resources before another page; a received page always reaches its existing commit path. */
internal object GatewayObservationPages {
    suspend fun read(maxPages: Int, conditions: (() -> GatewayObservationPolicy.Decision)? = null, readPage: suspend () -> Boolean) {
        require(maxPages > 0)
        var pages = 0
        while (pages < maxPages) {
            val decision = conditions?.invoke()
            if (decision != null && (!decision.allowed || pages >= decision.maxPages)) return
            val more = readPage()
            pages++
            if (!more) return
        }
    }
}
