package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.github.GitHubApkBuild
import dev.chungjungsoo.gptmobile.data.github.GitHubBuildSource
import dev.chungjungsoo.gptmobile.data.github.GitHubReleaseCandidate

internal data class ReleaseReadinessStep(val title: String, val detail: String)

/** Every stage states its own evidence. Green CI does not imply publication or installation. */
internal fun releaseReadinessSteps(
    candidate: GitHubReleaseCandidate,
    builds: List<GitHubApkBuild>,
    installedRepository: String,
    installedCommit: String
): List<ReleaseReadinessStep> {
    val sourceSha = candidate.commitSha
    val deliveredShas = setOfNotNull(sourceSha, candidate.mergeCommitSha)
    val matching = builds.filter { "${it.owner}/${it.repo}".equals(candidate.repository, true) && it.commitSha in deliveredShas && !it.expired }
    val published = matching.filter { it.source == GitHubBuildSource.RELEASE }
    val preview = matching.any { it.source == GitHubBuildSource.WORKFLOW }
    val installedKnown = installedRepository.equals(candidate.repository, true) && installedCommit.matches(Regex("[a-fA-F0-9]{40}"))
    return listOf(
        ReleaseReadinessStep("Implemented", "Candidate source pinned to ${sourceSha.take(12)}. Feature acceptance remains part of review."),
        ReleaseReadinessStep(
            "Tested",
            when (candidate.checks) {
                "PASSED" -> "The observed check inventory is successful (${candidate.checkCount} entries). Skipped checks do not prove testing; required rules and device qualification still apply."
                "FAILED" -> "Checks failed. ${candidate.failingChecks.joinToString().ifBlank { "Open the commit checks for the cause." }}"
                "RUNNING" -> "Checks are still running for this revision."
                "NONE", "SKIPPED" -> "No passing check evidence was established for this revision."
                else -> "Check coverage is incomplete or unverified."
            }
        ),
        ReleaseReadinessStep(
            "Merged",
            when (candidate.merged) {
                true -> "GitHub reports PR #${candidate.pullNumber} merged; merge ${candidate.mergeCommitSha?.take(12)}."
                false -> "PR #${candidate.pullNumber} has not been merged."
                null -> "No unique PR merge record was verified for this candidate."
            }
        ),
        ReleaseReadinessStep(
            "Published",
            when {
                published.isNotEmpty() -> "Matching ${if (published.any { !it.prerelease }) "stable" else "preview"} release metadata found. Download verification still checks the APK."
                preview -> "A workflow preview is listed. A matching published release has not been verified."
                else -> "No matching release is verified in the loaded build pages. Load or refresh releases to inspect more."
            }
        ),
        ReleaseReadinessStep(
            "Installed",
            when {
                !installedKnown -> "This installation's repository and commit cannot be matched to the candidate."
                installedCommit in deliveredShas -> "This app reports the candidate source or its verified merge commit."
                else -> "This app reports ${installedCommit.take(12)}, a different source revision."
            }
        )
    )
}
