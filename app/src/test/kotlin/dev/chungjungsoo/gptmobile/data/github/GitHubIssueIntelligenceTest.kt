package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubIssueIntelligenceTest {
    private fun issue(id: Int, body: String = "", vararg labels: String, state: String = "open") = buildJsonObject {
        put("number", id)
        put("title", "Reported failure $id")
        put("state", state)
        put("body", body)
        put("labels", JsonArray(labels.map(::JsonPrimitive)))
    }

    @Test
    fun prioritiesUseExplicitLabelsAndRetainUnknownDependencyStates() {
        val rows = listOf(
            issue(1, "Blocked by #2", "P0"),
            issue(2, "", "priority: high"),
            issue(3, "Depends on #4", "P2"),
            issue(4, state = "closed"),
            issue(5, "Requires issue elsewhere/repo#4", "P1"),
            issue(6, "Depends on #999", "P0"),
            issue(7, "Critical P0 total outage", "bug")
        )
        val result = GitHubIssueIntelligence.inventory(rows, "owner/repo")
        val order = result.getValue("reported_priority_order").jsonArray.map { it.jsonObject }
        assertEquals(listOf(2, 3, 4, 7, 1, 6, 5).map(::JsonPrimitive), order.map { it["issue_number"] })
        assertFalse(order.single { it["issue_number"] == JsonPrimitive(7) }.containsKey("reported_priority_rank"))
        assertEquals(JsonPrimitive("DEPENDENCY_REVIEW_REQUIRED"), order.single { it["issue_number"] == JsonPrimitive(5) }["readiness"])
        assertEquals(JsonPrimitive(0), order.single { it["issue_number"] == JsonPrimitive(3) }["unresolved_reported_dependencies"])
        assertEquals(JsonPrimitive(false), result["all_issues_triaged"])
        assertEquals(JsonPrimitive(false), result["execution_authority"])
    }

    @Test
    fun sharedFailureSignaturesStayCandidatesAndNeverConsolidateIssues() {
        val rows = listOf(
            issue(1, "Error code: CONTEXT_CAPACITY_EXCEEDED\nException: java.lang.IllegalStateException"),
            issue(2, "Error code: `CONTEXT_CAPACITY_EXCEEDED`"),
            issue(3, "The report mentions CONTEXT_CAPACITY_EXCEEDED, but has no declared code"),
            issue(4, "Error code: A_DIFFERENT_FAILURE")
        )
        val result = GitHubIssueIntelligence.inventory(rows, "owner/repo")
        assertEquals(4, result.getValue("reported_priority_order").jsonArray.size)
        val group = result.getValue("shared_failure_candidates").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive("CONTEXT_CAPACITY_EXCEEDED"), group["reported_signature"])
        assertEquals(JsonArray(listOf(JsonPrimitive(1), JsonPrimitive(2))), group["issue_numbers"])
        assertEquals(JsonPrimitive(false), group["same_root_cause_verified"])
        assertFalse(result.toString().contains("close_issue"))
    }

    @Test
    fun quotedDependenciesAndMalformedIssueIdsCannotChangeTheQueue() {
        val quoted = "```text\nBlocked by #22\n```\n> Depends on #33\nDepends on #2 and owner/repo#3"
        val detail = GitHubIssueIntelligence.detail(issue(1, quoted), "owner/repo")
        assertEquals(listOf(JsonPrimitive(2), JsonPrimitive(3)), detail.getValue("reported_dependencies").jsonArray.map { it.jsonObject["issue_number"] })
        val malformed = JsonObject(issue(4) + ("number" to JsonPrimitive("4")))
        val pull = JsonObject(issue(5) + ("pull_request" to JsonObject(emptyMap())))
        val duplicated = listOf(issue(6, state = "closed"), issue(6, state = "open"))
        val result = GitHubIssueIntelligence.inventory(listOf(issue(1), malformed, pull) + duplicated, "owner/repo")
        assertEquals(listOf(JsonPrimitive(1)), result.getValue("reported_priority_order").jsonArray.map { it.jsonObject["issue_number"] })
        assertEquals(listOf(JsonPrimitive(6)), result.getValue("ambiguous_issue_numbers").jsonArray)
    }

    @Test
    fun missingFieldsAndCyclicDependenciesStayUnverified() {
        val sparse = buildJsonObject {
            put("number", 8)
            put("title", "P0 crash")
        }
        val result = GitHubIssueIntelligence.inventory(listOf(issue(1, "Depends on #2"), issue(2, "Depends on #1"), sparse), "owner/repo")
        val rows = result.getValue("reported_priority_order").jsonArray.map { it.jsonObject }
        assertTrue(rows.filter { it["issue_number"] != JsonPrimitive(8) }.all { it["readiness"] == JsonPrimitive("DEPENDENCY_REVIEW_REQUIRED") })
        val missing = rows.first()
        assertEquals(JsonPrimitive(8), missing["issue_number"])
        assertEquals(JsonPrimitive(false), missing["body_observed"])
        assertEquals(JsonPrimitive(false), missing["labels_observed"])
        assertFalse(missing.containsKey("reported_priority_rank"))
    }

    @Test
    fun immutableSourceLinksRetainTheirOriginAndDoNotBecomeVerifiedSourceReads() {
        val sha = "a".repeat(40)
        val text = """
            https://github.com/owner/repo/blob/$sha/app/Main.kt#L12-L18
            https://github.com/owner/repo/blob/main/app/Mutable.kt#L12
            https://github.com/owner/repo/blob/$sha/app/Reversed.kt#L18-L12
            https://example.invalid/owner/repo/blob/$sha/app/Untrusted.kt#L8
        """.trimIndent()
        val details = GitHubIssueIntelligence.detail(issue(1, text), "owner/repo")
        val refs = details.getValue("reported_source_locations").jsonArray.map { it.jsonObject }
        assertEquals(2, refs.size)
        assertTrue(refs.all { it["commit_sha"] == JsonPrimitive(sha) && it["source_read_verified"] == JsonPrimitive(false) && it["origin_verified"] == JsonPrimitive(false) })
        assertEquals(JsonPrimitive("app/Main.kt"), refs.first()["path"])
        assertEquals(JsonPrimitive(18), refs.first()["last_line"])
    }

    @Test
    fun boundedProjectionsKeepTruncationAndOmittedDependenciesVisible() {
        val text = (2..20).joinToString("\n") { "Depends on #$it" }
        val rows = listOf(issue(1, text)) + (2..20).map { issue(it, state = "closed") }
        val projection = GitHubIssueIntelligence.inventory(rows, "owner/repo").getValue("reported_priority_order").jsonArray.map { it.jsonObject }.single { it["issue_number"] == JsonPrimitive(1) }
        assertEquals(JsonPrimitive(true), projection["reported_dependencies_truncated"])
        assertEquals(JsonPrimitive("DEPENDENCY_REVIEW_REQUIRED"), projection["readiness"])
        assertEquals(12, GitHubIssueIntelligence.detail(rows.first(), "owner/repo").getValue("reported_dependencies").jsonArray.size)
        val longBody = issue(21, "x".repeat(33_000))
        assertEquals(JsonPrimitive(true), GitHubIssueIntelligence.detail(longBody, "owner/repo")["body_truncated"])
        val many = GitHubIssueIntelligence.inventory((1..120).map { issue(it) }, "owner/repo")
        assertEquals(JsonPrimitive(true), many["input_truncated"])
        assertEquals(100, many.getValue("reported_priority_order").jsonArray.size)
    }

    @Test
    fun impactAndRiskLabelsBreakPriorityTiesWithoutInventingVerifiedImpact() {
        val rows = listOf(
            issue(1, "", "P1"),
            issue(2, "", "P1", "regression"),
            issue(3, "", "P1", "security"),
            issue(4, "", "P0", "performance"),
            issue(5, "security outage data loss", "bug"),
            issue(6, "Depends on #999", "P0", "data-loss")
        )
        val queue = GitHubIssueIntelligence.inventory(rows, "owner/repo").getValue("reported_priority_order").jsonArray.map { it.jsonObject }
        assertEquals(listOf(4, 3, 2, 1, 5, 6).map(::JsonPrimitive), queue.map { it["issue_number"] })
        assertEquals(JsonArray(listOf(JsonPrimitive("SECURITY"))), queue[1]["reported_impacts"])
        assertFalse(queue.single { it["issue_number"] == JsonPrimitive(5) }.containsKey("reported_risk_rank"))
        val risk = GitHubIssueIntelligence.detail(rows[2], "owner/repo").getValue("reported_risk").jsonObject
        assertEquals(JsonPrimitive(false), risk["impact_or_exploit_verified"])
    }

    @Test
    fun assignedRootCausesRequireAnUnambiguousRepositoryLabelAndSurviveRetention() {
        val rows = listOf(
            issue(5, "", "Root Cause: Retry-Budget"),
            issue(2, "", "root-cause/retry-budget"),
            issue(9, "root-cause: retry-budget"),
            issue(7, "", "root-cause: retry-budget", "root-cause: network"),
            issue(8, "", "root-cause: other")
        )
        val saved = rows.map { JsonObject(it + ("issue_intelligence" to GitHubIssueIntelligence.detail(it, "owner/repo"))) }
        val live = GitHubIssueIntelligence.inventory(rows, "owner/repo")
        val retained = GitHubIssueIntelligence.retainedInventory(saved, "owner/repo")
        val groups = live.getValue("assigned_root_cause_groups").jsonArray
        assertEquals(groups, retained["assigned_root_cause_groups"])
        val group = groups.single().jsonObject
        assertEquals(JsonPrimitive("retry-budget"), group["cause"])
        assertEquals(JsonArray(listOf(JsonPrimitive(2), JsonPrimitive(5))), group["issue_numbers"])
        assertEquals(JsonPrimitive(false), group["execution_authority"])
        assertEquals(JsonPrimitive(false), group["independently_verified"])
    }
}
