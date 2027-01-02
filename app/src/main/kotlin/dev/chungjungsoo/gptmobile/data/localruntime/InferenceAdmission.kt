package dev.chungjungsoo.gptmobile.data.localruntime

import java.util.UUID
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Resource identity is stage-specific. Credentials belong in a digest, never in this key. */
internal data class ResourceRequest(
    val ownerId: String = UUID.randomUUID().toString(),
    val resourceKeys: Set<String> = emptySet(),
    val exclusiveKeys: Set<String> = emptySet(),
    val generation: Long = 0,
    val benchmark: Boolean = false,
    val isolatedMeasurement: Boolean = benchmark,
    val queueTimeoutMillis: Long? = null,
    val endpointConcurrency: Int = 4,
    val queueObservationIntervalMillis: Long? = null
) {
    init {
        require(ownerId.isNotBlank() && generation >= 0 && endpointConcurrency > 0)
        require(exclusiveKeys.all { it in resourceKeys })
        require(queueTimeoutMillis == null || queueTimeoutMillis > 0)
        require(queueObservationIntervalMillis == null || queueObservationIntervalMillis > 0)
        require(resourceKeys.none { it.isBlank() })
    }
    companion object {
        const val LOCAL_RUNTIME = "local_runtime"
        fun local(ownerId: String, generation: Long = 0) = ResourceRequest(ownerId, setOf(LOCAL_RUNTIME), setOf(LOCAL_RUNTIME), generation)
        fun remote(ownerId: String, endpointKey: String, generation: Long = 0, concurrency: Int = 4) = ResourceRequest(ownerId, setOf("remote:$endpointKey"), generation = generation, endpointConcurrency = concurrency)
    }
}

internal data class ResourceLease(
    val leaseId: String,
    val ownerId: String,
    val generation: Long,
    val resourceKeys: Set<String>,
    val acquiredMonotonicMillis: Long,
    val queueMillis: Long,
    val isolatedMeasurement: Boolean,
    val measuredUnderSharedLoad: Boolean
)

internal sealed interface AdmissionOutcome {
    data class Waiting(val ownerId: String, val resourceKeys: Set<String>, val blockingOwners: List<String>, val benchmarkBlocker: Boolean, val queueMillis: Long) : AdmissionOutcome
    data class Acquired(val lease: ResourceLease) : AdmissionOutcome
    data class Released(val leaseId: String, val generation: Long) : AdmissionOutcome
}

internal class AdmissionExpiredException(val request: ResourceRequest) : IllegalStateException("ADMISSION_EXPIRED: Resource wait reached the accepted task deadline; no provider request was dispatched.")

internal class AdmissionCapacityException : IllegalStateException("ADMISSION_CAPACITY: The inference waiting queue is full. Retry after active work finishes; no provider request was dispatched.")

internal class SpeculativeAdmissionUnavailable : IllegalStateException("SPECULATIVE_ADMISSION_UNAVAILABLE: No spare inference capacity; no provider request was dispatched.")

/**
 * One process-owned resource scheduler. Isolated measurements exclude interfering work only
 * while a trial holds its lease. Conflicting work enters in queue order at each trial boundary.
 * Queueing has no implicit provider timeout; only an explicit task deadline may expire it.
 */
internal object InferenceAdmission {
    internal const val MAX_WAITING = 256
    private val mutex = Mutex()
    private data class Resources(
        val keys: Set<String>,
        val exclusiveKeys: Set<String>,
        val isolatedMeasurement: Boolean,
        val benchmark: Boolean,
        val concurrency: Map<String, Int>
    )
    private data class Held(val lease: ResourceLease, val resources: Resources, val rootLeaseId: String, val replayReader: Boolean = false)
    private data class Waiter(val id: String, val resources: Resources, val rootLeaseId: String?, val sequence: Long)
    private val held = linkedMapOf<String, Held>()
    private val waiting = linkedMapOf<String, Waiter>()
    private val waitingObservations = linkedMapOf<String, AdmissionOutcome.Waiting>()
    private var sequence = 0L
    private var changed = CompletableDeferred<Unit>()
    private val availabilityEpoch = MutableStateFlow(0L)
    val availability: StateFlow<Long> get() = availabilityEpoch
    private val waitingState = MutableStateFlow<List<AdmissionOutcome.Waiting>>(emptyList())
    val blockers: StateFlow<List<AdmissionOutcome.Waiting>> get() = waitingState

    @Volatile private var exclusiveBusy = false
    val isExclusiveBusy: Boolean get() = exclusiveBusy

    @Volatile var hasLocalRuntimeWork = false
        private set
    private fun now() = System.nanoTime() / 1_000_000L
    private class Owner(val rootLeaseId: String, val lease: ResourceLease) : AbstractCoroutineContextElement(Owner) {
        companion object Key : CoroutineContext.Key<Owner>
    }

    /** Context can outlive its scope in detached producers; only a live lease grants nesting. */
    private fun liveOwner(owner: Owner?): Held? = owner?.let { inherited ->
        held[inherited.lease.leaseId]?.takeIf { it.rootLeaseId == inherited.rootLeaseId && it.lease == inherited.lease }
    }

    /** Nested cleanup retains its ancestor's exclusions, with each endpoint's own limit. */
    private fun resources(request: ResourceRequest, inherited: Held?): Resources {
        val prior = inherited?.resources
        val keys = prior?.keys.orEmpty() + request.resourceKeys
        return Resources(
            keys,
            prior?.exclusiveKeys.orEmpty() + request.exclusiveKeys,
            request.isolatedMeasurement || prior?.isolatedMeasurement == true,
            request.benchmark || prior?.benchmark == true,
            keys.associateWith { key ->
                minOf(prior?.concurrency?.get(key) ?: Int.MAX_VALUE, request.endpointConcurrency.takeIf { key in request.resourceKeys } ?: Int.MAX_VALUE)
            }
        )
    }

    private fun observeWaiting(id: String, observation: AdmissionOutcome.Waiting?) {
        if (observation == null) waitingObservations.remove(id) else waitingObservations[id] = observation
        waitingState.value = waitingObservations.values.toList()
    }

    private fun signal() {
        exclusiveBusy = held.values.any { it.resources.isolatedMeasurement } || waiting.values.any { it.resources.isolatedMeasurement }
        hasLocalRuntimeWork = held.values.any { ResourceRequest.LOCAL_RUNTIME in it.resources.keys } || waiting.values.any { ResourceRequest.LOCAL_RUNTIME in it.resources.keys }
        availabilityEpoch.value++
        changed.complete(Unit)
        changed = CompletableDeferred()
    }

    private fun conflicts(a: Resources, b: Resources): Boolean =
        a.isolatedMeasurement ||
            b.isolatedMeasurement ||
            a.keys.intersect(b.keys).any { it in a.exclusiveKeys || it in b.exclusiveKeys }

    private fun blockers(waiter: Waiter): List<Held> {
        val others = held.values.filter { it.rootLeaseId != waiter.rootLeaseId }
        // Recursive wrappers retain the same reservation until their own
        // cleanup, without consuming another independent endpoint slot.
        val occupied = waiter.resources.keys.associateWith { key ->
            others.filter { key in it.resources.keys }.map { it.rootLeaseId }.distinct().size
        }
        return others.filter { owner ->
            conflicts(waiter.resources, owner.resources) ||
                waiter.resources.keys.intersect(owner.resources.keys).any { key ->
                    occupied.getValue(key) >= minOf(waiter.resources.concurrency.getValue(key), owner.resources.concurrency.getValue(key))
                }
        }
    }

    private fun earlierConflict(waiter: Waiter): Boolean {
        // Earlier independent waiters may require this live root to finish. Its
        // nested work can acquire dependencies while still checking live holders.
        if (waiter.rootLeaseId != null) return false
        return waiting.values.any { other ->
            other.id != waiter.id &&
                other.sequence < waiter.sequence &&
                (conflicts(waiter.resources, other.resources) || waiter.resources.keys.intersect(other.resources.keys).isNotEmpty())
        }
    }

    suspend fun <T> admit(request: ResourceRequest, onState: suspend (AdmissionOutcome) -> Unit = {}, block: suspend (ResourceLease) -> T): T {
        val inheritedContext = coroutineContext[Owner]
        val waitClock = coroutineContext[InferenceAdmissionWaitClock]
        val id = UUID.randomUUID().toString()
        val started = now()
        val waiter = mutex.withLock {
            val inherited = liveOwner(inheritedContext)
            check(inherited == null || !request.benchmark) { "Cannot start a benchmark inside active inference." }
            Waiter(id, resources(request, inherited), inherited?.rootLeaseId, sequence++).also {
                // Bound suspended callers even while an isolated benchmark owns the
                // resource. An independent or nested request that can enter now is
                // still allowed; queue pressure must not prevent owner cleanup.
                if (waiting.size >= MAX_WAITING && (blockers(it).isNotEmpty() || earlierConflict(it))) throw AdmissionCapacityException()
                waiting[id] = it
                signal()
            }
        }
        var lease: ResourceLease? = null
        var rootLeaseId = id
        suspend fun acquire(): ResourceLease {
            var lastBlocker: Triple<List<String>, Boolean, Set<String>>? = null
            var refreshObservation = false
            while (true) {
                var observation: AdmissionOutcome.Waiting? = null
                val pause = mutex.withLock {
                    val inherited = liveOwner(inheritedContext)
                    val current = waiter.copy(resources = resources(request, inherited), rootLeaseId = inherited?.rootLeaseId)
                    if (waiting[id] != current) {
                        waiting[id] = current
                        signal()
                    }
                    val owners = blockers(current)
                    if (owners.isEmpty() && !earlierConflict(current)) {
                        val acquired = ResourceLease(id, request.ownerId, request.generation, current.resources.keys, now(), (now() - started).coerceAtLeast(0), current.resources.isolatedMeasurement, held.values.any { it.rootLeaseId != current.rootLeaseId })
                        rootLeaseId = current.rootLeaseId ?: id
                        held[id] = Held(acquired, current.resources, rootLeaseId)
                        waiting.remove(id)
                        observeWaiting(id, null)
                        lease = acquired
                        signal()
                        null
                    } else {
                        val ownerNames = owners.map { it.lease.ownerId }.distinct()
                        val benchmark = owners.any { it.resources.benchmark } || waiting.values.any { it.id != id && it.resources.isolatedMeasurement && it.sequence < current.sequence }
                        val key = Triple(ownerNames, benchmark, current.resources.keys)
                        if (lastBlocker != key || refreshObservation) {
                            observation = AdmissionOutcome.Waiting(request.ownerId, current.resources.keys, ownerNames, benchmark, (now() - started).coerceAtLeast(0))
                            observeWaiting(id, requireNotNull(observation))
                            lastBlocker = key
                            refreshObservation = false
                        }
                        changed
                    }
                }
                waitClock?.waiting(id, pause != null)
                observation?.let { onState(it) }
                if (pause == null) return checkNotNull(lease)
                if (request.queueObservationIntervalMillis != null) {
                    refreshObservation = withTimeoutOrNull(request.queueObservationIntervalMillis) {
                        pause.await()
                        false
                    } ?: true
                } else {
                    pause.await()
                }
            }
        }
        try {
            val acquired = request.queueTimeoutMillis?.let { timeout -> withTimeoutOrNull(timeout) { acquire() } ?: throw AdmissionExpiredException(request) } ?: acquire()
            onState(AdmissionOutcome.Acquired(acquired))
            return withContext(Owner(rootLeaseId, acquired)) { block(acquired) }
        } finally {
            waitClock?.waiting(id, false)
            withContext(NonCancellable) {
                mutex.withLock {
                    waiting.remove(id)
                    observeWaiting(id, null)
                    // Identity and generation fence prevent stale cleanup releasing a successor.
                    val current = held[id]
                    if (current?.lease?.generation == request.generation && current.lease.ownerId == request.ownerId) held.remove(id)
                    signal()
                }
                lease?.let { onState(AdmissionOutcome.Released(it.leaseId, it.generation)) }
            }
        }
    }

    private class RemoteTask(val ownerId: String, val generation: Long, val onState: suspend (AdmissionOutcome) -> Unit) : AbstractCoroutineContextElement(RemoteTask) {
        companion object Key : CoroutineContext.Key<RemoteTask>
    }

    /** A task keeps its observation identity between rounds without reserving inference capacity. */
    suspend fun <T> remoteTask(ownerId: String, generation: Long = 0, onState: suspend (AdmissionOutcome) -> Unit = {}, block: suspend () -> T): T =
        withContext(RemoteTask(ownerId, generation, onState)) { block() }

    /** Only collection of an actual remote provider round holds the resource lease. */
    fun <T> remoteFlow(
        upstream: Flow<T>,
        endpointKey: String,
        queueTimeoutMillis: Long? = null,
        opportunistic: Boolean = false
    ): Flow<T> = channelFlow {
        val task = coroutineContext[RemoteTask]
        val request = ResourceRequest.remote(task?.ownerId ?: UUID.randomUUID().toString(), endpointKey, task?.generation ?: 0)
            .copy(queueTimeoutMillis = queueTimeoutMillis)
        if (opportunistic) {
            // No waiting entry, no shared foreground progress-clock pause, and
            // no inherited reservation that could hide a second physical call.
            val replay = coroutineContext[dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkRequestContext]
            val replayPair = replay?.instantRaceControl?.variant == dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkInstantVariant.DUAL &&
                replay.executionPolicy == dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkExecutionPolicy.INTELLIGENT_EXECUTION_V1 &&
                replay.intelligenceEffort == dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.INSTANT
            trySharedRequest(request, independent = true, replayPair = replayPair) {
                upstream.collect { send(it) }
            } ?: throw SpeculativeAdmissionUnavailable()
        } else {
            shared(request, onState = { task?.onState?.invoke(it) }) { upstream.collect { send(it) } }
        }
    }

    suspend fun <T> shared(request: ResourceRequest = ResourceRequest(), onState: suspend (AdmissionOutcome) -> Unit = {}, block: suspend () -> T): T = admit(request, onState) { block() }

    suspend fun <T> tryShared(block: suspend () -> T): T? = trySharedRequest(ResourceRequest(), block = block)

    private suspend fun <T> trySharedRequest(
        request: ResourceRequest,
        independent: Boolean = false,
        replayPair: Boolean = false,
        block: suspend () -> T
    ): T? {
        val inheritedContext = coroutineContext[Owner]
        val id = UUID.randomUUID().toString()
        var rootLeaseId = id
        val lease = mutex.withLock {
            val live = liveOwner(inheritedContext)
            // An explicit replay may share only its own live isolated benchmark
            // root. Ordinary speculation must remain independently admitted.
            val replayRoot = live?.takeIf {
                replayPair &&
                    independent &&
                    it.resources.benchmark &&
                    it.resources.isolatedMeasurement &&
                    it.lease.leaseId == it.rootLeaseId &&
                    it.resources.keys.isEmpty() &&
                    request.resourceKeys.size == 1 &&
                    request.resourceKeys.single().startsWith("remote:") &&
                    request.exclusiveKeys.isEmpty()
            }
            val inherited = if (independent) replayRoot else live
            val candidate = Waiter(id, resources(request, inherited), inherited?.rootLeaseId, sequence)
            if (blockers(candidate).isNotEmpty() || earlierConflict(candidate)) return null
            if (replayRoot != null) {
                // Count actual child endpoint leases, not the common isolation root.
                val peers = held.values.filter { it.rootLeaseId == replayRoot.rootLeaseId && it.resources.keys.intersect(request.resourceKeys).isNotEmpty() }
                if (peers.any { it.replayReader } || peers.size >= minOf(2, request.endpointConcurrency) || request.endpointConcurrency < 2) return null
            }
            // Keep the last endpoint slot available to foreground work. The
            // primary may still be preparing its request when speculation starts.
            val hasSpareCapacity = candidate.resources.keys.all { key ->
                val occupants = held.values.filter { key in it.resources.keys }
                val limit = occupants.fold(candidate.resources.concurrency.getValue(key)) { cap, holder ->
                    minOf(cap, holder.resources.concurrency.getValue(key))
                }
                occupants.map { it.rootLeaseId }.distinct().size < limit - 1
            }
            if (independent && replayRoot == null && !hasSpareCapacity) {
                return null
            }
            rootLeaseId = candidate.rootLeaseId ?: id
            ResourceLease(id, request.ownerId, request.generation, candidate.resources.keys, now(), 0, candidate.resources.isolatedMeasurement, held.values.any { it.rootLeaseId != candidate.rootLeaseId }).also {
                held[id] = Held(it, candidate.resources, rootLeaseId, replayReader = replayRoot != null)
                signal()
            }
        }
        return try {
            withContext(Owner(rootLeaseId, lease)) { block() }
        } finally {
            withContext(NonCancellable) {
                mutex.withLock {
                    held.remove(id)
                    signal()
                }
            }
        }
    }

    /** Read-only provenance for the lease already owned by this coroutine. */
    suspend fun currentLease(): ResourceLease? {
        val owner = coroutineContext[Owner]
        return mutex.withLock { liveOwner(owner)?.lease }
    }

    suspend fun <T> benchmark(block: suspend () -> T): T = benchmark(onWaiting = {}, block = block)
    suspend fun <T> benchmark(onWaiting: suspend () -> Unit, block: suspend () -> T): T = admit(ResourceRequest(benchmark = true), { if (it is AdmissionOutcome.Waiting) onWaiting() }) { block() }

    /** Durable benchmark admission: wait for resource availability until acquired or explicitly canceled. */
    suspend fun <T> benchmark(ownerId: String, onState: suspend (AdmissionOutcome) -> Unit = {}, block: suspend () -> T): T =
        admit(ResourceRequest(ownerId = ownerId, benchmark = true, queueObservationIntervalMillis = 5_000), onState) { block() }

    /** Resource queue expiry is distinct from the provider deadline, which starts after admission. */
    suspend fun <T> benchmark(ownerId: String, queueTimeoutMillis: Long, onState: suspend (AdmissionOutcome) -> Unit = {}, block: suspend () -> T): T =
        admit(ResourceRequest(ownerId = ownerId, benchmark = true, queueTimeoutMillis = queueTimeoutMillis, queueObservationIntervalMillis = 5_000), onState) { block() }
    fun <T> sharedFlow(upstream: Flow<T>, request: ResourceRequest = ResourceRequest(), onState: suspend (AdmissionOutcome) -> Unit = {}): Flow<T> = channelFlow { shared(request, onState) { upstream.collect { send(it) } } }
}

/** Scheduler-owned waits pause model-progress clocks, but never an accepted overall deadline. */
internal class InferenceAdmissionWaitClock(private val now: () -> Long) : AbstractCoroutineContextElement(InferenceAdmissionWaitClock) {
    companion object Key : CoroutineContext.Key<InferenceAdmissionWaitClock>
    private val owners = mutableSetOf<String>()
    private var started: Long? = null
    private var completedMillis = 0L

    @Synchronized fun waiting(owner: String, waiting: Boolean) {
        if (waiting) {
            if (owners.add(owner) && started == null) started = now()
        } else if (owners.remove(owner) && owners.isEmpty()) {
            completedMillis += (now() - (started ?: now())).coerceAtLeast(0)
            started = null
        }
    }

    @Synchronized fun elapsedMillis(): Long = completedMillis + (started?.let { (now() - it).coerceAtLeast(0) } ?: 0L)

    @Synchronized fun isWaiting(): Boolean = owners.isNotEmpty()
}
