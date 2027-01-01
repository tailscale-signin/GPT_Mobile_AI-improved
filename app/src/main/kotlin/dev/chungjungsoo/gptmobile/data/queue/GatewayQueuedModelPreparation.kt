package dev.chungjungsoo.gptmobile.data.queue

import dev.chungjungsoo.gptmobile.data.context.GatewayModelPreparationPhase
import dev.chungjungsoo.gptmobile.data.context.GatewayModelPreparationRepository
import dev.chungjungsoo.gptmobile.data.context.GatewayModelPreparationState
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAvailability
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAvailabilityStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Accepted Send owns loading; passive availability observations never start it themselves. */
internal class GatewayQueuedModelPreparation(
    private val repository: GatewayModelPreparationRepository,
    private val scope: CoroutineScope,
    private val onPrepared: (Request, Long) -> Unit = { _, _ -> },
    private val now: () -> Long
) {
    internal data class Request(val owner: String, val profile: PlatformV2, val mode: ReasoningMode, val credentialRevision: String, val checkReadyModel: Boolean = false)

    private class Entry(val request: Request) {
        var job: Job? = null
        var state: GatewayModelPreparationState? = null
        var finishedAt: Long? = null
        var lastAttemptAllowedLoad = false
        var attemptInstanceId: String? = null
        var monitoringExistingLoad = false
        val canRetryPreflight: Boolean get() = lastAttemptAllowedLoad &&
            state?.let { current ->
                current.phase == GatewayModelPreparationPhase.BLOCKED &&
                    !current.retryRequiresUserAction &&
                    current.operationId == null &&
                    current.failureCode == "MODEL_PREPARATION_PREFLIGHT_UNAVAILABLE"
            } == true
        val awaitingExistingLoad: Boolean get() = state?.let { current ->
            current.phase == GatewayModelPreparationPhase.BLOCKED &&
                !current.retryRequiresUserAction &&
                (
                    current.failureCode == "MODEL_PREPARATION_INCOMPLETE" &&
                        current.observation?.safeReasonCode == "SELECTED_MODEL_LOADING" ||
                        monitoringExistingLoad &&
                        current.failureCode == "MODEL_PREPARATION_READ_ONLY_UNAVAILABLE"
                    )
        } == true
        val qualified: Boolean get() = state?.let { current ->
            current.phase == GatewayModelPreparationPhase.READY &&
                current.observation?.permitsRequest == true &&
                current.observation.routeVerified
        } == true
    }

    private val lock = Any()
    private val entries = linkedMapOf<String, Entry>()
    private val mutableChanges = MutableStateFlow(0L)
    val changes = mutableChanges.asStateFlow()

    fun retain(owners: Set<String>) = synchronized(lock) {
        entries.keys.filter { it !in owners }.forEach { owner -> entries.remove(owner)?.job?.cancel() }
    }

    fun cancel(owner: String) = synchronized(lock) { entries.remove(owner)?.job?.cancel() }

    /** Discard only a finished local blocker. The repository still owns any uncertain load identity. */
    fun retryBlocked(owner: String): Boolean = synchronized(lock) {
        val entry = entries[owner] ?: return@synchronized false
        if (entry.finishedAt == null || entry.qualified) return@synchronized false
        entries.remove(owner)
        true
    }

    /** Null leaves the existing fresh availability gate in charge of dispatch. */
    fun admission(request: Request, observed: GatewayAvailability?, onRejected: suspend () -> Unit = {}, isCurrent: suspend () -> Boolean): GatewayQueuedChatState? = synchronized(lock) {
        var entry = entries[request.owner]
        if (entry != null && entry.request != request) {
            entries.remove(request.owner)
            entry.job?.cancel()
            entry = null
        }
        // A ready model owns its slot until the queued turn takes its lease.
        // Loading another model in this gap can evict the one just prepared.
        if (entries.values.any { it !== entry && (it.finishedAt == null || it.qualified) }) {
            return@synchronized waiting("Waiting for the earlier selected-model preparation and queued message to start.")
        }
        if (entry == null) {
            val needsPreparation = request.profile.compatibleType == ClientType.LLAMA &&
                observed?.conversationSyncSupported == true &&
                observed.freshnessRemainingMillis(now()) > 0 &&
                (observed.failureCode in MODEL_LOAD_CODES || observed.readinessFailureCode in MODEL_LOAD_CODES || request.checkReadyModel && (observed.isOnline || observed.canQueueSelectedModel))
            if (!needsPreparation) return@synchronized null
            entry = Entry(request)
            entries[request.owner] = entry
            start(entry, isCurrent, onRejected, instanceId = observed?.instanceId)
        } else if (entry.qualified &&
            entry.finishedAt != null &&
            observed?.isOnline == true &&
            observed.conversationSyncSupported &&
            observed.freshnessRemainingMillis(now()) > 0 &&
            observed.observedAtElapsedMillis?.let { it >= requireNotNull(entry.finishedAt) } == true &&
            !observed.instanceId.isNullOrBlank() &&
            observed.instanceId != entry.attemptInstanceId
        ) {
            // The caller has verified the durable destination, but a new runtime
            // must independently qualify the selected model and reasoning mode.
            // The original accepted Send still owns any proven necessary wake.
            entry.finishedAt = null
            start(entry, isCurrent, onRejected, instanceId = observed.instanceId)
        } else if (entry.finishedAt != null &&
            observed?.conversationSyncSupported == true &&
            observed.freshnessRemainingMillis(now()) > 0 &&
            observed.observedAtElapsedMillis?.let { it > requireNotNull(entry.finishedAt) } == true &&
            (observed.failureCode in MODEL_LOAD_CODES || observed.readinessFailureCode in MODEL_LOAD_CODES) &&
            (entry.qualified || entry.canRetryPreflight && now() - requireNotNull(entry.finishedAt) >= PREFLIGHT_RETRY_MILLIS)
        ) {
            // A selected model may go back to sleep after qualification, or a
            // pre-dispatch connection failure may have prevented preparation.
            // Only fresh exact-model evidence and the original accepted owner
            // permit another preparation. Unknown/rejected loads remain fenced.
            entry.finishedAt = null
            start(entry, isCurrent, onRejected, instanceId = observed.instanceId)
        } else if (entry.awaitingExistingLoad &&
            entry.finishedAt != null &&
            observed?.conversationSyncSupported == true &&
            observed.freshnessRemainingMillis(now()) > 0 &&
            observed.observedAtElapsedMillis?.let { it > requireNotNull(entry.finishedAt) } == true &&
            (observed.failureCode == "SELECTED_MODEL_LOADING" || observed.readinessFailureCode == "SELECTED_MODEL_LOADING") &&
            now() - requireNotNull(entry.finishedAt) >= PREFLIGHT_RETRY_MILLIS
        ) {
            // A long-running load can outlast our initial polling budget. Observe
            // its metadata again without resending the retained operation or POST.
            entry.finishedAt = null
            start(entry, isCurrent, onRejected, allowLoad = false, instanceId = observed.instanceId, monitorExistingLoad = true)
        } else if (entry.state?.phase == GatewayModelPreparationPhase.BLOCKED &&
            entry.finishedAt != null &&
            observed?.isOnline == true &&
            observed.conversationSyncSupported &&
            observed.freshnessRemainingMillis(now()) > 0 &&
            observed.observedAtElapsedMillis?.let { it > requireNotNull(entry.finishedAt) } == true
        ) {
            // A newer online observation permits a read-only exact-model check.
            // A proven pre-dispatch failure retains the original Send's load
            // authority, but an unknown/rejected load cannot acquire it here.
            val retryPreflight = entry.canRetryPreflight
            if (!retryPreflight || now() - requireNotNull(entry.finishedAt) >= PREFLIGHT_RETRY_MILLIS) {
                entry.finishedAt = null
                start(entry, isCurrent, onRejected, allowLoad = retryPreflight, instanceId = observed.instanceId, monitorExistingLoad = entry.awaitingExistingLoad)
            }
        }
        val state = entry.state
        when {
            entry.finishedAt == null -> waiting(state?.message ?: "Checking the saved Gateway model before this message starts.")
            entry.canRetryPreflight ||
                entry.awaitingExistingLoad &&
                (observed == null || observed.status == GatewayAvailabilityStatus.CHECKING || observed.status == GatewayAvailabilityStatus.OFFLINE) ->
                GatewayQueuedChatState(GatewayQueuedState.WAITING_FOR_GATEWAY, message = "Reconnecting automatically. Your message is saved.")
            entry.awaitingExistingLoad &&
                observed?.let {
                    it.freshnessRemainingMillis(now()) > 0 &&
                        (it.failureCode == "SELECTED_MODEL_LOADING" || it.readinessFailureCode == "SELECTED_MODEL_LOADING")
                } == true -> waiting("Waiting for the selected model to finish loading. Your message is saved.")
            !entry.qualified ->
                GatewayQueuedChatState(GatewayQueuedState.BLOCKED, message = state?.message ?: "The selected model could not be prepared. The queued message is kept; review its original Gateway and model.")
            observed?.isOnline == true &&
                observed.conversationSyncSupported &&
                observed.instanceId == entry.attemptInstanceId &&
                observed.freshnessRemainingMillis(now()) > 0 &&
                observed.observedAtElapsedMillis?.let { it >= requireNotNull(entry.finishedAt) } == true -> null
            else -> waiting("The selected model is prepared. Checking fresh Gateway readiness before this message starts.")
        }
    }

    private fun start(entry: Entry, isCurrent: suspend () -> Boolean, onRejected: suspend () -> Unit, allowLoad: Boolean = true, instanceId: String?, monitorExistingLoad: Boolean = false) {
        val request = entry.request
        entry.lastAttemptAllowedLoad = allowLoad
        entry.attemptInstanceId = instanceId
        entry.monitoringExistingLoad = monitorExistingLoad && !allowLoad
        val job = scope.launch(start = CoroutineStart.LAZY) {
            var completed = false
            suspend fun validate() {
                currentCoroutineContext().ensureActive()
                if (!isCurrent()) throw CancellationException("The accepted Gateway Send owner changed during model preparation.")
            }
            try {
                validate()
                val result = repository.prepareSelectedWhile(request.profile, request.mode, forceRefresh = true, validateSelection = ::validate, allowLoad = allowLoad, onRejected = onRejected, requireGateway = true) { state ->
                    synchronized(lock) {
                        if (entries[request.owner] === entry) {
                            entry.state = state
                            mutableChanges.update { it + 1 }
                        }
                    }
                }
                validate()
                synchronized(lock) {
                    if (entries[request.owner] === entry) {
                        entry.state = result
                        completed = true
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Admission remains blocked; the repository retains any dispatched
                // load identity for an explicit recheck of the accepted selection.
            } finally {
                synchronized(lock) {
                    if (entries[request.owner] === entry) {
                        entry.finishedAt = now()
                        if (!completed || entry.state?.phase in setOf(null, GatewayModelPreparationPhase.CHECKING, GatewayModelPreparationPhase.LOADING)) {
                            entry.state = GatewayModelPreparationState(request.profile.uid, request.profile.model, GatewayModelPreparationPhase.BLOCKED, "Model preparation stopped before readiness was confirmed. The saved message and original load identity are kept.")
                        }
                        mutableChanges.update { it + 1 }
                        if (entry.state?.phase == GatewayModelPreparationPhase.READY) onPrepared(request, requireNotNull(entry.finishedAt))
                    }
                }
            }
        }
        entry.job = job
        job.start()
    }

    private fun waiting(message: String) = GatewayQueuedChatState(GatewayQueuedState.PREPARING, message = message)

    private companion object {
        const val PREFLIGHT_RETRY_MILLIS = 15_000L
        val MODEL_LOAD_CODES = setOf("SELECTED_MODEL_NOT_LOADED", "SELECTED_MODEL_LOADING")
    }
}
