package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubAgentNotebookTest {
    private val head = "b".repeat(40)

    private fun row(id: String, role: String, state: String = "REPORTED", index: Int = 3) =
        Json.parseToJsonElement(
            """{"id":"$id","role":"$role","state":"$state","head_sha":"$head","index":$index,"observations":2,"failures":1,"handoffs":["builder","untrusted"]}"""
        ).jsonObject

    @Test fun allRolesHaveIndependentGoalsAndOrderedSteps() {
        val roles = GitHubAgentRole.entries
        assertEquals(10, roles.map { it.goal }.distinct().size)
        assertTrue(roles.all { it.tasks.distinct().size == 3 })
        val rows = listOf(row("regression reviewer", "reviewer"), row("patch reviewer", "reviewer", "REJECTED", 2), row("builder", "builder"))
        val agents = GitHubAgentNotebook.records(rows, head, true)
        assertEquals(3, agents.size)
        assertNull(agents.first().notebook?.next)
        assertEquals("Report issues by path", agents[1].notebook?.next)
        assertEquals("Needs recovery", agents[1].status)
        assertEquals(listOf("Builder"), agents[1].notebook?.handoffs)
        assertTrue(agents.none { it.status.contains("verified", true) })
    }

    @Test fun staleOrConflictingRecordsNeverGrantCurrentWork() {
        val doctor = row("CI debugger", "doctor")
        assertNull(GitHubAgentNotebook.records(listOf(doctor), "c".repeat(40), true).single().notebook)
        assertNull(GitHubAgentNotebook.records(listOf(doctor), head, false).single().notebook)
        assertNull(GitHubAgentNotebook.records(listOf(row("CI debugger", "doctor", "STALE")), head, true).single().notebook)
        assertTrue(GitHubAgentNotebook.records(listOf(doctor, doctor), head, true).isEmpty())
        assertTrue(GitHubAgentNotebook.records(listOf(row("CI debugger", "lead")), head, true).isEmpty())
        assertTrue(GitHubAgentNotebook.records(listOf(row("reviewer", "reviewer", "APPROVED")), head, true).isEmpty())
        assertTrue(GitHubAgentNotebook.records(listOf(row("reviewer", "reviewer", index = 8)), head, true).isEmpty())
    }

    @Test fun suggestedFocusNeverAddsUnacceptedRequirements() {
        val row = JsonObject(row("builder", "builder") + ("focus_ids" to JsonArray(listOf(JsonPrimitive("r1"), JsonPrimitive("foreign")))))
        val result = GitHubAgentNotebook.records(listOf(row), head, true, accepted = setOf("r1"))
        assertEquals(listOf("r1"), result.single().notebook?.focus)
    }

    @Test fun activeRequiresAFreshDispatch() {
        val rows = listOf(row("design reviewer", "designer", "DISPATCHED", 1))
        assertEquals("Active", GitHubAgentNotebook.records(rows, head, true, live = true).single().status)
        assertEquals("Last observed", GitHubAgentNotebook.records(rows, head, true).single().status)
        assertNull(GitHubAgentNotebook.records(rows, head, false, live = true).single().notebook)
    }

    @Test fun stagedReviewIsOptInBoundedAndNeverReplayed() = runBlocking {
        val reserved = mutableMapOf<String, JsonObject>()
        suspend fun claim(stage: String, incremental: Boolean): String? {
            val slot = GitHubReviewStages.available("task", stage, incremental) { reserved[it] } ?: return null
            reserved[slot] = JsonObject(mapOf("stage" to JsonPrimitive(stage)))
            return slot
        }
        assertEquals("task", claim("first", false))
        assertNull(claim("next", false))
        assertNull(claim("first", true))
        assertEquals("task:revision:2", claim("next", true))
        assertNull(claim("next", true))
        assertEquals("task:revision:3", claim("third", true))
        assertNull(claim("fourth", true))
    }

    @Test fun selectChecksFromPathsWithoutIncludingPatchText() {
        val excerpt = Json.parseToJsonElement("""{"path":"app/ui/AuthRenderScreen.kt","after":"private contents"}""")
        val focus = GitHubReviewStages.focus(JsonArray(listOf(excerpt)))
        assertTrue(focus.contains(GitHubAgentRole.DESIGNER.goal))
        assertTrue(focus.contains(GitHubAgentRole.PERFORMANCE.goal))
        assertTrue(focus.contains(GitHubAgentRole.SECURITY.goal))
        assertFalse(focus.contains("private contents"))
        assertEquals(GitHubAgentRole.REVIEWER.assignment(), GitHubReviewStages.focus(JsonArray(emptyList())))
    }
}
