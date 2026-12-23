package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class GitHubPrQualificationTest {
    @Test fun largeInventoryDoesNotRestartAfterTransientFailure() = runTest {
        val reads = mutableListOf<Int>()
        val result = GitHubPrQualification.collect("check_runs", { _, _, _ -> null }, { index ->
            reads += index
            if (index == 8 && reads.count { it == 8 } == 1) throw java.net.SocketTimeoutException("timeout")
            val first = (index - 1) * 100 + 1
            page(999, *(first..minOf(first + 99, 999)).toList().toIntArray())
        })
        assertEquals((1..8).toList() + (8..10).toList(), reads)
        assertEquals("complete", result.state)
        assertEquals(999, result.rows.size)
    }

    @Test fun transientFailureRetriesOnlyTheMissingPage() = runTest {
        val reads = mutableListOf<Int>()
        val result = GitHubPrQualification.collect("check_runs", { _, _, _ -> null }, { index ->
            reads += index
            if (index == 2 && reads.count { it == 2 } == 1) throw java.net.SocketTimeoutException("timeout")
            page(3, index)
        })
        assertEquals(listOf(1, 2, 2, 3), reads)
        assertEquals("complete", result.state)
        assertEquals(3, result.rows.size)
    }

    private fun page(total: Int, vararg ids: Int) = buildJsonObject {
        put("total_count", total)
        put("check_runs", JsonArray(ids.map { id -> buildJsonObject { put("id", id) } }))
    }

    @Test fun checkDetailsNeverCrowdTheReviewDecisionOutOfTheReading() {
        // GitHub sends the reporting app's whole permission and event lists with every check.
        val app = buildJsonObject {
            put("id", 15368)
            put("slug", "github-actions")
            put("name", "GitHub Actions")
            put("description", "Automate your workflow. ".repeat(40))
            put("permissions", JsonObject((1..40).associate { "permission_$it" to JsonPrimitive("write") }))
            put("events", JsonArray((1..60).map { JsonPrimitive("event_name_$it") }))
        }
        fun checks(count: Int, failing: Int) = GitHubPrQualification.Feed(
            "complete",
            (1..count).map { id ->
                buildJsonObject {
                    put("id", id)
                    put("name", "Check $id")
                    put("status", "completed")
                    put("conclusion", if (id > count - failing) "failure" else "success")
                    put("html_url", "https://github.com/o/r/actions/runs/1/job/$id")
                    put("details_url", "https://github.com/o/r/actions/runs/1/job/$id")
                    put("app", app)
                }
            },
            count
        )
        val none = GitHubPrQualification.Feed("empty", emptyList(), 0)
        fun feed(count: Int, failing: Int): Pair<JsonObject, JsonObject> {
            val report = GitHubPrQualification.report("a".repeat(40), "b".repeat(40), mapOf("checks" to checks(count, failing), "statuses" to none), null, none)
            return report to ((report.getValue("feeds") as JsonObject).getValue("checks") as JsonObject)
        }
        val (ordinary, complete) = feed(25, 1)
        assertEquals(JsonPrimitive(0), complete["details_omitted"])
        assertEquals(25, (complete.getValue("rows") as JsonArray).size)
        assertEquals(true, ordinary.toString().length < 16 * 1024)
        val row = (complete.getValue("rows") as JsonArray).first() as JsonObject
        assertEquals(setOf("id", "slug", "name"), (row.getValue("app") as JsonObject).keys)
        assertEquals(false, "details_url" in row)
        val (large, clipped) = feed(900, 12)
        val shown = (clipped.getValue("rows") as JsonArray).map { it as JsonObject }
        assertEquals(true, large.toString().length < 48 * 1024)
        assertEquals("Every failure stays visible", 12, shown.count { it["conclusion"] == JsonPrimitive("failure") })
        assertEquals(JsonPrimitive(900 - shown.size), clipped["details_omitted"])
        assertEquals(JsonPrimitive(888), (clipped.getValue("outcomes") as JsonObject)["success"])
    }

    @Test fun followsAllPagesAndKeepsDistinctProviders() = runBlocking {
        val reads = mutableListOf<Int>()
        val result = GitHubPrQualification.collect("check_runs", { _, _, _ -> null }, { index ->
            reads += index
            if (index == 1) page(3, 1, 2) else page(3, 3)
        })
        assertEquals(listOf(1, 2), reads)
        assertEquals("complete", result.state)
        assertEquals(3, result.rows.size)
    }

    @Test fun duplicateOrChangingTotalsCannotPass() = runBlocking {
        for (second in listOf(page(3, 2), page(4, 3))) {
            val result = GitHubPrQualification.collect("check_runs", { _, _, _ -> null }, {
                if (it == 1) page(3, 1, 2) else second
            })
            assertEquals("partial", result.state)
            assertEquals(2, result.nextPage)
        }
    }

    @Test fun failureAndEmptyAreDistinct() = runBlocking {
        val failed = GitHubPrQualification.collect("check_runs", { _, _, _ -> null }, { error("denied") })
        val empty = GitHubPrQualification.collect("check_runs", { _, _, _ -> null }, { page(0) })
        assertEquals("request_failed", failed.state)
        assertEquals("empty", empty.state)
    }

    @Test fun failedLaterPageRetainsCoverageAndContinuation() = runBlocking {
        val result = GitHubPrQualification.collect("check_runs", { _, _, _ -> null }, {
            if (it == 1) page(2, 1) else throw GitHubRequestRejected(403, "denied")
        })
        assertEquals("partial", result.state)
        assertEquals(2, result.nextPage)
        assertEquals(1, result.rows.size)
    }

    @Test fun invalidLinkAndWrongHeadCannotComplete() = runBlocking {
        val invalid = GitHubPrQualification.collect("check_runs", { _, _, _ ->
            buildJsonObject { put("pagination_inconsistent", true) }
        }, { page(1, 1) })
        val wrongHead = GitHubPrQualification.collect("check_runs", { _, _, _ -> null }, { page(1, 1) }, { false })
        assertEquals("partial", invalid.state)
        assertEquals("partial", wrongHead.state)
    }

    @Test fun cancellationPropagates() {
        assertThrows(CancellationException::class.java) {
            runBlocking {
                GitHubPrQualification.collect(null, { _, _, _ -> null }, { throw CancellationException() })
            }
        }
    }

    @Test fun skippedAndMissingPolicyCannotEstablishReadiness() {
        val skipped = GitHubPrQualification.Feed("complete", listOf(Json.parseToJsonElement("""{"id":1,"conclusion":"skipped"}""") as JsonObject), 1)
        val empty = GitHubPrQualification.Feed("empty", emptyList(), 0)
        val report = GitHubPrQualification.report("a".repeat(40), "b".repeat(40), mapOf("checks" to skipped), null, empty)
        assertEquals(JsonPrimitive("unknown"), report["merge_readiness"])
        assertEquals(JsonPrimitive(true), report["inventory_complete"])
    }
}
