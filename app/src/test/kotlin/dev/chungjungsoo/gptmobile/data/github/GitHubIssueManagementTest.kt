package dev.chungjungsoo.gptmobile.data.github

import io.ktor.http.HttpMethod
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubIssueManagementTest {
    @Test fun milestoneCreationUsesNamedPayloadAndVerifiesReturnedIdentity() = runBlocking {
        val f = Fixture()
        val args = f.createArgs() + fields("description" to JsonPrimitive("shipping"), "due_on" to JsonPrimitive("2026-12-20T12:00:00Z"))
        val result = f.execute("create_milestone", args)
        assertEquals(1, f.writes)
        assertEquals("/repos/o/r/milestones", f.lastPath)
        assertEquals(HttpMethod.Post, f.lastMethod)
        assertEquals(setOf("title", "description", "due_on"), f.lastBody?.keys)
        assertEquals(JsonPrimitive(7001), result["milestone"]?.jsonObject?.get("id"))
        assertEquals(JsonPrimitive(true), result["verified"])
        assertEquals(JsonPrimitive(false), result["atomic_precondition"])
    }

    @Test fun milestoneUpdateRequiresCurrentRevisionAndObjectIdentity() = runBlocking {
        val f = Fixture()
        val args = f.updateArgs()
        for (bad in listOf(
            args + fields("expected_milestone_id" to JsonPrimitive(999)),
            args + fields("expected_updated_at" to JsonPrimitive("2026-12-10T12:00:00Z"))
        )) {
            assertNotNull(runCatching { f.execute("update_milestone", bad) }.exceptionOrNull())
        }
        assertEquals(0, f.writes)
        assertEquals(JsonPrimitive(true), f.execute("update_milestone", args)["verified"])
        assertEquals(HttpMethod.Patch, f.lastMethod)
        assertEquals(setOf("description"), f.lastBody?.keys)
        assertEquals(JsonPrimitive("new description"), f.milestone["description"])
    }

    @Test fun dependencyAdditionUsesDatabaseIdAndFreshMembershipReadback() = runBlocking {
        val f = Fixture()
        val args = f.dependencyArgs()
        val result = f.execute("add_issue_dependency", args)
        assertEquals(JsonPrimitive(true), result["verified"])
        assertEquals(JsonPrimitive(6002), f.lastBody?.get("issue_id"))
        assertEquals("/repos/o/r/issues/7/dependencies/blocked_by", f.lastPath)
        assertEquals(setOf(6002L), f.dependencies.keys)
        assertEquals(1, f.writes)
    }

    @Test fun dependencyRemovalUsesDatabaseIdPathAndProvesAbsence() = runBlocking {
        val f = Fixture()
        f.dependencies[6002] = f.blocker
        val args = f.dependencyArgs()
        val result = f.execute("remove_issue_dependency", args)
        assertEquals(JsonPrimitive(true), result["verified"])
        assertEquals("/repos/o/r/issues/7/dependencies/blocked_by/6002", f.lastPath)
        assertEquals(HttpMethod.Delete, f.lastMethod)
        assertNull(f.lastBody)
        assertTrue(f.dependencies.isEmpty())
    }

    @Test fun completeDiscoverySupportsBothDirectionsAndStableSetGuards() = runBlocking {
        val f = Fixture()
        f.dependencies[6002] = f.blocker
        val blocked = f.execute("list_issue_dependencies", fields("issue_number" to JsonPrimitive(7)))
        val blocking = f.execute("list_issue_dependents", fields("issue_number" to JsonPrimitive(7)))
        assertEquals(JsonPrimitive("blocked_by"), blocked["direction"])
        assertEquals(JsonPrimitive("blocking"), blocking["direction"])
        assertEquals(JsonPrimitive(true), blocked["complete"])
        assertEquals(JsonPrimitive(100), blocked["repository_id"])
        assertTrue(blocked["dependencies_sha256"] != blocking["dependencies_sha256"])
        assertEquals(0, f.writes)
    }

    @Test fun staleRepositoryIssueOrDependencyInventoryNeverDispatches() = runBlocking {
        val f = Fixture()
        val args = f.dependencyArgs()
        for (bad in listOf(
            args + fields("expected_repository_id" to JsonPrimitive(101)),
            args + fields("expected_issue_id" to JsonPrimitive(5002)),
            args + fields("expected_blocking_issue_id" to JsonPrimitive(6003)),
            args + fields("expected_blocking_updated_at" to JsonPrimitive("2026-12-10T12:00:00Z")),
            args + fields("expected_dependencies_sha256" to JsonPrimitive("a".repeat(64)))
        )) {
            assertNotNull(runCatching { f.execute("add_issue_dependency", bad) }.exceptionOrNull())
        }
        assertEquals(0, f.writes)
    }

    @Test fun foreignRepositoryAndPullRequestTargetsAreRejected() = runBlocking {
        for (foreign in listOf(true, false)) {
            val f = Fixture()
            val args = f.dependencyArgs()
            f.blocker = if (foreign) issue(8, 6002, "/repos/other/repo") else JsonObject(f.blocker + ("pull_request" to JsonObject(emptyMap())))
            assertNotNull(runCatching { f.execute("add_issue_dependency", args) }.exceptionOrNull())
            assertEquals(0, f.writes)
        }
    }

    @Test fun malformedArgumentsFailBeforeAnyReadOrMutation() = runBlocking {
        val f = Fixture()
        for ((action, args) in listOf(
            "create_milestone" to f.createArgs() + fields("title" to JsonPrimitive(9)),
            "create_milestone" to f.createArgs() + fields("title" to JsonPrimitive("x".repeat(257))),
            "create_milestone" to f.createArgs() + fields("due_on" to JsonNull),
            "create_milestone" to f.createArgs() + fields("state" to JsonPrimitive("all")),
            "create_milestone" to f.createArgs() + fields("expected_repository_id" to JsonPrimitive("100")),
            "update_milestone" to f.updateArgs().filterKeys { it != "description" }
        )) {
            assertNotNull(runCatching { f.execute(action, args) }.exceptionOrNull())
        }
        assertTrue(f.paths.isEmpty())
        assertEquals(0, f.writes)
    }

    @Test fun selfDependencyIsRejectedBeforeSourceReads() = runBlocking {
        val f = Fixture()
        val args = f.dependencyArgs() + fields("blocking_issue_number" to JsonPrimitive(7))
        f.paths.clear()
        assertNotNull(runCatching { f.execute("add_issue_dependency", args) }.exceptionOrNull())
        assertTrue(f.paths.isEmpty())
        assertEquals(0, f.writes)
    }

    @Test fun exhaustedBudgetHasNoSetGuardAndCannotAuthorizeMutation() = runBlocking {
        val f = Fixture()
        f.pageRows = { page -> JsonArray((1..100).map { issue(100_000L + page * 1000L + it, 100_000L + page * 1000L + it) }) }
        val listed = f.execute("list_issue_dependencies", fields("issue_number" to JsonPrimitive(7)))
        assertEquals(JsonPrimitive(false), listed["complete"])
        assertNull(listed["dependencies_sha256"])
        assertEquals(1000, (listed["dependencies"] as JsonArray).size)
        val args = f.dependencyArgsWithGuard("a".repeat(64))
        assertNotNull(runCatching { f.execute("add_issue_dependency", args) }.exceptionOrNull())
        assertEquals(0, f.writes)
    }

    @Test fun duplicatePagesAndForeignContinuationLinksFailClosed() = runBlocking {
        for (invalidLink in listOf(false, true)) {
            val f = Fixture()
            f.pageRows = { JsonArray((1..100).map { issue(1000L + it, 1000L + it) }) }
            if (invalidLink) f.link = "<https://attacker.example/repos/o/r/issues/7/dependencies/blocked_by?per_page=100&page=2>; rel=\"next\""
            assertNotNull(runCatching { f.execute("list_issue_dependencies", fields("issue_number" to JsonPrimitive(7))) }.exceptionOrNull())
            assertTrue(f.paths.none { it.contains("attacker") })
            assertEquals(0, f.writes)
        }
    }

    @Test fun aVerifiedShortNextPageIsFollowedAndExternalRowsAreNeverDispatched() = runBlocking {
        val f = Fixture()
        f.pageRows = { page -> if (page == 1) JsonArray(listOf(issue(20, 9000, "/repos/other/readable"))) else JsonArray(emptyList()) }
        f.link = "<https://api.github.com/repos/o/r/issues/7/dependencies/blocked_by?per_page=100&page=2>; rel=\"next\""
        val result = f.execute("list_issue_dependencies", fields("issue_number" to JsonPrimitive(7)))
        assertEquals(JsonPrimitive(true), result["complete"])
        assertEquals(1, (result["dependencies"] as JsonArray).size)
        assertTrue(f.paths.any { it.endsWith("page=2") })
        assertTrue(f.paths.none { it.startsWith("/repos/other/") })
    }

    @Test fun permissionsAndMissingMetadataRemainErrorsRatherThanEmptyInventory() = runBlocking {
        for (status in listOf(401, 403, 404, 410, 429)) {
            val f = Fixture()
            f.readFailure = GitHubRequestRejected(status, "Denied")
            val failure = runCatching { f.execute("list_issue_dependencies", fields("issue_number" to JsonPrimitive(7))) }.exceptionOrNull()
            assertEquals(status, (failure as? GitHubRequestRejected)?.status)
            assertEquals(0, f.writes)
        }
    }

    @Test fun changedAuthorityDuringReadStopsBeforeMutation() = runBlocking {
        val f = Fixture()
        f.onRead = { if (it.endsWith("/milestones/3")) f.authorized = false }
        assertNotNull(runCatching { f.execute("update_milestone", f.updateArgs()) }.exceptionOrNull())
        assertEquals(0, f.writes)
    }

    @Test fun successfulHttpReceiptCanRecoverFailedReadbackWithoutResending() = runBlocking {
        val f = Fixture()
        f.failReadback = true
        val args = f.createArgs()
        val failed = runCatching { f.execute("create_milestone", args) }.exceptionOrNull()
        assertEquals("GITHUB_ISSUE_MANAGEMENT_READBACK_REQUIRED", (failed as GitHubExecutionBlocked).checkpoint["code"]?.let { (it as JsonPrimitive).content })
        f.failReadback = false
        val recovered = f.execute("create_milestone", args)
        assertEquals(JsonPrimitive(true), recovered["execution"]?.jsonObject?.get("replayed_receipt"))
        assertEquals(JsonPrimitive(false), recovered["mutation_dispatched"])
        assertEquals(1, f.writes)
    }

    @Test fun wrongReadbackIdentityOrFieldsCannotCompleteAnAcceptedWrite() = runBlocking {
        for (wrongId in listOf(true, false)) {
            val f = Fixture()
            f.afterWrite = {
                f.milestone = JsonObject(f.milestone + if (wrongId) fields("id" to JsonPrimitive(999)) else fields("title" to JsonPrimitive("other")))
            }
            val failure = runCatching { f.execute("create_milestone", f.createArgs()) }.exceptionOrNull()
            assertTrue(failure is GitHubExecutionBlocked)
            assertEquals(1, f.writes)
        }
    }

    @Test fun dependencyReadbackCannotUseAnUnrelatedSavedResponse() = runBlocking {
        val f = Fixture()
        f.outcomeOverride = issue(99, 9999)
        val args = f.dependencyArgs()
        assertTrue(runCatching { f.execute("add_issue_dependency", args) }.exceptionOrNull() is GitHubExecutionBlocked)
        assertEquals(1, f.writes)
    }

    @Test fun lostResponsesStayFencedEvenWhenRemoteStateMatchesAndArgumentsChange() = runBlocking {
        for (action in GitHubIssueManagement.writes) {
            val f = Fixture()
            if (action == "remove_issue_dependency") f.dependencies[6002] = f.blocker
            val args = when (action) {
                "create_milestone" -> f.createArgs()
                "update_milestone" -> f.updateArgs()
                else -> f.dependencyArgs()
            }
            f.loseResponse = true
            assertTrue(runCatching { f.execute(action, args) }.exceptionOrNull() is GitHubExecutionBlocked)
            f.loseResponse = false
            val changed = args + fields("response_detail" to JsonPrimitive("full"), "expected_updated_at" to JsonPrimitive("2026-12-12T13:00:00Z"), "expected_repository_id" to JsonPrimitive(900))
            assertTrue(runCatching { f.execute(action, changed) }.exceptionOrNull() is GitHubExecutionBlocked)
            assertEquals(1, f.writes)
            assertEquals(JsonPrimitive(1), f.journal.context()["recovery_metrics"]?.jsonObject?.get("reconciliation_required_count"))
        }
    }

    @Test fun retainedUnknownClaimSurvivesStoreRestart() = runBlocking {
        val directory = Files.createTempDirectory("issue-management").toFile()
        try {
            val first = Fixture(directory)
            first.loseResponse = true
            assertTrue(runCatching { first.execute("create_milestone", first.createArgs()) }.exceptionOrNull() is GitHubExecutionBlocked)
            val resumed = Fixture(directory)
            assertTrue(runCatching { resumed.execute("create_milestone", resumed.createArgs()) }.exceptionOrNull() is GitHubExecutionBlocked)
            assertEquals(0, resumed.writes)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun concurrentRequestsShareOneMutationAndPendingClaim() = runBlocking {
        val f = Fixture()
        f.pause = CompletableDeferred()
        val first = async { f.execute("create_milestone", f.createArgs()) }
        f.started.await()
        val repeated = runCatching { f.execute("create_milestone", f.createArgs()) }.exceptionOrNull()
        assertEquals(JsonPrimitive("EXECUTION_IN_PROGRESS"), (repeated as GitHubExecutionBlocked).checkpoint["status"])
        f.pause?.complete(Unit)
        assertEquals(JsonPrimitive(true), first.await()["verified"])
        assertEquals(1, f.writes)
    }

    @Test fun cancellationAfterDispatchKeepsTheUnknownClaim() = runBlocking {
        val f = Fixture()
        f.pause = CompletableDeferred()
        val first = async { f.execute("create_milestone", f.createArgs()) }
        f.started.await()
        first.cancelAndJoin()
        assertTrue(runCatching { f.execute("create_milestone", f.createArgs()) }.exceptionOrNull() is GitHubExecutionBlocked)
        assertEquals(1, f.writes)
    }

    @Test fun observedNoopDoesNotSendDependencyMutation() = runBlocking {
        val f = Fixture()
        f.dependencies[6002] = f.blocker
        val result = f.execute("add_issue_dependency", f.dependencyArgs())
        assertEquals(JsonPrimitive(false), result["changed"])
        assertEquals(JsonPrimitive(false), result["upstream_completed"])
        assertEquals(0, f.writes)
    }

    private class Fixture(directory: File? = null) {
        val store = GitHubRepositoryStateStore(directory)
        val journal = GitHubExecutionJournal(store, SCOPE)
        val pages = GitHubRestPagination()
        var milestone = milestone()
        var blocker = issue(8, 6002)
        val dependencies = linkedMapOf<Long, JsonObject>()
        var pageRows: ((Int) -> JsonArray)? = null
        var link: String? = null
        val paths = mutableListOf<String>()
        var writes = 0
        var lastPath: String? = null
        var lastMethod: HttpMethod? = null
        var lastBody: JsonObject? = null
        var loseResponse = false
        var failReadback = false
        var authorized = true
        var readFailure: Exception? = null
        var onRead: (String) -> Unit = {}
        var afterWrite: () -> Unit = {}
        var outcomeOverride: JsonObject? = null
        val started = CompletableDeferred<Unit>()
        var pause: CompletableDeferred<Unit>? = null

        fun createArgs() = fields("expected_repository_id" to JsonPrimitive(100), "title" to JsonPrimitive("Release"))
        fun updateArgs() = fields(
            "expected_repository_id" to JsonPrimitive(100),
            "milestone_number" to JsonPrimitive(3),
            "expected_milestone_id" to JsonPrimitive(7001),
            "expected_updated_at" to JsonPrimitive(TIME),
            "description" to JsonPrimitive("new description")
        )
        suspend fun dependencyArgs(): Map<String, JsonElement> {
            val guard = execute("list_issue_dependencies", fields("issue_number" to JsonPrimitive(7))).getValue("dependencies_sha256")
            return dependencyArgsWithGuard((guard as JsonPrimitive).content)
        }
        fun dependencyArgsWithGuard(guard: String) = fields(
            "expected_repository_id" to JsonPrimitive(100),
            "issue_number" to JsonPrimitive(7),
            "expected_issue_id" to JsonPrimitive(5001),
            "expected_updated_at" to JsonPrimitive(TIME),
            "blocking_issue_number" to JsonPrimitive(8),
            "expected_blocking_issue_id" to JsonPrimitive(6002),
            "expected_blocking_updated_at" to JsonPrimitive(TIME),
            "expected_dependencies_sha256" to JsonPrimitive(guard)
        )
        suspend fun execute(action: String, args: Map<String, JsonElement>) = GitHubIssueManagement.execute(
            ROOT, action, JsonObject(args), ORIGIN,
            read = { path ->
                paths += path
                readFailure?.let { throw it }
                if (failReadback && writes > 0) throw IOException("Readback unavailable")
                val value = when {
                    path == ROOT -> fields("id" to JsonPrimitive(100), "full_name" to JsonPrimitive("o/r")).let(::JsonObject)
                    path == "$ROOT/issues/7" -> issue(7, 5001)
                    path == "$ROOT/issues/8" -> blocker
                    path == "$ROOT/milestones/3" -> milestone
                    path.startsWith("$ROOT/milestones?") -> JsonArray(listOf(milestone))
                    "/dependencies/" in path -> {
                        val page = path.substringAfterLast("page=").toInt()
                        val rows = pageRows?.invoke(page) ?: JsonArray(dependencies.values.toList())
                        pages.observe(rows, ORIGIN, path, link.takeIf { page == 1 })
                        rows
                    }
                    else -> error("Unexpected fixed read: $path")
                }
                onRead(path)
                value
            },
            write = { path, method, body, replayOnly ->
                val result = journal.run("http.${method.value}", identity(path, method, body), singleHttpRequest = true) {
                    check(authorized)
                    if (replayOnly) throw GitHubRequestRejected(0, "Receipt lookup cannot dispatch")
                    GitHubMutationAttempts.dispatched()
                    writes++
                    lastPath = path
                    lastMethod = method
                    lastBody = body
                    val outcome = if ("/milestones" in path) {
                        milestone = JsonObject(milestone + body.orEmpty())
                        milestone
                    } else {
                        if (method == HttpMethod.Post) dependencies[6002] = blocker else dependencies.remove(6002)
                        blocker
                    }
                    started.complete(Unit)
                    pause?.await()
                    afterWrite()
                    if (loseResponse) throw IOException("Lost response")
                    outcomeOverride ?: outcome
                }.jsonObject
                if (result["execution"]?.jsonObject?.get("status") != JsonPrimitive("COMPLETED")) throw GitHubExecutionBlocked(result)
                result
            },
            retained = { path, method, body ->
                val id = GitHubRepositoryStateStore.digest("$SCOPE|http.${method.value}|${GitHubExecutionJournal.canonical(identity(path, method, body))}")
                store.read(SCOPE, "execution:$id")?.let { it["status"] != JsonPrimitive("REJECTED") } == true
            },
            pagination = pages::fields,
            requireCurrent = { require(authorized) { "Authority changed" } }
        )
        private fun identity(path: String, method: HttpMethod, body: JsonObject?) = buildJsonObject {
            put("method", method.value)
            put("path", path)
            body?.let { put("body", it) }
        }
    }

    companion object {
        private const val ROOT = "/repos/o/r"
        private const val ORIGIN = "https://api.github.com"
        private const val SCOPE = "account:connection:conversation:task"
        private const val TIME = "2026-12-12T12:00:00Z"
        private fun fields(vararg values: Pair<String, JsonElement>) = mapOf(*values)
        private fun issue(number: Long, id: Long, root: String = ROOT) = buildJsonObject {
            put("id", id)
            put("number", number)
            put("repository_url", ORIGIN + root)
            put("url", "$ORIGIN$root/issues/$number")
            put("updated_at", TIME)
            put("title", "Issue $number")
            put("state", "open")
        }
        private fun milestone() = buildJsonObject {
            put("id", 7001)
            put("number", 3)
            put("title", "Release")
            put("state", "open")
            put("description", "")
            put("url", "$ORIGIN$ROOT/milestones/3")
            put("updated_at", TIME)
        }
    }
}
