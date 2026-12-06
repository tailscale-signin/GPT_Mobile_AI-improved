package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticExportGate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneRepositoryExportAdmissionTest {
    @Test fun capturePreemptsBoundedWarmupWithoutConsumingItsFailureOrResumeBudget() = runBlocking {
        val selected = GitHubConversationContext("connection", "owner", "repo", "main", "a".repeat(40), "profile")
        val store = GitHubRepositoryStateStore()
        var work: Pair<String, String>? = null
        var calls = 0
        var entered = CompletableDeferred<Unit>()
        var release = CompletableDeferred<Unit>()
        val queue = PhoneRepositoryWarmupQueue(
            store,
            { _, _ -> "account" },
            { false },
            { context ->
                calls++
                entered.complete(Unit)
                release.await()
                requireNotNull(currentCoroutineContext()[PhoneRepositoryWarmupBudget]).check()
                response(context)
            },
            { key, id, _, _ -> work = key to id },
            {}
        )
        queue.select(null, selected, 0, false)
        val (key, id) = requireNotNull(work)
        repeat(4) {
            entered = CompletableDeferred()
            release = CompletableDeferred()
            val batch = async { queue.runBatch(key, id) }
            entered.await()
            var captured = false
            val export = async(start = CoroutineStart.UNDISPATCHED) { DiagnosticExportGate.run { captured = true } }
            try {
                assertTrue(DiagnosticExportGate.isActive)
                assertFalse(captured)
                release.complete(Unit)
                assertEquals(PhoneRepositoryWarmupQueue.Next.DEFERRED_EXPORT, batch.await())
                export.await()
                assertTrue(captured)
                val plan = requireNotNull(store.read("phone-source-warmup-v1", "plan:$id"))
                assertEquals(JsonPrimitive("PENDING"), plan["status"])
                assertEquals(JsonPrimitive(0), plan["failures"])
                assertEquals(JsonPrimitive(0), plan["no_progress"])
            } finally {
                release.complete(Unit)
                batch.cancelAndJoin()
                export.cancelAndJoin()
            }
        }
        entered = CompletableDeferred()
        release = CompletableDeferred<Unit>().also { it.complete(Unit) }
        assertEquals(PhoneRepositoryWarmupQueue.Next.STOP, queue.runBatch(key, id))
        assertEquals(5, calls)
    }

    private fun response(context: GitHubConversationContext): JsonObject = buildJsonObject {
        put("prepared_through", 1)
        put("total_paths", 1)
        put("eligible_paths", 1)
        put("preparation_finished", true)
        put("has_more", false)
        put(
            "graph",
            buildJsonObject {
                put("repository", context.repository.fullName)
                put("branch", context.ref)
                put("commit_sha", context.commitSha)
                put("source", "phone")
                put("processed_files", 1)
                put("coverage_complete", true)
            }
        )
    }
}
