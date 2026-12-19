package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Serialize local registration and publication. Saved Gateway bindings outlive this process. */
internal object GitHubPublicationGate {
    data class Claim(
        val host: String,
        val repository: String,
        val scope: String,
        val branch: String,
        val base: String,
        val pull: Int?,
        val terminal: Boolean
    )

    private val locks = Array(64) { Mutex() }
    private val branchActions = setOf("create_branch", "update_file", "commit_files", "commit_staged_patch", "delete_branch", "delete_fixture_branch", "create_pull_request")
    private val pullActions = setOf("merge_pull_request", "update_pull_request", "mark_ready_for_review", "convert_pull_request_to_draft", "agent_merge_enable", "agent_merge_update")

    /** Consume the store's retained admission state, never a raw HTTP status.
     * REJECTED records definitive non-dispatch; ambiguous responses retain OUTCOME_UNKNOWN.
     * An observed active job keeps ownership even if an older submission state disagrees.
     */
    fun ownershipReleased(jobTerminal: Boolean?, admissionState: String?): Boolean =
        jobTerminal == true ||
            jobTerminal == null &&
            admissionState?.takeIf { it.startsWith("REJECTED:") }?.substringAfter(':')?.toIntOrNull() in 400..599

    suspend fun <T> register(host: String, repository: String, save: suspend () -> T): T {
        val key = "${host.lowercase()}/${repository.lowercase()}"
        return locks[key.hashCode() and (locks.size - 1)].withLock { save() }
    }

    /** Re-read durable ownership after acquiring the same lock used by submission.
     * A missing job is an uncertain create. A pause or detached chat retains ownership.
     */
    suspend fun <T> execute(
        host: String,
        repository: String,
        action: String,
        branch: String?,
        pull: Int?,
        claims: suspend () -> List<Claim>,
        blocked: () -> T,
        dispatch: suspend () -> T
    ): T {
        if (action !in branchActions && action !in pullActions) return dispatch()
        if (host.isBlank() || repository.split('/').let { it.size != 2 || it.any(String::isBlank) }) return blocked()
        val target = branch?.trim()?.let { selector ->
            // GitHub accepts owner:branch for a PR head in the same repository.
            // Other fork owners do not identify this repository's saved branch.
            if (action == "create_pull_request" && ':' in selector && selector.substringBefore(':').equals(repository.substringBefore('/'), ignoreCase = true)) {
                selector.substringAfter(':')
            } else {
                selector
            }
        }?.removePrefix("refs/heads/")
        return register(host, repository) {
            val conflict = claims().any { claim ->
                !claim.terminal &&
                    claim.scope == "implement" &&
                    claim.host.equals(host, ignoreCase = true) &&
                    claim.repository.equals(repository, ignoreCase = true) &&
                    when {
                        action in pullActions -> pull == null || claim.pull == null || pull == claim.pull
                        action == "commit_staged_patch" -> true
                        else -> target.isNullOrBlank() || target == claim.branch || target == claim.base
                    }
            }
            if (conflict) blocked() else dispatch()
        }
    }
}
