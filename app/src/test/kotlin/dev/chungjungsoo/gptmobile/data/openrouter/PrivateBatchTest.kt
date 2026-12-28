package dev.chungjungsoo.gptmobile.data.openrouter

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

    @Test fun bothOptionsResolveOnlyForThisJobAcrossAllSixLevels() = runBlocking {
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
            for (level in 0..5) {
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
        assertEquals(12, calls)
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
        val stopped = requireNotNull(restored.execute(job.id) { null })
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

    @Test fun interruptedResponsesRequireIndividualReviewButRejectedOrUnsentRowsCanRetryTogether() = runBlocking {
        for (status in listOf(403, 408, 429, 502, 503)) {
            val store = PrivateBatchStore(vault)
            val job = store.create(review, "one\ntwo")
            var sent = 0
            val send: suspend (String) -> String = {
                sent++
                throw BatchHttpException(status)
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
}
