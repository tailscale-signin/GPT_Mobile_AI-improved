package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** A saved test mode limits coverage; selecting it never grants mutation authority. */
internal enum class GitHubIntegrationTestMode(val token: String) {
    READ_ONLY("read-only"),
    FIXTURE("fixture"),
    MUTATION("mutation"),
    PROTECTED_RESOURCE("protected-resource");

    val marker: String get() = "[github-integration-mode:$token]"

    companion object {
        private val marker = Regex("^\\[github-integration-mode:([^]\\r\\n]+)]$")

        fun metadataLine(line: String): Boolean = marker.matches(line.trim()) ||
            GitHubChecklistScope.paginationMetadataLine(line) ||
            GitHubRepresentativeScope.metadataLine(line) ||
            GitHubIntegrationExecutionMode.entries.any { it.marker == line }

        /** Unmarked saved tasks keep their accepted scope. Conflicting new selections fail closed. */
        fun selected(task: String): GitHubIntegrationTestMode? {
            val values = GitHubRequestMaterial.prose(task).lineSequence().map(String::trim).mapNotNull { marker.matchEntire(it)?.groupValues?.get(1) }.toSet()
            if (values.isEmpty()) return null
            return if (values.size == 1) entries.firstOrNull { it.token == values.single() } ?: READ_ONLY else READ_ONLY
        }

        /** Called only when accepting a new task; legacy contracts retain their original scope. */
        fun newlyAccepted(task: String): GitHubIntegrationTestMode? {
            val request = GitHubTaskContinuity.request(task)
            return if (GitHubTestChecklist.integration(request)) selected(request) ?: READ_ONLY else null
        }

        /** The saved mode is a separate scope field. Original request bytes and their digest stay immutable. */
        fun effectiveTask(task: String, contract: JsonObject?): String {
            val value = (contract?.get("integration_test_mode") as? JsonPrimitive)?.contentOrNull
            val mode = value?.let { entries.firstOrNull { it.name == value } ?: READ_ONLY }
            val effective = if (mode == null || selected(task) == mode) task else "$task\n\n${mode.marker}"
            return GitHubChecklistScope.effectivePagination(effective, contract)
        }

        fun lane(tool: String, action: String, read: Boolean): GitHubIntegrationTestMode = when {
            read -> READ_ONLY
            GitHubSelfTestFixtures.supports(tool, action) -> FIXTURE
            action == "merge" || tool.githubOperationFamily() == "github_repository" && action in setOf("delete", "delete_repository", "transfer", "archive") -> PROTECTED_RESOURCE
            else -> MUTATION
        }

        fun exclusion(task: String, lane: GitHubIntegrationTestMode): String? = when (selected(task)) {
            READ_ONLY -> if (lane != READ_ONLY) "EXCLUDED_BY_READ_ONLY_MODE" else null
            FIXTURE -> if (lane !in setOf(READ_ONLY, FIXTURE)) "EXCLUDED_NO_SUPPORTED_FIXTURE_LIFECYCLE" else null
            MUTATION -> if (lane == PROTECTED_RESOURCE) "EXCLUDED_PROTECTED_RESOURCE_MODE_REQUIRED" else null
            PROTECTED_RESOURCE, null -> null
        }

        /** Exact-mutation modes require their concrete approval; fixture auto-approval cannot replace it. */
        fun automaticFixturePolicyAllowed(task: String): Boolean = selected(task) in setOf(null, FIXTURE)
    }
}
