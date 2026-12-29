package dev.chungjungsoo.gptmobile.data.openrouter

import dev.chungjungsoo.gptmobile.domain.model.BatchConfig
import dev.chungjungsoo.gptmobile.domain.model.BatchRequest
import dev.chungjungsoo.gptmobile.domain.model.OpenRouterBatchSettings
import dev.chungjungsoo.gptmobile.domain.model.PlatformType
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34, 36], application = android.app.Application::class)
class OpenRouterBatchClientTest {

    @Test
    fun `oversized saved batch timeout does not fail client creation`() {
        val client = OpenRouterBatchClient(apiKey = "sk-test", timeoutMs = Long.MAX_VALUE)
        assertEquals("https://openrouter.ai/api/v1/batches", client.batchesUrl())
    }

    @Test
    fun `OpenRouterBatchSettings has valid defaults`() {
        val settings = OpenRouterBatchSettings()
        assertEquals(10, settings.maxConcurrentRequests)
        assertEquals(1000L, settings.retryDelayMs)
        assertEquals(30000L, settings.timeoutMs)
    }

    @Test
    fun `OpenRouter BatchConfig can be created with batchKey`() {
        val config = BatchConfig(
            platform = PlatformType.OPENROUTER,
            apiKey = "sk-or-test",
            batchKey = "sk-batch-test",
            openRouter = OpenRouterBatchSettings(
                maxConcurrentRequests = 5,
                retryDelayMs = 500L,
                timeoutMs = 15000L
            )
        )

        assertEquals(PlatformType.OPENROUTER, config.platform)
        assertEquals("sk-or-test", config.apiKey)
        assertEquals("sk-batch-test", config.batchKey)
        assertEquals(5, config.openRouter.maxConcurrentRequests)
        assertEquals(500L, config.openRouter.retryDelayMs)
        assertEquals(15000L, config.openRouter.timeoutMs)
    }

    @Test
    fun `BatchRequest correctly defaults maxTokens and temperature`() {
        val req = BatchRequest(prompt = "Hello world")
        assertEquals("Hello world", req.prompt)
        assertEquals(1024, req.maxTokens)
        assertEquals(0.7f, req.temperature, 0.001f)
    }

    @Test
    fun `batchesUrl constructs correct beta batches endpoint`() {
        val client = OpenRouterBatchClient(apiKey = "sk-test", baseUrl = "https://openrouter.ai/api/v1")
        assertEquals("https://openrouter.ai/api/v1/batches", client.batchesUrl())
    }

    @Test
    fun `buildBatchPayload preserves required field order endpoint then model then requests`() {
        val client = OpenRouterBatchClient(apiKey = "sk-test")
        val requests = listOf(
            NativeBatchRequest(
                customId = "req-0001",
                body = JSONObject().put("messages", org.json.JSONArray(listOf(JSONObject().put("role", "user").put("content", "Hello"))))
            ),
            NativeBatchRequest(
                customId = "req-0002",
                body = JSONObject().put("messages", org.json.JSONArray(listOf(JSONObject().put("role", "user").put("content", "World"))))
            )
        )

        val payload = client.buildBatchPayload("/v1/chat/completions", "openai/gpt-4o", requests)

        // Verify strict key order in serialized string: endpoint -> model -> requests
        val endpointIdx = payload.indexOf("\"endpoint\"")
        val modelIdx = payload.indexOf("\"model\"")
        val requestsIdx = payload.indexOf("\"requests\"")

        assertTrue("endpoint must be first", endpointIdx >= 0)
        assertTrue("model must follow endpoint", modelIdx > endpointIdx)
        assertTrue("requests must follow model", requestsIdx > modelIdx)

        assertTrue(payload.contains("req-0001"))
        assertTrue(payload.contains("req-0002"))
    }

    @Test
    fun shortPagesUseOpaqueCursorsAndRejectTruncationOrDuplicates() = runBlocking {
        val client = OpenRouterBatchClient("test")
        val job = BatchMeta("job", "completed", totalRequests = 2, completedRequests = 1, failedRequests = 1)
        val start = """{"data":[{"custom_id":"row-2","error":"busy"}],"has_more":true,"next_cursor":"opaque+/="}"""
        val end = """{"data":[{"custom_id":"row-1","response":{"text":"answer"}}],"has_more":false,"next_cursor":null}"""
        val cursors = mutableListOf<String?>()
        val complete = client.collectResultPages(job) { cursor ->
            cursors += cursor
            if (cursor == null) start else end
        }
        assertEquals(listOf(null, "opaque+/="), cursors)
        assertTrue(complete.readyToExport("job"))
        assertFalse(client.collectResultPages(job) { end }.readyToExport("job"))
        for (bad in listOf(
            start.replace("opaque+/=", ""),
            """{"data":[],"has_more":true,"next_cursor":"next"}""",
            """{"data":[],"has_more":false,"next_cursor":"stale"}"""
        )) {
            assertTrue(runCatching { client.collectResultPages(job) { bad } }.isFailure)
        }
        for (badEnd in listOf(end.replace("row-1", "row-2"), start.replace("row-2", "row-1"))) {
            assertTrue(runCatching { client.collectResultPages(job) { if (it == null) start else badEnd } }.isFailure)
        }
    }

    @Test
    fun onlyEligibleProvidersOfferCancellationAndPartialRowsNeverAuthorizeCleanup() {
        val client = OpenRouterBatchClient("test")
        val running = BatchMeta("job", "in_progress")
        assertTrue(running.copy(provider = "OpenAI").canRequestCancellation)
        assertTrue(running.copy(provider = "Google Vertex").canRequestCancellation)
        assertTrue(running.copy(privateBatch = true).canRequestCancellation)
        assertFalse(running.copy(provider = "Anthropic").canRequestCancellation)
        assertFalse(running.copy(status = "finalizing").canRequestCancellation)
        for (state in listOf("cancelled", "expired")) {
            val status = client.parseBatchStatus(
                """{"id":"job","status":"$state","request_counts":{"total":3,"completed":1,"failed":2},
                    "results":[{"custom_id":"row-2","response":{"text":"kept"}}]}"""
            )
            val result = JSONObject(requireNotNull(status.partialJson(status.meta)))
            assertTrue(result.getBoolean("partial"))
            assertEquals(1, result.getJSONArray("results").length())
            assertNull(status.exportJson(status.meta))
            assertNull(status.partialJson(status.meta.copy(id = "other")))
            assertNull(status.partialJson(status.meta.copy(status = "completed")))
            assertNull(status.copy(results = null).partialJson(status.meta))
            val row = status.results!!.single()
            assertNull(status.copy(results = listOf(row, row)).partialJson(status.meta))
            assertNull(status.copy(results = listOf(row, row.copy(customId = "row-3"))).partialJson(status.meta))
        }
    }

    @Test
    fun malformedJobListsAndNullReceiptsCannotConfirmSubmission() {
        val client = OpenRouterBatchClient(apiKey = "fixture")
        assertTrue(client.parseBatchList("""{"data":[]}""").isEmpty())
        assertTrue(runCatching { client.parseBatchList("""{"error":"upstream"}""") }.isFailure)
        assertTrue(runCatching { client.parseBatchList("""{"data":[{"id":null,"status":"completed"}]}""") }.isFailure)
        val duplicate = """{"id":"job","status":"completed"}"""
        assertTrue(runCatching { client.parseBatchList("""{"data":[$duplicate,$duplicate]}""") }.isFailure)
        assertTrue(runCatching { client.parseBatchMeta("""{"id":"job","status":null}""") }.isFailure)
    }

    @Test
    fun exportsWaitForAllResultsFromTheRequestedJob() {
        val client = OpenRouterBatchClient(apiKey = "fixture")
        val pending = client.parseBatchStatus("""{"id":"job","status":"completed","results":null}""")
        assertFalse(pending.readyToExport("job"))
        val ready = client.parseBatchStatus("""{"id":"job","status":"completed","results":[{"custom_id":"row-1","response":{"text":"ok"},"error":null}]}""")
        assertNull(ready.results!!.single().error)
        assertTrue(ready.readyToExport("job"))
        assertFalse(ready.readyToExport("other"))
        assertFalse(ready.copy(meta = ready.meta.copy(totalRequests = 2)).readyToExport("job"))
    }

    @Test
    fun duplicateOrAmbiguousRowsCannotMaskMissingResults() {
        val client = OpenRouterBatchClient(apiKey = "fixture")
        val first = """{"custom_id":"row-1","response":{"text":"ok"}}"""
        for (invalid in listOf(
            first,
            """{"custom_id":null,"error":"failed"}""",
            """{"custom_id":2,"error":"failed"}""",
            """{"custom_id":"  ","error":"failed"}""",
            """{"custom_id":"row-3","response":{},"error":"failed"}""",
            """{"custom_id":"row-3","response":null,"error":null}"""
        )) {
            val status = client.parseBatchStatus(
                """{"id":"job","status":"completed","request_counts":{"total":2},"results":[$first,$invalid]}"""
            )
            assertFalse(invalid, status.readyToExport("job"))
        }
    }

    @Test
    fun exportsRespectReportedOutcomesEvenWithoutATotal() {
        val client = OpenRouterBatchClient(apiKey = "fixture")
        val job = BatchMeta("job", "completed")
        val rows = """[{"custom_id":"first","response":{}},{"custom_id":"second","error":"failed"}]"""
        fun status(counts: String) = client.parseBatchStatus(
            """{"id":"job","status":"completed","request_counts":$counts,"results":$rows}"""
        )
        val uncounted = status("null")
        assertNotNull(uncounted.exportJson(job))
        assertNotNull(status("""{"completed":1,"failed":1}""").exportJson(job))
        assertNotNull(uncounted.exportJson(job.copy(failedRequests = 1)))
        for (counts in listOf("""{"completed":2,"failed":1}""", """{"total":2,"completed":2}""", """{"failed":0}""", """{"completed":0}""", """{"total":0}""")) {
            val inconsistent = status(counts)
            assertNull(counts, inconsistent.exportJson(job))
            assertNull(counts, uncounted.exportJson(inconsistent.meta))
        }
        for (invalid in listOf("-1", "1.5", "4294967297", "true")) {
            assertTrue(invalid, runCatching { status("""{"failed":$invalid}""") }.isFailure)
        }
    }

    @Test
    fun exportUsesListedTotalsAndPreservesMixedOutOfOrderResults() {
        val status = OpenRouterBatchClient(apiKey = "fixture").parseBatchStatus(
            """{"id":"job","status":"completed","results":[
                {"custom_id":"row-3","response":null,"error":"123"},
                {"custom_id":"row-1","response":{"text":"ok"},"error":null}
            ]}"""
        )
        val listed = BatchMeta("job", "completed", totalRequests = 2)
        assertNull(status.exportJson(listed.copy(totalRequests = 3)))
        assertNull(status.exportJson(listed.copy(id = "other")))
        assertNull(status.exportJson(listed.copy(status = "in_progress")))
        val exported = JSONObject(requireNotNull(status.exportJson(listed)))
        assertEquals("job", exported.getString("id"))
        val rows = exported.getJSONArray("results")
        assertEquals(2, rows.length())
        assertEquals("row-3", rows.getJSONObject(0).getString("custom_id"))
        assertEquals("123", rows.getJSONObject(0).get("error"))
        assertFalse(rows.getJSONObject(0).has("response"))
        assertEquals("row-1", rows.getJSONObject(1).getString("custom_id"))
        assertEquals("ok", rows.getJSONObject(1).getJSONObject("response").getString("text"))
        assertFalse(rows.getJSONObject(1).has("error"))
    }

    @Test
    fun `parseBatchMeta parses batch creation and metadata JSON`() {
        val client = OpenRouterBatchClient(apiKey = "sk-test")
        val json = """
            {
              "id": "batch_123",
              "object": "batch",
              "endpoint": "/v1/chat/completions",
              "model": "openai/gpt-4o",
              "status": "validating",
              "created_at": 1782097200,
              "request_counts": {
                "total": 2,
                "completed": 0,
                "failed": 0
              }
            }
        """.trimIndent()

        val meta = client.parseBatchMeta(json)
        assertEquals("batch_123", meta.id)
        assertEquals("validating", meta.status)
        assertEquals("/v1/chat/completions", meta.endpoint)
        assertEquals("openai/gpt-4o", meta.model)
        assertEquals(1782097200L, meta.createdAt)
        assertEquals(2, meta.totalRequests)
        assertEquals(0, meta.completedRequests)
    }

    @Test
    fun `parseBatchStatus parses terminal batch status with inlined results`() {
        val client = OpenRouterBatchClient(apiKey = "sk-test")
        val json = """
            {
              "id": "batch_456",
              "status": "completed",
              "endpoint": "/v1/chat/completions",
              "model": "openai/gpt-4o",
              "created_at": 1782097200,
              "request_counts": {
                "total": 2,
                "completed": 2,
                "failed": 0
              },
              "results": [
                {
                  "custom_id": "req-0001",
                  "response": {"id": "gen-1", "choices": [{"message": {"role": "assistant", "content": "Hi there"}}]}
                },
                {
                  "custom_id": "req-0002",
                  "response": {"id": "gen-2", "choices": [{"message": {"role": "assistant", "content": "Hello universe"}}]}
                }
              ]
            }
        """.trimIndent()

        val status = client.parseBatchStatus(json)
        assertEquals("batch_456", status.meta.id)
        assertEquals("completed", status.meta.status)
        assertEquals(2, status.meta.totalRequests)
        assertEquals(2, status.meta.completedRequests)

        assertNotNull(status.results)
        assertEquals(2, status.results!!.size)
        assertEquals("req-0001", status.results!![0].customId)
        assertTrue(status.results!![0].response!!.contains("Hi there"))
        assertNull(status.results!![0].error)
    }
}
