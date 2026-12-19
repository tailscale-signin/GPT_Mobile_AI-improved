package dev.chungjungsoo.gptmobile.data.network.gateway

/**
 * A completed capability read supersedes older cached observations on the same
 * authenticated route. The inference and explicit connection-check clients may
 * be different GatewayAPIImpl instances, even when the Gateway has not restarted.
 */
internal object GatewayCapabilityReadRevisions {
    private val lock = Any()
    private val revisions = linkedMapOf<String, Long>()
    private var nextRevision = 0L

    fun current(route: String): Long = synchronized(lock) { revisions[route] ?: 0L }

    fun observed(route: String): Long = synchronized(lock) {
        if (revisions.size >= 128 && route !in revisions) revisions.remove(revisions.keys.first())
        nextRevision = Math.addExact(nextRevision, 1)
        revisions[route] = nextRevision
        nextRevision
    }
}
