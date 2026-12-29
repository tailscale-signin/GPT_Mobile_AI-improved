package dev.chungjungsoo.gptmobile.data.research

/**
 * One total for all readers of an accepted turn, including private contributors.
 * Readers reserve before calling a provider and release in finally after checkpointing.
 * Only digests cross authority boundaries. Rebuild from retained data after a restart.
 */
internal class ResearchSourceReservations(private val goal: Int, private val peerReviewedOnly: Boolean) {
    private val inFlight = mutableMapOf<String, String>()
    private val retained = mutableMapOf<String, List<ResearchSourceDiversity.Identity>>()
    private var readable = 0

    init {
        require(goal > 0)
    }

    @Synchronized
    fun claim(owner: String, work: String): Boolean {
        if (readable + inFlight.size >= goal) return false
        return inFlight.putIfAbsent(researchHash(work), owner) == null
    }

    @Synchronized
    fun release(owner: String, work: String) {
        inFlight.remove(researchHash(work), owner)
    }

    fun checkpoint(run: String, sources: Collection<ResearchSource>): Int {
        val identities = sources.asSequence()
            .filter { it.readable && it.isRetracted != true }
            .filter { !peerReviewedOnly || it.reviewStatus.equals("peer_reviewed", true) && it.isPreprint != true && it.isRetracted != true }
            .map(ResearchSourceDiversity::identity)
            .map { it.copy(id = researchHash(it.id), aliases = it.aliases.mapTo(mutableSetOf(), ::researchHash)) }
            .toList()
        synchronized(this) {
            if (retained.put(run, identities) != identities) {
                readable = ResearchSourceDiversity.observeIdentities(retained.values.flatten()).distinctEvidenceCount
            }
            return readable
        }
    }
}
