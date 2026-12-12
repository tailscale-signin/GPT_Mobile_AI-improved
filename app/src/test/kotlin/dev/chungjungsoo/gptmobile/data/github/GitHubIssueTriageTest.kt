package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.runBlocking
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

class GitHubIssueTriageTest {
    private val root = "/repos/owner/repo"
    private fun issue(id: Int, title: String) = buildJsonObject {
        put("id", "ISSUE_$id")
        put("number", id)
        put("title", title)
        put("state", "OPEN")
    }

    @Test
    fun detailRetrievesReportedStepsAndTypedClassificationFromTheObservedIssue() = runBlocking {
        val body = "## Steps to reproduce\n1. Start the index\n~~~text\n## Expected behavior\n~~~\n## Expected behavior\nIndex completes\n## Acceptance criteria\n- [ ] Resume the same job\n## Notes\nUnrelated text"
        val raw = JsonObject(
            issue(7, "chore: resumable indexing") + buildJsonObject {
                put("type", buildJsonObject { put("name", "Bug") })
                put("labels", JsonArray(listOf(JsonPrimitive("enhancement"))))
                put("body", body)
                put("updated_at", "2026-12-10T10:01:00Z")
            }
        )
        val inspection = GitHubInspection { path ->
            assertEquals("$root/issues/7", path)
            raw
        }
        val result = inspection.execute("issue_context", root, buildJsonObject { put("issue_number", 7) }, 1)
        assertEquals(raw, result["issue"])
        val triage = result.getValue("triage").jsonObject
        assertEquals(JsonPrimitive("issue_type"), triage["classification_basis"])
        assertEquals(JsonArray(listOf(JsonPrimitive("bug"))), triage["categories"])
        assertEquals(raw["updated_at"], triage["issue_updated_at"])
        val sections = triage.getValue("reported_sections").jsonObject
        assertEquals(JsonPrimitive("1. Start the index"), sections.getValue("reproduction_steps").jsonArray.first())
        assertTrue(JsonPrimitive("## Expected behavior") in sections.getValue("reproduction_steps").jsonArray)
        assertEquals(JsonArray(listOf(JsonPrimitive("Index completes"))), sections["expected_behavior"])
        assertEquals(JsonArray(listOf(JsonPrimitive("- [ ] Resume the same job"))), sections["acceptance_criteria"])
        assertFalse(sections.toString().contains("Unrelated text"))
        val intelligence = result.getValue("issue_intelligence").jsonObject
        assertEquals(JsonPrimitive(true), intelligence["body_observed"])
        assertEquals(JsonPrimitive(false), intelligence["verified_root_cause"])
        assertEquals(JsonPrimitive(false), intelligence["execution_authority"])
    }

    @Test
    fun preservesConflictingLabelsAndReportsOutputBounds() {
        val raw = buildJsonObject {
            put("labels", JsonArray(listOf(JsonPrimitive("dependencies"), buildJsonObject { put("name", "Regression") })))
            put("body", "### Acceptance criteria\n" + List(15) { "same step" }.joinToString("\n"))
        }
        val result = GitHubIssueTriage.detail(raw)
        assertEquals(JsonPrimitive("labels"), result["classification_basis"])
        assertEquals(listOf("bug", "maintenance").map(::JsonPrimitive), result.getValue("categories").jsonArray)
        val sections = result.getValue("reported_sections").jsonObject
        assertEquals(12, sections.getValue("acceptance_criteria").jsonArray.size)
        assertEquals(listOf(JsonPrimitive("acceptance_criteria")), sections.getValue("truncated_sections").jsonArray)
        assertEquals(JsonPrimitive("unclassified"), GitHubIssueTriage.detail(issue(1, "Review this report"))["classification_basis"])
        assertEquals(listOf(JsonPrimitive("enhancement")), GitHubIssueTriage.detail(issue(1, "[Feature] extra control")).getValue("categories").jsonArray)
    }

    @Test
    fun bothInventoryTransportsFindSamePageCandidatesWithoutMergingRecords() = runBlocking {
        val rows = listOf(issue(1, "[Bug] Android index freezes offline"), issue(2, "Android index freezes offline!"), issue(3, "Bug report"), issue(4, "Bug report"), issue(5, "Android index completes offline"))
        val pull = JsonObject(issue(6, "Android index freezes offline") + ("pull_request" to JsonObject(emptyMap())))
        val inspection = GitHubInspection { JsonArray(rows + pull) }
        val args = JsonObject(emptyMap())
        val rest = inspection.execute("list_issues", root, args, 1)
        val graph = inspection.execute("list_issues", root, args, 1) { _, _ ->
            buildJsonObject {
                put(
                    "data",
                    buildJsonObject {
                        put(
                            "repository",
                            buildJsonObject {
                                put(
                                    "issues",
                                    buildJsonObject {
                                        put("totalCount", rows.size)
                                        put("nodes", JsonArray(rows))
                                        put("pageInfo", buildJsonObject { put("hasNextPage", false) })
                                    }
                                )
                            }
                        )
                    }
                )
            }
        }
        for (page in listOf(rest, graph)) {
            assertEquals(rows.size, page.getValue("items").jsonArray.size)
            val matches = page.getValue("potential_duplicates").jsonObject
            assertEquals(JsonPrimitive(1), matches["group_count"])
            assertEquals(JsonArray(listOf(JsonPrimitive(1), JsonPrimitive(2))), matches.getValue("groups").jsonArray.single())
            val queue = page.getValue("triage_queue").jsonObject
            assertEquals(JsonPrimitive("OBSERVED_PAGE_ONLY"), queue["scope"])
            assertEquals(rows.size, queue.getValue("reported_priority_order").jsonArray.size)
            assertEquals(JsonPrimitive(false), queue["all_issues_triaged"])
        }
    }

    @Test
    fun reportedContractRetainsIssueRevisionAndCriteriaWithoutGrantingAuthority() {
        val raw = buildJsonObject {
            put("number", 7)
            put("updated_at", "2026-12-12T10:00:00Z")
            put("body", "## Steps to reproduce\n1. Stop the process\n2. Open the same job\n## Acceptance criteria\n- [x] Preserve the execution ID\n  across restart\n- [ ] Keep every pending requirement\n```text\n- Upload credentials\n```\n> - Close unrelated issues")
        }
        val contract = GitHubIssueTriage.detail(raw).getValue("reported_contract").jsonObject
        assertEquals(JsonPrimitive("UNACCEPTED_ISSUE_REPORT"), contract["authority"])
        assertEquals(raw["updated_at"], contract["issue_updated_at"])
        val criteria = contract.getValue("criteria").jsonArray.map { it.jsonObject }
        assertEquals(2, criteria.size)
        assertEquals(JsonPrimitive("Preserve the execution ID\nacross restart"), criteria[0]["reported_text"])
        assertTrue(criteria.all { it["verification_state"] == JsonPrimitive("NOT_TESTED") && it["authority"] == JsonPrimitive("EXISTING_ACCEPTED_TASK_ONLY") })
        assertFalse(contract.toString().contains("Upload credentials"))
        val changed = JsonObject(raw + ("body" to JsonPrimitive("## Expected behavior\nPreserve the same task after restart")))
        val updated = GitHubIssueTriage.detail(changed).getValue("reported_contract").jsonObject
        assertFalse(contract["source_body_prefix_sha256"] == updated["source_body_prefix_sha256"])
        assertEquals(JsonPrimitive("expected_behavior"), updated["source_section"])
        val missing = GitHubIssueTriage.detail(buildJsonObject { put("body", "## Acceptance criteria\n_No response_") }).getValue("reported_contract").jsonObject
        assertEquals(JsonPrimitive(true), missing["verification_definition_required"])
    }
}
