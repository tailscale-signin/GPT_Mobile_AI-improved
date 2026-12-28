package dev.chungjungsoo.gptmobile.data.openrouter

import android.app.Application
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import dev.chungjungsoo.gptmobile.domain.model.OpenRouterSettings
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 36], application = Application::class)
class BatchPlanTest {
    private val catalog = listOf(
        OpenRouterModelItem(
            "studio/demo:batch",
            pricing = OpenRouterPricing("0.000002", "0.000005"),
            architecture = Json.parseToJsonElement("""{"input_modalities":["text"],"output_modalities":["text"]}""").jsonObject
        )
    )
    private val review = BatchModeReview("owner", 7, batchModeModels(catalog).single(), jobs = 2, execution = BatchExecution.DISCOUNTED)
    private val settings = OpenRouterSettings("", batchSize = 2, revision = 7)
    private val draft = " alpha \n\nbeta\nthird"

    @Test
    fun eachLevelSubmitsExactlyTheReviewedPartsAndPreservesOriginals() = runBlocking {
        assertEquals(6, IntelligenceEffort.entries.size)
        for (level in IntelligenceEffort.entries) {
            val approved = review.copy(level = level.ordinal)
            val remaining = mutableListOf<String>()
            val rows = mutableListOf<List<String>>()
            dispatchBatchPlan(approved, draft, 2, send = { part ->
                submitReviewedBatch(approved, part, settings, "owner", catalog, true, false) { model, requests ->
                    assertEquals("studio/demo", model)
                    assertEquals(batchOriginals(part).keys.toList(), requests.map { it.customId })
                    rows.add(requests.map { it.body.getJSONArray("messages").getJSONObject(0).getString("content") })
                    BatchMeta("receipt-${rows.size}", "validating")
                }
            }, accepted = { _, _, left -> remaining.add(left) })
            assertEquals(listOf(listOf(" alpha ", "beta"), listOf("third")), rows)
            assertEquals(listOf("third", ""), remaining)
        }
    }

    @Test
    fun multilinePromptsRemainOneRequestThroughPartSplittingAndFailedRetry() = runBlocking {
        val first = "A\n\nB\n---\nC"
        val second = "Next\nline"
        val rows = listOf(first, second).map(::batchPromptRow)
        val submitted = mutableListOf<String>()
        val pending = mutableListOf<String>()
        dispatchBatchPlan(review, rows.joinToString("\n"), 1, send = { part ->
            val request = batchModeRequests(part, 1).single()
            val original = batchOriginals(part).getValue(request.customId)
            assertEquals(part, original)
            submitted += request.body.getJSONArray("messages").getJSONObject(0).getString("content")
            BatchMeta("job-${submitted.size}", "validating")
        }, accepted = { _, _, remaining -> pending.add(remaining) })
        assertEquals(listOf(first, second), submitted)
        assertEquals(listOf(rows.last(), ""), pending)
    }

    @Test
    fun interruptionNeverReplaysAcceptedOrUncertainParts() {
        val attempted = mutableListOf<String>()
        var pending = draft
        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                dispatchBatchPlan(review.copy(jobs = 3), draft, 1, send = {
                    attempted += it
                    if (attempted.size > 1) BatchMeta("", "unknown") else BatchMeta("paid", "in_progress")
                }, accepted = { _, _, left -> pending = left })
            }
        }
        assertEquals(listOf(" alpha ", "beta"), attempted)
        assertEquals("beta\nthird", pending)
    }

    @Test
    fun duplicateReceiptStopsBeforeOverwritingOriginalsOrSendingMoreParts() {
        val attempted = mutableListOf<String>()
        val accepted = mutableListOf<String>()
        var pending = draft
        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                dispatchBatchPlan(review.copy(jobs = 3), draft, 1, send = { part ->
                    attempted += part
                    BatchMeta("same-id", "validating")
                }, accepted = { _, part, remaining ->
                    accepted += part
                    pending = remaining
                })
            }
        }
        assertEquals(listOf(" alpha ", "beta"), attempted)
        assertEquals(listOf(" alpha "), accepted)
        assertEquals("beta\nthird", pending)
    }

    @Test
    fun changedPlanAndOverflowCannotDispatch() {
        var calls = 0
        for (invalid in listOf(review.copy(jobs = 1), review.copy(level = 6), review.copy(level = -1))) {
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking {
                    dispatchBatchPlan(invalid, draft, 2, {
                        calls++
                        BatchMeta("job", "paid")
                    }, { _, _, _ -> })
                }
            }
        }
        assertEquals(0, calls)
        assertEquals(100, batchParts("a\n".repeat(100), 1).size)
        assertThrows(IllegalArgumentException::class.java) { batchParts("a\n".repeat(101), 1) }
        assertThrows(IllegalArgumentException::class.java) { batchParts("a\n".repeat(1001), 100) }
        assertThrows(IllegalArgumentException::class.java) { batchParts("a".repeat(65537), 1) }
        assertTrue(batchParts("\n   ", 2).isEmpty())
    }

    @Test
    fun localRetryRowsAreBoundToAccountAndJobAcrossRecreation() = runBlocking {
        val vault = object : SecretVault {
            val files = mutableMapOf<String, ByteArray>()
            override suspend fun put(secretRef: String, secret: ByteArray) {
                require(secret.size <= 65536)
                files[secretRef] = secret.copyOf()
            }
            override suspend fun read(secretRef: String) = files[secretRef]?.copyOf()
            override suspend fun references() = files.keys.toSet()
            override suspend fun delete(secretRef: String) {
                files.remove(secretRef)
            }
        }
        val context = RuntimeEnvironment.getApplication()
        val large = "雪".repeat(65520) + "\n\nlast"
        BatchFollowUp(context, vault).record("connection", "revision", "job", large, false)
        val after = BatchFollowUp(context, vault)
        assertEquals(batchOriginals(large), after.originals("revision", "job"))
        assertTrue(after.originals("another", "job").isEmpty())
        assertTrue(after.originals("revision", "another").isEmpty())
        vault.files.remove(vault.files.keys.last())
        assertTrue(after.originals("revision", "job").isEmpty())
    }

    @Test
    fun allAcceptedJobsRetainOriginalModelEffortAndRowsAcrossRecreation() = runBlocking {
        val vault = object : SecretVault {
            val files = mutableMapOf<String, ByteArray>()
            override suspend fun put(secretRef: String, secret: ByteArray) {
                require(secretRef.length <= 128 && secret.size <= 65536)
                files[secretRef] = secret.copyOf()
            }
            override suspend fun read(secretRef: String) = files[secretRef]?.copyOf()
            override suspend fun references() = files.keys.toSet()
            override suspend fun delete(secretRef: String) {
                files.remove(secretRef)
            }
        }
        val context = RuntimeEnvironment.getApplication()
        val before = BatchFollowUp(context, vault)
        repeat(MAX_BATCH_JOBS) { i ->
            before.record("connection", "owner", "job-$i", "prompt $i\n\nlast", false, review.copy(level = i % 6))
        }
        val after = BatchFollowUp(context, vault)
        for (i in 0 until MAX_BATCH_JOBS) {
            val result = after.history("owner", "job-$i")
            assertEquals(IntelligenceEffort.entries[i % 6], result.effort)
            assertEquals(review.model.id, result.modelId)
            assertEquals(batchOriginals("prompt $i\n\nlast"), result.prompts)
            assertEquals(review.model, batchRetryModel(listOf(review.model), result.modelId))
        }
        assertTrue(after.history("wrong-account", "job-1").prompts.isEmpty())
        assertEquals(review.model, batchRetryModel(listOf(review.model), "studio/demo"))
        assertEquals(null, batchRetryModel(listOf(review.model), "other/model"))
        assertEquals(null, batchRetryModel(listOf(review.model), null))
    }

    @Test
    fun unconfirmedResolutionNeverDropsLaterRowsOrReplaysAPaidPart() {
        assertEquals(draft, reconcileBatchDraft(draft, 2, false))
        assertEquals("third", reconcileBatchDraft(draft, 2, true))
        assertEquals("", reconcileBatchDraft(draft, 3, true))
        assertEquals("next\u2028row", reconcileBatchDraft("\nfirst\u2028line\n\nnext\u2028row", 1, true))
        assertThrows(IllegalArgumentException::class.java) { reconcileBatchDraft(draft, 4, true) }
        val pending = mapOf("first" to 1000L, "second" to 2000L)
        assertEquals(pending, pendingBatchListings(pending, emptyList(), 3000L))
        assertEquals(mapOf("second" to 2000L), pendingBatchListings(pending, listOf(BatchMeta("first", "completed")), 3000L))
        assertTrue(pendingBatchListings(pending, emptyList(), 302001L).isEmpty())
    }

    @Test
    fun processingCountsFailuresAndBoundsRefreshDelay() {
        val job = BatchMeta("id", "in_progress", totalRequests = 24, completedRequests = 16, failedRequests = 2)
        assertEquals(18, job.processed)
        assertFalse(job.finished)
        assertTrue(job.copy(status = "completed").finished)
        assertEquals(24, job.copy(completedRequests = Int.MAX_VALUE).processed)
        assertEquals(8000L, batchRefreshDelay(0, false))
        assertEquals(60000L, batchRefreshDelay(80, false))
        assertEquals(90000L, batchRefreshDelay(2, true))
    }

    @Test
    fun journalRestoresLargeUnicodeDraftAndKeepsLastCompleteGeneration() = runBlocking {
        val files = mutableMapOf<String, ByteArray>()
        var interrupt = false
        val vault = object : SecretVault {
            override suspend fun put(secretRef: String, secret: ByteArray) {
                require(secretRef.matches(Regex("[A-Za-z0-9_-]{1,128}")) && secret.size <= 65536)
                if (interrupt && secretRef.endsWith("_1")) error("Power loss")
                files[secretRef] = secret.copyOf()
            }
            override suspend fun read(secretRef: String) = files[secretRef]?.copyOf()
            override suspend fun references() = files.keys.toSet()
            override suspend fun delete(secretRef: String) {
                files.remove(secretRef)
            }
        }
        val vaultA = BatchWorkspace(vault)
        val long = "材質".repeat(24_000)
        val saved = BatchCheckpoint(long, BatchDraftInfo("Alley", "studio/demo", 5, 768), pending = 1)
        vaultA.save("account-A", saved)
        assertEquals(null, vaultA.restore("account-B"))
        interrupt = true
        assertTrue(runCatching { vaultA.save("account-A", saved.copy(text = long + "!")) }.isFailure)
        val reopened = BatchWorkspace(vault)
        assertEquals(saved, reopened.restore("account-A"))
        interrupt = false
        val plan = BatchRunPlan(review, draft, mapOf("third" to "Study v2 · source 4"))
        val part = plan.receipt("job-1", 1, batchParts(draft, 2).first())
        reopened.record("account-A", part)
        assertEquals(part, vaultA.parts("account-A")["job-1"])
        assertTrue(vaultA.parts("account-B").isEmpty())
        vaultA.forget("account-A", "job-1")
        vaultA.save("account-A", saved.copy(text = "", pending = 0))
        assertEquals(null, reopened.restore("account-A"))
        assertTrue(files.isEmpty())
    }

    @Test
    fun splitRunReassemblesOutOfOrderWithoutChangingOriginalIdsAtEveryEffort() {
        for (effort in IntelligenceEffort.entries) {
            val approved = review.copy(name = "Alley", level = effort.ordinal)
            val plan = BatchRunPlan(approved, draft, mapOf("third" to "Study v2 · source 4"))
            val chunks = batchParts(draft, 2)
            val first = plan.receipt("a", 1, chunks.first())
            val second = plan.receipt("b", 2, chunks.last())
            assertEquals(first.runId, second.runId)
            assertEquals(mapOf("row-1" to "row-4"), second.rows)
            val a = BatchMeta("a", "completed", totalRequests = 2, completedRequests = 2, chargedUsd = "0.01")
            val b = BatchMeta("b", "completed", totalRequests = 1, failedRequests = 1, chargedUsd = "0.02")
            val mapping = mapOf("a" to first, "b" to second)
            val run = groupBatchRuns(listOf(b, a), mapping).single()
            assertEquals("Alley", run.name)
            assertEquals(listOf(a, b), run.jobs)
            assertEquals(3, run.processed)
            assertEquals(1, run.failed)
            assertEquals("0.03", run.charged)
            assertEquals(null, groupBatchRuns(listOf(b), mapping).single().charged)
            val collector = BatchRunCollector()
            fun history(text: String) = BatchHistory(batchOriginals(text), "studio/demo", effort)
            collector.add(
                """{"results":[{"custom_id":"row-1","error":"interrupted","check_usage":true}]}""",
                history(chunks.last()),
                second,
                false
            )
            collector.add(
                """{"results":[{"custom_id":"row-3","response":"B"},{"custom_id":"row-1","response":"A"}]}""",
                history(chunks.first()),
                first,
                false
            )
            val export = collector.finish(false)
            assertFalse(export.partial)
            assertTrue(collector.finish(true).json.contains("\"partial\":true"))
            assertEquals(effort, export.history.effort)
            assertEquals(batchOriginals(draft), export.history.prompts)
            assertEquals("Study v2 · source 4", export.sources["row-4"])
            assertTrue(export.json.contains(""""custom_id":"row-4","error":"interrupted","check_usage":true"""))
            assertThrows(IllegalArgumentException::class.java) {
                collector.add("""{"results":[{"custom_id":"row-1","response":"second"}]}""", history(chunks.last()), second, false)
            }
        }
    }

    @Test
    fun rateHintsCostsAndPrivateControlStatesAreBounded() {
        assertEquals(120_000L, batchRetryDelay("120"))
        assertEquals(60_000L, batchRetryDelay("Thu, 1 Jan 1970 00:01:00 GMT", 0L))
        assertEquals(null, batchRetryDelay("9223372036854775807"))
        assertEquals(null, batchRetryDelay("-2"))
        assertEquals(null, batchReportedCost("1e1000000"))
        assertEquals(null, batchReportedCost("-0.1"))
        assertEquals("0.01", batchReportedCost("0.010"))
        for (status in listOf("waiting", "paused", "pausing")) {
            assertTrue(BatchMeta("local", status, privateBatch = true).canRequestCancellation)
            assertFalse(BatchMeta("remote", status).canRequestCancellation)
        }
    }
}
