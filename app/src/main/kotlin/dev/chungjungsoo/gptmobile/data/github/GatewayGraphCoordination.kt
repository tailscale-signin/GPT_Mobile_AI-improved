package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

/** Bounded locks retain checkpoint serialization without making one repository block every map. */
internal class GatewayGraphCoordination(maxConcurrent: Int = 4, stripes: Int = 32) {
    private val locks = Array(stripes.also { require(it > 0) }) { Mutex() }
    private val permits = Semaphore(maxConcurrent)

    suspend fun <T> withLock(key: String, action: suspend () -> T): T =
        locks[(key.hashCode() and Int.MAX_VALUE) % locks.size].withLock { permits.withPermit { action() } }

    companion object {
        // Omit account/profile aliases deliberately: aliases of one remote index
        // must serialize. A collision only delays unrelated work, never shares data.
        fun key(context: GitHubConversationContext): String =
            "${context.owner.lowercase(java.util.Locale.ROOT)}/${context.repo.lowercase(java.util.Locale.ROOT)}|${context.ref}"
    }
}
