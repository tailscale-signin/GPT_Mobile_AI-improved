package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The short answer of a read must survive beside the large inventories that support it. */
class GitHubDecisionEvidenceTest {
    @Test fun aLargePullRequestKeepsItsReviewDecision() {
        val context = pullContext()
        assertTrue(context.toString().length > 50_000)
        val saved = GitHubEvidenceProjection.receipt(receipt("context", """{"action":"context","pull_number":9,"include_health":true}""", context, 2))
        assertTrue(saved.getValue("result").toString().length < 40_000)
        val decision = saved.getValue("result").jsonObject.getValue("merge_health").jsonObject
        assertEquals(context.getValue("merge_health"), decision)
        val list = receipt("list", """{"action":"list","state":"open","per_page":100,"page":1}""", json("""{"pull_requests":[{"number":9,"state":"open","head":{"sha":"$HEAD"},"base":{"sha":"$BASE"}}],"page":1,"per_page":100,"has_more":false,"complete":true}"""), 1)
        val inventory = GitHubStatusEvidence.reviews(linkedMapOf("list" to list, "context" to saved), NOW, 0)
        assertTrue(inventory.pending.toString(), inventory.complete)
        assertEquals(setOf("list", "context"), inventory.receiptIds)
    }

    @Test fun aDecisionForAnotherRevisionStillDoesNotCount() {
        val moved = JsonObject(pullContext() + ("merge_health" to json("""{"state":"BLOCKED","headSha":"${"d".repeat(40)}","baseSha":"$BASE","review":"APPROVED"}""")))
        val saved = GitHubEvidenceProjection.receipt(receipt("context", """{"action":"context","pull_number":9,"include_health":true}""", moved, 2))
        val list = receipt("list", """{"action":"list","state":"open","per_page":100,"page":1}""", json("""{"pull_requests":[{"number":9,"state":"open","head":{"sha":"$HEAD"},"base":{"sha":"$BASE"}}],"page":1,"per_page":100,"has_more":false,"complete":true}"""), 1)
        assertFalse(GitHubStatusEvidence.reviews(linkedMapOf("list" to list, "context" to saved), NOW, 0).complete)
    }

    @Test fun oneLargeSiblingNeverUsesUpTheBudgetOfTheSmallOnes() {
        val rows = JsonArray((1..400).map { json("""{"text":"${"x".repeat(200)} $it"}""") })
        val source = buildJsonObject {
            put("inventory", rows)
            put("job_state", "completed")
            put("answer", json("""{"decision":"READY"}"""))
        }
        val kept = GitHubEvidenceProjection.result(source).jsonObject
        assertEquals(source["job_state"], kept["job_state"])
        assertEquals(source["answer"], kept["answer"])
        // Values stay exact or are omitted, and an admitted record keeps its position.
        val inventory = kept.getValue("inventory") as JsonArray
        inventory.forEachIndexed { index, row -> if (row != JsonNull && (row as JsonObject).isNotEmpty()) assertEquals(rows[index], row) }
        assertEquals(source, GitHubEvidenceProjection.result(source, maxBytes = 1024 * 1024).jsonObject.let { JsonObject(it + ("inventory" to rows)) })
    }

    @Test fun aPullRequestSideKeepsItsIdentityWithoutTheRepositoryLinks() {
        val pull = GitHubPullSides.compact(pullContext().getValue("pull_request").jsonObject)
        val head = pull.getValue("head").jsonObject
        assertEquals(JsonPrimitive(HEAD), head["sha"])
        assertEquals(JsonPrimitive("topic"), head["ref"])
        assertEquals(JsonPrimitive("owner/repo"), head.getValue("repo").jsonObject["full_name"])
        assertEquals(json("""{"login":"owner","id":7,"type":"User"}"""), head["user"])
        assertNull(head.getValue("repo").jsonObject["archive_url"])
        assertEquals(JsonPrimitive(9), pull["number"])
        val missing = json("""{"number":9,"head":null}""")
        assertEquals(missing, GitHubPullSides.compact(missing))
    }

    @Test fun aLargeChangeKeepsItsReportedFileCountWithoutReadingTheNames() {
        assertNull(GitHubPrQualification.countedFiles(null))
        assertNull(GitHubPrQualification.countedFiles(300))
        val counted = requireNotNull(GitHubPrQualification.countedFiles(8938))
        assertEquals(8938, counted.total)
        val none = GitHubPrQualification.Feed("empty", emptyList(), 0)
        val feeds = mapOf("checks" to none, "statuses" to none, "workflows" to none, "reviews" to none)
        fun reason(files: GitHubPrQualification.Feed, checks: GitHubPrQualification.Feed = none) =
            GitHubPrQualification.report(HEAD, BASE, feeds + ("files" to files) + ("checks" to checks), policy(), none)
        val large = reason(counted)
        assertEquals(JsonPrimitive(false), large["inventory_complete"])
        // The names cannot change a merge decision, so their absence is not reported as an unverified check.
        assertEquals(reason(none)["reason"], large["reason"])
        val partial = reason(counted, GitHubPrQualification.Feed("partial", emptyList(), 3, 2, "REQUEST_FAILED"))
        assertEquals(JsonPrimitive("Merge rules retrieved. Some checks or review details still need verification."), partial["reason"])
    }

    private fun policy() = json(
        """{"branch":{"name":"main","commit":{"sha":"$BASE"},"protected":true},"observed_head_sha":"$BASE","revision_state":"MATCHED","rules":{"available":true,"data":[]},
        "protection":{"available":false,"http_status":404},"policy":{"classic_absence_verified_at_branch_head":true,"rules_available":true,"required_checks_state":"VERIFIED_NONE","observed_required_checks":[],"required_checks_complete":true}}"""
    )

    /** The shape and size of a real reading of a pull request with 8,938 files and 65 checks. */
    private fun pullContext(): JsonObject {
        val links = JsonObject((1..60).associate { "url_$it" to JsonPrimitive("https://api.github.com/repos/owner/repo/${"resource".repeat(8)}/$it{/sha}") } + ("archive_url" to JsonPrimitive("https://api.github.com/repos/owner/repo/{archive_format}")))
        val account = json("""{"login":"owner","id":7,"type":"User","avatar_url":"https://example.invalid/${"a".repeat(200)}"}""")
        fun side(sha: String, ref: String) = buildJsonObject {
            put("label", "owner:$ref")
            put("ref", ref)
            put("repo", JsonObject(links + mapOf("id" to JsonPrimitive(1), "full_name" to JsonPrimitive("owner/repo"), "default_branch" to JsonPrimitive("main"), "owner" to account)))
            put("sha", sha)
            put("user", account)
        }
        val checks = JsonArray((1..65).map { json("""{"id":$it,"name":"Check $it","status":"completed","conclusion":"success","html_url":"https://github.com/owner/repo/actions/runs/1/job/$it","path":"${"p".repeat(300)}"}""") })
        return buildJsonObject {
            put(
                "qualification_snapshot",
                buildJsonObject {
                    put("head_sha", HEAD)
                    put("base_sha", BASE)
                    put("feeds", buildJsonObject { listOf("checks", "workflows").forEach { put(it, buildJsonObject { put("rows", checks) }) } })
                }
            )
            put(
                "pull_request",
                buildJsonObject {
                    put("number", 9)
                    put("state", "open")
                    put("draft", true)
                    put("head", side(HEAD, "topic"))
                    put("base", side(BASE, "main"))
                }
            )
            put("merge_health", json("""{"state":"DRAFT","detail":"Mark the pull request ready for review before merging.","headSha":"$HEAD","baseSha":"$BASE","review":"NOT_REQUIRED","requiredChecks":1,"observedAt":$NOW}"""))
            put("base_sha", BASE)
            put("head_sha", HEAD)
            put("files_total", 8938)
        }
    }

    private fun receipt(id: String, arguments: String, result: JsonObject, age: Int) = buildJsonObject {
        put("receipt_id", id)
        put("binding", "task")
        put("repository", "owner/repo")
        put("repository_role", "WRITE_DESTINATION")
        put("trusted", true)
        put("verification_eligible", true)
        put("success", true)
        put("epoch", 0)
        put("observed_at_ms", NOW - 10_000 + age)
        put("tool", "github_pr__github_api")
        put("arguments", json(arguments))
        put("result", result)
    }

    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    private companion object {
        const val NOW = 1_000_000L
        val HEAD = "a".repeat(40)
        val BASE = "b".repeat(40)
    }
}
