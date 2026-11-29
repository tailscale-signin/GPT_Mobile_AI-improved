package dev.chungjungsoo.gptmobile.data.github

import android.content.Context
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import io.mockk.every
import io.mockk.mockk
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneRepositoryWarmupQueueTest {
    private val selected = GitHubConversationContext("connection", "owner", "repo", "main", "a".repeat(40), "profile")
    private data class Work(val key: String, val id: String, val replace: Boolean, val continuation: Boolean)

    private fun response(context: GitHubConversationContext, frontier: Int, more: Boolean) = buildJsonObject {
        put("prepared_through", frontier)
        put("total_paths", 16)
        put("eligible_paths", 16)
        put("preparation_finished", !more)
        put("has_more", more)
        put(
            "graph",
            buildJsonObject {
                put("repository", context.repository.fullName)
                put("branch", context.ref)
                put("commit_sha", context.commitSha)
                put("source", "phone")
                put("processed_files", frontier)
                put("coverage_complete", !more)
            }
        )
    }

    @Test fun durableSelectionResumesInANewQueueAndOnlySchedulesOpaqueUniqueKeys() = runBlocking {
        val directory = Files.createTempDirectory("phone-warmup").toFile()
        try {
            val android = mockk<Context>()
            every { android.noBackupFilesDir } returns directory
            val keys = mutableMapOf<String, ByteArray>()
            val vault = object : SecretVault {
                override suspend fun put(secretRef: String, secret: ByteArray) {
                    keys[secretRef] = secret.copyOf()
                }
                override suspend fun read(secretRef: String): ByteArray? = keys[secretRef]?.copyOf()
                override suspend fun delete(secretRef: String) {
                    keys.remove(secretRef)
                }
            }
            val works = mutableListOf<Work>()
            var calls = 0
            fun queue(store: GitHubRepositoryStateStore) = PhoneRepositoryWarmupQueue(store, { _, _ -> "account" }, { false }, { context -> response(context, ++calls * 8, calls < 2) }, { key, id, replace, continuation -> works += Work(key, id, replace, continuation) }, {})
            val original = queue(GitHubRepositoryStateStore(android, vault))
            original.select(null, selected, 0, false)
            val first = works.single()
            assertTrue(first.replace)
            assertTrue(first.key.matches(Regex("[a-f0-9]{64}")))
            assertTrue(first.id.matches(Regex("[a-f0-9]{64}")))
            original.select(selected, selected.copy(observedAtMillis = 42), 0, false)
            assertEquals(first.id, works.last().id)
            assertFalse(works.last().replace)
            val restored = queue(GitHubRepositoryStateStore(android, vault))
            assertEquals(PhoneRepositoryWarmupQueue.Next.CONTINUE, restored.runBatch(first.key, first.id))
            restored.continueWork(first.key, first.id)
            assertTrue(works.last().continuation)
            assertEquals(PhoneRepositoryWarmupQueue.Next.STOP, restored.runBatch(first.key, first.id))
            assertEquals(2, calls)
            assertEquals(PhoneRepositoryWarmupQueue.Next.STOP, restored.runBatch(first.key, first.id))
            assertEquals(2, calls)
            val files = directory.walkTopDown().filter { it.isFile }.toList()
            assertTrue(files.isNotEmpty())
            assertTrue(files.none { it.readBytes().toString(Charsets.UTF_8).contains("owner") })
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun unknownPrivateAndRevokedSelectionsNeverDispatchAndChangedHeadInvalidatesTheOldPlan() = runBlocking {
        val work = mutableListOf<Work>()
        var calls = 0
        var authority: String? = "account"
        val queue = PhoneRepositoryWarmupQueue(GitHubRepositoryStateStore(), { _, _ -> authority }, { false }, { response(it, 16, false).also { calls++ } }, { key, id, replace, continuation -> work += Work(key, id, replace, continuation) }, {})
        queue.select(null, selected, 0, null)
        queue.select(null, selected, 0, true)
        assertTrue(work.isEmpty())
        queue.select(null, selected, 0, false)
        val old = work.last()
        val head = selected.copy(commitSha = "b".repeat(40))
        queue.select(selected, head, 0, false)
        val current = work.last()
        assertEquals(old.key, current.key)
        assertTrue(old.id != current.id)
        assertEquals(PhoneRepositoryWarmupQueue.Next.STOP, queue.runBatch(old.key, old.id))
        authority = "different-account"
        assertEquals(PhoneRepositoryWarmupQueue.Next.STOP, queue.runBatch(current.key, current.id))
        authority = null
        queue.select(head, head, 0, false)
        assertEquals(PhoneRepositoryWarmupQueue.Next.STOP, queue.runBatch(current.key, current.id))
        assertEquals(0, calls)
    }

    @Test fun foregroundWorkYieldsBeforeDispatchAndBetweenBlobCheckpoints() = runBlocking {
        val works = mutableListOf<Work>()
        var foreground = true
        var calls = 0
        val queue = PhoneRepositoryWarmupQueue(
            GitHubRepositoryStateStore(),
            { _, _ -> "account" },
            { foreground },
            { context ->
                calls++
                val budget = requireNotNull(currentCoroutineContext()[PhoneRepositoryWarmupBudget])
                budget.check()
                foreground = true
                budget.check()
                response(context, 16, false)
            },
            { key, id, replace, continuation -> works += Work(key, id, replace, continuation) },
            {}
        )
        queue.select(null, selected, 0, false)
        val work = works.single()
        assertEquals(PhoneRepositoryWarmupQueue.Next.RETRY, queue.runBatch(work.key, work.id))
        assertEquals(0, calls)
        foreground = false
        assertEquals(PhoneRepositoryWarmupQueue.Next.RETRY, queue.runBatch(work.key, work.id))
        assertEquals(1, calls)
    }

    @Test fun concurrentWorkersCoalesceAndLateSupersededResultsCannotScheduleMoreWork() = runBlocking {
        val works = mutableListOf<Work>()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var calls = 0
        val queue = PhoneRepositoryWarmupQueue(GitHubRepositoryStateStore(), { _, _ -> "account" }, { false }, {
            calls++
            started.complete(Unit)
            release.await()
            response(it, 8, true)
        }, { key, id, replace, continuation -> works += Work(key, id, replace, continuation) }, {})
        queue.select(null, selected, 0, false)
        val work = works.single()
        val running = async { queue.runBatch(work.key, work.id) }
        started.await()
        assertEquals(PhoneRepositoryWarmupQueue.Next.RETRY, queue.runBatch(work.key, work.id))
        queue.select(selected, selected, 0, true)
        release.complete(Unit)
        assertEquals(PhoneRepositoryWarmupQueue.Next.STOP, running.await())
        queue.continueWork(work.key, work.id)
        assertEquals(1, calls)
        assertEquals(1, works.size)
    }

    @Test fun unchangedSuccessfulRepliesPauseAfterThreeStalledBatches() = runBlocking {
        val works = mutableListOf<Work>()
        var calls = 0
        val queue = PhoneRepositoryWarmupQueue(GitHubRepositoryStateStore(), { _, _ -> "account" }, { false }, { response(it, 0, true).also { calls++ } }, { key, id, replace, continuation -> works += Work(key, id, replace, continuation) }, {})
        queue.select(null, selected, 0, false)
        val work = works.single()
        repeat(3) { assertEquals(PhoneRepositoryWarmupQueue.Next.CONTINUE, queue.runBatch(work.key, work.id)) }
        assertEquals(PhoneRepositoryWarmupQueue.Next.STOP, queue.runBatch(work.key, work.id))
        assertEquals(PhoneRepositoryWarmupQueue.Next.STOP, queue.runBatch(work.key, work.id))
        assertEquals(4, calls)
    }

    @Test fun explicitReselectionRetriesPausedCoverageWithoutRestartingOnOrdinarySelection() = runBlocking {
        for (switchRepository in listOf(false, true)) {
            val works = mutableListOf<Work>()
            val store = GitHubRepositoryStateStore()
            var calls = 0
            var enabled = true
            val queue = PhoneRepositoryWarmupQueue(store, { _, _ -> "account".takeIf { enabled } }, { false }, { response(it, 8, true).also { calls++ } }, { key, id, replace, continuation -> works += Work(key, id, replace, continuation) }, {})
            queue.select(null, selected, 0, false)
            val work = works.single()
            repeat(3) { assertEquals(PhoneRepositoryWarmupQueue.Next.CONTINUE, queue.runBatch(work.key, work.id)) }
            assertEquals(PhoneRepositoryWarmupQueue.Next.STOP, queue.runBatch(work.key, work.id))
            val paused = requireNotNull(store.read("phone-source-warmup-v1", "plan:${work.id}"))
            repeat(2) { queue.select(selected, selected.copy(observedAtMillis = 42), 0, false) }
            assertEquals(1, works.size)
            assertEquals(PhoneRepositoryWarmupQueue.Next.STOP, queue.runBatch(work.key, work.id))
            assertEquals(4, calls)
            if (switchRepository) {
                val other = selected.copy(repo = "other")
                queue.select(selected, other, 0, false)
                queue.select(other, selected, 0, false)
            } else {
                enabled = false
                queue.select(selected, selected, 0, false)
                enabled = true
                queue.select(selected, selected, 0, false)
            }
            assertEquals(work.id, works.last().id)
            assertTrue(works.last().replace)
            val resumed = requireNotNull(store.read("phone-source-warmup-v1", "plan:${work.id}"))
            for (field in listOf("frontier", "indexed", "inventory")) assertEquals(paused[field], resumed[field])
            repeat(2) { assertEquals(PhoneRepositoryWarmupQueue.Next.CONTINUE, queue.runBatch(work.key, work.id)) }
            assertEquals(PhoneRepositoryWarmupQueue.Next.STOP, queue.runBatch(work.key, work.id))
            assertEquals(PhoneRepositoryWarmupQueue.Next.STOP, queue.runBatch(work.key, work.id))
            assertEquals(7, calls)
        }
    }

    @Test fun reenabledAuthorityGrantsOnlyThreeMoreAttemptsAfterTransientFailures() = runBlocking {
        val works = mutableListOf<Work>()
        var calls = 0
        var enabled = true
        val queue = PhoneRepositoryWarmupQueue(GitHubRepositoryStateStore(), { _, _ -> "account".takeIf { enabled } }, { false }, {
            calls++
            error("Temporary source request failure")
        }, { key, id, replace, continuation -> works += Work(key, id, replace, continuation) }, {})
        queue.select(null, selected, 0, false)
        val work = works.single()
        repeat(2) { assertEquals(PhoneRepositoryWarmupQueue.Next.RETRY, queue.runBatch(work.key, work.id)) }
        assertEquals(PhoneRepositoryWarmupQueue.Next.STOP, queue.runBatch(work.key, work.id))
        queue.select(selected, selected, 0, false)
        assertEquals(PhoneRepositoryWarmupQueue.Next.STOP, queue.runBatch(work.key, work.id))
        assertEquals(3, calls)
        enabled = false
        queue.select(selected, selected, 0, false)
        enabled = true
        queue.select(selected, selected, 0, false)
        repeat(2) { assertEquals(PhoneRepositoryWarmupQueue.Next.RETRY, queue.runBatch(work.key, work.id)) }
        assertEquals(PhoneRepositoryWarmupQueue.Next.STOP, queue.runBatch(work.key, work.id))
        assertEquals(PhoneRepositoryWarmupQueue.Next.STOP, queue.runBatch(work.key, work.id))
        assertEquals(6, calls)
    }

    @Test fun cacheOptOutCancelsTheScheduledPlanAndRejectsAnInFlightCheckpoint() = runBlocking {
        val works = mutableListOf<Work>()
        val cancelled = mutableListOf<String>()
        var enabled = true
        val started = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val queue = PhoneRepositoryWarmupQueue(GitHubRepositoryStateStore(), { _, _ -> "account".takeIf { enabled } }, { false }, {
            started.complete(Unit)
            resume.await()
            requireNotNull(currentCoroutineContext()[PhoneRepositoryWarmupBudget]).check()
            response(it, 8, true)
        }, { key, id, replace, continuation -> works += Work(key, id, replace, continuation) }, cancelled::add)
        queue.select(null, selected, 0, false)
        val work = works.single()
        val active = async { queue.runBatch(work.key, work.id) }
        started.await()
        enabled = false
        queue.select(selected, selected, 0, false)
        resume.complete(Unit)
        assertEquals(listOf(work.key), cancelled)
        assertEquals(PhoneRepositoryWarmupQueue.Next.STOP, active.await())
        queue.continueWork(work.key, work.id)
        assertEquals(1, works.size)
    }

    @Test fun privateOrUnresolvedSelectionsPersistNoRepositoryPlan() = runBlocking {
        val directory = Files.createTempDirectory("private-phone-warmup").toFile()
        try {
            val queue = PhoneRepositoryWarmupQueue(GitHubRepositoryStateStore(directory), { _, _ -> error("Privacy must reject before authority lookup") }, { false }, { error("Must not prepare private source") }, { _, _, _, _ -> error("Must not schedule private source") }, {})
            queue.select(null, selected, 0, null)
            queue.select(null, selected, 0, true)
            assertTrue(directory.walkTopDown().none { it.isFile })
        } finally {
            directory.deleteRecursively()
        }
    }
}
