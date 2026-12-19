package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.github.GitHubApkBuild
import dev.chungjungsoo.gptmobile.data.github.GitHubBuildSource
import dev.chungjungsoo.gptmobile.data.github.GitHubReleaseCandidate
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseReadinessPresentationTest {
    private val sha = "a".repeat(40)
    private val other = "b".repeat(40)
    private val candidate = GitHubReleaseCandidate("owner/repo", "feature/work", sha, sha, true, "PASSED", 2, emptyList(), 12, false, null)
    private val release = GitHubApkBuild("1", "owner", "repo", GitHubBuildSource.RELEASE, 1, "v1", "app.apk", 1, "", "", commitSha = sha)
    private fun steps(builds: List<GitHubApkBuild>, repo: String = "owner/repo", installed: String = other) = releaseReadinessSteps(candidate, builds, repo, installed).associate { it.title to it.detail }

    @Test fun passingChecksDoNotImplyPublishedMergedOrInstalled() {
        val stages = steps(emptyList())
        assertTrue(stages.getValue("Tested").contains("successful"))
        assertTrue(stages.getValue("Merged").contains("not been merged"))
        assertTrue(stages.getValue("Published").contains("No matching release"))
        assertTrue(stages.getValue("Installed").contains("different source"))
    }

    @Test fun anotherRepositoryOrUnknownReleaseRevisionCannotProveDelivery() {
        assertTrue(steps(listOf(release.copy(owner = "fork"))).getValue("Published").contains("No matching release"))
        assertTrue(steps(listOf(release.copy(commitSha = null))).getValue("Published").contains("No matching release"))
        assertTrue(steps(listOf(release), repo = "fork/repo", installed = sha).getValue("Installed").contains("cannot be matched"))
    }

    @Test fun previewAndExpiredArtifactsNeverPretendToBeAPublishedApk() {
        assertTrue(steps(listOf(release.copy(source = GitHubBuildSource.WORKFLOW))).getValue("Published").contains("workflow preview"))
        assertTrue(steps(listOf(release.copy(expired = true))).getValue("Published").contains("No matching release"))
        assertTrue(steps(listOf(release)).getValue("Published").contains("stable release metadata"))
    }

    @Test fun unconfirmedMergeCannotRelabelInstalledOrPublishedSource() {
        val unmerged = candidate.copy(mergeCommitSha = other, merged = false)
        val stages = releaseReadinessSteps(unmerged, listOf(release.copy(commitSha = other)), "owner/repo", other).associate { it.title to it.detail }
        assertTrue(stages.getValue("Published").contains("No matching release"))
        assertTrue(stages.getValue("Installed").contains("different source"))
    }

    @Test fun sourceAndDeviceProofRemainIndependentAfterVerifiedMerge() {
        val merged = candidate.copy(mergeCommitSha = other, merged = true)
        val stages = releaseReadinessSteps(merged, listOf(release.copy(commitSha = other)), "owner/repo", other).associate { it.title to it.detail }
        assertTrue(stages.getValue("Repair candidate").contains(sha))
        assertTrue(stages.getValue("Tested").contains(sha.take(12)))
        assertTrue(stages.getValue("Published").contains("stable release metadata"))
        assertTrue(stages.getValue("Installed").contains(other))
        assertTrue(stages.getValue("Device verified").contains("No reproduction result"))
    }
}
