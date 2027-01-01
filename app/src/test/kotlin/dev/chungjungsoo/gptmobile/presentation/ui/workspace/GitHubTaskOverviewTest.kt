package dev.chungjungsoo.gptmobile.presentation.ui.workspace

import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubTaskOverviewTest {
    private val run = AgentRun("run", 13, 2, 3, "profile", "provider", "model", AgentRunStatus.RUNNING)
    private val snapshot get() = GitHubWorkflowSnapshot(
        run.runId, "Working", GitHubAcceptanceStatus.NOT_TESTED, emptyList(), emptyList(), emptyList(), 0,
        true, null, false, null, emptyList(), "Saved results remain available."
    )

    @Test fun boundTaskShowsTheAcceptedRepositoryBranchAndCommit() {
        val overview = requireNotNull(GitHubTaskOverview.project(target(), run, snapshot, null))
        assertEquals("owner/repository", overview.repository)
        assertEquals("PR #42 · fix/accepted", overview.target)
        assertEquals("a".repeat(40), overview.commit)
        assertTrue(overview.working)
    }

    @Test fun unresolvedLatestSelectionCannotDisplayTheOldWorkspaceHead() {
        val overview = requireNotNull(GitHubTaskOverview.project(target("AWAITING_PULL_SELECTION"), run, snapshot, null))
        assertEquals("Selecting the latest PR…", overview.target)
        assertNull(overview.commit)
        assertTrue(overview.selecting)
        assertEquals("Confirm the newest eligible PR from its complete inventory.", overview.next)
    }

    @Test fun firstUnverifiedRequirementWinsOverAContradictoryRetainedSuggestion() {
        val criteria = listOf(
            GitHubAcceptanceItem("Inspect source", GitHubAcceptanceStatus.PASS, "Retained proof"),
            GitHubAcceptanceItem("Run the regression", GitHubAcceptanceStatus.NOT_TESTED, "No test receipt", "Execute the requested regression.")
        )
        val verification = buildJsonObject { put("next_requirement", buildJsonObject { put("requirement", "Everything is complete") }) }
        val overview = requireNotNull(GitHubTaskOverview.project(target(), run, snapshot.copy(criteria = criteria), verification))
        assertEquals("Run the regression", overview.requirement)
        assertEquals("Execute the requested regression.", overview.next)
    }

    @Test fun waitsAndRecoveryDoNotAppearAsActiveWorkOrFinishedVerification() {
        for (state in listOf(AgentRunStatus.WAITING_MEMORY, AgentRunStatus.WAITING_PROVIDER_LIMIT, AgentRunStatus.BLOCKED, AgentRunStatus.COMPLETED)) {
            val saved = run.copy(status = state)
            val view = requireNotNull(GitHubTaskOverview.project(target(), saved, snapshot, null))
            assertFalse(state, view.working)
            assertFalse(state, view.next.contains("All requested requirements are verified"))
        }
        val blocked = snapshot.copy(reconciliationRequired = true, acceptance = GitHubAcceptanceStatus.PASS)
        assertEquals("Review the saved operation before continuing.", GitHubTaskOverview.next(blocked))
        assertFalse(requireNotNull(GitHubTaskOverview.project(target(), run, blocked, null)).working)
    }

    @Test fun invalidOrMismatchedTargetCannotBecomeAHeader() {
        for ((key, value) in listOf("binding" to JsonPrimitive("wrong"), "request_digest" to JsonPrimitive("wrong"), "execution_authority" to JsonPrimitive(true), "repository" to JsonPrimitive("https://example.com/repo"))) {
            assertNull(key, GitHubTaskOverview.project(JsonObject(target() + (key to value)), run, snapshot, null))
        }
        assertNull(GitHubTaskOverview.project(target(), run, snapshot, buildJsonObject { put("binding", "c".repeat(64)) }))
    }

    private fun target(state: String = "BOUND") = buildJsonObject {
        put("schema", "github.task-target.v1")
        put("repository", "owner/repository")
        put("binding", "b".repeat(64))
        put("request_digest", "c".repeat(64))
        put("execution_authority", false)
        put("state", state)
        put("branch", "fix/accepted")
        put("pull_number", 42)
        put("head_sha", "a".repeat(40))
    }
}
