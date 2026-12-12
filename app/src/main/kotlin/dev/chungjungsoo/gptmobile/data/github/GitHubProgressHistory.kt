package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.Serializable

/** Compact, caller-scoped history; repeated CI polls cannot consume the preceding source revision. */
@Serializable
data class GitHubProgressHistory(
    val initial: GitHubRepositoryProgressSnapshot? = null,
    val previous: GitHubRepositoryProgressSnapshot? = null,
    val latest: GitHubRepositoryProgressSnapshot? = null
) {
    fun record(snapshot: GitHubRepositoryProgressSnapshot): GitHubProgressHistory {
        require(snapshot.headSha.matches(Regex("[a-fA-F0-9]{40}")) && snapshot.checkedAt >= 0)
        val last = latest ?: return GitHubProgressHistory(initial = snapshot, latest = snapshot)
        if (snapshot.checkedAt < last.checkedAt) return this
        val lastArchitecture = listOfNotNull(last, previous, initial).firstOrNull { it.architecture != null }
        if (!sameSelection(last, snapshot) || lastArchitecture?.let { changedInventory(it, snapshot) } == true) {
            return GitHubProgressHistory(initial = snapshot, latest = snapshot)
        }
        val first = initial ?: last
        val completedFirst = if (first.headSha == snapshot.headSha && first.architecture == null && snapshot.architecture != null) snapshot else first
        if (last.headSha.equals(snapshot.headSha, true)) {
            // The loader may reuse a successfully read immutable ledger at this same head.
            // An absent new-head ledger is never filled with a different revision's values.
            val refreshed = if (snapshot.architecture == null && last.architecture != null) {
                snapshot.copy(architecture = last.architecture, benchmarks = last.benchmarks)
            } else {
                snapshot
            }
            return copy(initial = completedFirst, latest = refreshed)
        }
        val prior = if (last.architecture == null && previous?.architecture != null) previous else last
        return GitHubProgressHistory(initial = completedFirst, previous = prior, latest = snapshot)
    }

    fun advancedRequirements(): List<GitHubProgressRequirement> {
        val current = latest ?: return emptyList()
        val before = previous ?: return emptyList()
        if (!comparableArchitecture(before, current)) return emptyList()
        val prior = before.architecture!!.requirements.associateBy { it.id }
        return current.architecture!!.requirements.filter {
            it.status == "IMPLEMENTATION_IDENTIFIED" && prior[it.id]?.status != "IMPLEMENTATION_IDENTIFIED"
        }
    }

    companion object {
        fun comparableArchitecture(before: GitHubRepositoryProgressSnapshot, after: GitHubRepositoryProgressSnapshot): Boolean {
            val left = before.architecture ?: return false
            val right = after.architecture ?: return false
            return sameSelection(before, after) &&
                left.generation == right.generation &&
                left.baselineSha == right.baselineSha &&
                left.requirements.map { it.id }.toSet() == right.requirements.map { it.id }.toSet()
        }

        private fun changedInventory(before: GitHubRepositoryProgressSnapshot, after: GitHubRepositoryProgressSnapshot): Boolean =
            before.architecture != null && after.architecture != null && !comparableArchitecture(before, after)

        private fun sameSelection(before: GitHubRepositoryProgressSnapshot, after: GitHubRepositoryProgressSnapshot): Boolean =
            before.repository.equals(after.repository, true) &&
                before.ref == after.ref &&
                before.pullRequest?.number == after.pullRequest?.number &&
                before.pullRequest?.headRepository.equals(after.pullRequest?.headRepository, true)
    }
}
