package dev.chungjungsoo.gptmobile.data.github

import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class GitHubProgressLoaderTest {
    @Test
    fun resolvesTheSelectedBranchBeforeTheLatestRepositoryPull() = runBlocking {
        val source = Fixture()
        val target = GitHubProgressLoader(source).resolve("owner", "project", "feature/status")
        assertEquals(21L, target.pullRequest?.number)
        assertEquals(HEAD, target.headSha)
        assertEquals("feature/status", target.ref)
        assertTrue(target.notes.isEmpty())
        assertTrue(source.requests.first().contains("head=owner%3Afeature%2Fstatus"))
        assertEquals(2, source.requests.size)
    }

    @Test
    fun latestPullFallbackNamesTheDifferentBranch() = runBlocking {
        val source = Fixture().apply { matchingPull = false }
        val target = GitHubProgressLoader(source).resolve("owner", "project", "main")
        assertEquals("feature/status", target.ref)
        assertTrue(target.notes.single().contains("selected workspace branch is main"))
    }

    @Test
    fun allSourceReadsUseOneHeadAndBenchmarksKeepTheirTestedRevision() = runBlocking {
        val source = Fixture()
        val snapshot = GitHubProgressLoader(source).load(target(), now = { 123L })
        assertEquals(123L, snapshot.checkedAt)
        assertEquals(1, snapshot.architecture?.identified)
        assertEquals(1, snapshot.ci?.passed)
        assertEquals(1, snapshot.benchmarks.size)
        assertEquals(OLD, snapshot.benchmarks.single().sourceRevision)
        assertEquals("Linux fixture", snapshot.benchmarks.single().environment)
        assertEquals("NOT_VERIFIED", snapshot.publicationStatus)
        assertTrue(source.files.all { it.endsWith(HEAD) })
        assertEquals(1, source.requests.count { it == "/repos/owner/project/pulls/21" })
    }

    @Test
    fun missingLedgerDoesNotInventZeroesOrBreakRepositoryAndCiStatus() = runBlocking {
        val source = Fixture().apply { fileFailure = GitHubProgressSourceFailure(404) }
        val snapshot = GitHubProgressLoader(source).load(target())
        assertNull(snapshot.architecture)
        assertTrue(snapshot.notes.any { it.contains("no readable architecture ledger") })
        assertEquals(1, snapshot.ci?.passed)
        assertNotNull(snapshot.pullRequest)
        assertEquals("NOT_VERIFIED", snapshot.publicationStatus)
    }

    @Test
    fun authorizationRateLimitAndCancellationCannotBecomeMissingEvidence() = runBlocking {
        for (failure in listOf(GitHubProgressSourceFailure(401), GitHubProgressSourceFailure(403), GitHubProgressSourceFailure(429, 9999), CancellationException("stopped"))) {
            val source = Fixture().apply { fileFailure = failure }
            try {
                GitHubProgressLoader(source).load(target())
                fail("Expected the original stop condition")
            } catch (actual: Exception) {
                // Coroutine stack-trace recovery can wrap the original without changing its type.
                assertEquals(failure.javaClass, actual.javaClass)
                assertTrue(generateSequence<Throwable>(actual) { it.cause }.any { it === failure })
            }
        }
    }

    @Test
    fun receiptHashMismatchCannotProducePerformanceNumbers() = runBlocking {
        val source = Fixture().apply { corruptReceipt = true }
        val snapshot = GitHubProgressLoader(source).load(target())
        assertTrue(snapshot.benchmarks.isEmpty())
        assertTrue(snapshot.notes.any { it.startsWith("Performance receipt:") && it.contains("failed validation") })
    }

    @Test
    fun paginatesCurrentHeadAndRejectsOverlappingInventories() = runBlocking {
        val source = Fixture().apply { workflowTotal = 205 }
        val snapshot = GitHubProgressLoader(source).load(target())
        assertEquals(205, snapshot.ci?.total)
        assertTrue(snapshot.ci!!.complete)
        assertEquals(3, source.requests.count { it.contains("/actions/runs?") })
        val overlap = Fixture().apply {
            workflowTotal = 205
            overlapPages = true
        }
        val incomplete = GitHubProgressLoader(overlap).load(target())
        assertFalse(incomplete.ci!!.complete)
    }

    @Test
    fun movingHeadDiscardsTheMixedObservation() = runBlocking {
        val source = Fixture().apply { finalHead = NEXT }
        try {
            GitHubProgressLoader(source).load(target())
            fail("A moving revision cannot produce one coherent report")
        } catch (_: GitHubProgressRevisionMoved) {
            assertTrue(source.files.all { it.endsWith(HEAD) })
        }
    }

    @Test
    fun repeatedHeadReusesOnlyItsImmutableReportButRefreshesCi() = runBlocking {
        val source = Fixture()
        val loader = GitHubProgressLoader(source)
        val first = loader.load(target(), now = { 100L })
        source.files.clear()
        source.workflowConclusion = "failure"
        source.fileFailure = IllegalStateException("Must not download the same ledger again")
        val next = loader.load(target(), first, now = { 200L })
        assertEquals(first.architecture, next.architecture)
        assertEquals(first.benchmarks, next.benchmarks)
        assertTrue(source.files.isEmpty())
        assertEquals(1, next.ci?.failed)
        assertEquals(200L, next.checkedAt)
    }

    @Test
    fun aTransientSecondReceiptFailureRetriesOnlyThatMissingReceipt() = runBlocking {
        val source = Fixture().apply {
            twoReceipts = true
            inventoryFailures = 1
        }
        val loader = GitHubProgressLoader(source)
        val first = loader.load(target(), now = { 100L })
        assertEquals(1, first.benchmarks.size)
        assertTrue(first.notes.any { it.startsWith("Performance receipt:") && it.contains("inventory.json") })
        source.files.clear()

        val recovered = loader.load(target(), first, now = { 200L })
        assertEquals(2, recovered.benchmarks.size)
        assertEquals(first.architecture, recovered.architecture)
        assertEquals(listOf("owner/project:docs/architecture/qualification/inventory.json:$HEAD"), source.files)
        assertFalse(recovered.notes.any { it.startsWith("Performance receipt:") })
        assertEquals("12/12", recovered.benchmarks.single { "inventory.json" in it.receiptPath }.metrics.first().value)

        source.files.clear()
        val reused = loader.load(target(), recovered, now = { 300L })
        assertEquals(recovered.benchmarks, reused.benchmarks)
        assertTrue(source.files.isEmpty())
    }

    @Test
    fun enterpriseSourceLinksRemainOnTheConfiguredOrigin() {
        val links = GitHubProgressLinks("https://code.example.test/api/v3", "owner/project")
        assertEquals("https://code.example.test/owner/project/blob/$HEAD/docs/report.json", links.source("docs/report.json", HEAD))
        assertEquals("https://code.example.test/owner/project/compare/$OLD...$HEAD", links.compare(OLD, HEAD))
        assertTrue(links.accepts("https://code.example.test/owner/project/pull/21"))
        assertFalse(links.accepts("https://github.com/owner/project/pull/21"))
        assertFalse(links.accepts("https://person@code.example.test/owner/project"))
        assertFalse(links.accepts("http://code.example.test/owner/project"))
        assertNull(links.source("../report.json", HEAD))
        assertNull(links.source("docs/report.json", "main"))
    }

    @Test
    fun divergedAndIncompleteCommitComparisonsKeepTheirLimits() = runBlocking {
        val source = Fixture()
        val loader = GitHubProgressLoader(source)
        val first = loader.load(target()).copy(headSha = OLD)
        source.comparisonStatus = "diverged"
        val diverged = loader.load(target(), first)
        assertTrue(diverged.notes.any { it.startsWith("Commit list:") && it.contains("branch history diverged") })
        assertEquals(1, diverged.commits.size)
        source.comparisonStatus = "ahead"
        source.comparisonTotal = 120
        val partial = loader.load(target(), first)
        assertTrue(partial.notes.any { it.startsWith("Commit list:") && it.contains("1 of 120") })
    }

    @Test
    fun retainedSourceRequiresCurrentContentsAccessEvenWhenPullMetadataIsReadable() = runBlocking {
        val source = Fixture()
        val loader = GitHubProgressLoader(source)
        val first = loader.load(target())
        for (repository in listOf("owner/project", "fork/project")) {
            val selected = target().copy(pullRequest = target().pullRequest!!.copy(headRepository = repository))
            val retained = first.copy(pullRequest = selected.pullRequest)
            source.files.clear()
            source.sourceCommitFailure = GitHubProgressSourceFailure(403)
            try {
                loader.load(selected, retained)
                fail("Base pull visibility cannot authorize retained source")
            } catch (failure: GitHubProgressSourceFailure) {
                assertEquals(403, failure.status)
                assertTrue(source.files.isEmpty())
                assertEquals("/repos/$repository/git/commits/$HEAD", source.requests.last())
            }
        }
    }

    private class Fixture : GitHubProgressSource {
        val requests = mutableListOf<String>()
        val files = mutableListOf<String>()
        var matchingPull = true
        var fileFailure: Exception? = null
        var corruptReceipt = false
        var finalHead = HEAD
        var workflowTotal = 1
        var workflowConclusion = "success"
        var overlapPages = false
        var comparisonStatus = "ahead"
        var comparisonTotal = 1
        var sourceCommitFailure: Exception? = null
        var twoReceipts = false
        var inventoryFailures = 0

        override suspend fun request(path: String): String {
            requests += path
            return when {
                path.contains("/git/commits/") -> {
                    sourceCommitFailure?.let { throw it }
                    """{"sha":"$HEAD"}"""
                }
                path.contains("/pulls?") -> if ("head=" in path && !matchingPull) "[]" else "[${pull()}]"
                path.endsWith("/pulls/21") -> pull(finalHead).toString()
                path.contains("/actions/runs?") -> {
                    assertTrue(path.contains("head_sha=$HEAD"))
                    val page = path.substringAfter("&page=").toInt()
                    val offset = if (overlapPages && page == 2) 0 else (page - 1) * 100
                    buildJsonObject {
                        put("total_count", workflowTotal)
                        put(
                            "workflow_runs",
                            JsonArray(
                                (offset until minOf(offset + 100, workflowTotal)).map { index ->
                                    buildJsonObject {
                                        put("id", index + 1)
                                        put("workflow_id", index + 1)
                                        put("name", "Workflow ${index + 1}")
                                        put("head_sha", HEAD)
                                        put("head_branch", "feature/status")
                                        put("event", "pull_request")
                                        put("status", "completed")
                                        put("conclusion", workflowConclusion)
                                        put("run_attempt", 1)
                                    }
                                }
                            )
                        )
                    }.toString()
                }
                path.contains("/compare/") -> """{"status":"$comparisonStatus","total_commits":$comparisonTotal,"commits":[{"sha":"$HEAD","commit":{"message":"Current work"},"html_url":"https://github.com/owner/project/commit/$HEAD"}]}"""
                path.contains("/commits?") -> "[]"
                else -> error("Unexpected request: $path")
            }
        }

        override suspend fun file(owner: String, repo: String, path: String, revision: String): String {
            files += "$owner/$repo:$path:$revision"
            fileFailure?.let { throw it }
            return when (path) {
                GitHubProgressLoader.LEDGER_PATH -> ledger(twoReceipts)
                "docs/architecture/qualification/index.json" -> receipt() + if (corruptReceipt) " " else ""
                "docs/architecture/qualification/inventory.json" -> {
                    if (inventoryFailures > 0) {
                        inventoryFailures--
                        throw GitHubProgressSourceFailure(503)
                    }
                    inventoryReceipt()
                }
                else -> error("Unexpected report path")
            }
        }
    }

    companion object {
        private val HEAD = "a".repeat(40)
        private val OLD = "b".repeat(40)
        private val NEXT = "c".repeat(40)

        private fun target() = GitHubProgressTarget("owner", "project", "feature/status", HEAD, GitHubProgressParser.pullRequest(pull()))

        private fun pull(head: String = HEAD): JsonObject = Json.parseToJsonElement(
            """{"number":21,"title":"Progress report","html_url":"https://github.com/owner/project/pull/21","state":"open","draft":true,"merged":false,"mergeable":null,"commits":9,"changed_files":12,"additions":80,"deletions":7,"head":{"sha":"$head","ref":"feature/status","repo":{"full_name":"owner/project"}},"base":{"sha":"$OLD","ref":"main","repo":{"full_name":"owner/project"}}}"""
        ) as JsonObject

        private fun receipt(): String = """{"source_revision":"$OLD","scenario":"Index thousands of source files","end_to_end_status":"PASSED","environment":"Linux fixture","cold_index":{"metrics":{"index_ms":1000}},"incremental_index":{"files":12,"metrics":{"index_ms":100,"cache_hits":10,"parsed_files":2},"states":{"partial":1,"unsupported":0},"coverage_complete":false}}"""

        private fun inventoryReceipt(): String = """{"source_revision":"$OLD","scenario":"Inspect thousands of changed files","end_to_end_status":"PASSED","environment":"Linux fixture","coverage":{"expected":12,"observed_unique":12,"complete":true,"missing":0},"elapsed_seconds":2.5}"""

        private fun ledger(includeInventory: Boolean = false): String {
            val hash = MessageDigest.getInstance("SHA-256").digest(receipt().toByteArray()).joinToString("") { "%02x".format(it) }
            val original = """{"generation":"Gateway progress","baseline_commit":"$OLD","components":{"kernel":{}},"areas":{"A":{"area":"Task execution","requirements":[{"id":"A01","criterion":"Resume a task","component":"kernel","status":"IMPLEMENTATION_IDENTIFIED","evidence":[]}]}},"host_evidence":{},"mandatory_scenarios":[{"scenario":"Index thousands of source files","requirements":["A01"],"end_to_end_status":"PASSED","end_to_end_receipt":{"path":"docs/architecture/qualification/index.json","revision":"$OLD","sha256":"$hash","environment":"Linux fixture"}}]}"""
            if (!includeInventory) return original
            val inventoryHash = MessageDigest.getInstance("SHA-256").digest(inventoryReceipt().toByteArray()).joinToString("") { "%02x".format(it) }
            val inventoryScenario = Json.parseToJsonElement("""{"scenario":"Inspect thousands of changed files","requirements":["A01"],"end_to_end_status":"PASSED","end_to_end_receipt":{"path":"docs/architecture/qualification/inventory.json","revision":"$OLD","sha256":"$inventoryHash","environment":"Linux fixture"}}""")
            val document = Json.parseToJsonElement(original) as JsonObject
            return JsonObject(document + ("mandatory_scenarios" to JsonArray((document["mandatory_scenarios"] as JsonArray) + inventoryScenario))).toString()
        }
    }
}
