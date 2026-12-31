package dev.chungjungsoo.gptmobile.data.network.gateway

import android.os.SystemClock
import dev.chungjungsoo.gptmobile.data.network.ConnectionHealth
import dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth
import dev.chungjungsoo.gptmobile.data.network.LocalServiceUnavailableException
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import dev.chungjungsoo.gptmobile.data.research.researchHash
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Shared readiness for the exact authenticated route and model. Active work/pickers use a
 * short interval; the process menu subscription keeps a three-minute idle interval alive
 * across navigation. The last owner cancels metadata reads, never remote generation.
 */
@Singleton
class GatewayAvailabilityRepository internal constructor(
    private val source: GatewayAvailabilitySource,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val wallNow: () -> Long = System::currentTimeMillis,
    private val networkEpoch: () -> Long = { LocalServiceHealth.networkEpoch },
    private val processEpoch: (ProviderRequestConfig) -> String = GatewayClientDiagnostics::runtimeEpoch,
    private val routeAvailable: Flow<Boolean> = flowOf(true),
    private val routeChanges: Flow<Long> = flowOf(0L)
) {
    @Inject internal constructor(gateway: GatewayAPI, dashboard: GatewayDashboardClient, network: GatewayNetworkRecoveryMonitor) : this(GatewayAvailabilityNetworkSource(gateway, dashboard), now = SystemClock::elapsedRealtime, routeAvailable = network.routeAvailable, routeChanges = network.routeChanges)

    private class Entry(val target: GatewayAvailabilityTarget, var epoch: String, var nextCheckMillis: Long) {
        val state = MutableStateFlow(GatewayAvailability())
        var references = 0
        var activeReferences = 0
        var queuedReferences = 0
        var generation = 0L
        var polling: Job? = null
        var consecutiveFailures = 0
        var unavailableObservationKey: String? = null
        var unavailableStatus: GatewayAvailabilityStatus? = null
        var unavailableReasonCode: String? = null
        var retryObservedAtMillis: Long? = null
        var retryNotBeforeMillis = 0L
        var lastScheduledProbeMillis: Long? = null
        var cadenceMillis = GATEWAY_AVAILABILITY_POLL_MILLIS
        val wake = Channel<Unit>(Channel.CONFLATED)
        var requestedAfterMillis: Long? = null
        var forcedProbe = false
    }

    private val lock = Any()
    private val entries = linkedMapOf<String, Entry>()
    private val probes = Semaphore(2)

    internal fun observe(targets: List<GatewayAvailabilityTarget>): Flow<Map<String, GatewayAvailability>> = observe(targets, background = false)

    internal fun observeBackground(targets: List<GatewayAvailabilityTarget>): Flow<Map<String, GatewayAvailability>> = observe(targets, background = true)

    /** Durable pending work is latency-sensitive even when its chat is not visible. */
    internal fun observeQueued(targets: List<GatewayAvailabilityTarget>): Flow<Map<String, GatewayAvailability>> = observe(targets, background = false, queued = true)

    /** Coalesced accepted-Send refresh. A preparation completion never removes network backoff. */
    internal fun requestRefresh(target: GatewayAvailabilityTarget, afterMillis: Long) {
        if (target.config == null) return
        synchronized(lock) {
            val entry = entries[key(target)] ?: return
            if (entry.state.value.observedAtElapsedMillis?.let { it >= afterMillis } == true ||
                entry.requestedAfterMillis?.let { it >= afterMillis } == true
            ) {
                return
            }
            entry.requestedAfterMillis = afterMillis
            entry.forcedProbe = true
            entry.nextCheckMillis = minOf(entry.nextCheckMillis, now())
            entry.wake.trySend(Unit)
        }
    }

    private fun observe(targets: List<GatewayAvailabilityTarget>, background: Boolean, queued: Boolean = false): Flow<Map<String, GatewayAvailability>> {
        if (targets.isEmpty()) return flowOf(emptyMap())
        return combine(
            targets.map { target ->
                val states = if (target.config == null || !validGatewayAvailabilityModel(target.model)) {
                    flowOf(GatewayAvailability(status = GatewayAvailabilityStatus.CONFIGURATION_REQUIRED))
                } else {
                    observeTarget(target, background, queued)
                }
                flow {
                    states.collect { state ->
                        emit(
                            target.profileUid to state.copy(
                                gatewayName = target.gatewayName,
                                gatewayProfileUid = target.gatewayProfileUid,
                                engineeringBinding = target.engineeringBinding
                            )
                        )
                    }
                }
            }
        ) { observations -> observations.toMap() }
    }

    private fun key(target: GatewayAvailabilityTarget): String {
        val config = requireNotNull(target.config)
        return "${GatewayClientDiagnostics.routeIdentity(config)}|${researchHash(target.model)}|${researchHash(config.profileRevision.orEmpty())}"
    }

    private fun epoch(target: GatewayAvailabilityTarget) = "${networkEpoch()}|${processEpoch(requireNotNull(target.config))}"

    private fun observeTarget(target: GatewayAvailabilityTarget, background: Boolean, queued: Boolean): Flow<GatewayAvailability> = flow {
        val key = key(target)
        val entry = synchronized(lock) {
            val current = entries.getOrPut(key) { Entry(target, epoch(target), now()) }
            if (current.epoch != epoch(target)) {
                current.epoch = epoch(target)
                current.generation++
                current.state.value = current.state.value.unverified()
                current.consecutiveFailures = 0
                current.unavailableObservationKey = null
                current.unavailableStatus = null
                current.unavailableReasonCode = null
                current.retryObservedAtMillis = null
                current.retryNotBeforeMillis = 0
                current.nextCheckMillis = now()
                current.lastScheduledProbeMillis = null
            } else if ((routeAvailable as? StateFlow<Boolean>)?.value == false) {
                current.state.value = current.state.value.unverified(GatewayAvailabilityStatus.OFFLINE)
            } else {
                current.state.value = current.state.value.fresh(now())
            }
            current.references++
            if (!background) current.activeReferences++
            if (queued) {
                current.queuedReferences++
                current.wake.trySend(Unit)
            }
            if (current.polling == null) {
                current.polling = scope.launch(start = CoroutineStart.LAZY) { poll(current) }.also { it.start() }
            }
            current
        }
        try {
            emitAll(entry.state)
        } finally {
            synchronized(lock) {
                entry.references--
                if (!background) entry.activeReferences--
                if (queued) {
                    entry.queuedReferences--
                    entry.wake.trySend(Unit)
                }
                if (entry.references == 0) {
                    entry.polling?.cancel(GatewayObserverCancellation("observer_detached"))
                    entry.polling = null
                    entry.generation++
                }
                while (entries.size > 128) {
                    val oldestIdle = entries.entries.firstOrNull { it.value.references == 0 } ?: break
                    entries.remove(oldestIdle.key)
                }
            }
        }
    }

    private suspend fun poll(entry: Entry) {
        // A previous failed probe is not a new network recovery. Reattaching a
        // screen must retain its route's backoff instead of starting another read.
        var wasUnavailable = false
        var previousRouteRevision: Long? = null
        combine(routeAvailable, routeChanges) { available, revision -> available to revision }.distinctUntilChanged().collectLatest { (available, revision) ->
            val recovered = available && (wasUnavailable || previousRouteRevision?.let { it != revision } == true)
            previousRouteRevision = revision
            wasUnavailable = !available
            synchronized(lock) {
                entry.generation++
                if (!available) entry.state.value = entry.state.value.unverified(GatewayAvailabilityStatus.OFFLINE)
                if (recovered) {
                    entry.state.value = entry.state.value.unverified()
                    entry.consecutiveFailures = 0
                    entry.unavailableObservationKey = null
                    entry.unavailableStatus = null
                    entry.unavailableReasonCode = null
                    entry.retryObservedAtMillis = null
                    entry.retryNotBeforeMillis = 0
                    entry.nextCheckMillis = now()
                    entry.lastScheduledProbeMillis = null
                }
            }
            if (available) pollAvailable(entry, recovered)
        }
    }

    private suspend fun pollAvailable(entry: Entry, recovered: Boolean) = coroutineScope {
        launch {
            entry.state.collectLatest { observed ->
                val remaining = observed.freshnessRemainingMillis(now())
                if (remaining > 0) {
                    delay(remaining)
                    synchronized(lock) {
                        if (entry.state.value == observed) entry.state.value = observed.fresh(now())
                    }
                }
            }
        }
        var running: Job? = null
        var forceRefresh = recovered
        var refreshTrigger = if (recovered) "network_recovery" else "scheduled"
        while (isActive) {
            val changed = synchronized(lock) {
                val currentEpoch = epoch(entry.target)
                if (entry.epoch != currentEpoch) {
                    entry.epoch = currentEpoch
                    entry.generation++
                    entry.state.value = entry.state.value.unverified()
                    entry.consecutiveFailures = 0
                    entry.unavailableObservationKey = null
                    entry.unavailableStatus = null
                    entry.unavailableReasonCode = null
                    entry.retryObservedAtMillis = null
                    entry.retryNotBeforeMillis = 0
                    entry.nextCheckMillis = now()
                    entry.lastScheduledProbeMillis = null
                    true
                } else {
                    entry.state.value = entry.state.value.fresh(now())
                    false
                }
            }
            if (changed) {
                running?.cancel(GatewayObserverCancellation("superseded"))
                running = null
                forceRefresh = true
                refreshTrigger = "instance_changed"
            }
            val nextCheck = synchronized(lock) {
                val cadence = pollMillis(entry)
                if (entry.cadenceMillis != cadence) {
                    entry.cadenceMillis = cadence
                    entry.nextCheckMillis = entry.lastScheduledProbeMillis?.plus(cadence) ?: now()
                    entry.retryObservedAtMillis?.let { observed ->
                        entry.unavailableStatus?.let { status -> entry.retryNotBeforeMillis = observed + retryDelayMillis(entry, status) }
                    }
                }
                maxOf(entry.nextCheckMillis, entry.retryNotBeforeMillis)
            }
            if (now() >= nextCheck && running?.isActive != true) {
                val generation = synchronized(lock) { entry.generation }
                val demanded = synchronized(lock) { entry.forcedProbe.also { entry.forcedProbe = false } }
                val queuedRecovery = synchronized(lock) {
                    entry.queuedReferences > 0 && entry.unavailableStatus?.let { isTransientQueueFailure(it, entry.unavailableReasonCode) } == true
                }
                val requestRefresh = forceRefresh || demanded || queuedRecovery
                val trigger = when {
                    demanded -> "accepted_send_prepared"
                    queuedRecovery && !forceRefresh -> "queued_recovery"
                    else -> refreshTrigger
                }
                forceRefresh = false
                refreshTrigger = "scheduled"
                // Advance from the scheduled time, skipping missed ticks instead of bursting.
                synchronized(lock) {
                    val cadence = entry.cadenceMillis
                    val missed = ((now() - entry.nextCheckMillis).coerceAtLeast(0) / cadence)
                    entry.lastScheduledProbeMillis = entry.nextCheckMillis + missed * cadence
                    entry.nextCheckMillis = requireNotNull(entry.lastScheduledProbeMillis) + cadence
                }
                running = launch {
                    probes.withPermit { refresh(entry, generation, requestRefresh, trigger) }
                }
            }
            withTimeoutOrNull(1_000) { entry.wake.receive() }
        }
    }

    private suspend fun refresh(entry: Entry, generation: Long, forceRefresh: Boolean, trigger: String) {
        val network = networkEpoch()
        val config = requireNotNull(entry.target.config)
        var observationFailed = false
        var unavailableReason: String? = null
        val state = try {
            val probe = withTimeout(8_000) { source.probe(config, entry.target.model, forceRefresh) }
            observationFailed = probe.readinessFailure != null || probe.capabilitiesFailure != null
            unavailableReason = probe.readinessFailure?.reasonCode ?: probe.capabilitiesFailure?.reasonCode ?: probe.readiness?.reasonCode
            observedState(probe, entry.state.value, processEpoch(config) != "unobserved")
        } catch (_: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            observationFailed = true
            unavailableReason = "PROBE_DEADLINE_EXCEEDED"
            GatewayAvailability(status = GatewayAvailabilityStatus.CHECKING, failedPhase = "availability_probe", failureCode = unavailableReason)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            observationFailed = true
            val classified = gatewayAvailabilityFailure(failure)
            unavailableReason = classified.reasonCode
            GatewayAvailability(status = classified.status, failedPhase = "availability_probe", failureCode = classified.reasonCode)
        }
        synchronized(lock) {
            if (entry.generation != generation || network != networkEpoch() || entry.references == 0) return
            val previousFailure = entry.unavailableObservationKey
            val unavailable = observationFailed ||
                state.failureCode == "GATEWAY_CAPABILITY_UNAVAILABLE" ||
                state.status in setOf(GatewayAvailabilityStatus.NOT_READY, GatewayAvailabilityStatus.MODEL_UNAVAILABLE, GatewayAvailabilityStatus.MODEL_LOADING, GatewayAvailabilityStatus.DRAINING, GatewayAvailabilityStatus.NOT_GATEWAY, GatewayAvailabilityStatus.INCOMPATIBLE)
            if (unavailable) {
                val key = "${state.status}|${state.failedDependency}|${state.failureCode ?: unavailableReason}"
                if (entry.unavailableObservationKey != key) entry.consecutiveFailures = 0
                entry.unavailableObservationKey = key
                entry.consecutiveFailures = (entry.consecutiveFailures + 1).coerceAtMost(4)
                entry.unavailableStatus = state.status
                entry.unavailableReasonCode = state.failureCode ?: unavailableReason
                entry.retryObservedAtMillis = now()
                entry.retryNotBeforeMillis = now() + retryDelayMillis(entry, state.status)
            } else {
                entry.consecutiveFailures = 0
                entry.unavailableObservationKey = null
                entry.unavailableStatus = null
                entry.unavailableReasonCode = null
                entry.retryObservedAtMillis = null
                entry.retryNotBeforeMillis = 0
            }
            val instance = processEpoch(config)
            // A new instance discovered by another reader cannot bless an old cached response.
            entry.state.value = if (state.instanceId != null && instance != "unobserved" && instance != state.instanceId) {
                entry.state.value.unverified()
            } else {
                state.copy(
                    lastObservedStatus = state.lastObservedStatus ?: entry.state.value.lastObservedStatus,
                    lastObservedAtMillis = state.lastObservedAtMillis ?: entry.state.value.lastObservedAtMillis,
                    lastReachableAtMillis = state.lastReachableAtMillis ?: entry.state.value.lastReachableAtMillis
                ).fresh(now())
            }
            dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.recordEvent(
                "GatewayAvailability",
                "PROBE_RESULT",
                mapOf(
                    "endpoint_digest" to GatewayClientDiagnostics.routeIdentity(config),
                    "model_digest" to researchHash(entry.target.model),
                    "profile_digest" to config.profileUid?.let(::researchHash),
                    "status" to state.status.name,
                    "failedStage" to state.failedPhase,
                    "reasonCode" to (state.failureCode ?: unavailableReason),
                    "dependency" to state.failedDependency,
                    "upstream_status" to state.upstreamStatus,
                    "observation_age_ms" to state.observationAgeMillis,
                    "recoveryAction" to state.recoveryAction,
                    "poll_owner" to "availability",
                    "poll_trigger" to trigger,
                    "active_observers" to entry.activeReferences,
                    "queued_observers" to entry.queuedReferences,
                    "background_observers" to (entry.references - entry.activeReferences),
                    "next_check_delay_ms" to (maxOf(entry.nextCheckMillis, entry.retryNotBeforeMillis) - now()).coerceAtLeast(0),
                    "failure_transition" to if (!unavailable && previousFailure != null) {
                        "recovered"
                    } else if (previousFailure == entry.unavailableObservationKey) {
                        "unchanged"
                    } else {
                        "changed"
                    }
                )
            )
            entry.epoch = epoch(entry.target)
        }
    }

    private fun pollMillis(entry: Entry): Long = when {
        entry.queuedReferences > 0 -> 5_000L
        entry.activeReferences > 0 -> GATEWAY_AVAILABILITY_POLL_MILLIS
        else -> GATEWAY_BACKGROUND_POLL_MILLIS
    }

    private fun isTransientQueueFailure(status: GatewayAvailabilityStatus, reason: String?): Boolean {
        // A general NOT_READY envelope can carry a definite configuration
        // blocker, not just a recoverable connection or model wake condition.
        if (reason in setOf(
                "SELECTED_MODEL_NOT_AVAILABLE",
                "BACKEND_CONFIGURATION_INVALID",
                "BACKEND_METADATA_DENIED",
                "BACKEND_TLS_FAILED",
                "BACKEND_ROUTE_UNSUPPORTED"
            )
        ) {
            return false
        }
        return status in setOf(
            GatewayAvailabilityStatus.CHECKING,
            GatewayAvailabilityStatus.OFFLINE,
            GatewayAvailabilityStatus.NOT_READY,
            GatewayAvailabilityStatus.MODEL_LOADING,
            GatewayAvailabilityStatus.DRAINING
        ) ||
            status == GatewayAvailabilityStatus.MODEL_UNAVAILABLE &&
            reason in setOf("SELECTED_MODEL_NOT_LOADED", "SELECTED_MODEL_LOADING")
    }

    private fun retryDelayMillis(entry: Entry, status: GatewayAvailabilityStatus): Long {
        val background = entry.activeReferences == 0
        if (status in setOf(GatewayAvailabilityStatus.ACCESS_DENIED, GatewayAvailabilityStatus.INCOMPATIBLE, GatewayAvailabilityStatus.NOT_GATEWAY)) {
            return if (background && entry.queuedReferences == 0) 900_000L else 60_000L
        }
        val ceiling = if (entry.queuedReferences > 0 && isTransientQueueFailure(status, entry.unavailableReasonCode)) {
            15_000L
        } else if (background) {
            900_000L
        } else if (status in setOf(GatewayAvailabilityStatus.MODEL_LOADING, GatewayAvailabilityStatus.DRAINING)) {
            20_000L
        } else {
            60_000L
        }
        return (pollMillis(entry) * (1L shl (entry.consecutiveFailures - 1).coerceAtLeast(0))).coerceAtMost(ceiling)
    }

    private fun observedState(probe: GatewayAvailabilityProbe, previous: GatewayAvailability, knownInstance: Boolean): GatewayAvailability {
        val failure = probe.readinessFailure ?: probe.capabilitiesFailure
        val metadata = GatewayAvailability(
            instanceId = probe.readiness?.instanceId ?: probe.capabilities?.instanceId,
            capabilitiesCheckedAtMillis = probe.capabilitiesCheckedAtMillis,
            readinessCheckedAtMillis = probe.readinessCheckedAtMillis,
            lastReachableAtMillis = listOfNotNull(probe.capabilitiesObservedAtMillis, probe.readiness?.receivedAtMillis, previous.lastReachableAtMillis).maxOrNull(),
            failedPhase = if (failure?.reasonCode?.startsWith("GATEWAY_TCP_") == true) {
                "gateway_tcp_listener"
            } else if (probe.readinessFailure != null) {
                "gateway_readiness"
            } else if (probe.capabilitiesFailure != null) {
                "gateway_capabilities"
            } else {
                null
            },
            failureCode = failure?.reasonCode,
            capabilitiesFailureCode = probe.capabilitiesFailure?.reasonCode,
            readinessFailureCode = probe.readinessFailure?.reasonCode,
            failedDependency = probe.readiness?.dependency,
            upstreamStatus = probe.readiness?.upstreamStatus,
            recoveryAction = probe.readiness?.recoveryAction ?: failure?.reasonCode?.let { gatewayDiagnosticRecovery(it) },
            observationAgeMillis = probe.readiness?.observationAgeMillis
        )
        if (failure != null) {
            val status = when {
                failure.status in setOf(GatewayAvailabilityStatus.ACCESS_DENIED, GatewayAvailabilityStatus.INCOMPATIBLE) -> failure.status
                probe.capabilities != null -> GatewayAvailabilityStatus.NOT_READY
                probe.readiness != null -> GatewayAvailabilityStatus.CHECKING
                else -> failure.status
            }
            return metadata.copy(status = status)
        }
        val capability = probe.capabilities ?: return when {
            probe.readiness != null -> metadata.copy(
                status = GatewayAvailabilityStatus.NOT_READY,
                failedPhase = "gateway_capabilities",
                failureCode = "GATEWAY_CAPABILITY_UNAVAILABLE"
            )
            knownInstance || previous.lastReachableAtMillis != null -> metadata.copy(
                failedPhase = "gateway_capabilities",
                failureCode = "GATEWAY_CAPABILITY_UNAVAILABLE"
            )
            else -> metadata.copy(status = GatewayAvailabilityStatus.NOT_GATEWAY)
        }
        if (capability.version.isNullOrBlank() && capability.gatewayVersion.isNullOrBlank()) {
            return metadata.copy(status = GatewayAvailabilityStatus.INCOMPATIBLE)
        }
        val readiness = probe.readiness ?: return metadata
        if (!capability.instanceId.isNullOrBlank() && capability.instanceId != readiness.instanceId) return metadata
        val elapsed = now()
        val clientAge = readiness.receivedAtMonotonicMillis?.let { elapsed - it } ?: (wallNow() - readiness.receivedAtMillis)
        val serverAge = readiness.observationAgeMillis ?: 0
        val age = if (clientAge < 0 || serverAge < 0 || serverAge > Long.MAX_VALUE - clientAge) Long.MAX_VALUE else clientAge + serverAge
        val observedAt = readiness.observedAtMillis ?: readiness.receivedAtMillis
        val candidate = elapsed - age.coerceAtMost(GATEWAY_AVAILABILITY_FRESH_MILLIS)
        // A cached response keeps its original evidence age across client and server caches.
        val observed = previous.observedAtElapsedMillis?.takeIf { previous.observedAtMillis == observedAt && previous.instanceId == readiness.instanceId }?.let { minOf(it, candidate) } ?: candidate
        val status = when {
            readiness.draining -> GatewayAvailabilityStatus.DRAINING
            readiness.modelLoading == true -> GatewayAvailabilityStatus.MODEL_LOADING
            readiness.selectedModelAvailable == false -> GatewayAvailabilityStatus.MODEL_UNAVAILABLE
            !readiness.ready || readiness.generationReady != true || readiness.selectedModelAvailable != true -> GatewayAvailabilityStatus.NOT_READY
            readiness.canAccept == false -> GatewayAvailabilityStatus.NOT_READY
            readiness.availableWorkers == 0L -> if (readiness.canAccept == true && readiness.canQueue == true) GatewayAvailabilityStatus.BUSY_QUEUE else GatewayAvailabilityStatus.NOT_READY
            readiness.ready && readiness.generationReady == true && readiness.selectedModelAvailable == true -> GatewayAvailabilityStatus.ONLINE
            else -> GatewayAvailabilityStatus.NOT_READY
        }
        return metadata.copy(
            status = status,
            observedAtMillis = observedAt,
            observedAtElapsedMillis = observed,
            instanceId = readiness.instanceId,
            lastObservedStatus = status,
            lastObservedAtMillis = observedAt,
            conversationSyncSupported = capability.supportsFeature("conversation_sync_v1"),
            canQueueSelectedModel = !readiness.draining &&
                readiness.canQueue == true &&
                readiness.canAccept == true &&
                readiness.selectedModelAvailable == true &&
                capability.supportsFeature("conversation_sync_v1") &&
                capability.supportsFeature("queued_model_lifecycle_v1"),
            failureCode = readiness.reasonCode.takeUnless { status in setOf(GatewayAvailabilityStatus.ONLINE, GatewayAvailabilityStatus.BUSY_QUEUE) },
            failedPhase = "gateway_readiness".takeUnless { status in setOf(GatewayAvailabilityStatus.ONLINE, GatewayAvailabilityStatus.BUSY_QUEUE) },
            observationAgeMillis = age
        ).fresh(now())
    }
}

internal fun gatewayAvailabilityFailure(failure: Exception): GatewayAvailabilityFailure {
    val causes = generateSequence<Throwable>(failure) { it.cause }.take(8).toList()
    if (causes.any { it is dev.chungjungsoo.gptmobile.data.network.PrivateMetadataDenied }) {
        return GatewayAvailabilityFailure(GatewayAvailabilityStatus.ACCESS_DENIED, "PRIVACY_SERVICE_UNVERIFIED")
    }
    val status = when {
        causes.any { it is GatewayDashboardAccessDenied } -> GatewayAvailabilityStatus.ACCESS_DENIED
        causes.any { it is ConnectException || it is NoRouteToHostException || it is UnknownHostException } -> GatewayAvailabilityStatus.OFFLINE
        causes.any {
            it is LocalServiceUnavailableException && it.health in setOf(ConnectionHealth.DNS_FAILED, ConnectionHealth.ROUTE_UNAVAILABLE, ConnectionHealth.CONNECTION_REFUSED, ConnectionHealth.CONNECT_TIMEOUT)
        } -> GatewayAvailabilityStatus.OFFLINE
        causes.any { it is IllegalArgumentException || it is kotlinx.serialization.SerializationException } -> GatewayAvailabilityStatus.INCOMPATIBLE
        else -> GatewayAvailabilityStatus.CHECKING
    }
    val reason = when (status) {
        GatewayAvailabilityStatus.ACCESS_DENIED -> "ACCESS_DENIED"
        GatewayAvailabilityStatus.INCOMPATIBLE -> "RESPONSE_SCHEMA_INVALID"
        else -> LocalServiceHealth.classify(failure).name
    }
    return GatewayAvailabilityFailure(status, reason)
}
