package dev.chungjungsoo.gptmobile.data.agent.tool

/** Search coverage is a discovery signal. Page reading and claim review still follow. */
internal object ProDiscoveryStopPolicy {
    fun readyForReading(round: Int, gain: Int, coverage: Int, conflicts: Int, corroborated: Boolean, publisherGroups: Int): Boolean =
        round >= 2 &&
            gain in 0..1 &&
            coverage >= 6 &&
            conflicts == 0 &&
            corroborated &&
            publisherGroups >= 2
}
