package dev.chungjungsoo.gptmobile.data.github

import android.content.Context
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticExportGate
import dev.chungjungsoo.gptmobile.data.diagnostics.JavaHeapWorkDeferred
import dev.chungjungsoo.gptmobile.data.localruntime.InferenceAdmission
import dev.chungjungsoo.gptmobile.data.localruntime.ResourceRequest
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import dev.chungjungsoo.gptmobile.data.voice.VoicePlaybackWork
import io.mockk.every
import io.mockk.mockk
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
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
        assertEquals(PhoneRepositoryWarmupQueue.Next.DEFERRED_FOREGROUND, queue.runBatch(work.key, work.id))
        assertEquals(0, calls)
        foreground = false
        assertEquals(PhoneRepositoryWarmupQueue.Next.DEFERRED_FOREGROUND, queue.runBatch(work.key, work.id))
        assertEquals(1, calls)
    }

    @Test fun exportDeferralRetainsTheFrontierAndFailureBudgetAndSchedulesOnlyTheCurrentSelection() = runBlocking {
        val store = GitHubRepositoryStateStore()
        val works = mutableListOf<Work>()
        var fallbackSchedules = 0
        var reads = 0
        val queue = PhoneRepositoryWarmupQueue(
            store,
            { _, _ -> "account" },
            { PhoneRepositoryWarmupActivity.foregroundBusy(false) },
            { response(it, 16, false).also { reads++ } },
            { key, id, replace, continuation -> works += Work(key, id, replace, continuation) },
            {},
            deferredReason = { PhoneRepositoryWarmupActivity.deferred(false) },
            scheduleDeferred = { _, _, _ -> fallbackSchedules++ }
        )
        queue.select(null, selected, 0, false)
        val work = works.single()
        DiagnosticExportGate.acquire().use {
            repeat(4) {
                assertEquals(PhoneRepositoryWarmupQueue.Next.DEFERRED_EXPORT, queue.runBatch(work.key, work.id))
            }
            val deferred = requireNotNull(store.read("phone-source-warmup-v1", "plan:${work.id}"))
            assertEquals(JsonPrimitive("DEFERRED_EXPORT"), deferred["last_batch_outcome"])
            assertEquals(JsonPrimitive("DIAGNOSTIC_EXPORT_FINISHED"), deferred["next_eligible_condition"])
            assertEquals(JsonPrimitive(false), deferred["deferral_is_failure"])
            assertEquals(JsonPrimitive(0), deferred["failures"])
            assertEquals(JsonPrimitive(0), deferred["no_progress"])
            assertEquals(JsonPrimitive(-1), deferred["frontier"])
            assertEquals(0, reads)
            assertFalse(queue.canResume)
        }
        assertTrue(queue.canResume)
        queue.deferWork(work.key, work.id, cachedOnly = false)
        assertEquals(1, fallbackSchedules)
        queue.select(selected, null, 0, false)
        queue.deferWork(work.key, work.id, cachedOnly = false)
        assertEquals(1, fallbackSchedules)
        assertEquals(PhoneRepositoryWarmupQueue.Next.STOP, queue.runBatch(work.key, work.id))
        assertEquals(0, reads)
    }

    @Test fun voicePlaybackDefersAndPreemptsWarmupWithoutDiscardingItsPlanOrConsumingRetries() = runBlocking {
        val store = GitHubRepositoryStateStore()
        val works = mutableListOf<Work>()
        var playback: AutoCloseable? = VoicePlaybackWork.acquire()
        var preemptNext = true
        var calls = 0
        val queue = PhoneRepositoryWarmupQueue(
            store,
            { _, _ -> "account" },
            { PhoneRepositoryWarmupActivity.foregroundBusy(false) },
            { context ->
                calls++
                val budget = requireNotNull(currentCoroutineContext()[PhoneRepositoryWarmupBudget])
                budget.check()
                if (preemptNext) {
                    preemptNext = false
                    playback = VoicePlaybackWork.acquire()
                    budget.check()
                }
                response(context, 16, false)
            },
            { key, id, replace, continuation -> works += Work(key, id, replace, continuation) },
            {}
        )
        try {
            queue.select(null, selected, 0, false)
            val work = works.single()
            assertEquals(PhoneRepositoryWarmupQueue.Next.DEFERRED_FOREGROUND, queue.runBatch(work.key, work.id))
            assertEquals(0, calls)
            playback?.close()
            playback = null
            assertEquals(PhoneRepositoryWarmupQueue.Next.DEFERRED_FOREGROUND, queue.runBatch(work.key, work.id))
            assertEquals(1, calls)
            val deferred = requireNotNull(store.read("phone-source-warmup-v1", "plan:${work.id}"))
            assertEquals(JsonPrimitive("PENDING"), deferred["status"])
            assertEquals(JsonPrimitive(0), deferred["failures"])
            assertEquals(JsonPrimitive(0), deferred["no_progress"])
            playback?.close()
            playback = null
            assertEquals(PhoneRepositoryWarmupQueue.Next.STOP, queue.runBatch(work.key, work.id))
            assertEquals(2, calls)
            val completed = requireNotNull(store.read("phone-source-warmup-v1", "plan:${work.id}"))
            assertEquals(JsonPrimitive("COMPLETE"), completed["status"])
            assertEquals(JsonPrimitive(16), completed["frontier"])
        } finally {
            playback?.close()
        }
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
        assertEquals(PhoneRepositoryWarmupQueue.Next.DEFERRED_CAPACITY, queue.runBatch(work.key, work.id))
        queue.select(selected, selected, 0, true)
        release.complete(Unit)
        assertEquals(PhoneRepositoryWarmupQueue.Next.STOP, running.await())
        queue.continueWork(work.key, work.id)
        assertEquals(1, calls)
        assertEquals(1, works.size)
    }

    @Test fun timedOutBatchesReconcileDurableFrontierBeforeCountingFailures() = runBlocking {
        val store = GitHubRepositoryStateStore()
        val works = mutableListOf<Work>()
        var indexCalls = 0
        var statusCalls = 0
        var frontier = 8
        var more = true
        val queue = PhoneRepositoryWarmupQueue(
            store,
            { _, _ -> "account" },
            { false },
            {
                indexCalls++
                error("READ_DEADLINE after durable source checkpoints")
            },
            { key, id, replace, continuation -> works += Work(key, id, replace, continuation) },
            {},
            status = { context ->
                statusCalls++
                val budget = requireNotNull(currentCoroutineContext()[PhoneRepositoryWarmupBudget])
                assertFalse(budget.cachedOnly)
                budget.check()
                response(context, frontier, more)
            }
        )
        queue.select(null, selected, 0, false)
        val work = works.single()
        assertEquals(PhoneRepositoryWarmupQueue.Next.CONTINUE, queue.runBatch(work.key, work.id))
        val first = requireNotNull(store.read("phone-source-warmup-v1", "plan:${work.id}"))
        assertEquals(JsonPrimitive(8), first["frontier"])
        assertEquals(JsonPrimitive(8), first["indexed"])
        assertEquals(JsonPrimitive(0), first["failures"])
        assertEquals(JsonPrimitive("PENDING"), first["status"])
        frontier = 16
        more = false
        assertEquals(PhoneRepositoryWarmupQueue.Next.STOP, queue.runBatch(work.key, work.id))
        val completed = requireNotNull(store.read("phone-source-warmup-v1", "plan:${work.id}"))
        assertEquals(JsonPrimitive(16), completed["frontier"])
        assertEquals(JsonPrimitive(16), completed["indexed"])
        assertEquals(JsonPrimitive(0), completed["failures"])
        assertEquals(JsonPrimitive("COMPLETE"), completed["status"])
        assertEquals(2, indexCalls)
        assertEquals(2, statusCalls)
    }

    @Test fun timeoutReconciliationYieldsToForegroundWithoutConsumingFailureBudget() = runBlocking {
        val store = GitHubRepositoryStateStore()
        val works = mutableListOf<Work>()
        var foreground = false
        var preempt = true
        val queue = PhoneRepositoryWarmupQueue(
            store,
            { _, _ -> "account" },
            { foreground },
            { error("READ_DEADLINE after durable source checkpoints") },
            { key, id, replace, continuation -> works += Work(key, id, replace, continuation) },
            {},
            status = { context ->
                val budget = requireNotNull(currentCoroutineContext()[PhoneRepositoryWarmupBudget])
                budget.check()
                if (preempt) {
                    preempt = false
                    foreground = true
                    budget.check()
                }
                response(context, 8, true)
            }
        )
        queue.select(null, selected, 0, false)
        val work = works.single()
        assertEquals(PhoneRepositoryWarmupQueue.Next.DEFERRED_FOREGROUND, queue.runBatch(work.key, work.id))
        val deferred = requireNotNull(store.read("phone-source-warmup-v1", "plan:${work.id}"))
        assertEquals(JsonPrimitive(0), deferred["failures"])
        assertEquals(JsonPrimitive(0), deferred["no_progress"])
        assertEquals(JsonPrimitive(-1), deferred["frontier"])
        foreground = false
        assertEquals(PhoneRepositoryWarmupQueue.Next.CONTINUE, queue.runBatch(work.key, work.id))
        val recovered = requireNotNull(store.read("phone-source-warmup-v1", "plan:${work.id}"))
        assertEquals(JsonPrimitive(8), recovered["frontier"])
        assertEquals(JsonPrimitive(0), recovered["failures"])
    }

    @Test fun heapDeferralsFromIndexAndRecoveryStatusPreserveRetryBudget() = runBlocking {
        val store = GitHubRepositoryStateStore()
        val works = mutableListOf<Work>()
        var deferIndex = true
        var statusCalls = 0
        val queue = PhoneRepositoryWarmupQueue(
            store,
            { _, _ -> "account" },
            { false },
            {
                if (deferIndex) throw JavaHeapWorkDeferred()
                error("READ_DEADLINE after durable source checkpoints")
            },
            { key, id, replace, continuation -> works += Work(key, id, replace, continuation) },
            {},
            status = {
                statusCalls++
                throw JavaHeapWorkDeferred()
            }
        )
        queue.select(null, selected, 0, false)
        val work = works.single()
        assertEquals(PhoneRepositoryWarmupQueue.Next.DEFERRED_CAPACITY, queue.runBatch(work.key, work.id))
        assertEquals(0, statusCalls)
        deferIndex = false
        assertEquals(PhoneRepositoryWarmupQueue.Next.DEFERRED_CAPACITY, queue.runBatch(work.key, work.id))
        assertEquals(1, statusCalls)
        val retained = requireNotNull(store.read("phone-source-warmup-v1", "plan:${work.id}"))
        assertEquals(JsonPrimitive("PENDING"), retained["status"])
        assertEquals(JsonPrimitive(0), retained["failures"])
        assertEquals(JsonPrimitive(0), retained["no_progress"])
    }

    @Test fun timeoutReconciliationStillPausesStagnantOrMismatchedProgress() = runBlocking {
        val store = GitHubRepositoryStateStore()
        val works = mutableListOf<Work>()
        val stagnant = PhoneRepositoryWarmupQueue(
            store,
            { _, _ -> "account" },
            { false },
            { error("READ_DEADLINE") },
            { key, id, replace, continuation -> works += Work(key, id, replace, continuation) },
            {},
            status = { context -> response(context, 0, true) }
        )
        stagnant.select(null, selected, 0, false)
        val work = works.single()
        assertEquals(PhoneRepositoryWarmupQueue.Next.CONTINUE, stagnant.runBatch(work.key, work.id))
        repeat(2) { assertEquals(PhoneRepositoryWarmupQueue.Next.RETRY, stagnant.runBatch(work.key, work.id)) }
        assertEquals(PhoneRepositoryWarmupQueue.Next.STOP, stagnant.runBatch(work.key, work.id))
        val paused = requireNotNull(store.read("phone-source-warmup-v1", "plan:${work.id}"))
        assertEquals(JsonPrimitive(3), paused["failures"])
        assertEquals(JsonPrimitive("PAUSED"), paused["status"])

        val otherStore = GitHubRepositoryStateStore()
        val otherWorks = mutableListOf<Work>()
        val wrongRevision = PhoneRepositoryWarmupQueue(
            otherStore,
            { _, _ -> "account" },
            { false },
            { error("READ_DEADLINE") },
            { key, id, replace, continuation -> otherWorks += Work(key, id, replace, continuation) },
            {},
            status = { context -> response(context.copy(commitSha = "b".repeat(40)), 8, true) }
        )
        wrongRevision.select(null, selected, 0, false)
        val other = otherWorks.single()
        assertEquals(PhoneRepositoryWarmupQueue.Next.STOP, wrongRevision.runBatch(other.key, other.id))
        val rejected = requireNotNull(otherStore.read("phone-source-warmup-v1", "plan:${other.id}"))
        assertEquals(JsonPrimitive("PAUSED"), rejected["status"])
        assertEquals(JsonPrimitive(-1), rejected["frontier"])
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

    @Test fun cachedPhaseContinuesOfflineThenHandsOnlyMissingSourcesToNetworkWork() = runBlocking {
        val works = mutableListOf<Pair<Work, Boolean>>()
        var cachedCalls = 0
        var remoteCalls = 0
        val queue = PhoneRepositoryWarmupQueue(
            GitHubRepositoryStateStore(),
            { _, _ -> "account" },
            { false },
            { response(it, 16, false).also { remoteCalls++ } },
            { key, id, replace, continuation -> works += Work(key, id, replace, continuation) to false },
            {},
            cachedIndex = { context ->
                assertTrue(requireNotNull(currentCoroutineContext()[PhoneRepositoryWarmupBudget]).cachedOnly)
                cachedCalls++
                kotlinx.serialization.json.JsonObject(
                    response(context, cachedCalls * 8, true) + buildJsonObject {
                        put("cached_preparation_complete", cachedCalls == 2)
                        put("network_pending", true)
                    }
                )
            },
            scheduleCached = { key, id, replace, continuation -> works += Work(key, id, replace, continuation) to true }
        )
        queue.select(null, selected, 0, false)
        val work = works.single().first
        assertTrue(works.single().second)
        assertEquals(PhoneRepositoryWarmupQueue.Next.CONTINUE, queue.runBatch(work.key, work.id, cachedOnly = true))
        queue.continueWork(work.key, work.id, cachedOnly = true)
        assertTrue(works.last().second)
        assertEquals(PhoneRepositoryWarmupQueue.Next.NETWORK, queue.runBatch(work.key, work.id, cachedOnly = true))
        queue.continueWork(work.key, work.id, cachedOnly = false)
        assertFalse(works.last().second)
        assertEquals(0, remoteCalls)
        assertEquals(PhoneRepositoryWarmupQueue.Next.STOP, queue.runBatch(work.key, work.id))
        assertEquals(1, remoteCalls)
    }

    @Test fun taskPriorityCannotCreateASelectionOrCrossItsAuthorityAndRevision() = runBlocking {
        val store = GitHubRepositoryStateStore()
        val works = mutableListOf<Work>()
        var authority: String? = "account"
        val queue = PhoneRepositoryWarmupQueue(store, { _, _ -> authority }, { false }, { response(it, 16, false) }, { key, id, replace, continuation -> works += Work(key, id, replace, continuation) }, {})
        assertFalse(queue.prioritize(selected, listOf("src/Task.kt")))
        queue.select(null, selected, 0, false)
        val work = works.single()
        assertEquals(PhoneRepositoryWarmupQueue.Next.STOP, queue.runBatch(work.key, work.id))
        assertFalse(queue.prioritize(selected.copy(commitSha = "b".repeat(40)), listOf("src/Task.kt")))
        assertTrue(queue.prioritize(selected, listOf("src/Task.kt")))
        assertEquals(listOf("src/Task.kt"), RepositorySourcePriority.hints(store, "account", "owner", "repo", selected.commitSha))
        assertEquals(2, works.size)
        assertTrue(works.last().replace)
        assertFalse(queue.prioritize(selected, listOf("src/Task.kt")))
        authority = null
        assertFalse(queue.prioritize(selected, listOf("src/Forbidden.kt")))
        assertEquals(listOf("src/Task.kt"), RepositorySourcePriority.hints(store, "account", "owner", "repo", selected.commitSha))
    }

    @Test fun completeSupportedSourceStillHydratesMissingFeatureMapsAndTextCandidates() = runBlocking {
        val works = mutableListOf<Work>()
        val queue = PhoneRepositoryWarmupQueue(
            GitHubRepositoryStateStore(),
            { _, _ -> "account" },
            { false },
            { error("Cached phase cannot download metadata") },
            { key, id, replace, continuation -> works += Work(key, id, replace, continuation) },
            {},
            cachedIndex = {
                kotlinx.serialization.json.JsonObject(
                    response(it, 16, false) + buildJsonObject {
                        put("cached_preparation_complete", true)
                        put("network_pending", true)
                    }
                )
            }
        )
        queue.select(null, selected, 0, false)
        val work = works.single()
        assertEquals(PhoneRepositoryWarmupQueue.Next.NETWORK, queue.runBatch(work.key, work.id, cachedOnly = true))
    }

    @Test fun aLateBatchCannotFinishOrPauseAReplacementPriorityGeneration() = runBlocking {
        val store = GitHubRepositoryStateStore()
        val works = mutableListOf<Work>()
        val entered = CompletableDeferred<Unit>()
        val released = CompletableDeferred<Unit>()
        var calls = 0
        val queue = PhoneRepositoryWarmupQueue(
            store,
            { _, _ -> "account" },
            { false },
            {
                if (++calls == 1) {
                    entered.complete(Unit)
                    released.await()
                }
                response(it, 16, false)
            },
            { key, id, replace, continuation -> works += Work(key, id, replace, continuation) },
            {}
        )
        queue.select(null, selected, 0, false)
        val work = works.single()
        val old = async { queue.runBatch(work.key, work.id) }
        entered.await()
        assertTrue(queue.prioritize(selected, listOf("src/NewTask.kt")))
        released.complete(Unit)
        assertEquals(PhoneRepositoryWarmupQueue.Next.STOP, old.await())
        assertEquals(kotlinx.serialization.json.JsonPrimitive("PENDING"), store.read("phone-source-warmup-v1", "plan:${work.id}")?.get("status"))
        assertEquals(PhoneRepositoryWarmupQueue.Next.STOP, queue.runBatch(work.key, work.id))
        assertEquals(2, calls)
        assertTrue(queue.prioritize(selected, listOf("src/NewTask.kt")))
        assertEquals(kotlinx.serialization.json.JsonPrimitive(2), store.read("phone-source-warmup-v1", "plan:${work.id}")?.get("priority_revision"))
    }

    @Test fun remoteModelWorkAllowsHydrationWhileLocalInferenceStillYields() = runBlocking {
        val works = mutableListOf<Work>()
        var calls = 0
        val queue = PhoneRepositoryWarmupQueue(
            GitHubRepositoryStateStore(),
            { _, _ -> "account" },
            { InferenceAdmission.hasLocalRuntimeWork || InferenceAdmission.isExclusiveBusy },
            { response(it, ++calls * 8, calls < 2) },
            { key, id, replace, continuation -> works += Work(key, id, replace, continuation) },
            {}
        )
        queue.select(null, selected, 0, false)
        val work = works.single()
        InferenceAdmission.shared(ResourceRequest.local("local-generation")) {
            assertEquals(PhoneRepositoryWarmupQueue.Next.DEFERRED_FOREGROUND, queue.runBatch(work.key, work.id))
            assertEquals(0, calls)
        }
        InferenceAdmission.shared(ResourceRequest.remote("remote-generation", "endpoint")) {
            assertEquals(PhoneRepositoryWarmupQueue.Next.CONTINUE, queue.runBatch(work.key, work.id))
            assertEquals(1, calls)
        }
        assertEquals(PhoneRepositoryWarmupQueue.Next.STOP, queue.runBatch(work.key, work.id))
    }

    @Test fun reorderedWarmupCountsItsNewFrontierWithoutLosingPriorCoverage() = runBlocking {
        val works = mutableListOf<Work>()
        var first = true
        var frontier = 0
        val queue = PhoneRepositoryWarmupQueue(
            GitHubRepositoryStateStore(),
            { _, _ -> "account" },
            { false },
            { context ->
                if (first) {
                    first = false
                    response(context, 16, false)
                } else {
                    kotlinx.serialization.json.JsonObject(response(context, ++frontier, true) + ("graph" to response(context, 16, true).getValue("graph")))
                }
            },
            { key, id, replace, continuation -> works += Work(key, id, replace, continuation) },
            {}
        )
        queue.select(null, selected, 0, false)
        val work = works.single()
        assertEquals(PhoneRepositoryWarmupQueue.Next.STOP, queue.runBatch(work.key, work.id))
        assertTrue(queue.prioritize(selected, listOf("src/Focused.kt")))
        repeat(4) { assertEquals(PhoneRepositoryWarmupQueue.Next.CONTINUE, queue.runBatch(work.key, work.id)) }
    }
}
