package dev.chungjungsoo.gptmobile.data.agent

/** A result must belong to its own exchange, not merely to some call in the replay. */
internal fun protocolPairOwnershipValid(rounds: List<Pair<List<String>, List<String>>>): Boolean {
    val seen = hashSetOf<String>()
    for ((calls, results) in rounds) {
        val callIds = calls.toSet()
        if (calls.size != results.size ||
            callIds.size != calls.size ||
            results.toSet() != callIds ||
            calls.any { it.isBlank() || !seen.add(it) }
        ) {
            return false
        }
    }
    return true
}
