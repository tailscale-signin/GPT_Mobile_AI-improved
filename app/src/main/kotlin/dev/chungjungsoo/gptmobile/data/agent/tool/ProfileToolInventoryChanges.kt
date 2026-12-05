package dev.chungjungsoo.gptmobile.data.agent.tool

internal data class ProfileToolObservation(val fingerprint: String, val name: String, val error: String?, val at: Long)

internal data class ProfileToolInventoryChanges(
    val previousAt: Long,
    val currentAt: Long,
    val added: List<String>,
    val removed: List<String>,
    val contractsChanged: List<String>,
    val descriptionsChanged: List<String>
) {
    val count: Int get() = added.size + removed.size + contractsChanged.size + descriptionsChanged.size

    companion object {
        fun compare(previous: List<ProfileToolEntry>, current: List<ProfileToolEntry>, previousAt: Long, currentAt: Long): ProfileToolInventoryChanges {
            val old = previous.associateBy { it.name }
            val next = current.associateBy { it.name }
            val shared = old.keys.intersect(next.keys)
            val changed = shared.filter { old.getValue(it).fingerprint != next.getValue(it).fingerprint }.sorted()
            return ProfileToolInventoryChanges(
                previousAt,
                currentAt,
                (next.keys - old.keys).sorted(),
                (old.keys - next.keys).sorted(),
                changed,
                shared.filter { it !in changed && old.getValue(it).recordDigest != next.getValue(it).recordDigest }.sorted()
            )
        }
    }
}
