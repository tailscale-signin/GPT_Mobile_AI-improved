package dev.chungjungsoo.gptmobile.data.repository

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** One optional cache write owned by the current search preparation.
 * The scope never detaches work, and evidence invalidation fences the write. */
internal class InstantCacheWriteScope(private val owner: CoroutineScope) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<InstantCacheWriteScope>

    private var pending: Job? = null

    fun schedule(write: suspend () -> Unit) {
        check(pending == null) { "Only one preview write belongs to a search preparation." }
        pending = owner.launch {
            try {
                write()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The live, authorized search result remains usable if optional
                // persistence fails. Never fabricate a saved cache receipt.
            }
        }
    }

    suspend fun awaitPending() {
        pending?.join()
    }
}
