package dev.chungjungsoo.gptmobile.data.github

import io.ktor.http.HttpMethod
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubIssueMutationTest {
    @Test fun lostClosureResponseRemainsUnknownAfterTheIssueTimestampAdvances() = runBlocking {
        val f = Fixture()
        f.loseResponse = true
        assertTrue(runCatching { f.update() }.exceptionOrNull() is GitHubExecutionBlocked)
        assertEquals(JsonPrimitive("closed"), f.issue["state"])
        f.loseResponse = false
        for (args in listOf(f.args(), JsonObject(f.args() + mapOf("expected_updated_at" to JsonPrimitive(AFTER), "response_detail" to JsonPrimitive("full"))))) {
            val failure = runCatching { f.update(args) }.exceptionOrNull() as GitHubExecutionBlocked
            assertEquals(JsonPrimitive("RECONCILE_REQUIRED"), failure.checkpoint["status"])
        }
        assertEquals(1, f.writes)
        assertEquals(3, f.reads)
        assertEquals(JsonPrimitive(1), f.journal.context()["recovery_metrics"]?.jsonObject?.get("reconciliation_required_count"))
    }

    @Test fun completedClosureReceiptDoesNotClaimCurrentDispositionOrCompletedRepair() = runBlocking {
        val f = Fixture()
        val first = f.update()
        assertEquals(JsonPrimitive("open"), first["previous"]?.jsonObject?.get("state"))
        f.issue = JsonObject(f.issue + mapOf("state" to JsonPrimitive("open"), "updated_at" to JsonPrimitive("later")))
        val recovered = f.update()
        assertEquals(JsonPrimitive(true), recovered["retained_operation"])
        assertEquals(JsonPrimitive(true), recovered["issue"]?.jsonObject?.get("execution")?.jsonObject?.get("replayed_receipt"))
        assertEquals(JsonPrimitive("closed"), recovered["issue"]?.jsonObject?.get("state"))
        assertEquals(JsonPrimitive("open"), recovered["current_observation"]?.jsonObject?.get("state"))
        assertEquals(JsonPrimitive(false), recovered["remote_state_verified"])
        assertNull(recovered["previous"])
        assertEquals(JsonPrimitive(true), recovered["continuation"]?.jsonObject?.get("verify_live"))
        assertEquals(1, f.writes)
    }

    @Test fun originalUnknownClosureSurvivesStoreRestartAndFreshRead() = runBlocking {
        val directory = Files.createTempDirectory("issue-mutation").toFile()
        try {
            val first = Fixture(directory)
            first.loseResponse = true
            assertTrue(runCatching { first.update() }.exceptionOrNull() is GitHubExecutionBlocked)
            val resumed = Fixture(directory)
            resumed.issue = first.issue
            assertTrue(runCatching { resumed.update() }.exceptionOrNull() is GitHubExecutionBlocked)
            assertEquals(1, resumed.reads)
            assertEquals(0, resumed.writes)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun privateRetainedReceiptStillRequiresCurrentIssueReadAccess() = runBlocking {
        val f = Fixture()
        f.update()
        for (status in listOf(401, 403, 404, 429)) {
            f.readFailure = GitHubRequestRejected(status, "Current read denied")
            assertEquals(status, (runCatching { f.update() }.exceptionOrNull() as GitHubRequestRejected).status)
        }
        assertEquals(1, f.writes)
        assertEquals(1, f.lookups)
    }

    @Test fun changedAuthorityDuringReadOrSavedResultDeliveryIsRejected() = runBlocking {
        for (duringRead in listOf(true, false)) {
            val f = Fixture()
            f.update()
            if (duringRead) f.afterRead = { f.authorized = false } else f.afterResult = { f.authorized = false }
            assertTrue(runCatching { f.update() }.isFailure)
            assertEquals(1, f.writes)
        }
    }

    @Test fun retainedReplyCannotBeDeliveredForAReplacedIssueIdentity() = runBlocking {
        val f = Fixture()
        f.update()
        f.issue = JsonObject(f.issue + ("id" to JsonPrimitive(9999)))
        val failure = runCatching { f.update() }.exceptionOrNull() as GitHubExecutionBlocked
        assertEquals(JsonPrimitive("GITHUB_ISSUE_MUTATION_IDENTITY_UNCONFIRMED"), failure.checkpoint["code"])
        assertEquals(JsonPrimitive(false), failure.checkpoint["verified"])
        assertEquals(1, f.writes)
    }

    @Test fun staleLeaseAndDifferentPayloadOrTaskCannotBorrowAnOldClaim() = runBlocking {
        val directory = Files.createTempDirectory("issue-mutation-scope").toFile()
        try {
            val f = Fixture(directory)
            f.issue = JsonObject(f.issue + ("updated_at" to JsonPrimitive(AFTER)))
            assertTrue(runCatching { f.update() }.isFailure)
            assertEquals(0, f.writes)
            f.issue = issue()
            f.loseResponse = true
            assertTrue(runCatching { f.update() }.exceptionOrNull() is GitHubExecutionBlocked)
            assertTrue(runCatching { f.update(JsonObject(f.args() + ("title" to JsonPrimitive("different payload")))) }.exceptionOrNull() is IllegalArgumentException)
            val other = Fixture(directory, scope = "account:connection:conversation:other-task")
            other.issue = f.issue
            assertTrue(runCatching { other.update() }.exceptionOrNull() is IllegalArgumentException)
            assertEquals(1, f.writes)
            assertEquals(0, other.writes)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun retainedLookupCannotDispatchAfterTheOriginalRequestIsDefinitivelyRejected() = runBlocking {
        val f = Fixture()
        f.pauseWrite = CompletableDeferred()
        f.rejectWrite = true
        val first = async { runCatching { f.update() } }
        f.started.await()
        val inspected = CompletableDeferred<Unit>()
        val continueLookup = CompletableDeferred<Unit>()
        f.afterRetained = {
            inspected.complete(Unit)
            continueLookup.await()
        }
        val second = async { runCatching { f.update() } }
        try {
            inspected.await()
            f.pauseWrite?.complete(Unit)
            assertEquals(422, (first.await().exceptionOrNull() as GitHubRequestRejected).status)
            continueLookup.complete(Unit)
            assertEquals(0, (second.await().exceptionOrNull() as GitHubRequestRejected).status)
            assertEquals(1, f.writes)
            assertEquals(JsonPrimitive("open"), f.issue["state"])
        } finally {
            f.pauseWrite?.complete(Unit)
            continueLookup.complete(Unit)
            first.cancelAndJoin()
            second.cancelAndJoin()
        }
    }

    private class Fixture(directory: File? = null, val scope: String = "account:connection:conversation:task") {
        val store = GitHubRepositoryStateStore(directory)
        val journal = GitHubExecutionJournal(store, scope)
        var issue = issue()
        var reads = 0
        var writes = 0
        var lookups = 0
        var loseResponse = false
        var rejectWrite = false
        var authorized = true
        var readFailure: Exception? = null
        var afterRead: () -> Unit = {}
        var afterResult: () -> Unit = {}
        var afterRetained: suspend () -> Unit = {}
        val started = CompletableDeferred<Unit>()
        var pauseWrite: CompletableDeferred<Unit>? = null

        fun args() = buildJsonObject {
            put("issue_number", 7)
            put("expected_updated_at", BEFORE)
            put("state", "closed")
        }

        suspend fun update(args: JsonObject = args()) = GitHubIssueMutation.update(
            ROOT,
            args,
            read = { path ->
                assertEquals("$ROOT/issues/7", path)
                reads++
                readFailure?.let { throw it }
                issue.also { afterRead() }
            },
            write = { path, method, body, replayOnly ->
                lookups++
                val result = journal.run("http.${method.value}", identity(path, method, body), singleHttpRequest = true) {
                    require(authorized)
                    if (replayOnly) throw GitHubRequestRejected(0, "Receipt lookup cannot dispatch")
                    GitHubMutationAttempts.dispatched()
                    writes++
                    started.complete(Unit)
                    pauseWrite?.await()
                    if (rejectWrite) {
                        GitHubMutationAttempts.rejected()
                        throw GitHubRequestRejected(422, "Original request rejected")
                    }
                    issue = JsonObject(issue + body + ("updated_at" to JsonPrimitive(AFTER)))
                    if (loseResponse) throw IOException("Lost closure response")
                    issue
                }.jsonObject
                if (result["execution"]?.jsonObject?.get("status") != JsonPrimitive("COMPLETED")) throw GitHubExecutionBlocked(result)
                result.also { afterResult() }
            },
            retained = { path, method, body ->
                val key = GitHubRepositoryStateStore.digest("$scope|http.${method.value}|${GitHubExecutionJournal.canonical(identity(path, method, body))}")
                val claimed = store.read(scope, "execution:$key")?.let { it["status"] != JsonPrimitive("REJECTED") } == true
                if (claimed) afterRetained()
                claimed
            },
            requireCurrent = { require(authorized) { "Current account changed" } }
        )
    }

    companion object {
        private const val ROOT = "/repos/o/r"
        private const val BEFORE = "2026-12-12T12:00:00Z"
        private const val AFTER = "2026-12-12T12:01:00Z"
        private fun issue() = buildJsonObject {
            put("id", 1234)
            put("number", 7)
            put("title", "Original issue")
            put("state", "open")
            put("updated_at", BEFORE)
        }
        private fun identity(path: String, method: HttpMethod, body: JsonObject) = buildJsonObject {
            put("method", method.value)
            put("path", path)
            put("body", body)
        }
    }
}
