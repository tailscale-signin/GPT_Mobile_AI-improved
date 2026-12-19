package dev.chungjungsoo.gptmobile.data.research

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Bounded root locks, separate from journal IO locks and provider inference permits. */
internal class ResearchPlanningCoordinator {
    private val locks = Array(64) { Mutex() }

    suspend fun <T> withRoot(chatId: Int, rootWorkId: String, block: suspend () -> T): T {
        val key = "$chatId:$rootWorkId:accepted-question-plan"
        return locks[(key.hashCode() and Int.MAX_VALUE) % locks.size].withLock { block() }
    }
}
