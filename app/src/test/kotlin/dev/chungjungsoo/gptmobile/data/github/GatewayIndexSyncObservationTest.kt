package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayIndexSyncObservationTest {
    @Test fun failedStageAndOriginalOperationRemainBoundedAndCannotConfirmRemoteAcceptance() {
        val progress = GatewayIndexSyncProgress()
        val original = progress.operationId
        assertTrue(original.matches(Regex("[a-f0-9]{32}")))
        for (stage in GatewayIndexSyncProgress.Stage.entries) {
            progress.entering(stage)
            val failed = GatewayIndexSyncObservation.deferred(failure = java.net.ConnectException("private endpoint refused"), progress = progress)
            assertEquals(original, failed["operation_id"])
            assertEquals(stage.name, failed["failed_stage"])
            assertEquals("IO", failed["failure_kind"])
            assertEquals("SYNC_CONNECTION_REFUSED", failed["reason"])
            assertEquals("CHECK_SELECTED_GATEWAY_CONNECTION", failed["repair_action"])
            assertEquals("NOT_OBSERVED", failed["remote_index_acceptance"])
            assertEquals(false, failed["sync_complete"])
            assertFalse(failed.toString().contains("private"))
        }
        val uncertain = GatewayGraphOperationException(
            java.net.ConnectException("private endpoint"),
            "private profile",
            "private host",
            null,
            true,
            indexAttemptHash = "b".repeat(64),
            targetRevision = "a".repeat(40)
        )
        val observed = GatewayIndexSyncObservation.deferred(failure = uncertain, progress = progress)
        assertEquals(original, observed["operation_id"])
        assertEquals("UNKNOWN", observed["remote_index_acceptance"])
        assertEquals("b".repeat(64), observed["index_attempt_hash"])
        assertEquals("CHECK_SAVED_INDEX", observed["repair_action"])
        assertFalse("confirmed_index_attempt_hash" in observed)
        val mirror = GatewayIndexSyncObservation.deferred(failure = GatewayMirrorFailure(GatewayMirrorPhase.GRAPH_MANIFEST_PERSISTENCE, IllegalStateException("private")), progress = progress)
        assertEquals("GRAPH_MANIFEST_PERSISTENCE", mirror["failed_stage"])
        assertEquals("MIRROR", mirror["failure_kind"])
    }

    @Test fun prerequisiteCoverageAndRevisionRemainSpecificWithoutDisclosingRepository() {
        val context = GitHubConversationContext("private-connection", "private-owner", "private-repository", "private-branch", "a".repeat(40), "private-profile")
        val failure = GatewayGraphUnavailableException("private host", listOf(GatewayGraphPrerequisite.JOURNAL_DISABLED, GatewayGraphPrerequisite.HOST_GITHUB_CONNECTION_MISSING), httpStatus = 412)
        val first = GatewayIndexSyncObservation.deferred(failure = failure, context = context)
        val other = GatewayIndexSyncObservation.deferred(failure = failure, context = context.copy(ref = "other"))
        assertEquals(listOf("JOURNAL_DISABLED", "HOST_GITHUB_CONNECTION_MISSING"), first["missing_prerequisites"])
        assertEquals(412, first["http_status"])
        assertEquals("a".repeat(40), first["target_revision"])
        assertEquals("NOT_ESTABLISHED", first["coverage"])
        assertFalse(first["scope_hash"] == other["scope_hash"])
        assertFalse(first.toString().contains("private"))
    }

    @Test fun realOperationWrapperRetainsTypedFailureAndUnknownIndexSafety() {
        fun wrapped(cause: Exception, unknown: Boolean = false) = GatewayGraphOperationException(cause, "private profile", "private host", "private repair", unknown)
        val http = GatewayIndexSyncObservation.deferred(failure = wrapped(GatewayGraphHttpFailure(503)))
        assertEquals("GRAPH_HTTP_REJECTED", http["reason"])
        assertEquals(503, http["http_status"])
        val admission = GatewayGraphAdmissionException("GRAPH_CONFIGURATION_REQUIRED", "private message", "ENABLE_ENGINEERING_MEMORY")
        assertEquals("ENABLE_ENGINEERING_MEMORY", GatewayIndexSyncObservation.deferred(failure = wrapped(admission))["repair_action"])
        val uncertain = GatewayIndexSyncObservation.deferred(failure = wrapped(admission, unknown = true))
        assertEquals("CHECK_SAVED_INDEX", uncertain["repair_action"])
        assertFalse(uncertain.toString().contains("private"))
    }

    @Test fun admissionFailureRetainsItsSpecificRepairWithoutLeakingExceptionText() {
        val observed = GatewayIndexSyncObservation.deferred(
            failure = GatewayGraphAdmissionException("GRAPH_CONFIGURATION_REQUIRED", "private host and repository path", "ENABLE_ENGINEERING_MEMORY")
        )
        assertEquals("GRAPH_CONFIGURATION_REQUIRED", observed["reason"])
        assertEquals("ENABLE_ENGINEERING_MEMORY", observed["repair_action"])
        assertEquals("unchanged", observed["previous_snapshot"])
        assertEquals(false, observed["sync_complete"])
        assertFalse(observed.toString().contains("private host"))
        val permission = GatewayIndexSyncObservation.deferred(failure = GatewayGraphAdmissionException("PERMISSION_DENIED", "private tools"))
        assertEquals("REVIEW_SELECTED_GITHUB_TOOL_PERMISSIONS", permission["repair_action"])
    }

    @Test fun phaseEvidenceKeepsCompetingCausesAndRefutationSeparateFromRemoteAcceptance() {
        for (phase in GatewayMirrorPhase.entries) {
            val failure = GatewayMirrorFailure(phase, IllegalArgumentException("private path"))
            val deferred = GatewayIndexSyncObservation.deferred(failure = failure)
            assertEquals(phase.name, deferred["reason"])
            assertEquals("HYPOTHESIS", deferred["cause_confidence"])
            assertTrue(deferred["alternative_cause"] != deferred["candidate_cause"])
            assertTrue(deferred["next_observation"] is String && deferred["refuting_observation"] is String)
            assertEquals(false, deferred["sync_complete"])
            assertFalse(deferred.toString().contains("private"))
        }
        val failure = GatewayMirrorFailure(GatewayMirrorPhase.GRAPH_MANIFEST_PERSISTENCE, IllegalStateException("private"))
        val unknown = GatewayIndexSyncObservation.Remote(GatewayIndexSyncObservation.RemoteAcceptance.UNKNOWN)
        val mirror = GatewayRepositoryIndexMirror.RecoveryObservation(
            GatewayRepositoryIndexMirror.SnapshotObservation.ABSENT,
            transferState = GatewayRepositoryIndexMirror.TransferObservation.ABSENT
        )
        val deferred = GatewayIndexSyncObservation.deferred(failure = failure, recovery = GatewayIndexSyncObservation.Recovery(mirror, unknown))
        assertEquals("CHECK_SAVED_INDEX", deferred["repair_action"])
        assertEquals("EXPECTED_DIGEST_PRESENT_AFTER_REOPEN", deferred["refuting_observation"])
        assertFalse("candidate_cause" in GatewayIndexSyncObservation.deferred())
    }

    @Test fun unrecognizedAdmissionValuesCannotEscapeThroughStructuredDiagnostics() {
        val observed = GatewayIndexSyncObservation.deferred(failure = GatewayGraphAdmissionException("private-code", "private message", "private-action"))
        assertEquals("GRAPH_ADMISSION_REJECTED", observed["reason"])
        assertFalse(observed.toString().contains("private"))
    }

    @Test fun readinessAndHttpFailuresRetainOnlyBoundedDiagnosticFacts() {
        val unavailable = GatewayIndexSyncObservation.deferred(
            failure = GatewayGraphUnavailableException("private gateway", listOf(GatewayGraphPrerequisite.HOST_GITHUB_CONNECTION_MISSING))
        )
        assertEquals("HOST_GITHUB_CONNECTION_MISSING", unavailable["reason"])
        assertEquals("CONFIGURE_SELECTED_GATEWAY_HOST_GITHUB", unavailable["repair_action"])
        val http = GatewayIndexSyncObservation.deferred(failure = GatewayGraphHttpFailure(503, internalCode = "private payload"))
        assertEquals(503, http["http_status"])
        assertEquals("CHECK_SAVED_INDEX", http["repair_action"])
        assertFalse(http.toString().contains("private"))
    }

    @Test fun timeoutAndUnfinishedPageTransferAreObservableWithoutMarkingCompletion() {
        assertEquals("SYNC_TIMEOUT", GatewayIndexSyncObservation.deferred()["reason"])
        assertEquals("SYNC_NOT_COMPLETED", GatewayIndexSyncObservation.deferred(completed = false)["reason"])
        val failed = GatewayIndexSyncObservation.deferred(failure = IllegalStateException("private path"))
        assertEquals("SYNC_FAILED", failed["reason"])
        assertFalse(failed.toString().contains("private path"))
    }

    @Test fun committedPagesRequireMatchingRetainedRevisionAndDoNotMaskRealFailure() {
        val revision = "a".repeat(40)
        val mirror = GatewayRepositoryIndexMirror.RecoveryObservation(
            snapshotState = GatewayRepositoryIndexMirror.SnapshotObservation.ABSENT,
            transferState = GatewayRepositoryIndexMirror.TransferObservation.RETAINED,
            transferRevision = revision,
            transferOffset = 12,
            transferCursorHash = "b".repeat(64)
        )
        val recovery = GatewayIndexSyncObservation.Recovery(
            mirror,
            GatewayIndexSyncObservation.Remote(),
            committedPages = 2,
            committedRevision = revision
        )
        val progress = GatewayIndexSyncObservation.deferred(recovery = recovery)
        assertEquals("PROGRESS_COMMITTED", progress["reason"])
        assertEquals("CONTINUE_SAVED_INDEX_TRANSFER", progress["repair_action"])
        assertEquals(2, progress["committed_pages_this_slice"])
        assertEquals(false, progress["sync_complete"])
        assertEquals("NOT_ESTABLISHED", progress["coverage"])
        assertEquals("SYNC_TIMEOUT", GatewayIndexSyncObservation.deferred(recovery = recovery.copy(committedPages = 0))["reason"])
        assertEquals("SYNC_TIMEOUT", GatewayIndexSyncObservation.deferred(recovery = recovery.copy(committedRevision = "c".repeat(40)))["reason"])
        assertEquals("SYNC_TIMEOUT", GatewayIndexSyncObservation.deferred(recovery = recovery.copy(mirror = mirror.copy(transferState = GatewayRepositoryIndexMirror.TransferObservation.UNAVAILABLE)))["reason"])
        val unknown = recovery.copy(remote = GatewayIndexSyncObservation.Remote(GatewayIndexSyncObservation.RemoteAcceptance.UNKNOWN))
        assertEquals("CHECK_SAVED_INDEX", GatewayIndexSyncObservation.deferred(recovery = unknown)["repair_action"])
        assertEquals("SYNC_TIMEOUT", GatewayIndexSyncObservation.deferred(recovery = unknown)["reason"])
        val failed = GatewayIndexSyncObservation.deferred(failure = GatewayGraphHttpFailure(503), recovery = recovery)
        assertEquals("GRAPH_HTTP_REJECTED", failed["reason"])
        assertEquals(2, failed["committed_pages_this_slice"])
    }

    @Test fun missingObservationNeverPromotesTheTargetToLastGoodOrAssumesRemoteAcceptance() {
        val context = GitHubConversationContext("connection", "owner", "repo", "main", "a".repeat(40), "profile")
        val missing = GatewayIndexSyncObservation.deferred(context = context)
        assertEquals(context.commitSha, missing["target_revision"])
        assertEquals("NOT_OBSERVED", missing["snapshot_observation"])
        assertEquals("NOT_OBSERVED", missing["transfer_observation"])
        assertEquals("NOT_OBSERVED", missing["remote_index_acceptance"])
        assertFalse("last_good_revision" in missing)
        assertFalse("transfer_cursor_hash" in missing)
        val status = GatewayGraphResponse(JsonObject(emptyMap()), "status", "profile", "host", indexAttemptHash = "b".repeat(64))
        assertEquals(GatewayIndexSyncObservation.RemoteAcceptance.NOT_OBSERVED, GatewayIndexSyncObservation.remote(status, context.commitSha).acceptance)
    }

    @Test fun remoteAcceptanceFollowsOriginalCheckpointAcknowledgementAndUnknownSupersedesOldConfirmation() = runTest {
        val store = GitHubRepositoryStateStore()
        val checkpoint = GatewayGraphIndexCheckpoint(store, "private-original-source")
        val mirror = GatewayRepositoryIndexMirror(store, "private-mirror")
        val revision = "a".repeat(40)
        val attempt = checkpoint.begin("private-index-cursor", requestIdentityRequired = true)
        fun response(observed: GatewayGraphIndexCheckpoint.Observation) = GatewayGraphResponse(
            JsonObject(emptyMap()),
            "status",
            "private-profile",
            "private-host",
            indexOutcomeUnknown = observed.unresolved,
            indexAttemptHash = observed.attemptHash,
            confirmedIndexAttemptHash = observed.confirmedAttemptHash
        )
        val pending = GatewayIndexSyncObservation.remote(response(checkpoint.observation()), revision)
        assertEquals(GatewayIndexSyncObservation.RemoteAcceptance.UNKNOWN, pending.acceptance)
        val unrelated = checkpoint.reconcileObserved(
            buildJsonObject {
                put("index_job", buildJsonObject { put("request_id", "different") })
            }
        )
        assertTrue(unrelated.unresolved)
        val acknowledged = checkpoint.reconcileObserved(
            buildJsonObject {
                put("index_job", buildJsonObject { put("request_id", attempt) })
            }
        )
        assertFalse(acknowledged.unresolved)
        val confirmed = GatewayIndexSyncObservation.remote(response(acknowledged), revision)
        val recovery = GatewayIndexSyncObservation.Recovery(mirror.recoveryObservation(), confirmed)
        val observed = GatewayIndexSyncObservation.deferred(recovery = recovery)
        assertEquals("CONFIRMED", observed["remote_index_acceptance"])
        assertEquals(revision, observed["remote_index_revision"])
        assertEquals(checkpoint.attemptHash(attempt), observed["confirmed_index_attempt_hash"])
        assertFalse(observed.toString().contains(attempt))
        assertFalse(observed.toString().contains("private"))
        assertFalse("last_good_revision" in observed)

        val newAttempt = checkpoint.begin(null, requestIdentityRequired = true)
        val failure = GatewayGraphOperationException(
            java.io.IOException("private transport"),
            "private-profile",
            "private-host",
            null,
            true,
            indexAttemptHash = checkpoint.attemptHash(newAttempt),
            targetRevision = revision
        )
        val unknown = GatewayIndexSyncObservation.deferred(failure = failure, recovery = recovery)
        assertEquals("UNKNOWN", unknown["remote_index_acceptance"])
        assertEquals(true, unknown["index_outcome_unknown"])
        assertEquals("CHECK_SAVED_INDEX", unknown["repair_action"])
        assertEquals(checkpoint.attemptHash(newAttempt), unknown["index_attempt_hash"])
        assertFalse("confirmed_index_attempt_hash" in unknown)
    }
}
