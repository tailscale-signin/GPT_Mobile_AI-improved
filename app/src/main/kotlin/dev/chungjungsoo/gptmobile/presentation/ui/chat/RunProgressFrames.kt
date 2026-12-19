package dev.chungjungsoo.gptmobile.presentation.ui.chat

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.selects.select

/**
 * Show transitions immediately and retain just the latest counter update between frames.
 * A continuous stream must not starve the trailing frame. A removed run must never reappear.
 */
internal fun <T : Any> Flow<Map<String, T>>.renderRunProgress(
    intervalMillis: Long = 100L,
    samePhase: (T, T) -> Boolean
): Flow<Map<String, T>> = flow {
    require(intervalMillis > 0)
    coroutineScope {
        val input = this@renderRunProgress.buffer(0).produceIn(this)
        var displayed = emptyMap<String, T>()
        var pending: Map<String, T>? = null
        var frame: Deferred<Unit>? = null

        suspend fun render(snapshot: Map<String, T>) {
            frame?.cancel()
            pending = null
            emit(snapshot)
            displayed = snapshot
            frame = async { delay(intervalMillis) }
        }

        var finished = false
        while (!finished) {
            select<Unit> {
                // Give a due frame priority even when the next input is already available.
                frame?.onAwait {
                    frame = null
                    pending?.let { render(it) }
                }
                input.onReceiveCatching { result ->
                    result.exceptionOrNull()?.let { throw it }
                    val next = result.getOrNull()
                    when {
                        next == null -> finished = true
                        frame == null ||
                            next.size != displayed.size ||
                            next.any { (id, run) ->
                                displayed[id]?.let { samePhase(it, run) } != true
                            } -> render(next)
                        else -> pending = next.takeUnless { it == displayed }
                    }
                }
            }
        }
        frame?.cancel()
        pending?.let { emit(it) }
    }
}
