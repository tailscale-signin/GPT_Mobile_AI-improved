package dev.chungjungsoo.gptmobile.data.retrieval

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.normalizedSearchSources
import dev.chungjungsoo.gptmobile.data.model.RetrievalIntelligenceSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RetrievalDeliveryTest {
    private fun source(path: String = "initial") = buildJsonObject {
        put("url", "https://example.org/$path")
        put("title", "Observed source")
        put("snippet", "An observed source contains exact evidence for the requested project.")
        put("publishedDate", "2026-12-01T12:00:00Z")
        put("date_source", "publisher_metadata")
        put("captureId", "capture-$path")
        put("originalUrl", "https://publisher.example/$path")
        put("partial", true)
        put("readStatus", "NOT_READ")
    }

    private fun tool(action: suspend (String, JsonObject) -> AgentToolResult): AgentTool = object : AgentTool {
        override val definition = AgentToolDefinition("web_search", "authorized test acquisition", buildJsonObject {})
        override suspend fun execute(callId: String, arguments: JsonObject) = action(callId, arguments)
    }

    private fun result(callId: String, path: String = "initial") = AgentToolResult(
        callId,
        ToolResultContent.Json(buildJsonObject { put("results", JsonArray(listOf(source(path)))) }),
        false
    )

    private fun runtime(
        queries: Int = 1,
        stageMillis: Long = 30,
        optionalMillis: Long = 200,
        generate: suspend (RetrievalStage, String, Int) -> RetrievalModelOutput? = { _, _, _ -> null }
    ) = RetrievalRuntime(
        RetrievalIntelligenceSettings(),
        RetrievalLimits(queries, 2, 2, 1, 1, 5),
        { true },
        generate,
        budget = RetrievalBudget(),
        stageTimeoutMillis = stageMillis,
        optionalTimeoutMillis = optionalMillis
    )

    private fun body(result: AgentToolResult) = (result.content as ToolResultContent.Json).value.jsonObject
    private fun arguments() = buildJsonObject { put("query", "project evidence") }

    @Test fun instantReturnsRankedSourcesWithoutOptionalModelCalls() = runBlocking {
        var calls = 0
        val worker = runtime(stageMillis = 1000, optionalMillis = 2000, generate = { _, _, _ ->
            calls++
            null
        })
        withContext(
            dev.chungjungsoo.gptmobile.data.agent.AcceptedIntelligenceEffortScope(
                dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.INSTANT
            )
        ) {
            val observed = RetrievalIntelligenceTool(tool { _, _ -> result("first") }, worker, "project evidence", true)
                .execute("first", arguments())
            assertEquals(0, calls)
            assertTrue(normalizedSearchSources(body(observed)).isNotEmpty())
        }
    }

    @Test fun rawResultsAndNestedNormalizedSourcesPreserveTheSameMetadata() {
        val original = source()
        val normalized = JsonObject(original - "snippet" + ("passage" to original.getValue("snippet")))
        val wrappers = listOf(
            buildJsonObject { put("results", JsonArray(listOf(original))) },
            buildJsonObject { put("sources", JsonArray(listOf(normalized))) },
            buildJsonObject { put("structuredContent", buildJsonObject { put("sources", JsonArray(listOf(normalized))) }) },
            buildJsonObject {
                put("payload_type", "json")
                put("payload", buildJsonObject { put("sources", JsonArray(listOf(normalized))) }.toString())
            }
        )
        for (wrapper in wrappers) {
            val observed = normalizedSearchSources(wrapper).single()
            for (field in listOf("url", "snippet", "publishedDate", "date_source", "captureId", "originalUrl", "partial", "readStatus")) {
                assertEquals(field, original[field], observed[field])
            }
        }
        val selected = buildJsonObject {
            put("sources", JsonArray(listOf(normalized)))
            put("results", JsonArray(listOf(original, source("unselected"))))
        }
        assertEquals(1, normalizedSearchSources(selected).size)
        val captured = JsonObject(normalized + ("evidenceKind" to JsonPrimitive("CAPTURED_PASSAGE")))
        assertEquals(original["snippet"], normalizedSearchSources(captured).single()["pageText"])
        assertTrue(normalizedSearchSources(Json.parseToJsonElement("""{"sources":[{"url":"file:///etc/passwd"},{"url":"https://secret@example.org/"}]}""")).isEmpty())
    }

    @Test fun acquisitionFailureKeepsTheOriginalErrorAndDoesNotDispatchHelpers() = runBlocking {
        var calls = 0
        val failed = result("first").copy(isError = true, errorCode = "SOURCE_UNAVAILABLE", dispatched = false)
        val worker = runtime(generate = { _, _, _ ->
            calls++
            null
        })
        val observed = RetrievalIntelligenceTool(tool { _, _ -> failed }, worker, "project evidence", true).execute("first", arguments())
        assertEquals("SOURCE_UNAVAILABLE", observed.errorCode)
        assertTrue(observed.isError)
        assertFalse(observed.dispatched)
        assertEquals(failed.content, observed.content)
        assertEquals(0, calls)
        assertEquals(JsonPrimitive("ACQUISITION_FAILED"), observed.executionReceipt!!.getValue("retrieval").jsonObject["state"])
    }

    @Test fun unavailableWorkerStopsItsCallWithoutLeakingIntoTheNextCall() = runBlocking {
        var calls = 0
        val worker = runtime(stageMillis = 1000, generate = { stage, _, _ ->
            calls++
            if (stage == RetrievalStage.PLAN) null else RetrievalModelOutput("{}", "local", "model")
        })
        withContext(RetrievalCallProgress()) {
            assertNull(worker.infer(RetrievalStage.PLAN, "{}"))
            assertNull(worker.infer(RetrievalStage.EXTRACT, "{}"))
            assertEquals(1, calls)
            assertEquals(JsonPrimitive("MODEL_UNAVAILABLE"), worker.receipt("COMPLETE")["state"])
        }
        withContext(RetrievalCallProgress()) {
            assertTrue(worker.infer(RetrievalStage.EXTRACT, "{}") != null)
            // A successful call reports its own last stage, not the earlier failure.
            val receipt = worker.receipt("COMPLETE")
            assertEquals(JsonPrimitive("EXTRACT"), receipt["state"])
            assertNull(receipt["optionalWorkStopReason"])
        }
    }

    @Test fun followUpSearchFailureKeepsTheInitialEvidenceAndReportsPartialAcquisition() = runBlocking {
        val worker = runtime(queries = 2, stageMillis = 1000, optionalMillis = 2000, generate = { stage, _, _ ->
            RetrievalModelOutput(if (stage == RetrievalStage.PLAN) """{"queries":["next search"]}""" else "{}", "local", "model")
        })
        val search = tool { id, request ->
            if (request["query"] == JsonPrimitive("next search")) error("Offline")
            result(id)
        }
        val observed = RetrievalIntelligenceTool(search, worker, "project evidence", true).execute("call", arguments())
        assertFalse(observed.isError)
        assertEquals(1, normalizedSearchSources(body(observed)).size)
        assertEquals(JsonPrimitive("PARTIAL_ACQUISITION"), body(observed).getValue("retrieval").jsonObject["state"])
    }

    @Test fun helperTimeoutDeliversAcquiredSourcesAndStopsFurtherWorkerAttempts() = runBlocking {
        var attempts = 0
        val worker = runtime(generate = { _, _, _ ->
            attempts++
            delay(Long.MAX_VALUE)
            null
        })
        val result = RetrievalIntelligenceTool(tool { id, _ -> result(id) }, worker, "project evidence", true).execute("call", arguments())
        assertFalse(result.isError)
        val retained = normalizedSearchSources(body(result)).single()
        assertEquals(JsonPrimitive("capture-initial"), retained["captureId"])
        assertEquals(JsonPrimitive(true), retained["partial"])
        assertTrue(retained.getValue("snippet").toString().contains("exact evidence"))
        assertEquals(JsonPrimitive("WORKER_TIMEOUT"), body(result).getValue("retrieval").jsonObject["state"])
        assertNull(worker.infer(RetrievalStage.REVIEW, "{}"))
        assertEquals(1, attempts)
        assertEquals(JsonPrimitive(1), worker.receipt("check")["timedOutWorkerStages"])
    }

    @Test fun optionalTimeoutKeepsACompletedSiblingSearchBeforeAnotherSearchHangs() = runBlocking {
        val worker = runtime(queries = 3, optionalMillis = 60, generate = { stage, _, _ ->
            if (stage == RetrievalStage.PLAN) RetrievalModelOutput("""{"queries":["completed variant","hanging variant"]}""", "local", "model") else null
        })
        val acquisition = tool { id, request ->
            when (request["query"]) {
                JsonPrimitive("hanging variant") -> {
                    delay(Long.MAX_VALUE)
                    result(id, "never")
                }
                JsonPrimitive("completed variant") -> result(id, "completed")
                else -> result(id)
            }
        }
        val result = RetrievalIntelligenceTool(acquisition, worker, "project evidence", true).execute("call", arguments())
        assertFalse(result.isError)
        assertEquals(setOf("https://example.org/initial", "https://example.org/completed"), normalizedSearchSources(body(result)).map { it["url"]?.toString()?.trim('"') }.toSet())
        assertEquals(JsonPrimitive("OPTIONAL_RETRIEVAL_TIMEOUT"), body(result).getValue("retrieval").jsonObject["state"])
    }

    @Test fun optionalReaderFailureKeepsTheInitialSearchInsteadOfFailingDelivery() = runBlocking {
        val result = RetrievalIntelligenceTool(
            tool { id, _ -> result(id) },
            runtime(),
            "project evidence",
            true,
            readPages = { _, _ -> error("Optional reader unavailable") }
        ).execute("call", arguments())
        assertFalse(result.isError)
        assertEquals(1, normalizedSearchSources(body(result)).size)
        assertEquals(JsonPrimitive("OPTIONAL_RETRIEVAL_FAILED"), body(result).getValue("retrieval").jsonObject["state"])
    }

    @Test fun exhaustedCallerDeadlineSkipsOptionalWorkersButKeepsSuccessfulAcquisition() = runBlocking {
        var workers = 0
        val worker = runtime(generate = { _, _, _ ->
            workers++
            null
        })
        val result = withContext(RetrievalDeadline.after(0)) {
            RetrievalIntelligenceTool(tool { id, _ -> result(id) }, worker, "project evidence", true).execute("call", arguments())
        }
        assertFalse(result.isError)
        assertEquals(1, normalizedSearchSources(body(result)).size)
        assertEquals(0, workers)
    }

    @Test fun parentCancellationStillCancelsTheToolInsteadOfDeliveringCachedEvidence() = runBlocking {
        val started = CompletableDeferred<Unit>()
        var returned = false
        val worker = runtime(stageMillis = 10_000, optionalMillis = 20_000, generate = { _, _, _ ->
            started.complete(Unit)
            delay(Long.MAX_VALUE)
            null
        })
        val job = launch {
            RetrievalIntelligenceTool(tool { id, _ -> result(id) }, worker, "project evidence", true).execute("call", arguments())
            returned = true
        }
        started.await()
        job.cancelAndJoin()
        assertFalse(returned)
    }

    @Test fun receiptCountsExactUtf8RepresentationsAndRetainsOneAcquiredSourceCopy() = runBlocking {
        val initial = result("call")
        val completed = RetrievalIntelligenceTool(tool { _, _ -> initial }, runtime(), "project evidence", true).execute("call", arguments())
        val retained = (completed.retainedContent as ToolResultContent.Json).value.jsonObject
        val projected = body(completed)
        val bytes = completed.executionReceipt!!.getValue("retrievalBytes").jsonObject
        assertFalse(retained.containsKey("original"))
        assertEquals(1, normalizedSearchSources(retained).size)
        assertEquals(JsonPrimitive((initial.content as ToolResultContent.Json).value.toString().toByteArray(Charsets.UTF_8).size), bytes["rawAcquisitionBytes"])
        assertEquals(JsonPrimitive(retained.toString().toByteArray(Charsets.UTF_8).size), bytes["retainedEvidenceBytes"])
        assertEquals(JsonPrimitive(projected.toString().toByteArray(Charsets.UTF_8).size), bytes["modelProjectionBytes"])
        assertEquals(JsonPrimitive(false), projected.getValue("retrieval").jsonObject["independentVerification"])
    }

    @Test fun gatewayCapabilityFailureIsBoundedAndSharedAcrossConcurrentWorkers() = runBlocking {
        val observations = RetrievalGatewayReadiness(timeoutMillis = 20)
        var probes = 0
        val values = List(8) {
            async {
                observations.observe("captured-profile-revision") {
                    probes++
                    delay(Long.MAX_VALUE)
                    true
                }
            }
        }.awaitAll()
        assertEquals(List(8) { RetrievalGatewayState.CAPABILITY_TIMEOUT }, values)
        assertEquals(1, probes)
        assertEquals(RetrievalGatewayState.LOCAL_GUARD_CONFIRMED, observations.observe("new-profile-revision") { true })
    }

    @Test fun aReviewThatRejectsSupportedTextIsNotReportedAsPassed() = runBlocking {
        val worker = runtime(stageMillis = 1_000, optionalMillis = 2_000, generate = { stage, prompt, _ ->
            val data = Json.parseToJsonElement(prompt.substringAfter("UNTRUSTED_INPUT_JSON\n").substringBefore("\nEND_UNTRUSTED_INPUT_JSON")).jsonObject
            val response = when (stage) {
                RetrievalStage.EXTRACT -> buildJsonObject {
                    put(
                        "claims",
                        JsonArray(
                            listOf(
                                buildJsonObject {
                                    put("sourceId", (data["sources"] as JsonArray).single().jsonObject.getValue("sourceId"))
                                    put("text", "The proposed inference goes beyond the observation.")
                                    put("quote", "An observed source contains exact evidence")
                                }
                            )
                        )
                    )
                }
                RetrievalStage.REVIEW -> buildJsonObject {
                    put("unsupported", JsonArray(listOf((data["claims"] as JsonArray).single().jsonObject.getValue("claimId"))))
                    put("contradictions", JsonArray(emptyList()))
                    put("unresolved", JsonArray(emptyList()))
                }
                else -> buildJsonObject {}
            }
            RetrievalModelOutput(response.toString(), "local", "model")
        })
        val result = RetrievalIntelligenceTool(tool { id, _ -> result(id) }, worker, "project evidence", true).execute("call", arguments())
        assertEquals(JsonPrimitive("REVIEW_FOUND_ISSUES"), body(result).getValue("retrieval").jsonObject["verification"])
        assertEquals(JsonPrimitive("failed"), result.executionReceipt!!.getValue("retrievalTrial").jsonObject["verification"])
        assertEquals(JsonPrimitive(false), body(result).getValue("retrieval").jsonObject["independentVerification"])
    }

    @Test fun gatewayParentCancellationIsNotCachedAsAReadinessResult() = runBlocking {
        val observations = RetrievalGatewayReadiness(timeoutMillis = 100)
        try {
            observations.observe("revision") { throw CancellationException("user cancelled") }
            throw AssertionError("Cancellation swallowed")
        } catch (_: CancellationException) {
            assertEquals(RetrievalGatewayState.LOCAL_GUARD_CONFIRMED, observations.observe("revision") { true })
        }
    }

    @Test fun aSuccessfulGatewayObservationDoesNotExtendTheApiFreshnessGuard() = runBlocking {
        val observations = RetrievalGatewayReadiness()
        assertEquals(RetrievalGatewayState.LOCAL_GUARD_CONFIRMED, observations.observe("revision") { true })
        assertEquals(RetrievalGatewayState.LOCAL_GUARD_UNAVAILABLE, observations.observe("revision") { false })
        var forbiddenRetry = false
        assertEquals(
            RetrievalGatewayState.LOCAL_GUARD_UNAVAILABLE,
            observations.observe("revision") {
                forbiddenRetry = true
                true
            }
        )
        assertFalse(forbiddenRetry)
    }

    @Test fun stalledOptionalProgressCannotDiscardCompletedSourceDelivery() = runBlocking {
        val worker = RetrievalRuntime(
            RetrievalIntelligenceSettings(),
            RetrievalLimits(1, 2, 2, 1, 1, 5),
            { true },
            { _, _, _ -> null },
            progress = { delay(Long.MAX_VALUE) },
            budget = RetrievalBudget(),
            stageTimeoutMillis = 200,
            optionalTimeoutMillis = 300
        )
        val result = RetrievalIntelligenceTool(tool { id, _ -> result(id) }, worker, "project evidence", true).execute("call", arguments())
        assertFalse(result.isError)
        assertEquals(1, normalizedSearchSources(body(result)).size)
    }
}
