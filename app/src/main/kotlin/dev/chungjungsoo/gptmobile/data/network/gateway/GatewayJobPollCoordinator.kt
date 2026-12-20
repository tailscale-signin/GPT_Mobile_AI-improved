package dev.chungjungsoo.gptmobile.data.network.gateway

import dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth
import dev.chungjungsoo.gptmobile.data.network.NetworkClient
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import dev.chungjungsoo.gptmobile.data.network.ProviderRetryPolicy
import dev.chungjungsoo.gptmobile.data.research.researchHash
import java.util.WeakHashMap
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class GatewayJobPollResponse(val status: Int, val retryAfter: String?, val bodyCharacters: Int = 0)

/** One read owner and response-based deadline per authenticated saved job; no background timer. */
internal class GatewayJobPollCoordinator(
    private val elapsedMillis: () -> Long = { System.nanoTime() / 1_000_000 },
    private val wallMillis: () -> Long = System::currentTimeMillis
) {
    private data class Observation(val result: GatewayJobResult?, val terminal: Boolean, val weight: Long)
    private class Entry {
        val read = Mutex()
        var users = 0
        var revision = 0L
        var runtime: String? = null
        var nextAllowedAt = Long.MIN_VALUE
        var retryAfterAt = Long.MIN_VALUE
        var transportRetryAt = Long.MIN_VALUE
        var consecutiveTransportFailures = 0
        var observation: Observation? = null
        val changes = MutableStateFlow(0L)
        var readers = 0
        var resultExpired = false
        var invalidated = false
        var resultReadDeferred = false
        var progressRevision: Int? = null
        var replaySequence = 0
        var replayCursorReset = false
        var streamRetryAt = Long.MIN_VALUE
        var streamFailures = 0
        var generation: String? = null
        var heartbeatAt: Long? = null
        var progressAt: Long? = null
        var progressStatus: String? = null
        var streamState = GatewayJobStreamState.NOT_ATTEMPTED
        var streamAttemptRuntime: String? = null
    }

    private val lock = Any()
    private val entries = linkedMapOf<String, Entry>()

    init {
        synchronized(instances) { instances[this] = Unit }
    }

    suspend fun read(
        identity: String,
        jobId: String,
        runtime: () -> String,
        beforeLoad: (suspend () -> Boolean)? = null,
        load: suspend (received: (GatewayJobPollResponse) -> Unit) -> GatewayJobResult?
    ): GatewayJobResult? {
        val key = "$identity|$jobId"
        val entry = synchronized(lock) {
            entries.getOrPut(key) { Entry() }.also { it.users++ }
        }
        var dispatchedRead = false
        try {
            return entry.read.withLock {
                currentCoroutineContext().ensureActive()
                val readRuntime = runtime()
                synchronized(lock) {
                    refreshRuntime(entry, readRuntime)
                    if (entry.resultExpired || entry.transportRetryAt > elapsedMillis()) return@withLock null
                    val observation = entry.observation
                    if (observation != null && (observation.terminal || entry.nextAllowedAt > elapsedMillis())) return@withLock observation.result
                }
                // A cancelled body read can still have received Retry-After. The
                // next observer waits for that deadline without inventing a result.
                val remaining = synchronized(lock) { ProviderRetryPolicy.remainingMillis(entry.nextAllowedAt, elapsedMillis()) }
                if (remaining > 0) delay(remaining)
                currentCoroutineContext().ensureActive()
                if (beforeLoad?.invoke() == false) {
                    synchronized(lock) {
                        // Replay supplied a cooldown. Keep a lightweight wait receipt;
                        // the next consumer observes it without sleeping or inventing a result.
                        entry.observation = Observation(null, false, 0)
                        entry.resultReadDeferred = true
                        changed(entry)
                    }
                    return@withLock null
                }
                currentCoroutineContext().ensureActive()
                synchronized(lock) {
                    entry.readers++
                    entry.resultReadDeferred = false
                    dispatchedRead = true
                    changed(entry)
                }
                val revision = synchronized(lock) { entry.revision }
                var responseReceived = false
                var responseStatus: Int? = null
                var retainedWeight = 1024L
                val receive: (GatewayJobPollResponse) -> Unit = { response ->
                    responseReceived = true
                    responseStatus = response.status
                    retainedWeight = 1024L + response.bodyCharacters.coerceAtLeast(0).toLong() * 4L
                    val serverWait = response.retryAfter?.let { ProviderRetryPolicy.retryAfterMillis(it, wallMillis()) }
                    val wait = serverWait?.coerceAtLeast(DEFAULT_INTERVAL_MILLIS) ?: DEFAULT_INTERVAL_MILLIS
                    synchronized(lock) {
                        // Invalidating stale result evidence does not erase a
                        // deadline supplied by an already dispatched read.
                        entry.nextAllowedAt = maxOf(entry.nextAllowedAt, ProviderRetryPolicy.deadlineMillis(elapsedMillis(), wait))
                        if (serverWait != null) entry.retryAfterAt = maxOf(entry.retryAfterAt, ProviderRetryPolicy.deadlineMillis(elapsedMillis(), serverWait))
                        val observedRuntime = runtime()
                        if (entry.runtime != null && entry.runtime != observedRuntime) clearProgress(entry)
                        entry.runtime = observedRuntime
                        changed(entry)
                    }
                }
                val result = try {
                    load(receive)
                } catch (failure: java.io.IOException) {
                    // A thrown disconnect must honor the same shared cooldown as a
                    // missing response. Never resubmit the job or swallow cancellation.
                    currentCoroutineContext().ensureActive()
                    synchronized(lock) {
                        if (entry.revision == revision && !responseReceived && runtime() == readRuntime) {
                            recordTransportFailure(entry)
                            changed(entry)
                        }
                    }
                    throw failure
                }
                currentCoroutineContext().ensureActive()
                synchronized(lock) {
                    if (entry.revision != revision) return@withLock null
                    if (responseReceived) {
                        entry.consecutiveTransportFailures = 0
                        entry.transportRetryAt = Long.MIN_VALUE
                    } else {
                        recordTransportFailure(entry)
                    }
                    // A failed attempt belongs to the epoch that started it.
                    // A successful exchange can discover a new server instance.
                    entry.runtime = if (responseReceived) runtime() else readRuntime
                    val terminal = responseStatus == 200 &&
                        result != null &&
                        result.status.lowercase() in setOf("completed", "failed", "cancelled", "canceled", "interrupted") &&
                        result.terminal != false &&
                        result.continuationAllowed != true
                    // HTTP 410 retires this saved endpoint, without proving the job succeeded.
                    entry.resultExpired = responseStatus == 410
                    entry.observation = Observation(result, terminal, retainedWeight)
                    entry.invalidated = false
                    changed(entry)
                    result
                }
            }
        } finally {
            synchronized(lock) {
                if (dispatchedRead) entry.readers--
                changed(entry)
                entry.users--
                // Expired/terminal owners can leave the cache. Active cooldowns
                // retain their lightweight deadline even under cache pressure.
                while (entries.size > 128) {
                    val unused = entries.entries.firstOrNull {
                        it.value.users == 0 && (it.value.observation?.terminal == true || maxOf(it.value.nextAllowedAt, it.value.transportRetryAt) <= elapsedMillis())
                    } ?: break
                    entries.remove(unused.key)
                }
                var weight = entries.values.sumOf { it.observation?.weight ?: 0L }
                for (candidate in entries.values) {
                    if (weight <= MAX_RETAINED_WEIGHT) break
                    if (candidate.users != 0) continue
                    weight -= candidate.observation?.weight ?: 0L
                    candidate.observation = null
                }
            }
        }
    }

    /** Also gates the connection policy's bounded reconnect after a response body fails. */
    suspend fun awaitReadPermission(identity: String, jobId: String) {
        val remaining = remaining(identity, jobId)
        if (remaining > 0) delay(remaining)
        currentCoroutineContext().ensureActive()
    }

    fun remaining(identity: String, jobId: String): Long = synchronized(lock) {
        entries["$identity|$jobId"]?.let { ProviderRetryPolicy.remainingMillis(maxOf(it.nextAllowedAt, it.transportRetryAt), elapsedMillis()) } ?: 0L
    }

    /** A mutation discards evidence across verified/unverified authority aliases on the same credentials. */
    fun invalidate(identity: String, jobId: String) = synchronized(lock) {
        forEachRouteEntry(identity, jobId) { entry ->
            entry.revision++
            entry.observation = null
            entry.resultExpired = false
            entry.invalidated = true
            changed(entry)
        }
    }

    /** Accepted replay events may invalidate old state, but never shorten Retry-After. */
    fun observeProgress(identity: String, jobId: String, progress: GatewayProgress) = synchronized(lock) {
        if (progress.jobId != null && progress.jobId != jobId) return@synchronized
        val observed = entries["$identity|$jobId"]
        observed?.let { entry ->
            entry.heartbeatAt = elapsedMillis()
            val generation = progress.generation?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,128}")) }
            if (generation != null && generation != entry.generation) {
                entry.generation = generation
                entry.progressRevision = null
                entry.replaySequence = 0
                entry.progressAt = null
            }
            val sequence = progress.sequence?.takeIf { it >= 0 }
            if (sequence != null) {
                if (progress.replayGap == true || progress.generationChanged == true) {
                    entry.replayCursorReset = true
                    entry.replaySequence = sequence
                } else {
                    entry.replaySequence = maxOf(entry.replaySequence, sequence)
                }
            }
            val event = progress.event?.lowercase()
            val meaningful = event != null && event in PROGRESS_EVENTS
            if (meaningful && sequence != null && (entry.progressRevision == null || sequence > requireNotNull(entry.progressRevision))) {
                entry.progressRevision = sequence
                entry.progressAt = elapsedMillis()
            }
            entry.progressStatus = progress.status?.lowercase()?.takeIf { it in JOB_STATUSES } ?: entry.progressStatus
            changed(entry)
        }
        forEachRouteEntry(identity, jobId) { entry ->
            val saved = entry.observation?.result
            if (progress.replayGap == true ||
                progress.generationChanged == true ||
                progress.resultAvailable == true &&
                saved?.resultAvailable != true ||
                progress.status != null &&
                !progress.status.equals(saved?.status, ignoreCase = true)
            ) {
                entry.revision++
                entry.observation = null
                changed(entry)
            }
        }
    }

    /** One shared replay owner at a time, with bounded reconnect and the original cursor. */
    fun beginStream(identity: String, jobId: String, runtime: String): Boolean = synchronized(lock) {
        val entry = entries["$identity|$jobId"] ?: return@synchronized false
        refreshRuntime(entry, runtime)
        if (entry.resultExpired || entry.observation?.terminal == true || entry.streamState in setOf(GatewayJobStreamState.CONNECTING, GatewayJobStreamState.ACTIVE)) return@synchronized false
        // A late recovery pass can miss the gap between result and stream deadlines.
        // Give a deferred result its turn before a busy events endpoint can defer it again.
        if (entry.resultReadDeferred) return@synchronized false
        if (entry.streamAttemptRuntime == runtime && entry.streamRetryAt > elapsedMillis()) return@synchronized false
        entry.streamAttemptRuntime = runtime
        entry.streamState = GatewayJobStreamState.CONNECTING
        changed(entry)
        true
    }

    fun streamState(identity: String, jobId: String, runtime: String, state: GatewayJobStreamState) = synchronized(lock) {
        entries["$identity|$jobId"]?.let {
            refreshRuntime(it, runtime)
            it.streamAttemptRuntime = runtime
            it.streamState = state
            when (state) {
                GatewayJobStreamState.ACTIVE -> it.streamFailures = 0
                GatewayJobStreamState.LOST, GatewayJobStreamState.CAPABILITY_UNAVAILABLE -> {
                    it.streamFailures = (it.streamFailures + 1).coerceAtMost(5)
                    it.streamRetryAt = ProviderRetryPolicy.deadlineMillis(elapsedMillis(), (DEFAULT_INTERVAL_MILLIS shl it.streamFailures).coerceAtMost(60_000L))
                }
                GatewayJobStreamState.UNSUPPORTED -> it.streamRetryAt = ProviderRetryPolicy.deadlineMillis(elapsedMillis(), 60_000L)
                GatewayJobStreamState.AUTHORITY_CHANGED -> it.streamRetryAt = Long.MAX_VALUE
                GatewayJobStreamState.SLICE_COMPLETE, GatewayJobStreamState.ENDED, GatewayJobStreamState.CANCELLED -> {
                    it.streamRetryAt = ProviderRetryPolicy.deadlineMillis(elapsedMillis(), DEFAULT_INTERVAL_MILLIS)
                }
                else -> Unit
            }
            // Neither a reconnect nor an observer cancellation can erase a
            // server-supplied delay. The stream also rechecks authority at opening.
            val retryAfterResultWindow = if (it.retryAfterAt > elapsedMillis()) ProviderRetryPolicy.deadlineMillis(it.retryAfterAt, DEFAULT_INTERVAL_MILLIS) else it.retryAfterAt
            it.streamRetryAt = maxOf(it.streamRetryAt, retryAfterResultWindow)
            changed(it)
        }
    }

    fun streamResponse(identity: String, jobId: String, retryAfter: String?) = synchronized(lock) {
        entries["$identity|$jobId"]?.let { entry ->
            retryAfter?.let { ProviderRetryPolicy.retryAfterMillis(it, wallMillis()) }?.let { wait ->
                entry.nextAllowedAt = maxOf(entry.nextAllowedAt, ProviderRetryPolicy.deadlineMillis(elapsedMillis(), wait.coerceAtLeast(DEFAULT_INTERVAL_MILLIS)))
                entry.retryAfterAt = maxOf(entry.retryAfterAt, ProviderRetryPolicy.deadlineMillis(elapsedMillis(), wait))
            }
            changed(entry)
        }
    }

    fun heartbeat(identity: String, jobId: String) = synchronized(lock) {
        entries["$identity|$jobId"]?.let {
            it.heartbeatAt = elapsedMillis()
            changed(it)
        }
    }

    fun cursor(identity: String, jobId: String, afterSequence: Int): Pair<Int, String?> = synchronized(lock) {
        val entry = entries["$identity|$jobId"]
        val sequence = if (entry?.replayCursorReset == true) entry.replaySequence else maxOf(afterSequence.coerceAtLeast(0), entry?.replaySequence ?: 0)
        sequence to entry?.generation
    }

    fun snapshot(identity: String, jobId: String, runtime: String): GatewayJobObservation = synchronized(lock) {
        entries["$identity|$jobId"]?.let {
            refreshRuntime(it, runtime)
            snapshot(it)
        } ?: GatewayJobObservation()
    }

    /** Conflated metadata only; collecting never starts HTTP, a timer, or a mutation. */
    fun observations(identity: String, jobId: String, runtime: () -> String): Flow<GatewayJobObservation> = flow {
        val entry = synchronized(lock) { entries.getOrPut("$identity|$jobId") { Entry() }.also { it.users++ } }
        try {
            emitAll(
                entry.changes.map {
                    synchronized(lock) {
                        refreshRuntime(entry, runtime())
                        snapshot(entry)
                    }
                }
            )
        } finally {
            synchronized(lock) {
                entry.users--
                while (entries.size > 128) {
                    val unused = entries.entries.firstOrNull {
                        it.value.users == 0 && maxOf(it.value.nextAllowedAt, it.value.transportRetryAt) <= elapsedMillis()
                    } ?: break
                    entries.remove(unused.key)
                }
            }
        }
    }

    private fun recordTransportFailure(entry: Entry) {
        entry.consecutiveTransportFailures = (entry.consecutiveTransportFailures + 1).coerceAtMost(5)
        val wait = (DEFAULT_INTERVAL_MILLIS shl entry.consecutiveTransportFailures).coerceAtMost(60_000L)
        entry.transportRetryAt = ProviderRetryPolicy.deadlineMillis(elapsedMillis(), wait)
    }

    private fun refreshRuntime(entry: Entry, runtime: String) {
        if (entry.runtime != null && entry.runtime != runtime) {
            entry.observation = null
            entry.resultExpired = false
            entry.transportRetryAt = Long.MIN_VALUE
            entry.consecutiveTransportFailures = 0
            clearProgress(entry)
            entry.invalidated = true
            // Runtime changes discard evidence, never an already received Retry-After.
            entry.revision++
            changed(entry)
        }
        entry.runtime = runtime
    }

    private fun clearProgress(entry: Entry) {
        entry.progressRevision = null
        entry.replaySequence = 0
        entry.replayCursorReset = false
        entry.streamRetryAt = Long.MIN_VALUE
        entry.streamFailures = 0
        entry.resultReadDeferred = false
        entry.generation = null
        entry.heartbeatAt = null
        entry.progressAt = null
        entry.progressStatus = null
        entry.streamAttemptRuntime = null
        entry.streamState = GatewayJobStreamState.NOT_ATTEMPTED
    }

    private fun snapshot(entry: Entry): GatewayJobObservation {
        val now = elapsedMillis()
        val terminal = entry.observation?.terminal == true
        val remaining = if (terminal || entry.resultExpired) 0L else ProviderRetryPolicy.remainingMillis(maxOf(entry.nextAllowedAt, entry.transportRetryAt), now)
        return GatewayJobObservation(
            progressRevision = entry.progressRevision,
            generationHash = entry.generation?.let(::researchHash),
            heartbeatAgeMillis = entry.heartbeatAt?.let { (now - it).coerceAtLeast(0) },
            progressAgeMillis = entry.progressAt?.let { (now - it).coerceAtLeast(0) },
            waitReason = when {
                entry.resultExpired -> GatewayJobWaitReason.RESULT_EXPIRED
                terminal -> GatewayJobWaitReason.TERMINAL
                entry.streamState in setOf(GatewayJobStreamState.CONNECTING, GatewayJobStreamState.ACTIVE) -> GatewayJobWaitReason.STREAMING
                entry.transportRetryAt > now -> GatewayJobWaitReason.TRANSPORT_BACKOFF
                entry.retryAfterAt > now -> GatewayJobWaitReason.RETRY_AFTER
                entry.nextAllowedAt > now -> GatewayJobWaitReason.POLL_INTERVAL
                entry.readers > 0 -> GatewayJobWaitReason.READING
                entry.invalidated -> GatewayJobWaitReason.INVALIDATED
                (entry.observation?.result?.status?.lowercase() ?: entry.progressStatus) == "waiting_for_client_tool" -> GatewayJobWaitReason.CLIENT_TOOL
                entry.observation != null || entry.progressRevision != null -> GatewayJobWaitReason.SAVED_RESULT
                else -> GatewayJobWaitReason.UNOBSERVED
            },
            streamState = entry.streamState,
            nextObservationDelayMillis = remaining,
            nextObservationAtMillis = remaining.takeIf { it > 0 }?.let { ProviderRetryPolicy.deadlineMillis(wallMillis(), it) },
            resultReadDeferred = entry.resultReadDeferred,
            terminal = terminal
        )
    }

    private fun changed(entry: Entry) {
        entry.changes.value++
    }

    private inline fun forEachRouteEntry(identity: String, jobId: String, action: (Entry) -> Unit) {
        val route = identity.substringBefore('|')
        for ((key, entry) in entries) {
            if (key.substringBefore('|') == route && key.endsWith("|$jobId")) action(entry)
        }
    }

    companion object {
        const val DEFAULT_INTERVAL_MILLIS = 2_000L
        private const val MAX_RETAINED_WEIGHT = 16L * 1024 * 1024 + 64 * 1024
        private val JOB_STATUSES = setOf("queued", "pending", "running", "resuming", "waiting_for_client_tool", "completed", "failed", "cancelled", "canceled", "interrupted")
        private val PROGRESS_EVENTS = setOf(
            "started", "job_started", "job_created", "job_terminal", "job_finalizing", "gateway_snapshot", "checkpoint", "memory_checkpoint",
            "round_started", "model_round", "model_started", "model_completed", "context_prepared", "synthesis_started",
            "tool_started", "tool_completed", "tool_failed", "tool_result", "tool_result_replayed", "tools_requested", "remote_tool_handoff",
            "prefetch_completed", "prefetch_failed", "workflow_preload_completed", "workflow_preload_failed", "completed", "failed", "cancelled"
        )
        private val owners = WeakHashMap<NetworkClient, GatewayJobPollCoordinator>()
        private val instances = WeakHashMap<GatewayJobPollCoordinator, Unit>()

        /** The normal API and provider recovery API use the same network owner. */
        fun forNetwork(network: NetworkClient): GatewayJobPollCoordinator = synchronized(owners) {
            owners.getOrPut(network) { GatewayJobPollCoordinator() }
        }

        /** Continuation/tool-result POSTs discard old observations; they never waive a received deadline. */
        fun continuing(config: ProviderRequestConfig) {
            val job = config.extraHeaders.entries.firstOrNull { it.key.equals("X-Gateway-Job-ID", true) }?.value
                ?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,128}")) } ?: return
            val identity = gatewayJobObservationIdentity(config)
            synchronized(instances) { instances.keys.toList() }.forEach { it.invalidate(identity, job) }
        }

        /** Accepted command bindings are immutable and need no refresh during a known job cooldown. */
        fun remaining(config: ProviderRequestConfig, jobId: String): Long {
            val identity = gatewayJobObservationIdentity(config)
            return synchronized(instances) { instances.keys.toList() }.maxOfOrNull { it.remaining(identity, jobId) } ?: 0L
        }
    }
}

/** Different credentials/accounts cannot share results; display profiles on the same route can. */
internal fun gatewayJobObservationIdentity(config: ProviderRequestConfig): String {
    val authority = config.extraHeaders.entries
        .filter { it.key.equals("X-Gateway-Installation-ID", true) || it.key.equals("X-Gateway-Principal-ID", true) }
        .sortedBy { it.key.lowercase() }.joinToString("\n") { "${it.key.lowercase()}:${it.value}" }
    return "${GatewayClientDiagnostics.routeIdentity(config)}|${researchHash(authority)}"
}

internal fun gatewayJobObservationEpoch(config: ProviderRequestConfig): String =
    "${LocalServiceHealth.networkEpoch}|${GatewayClientDiagnostics.runtimeEpoch(config)}"
