package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubReadDependencyEvidenceTest {
    private val sha = "a".repeat(40)
    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject
    private fun receipt(id: String, tool: String, action: String, result: String) = json("""{"receipt_id":"$id","binding":"task","repository":"o/r","trusted":true,"success":true,"tool":"$tool","arguments":{"action":"$action"},"result":$result}""")
    private val source = receipt("selected", "github_context", "status", """{"branch":"main","commit_sha":"$sha"}""")

    @Test fun readySelectorsRetainExactSupplyingReceiptsAcrossRestart() {
        val pr = receipt("pull-list", "github_pr", "list", """{"pull_requests":[{"number":42,"head":{"sha":"${"b".repeat(40)}"}}]}""")
        val recipe = json("""{"tool":"github_pr","arguments":{"action":"headers","pull_number":42,"expected_head_sha":"${"b".repeat(40)}"}}""")
        val records = mapOf("source" to source, "pr" to pr)
        val resolved = GitHubReadDependencyEvidence.resolve(recipe, records)
        assertEquals(JsonPrimitive(2), resolved["resolved_count"])
        assertTrue(resolved.getValue("inputs").jsonArray.all { it.jsonObject["source_receipt_id"] == JsonPrimitive("pull-list") })
        assertEquals(resolved, GitHubReadDependencyEvidence.resolve(json(recipe.toString()), records.mapValues { json(it.value.toString()) }))
    }

    @Test fun issueAndPullNumbersAndForeignRepositoriesAreNotInterchangeable() {
        val pr = receipt("pull", "github_pr", "list", """{"items":[{"number":42}]}""")
        val issue = receipt("issue", "github_issue", "list", """{"issues":[{"number":42,"pull_request":true}]}""")
        val foreign = JsonObject(receipt("foreign", "github_issue", "list", """{"issues":[{"number":42}]}""") + ("repository" to JsonPrimitive("o/foreign")))
        val recipe = json("""{"tool":"github_issue","arguments":{"action":"context","issue_number":42}}""")
        assertEquals(JsonPrimitive(0), GitHubReadDependencyEvidence.resolve(recipe, mapOf("source" to source, "pull" to pr, "issue" to issue, "foreign" to foreign))["resolved_count"])
    }

    @Test fun runJobTagAndPinnedRevisionInputsComeFromTheirTypedInventories() {
        val records = mapOf(
            "source" to source,
            "runs" to receipt("runs", "github_ci", "runs", """{"workflow_runs":[{"id":10,"head_sha":"$sha"}]}"""),
            "jobs" to receipt("jobs", "github_ci", "jobs", """{"jobs":[{"id":11}]}"""),
            "tags" to receipt("tags", "github_release", "tags", """{"tags":[{"name":"v1"}]}""")
        )
        val run = GitHubReadDependencyEvidence.resolve(json("""{"tool":"github_ci","arguments":{"action":"logs","run_id":10,"job_id":11,"commit_sha":"$sha","expected_head_sha":"$sha"}}"""), records)
        assertEquals(JsonPrimitive(4), run["resolved_count"])
        val tag = GitHubReadDependencyEvidence.resolve(json("""{"tool":"github_release","arguments":{"action":"tag","tag_name":"v1"}}"""), records)
        assertEquals(JsonPrimitive("tags"), tag.getValue("inputs").jsonArray.single().jsonObject["source_receipt_id"])
    }

    @Test fun nestedRangeSelectorsRetainPathAndBlobProvenanceWithoutBorrowingOtherIdTypes() {
        val blob = "b".repeat(40)
        val search = receipt("search", "github_search", "search", """{"commit_sha":"$sha","items":[{"path":"src/A.kt","sha":"$blob"}]}""")
        val records = mapOf("source" to source, "search" to search, "jobs" to receipt("jobs", "github_ci", "jobs", """{"items":[{"id":10}]}"""))
        val ranges = GitHubReadDependencyEvidence.resolve(json("""{"tool":"github_read","arguments":{"action":"ranges","commit_sha":"$sha","ranges":[{"path":"src/A.kt","start_line":1,"end_line":20,"expected_blob_sha":"$blob"}]}}"""), records)
        assertEquals(JsonPrimitive(3), ranges["resolved_count"])
        val paths = ranges.getValue("inputs").jsonArray.filter { it.jsonObject["source_receipt_id"] == JsonPrimitive("search") }
        assertEquals(setOf(JsonPrimitive("ranges[0].path"), JsonPrimitive("ranges[0].expected_blob_sha")), paths.map { it.jsonObject["parameter"] }.toSet())
        assertEquals(JsonPrimitive(0), GitHubReadDependencyEvidence.resolve(json("""{"tool":"github_ci","arguments":{"action":"run","run_id":10}}"""), records)["resolved_count"])
    }
}
