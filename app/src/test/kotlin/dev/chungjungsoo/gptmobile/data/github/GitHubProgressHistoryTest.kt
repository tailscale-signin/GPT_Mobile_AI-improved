package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubProgressHistoryTest {
    @Test
    fun firstObservationHasNoInventedPreviousBaseline() {
        val first = snapshot(1, 1)
        val history = GitHubProgressHistory().record(first)
        assertEquals(first, history.initial)
        assertEquals(first, history.latest)
        assertNull(history.previous)
        assertTrue(history.advancedRequirements().isEmpty())
    }

    @Test
    fun repeatedHeadPollingPreservesThePreviousRevisionAndFirstObservation() {
        val first = snapshot(1, 1)
        val second = snapshot(2, 2, identified = true)
        val refreshed = second.copy(checkedAt = 3)
        val history = GitHubProgressHistory().record(first).record(second).record(refreshed)
        assertEquals(first, history.initial)
        assertEquals(first, history.previous)
        assertEquals(refreshed, history.latest)
        assertEquals(listOf("A01"), history.advancedRequirements().map { it.id })
    }

    @Test
    fun staleConcurrentResultsCannotReplaceANewerObservation() {
        val history = GitHubProgressHistory().record(snapshot(1, 10)).record(snapshot(2, 20))
        assertSame(history, history.record(snapshot(3, 15)))
    }

    @Test
    fun snapshotsAreIsolatedAcrossRepositoryBranchAndPullRequest() {
        val first = snapshot(1, 1)
        val baseline = GitHubProgressHistory().record(first)
        val alternatives = listOf(
            first.copy(repository = "other/repo", checkedAt = 2),
            first.copy(ref = "another-branch", checkedAt = 2),
            first.copy(pullRequest = pull(12), checkedAt = 2),
            first.copy(pullRequest = pull(12).copy(headRepository = "fork/repo"), checkedAt = 2)
        )
        for (alternative in alternatives) {
            val result = baseline.record(alternative)
            assertEquals(alternative, result.initial)
            assertNull(result.previous)
            assertTrue(result.advancedRequirements().isEmpty())
        }
    }

    @Test
    fun failedNewHeadLedgerReadNeverReceivesTheOldHeadsArchitecture() {
        val first = snapshot(1, 1)
        val unavailable = snapshot(2, 2).copy(architecture = null)
        val history = GitHubProgressHistory().record(first).record(unavailable)
        assertNull(history.latest?.architecture)
        assertEquals(first, history.previous)
        val retried = history.record(snapshot(2, 3, identified = true))
        assertEquals(first, retried.previous)
        assertEquals(listOf("A01"), retried.advancedRequirements().map { it.id })
    }

    @Test
    fun transientSameHeadFailureCanRetainItsImmutableArchitecture() {
        val first = snapshot(1, 1)
        val refreshed = GitHubProgressHistory().record(first).record(first.copy(checkedAt = 2, architecture = null))
        assertEquals(first.architecture, refreshed.latest?.architecture)
        assertNull(refreshed.previous)
    }

    @Test
    fun intermediateUnavailableHeadsPreserveTheLastCompleteComparison() {
        val first = snapshot(1, 1)
        val history = GitHubProgressHistory().record(first)
            .record(snapshot(2, 2).copy(architecture = null))
            .record(snapshot(3, 3).copy(architecture = null))
            .record(snapshot(3, 4, identified = true))
        assertEquals(first, history.previous)
        assertEquals(listOf("A01"), history.advancedRequirements().map { it.id })
    }

    @Test
    fun differentRequirementInventoryStartsANewComparableHistory() {
        val first = snapshot(1, 1)
        val next = snapshot(2, 2).let { it.copy(architecture = it.architecture!!.copy(requirements = listOf(requirement("B01", false)))) }
        val history = GitHubProgressHistory().record(first).record(next)
        assertEquals(next, history.initial)
        assertNull(history.previous)
        assertFalse(GitHubProgressHistory.comparableArchitecture(first, next))
    }

    @Test
    fun delayedInventoryAfterFailedReadStillResetsAnIncompatibleHistory() {
        val first = snapshot(1, 1)
        val unavailable = snapshot(2, 2).copy(architecture = null)
        val recovered = snapshot(2, 3).let { it.copy(architecture = it.architecture!!.copy(generation = "Gateway next")) }
        val history = GitHubProgressHistory().record(first).record(unavailable).record(recovered)
        assertEquals(recovered, history.initial)
        assertNull(history.previous)
        assertTrue(history.advancedRequirements().isEmpty())
    }

    @Test
    fun firstSuccessfulLedgerCanCompleteTheInitialSameHeadSnapshot() {
        val first = snapshot(1, 1).copy(architecture = null)
        val recovered = snapshot(1, 2)
        val history = GitHubProgressHistory().record(first).record(recovered)
        assertEquals(recovered, history.initial)
        assertNull(history.previous)
    }

    @Test
    fun regressionsDoNotAppearAsAdvancedRequirements() {
        val first = snapshot(1, 1, identified = true)
        val next = snapshot(2, 2, identified = false)
        assertTrue(GitHubProgressHistory().record(first).record(next).advancedRequirements().isEmpty())
    }

    @Test
    fun compactHistoryRoundTripsWithoutLosingComparisons() {
        val history = GitHubProgressHistory().record(snapshot(1, 1)).record(snapshot(2, 2, identified = true))
        val restored = Json.decodeFromString<GitHubProgressHistory>(Json.encodeToString(history))
        assertEquals(history, restored)
        assertEquals(listOf("A01"), restored.advancedRequirements().map { it.id })
    }

    private fun snapshot(head: Int, time: Long, identified: Boolean = false) = GitHubRepositoryProgressSnapshot(
        repository = "owner/repo",
        ref = "feature",
        headSha = head.toString().repeat(40),
        checkedAt = time,
        architecture = GitHubProgressArchitecture(
            generation = "Gateway 20.0",
            baselineSha = "a".repeat(40),
            total = 1,
            identified = if (identified) 1 else 0,
            partial = if (identified) 0 else 1,
            missing = 0,
            components = 1,
            hostEvidenceCount = 0,
            sourceBoundRecords = 0,
            receiptRecords = 0,
            evidenceLinked = 0,
            categories = listOf(GitHubProgressCategory("A", "Execution", 1, if (identified) 1 else 0, if (identified) 0 else 1, 0)),
            requirements = listOf(requirement("A01", identified)),
            scenarios = emptyList()
        )
    )

    private fun requirement(id: String, identified: Boolean) = GitHubProgressRequirement(id, "Retain original work", if (identified) "IMPLEMENTATION_IDENTIFIED" else "PARTIAL")

    private fun pull(number: Long) = GitHubProgressPullRequest(number, "Change", "https://github.com/owner/repo/pull/$number", "open", "1".repeat(40), "feature", "owner/repo")
}
