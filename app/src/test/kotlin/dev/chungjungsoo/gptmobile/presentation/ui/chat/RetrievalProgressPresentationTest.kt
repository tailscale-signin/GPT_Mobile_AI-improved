package dev.chungjungsoo.gptmobile.presentation.ui.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RetrievalProgressPresentationTest {
    @Test
    fun receiptKeepsRequestedAdmittedAndObservedConcurrencyDistinct() {
        val presentation = present()
        assertEquals("Retrieval intelligence · Finished", presentation.heading)
        assertTrue(presentation.acquisition.contains("12 page attempts reserved"))
        assertTrue(presentation.inference.contains("requested maximum 8"))
        assertTrue(presentation.inference.contains("admitted maximum 2"))
        assertTrue(presentation.inference.contains("observed peak 1 requests in flight"))
        assertTrue(presentation.measurementNote!!.contains("Backend inference concurrency was not measured"))
        assertFalse(presentation.acquisition.contains("pages acquired"))
    }

    @Test
    fun distinguishesSnippetLookupSourceCoverageAndHelperCosts() {
        val lookup = present(
            "verification" to JsonPrimitive("SNIPPETS_ONLY"),
            "state" to JsonPrimitive("RANK"),
            "projectedSourceCount" to JsonPrimitive(24),
            "retainedSourceCount" to JsonPrimitive(47),
            "cloudBudgetScope" to JsonPrimitive("HELPER_INFERENCE_ONLY")
        )
        assertNull(lookup.status)
        assertTrue(lookup.verification.contains("snippets only"))
        assertTrue(lookup.sourceCoverage!!.contains("24 of 47"))
        assertTrue(lookup.costScope!!.contains("Helper model"))
        assertNull(present("retainedSourceCount" to JsonPrimitive(3)).sourceCoverage)
    }

    @Test
    fun failuresStayDistinctAndARejectedCheckpointCannotBeOverriddenByDisplayData() {
        assertEquals("Retrieval incomplete", present("state" to JsonPrimitive("PARTIAL_ACQUISITION")).heading)
        assertEquals("Search failed", present("state" to JsonPrimitive("ACQUISITION_FAILED")).heading)
        assertEquals("Retrieval paused", present("state" to JsonPrimitive("POLICY_CHANGED")).heading)
        val newer = Json.parseToJsonElement(envelope("schemaVersion" to JsonPrimitive(2))).jsonObject
        assertNull(retrievalProgressPresentation("web_search", "web_search", envelope(), newer))
    }

    @Test
    fun missingCostRemainsUnknownAndReservationsAreNeverShownAsSpend() {
        val unknown = present()
        assertEquals("Cloud reserved: USD 0.15 · Cost: not reported", unknown.cloud)
        val zero = present("cloudCostMicros" to JsonPrimitive(0))
        assertEquals("Cloud reserved: USD 0.15 · Cost: USD 0.00", zero.cloud)
        val measured = present("cloudCostMicros" to JsonPrimitive(125_001))
        assertEquals("Cloud reserved: USD 0.15 · Cost: USD 0.125001", measured.cloud)
    }

    @Test
    fun malformedAndUnsupportedResultsDoNotRenderAReceiptCard() {
        assertNull(retrievalProgressPresentation("calculator", "calculator", envelope()))
        assertNull(retrievalProgressPresentation("web_search", "web_search", "broken JSON"))
        assertNull(retrievalProgressPresentation("web_search", "web_search", envelope("schemaVersion" to JsonPrimitive(2))))
        assertNull(retrievalProgressPresentation("web_search", "web_search", envelope("source" to JsonPrimitive("source-document"))))
        assertNull(retrievalProgressPresentation("web_search", "web_search", "{\"sources\":[${envelope()}]}"))
        assertNull(retrievalProgressPresentation("web_search", "web_search", " ".repeat(1_048_577)))
    }

    @Test
    fun checkpointReceiptSurvivesClippedDisplayAndTakesPrecedenceOverDisplayCounters() {
        val checkpoint = Json.parseToJsonElement(envelope()) as JsonObject
        val clipped = retrievalProgressPresentation("read_url", "read_url", "{\"result\": [Result truncated to output budget]", checkpoint)
        assertNotNull(clipped)
        assertTrue(clipped!!.acquisition.startsWith("3 queries"))
        val conflictingDisplay = envelope("queries" to JsonPrimitive(500))
        val preferred = retrievalProgressPresentation("crawler", "crawler", conflictingDisplay, checkpoint)
        assertTrue(preferred!!.acquisition.startsWith("3 queries"))
    }

    @Test
    fun negativeStringAndOverflowCountersStayUnknownWithoutInventingZero() {
        val presentation = present(
            "queries" to JsonPrimitive(-1),
            "workerCalls" to JsonPrimitive("2"),
            "uniqueSources" to JsonPrimitive(Long.MAX_VALUE),
            "cloudCostMicros" to JsonPrimitive(-30),
            "requestedInferenceSlots" to JsonPrimitive(32)
        )
        assertTrue(presentation.acquisition.startsWith("unknown queries"))
        assertTrue(presentation.acquisition.endsWith("unknown unique sources"))
        assertTrue(presentation.inference.startsWith("unknown AI worker calls"))
        assertTrue(presentation.inference.contains("requested maximum unknown"))
        assertTrue(presentation.cloud.endsWith("Cost: not reported"))
    }

    @Test
    fun anUnknownMeasurementBasisDoesNotPretendToMeasurePagesOrBackendSlots() {
        val presentation = present("pageCountBasis" to JsonPrimitive("UNKNOWN"), "inferencePeakBasis" to JsonPrimitive("UNKNOWN"))
        assertTrue(presentation.acquisition.contains("Page count unavailable"))
        assertTrue(presentation.inference.contains("observed inference peak unavailable"))
        assertNull(presentation.measurementNote)
    }

    @Test
    fun incompleteResultsRetainFailureAndVerificationQualifications() {
        val presentation = present("state" to JsonPrimitive("MODEL_UNAVAILABLE"))
        assertNotNull(presentation.status)
        assertTrue(presentation.status!!.contains("unavailable"))
        assertEquals("Quote matches checked; AI review is not independent.", presentation.verification)
        assertEquals("Verification disabled.", present("verification" to JsonPrimitive("DISABLED")).verification)
        assertEquals("Verification has not run.", present("verification" to JsonPrimitive("NOT_RUN")).verification)
    }

    @Test
    fun partialReviewAndOptionalTimeoutKeepTheirDistinctScopes() {
        val presentation = present(
            "state" to JsonPrimitive("WORKER_TIMEOUT"),
            "verification" to JsonPrimitive("PARTIAL_REVIEW"),
            "workerCountBasis" to JsonPrimitive("COMPLETED_MODEL_RESPONSES"),
            "completedWorkerCalls" to JsonPrimitive(1),
            "requestedWorkerStages" to JsonPrimitive(3),
            "timedOutWorkerStages" to JsonPrimitive(1)
        )
        assertTrue(presentation.status.orEmpty().contains("Acquired source evidence was retained"))
        assertTrue(presentation.verification.contains("Some claims remain unreviewed"))
        assertTrue(presentation.inference.startsWith("1 completed AI worker calls · 3 requested stages · 1 timed out"))
        assertTrue(present("verification" to JsonPrimitive("REVIEW_FOUND_ISSUES")).verification.contains("unsupported claims or contradictions"))
    }

    private fun present(vararg changes: Pair<String, kotlinx.serialization.json.JsonElement>): RetrievalProgressPresentation =
        requireNotNull(retrievalProgressPresentation("web_search", "builtin__web_search", envelope(*changes)))

    private fun envelope(vararg changes: Pair<String, kotlinx.serialization.json.JsonElement>): String {
        val receipt = buildJsonObject {
            put("source", "retrieval_intelligence")
            put("schemaVersion", 1)
            put("state", "REVIEW")
            put("stage", "COMPLETE")
            put("queries", 3)
            put("acquiredPages", 12)
            put("pageCountBasis", "RESERVED_ATTEMPTS")
            put("uniqueSources", 9)
            put("workerCalls", 4)
            put("requestedInferenceSlots", 8)
            put("admittedInferenceSlots", 2)
            put("observedPeakInference", 1)
            put("inferencePeakBasis", "CLIENT_INFLIGHT_REQUESTS_NOT_BACKEND_SLOTS")
            put("cloudReservedMicros", 150_000)
            put("cloudCostMicros", JsonNull)
            put("verification", "REVIEWED_WITH_CITATION_CHECKS")
        }
        return buildJsonObject { put("retrieval", JsonObject(receipt + changes.toMap())) }.toString()
    }
}
