package dev.chungjungsoo.gptmobile.data.github

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GatewayIndexSyncBackoffTest {
    private fun recovery(offset: Int, pages: Int = 0) = GatewayIndexSyncObservation.Recovery(
        GatewayRepositoryIndexMirror.RecoveryObservation(
            snapshotState = GatewayRepositoryIndexMirror.SnapshotObservation.ABSENT,
            transferState = GatewayRepositoryIndexMirror.TransferObservation.RETAINED,
            transferRevision = "a".repeat(40),
            transferOffset = offset,
            transferCursorHash = "b".repeat(64)
        ),
        GatewayIndexSyncObservation.Remote(),
        pages,
        "a".repeat(40)
    )

    @Test fun repeatedCommitTimeoutShrinksPageWithoutDiscardingCheckpoint() {
        val retry = GatewayIndexSyncBackoff()
        val stage = GatewayIndexSyncProgress.Stage.TRANSFER_COMMIT
        assertEquals(16, retry.pageSize("scope", 0))
        val first = retry.record("scope", 0, null, recovery(44), stage)
        assertEquals(16, first.pageSize)
        assertNull(retry.pageSize("scope", 4_999))
        val second = retry.record("scope", 5_000, null, recovery(44), stage)
        assertEquals(8, second.pageSize)
        assertEquals(first.checkpoint, second.checkpoint)
        assertNull(retry.pageSize("scope", 14_999))
        assertEquals(8, retry.pageSize("scope", 15_000))
        assertEquals(16, retry.pageSize("another-scope", 0))
    }

    @Test fun committedProgressClearsBackoffAndCompletionResetsPageSize() {
        val retry = GatewayIndexSyncBackoff()
        val stage = GatewayIndexSyncProgress.Stage.TRANSFER_COMMIT
        repeat(8) { retry.record("scope", it * 100_000L, null, recovery(44), stage) }
        assertEquals(1, retry.pageSize("scope", 1_000_000))
        val progressed = retry.record("scope", 1_000_000, false, recovery(45, 1), stage)
        assertEquals(0, progressed.failures)
        assertEquals(2, retry.pageSize("scope", 1_000_000))
        retry.record("scope", 1_000_000, true, recovery(45, 1), GatewayIndexSyncProgress.Stage.COMPLETE)
        assertEquals(16, retry.pageSize("scope", 1_000_000))
    }

    @Test fun unknownRemoteAcceptanceCannotClearBackoffAfterAnObservedLocalPage() {
        val retry = GatewayIndexSyncBackoff()
        val observation = recovery(44, 1).copy(remote = GatewayIndexSyncObservation.Remote(GatewayIndexSyncObservation.RemoteAcceptance.UNKNOWN))
        val state = retry.record("scope", 0, false, observation, GatewayIndexSyncProgress.Stage.TRANSFER_COMMIT)
        assertEquals(1, state.failures)
        assertNull(retry.pageSize("scope", 4_999))
    }

    @Test fun metadataFailureCannotMakeTheSameCommittedPageLookNew() {
        val retry = GatewayIndexSyncBackoff()
        val commit = GatewayIndexSyncProgress.Stage.TRANSFER_COMMIT
        val first = retry.record("repo", 0, false, recovery(44, 1), commit)
        val outage = retry.record("repo", 1, false, null, GatewayIndexSyncProgress.Stage.CAPABILITIES)
        assertEquals(first.checkpoint, outage.checkpoint)
        val repeated = retry.record("repo", 5_001, false, recovery(44, 1), commit)
        assertEquals(2, repeated.failures)
        assertEquals(8, repeated.pageSize)
        assertNull(retry.pageSize("repo", 15_000))
        assertEquals(0, retry.record("repo", 15_001, false, recovery(45, 1), commit).failures)
    }

    @Test fun capabilityOutageBacksOffWithoutPretendingTransferProgress() {
        val retry = GatewayIndexSyncBackoff()
        val state = retry.record("scope", 0, false, null, GatewayIndexSyncProgress.Stage.CAPABILITIES)
        assertEquals(1, state.failures)
        assertEquals(16, state.pageSize)
        assertNull(state.checkpoint)
        assertNull(retry.pageSize("scope", 4_999))
        assertEquals(16, retry.pageSize("scope", 5_000))
    }
}
