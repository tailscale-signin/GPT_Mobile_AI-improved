package dev.chungjungsoo.gptmobile.data.github

/** A bounded local history window. Revision cursors remain stable while new events arrive. */
data class GatewayEngineeringActivityPage(
    val requestId: String,
    val beforeRevision: Int?,
    val updates: List<GatewayEngineeringUpdate>,
    val hasMore: Boolean
) {
    val nextBeforeRevision: Int? get() = updates.firstOrNull()?.revision?.takeIf { hasMore }

    companion object {
        const val WINDOW_SIZE = 200

        internal fun fromDescending(requestId: String, beforeRevision: Int?, updates: List<GatewayEngineeringUpdate>): GatewayEngineeringActivityPage {
            require(updates.size <= WINDOW_SIZE + 1)
            require(updates.zipWithNext().all { (newer, older) -> newer.revision > older.revision })
            require(beforeRevision == null || updates.all { it.revision < beforeRevision })
            return GatewayEngineeringActivityPage(requestId, beforeRevision, updates.take(WINDOW_SIZE).asReversed(), updates.size > WINDOW_SIZE)
        }
    }
}
