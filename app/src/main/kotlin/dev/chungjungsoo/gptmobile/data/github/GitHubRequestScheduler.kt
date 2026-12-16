package dev.chungjungsoo.gptmobile.data.github

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Account-wide bounded, cancellable admission and immutable-request joining. */
class GitHubRequestScheduler(
    private val concurrency: Int = 2,
    private val maxQueued: Int = 64,
    private val maxJoined: Int = 64,
    private val maxPriorityBypasses: Int = 8,
    private val queueTimeoutMillis: Long = 30_000,
    private val reservedInteractiveSlots: Int = 1
) {
    init {
        require(
            concurrency > 0 &&
                maxQueued >= 0 &&
                maxJoined >= 0 &&
                maxPriorityBypasses >= 0 &&
                reservedInteractiveSlots >= 0 &&
                queueTimeoutMillis > 0
        )
    }

    /** This particular HTTP request never entered its dispatch block. Earlier receipts still apply. */
    class Capacity(val sharedRead: Boolean) :
        IllegalStateException(
            if (sharedRead) {
                "GITHUB_WAITING_CAPACITY: shared-read waiters are full; consume the existing result before requesting it again."
            } else {
                "GITHUB_WAITING_CAPACITY: request queue is full; retry after current requests complete."
            }
        )
    internal class AdmissionRejected(message: String) : IllegalStateException(message)
    private val circuits = mutableMapOf<String, GitHubRequestCircuit>()
    private data class Waiter(val priority: Int, val sequence: Long, val ready: CompletableDeferred<Unit>, var bypasses: Int = 0)
    private val lock = Any()
    private val queue = mutableListOf<Waiter>()
    private data class SharedReadKey(val scope: String, val identity: String)
    private val inFlight = mutableMapOf<SharedReadKey, CompletableDeferred<Any?>>()
    private var active = 0
    private var activeBackground = 0
    private var waitingJoins = 0
    private var rejected = 0L
    private var peakQueued = 0
    private var sequence = 0L
    private val effectiveInteractiveReservation = minOf(reservedInteractiveSlots, (concurrency - 1).coerceAtLeast(0))
    private val physical = AtomicLong()
    private val bytes = AtomicLong()
    private val joined = AtomicLong()
    private val cacheHits = AtomicLong()
    private val queueRejections = AtomicLong()
    private val measuredAdmissions = AtomicLong()
    private val queueWaitNanos = AtomicLong()
    private val maximumQueueWaitNanos = AtomicLong()

    suspend fun <T> execute(key: String? = null, priority: Int = 0, readOnly: Boolean = true, block: suspend () -> T): T =
        executeScoped(key, priority, circuitScope(key), readOnly, block)

    /** Route health is independent of singleflight eligibility and arbitrary query text. */
    internal suspend fun <T> executeForPath(path: String, key: String? = null, priority: Int = 0, readOnly: Boolean = true, block: suspend () -> T): T =
        executeScoped(key, priority, circuitScopeForPath(path), readOnly, block)

    private suspend fun <T> executeScoped(key: String?, priority: Int, scope: String, readOnly: Boolean, block: suspend () -> T): T {
        currentCoroutineContext().ensureActive()
        var owner = true
        // Only immutable reads can share an execution. A caller-supplied key
        // cannot turn a mutation into a read or cross a transport route.
        val sharedKey = key?.takeIf { readOnly }?.let { SharedReadKey(scope, it) }
        val shared = sharedKey?.let {
            synchronized(lock) {
                inFlight[it]?.also {
                    if (waitingJoins >= maxJoined) {
                        rejected++
                        throw Capacity(sharedRead = true)
                    }
                    waitingJoins++
                    owner = false
                    joined.incrementAndGet()
                }
                    ?: CompletableDeferred<Any?>().also { created -> inFlight[it] = created }
            }
        }
        if (!owner) {
            try {
                @Suppress("UNCHECKED_CAST")
                return shared!!.await() as T
            } finally {
                synchronized(lock) { waitingJoins-- }
            }
        }
        try {
            val admissionStarted = System.nanoTime()
            acquire(priority)
            val elapsed = (System.nanoTime() - admissionStarted).coerceAtLeast(0)
            measuredAdmissions.incrementAndGet()
            queueWaitNanos.addAndGet(elapsed)
            maximumQueueWaitNanos.updateAndGet { maxOf(it, elapsed) }
            try {
                currentCoroutineContext().ensureActive()
                val circuit = synchronized(lock) { circuits.getOrPut(scope) { GitHubRequestCircuit() } }
                val permit = circuit.admit(readOnly)
                try {
                    return block().also {
                        circuit.succeeded(permit)
                        shared?.complete(it)
                    }
                } catch (failure: Throwable) {
                    val logicalRead = currentCoroutineContext()[GitHubReadRetry.Scope]
                    circuit.failed(permit, failure, logicalRead?.claimCircuitFailure() ?: true)
                    throw failure
                }
            } finally {
                release(priority)
            }
        } catch (failure: Throwable) {
            shared?.completeExceptionally(failure)
            throw failure
        } finally {
            if (sharedKey != null) synchronized(lock) { if (inFlight[sharedKey] === shared) inFlight.remove(sharedKey) }
        }
    }

    private suspend fun acquire(priority: Int) {
        val waiter = synchronized(lock) {
            if (canStart(priority)) {
                grant(priority)
                null
            } else {
                if (queue.size >= maxQueued) {
                    rejected++
                    throw Capacity(sharedRead = false)
                }
                Waiter(priority, ++sequence, CompletableDeferred()).also {
                    queue += it
                    peakQueued = maxOf(peakQueued, queue.size)
                }
            }
        } ?: return
        try {
            if (withTimeoutOrNull(queueTimeoutMillis) {
                    waiter.ready.await()
                    true
                } != true
            ) {
                val granted = synchronized(lock) { !queue.remove(waiter) }
                if (granted) release(priority)
                queueRejections.incrementAndGet()
                throw AdmissionRejected("GITHUB_WAITING_CAPACITY: request queue deadline expired. No request was dispatched; retry after current requests complete.")
            }
        } catch (cancelled: CancellationException) {
            val granted = synchronized(lock) { !queue.remove(waiter) }
            if (granted) release(priority)
            throw cancelled
        }
    }

    // Both counts are updated under lock even when a dispatched waiter is cancelled.
    private fun grant(priority: Int) {
        active++
        if (priority < 0) activeBackground++
    }

    private fun release(priority: Int) {
        synchronized(lock) {
            active--
            if (priority < 0) activeBackground--
            // Keep visible requests responsive without starving admitted background work.
            val eligible = queue.filter { canStart(it.priority) }
            val next = eligible.firstOrNull { it.bypasses >= maxPriorityBypasses }
                ?: eligible.minWithOrNull(compareByDescending<Waiter> { it.priority }.thenBy { it.sequence })
            if (next != null) {
                queue.remove(next)
                grant(next.priority)
                queue.forEach { if (it.bypasses < maxPriorityBypasses) it.bypasses++ }
                next.ready.complete(Unit)
            }
        }
    }

    /** Background indexing cannot consume the final interactive slot on multi-slot schedulers. */
    private fun canStart(priority: Int): Boolean =
        active < concurrency && (priority >= 0 || activeBackground < concurrency - effectiveInteractiveReservation)

    fun recordRequest() {
        physical.incrementAndGet()
    }

    /** Paired with this caller's recordRequest when a typed local guard proves no request was sent. */
    internal fun recordLocalRequestRejection() {
        physical.updateAndGet { (it - 1).coerceAtLeast(0) }
    }
    fun recordBytes(count: Long) {
        if (count > 0) bytes.addAndGet(count)
    }
    fun recordCacheHit() {
        cacheHits.incrementAndGet()
    }
    internal fun transportRetryAfterMillis(scopeHint: String? = null): Long = synchronized(lock) {
        if (scopeHint == null) {
            circuits.values.maxOfOrNull(GitHubRequestCircuit::retryAfterMillis) ?: 0L
        } else {
            circuits[circuitScope(scopeHint)]?.retryAfterMillis() ?: 0L
        }
    }

    private fun circuitScopeForPath(path: String): String {
        val route = path.substringBefore('?').substringBefore('#')
        return when {
            route == "/graphql" -> "graphql"
            route.startsWith("/search/") -> "search"
            else -> repositoryEndpoint.find(route)?.groupValues?.get(1) ?: "core"
        }
    }

    private fun circuitScope(key: String?): String {
        val normalized = key?.lowercase(java.util.Locale.ROOT) ?: return "core"
        return when {
            normalized.startsWith("/") -> circuitScopeForPath(normalized)
            normalized.startsWith("https://") -> circuitScopeForPath("/" + normalized.removePrefix("https://").substringAfter('/', ""))
            normalized in setOf("changes", "compare", "compare_commits") -> "compare"
            normalized in setOf("branch", "branch_dependencies") -> "branches"
            "/search/" in normalized || "search" in normalized -> "search"
            "/actions/" in normalized || "workflow" in normalized || normalized.startsWith("ci_") || normalized in actionScopes -> "actions"
            "/graphql" in normalized || "graphql" in normalized -> "graphql"
            else -> "core"
        }
    }

    private companion object {
        val repositoryEndpoint = Regex("^/repos/[^/]+/[^/]+/(actions|compare|branches(?=/[^/])|git/trees|git/blobs)(?:/|$)")
        val actionScopes = setOf("runs", "run", "jobs", "job", "logs", "get_job_logs", "artifacts", "checks", "rerun", "cancel_run")
    }

    fun metrics() = synchronized(lock) {
        buildJsonObject {
            put("physical_requests", physical.get())
            put("downloaded_bytes", bytes.get())
            put("singleflight_joins", joined.get())
            put("cache_hits", cacheHits.get())
            put("active_requests", active)
            put("reserved_interactive_slots", effectiveInteractiveReservation)
            put("queued_requests", queue.size)
            put("queue_rejections", queueRejections.get())
            put("queue_timeout_ms", queueTimeoutMillis)
            put("measured_admissions", measuredAdmissions.get())
            put("queue_wait_total_ms", queueWaitNanos.get() / 1_000_000)
            put("queue_wait_max_ms", maximumQueueWaitNanos.get() / 1_000_000)
            put("waiting_shared_reads", waitingJoins)
            put("queue_capacity", maxQueued)
            put("shared_waiter_capacity", maxJoined)
            put("peak_queued_requests", peakQueued)
            put("capacity_rejections", rejected)
            put("circuit", circuits["core"]?.metrics() ?: GitHubRequestCircuit().metrics())
            put("circuit_scope_count", circuits.size)
            put(
                "circuits",
                kotlinx.serialization.json.buildJsonObject {
                    circuits.toSortedMap().forEach { (scope, circuit) -> put(scope, circuit.metrics()) }
                }
            )
        }
    }
}
