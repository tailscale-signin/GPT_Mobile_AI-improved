package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.Serializable

@Serializable
enum class GitHubBuildSource { RELEASE, WORKFLOW }

/** Asset identifiers construct authenticated downloads; remote download URLs are never retained. */
@Serializable
data class GitHubApkBuild(
    val id: String,
    val owner: String,
    val repo: String,
    val source: GitHubBuildSource,
    val assetId: Long,
    val title: String,
    val fileName: String,
    val sizeBytes: Long,
    val createdAt: String,
    val detailsUrl: String,
    val branch: String? = null,
    val commitSha: String? = null,
    val releaseTag: String? = null,
    val prerelease: Boolean = false,
    val expired: Boolean = false,
    val digest: String? = null,
    val runId: Long? = null,
    val runAttempt: Int? = null
)

@Serializable
data class GitHubBuildPage(val builds: List<GitHubApkBuild>, val hasMore: Boolean)
