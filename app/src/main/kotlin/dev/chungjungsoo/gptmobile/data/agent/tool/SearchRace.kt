package dev.chungjungsoo.gptmobile.data.agent.tool

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull

/** At most one delayed hedge. Each runner owns its own reservation and cleanup.
 * Only the coordinator writes aggregate results. Preserve simultaneous finishes. */
internal suspend fun <T : Any> raceReads(
    staggerMillis: Long,
    primary: suspend () -> T,
    backup: suspend () -> T,
    sufficient: (T) -> Boolean
): Pair<T?, T?> = coroutineScope {
    var first: T? = null
    var second: T? = null
    val lead = async(start = CoroutineStart.UNDISPATCHED) { primary().also { first = it } }
    val early = withTimeoutOrNull(staggerMillis) { lead.await() }
    if (early != null) {
        // A fast empty result must not suppress the authorized backup.
        return@coroutineScope early to if (sufficient(early)) null else backup()
    }
    val hedge = async(start = CoroutineStart.UNDISPATCHED) { backup().also { second = it } }
    select<Unit> {
        lead.onAwait { if (sufficient(it)) hedge.cancelAndJoin() else hedge.await() }
        hedge.onAwait { if (sufficient(it)) lead.cancelAndJoin() else lead.await() }
    }
    first to second
}
