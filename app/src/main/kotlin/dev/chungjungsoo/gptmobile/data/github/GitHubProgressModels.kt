package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.Serializable

/** A read-only observation. Implementation, recorded qualification and publication stay separate. */
@Serializable
data class GitHubRepositoryProgressSnapshot(
    val repository: String,
    val ref: String,
    val headSha: String,
    val checkedAt: Long,
    val elapsedMs: Long? = null,
    val pullRequest: GitHubProgressPullRequest? = null,
    val architecture: GitHubProgressArchitecture? = null,
    val ci: GitHubProgressCi? = null,
    val commits: List<GitHubProgressCommit> = emptyList(),
    val benchmarks: List<GitHubProgressBenchmark> = emptyList(),
    val notes: List<String> = emptyList(),
    val publicationStatus: String = "NOT_VERIFIED"
)

@Serializable
data class GitHubProgressPullRequest(
    val number: Long,
    val title: String,
    val url: String,
    val state: String,
    val headSha: String,
    val headRef: String,
    val headRepository: String,
    val baseSha: String? = null,
    val baseRef: String? = null,
    val draft: Boolean? = null,
    val mergeable: Boolean? = null,
    val merged: Boolean? = null,
    val commits: Long? = null,
    val changedFiles: Long? = null,
    val additions: Long? = null,
    val deletions: Long? = null
)

@Serializable
data class GitHubProgressArchitecture(
    val generation: String,
    val baselineSha: String?,
    val total: Int,
    val identified: Int,
    val partial: Int,
    val missing: Int,
    val components: Int,
    val hostEvidenceCount: Int,
    val sourceBoundRecords: Int,
    val receiptRecords: Int,
    val evidenceLinked: Int,
    val categories: List<GitHubProgressCategory>,
    val requirements: List<GitHubProgressRequirement>,
    val scenarios: List<GitHubProgressScenario>,
    val ledgerPath: String = "docs/architecture/gateway-20-intelligence-10.json"
) {
    val qualificationPassed: Int get() = scenarios.count { it.status == "PASSED" }
    val qualificationTotal: Int get() = scenarios.size
}

@Serializable
data class GitHubProgressCategory(
    val id: String,
    val name: String,
    val total: Int,
    val identified: Int,
    val partial: Int,
    val missing: Int
)

@Serializable
data class GitHubProgressRequirement(
    val id: String,
    val criterion: String,
    val status: String,
    val scope: String? = null,
    val evidenceCount: Int = 0
)

@Serializable
data class GitHubProgressScenario(
    val name: String,
    val status: String,
    val requirementIds: List<String>,
    val receipt: GitHubProgressReceipt? = null
)

@Serializable
data class GitHubProgressReceipt(
    val path: String,
    val revision: String,
    val sha256: String,
    val environment: String? = null
)

@Serializable
data class GitHubProgressCi(
    val headSha: String,
    val complete: Boolean,
    val workflows: List<GitHubProgressWorkflow>,
    val reportedRunTotal: Int? = null,
    val loadedRunCount: Int = 0
) {
    val total: Int get() = workflows.size
    val passed: Int get() = workflows.count { it.status == "success" }
    val running: Int get() = workflows.count { it.status == "in_progress" }
    val pending: Int get() = workflows.count { it.status in setOf("pending", "waiting", "requested") }
    val queued: Int get() = workflows.count { it.status == "queued" }
    val failed: Int get() = workflows.count { it.status in setOf("failure", "timed_out", "action_required", "startup_failure", "stale") }
    val skipped: Int get() = workflows.count { it.status in setOf("skipped", "neutral") }
    val cancelled: Int get() = workflows.count { it.status == "cancelled" }
    val unknown: Int get() = total - passed - running - pending - queued - failed - skipped - cancelled
}

@Serializable
data class GitHubProgressWorkflow(
    val id: String,
    val workflowId: String,
    val title: String,
    val status: String,
    val url: String,
    val attempt: Int?,
    val headSha: String,
    val event: String,
    val branch: String
)

@Serializable
data class GitHubProgressCommit(
    val sha: String,
    val title: String,
    val url: String
)

@Serializable
data class GitHubProgressBenchmark(
    val title: String,
    val receiptPath: String,
    val sourceRevision: String,
    val environment: String,
    val scope: String?,
    val status: String,
    val metrics: List<GitHubProgressMetric>,
    val limitations: List<String> = emptyList(),
    val inputRevisions: List<String> = emptyList()
)

@Serializable
data class GitHubProgressMetric(
    val label: String,
    val value: String,
    val unit: String = ""
)
