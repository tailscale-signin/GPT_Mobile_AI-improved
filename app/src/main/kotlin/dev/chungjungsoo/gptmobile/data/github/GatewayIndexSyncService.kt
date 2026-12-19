package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.database.dao.ChatRoomV2Dao
import dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder
import dev.chungjungsoo.gptmobile.data.diagnostics.structuredDiagnosticEventMessage
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** Index synchronization is independent of chat generation and never dispatches inference. */
@Singleton
class GatewayIndexSyncService @Inject constructor(
    private val settings: SettingRepository,
    private val rooms: ChatRoomV2Dao,
    private val graphs: GatewayGraphRepository,
    private val conditions: GatewayIndexSyncConditions
) {
    private val synchronization = Mutex()
    private val retry = GatewayIndexSyncBackoff()
    private var nextRepository = 0

    suspend fun synchronizeKnownRepositories(): Long =
        dev.chungjungsoo.gptmobile.data.readiness.ReadinessWorkloadSignals.whileForegroundIdle { synchronizeIdleRepositories() }
            ?: GatewayIndexSyncPolicy.NORMAL_INTERVAL_MILLIS

    private suspend fun synchronizeIdleRepositories() = synchronization.withLock {
        if (dev.chungjungsoo.gptmobile.data.readiness.ReadinessWorkloadSignals.active.value > 0) return@withLock GatewayIndexSyncPolicy.NORMAL_INTERVAL_MILLIS
        val features = settings.getFeatureSettings()
        if (!features.githubBlobCache) return@withLock GatewayIndexSyncPolicy.NORMAL_INTERVAL_MILLIS
        val decision = conditions.observe(features.readiness.warmMeteredNetworks)
        if (!decision.allowed) {
            AppLogRecorder.operationCaptureEpoch()?.let { capture ->
                AppLogRecorder.recordCaptured(capture, "RepositoryIndex", structuredDiagnosticEventMessage("SYNC_DEFERRED", GatewayIndexSyncObservation.deferred(failure = GatewayIndexSyncDeferred(decision))), "I")
            }
            return@withLock decision.nextCheckMillis
        }
        val profiles = settings.fetchPlatformV2s()
        // Private/temporary conversations need their request-scoped privacy
        // authority. An unrelated network callback must not reconstruct it.
        val eligible = rooms.getChatRooms().filter { !it.isTemporary && !it.privacyModeEnabled && !it.privacyModeLocked }
            .sortedByDescending { it.updatedAt }.mapNotNull { room -> features.conversationGitHub[room.id]?.let { room.id to it } }
            .filter { (_, selected) -> GatewayIndexSyncEligibility.configured(selected, profiles, features) }
            .distinctBy { (_, context) -> listOf(context.connectionUid, context.owner.lowercase(), context.repo.lowercase(), context.ref, context.mainProfileUid) }
        if (eligible.isEmpty()) return@withLock GatewayIndexSyncPolicy.NORMAL_INTERVAL_MILLIS
        var dispatched = 0
        for (index in eligible.indices) {
            if (dispatched >= 4) break
            if (dev.chungjungsoo.gptmobile.data.readiness.ReadinessWorkloadSignals.active.value > 0) return@withLock GatewayIndexSyncPolicy.NORMAL_INTERVAL_MILLIS
            val (roomId, selected) = eligible[nextRepository % eligible.size]
            nextRepository = (nextRepository + 1) % eligible.size
            val scope = GitHubRepositoryStateStore.digest(listOf(selected.connectionUid, selected.owner, selected.repo, selected.ref, selected.mainProfileUid, selected.commitSha).joinToString("\n"))
            val pageSize = retry.pageSize(scope, android.os.SystemClock.elapsedRealtime()) ?: continue
            dispatched++
            val capture = AppLogRecorder.operationCaptureEpoch()
            val progress = GatewayIndexSyncProgress()
            var recovery: GatewayIndexSyncObservation.Recovery? = null
            try {
                val completed = withTimeoutOrNull(12_000) {
                    graphs.synchronize(
                        selected,
                        observe = { recovery = it },
                        progress = progress,
                        pageSize = pageSize,
                        beforeRead = { conditions.observe(settings.getFeatureSettings().readiness.warmMeteredNetworks).requireAllowed() }
                    ) {
                        val current = rooms.getChatRoom(roomId)
                        val live = settings.getFeatureSettings()
                        current != null &&
                            !current.isTemporary &&
                            !current.privacyModeEnabled &&
                            !current.privacyModeLocked &&
                            live.githubBlobCache &&
                            live.conversationGitHub[roomId] == selected
                    }
                }
                val next = retry.record(scope, android.os.SystemClock.elapsedRealtime(), completed, recovery, progress.stage)
                if (completed != true && capture != null) {
                    val observation = GatewayIndexSyncObservation.deferred(completed, context = selected, recovery = recovery, progress = progress) + mapOf("next_page_size" to next.pageSize, "consecutive_deferrals" to next.failures)
                    val progressed = observation["reason"] == "PROGRESS_COMMITTED"
                    AppLogRecorder.recordCaptured(
                        capture,
                        "RepositoryIndex",
                        structuredDiagnosticEventMessage(if (progressed) "SYNC_PROGRESS" else "SYNC_DEFERRED", observation),
                        if (progressed) "I" else "W"
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (deferred: GatewayIndexSyncDeferred) {
                // Resource conditions do not consume failure budget or discard a
                // verified page. The existing owner resumes the retained cursor.
                if (capture != null) AppLogRecorder.recordCaptured(capture, "RepositoryIndex", structuredDiagnosticEventMessage("SYNC_DEFERRED", GatewayIndexSyncObservation.deferred(failure = deferred, context = selected, recovery = recovery, progress = progress)), "I")
                return@withLock deferred.decision.nextCheckMillis
            } catch (failure: Exception) {
                retry.record(scope, android.os.SystemClock.elapsedRealtime(), false, recovery, progress.stage)
                // Index presence never grants access. Admission is rechecked on
                // every page; do not expose private paths/hosts in diagnostics.
                if (capture != null) AppLogRecorder.recordCaptured(capture, "RepositoryIndex", structuredDiagnosticEventMessage("SYNC_DEFERRED", GatewayIndexSyncObservation.deferred(failure = failure, context = selected, recovery = recovery, progress = progress)), "W")
            }
        }
        GatewayIndexSyncPolicy.NORMAL_INTERVAL_MILLIS
    }
}

/** Closed classifications only: exception messages may contain private source paths or hosts. */
internal object GatewayIndexSyncObservation {
    enum class RemoteAcceptance { NOT_OBSERVED, UNKNOWN, CONFIRMED }

    data class Remote(val acceptance: RemoteAcceptance = RemoteAcceptance.NOT_OBSERVED, val revision: String? = null, val attemptHash: String? = null)
    data class Recovery(
        val mirror: GatewayRepositoryIndexMirror.RecoveryObservation,
        val remote: Remote,
        val committedPages: Int = 0,
        val committedRevision: String? = null
    ) {
        val hasCommittedProgress: Boolean
            get() = committedPages > 0 &&
                committedRevision?.matches(Regex("[a-f0-9]{40}")) == true &&
                mirror.transferRevision == committedRevision &&
                mirror.transferState == GatewayRepositoryIndexMirror.TransferObservation.RETAINED &&
                (mirror.transferOffset ?: 0) > 0 &&
                mirror.transferCursorHash?.matches(Regex("[a-f0-9]{64}")) == true
    }

    /** Only an original checkpoint confirmation proves acceptance; a successful status read does not. */
    fun remote(response: GatewayGraphResponse, revision: String): Remote = when {
        response.indexOutcomeUnknown -> Remote(RemoteAcceptance.UNKNOWN, revision, response.indexAttemptHash)
        response.confirmedIndexAttemptHash?.matches(Regex("[a-f0-9]{64}")) == true -> Remote(RemoteAcceptance.CONFIRMED, revision, response.confirmedIndexAttemptHash)
        else -> Remote()
    }

    private val admissionRepairs = mapOf(
        "PERMISSION_REVOKED" to setOf("RESTORE_SELECTED_GITHUB_CONNECTION"),
        "PERMISSION_DENIED" to setOf("REVIEW_SELECTED_GITHUB_TOOL_PERMISSIONS"),
        "GRAPH_CONFIGURATION_REQUIRED" to setOf("RESTORE_SELECTED_AI_PROFILE", "ENABLE_ENGINEERING_MEMORY", "SELECT_CONFIGURED_ENGINEERING_SURFACE"),
        "GRAPH_SELECTION_CHANGED" to setOf("RECHECK_SELECTED_GATEWAY")
    )

    fun deferred(completed: Boolean? = null, failure: Exception? = null, context: GitHubConversationContext? = null, recovery: Recovery? = null, progress: GatewayIndexSyncProgress? = null): Map<String, Any?> {
        var observed = failure
        var remote = recovery?.remote ?: Remote()
        var reconcile = remote.acceptance == RemoteAcceptance.UNKNOWN
        var attemptHash: String? = remote.attemptHash
        repeat(4) {
            val operation = observed as? GatewayGraphOperationException
            if (operation != null) {
                reconcile = reconcile || operation.indexOutcomeUnknown
                attemptHash = operation.indexAttemptHash ?: attemptHash
                if (operation.indexOutcomeUnknown) remote = Remote(RemoteAcceptance.UNKNOWN, operation.targetRevision, operation.indexAttemptHash)
                observed = operation.cause as? Exception
            }
        }
        val reason: String
        val repair: String
        when (val cause = observed) {
            is GatewayIndexSyncDeferred -> {
                reason = cause.decision.reason.name
                repair = "WAIT_FOR_AUTOMATIC_SYNC_CONDITIONS"
            }
            is GatewayGraphAdmissionException -> {
                val repairs = admissionRepairs[cause.code]
                reason = cause.code.takeIf { repairs != null } ?: "GRAPH_ADMISSION_REJECTED"
                repair = cause.repairAction?.takeIf { it in repairs.orEmpty() }
                    ?: if (cause.code == "PERMISSION_DENIED") "REVIEW_SELECTED_GITHUB_TOOL_PERMISSIONS" else "REVIEW_SELECTED_REPOSITORY_MAP_CONFIGURATION"
            }
            is GatewayGraphUnavailableException -> {
                val prerequisite = cause.prerequisites.firstOrNull() ?: GatewayGraphPrerequisite.READINESS_UNKNOWN
                reason = prerequisite.name
                repair = prerequisite.nextAction
            }
            is GatewayMirrorFailure -> {
                reason = cause.phase.name
                repair = cause.phase.repair
            }
            is GatewayGraphHttpFailure -> {
                reason = "GRAPH_HTTP_REJECTED"
                repair = "CHECK_SAVED_INDEX"
            }
            null -> {
                val progressed = !reconcile && completed != true && recovery?.hasCommittedProgress == true
                reason = when {
                    progressed -> "PROGRESS_COMMITTED"
                    completed == null -> "SYNC_TIMEOUT"
                    else -> "SYNC_NOT_COMPLETED"
                }
                repair = if (progressed) "CONTINUE_SAVED_INDEX_TRANSFER" else "INSPECT_SELECTED_REPOSITORY_INDEX"
            }
            else -> {
                val connection = dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.classify(cause)
                reason = if (connection == dev.chungjungsoo.gptmobile.data.network.ConnectionHealth.UNKNOWN) "SYNC_FAILED" else "SYNC_${connection.name}"
                repair = if (connection == dev.chungjungsoo.gptmobile.data.network.ConnectionHealth.UNKNOWN) "INSPECT_SELECTED_REPOSITORY_INDEX" else "CHECK_SELECTED_GATEWAY_CONNECTION"
            }
        }
        return buildMap {
            put("reason", reason)
            progress?.let { put("operation_id", it.operationId) }
            put("failed_stage", (observed as? GatewayMirrorFailure)?.phase?.name ?: progress?.stage?.name ?: "UNOBSERVED")
            put(
                "failure_kind",
                when (observed) {
                    is GatewayIndexSyncDeferred -> "RESOURCE_DEFERRAL"
                    is GatewayGraphAdmissionException -> "ADMISSION"
                    is GatewayGraphUnavailableException -> "PREREQUISITE"
                    is GatewayMirrorFailure -> "MIRROR"
                    is GatewayGraphHttpFailure -> "HTTP_RESPONSE"
                    is java.io.IOException -> "IO"
                    is kotlinx.serialization.SerializationException -> "RESPONSE_FORMAT"
                    is IllegalArgumentException -> "CONTRACT"
                    is IllegalStateException -> "STATE"
                    null -> if (completed == null) "TIMEOUT" else "INCOMPLETE"
                    else -> "UNCLASSIFIED"
                }
            )
            (observed as? GatewayMirrorFailure)?.let { failure ->
                putAll(failure.phase.diagnosticPlan())
                put("cause_confidence", "HYPOTHESIS")
            }
            put("repair_action", if (reconcile) "CHECK_SAVED_INDEX" else repair)
            put(
                "previous_snapshot",
                when ((observed as? GatewayMirrorFailure)?.phase) {
                    GatewayMirrorPhase.GRAPH_TRANSFER_CLEANUP -> "manifest_committed"
                    GatewayMirrorPhase.GRAPH_MANIFEST_PERSISTENCE -> "requires_recheck"
                    else -> "unchanged"
                }
            )
            put("sync_complete", false)
            put("coverage", "NOT_ESTABLISHED")
            put("index_outcome_unknown", reconcile)
            put("remote_index_acceptance", remote.acceptance.name)
            remote.revision?.takeIf { it.matches(Regex("[a-f0-9]{40}")) }?.let { put("remote_index_revision", it) }
            if (remote.acceptance == RemoteAcceptance.CONFIRMED) remote.attemptHash?.takeIf { it.matches(Regex("[a-f0-9]{64}")) }?.let { put("confirmed_index_attempt_hash", it) }
            attemptHash?.takeIf { it.matches(Regex("[a-f0-9]{64}")) }?.let { put("index_attempt_hash", it) }
            put("snapshot_observation", recovery?.mirror?.snapshotState?.name ?: "NOT_OBSERVED")
            put("source_shards_observation", "NOT_RECHECKED")
            put("transfer_observation", recovery?.mirror?.transferState?.name ?: "NOT_OBSERVED")
            if (recovery?.hasCommittedProgress == true) put("committed_pages_this_slice", recovery.committedPages)
            recovery?.mirror?.let { mirror ->
                mirror.lastGoodRevision?.takeIf { it.matches(Regex("[a-f0-9]{40}")) }?.let { put("last_good_revision", it) }
                mirror.manifestRetained?.let { put("last_good_manifest_retained", it) }
                mirror.transferRevision?.takeIf { it.matches(Regex("[a-f0-9]{40}")) }?.let { put("transfer_revision", it) }
                mirror.transferOffset?.takeIf { it > 0 }?.let { put("transfer_offset", it) }
                mirror.transferCursorHash?.takeIf { it.matches(Regex("[a-f0-9]{64}")) }?.let { put("transfer_cursor_hash", it) }
            }
            context?.let {
                put("scope_hash", GitHubRepositoryStateStore.digest(listOf(it.connectionUid, it.owner.lowercase(java.util.Locale.ROOT), it.repo.lowercase(java.util.Locale.ROOT), it.ref, it.mainProfileUid).joinToString("\n")))
                it.commitSha.takeIf { sha -> sha.matches(Regex("[a-f0-9]{40}")) }?.let { sha -> put("target_revision", sha) }
            }
            (observed as? GatewayGraphUnavailableException)?.let {
                put("missing_prerequisites", it.prerequisites.distinct().map { prerequisite -> prerequisite.name })
                it.httpStatus?.takeIf { status -> status in 100..599 }?.let { status -> put("http_status", status) }
            }
            (observed as? GatewayGraphHttpFailure)?.httpStatus?.takeIf { it in 100..599 }?.let { put("http_status", it) }
        }
    }
}
