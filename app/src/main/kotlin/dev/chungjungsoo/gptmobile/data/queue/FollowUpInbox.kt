package dev.chungjungsoo.gptmobile.data.queue

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

/** Admission runs for the whole turn, including slow research, independently of model requests. */
class FollowUpInbox(
    scope: CoroutineScope,
    pending: Flow<List<PendingPrompt>>,
    private val eligible: suspend (PendingPrompt) -> Boolean,
    private val accept: suspend (PendingPrompt) -> Boolean,
    private val progress: (PendingPrompt, FollowUpPhase?, Long?) -> Unit = { _, _, _ -> },
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    deferUntilDelivery: Boolean = false
) {
    // Preparation can end in a cached response, a blocked report or an error.
    // Start the editing grace period immediately, but keep the row in Room until
    // a provider session exists to receive it.
    private val delivery = CompletableDeferred<Unit>().apply { if (!deferUntilDelivery) complete(Unit) }
    private val awaitingDelivery = MutableStateFlow(false)
    private val pendingAddition = MutableStateFlow(false)
    private val deadlines = mutableMapOf<String, Long>()
    private val drafts = mutableMapOf<String, PendingPrompt>()
    private val accepted = MutableStateFlow<List<PendingPrompt>>(emptyList())
    private val waiting = MutableStateFlow(true)
    private val watcher: Job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
        try {
            pending.collectLatest { prompts ->
                waiting.value = true
                val observedAtMs = nowMs()
                val ids = prompts.map { it.id }.toSet()
                drafts.keys.filter { it !in ids }.toList().forEach { id ->
                    drafts.remove(id)?.let { progress(it, null, null) }
                    deadlines.remove(id)
                }
                val admitted = accepted.value
                val candidates = prompts.filterNot { row -> admitted.any { it.id == row.id } }
                    .take((3 - admitted.size).coerceAtLeast(0)).takeWhile { !it.paused && canAccept(it) }
                pendingAddition.value = candidates.isNotEmpty()
                drafts.keys.filter { id -> candidates.none { it.id == id } }.toList().forEach { id ->
                    drafts.remove(id)?.let { progress(it, null, null) }
                    deadlines.remove(id)
                }
                candidates.forEach { prompt ->
                    val deadline = deadlines.getOrPut(prompt.id) { observedAtMs + GRACE_MS }
                    drafts[prompt.id] = prompt
                    progress(prompt, FollowUpPhase.COUNTDOWN, deadline)
                }
                waiting.value = candidates.isNotEmpty()
                for (prompt in candidates) {
                    delay((deadlines.getValue(prompt.id) - nowMs()).coerceAtLeast(0L))
                    if (!delivery.isCompleted) {
                        awaitingDelivery.value = true
                        try {
                            delivery.await()
                        } finally {
                            awaitingDelivery.value = false
                        }
                    }
                    currentCoroutineContext().ensureActive()
                    // Never lose an admitted message if Room invalidates the pending flow
                    // between committing the transaction and publishing the handoff.
                    withContext(NonCancellable) {
                        val consumed = try {
                            canAccept(prompt) && accept(prompt)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            false
                        }
                        if (consumed) {
                            accepted.value += prompt
                            progress(prompt, FollowUpPhase.MERGING, null)
                        } else {
                            progress(prompt, null, null)
                        }
                    }
                }
                pendingAddition.value = false
                waiting.value = false
            }
        } finally {
            waiting.value = false
            drafts.values.forEach { progress(it, null, null) }
        }
    }

    private suspend fun canAccept(prompt: PendingPrompt): Boolean = try {
        eligible(prompt)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

    internal fun hasPendingAddition(): Boolean = pendingAddition.value || accepted.value.isNotEmpty()

    internal suspend fun beginDelivery() {
        val ready = awaitingDelivery.value
        delivery.complete(Unit)
        if (ready) awaitCountdown()
    }

    internal suspend fun awaitAddition(after: Int) {
        accepted.first { it.size > after }
    }

    fun snapshot(): List<PendingPrompt> = accepted.value

    /** Keep a short primary answer alive until its already-visible countdown settles. */
    suspend fun awaitCountdown() {
        // Let a just-enqueued emission enter admission before deciding the turn is idle.
        yield()
        waiting.first { !it }
    }

    suspend fun close() {
        watcher.cancelAndJoin()
    }

    companion object {
        const val GRACE_MS = 3_000L
    }
}
