package dev.chungjungsoo.gptmobile.data.openrouter

import android.app.Notification
import android.content.Context
import android.content.pm.ServiceInfo
import androidx.test.core.app.ApplicationProvider
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.openrouter.account.OpenRouterIdentity
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import dev.chungjungsoo.gptmobile.domain.model.OpenRouterSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34, 36])
class PrivateBatchTest {
    private val strict = OpenRouterSettings(
        "fixture",
        noRemoteResponseStorage = true,
        routing = OpenRouterProviderRouting(zdr = true, dataCollection = "deny", only = listOf("example"), allowFallbacks = false),
        revision = 5
    )
    private val model = OpenRouterModelItem(
        "studio/text",
        pricing = OpenRouterPricing("0.000002", "0.000004"),
        architecture = Json.parseToJsonElement("""{"input_modalities":["text"],"output_modalities":["text"]}""").jsonObject
    )
    private val catalog = listOf(model, model.copy(id = "studio/text:batch", pricing = OpenRouterPricing("0.000001", "0.000002")))
    private val revision = OpenRouterIdentity.revision("connection", strict.baseUrl, strict.apiKey)
    private val review = BatchModeReview(revision, strict.revision, batchModeModels(catalog, BatchExecution.PRIVATE).single())
    private val answer = """{"choices":[{"message":{"content":"answer"}}]}"""
    private val vault = object : SecretVault {
        val data = mutableMapOf<String, ByteArray>()
        override suspend fun put(secretRef: String, secret: ByteArray) {
            require(secret.size <= 65536 && secretRef.matches(Regex("[A-Za-z0-9_-]{1,128}")))
            data[secretRef] = secret.copyOf()
        }
        override suspend fun read(secretRef: String) = data[secretRef]?.copyOf()
        override suspend fun references() = data.keys.toSet()
        override suspend fun delete(secretRef: String) {
            data.remove(secretRef)
        }
    }

    @Test fun bothOptionsResolveOnlyForThisJobAcrossAllSevenLevels() = runBlocking {
        val original = Json.encodeToString(strict)
        assertEquals(BatchExecution.PRIVATE, review.execution)
        assertNotNull(batchModeBlock(strict))
        var calls = 0
        for (mode in BatchExecution.entries) {
            val privateJob = mode == BatchExecution.PRIVATE
            val effective = strict.forBatch(mode)
            assertNull(executionBlock(strict, mode))
            val selected = batchModeModels(catalog, mode).single()
            assertEquals(if (privateJob) "2" else "1", selected.inputPrice)
            assertEquals(if (privateJob) "studio/text" else "studio/text:batch", selected.id)
            for (level in 0..6) {
                val approved = review.copy(execution = mode, model = selected, level = level)
                submitReviewedBatch(approved, "one\n\ntwo", effective, revision, catalog, true, false) { slug, rows ->
                    calls++
                    assertEquals("studio/text", slug)
                    assertEquals(listOf("row-1", "row-3"), rows.map { it.customId })
                    val client = OpenRouterBatchClient("fixture", policy = requireNotNull(effective.routing), noRemoteStorage = effective.noRemoteResponseStorage)
                    if (privateJob) {
                        val body = client.privateBody(slug, "one")
                        assertFalse(body.getBoolean("store"))
                        assertTrue(body.getJSONObject("provider").getBoolean("zdr"))
                        assertEquals("deny", body.getJSONObject("provider").getString("data_collection"))
                        assertFalse(body.has("requests"))
                        assertThrows(IllegalArgumentException::class.java) { client.buildBatchPayload("/v1/chat/completions", slug, rows) }
                    } else {
                        val payload = JSONObject(client.buildBatchPayload("/v1/chat/completions", slug, rows))
                        val provider = payload.getJSONObject("provider")
                        assertFalse(provider.has("zdr") || provider.has("data_collection"))
                        assertFalse(provider.getBoolean("allow_fallbacks"))
                        assertEquals("example", provider.getJSONArray("only").getString(0))
                        assertThrows(IllegalArgumentException::class.java) { client.privateBody(slug, "one") }
                    }
                    BatchMeta("job", "in_progress", privateBatch = privateJob)
                }
            }
        }
        assertEquals(BatchExecution.entries.size * IntelligenceEffort.entries.size, calls)
        assertEquals(original, Json.encodeToString(strict))
        assertNotNull(batchModeBlock(strict))
    }

    @Test fun changingPriceLaneOrPolicyCannotSilentlyFallBack() {
        val privateJob = OpenRouterSettings("fixture", responseCachingEnabled = true).forBatch(BatchExecution.PRIVATE)
        assertFalse(privateJob.responseCachingEnabled)
        assertTrue(privateJob.noRemoteResponseStorage && privateJob.routing?.zdr == true)
        assertEquals("deny", privateJob.routing?.dataCollection)
        val capped = strict.copy(routing = strict.routing!!.copy(maxPrice = OpenRouterMaxPrice(prompt = JsonPrimitive(0))))
        assertNotNull(executionBlock(capped, BatchExecution.DISCOUNTED))
        assertNull(executionBlock(capped, BatchExecution.PRIVATE))
        for (mode in BatchExecution.entries) {
            assertNotNull(executionBlock(strict.copy(batchingEnabled = false), mode))
            assertNotNull(executionBlock(strict.copy(baseUrl = "https://example.invalid"), mode))
            val wrongOffer = batchModeModels(catalog, BatchExecution.entries.single { it != mode }).single()
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking {
                    submitReviewedBatch(review.copy(model = wrongOffer, execution = mode), "one", strict.forBatch(mode), revision, catalog, true, false) { _, _ ->
                        error("Mismatched price reached transport")
                    }
                }
            }
        }
    }

    @Test fun nonStreamingProviderFailuresKeepPartialTextWithoutBulkReplay() = runBlocking {
        val store = PrivateBatchStore(vault)
        val responses = listOf(
            """{"choices":[{"message":{"content":"partial text"},"finish_reason":"error","error":{"code":500}}]}""",
            """{"choices":[{"message":{"content":null}}]}""",
            """{"choices":[{"message":{"content":"   "}}]}""",
            """{"choices":[{"message":{"content":"blocked"},"finish_reason":"content_filter"}]}""",
            """{"choices":[{"message":{"content":"started"},"error":{"code":422}}]}""",
            """{"choices":[{"message":{"content":[{"type":"text","text":"Valid"}]}}]}"""
        )
        val prompts = responses.indices.joinToString("\n")
        val job = store.create(review, prompts)
        val send: suspend (String) -> String = { responses[it.toInt()] }
        val finished = requireNotNull(store.execute(job.id) { send })
        assertEquals(1, finished.meta().completedRequests)
        assertEquals(5, finished.meta().failedRequests)
        val result = JSONObject(PrivateBatchStore(vault).export(revision, job.id)!!).getJSONArray("results")
        assertTrue(result.getJSONObject(0).getString("error").contains("partial text"))
        for (index in 0..4) assertTrue(result.getJSONObject(index).getBoolean("check_usage"))
        assertTrue(result.getJSONObject(5).has("response"))
    }

    @Test fun restartKeepsLargeRowsFailedRetriesAndAccountIsolation() = runBlocking {
        val store = PrivateBatchStore(vault)
        val large = "雪".repeat(40_000)
        val text = batchPromptRow("first\nsecond") + "\n\n" + large
        val job = store.create(review, text)
        val prompts = mutableListOf<String>()
        val send: suspend (String) -> String = {
            prompts.add(it)
            if (it == large) throw BatchHttpException(400)
            answer.replace("answer", large)
        }
        val completed = requireNotNull(store.execute(job.id) { send })
        assertEquals(listOf("first\nsecond", large), prompts)
        assertEquals(1, completed.meta().failedRequests)
        val restored = PrivateBatchStore(vault)
        val history = restored.history(revision, job.id)
        assertEquals(large, history.prompts.getValue("row-3"))
        assertEquals(review.model.id, history.modelId)
        assertTrue(restored.jobs("another").isEmpty())
        assertNull(restored.export("another", job.id))
        val result = JSONObject(restored.export(revision, job.id)!!).getJSONArray("results")
        assertEquals("row-1", result.getJSONObject(0).getString("custom_id"))
        assertEquals("row-3", result.getJSONObject(1).getString("custom_id"))
        assertTrue(result.getJSONObject(1).has("error"))
        assertFalse(result.getJSONObject(1).has("check_usage"))
        assertEquals(completed, restored.execute(job.id) { error("Replayed completed job") })
        val remote = BatchMeta(job.id, "validating")
        assertTrue(mergeBatchJobs(restored.jobs(revision), listOf(remote)).single().privateBatch)
        restored.forget(revision, job.id)
        assertTrue(vault.data.isEmpty())
    }

    @Test fun previousKeysRemainLocalAndSeparateFromCurrentAndOtherConnections() = runBlocking {
        val store = PrivateBatchStore(vault)
        val rotated = OpenRouterIdentity.revision("connection", strict.baseUrl, "rotated")
        val old = store.create(review, "old prompt", "connection")
        val legacy = store.create(review.copy(revision = "legacy"), "legacy prompt")
        val unknownActive = store.create(review.copy(revision = "legacy"), "unassigned")
        val other = store.create(review.copy(revision = "unrelated"), "another account", "other")
        val current = store.create(review.copy(revision = rotated), "current", "connection")
        val send: suspend (String) -> String = { answer }
        for (job in listOf(old, legacy, other)) store.execute(job.id) { send }

        val restored = PrivateBatchStore(vault)
        assertEquals(listOf(current.meta()), restored.jobs(rotated))
        assertNull(restored.export(rotated, old.id))
        assertTrue(restored.history(rotated, old.id).prompts.isEmpty())
        assertFalse(old.matches("connection", "rotated", strict))
        val previous = restored.previousJobs("connection", rotated)
        assertEquals(setOf(old.id, legacy.id), previous.map { it.id }.toSet())
        assertTrue(restored.previousJobs("other", rotated).none { it.id == old.id })
        assertEquals(unknownActive, restored.get(unknownActive.id))
        val saved = previous.single { it.id == old.id }
        assertEquals("old prompt", restored.history(saved.revision, saved.id).prompts["row-1"])
        assertTrue(requireNotNull(restored.export(saved.revision, saved.id)).contains("answer"))
        assertNull(restored.resumeJob(rotated, saved.id))
        restored.forget(saved.revision, saved.id)
        assertTrue(vault.references().none { it.startsWith(saved.id) })
        assertEquals(legacy.id, restored.previousJobs("connection", rotated).single().id)
        restored.pause(unknownActive.revision, unknownActive.id)
        val pausedLegacy = restored.previousJobs("connection", rotated).single { it.id == unknownActive.id }
        assertTrue(pausedLegacy.paused)
        assertFalse(pausedLegacy.inFlight)
        restored.stop(pausedLegacy.revision, pausedLegacy.id, "Cancelled")
        restored.forget(pausedLegacy.revision, pausedLegacy.id)
        assertNull(restored.get(pausedLegacy.id))
        assertEquals(current, restored.get(current.id))
        assertNotNull(restored.export(other.revision, other.id))
    }

    @Test fun replacingAKeyDoesNotResetThePrivateJobLimitOrReplayOldWork() = runBlocking {
        val store = PrivateBatchStore(vault)
        val paused = store.create(review, "unsent", "connection")
        store.pause(revision, paused.id)
        val previous = store.previousJobs("connection", "rotated").single()
        assertTrue(previous.paused)
        assertNull(store.resumeJob("rotated", previous.id))
        assertThrows(PrivateBatchCapacityExceeded::class.java) {
            runBlocking { store.requireSpace("rotated", MAX_BATCH_JOBS, "connection") }
        }
        store.requireSpace("rotated", MAX_BATCH_JOBS, "another")
        val stopped = requireNotNull(store.stop(previous.revision, previous.id, "Cancelled"))
        assertTrue(stopped.done && stopped.cancelled)
        assertEquals(1, stopped.meta().unsentRequests)
        store.forget(previous.revision, previous.id)
        assertTrue(store.previousJobs("connection", "rotated").isEmpty())
    }

    @Test fun privateResearchReceiptsKeepDistinctSourcesAfterRestartAndRemoteExpiry() = runBlocking {
        val references = mapOf("row-1" to "First paper", "row-3" to "Second paper")
        val plan = BatchRunPlan(review.copy(jobs = 2), "repeat\n\nrepeat", rowSources = references)
        val workspace = BatchWorkspace(vault)
        val first = plan.receipt("private-first", 1, "repeat").copy(created = 1L)
        val second = plan.receipt("private-second", 2, "repeat").copy(created = 1L)
        workspace.record(revision, first)
        workspace.record(revision, second)
        workspace.record(revision, second.copy(jobId = "remote", privateBatch = false))
        val reopened = BatchWorkspace(vault)
        val parts = reopened.parts(revision)
        assertEquals(setOf(first.jobId, second.jobId), parts.keys)
        assertEquals(mapOf("row-1" to "First paper"), parts.getValue(first.jobId).sources)
        assertEquals(mapOf("row-3" to "Second paper"), parts.getValue(second.jobId).sources)
        assertEquals("row-3", parts.getValue(second.jobId).rows["row-1"])
        reopened.forget(revision, first.jobId)
        assertEquals(setOf(second.jobId), reopened.parts(revision).keys)
    }

    @Test fun previousKeyMultipartRecoveryKeepsOriginalRowsAndStatusOrFallsBackTogether() = runBlocking {
        val text = "one\ntwo\n\nfour\nfive"
        val parts = batchParts(text, 2)
        val approved = review.copy(jobs = 2)
        val plan = BatchRunPlan(approved, text, emptyMap())
        plan.receipt("private-first", 1, parts.first())
        val store = PrivateBatchStore(vault)
        val job = store.create(approved, parts.last(), "connection")
        val send: suspend (String) -> String = {
            if (it == "five") throw BatchHttpException(408)
            answer
        }
        store.execute(job.id) { send }
        val previous = store.previousJobs("connection", "rotated").single()
        val json = requireNotNull(store.export(previous.revision, previous.id))
        val history = store.history(previous.revision, previous.id)
        val workspace = BatchWorkspace(vault)
        suspend fun recover() = workspace.recoverPrivateRows(previous.revision, previous.id, json, history)
        assertEquals(json to history, recover())
        val part = plan.receipt(job.id, 2, parts.last())
        workspace.record(revision, part)
        val (mapped, prompts) = recover()
        assertEquals(mapOf("row-4" to "four", "row-5" to "five"), prompts.prompts)
        assertEquals(history.modelId, prompts.modelId)
        assertEquals(history.effort, prompts.effort)
        val result = JSONObject(mapped)
        assertEquals(job.id, result.getString("id"))
        assertEquals(JSONObject(json).getString("status"), result.getString("status"))
        val rows = result.getJSONArray("results")
        assertEquals("row-4", rows.getJSONObject(0).getString("custom_id"))
        assertTrue(rows.getJSONObject(0).has("response"))
        assertEquals("row-5", rows.getJSONObject(1).getString("custom_id"))
        assertTrue(rows.getJSONObject(1).getBoolean("check_usage"))
        assertEquals(json, store.export(revision, job.id))
        workspace.record(revision, part.copy(rows = mapOf("row-1" to "row-4", "row-2" to "row-4")))
        assertEquals(json to history, recover())
        val manifest = vault.references().single { it.startsWith("part-") && '_' !in it }
        vault.put(manifest, "broken".encodeToByteArray())
        assertEquals(json to history, recover())
    }

    @Test fun finishedResultsOlderThanThirtyDaysSurviveListingAndNewJobs() = runBlocking {
        val store = PrivateBatchStore(vault) { 1_000L }
        val job = store.create(review, "keep this prompt")
        val send: suspend (String) -> String = { answer }
        val finished = requireNotNull(store.execute(job.id) { send })
        val workspace = BatchWorkspace(vault)
        val plan = BatchRunPlan(review, "keep this prompt", emptyMap())
        val part = plan.receipt(job.id, 1, "keep this prompt").copy(created = 1_000L)
        workspace.record(revision, part)
        val restored = PrivateBatchStore(vault) { 1_000L + 31L * 24 * 60 * 60 * 1000 }
        assertTrue(restored.jobs("other").isEmpty())
        assertEquals(finished.meta(), restored.jobs(revision).single())
        restored.create(review, "new prompt")
        assertEquals("keep this prompt", restored.history(revision, job.id).prompts.getValue("row-1"))
        assertTrue(requireNotNull(restored.export(revision, job.id)).contains("answer"))
        assertEquals(part, BatchWorkspace(vault).parts(revision)[job.id])
        workspace.forget(revision, job.id)
        assertTrue(workspace.parts(revision).isEmpty())
    }

    @Test fun fullHistoryBlocksNewWorkUntilExplicitDeletionWithoutEvictingResults() = runBlocking {
        val store = PrivateBatchStore(vault)
        val job = store.create(review, "saved")
        val send: suspend (String) -> String = { answer }
        store.execute(job.id) { send }
        val saved = requireNotNull(store.export(revision, job.id))
        repeat(MAX_BATCH_JOBS - 2) { store.create(review, "pending") }
        val failure = assertThrows(PrivateBatchCapacityExceeded::class.java) {
            runBlocking { store.requireSpace(revision, 2) }
        }
        val feedback = batchSubmissionFailure(failure, 0)
        assertEquals(0, feedback.unconfirmedRequests)
        assertTrue(feedback.notice.contains("Export"))
        store.requireSpace(revision, 1)
        val last = store.create(review, "last slot")
        val restored = PrivateBatchStore(vault)
        val refs = vault.references()
        assertThrows(PrivateBatchCapacityExceeded::class.java) {
            runBlocking { restored.create(review, "one too many") }
        }
        assertEquals(refs, vault.references())
        assertEquals(MAX_BATCH_JOBS, restored.jobs(revision).size)
        assertEquals(saved, restored.export(revision, job.id))
        val separate = restored.create(review.copy(revision = "other"), "separate")
        assertEquals(separate.meta(), restored.jobs("other").single())
        assertEquals(saved, restored.export(revision, job.id))
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { restored.forget("other", job.id) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { restored.forget(revision, last.id) }
        }
        assertEquals(saved, restored.export(revision, job.id))
        restored.forget(revision, job.id)
        assertNull(restored.export(revision, job.id))
        assertTrue(vault.references().none { it.startsWith(job.id) })
        restored.create(review, "after freeing a slot")
        assertEquals(MAX_BATCH_JOBS, restored.jobs(revision).size)
        assertEquals(last, restored.get(last.id))
    }

    @Test fun interruptedPaidRowIsNeverResentAndProgressSurvivesCancellation() = runBlocking {
        val store = PrivateBatchStore(vault)
        val job = store.create(review, "one\ntwo\nthree")
        val sent = mutableListOf<String>()
        val send: suspend (String) -> String = {
            sent.add(it)
            if (it == "two") throw CancellationException()
            answer
        }
        try {
            store.execute(job.id) { send }
            error("Missing cancellation")
        } catch (_: CancellationException) {
            assertTrue(store.get(job.id)!!.inFlight)
        }
        val restored = PrivateBatchStore(vault)
        val paused = requireNotNull(restored.execute(job.id) { error("Interrupted work needs review") })
        assertTrue(paused.paused)
        assertTrue(paused.meta().backgroundBlocked)
        assertEquals(1, paused.meta().uncertainRequests)
        val stopped = requireNotNull(restored.stop(revision, job.id, "Not sent. Cancelled after recovery."))
        assertEquals(listOf("one", "two"), sent)
        assertEquals("cancelled", stopped.meta().status)
        assertTrue(stopped.meta().hasResults)
        assertEquals(1, stopped.meta().completedRequests)
        assertEquals(2, stopped.meta().failedRequests)
        val rows = JSONObject(restored.export(revision, job.id)!!).getJSONArray("results")
        assertTrue(rows.getJSONObject(1).getString("error").contains("Check usage"))
        assertTrue(rows.getJSONObject(2).getString("error").contains("Not sent"))
        assertTrue(rows.getJSONObject(1).getBoolean("check_usage"))
        assertFalse(rows.getJSONObject(2).has("check_usage"))
    }

    @Test fun processDeathRequiresResumeAndNeverReplaysAnUncertainPrompt() = runBlocking {
        val original = PrivateBatchStore(vault)
        val job = original.create(review, "first\ninterrupted\nlast", "connection")
        val sent = mutableListOf<String>()
        val send: suspend (String) -> String = {
            sent.add(it)
            if (it == "interrupted") throw CancellationException()
            answer
        }
        try {
            // Leave only the durable dispatch marker, as if Android killed the process.
            original.execute(job.id) { send }
            error("Expected interruption")
        } catch (_: CancellationException) {
            assertTrue(requireNotNull(original.get(job.id)).inFlight)
        }
        val restored = PrivateBatchStore(vault)
        val paused = requireNotNull(
            restored.execute(
                job.id,
                beforeDispatch = { error("No foreground request until Resume") },
                onInterrupted = { error("Recovered status is returned to the worker") }
            ) { error("No new request until Resume") }
        )
        assertEquals(1, paused.meta().completedRequests)
        assertEquals(1, paused.meta().uncertainRequests)
        assertTrue(paused.meta().backgroundBlocked)
        assertFalse(paused.inFlight)
        assertEquals(paused, restored.execute(job.id) { error("Duplicate recovery") })
        assertNotNull(restored.resumeJob(revision, job.id))
        val complete = requireNotNull(restored.execute(job.id) { send })
        assertTrue(complete.done)
        assertEquals(2, complete.meta().completedRequests)
        assertEquals(1, complete.meta().uncertainRequests)
        assertEquals(listOf("first", "interrupted", "last"), sent)
    }

    @Test fun interruptedLastPromptNeedsUsageReviewWithoutResumeOrAnotherRequest() = runBlocking {
        val original = PrivateBatchStore(vault)
        val job = original.create(review, "private prompt", "connection")
        val interrupt: suspend (String) -> String = { throw CancellationException() }
        try {
            original.execute(job.id) { interrupt }
            error("Expected interruption")
        } catch (_: CancellationException) {
            assertTrue(requireNotNull(original.get(job.id)).inFlight)
        }
        val restored = PrivateBatchStore(vault)
        val result = requireNotNull(restored.execute(job.id) { error("Never replay a lost response") })
        assertTrue(result.done)
        assertFalse(result.paused)
        assertFalse(result.inFlight)
        assertNull(restored.resumeJob(revision, job.id))
        assertEquals(1, result.meta().uncertainRequests)
        val notice = batchNotificationText(result.meta())
        assertTrue(notice.contains("OpenRouter usage"))
        assertFalse(notice.contains("private prompt"))
        val rows = JSONObject(requireNotNull(restored.export(revision, job.id))).getJSONArray("results")
        assertEquals(1, rows.length())
        assertTrue(rows.getJSONObject(0).getBoolean("check_usage"))
    }

    @Test fun workerStopCheckpointsTheUncertainChargeAndPausesOnlyRemainingRows() = runBlocking {
        val store = PrivateBatchStore(vault)
        val job = store.create(review, "one\ntwo\nthree", "connection")
        val sent = mutableListOf<String>()
        val send: suspend (String) -> String = {
            sent.add(it)
            if (it == "two") throw CancellationException()
            answer
        }
        var notice: PrivateJob? = null
        try {
            store.execute(job.id, onInterrupted = { notice = it }) { send }
            error("Cancellation did not propagate")
        } catch (_: CancellationException) {
            assertNotNull(notice)
        }
        val restored = PrivateBatchStore(vault)
        val saved = requireNotNull(restored.get(job.id))
        assertEquals(saved, notice)
        assertTrue(saved.meta().backgroundBlocked)
        assertFalse(saved.inFlight)
        assertEquals(1, saved.meta().completedRequests)
        assertEquals(1, saved.meta().uncertainRequests)
        assertEquals(saved, restored.execute(job.id) { error("Must wait for Resume") })
        assertNotNull(restored.resumeJob(revision, job.id))
        val complete = requireNotNull(restored.execute(job.id) { send })
        assertEquals(listOf("one", "two", "three"), sent)
        assertEquals(2, complete.meta().completedRequests)
        assertEquals(1, complete.meta().uncertainRequests)
        assertFalse(complete.meta().backgroundBlocked)
        val rows = JSONObject(restored.export(revision, job.id)!!).getJSONArray("results")
        assertTrue(rows.getJSONObject(1).getBoolean("check_usage"))
    }

    @Test fun workerStopBetweenPromptsDoesNotInventAnUncertainCharge() = runBlocking {
        val store = PrivateBatchStore(vault)
        val job = store.create(review, "first\nsecond", "connection")
        val sent = mutableListOf<String>()
        val send: suspend (String) -> String = {
            sent.add(it)
            answer
        }
        var notice: PrivateJob? = null
        try {
            store.execute(job.id, onInterrupted = { notice = it }) { current ->
                if (current.rows.size == 1) throw CancellationException()
                send
            }
            error("Expected cancellation")
        } catch (_: CancellationException) {
            assertNotNull(notice)
        }
        val restored = PrivateBatchStore(vault)
        val saved = requireNotNull(restored.get(job.id))
        assertEquals(saved, notice)
        assertTrue(saved.meta().backgroundBlocked)
        assertEquals(1, saved.meta().completedRequests)
        assertEquals(0, saved.meta().uncertainRequests)
        assertEquals(listOf("first"), sent)
        assertNotNull(restored.resumeJob(revision, job.id))
        assertTrue(requireNotNull(restored.execute(job.id) { send }).done)
        assertEquals(listOf("first", "second"), sent)
    }

    @Test fun interruptedResponsesRequireIndividualReviewButRejectedOrUnsentRowsCanRetryTogether() = runBlocking {
        for (status in listOf(403, 408, 429, 502, 503)) {
            val store = PrivateBatchStore(vault)
            val job = store.create(review, "one\ntwo")
            var sent = 0
            val send: suspend (String) -> String = {
                sent++
                // An excessive Retry-After requires review, just like a permanent rejection.
                throw BatchHttpException(status, retryAfterMs = if (status == 429) 86_400_001L else null)
            }
            store.execute(job.id) { send }
            assertEquals(1, sent)
            val restarted = PrivateBatchStore(vault)
            val results = JSONObject(restarted.export(revision, job.id)!!).getJSONArray("results")
            assertEquals(status == 408 || status >= 500, results.getJSONObject(0).optBoolean("check_usage"))
            assertFalse(results.getJSONObject(1).has("check_usage"))
            assertTrue(results.getJSONObject(1).getString("error").contains("Not sent"))
        }
    }

    @Test fun explicitCancellationWinsOverLateNetworkCompletion() = runBlocking {
        val store = PrivateBatchStore(vault)
        val job = store.create(review, "one\ntwo")
        val send: suspend (String) -> String = {
            store.stop(revision, job.id, "Cancelled")
            answer
        }
        assertNull(store.execute(job.id) { send })
        assertEquals("cancelled", store.jobs(revision).single().status)
        assertEquals(0, store.jobs(revision).single().completedRequests)
        assertEquals(2, store.jobs(revision).single().failedRequests)
    }

    @Test fun pauseCommitsCurrentAnswerAndResumeOnlySendsTheRemainingRows() = runBlocking {
        val store = PrivateBatchStore(vault)
        val job = store.create(review, "first\n\nsecond\nthird")
        val sent = mutableListOf<String>()
        assertNull(store.pause("another", job.id))
        val send: suspend (String) -> String = { prompt ->
            sent += prompt
            if (prompt == "first") {
                assertNull(store.execute(job.id) { error("A second worker took the live row") })
                assertEquals("pausing", store.pause(revision, job.id)?.meta()?.status)
                assertNull(store.resumeJob(revision, job.id))
            }
            answer
        }
        val paused = requireNotNull(store.execute(job.id) { send })
        assertEquals("paused", paused.meta().status)
        assertEquals(1, paused.meta().completedRequests)
        val restarted = PrivateBatchStore(vault)
        assertEquals(paused, restarted.execute(job.id) { error("Woke paused job") })
        assertNull(restarted.resumeJob("another", job.id))
        assertNotNull(restarted.resumeJob(revision, job.id))
        assertNull(restarted.resumeJob(revision, job.id))
        val finished = requireNotNull(restarted.execute(job.id) { send })
        assertEquals(listOf("first", "second", "third"), sent)
        assertEquals("completed", finished.meta().status)
        assertNull(restarted.pause(revision, job.id))
        val rows = JSONObject(restarted.export(revision, job.id)!!).getJSONArray("results")
        assertEquals("row-3", rows.getJSONObject(1).getString("custom_id"))
    }

    @Test fun pauseDuringPreflightStopsBeforeTheNetworkBoundary() = runBlocking {
        val store = PrivateBatchStore(vault)
        val job = store.create(review, "first\nsecond")
        val send: suspend (String) -> String = { error("Sent while paused") }
        store.execute(job.id) {
            store.pause(revision, job.id)
            send
        }
        val paused = requireNotNull(store.get(job.id))
        assertFalse(paused.inFlight)
        assertEquals("paused", paused.meta().status)
        assertTrue(paused.rows.isEmpty())
        val cancelled = requireNotNull(store.stop(revision, job.id, "Cancelled before sending."))
        assertEquals(2, cancelled.meta().unsentRequests)
        assertNull(store.resumeJob(revision, job.id))
    }

    @Test fun recoverySeparatesInterruptedChargeFromNeverDispatchedRows() = runBlocking {
        val store = PrivateBatchStore(vault)
        val job = store.create(review, "interrupted\nnext")
        val send: suspend (String) -> String = {
            store.pause(revision, job.id)
            throw CancellationException()
        }
        try {
            store.execute(job.id) { send }
            error("Expected cancellation")
        } catch (_: CancellationException) {
            assertEquals("pausing", store.get(job.id)?.meta()?.status)
        }
        val restarted = PrivateBatchStore(vault)
        val paused = requireNotNull(restarted.execute(job.id) { error("Must stay paused") })
        assertEquals("paused", paused.meta().status)
        assertEquals(1, paused.meta().uncertainRequests)
        assertNull(paused.meta().chargedUsd)
        restarted.resumeJob(revision, job.id)
        val next: suspend (String) -> String = {
            assertEquals("next", it)
            answer
        }
        val result = requireNotNull(restarted.execute(job.id) { next })
        assertEquals(1, result.meta().completedRequests)
        assertEquals(1, result.meta().uncertainRequests)
        assertEquals(0, result.meta().unsentRequests)
    }

    @Test fun rateLimitPersistsAcrossPauseAndRestartAndRetriesOnlyRejectedRow() = runBlocking {
        var time = 1_000L
        val store = PrivateBatchStore(vault) { time }
        val job = store.create(review, "first\nsecond\nthird")
        val sent = mutableListOf<String>()
        val send: suspend (String) -> String = { prompt ->
            sent += prompt
            if (sent.size == 2) throw BatchHttpException(429, retryAfterMs = 75_000L)
            answer
        }
        val waiting = requireNotNull(store.execute(job.id) { send })
        assertEquals("waiting", waiting.meta().status)
        assertEquals(1, waiting.meta().completedRequests)
        assertEquals(0, waiting.meta().failedRequests)
        assertEquals(time + 75_000L, requireNotNull(waiting.meta().retryAtMillis))
        store.pause(revision, job.id)
        val restarted = PrivateBatchStore(vault) { time }
        time += 74_999L
        assertEquals("paused", restarted.get(job.id)?.meta()?.status)
        restarted.resumeJob(revision, job.id)
        assertEquals(waiting, restarted.execute(job.id) { error("Too early") })
        time++
        val finished = requireNotNull(restarted.execute(job.id) { send })
        assertEquals(listOf("first", "second", "second", "third"), sent)
        assertEquals(3, finished.meta().completedRequests)
        assertNull(finished.meta().retryAtMillis)
        assertEquals(0, finished.rateLimits)
    }

    @Test fun longPauseDoesNotAgeNewRepliesAndTruncationStillAllowsContinuation() = runBlocking {
        var time = 1_000L
        val day = 86_400_000L
        val store = PrivateBatchStore(vault) { time }
        val job = store.create(review, "length\nmax_tokens\ncomplete")
        store.pause(revision, job.id)
        time += 31 * day
        val restarted = PrivateBatchStore(vault) { time }
        assertEquals("paused", restarted.jobs(revision).single().status)
        assertNotNull(restarted.resumeJob(revision, job.id))
        val send: suspend (String) -> String = { reason ->
            if (reason == "complete") answer else """{"choices":[{"message":{"content":"first half"},"finish_reason":"$reason"}]}"""
        }
        restarted.execute(job.id) { send }
        val summary = restarted.jobs(revision).single()
        assertEquals(1, summary.completedRequests)
        assertEquals(2, summary.failedRequests)
        assertEquals(2, summary.uncertainRequests)
        val results = JSONObject(requireNotNull(restarted.export(revision, job.id))).getJSONArray("results")
        assertEquals(3, results.length())
        val choice = results.getJSONObject(0).getJSONObject("response").getJSONArray("choices").getJSONObject(0)
        assertEquals("length", choice.getString("finish_reason"))
        assertEquals("first half", choice.getJSONObject("message").getString("content"))
        time += 31 * day
        assertEquals(summary, restarted.jobs(revision).single())
        val retained = JSONObject(requireNotNull(restarted.export(revision, job.id))).getJSONArray("results")
        assertEquals(results.toString(), retained.toString())
    }

    @Test fun repeatedRejectionsBackOffThenLeaveRemainingPromptsUnsent() = runBlocking {
        var time = 1_000L
        val store = PrivateBatchStore(vault) { time }
        val job = store.create(review, "first\nsecond")
        var calls = 0
        val reject: suspend (String) -> String = {
            assertEquals("first", it)
            calls++
            throw BatchHttpException(429)
        }
        for (wait in listOf(30_000L, 60_000L, 120_000L)) {
            val waiting = requireNotNull(store.execute(job.id) { reject })
            assertEquals(time + wait, requireNotNull(waiting.retryAtMillis))
            time += wait
        }
        val stopped = requireNotNull(store.execute(job.id) { reject })
        assertEquals(4, calls)
        assertEquals(1, stopped.meta().rejectedRequests)
        assertEquals(1, stopped.meta().unsentRequests)
        assertEquals(0, stopped.meta().uncertainRequests)
        val rows = JSONObject(store.export(revision, job.id)!!).getJSONArray("results")
        assertTrue(rows.getJSONObject(0).getBoolean("rejected"))
        assertTrue(rows.getJSONObject(1).getBoolean("not_sent"))
        assertFalse(rows.getJSONObject(0).has("check_usage"))
        assertFalse(rows.getJSONObject(1).has("check_usage"))
    }

    @Test fun reportedCostRequiresEveryPotentiallyBillableReceipt() = runBlocking {
        val store = PrivateBatchStore(vault)
        val send: suspend (String) -> String = { prompt ->
            when (prompt) {
                "rejected" -> throw BatchHttpException(400)
                "missing" -> answer
                "interrupted" -> throw BatchHttpException(408)
                else -> """{"usage":{"cost":$prompt},"choices":[{"message":{"content":"ok"}}]}"""
            }
        }
        val priced = store.create(review, "0.00021\nrejected\n0.00032")
        store.execute(priced.id) { send }
        assertEquals("0.00053", PrivateBatchStore(vault).get(priced.id)?.meta()?.chargedUsd)
        for (prompt in listOf("missing", "interrupted")) {
            val unknown = store.create(review, "0.1\n$prompt")
            assertNull(requireNotNull(store.execute(unknown.id) { send }).meta().chargedUsd)
        }
    }

    @Test fun foregroundPromotionHappensOnceBeforeAnyRowAndSkipsCompletedWork() = runBlocking {
        val store = PrivateBatchStore(vault)
        val job = store.create(review, "first\nsecond")
        val events = mutableListOf<String>()
        val send: suspend (String) -> String = { prompt ->
            events += prompt
            answer
        }
        val finished = store.execute(job.id, beforeDispatch = {
            startPrivateBatchForeground(0) {
                assertFalse(requireNotNull(store.get(job.id)).inFlight)
                events += "foreground"
            }
        }) { send }
        assertEquals(listOf("foreground", "first", "second"), events)
        assertEquals(2, requireNotNull(finished).meta().completedRequests)
        assertEquals(finished, store.execute(job.id, beforeDispatch = { error("Already complete") }) { error("Replayed row") })
    }

    @Test fun blockedForegroundStartPreservesEveryPromptForResume() = runBlocking {
        val store = PrivateBatchStore(vault)
        val job = store.create(review, "first\nsecond")
        suspend fun blocked(attempt: Int) = store.execute(job.id, beforeDispatch = {
            startPrivateBatchForeground(attempt) { throw SecurityException() }
        }) { error("Prepared a billable request without a foreground worker") }
        try {
            blocked(0)
            error("Expected a retry")
        } catch (_: SecurityException) {
            assertEquals(job, store.get(job.id))
        }
        val paused = requireNotNull(blocked(3))
        assertEquals("paused", paused.meta().status)
        assertTrue(paused.rows.isEmpty())
        assertFalse(paused.inFlight)
        val restored = PrivateBatchStore(vault)
        val notice = restored.jobs(revision).single()
        assertTrue(notice.backgroundBlocked)
        assertTrue(batchNotificationText(notice).contains("Open Jobs to resume"))
        assertFalse(batchNotificationText(notice).contains("first"))
        assertEquals(paused, restored.execute(job.id, beforeDispatch = { error("Paused") }) { error("Sent while paused") })
        assertNotNull(restored.resumeJob(revision, job.id))
        assertFalse(restored.jobs(revision).single().backgroundBlocked)
        assertFalse(requireNotNull(restored.pause(revision, job.id)).meta().backgroundBlocked)
        assertNotNull(restored.resumeJob(revision, job.id))
        val sent = mutableListOf<String>()
        val send: suspend (String) -> String = { prompt ->
            sent += prompt
            answer
        }
        restored.execute(job.id, beforeDispatch = { startPrivateBatchForeground(0) {} }) { send }
        assertEquals(listOf("first", "second"), sent)
    }

    @Test fun cancellationWhilePromotingNeverMarksTheFirstPromptInFlight() = runBlocking {
        val store = PrivateBatchStore(vault)
        val job = store.create(review, "one")
        try {
            store.execute(job.id, beforeDispatch = {
                startPrivateBatchForeground(3) { throw CancellationException() }
            }) { error("Prepared a cancelled request") }
            error("Expected cancellation")
        } catch (_: CancellationException) {
            assertEquals(job, store.get(job.id))
        }
    }

    @Test fun privateBatchNotificationUsesDataSyncAndKeepsTheContentPrivate() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val info = privateBatchForegroundInfo(context, 0)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC, info.foregroundServiceType)
        assertTrue(info.notificationId != 0)
        val notification = info.notification
        assertTrue(notification.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertEquals(Notification.VISIBILITY_PRIVATE, notification.visibility)
        assertEquals("Private Batch in progress", notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
        assertEquals("Open Batch Mode to review or cancel.", notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
    }
}
