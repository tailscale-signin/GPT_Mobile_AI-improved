package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubReleaseCandidateTest {
    private val sha = "a".repeat(40)
    private val other = "b".repeat(40)
    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject
    private fun checks(head: String = sha, expected: Int = 1, conclusion: String = "success") = json("""{"total_count":$expected,"check_runs":[{"id":1,"name":"unit tests","head_sha":"$head","status":"completed","conclusion":"$conclusion"}]}""")
    private fun statuses(head: String = sha) = json("""{"sha":"$head","total_count":0,"state":"pending","statuses":[]}""")
    private fun project(checks: JsonObject = checks(), status: JsonObject = statuses(), pulls: JsonArray = JsonArray(emptyList()), after: String = sha, complete: Boolean = true) =
        GitHubReleaseCandidate.project("owner/repo", "feature/work", sha, sha, after, checks, status, pulls, complete)

    @Test fun branchMovesDoNotSilentlyReplaceThePinnedCandidate() {
        val candidate = project(after = other)
        assertEquals(sha, candidate.commitSha)
        assertEquals(other, candidate.observedHead)
        assertFalse(candidate.current)
        assertFalse(candidate.branchStableDuringRead)
        assertEquals("PASSED", candidate.checks)
    }

    @Test fun wrongRevisionAndIncompleteInventoriesNeverReportPassed() {
        assertEquals("UNKNOWN", project(checks = checks(head = other)).checks)
        assertEquals("UNKNOWN", project(status = statuses(head = other)).checks)
        assertEquals("UNKNOWN", project(checks = checks(expected = 101)).checks)
        assertEquals("UNKNOWN", project(complete = false).checks)
    }

    @Test fun failuresAreBoundedAndStayAttachedToTheirRevision() {
        val candidate = project(checks = checks(conclusion = "failure"))
        assertEquals("FAILED", candidate.checks)
        assertEquals(listOf("unit tests"), candidate.failingChecks)
        assertTrue(project(checks = checks(head = other, conclusion = "failure")).failingChecks.isEmpty())
    }

    @Test fun aUniqueSameRepositoryMergedPrIsRequiredForMergeEvidence() {
        fun pull(repository: String = "owner/repo", branch: String = "feature/work") = json("""{"number":12,"state":"closed","merged_at":"2026-12-01T00:00:00Z","merge_commit_sha":"$other","head":{"sha":"$sha","ref":"$branch","repo":{"full_name":"$repository"}},"base":{"repo":{"full_name":"owner/repo"}}}""")
        val candidate = project(pulls = JsonArray(listOf(pull())))
        assertEquals(true, candidate.merged)
        assertEquals(other, candidate.mergeCommitSha)
        assertNull(project(pulls = JsonArray(listOf(pull("fork/repo")))).merged)
        assertNull(project(pulls = JsonArray(listOf(pull(branch = "other/branch")))).merged)
        assertNull(project(pulls = JsonArray(listOf(pull(), pull()))).merged)
        assertNull(project(pulls = JsonArray(listOf(pull())), complete = false).merged)
    }

    @Test fun absentAndSkippedChecksDoNotBecomePassingTestEvidence() {
        assertEquals("NONE", project(checks = json("""{"total_count":0,"check_runs":[]}""")).checks)
        assertEquals("SKIPPED", project(checks = checks(conclusion = "skipped")).checks)
    }

    @Test fun channelSelectionKeepsWorkflowPreviewsOutOfStableReleases() {
        val release = GitHubApkBuild("1", "owner", "repo", GitHubBuildSource.RELEASE, 1, "v1", "app.apk", 1, "", "")
        assertTrue(release.inChannel(GitHubReleaseChannel.STABLE))
        assertFalse(release.copy(prerelease = true).inChannel(GitHubReleaseChannel.STABLE))
        assertFalse(release.copy(source = GitHubBuildSource.WORKFLOW).inChannel(GitHubReleaseChannel.STABLE))
        assertTrue(release.copy(prerelease = true).inChannel(GitHubReleaseChannel.PREVIEW))
        assertTrue(release.copy(source = GitHubBuildSource.WORKFLOW).inChannel(GitHubReleaseChannel.PREVIEW))
    }
}
