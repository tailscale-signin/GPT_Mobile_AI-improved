package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.agent.researchCaptureCachingAllowed
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Set only by the conversation owner after checking temporary/private history policy. */
internal class SearchPerformanceRetention(val allowed: suspend () -> Boolean) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<SearchPerformanceRetention>
}

/** An absent owner never authorizes persistent observations from an arbitrary tool invocation. */
internal suspend fun searchPerformanceRetentionAllowed(): Boolean {
    val retention = currentCoroutineContext()[SearchPerformanceRetention] ?: return false
    if (PrivacyModeStore.active() || !researchCaptureCachingAllowed()) return false
    return try {
        retention.allowed()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }
}

/** A losing hedge is censored, not a fast completion; its fresh retention check remains bounded. */
internal suspend fun recordSearchPerformanceCancellation(ticket: SearchPerformanceLearning.Ticket?, elapsedMillis: Long) {
    if (ticket == null) return
    withContext(NonCancellable) {
        withTimeoutOrNull(100L) {
            SearchPerformanceLearning.record(ticket, SearchPerformanceOutcome.CANCELLED, elapsedMillis, allowed = searchPerformanceRetentionAllowed())
        }
    }
}
