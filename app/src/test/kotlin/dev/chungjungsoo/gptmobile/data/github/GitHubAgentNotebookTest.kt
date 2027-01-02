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
        assertEquals("Report issues by path and risk", agents[1].notebook?.next)
        assertEquals("Needs recovery", agents[1].status)
        assertEquals(listOf("Builder"), agents[1].notebook?.handoffs)
        assertTrue(agents.none { it.status.contains("verified", true) })
    }

    @Test fun reviewSpecialtiesStayBoundToTheirOwnInstanceAndLegacyRecordsKeepTheirOriginalSteps() {
        fun reviewer(id: String, focus: String) =
            JsonObject(row(id, "reviewer", "DISPATCHED", 1) + ("review_focus" to JsonPrimitive(focus)))
        val patch = reviewer("patch reviewer", "patch")
        val regression = reviewer("regression reviewer", "regression")
        val board = GitHubAgentNotebook.records(listOf(row("reviewer", "reviewer"), patch, regression), head, true)
        assertEquals(3, board.map { requireNotNull(it.notebook).goal }.distinct().size)
        assertEquals(9, board.flatMap { requireNotNull(it.notebook).tasks }.distinct().size)
        assertEquals("Check missing and unrelated changes", board[1].notebook?.next)
        assertEquals("Trace failures and recovery", board[2].notebook?.next)
        assertNull(GitHubAgentNotebook.parse(reviewer("reviewer", "patch"), emptyList()))
        assertNull(GitHubAgentNotebook.parse(reviewer("patch reviewer", "regression"), emptyList()))
        assertNull(GitHubAgentNotebook.parse(reviewer("patch reviewer", "untrusted"), emptyList()))
        assertEquals(GitHubAgentRole.REVIEWER.goal, GitHubAgentNotebook.parse(row("patch reviewer", "reviewer"), emptyList())?.goal)
    }

    @Test fun recentHistoryIsBoundedAndRecoveryClearsRetryAdvice() {
        val reviewer = row("regression reviewer", "reviewer")
        val history = JsonArray(listOf(JsonPrimitive("FAILED"), JsonPrimitive("REPORTED")))
        val current = JsonObject(reviewer + ("recent_states" to history))
        val book = requireNotNull(GitHubAgentNotebook.parse(current, emptyList()))
        assertEquals(listOf("Failed", "Reported"), book.recent)
        assertTrue(book.memory.contains("Recovered"))
        assertFalse(book.memory.contains("retrying"))
        val unsafe = JsonObject(reviewer + ("recent_states" to JsonArray(listOf(JsonPrimitive("server prose")))))
        assertNull(GitHubAgentNotebook.parse(unsafe, emptyList()))
        val excessive = JsonObject(reviewer + ("recent_states" to JsonArray(List(4) { JsonPrimitive("FAILED") })))
        assertTrue(GitHubAgentNotebook.parse(excessive, emptyList())!!.recent.isEmpty())
        val recipient = JsonObject(row("reviewer", "reviewer") + ("handoffs" to JsonArray(listOf(JsonPrimitive("regression reviewer"), JsonPrimitive("patch reviewer")))))
        val patch = row("patch reviewer", "reviewer")
        val inbox = GitHubAgentNotebook.records(listOf(recipient, current, patch), head, true).first().notebook!!.handoffs
        assertEquals(listOf("Reviewer · Regression", "Reviewer · Patch"), inbox)
        val stale = GitHubAgentNotebook.records(listOf(current), "c".repeat(40), true).single()
        assertNull(stale.notebook)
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

    @Test fun commonDesignPathsIncludeTheDesignPassWithoutMatchingUnrelatedSource() {
        for (path in listOf("ui/Card.kt", "src/components/Card.vue", "SettingsDialog.kt", "styles/spacing.xml", "Button.jsx", "AppView.swift")) {
            val focus = GitHubReviewStages.focus(JsonArray(listOf(JsonObject(mapOf("path" to JsonPrimitive(path))))))
            assertTrue(path, focus.contains(GitHubAgentRole.DESIGNER.goal))
            assertTrue(focus.contains("RTL"))
        }
        val ordinary = GitHubReviewStages.focus(JsonArray(listOf(JsonObject(mapOf("path" to JsonPrimitive("core/Value.kt"))))))
        assertEquals(GitHubAgentRole.REVIEWER.assignment(), ordinary)
    }

    @Test fun teamProtocolRequiresOptInAndExactSupportThroughFirstDispatch() {
        for (version in listOf(0, 1, 2)) {
            for (enabled in listOf(false, true)) {
                val supported = enabled && version == 1
                assertEquals(if (supported) 1 else null, GitHubTeamProtocol.negotiate(true, enabled, version))
                assertNull(GitHubTeamProtocol.negotiate(false, enabled, version))
                assertTrue(GitHubTeamProtocol.permits(null, enabled, version))
                assertEquals(supported, GitHubTeamProtocol.permits(1, enabled, version))
                assertFalse(GitHubTeamProtocol.permits(2, enabled, version))
            }
        }
    }

    @Test fun namedWorkersUseTheirAdmittedSpecialtyAndIgnorePeerOrConflictingRecords() {
        val roles = mapOf(
            "planner" to "lead",
            "reviewer" to "reviewer",
            "retrieval" to "scout",
            "investigator" to "scout",
            "editor" to "builder",
            "implementation worker" to "builder",
            "test worker" to "test"
        )
        for ((worker, role) in roles) {
            val record = row("local", role, "WORKING", 1)
            val book = requireNotNull(GitHubAgentNotebook.worker(record, worker, listOf("peer")))
            assertEquals(role, book.role.name.lowercase())
            assertEquals("Step 2 of 3", book.stepLabel)
            assertEquals(listOf("peer"), book.handoffs)
            assertNull(GitHubAgentNotebook.worker(record, "unknown", emptyList()))
            assertNull(GitHubAgentNotebook.worker(record, if (role == "test") "editor" else "test worker", emptyList()))
        }
        val patch = JsonObject(row("patch reviewer", "reviewer") + ("review_focus" to JsonPrimitive("patch")))
        assertNull(GitHubAgentNotebook.worker(patch, "reviewer", emptyList()))
        assertNull(GitHubAgentNotebook.worker(row("done", "lead"), "planner", emptyList())?.stepLabel)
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
