package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.network.ProviderHttpFailure
import dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubClaimExtractionTest {
    private val request = GitHubClaimBatches.Request("{}", emptySet())
    private val response = """{"claims":[{"kind":"not_measured","subject":"Remaining acceptance"}]}"""

    private fun session(events: Flow<ProviderEvent>) = object : AgentProviderSession {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> {
            assertTrue(tools.isEmpty())
            assertTrue(exchanges.isEmpty())
            return events
        }
    }

    private suspend fun collect(events: Flow<ProviderEvent>) = GitHubClaimExtraction.collect(request, { session(events) }, Dispatchers.Unconfined)

    private suspend fun failed(events: Flow<ProviderEvent>): GitHubClaimExtraction.Failure = try {
        collect(events)
        throw AssertionError("Expected extraction failure")
    } catch (failure: GitHubClaimExtraction.Failure) {
        failure
    }

    @Test fun oneClaimReasoningOnlyLimitPreservesProviderFailureAndOffersAFeasibleRecovery() = runBlocking {
        val original = ProviderEvent.Failed("Output ceiling reached", errorCode = "OUTPUT_LIMIT", transportComplete = true, invocationId = "claim-attempt")
        val events = flowOf(
            ProviderEvent.ThinkingDelta("private reasoning"),
            ProviderEvent.Usage(outputTokens = 2048, reasoningTokens = 2048, finishReason = "length"),
            original,
            ProviderEvent.Completed
        )
        val failure = try {
            GitHubClaimExtraction.collect(request.copy(maxClaims = 1), { session(events) }, Dispatchers.Unconfined)
            throw AssertionError("Expected output-limit failure")
        } catch (failure: GitHubClaimExtraction.Failure) {
            failure
        }
        assertSame(original, failure.providerFailure)
        assertEquals("GITHUB_EXTRACTION_OUTPUT_LIMIT", failure.code)
        assertEquals(JsonPrimitive(0), failure.observations?.get("claim_extraction_response_characters"))
        assertEquals(JsonPrimitive(1), failure.observations?.get("claim_extraction_max_claims"))
        assertEquals("UPDATE_OUTPUT_CAPACITY_OR_REMAINING_REQUEST", GitHubClaimExtraction.outputLimitRecovery(failure.observations))
        assertFalse(failure.observations.toString().contains("private reasoning"))
        assertEquals("RESUME_THIS_BATCH_WITH_A_SMALLER_CLAIM_LIMIT", GitHubClaimExtraction.outputLimitRecovery(null))
    }

    @Test fun completeSchemaValidOutputSurvivesEverySupportedLengthFinish() = runBlocking {
        for (finish in listOf("length", "max_tokens", "max_output_tokens", "token_limit")) {
            val result = collect(flowOf(ProviderEvent.TextDelta(response), ProviderEvent.Usage(finishReason = finish), ProviderEvent.Completed))
            assertEquals((Json.parseToJsonElement(response) as JsonObject)["claims"], result["claims"])
        }
    }

    @Test fun completedProviderOutputLimitCanUseValidatedOutputOrRequestSmallerBatch() = runBlocking {
        for (code in listOf("OUTPUT_LIMIT", "COMPLETION_REPAIR_BUDGET_EXHAUSTED")) {
            val failure = ProviderEvent.Failed("Output allowance reached", errorCode = code, transportComplete = true, invocationId = "owned-attempt")
            assertTrue(collect(flowOf(ProviderEvent.TextDelta(response), failure))["claims"] != null)
            val truncated = failed(flowOf(ProviderEvent.TextDelta("{\"claims\":["), failure))
            assertEquals("GITHUB_EXTRACTION_OUTPUT_LIMIT", truncated.code)
            assertTrue(truncated.repairAllowed)
            assertSame(failure, truncated.providerFailure)
        }
    }

    @Test fun unknownOutcomeCannotBecomeSchemaRepairEvenAfterLaterOutputLimit() = runBlocking {
        val original = ProviderEvent.Failed(
            "Inspect the saved job",
            errorCode = "GATEWAY_OUTCOME_UNKNOWN",
            failureDetails = buildJsonObject { put("requires_reconciliation", true) },
            invocationId = "unknown-attempt"
        )
        val result = failed(
            flowOf(original, ProviderEvent.TextDelta(response), ProviderEvent.Failed("Limit", errorCode = "OUTPUT_LIMIT", transportComplete = true), ProviderEvent.Completed)
        )
        assertEquals("GATEWAY_OUTCOME_UNKNOWN", result.code)
        assertSame(original, result.providerFailure)
    }

    @Test fun interruptedExtractionRetainsItsOwnCountsAndOriginalProviderFailure() = runBlocking {
        val aborted = ProviderEvent.Failed("Stream interrupted", errorCode = "CONNECTION_ABORTED", transportComplete = false)
        val result = failed(flowOf(ProviderEvent.TextDelta("part"), aborted))
        assertSame(aborted, result.providerFailure)
        assertFalse(result.repairAllowed)
        assertEquals(JsonPrimitive(4), result.observations?.get("claim_extraction_response_characters"))
        assertEquals(JsonPrimitive(false), result.observations?.get("claim_extraction_completed"))
    }

    @Test fun interruptedReasoningOnlyClaimStreamCannotAuthorizeReplay() = runBlocking {
        val failure = failed(
            flow {
                emit(ProviderEvent.ThinkingDelta("private reasoning"))
                throw java.net.SocketException("Connection reset")
            }
        )
        val details = requireNotNull(failure.providerFailure?.failureDetails)
        assertFalse(failure.repairAllowed)
        assertEquals(JsonPrimitive(false), details["request_replay_allowed"])
        assertEquals(JsonPrimitive(false), details["logical_continuation_allowed"])
        assertFalse(details.toString().contains("private reasoning"))
    }

    @Test fun incompleteOutputLimitCannotAuthorizeAnotherExtractionAttempt() = runBlocking {
        val original = ProviderEvent.Failed("Output allowance reached", errorCode = "OUTPUT_LIMIT", invocationId = "incomplete-attempt")
        val result = failed(flowOf(ProviderEvent.TextDelta(response), original, ProviderEvent.Completed))
        assertEquals("OUTPUT_LIMIT", result.code)
        assertSame(original, result.providerFailure)
    }

    @Test fun rateLimitCannotBeOverwrittenByALaterCompletedOutputLimit() = runBlocking {
        val original = ProviderEvent.Failed("HTTP 429", errorCode = "429", invocationId = "rejected-attempt")
        val result = failed(
            flowOf(original, ProviderEvent.TextDelta(response), ProviderEvent.Failed("Limit", errorCode = "OUTPUT_LIMIT", transportComplete = true), ProviderEvent.Usage(finishReason = "length"), ProviderEvent.Completed)
        )
        assertEquals("429", result.code)
        assertSame(original, result.providerFailure)
    }

    @Test fun unknownAcceptanceAndExplicitAutomaticRetryProhibitionCannotBecomeLimitRecovery() = runBlocking {
        val conditions = listOf(
            buildJsonObject { put("remote_acceptance", "UNKNOWN") },
            buildJsonObject { put("requires_reconciliation", true) },
            buildJsonObject { put("automatic_retry_allowed", false) }
        )
        for (details in conditions) {
            val original = ProviderEvent.Failed("Limit", errorCode = "OUTPUT_LIMIT", transportComplete = true, failureDetails = details)
            val result = failed(flowOf(ProviderEvent.TextDelta(response), original, ProviderEvent.Completed))
            assertEquals("OUTPUT_LIMIT", result.code)
            assertSame(original, result.providerFailure)
            assertFalse(result.repairAllowed)
        }
    }

    @Test fun completedOutputLimitCanRepairAsNewBatchWithoutReplayingSameRequest() = runBlocking {
        val details = buildJsonObject {
            put("retryable", false)
            put("request_replay_allowed", false)
            put("logical_continuation_allowed", false)
            put("remote_acceptance", "YES")
        }
        val original = ProviderEvent.Failed("Limit", errorCode = "OUTPUT_LIMIT", transportComplete = true, failureDetails = details)
        val result = failed(flowOf(ProviderEvent.TextDelta("""{"claims":["""), original, ProviderEvent.Completed))

        assertEquals("GITHUB_EXTRACTION_OUTPUT_LIMIT", result.code)
        assertTrue(result.repairAllowed)
        assertEquals(JsonPrimitive(false), result.providerFailure?.failureDetails?.get("request_replay_allowed"))
        assertEquals(JsonPrimitive(false), result.providerFailure?.failureDetails?.get("logical_continuation_allowed"))
    }

    @Test fun laterFailuresCanOnlyTightenCompletedLimitRepair() = runBlocking {
        val first = ProviderEvent.Failed("Limit", errorCode = "OUTPUT_LIMIT", transportComplete = true, invocationId = "first-attempt")
        val laterFailures = listOf(
            first.copy(failureDetails = buildJsonObject { put("automatic_retry_allowed", false) }),
            first.copy(transportComplete = false),
            ProviderEvent.Failed("HTTP 429", errorCode = "429")
        )
        for (later in laterFailures) {
            val result = failed(flowOf(first, ProviderEvent.TextDelta(response), later, ProviderEvent.Completed))
            assertSame(first, result.providerFailure)
            assertFalse(result.repairAllowed)
        }
    }

    @Test fun thrownHttpRateLimitRetainsRetryTimeAndIsNotMalformedJson() = runBlocking {
        val result = failed(flow { throw ProviderHttpFailure(429, retryAfterMs = 30_156, knownNotAccepted = true) })
        assertEquals("429", result.code)
        assertEquals(JsonPrimitive(429), result.providerFailure?.failureDetails?.get("http_status"))
        assertEquals(JsonPrimitive(30_156), result.providerFailure?.failureDetails?.get("retry_after_ms"))
        assertEquals(JsonPrimitive("model_invocation"), result.providerFailure?.failureDetails?.get("failed_stage"))
    }

    private fun rejected(retryAt: Long = 3103) = ProviderEvent.Failed(
        "Provider rate limit",
        errorCode = "429",
        providerLimit = ProviderLimitDecision("OPENROUTER", "selected", "selected-model", retryAt, "selected-scope", "RATE_LIMIT", true, httpStatus = 429),
        invocationId = "rejected-extraction",
        failureDetails = buildJsonObject {
            put("remote_acceptance", "NO")
            put("request_replay_allowed", true)
        }
    )

    @Test fun shortTypedRejectionWaitsOnceInsideTheOwnedBatchAndRevalidatesAuthority() = runTest {
        val original = rejected()
        val failure = failed(flowOf(original))
        assertSame(original.providerLimit, GitHubClaimExtraction.rejectedDecision(failure))
        val recovery = GitHubClaimExtraction.RejectionRecovery()
        var validated = 0
        val waits = mutableListOf<Long>()
        assertTrue(recovery.retry(failure, { 1000 }, { validated++ }, { waits += it }))
        assertEquals(listOf(2103L), waits)
        assertEquals(2, validated)
        assertFalse(recovery.retry(failure, { 3103 }, { validated++ }, { error("No second retry") }))
        assertFalse(GitHubClaimExtraction.RejectionRecovery().retry(failed(flowOf(rejected(31_156))), { 1000 }, {}, { error("Long waits use the saved checkpoint") }))
    }

    @Test fun observedOutputOperationsAndUncertainOutcomesNeverAuthorizeRejectedBatchRecovery() = runBlocking {
        val original = rejected()
        val streams = listOf(
            flowOf(ProviderEvent.ThinkingDelta("reasoning"), original),
            flowOf(ProviderEvent.TextDelta("partial"), original),
            flowOf(original, ProviderEvent.TextDelta("late output")),
            flowOf(ProviderEvent.ToolCall("unexpected", "github_write", JsonObject(emptyMap())), original),
            flowOf(original, original.copy(failureDetails = buildJsonObject { put("remote_acceptance", "UNKNOWN") })),
            flowOf(original, original.copy(failureDetails = buildJsonObject { put("request_replay_allowed", false) })),
            flowOf(original.copy(errorCode = "403")),
            flowOf(original.copy(failureDetails = buildJsonObject { put("remote_acceptance", "ACCEPTED") })),
            flowOf(original.copy(providerLimit = null)),
            flowOf(original.copy(providerLimit = original.providerLimit!!.copy(knownNotAccepted = false)))
        )
        for (events in streams) {
            val failure = failed(events)
            assertEquals(null, GitHubClaimExtraction.rejectedDecision(failure))
            assertFalse(GitHubClaimExtraction.RejectionRecovery().retry(failure, { 1000 }, { error("Unsafe retry") }, { error("Unsafe wait") }))
        }
    }

    @Test fun authorityChangeAndCancellationAbortTheOwnedRetryBeforeAnotherInvocation() = runTest {
        val failure = failed(flowOf(rejected()))
        val changed = IllegalStateException("authority changed")
        var validations = 0
        try {
            GitHubClaimExtraction.RejectionRecovery().retry(failure, { 1000 }, {
                validations++
                if (validations == 2) throw changed
            }, {})
            throw AssertionError("Expected revalidation failure")
        } catch (actual: IllegalStateException) {
            assertSame(changed, actual)
        }
        val cancelled = CancellationException("stop")
        try {
            GitHubClaimExtraction.RejectionRecovery().retry(failure, { 1000 }, {}, { throw cancelled })
            throw AssertionError("Expected cancellation")
        } catch (actual: CancellationException) {
            assertSame(cancelled, actual)
        }
    }

    @Test fun typedThrownRejectionKeepsItsDecisionButReasoningOutputRevokesReplay() = runBlocking {
        val original = rejected().providerLimit!!
        val error = dev.chungjungsoo.gptmobile.data.network.FreeProviderException(dev.chungjungsoo.gptmobile.data.network.FreeFailureCategory.PROVIDER_RATE_LIMITED, "Rate limited", original)
        val noOutput = failed(flow { throw error })
        assertSame(original, noOutput.providerFailure?.providerLimit)
        assertSame(original, GitHubClaimExtraction.rejectedDecision(noOutput))
        val partial = failed(
            flow {
                emit(ProviderEvent.ThinkingDelta("private"))
                throw error
            }
        )
        assertEquals(false, partial.providerFailure?.providerLimit?.knownNotAccepted)
        assertEquals(null, GitHubClaimExtraction.rejectedDecision(partial))
    }

    @Test fun thrownTransportFailurePreservesCauseWithoutPublishingSensitiveMessage() = runBlocking {
        val result = failed(
            flow {
                emit(ProviderEvent.TextDelta("{\"claims\":["))
                throw IOException("connection reset at https://private.example/token=secret")
            }
        )
        assertEquals("CONNECTION_ABORTED", result.code)
        assertFalse(result.providerFailure!!.message.contains("private.example"))
        assertTrue(result.providerFailure.failureDetails.toString().contains("java.io.IOException"))
        assertFalse(result.providerFailure.failureDetails.toString().contains("token=secret"))
    }

    @Test fun failedEventIdentitySurvivesFollowupStreamException() = runBlocking {
        val original = ProviderEvent.Failed("Provider failed", errorCode = "PROVIDER_UNAVAILABLE", invocationId = "owned-attempt")
        val result = failed(
            flow {
                emit(original)
                throw IOException("connection reset")
            }
        )
        assertEquals("PROVIDER_UNAVAILABLE", result.code)
        assertSame(original, result.providerFailure)
    }

    @Test fun unexpectedProviderExceptionCannotEnterFormatRepair() = runBlocking {
        val result = failed(flow { error("Provider implementation failed") })
        assertEquals("GITHUB_EXTRACTION_FAILED", result.code)
        assertTrue(result.providerFailure!!.failureDetails.toString().contains("java.lang.IllegalStateException"))
    }

    @Test fun wholeResponseJsonFenceStillRequiresValidClaimSchema() = runBlocking {
        val fenced = "```json\n$response\n```"
        val result = collect(flowOf(ProviderEvent.TextDelta(fenced), ProviderEvent.Completed))
        assertEquals((Json.parseToJsonElement(response) as JsonObject)["claims"], result["claims"])
        val prose = failed(flowOf(ProviderEvent.TextDelta("Here is JSON:\n" + fenced), ProviderEvent.Completed))
        assertEquals("GITHUB_EXTRACTION_INVALID_RESPONSE", prose.code)
        assertEquals(JsonPrimitive("INVALID_JSON"), prose.providerFailure?.failureDetails?.get("claim_extraction_failure_kind"))
    }

    @Test fun completeMalformedJsonAndTruncatedLengthRemainDifferentFailures() = runBlocking {
        val malformed = failed(flowOf(ProviderEvent.TextDelta("private-provider-payload"), ProviderEvent.Completed))
        assertEquals("GITHUB_EXTRACTION_INVALID_RESPONSE", malformed.code)
        assertEquals(JsonPrimitive("INVALID_JSON"), malformed.providerFailure?.failureDetails?.get("claim_extraction_failure_kind"))
        assertEquals(JsonPrimitive(24), malformed.providerFailure?.failureDetails?.get("claim_extraction_response_characters"))
        assertEquals(JsonPrimitive(8), malformed.providerFailure?.failureDetails?.get("claim_extraction_max_claims"))
        assertEquals(JsonPrimitive(true), malformed.providerFailure?.failureDetails?.get("claim_extraction_completed"))
        assertEquals(JsonPrimitive("PROVIDER"), malformed.providerFailure?.failureDetails?.get("diagnostic_area"))
        assertFalse(malformed.providerFailure?.failureDetails.toString().contains("private-provider-payload"))

        val nonObject = failed(flowOf(ProviderEvent.TextDelta("[]"), ProviderEvent.Completed))
        assertEquals(JsonPrimitive("NON_OBJECT"), nonObject.providerFailure?.failureDetails?.get("claim_extraction_failure_kind"))
        val schema = failed(flowOf(ProviderEvent.TextDelta("{\"claims\":[]}"), ProviderEvent.Completed))
        assertEquals(JsonPrimitive("SCHEMA_REJECTED"), schema.providerFailure?.failureDetails?.get("claim_extraction_failure_kind"))
        assertEquals(JsonPrimitive("CLAIM_COUNT"), schema.providerFailure?.failureDetails?.get("claim_extraction_validation_stage"))

        for (reason in listOf("length", "max_tokens", "max_output_tokens", "token_limit", "output_limit")) {
            assertEquals("GITHUB_EXTRACTION_OUTPUT_LIMIT", failed(flowOf(ProviderEvent.TextDelta("{\"claims\":["), ProviderEvent.Usage(finishReason = reason), ProviderEvent.Completed)).code)
        }
        val interrupted = failed(flowOf(ProviderEvent.TextDelta(response)))
        assertEquals("INCOMPLETE_PROVIDER_STREAM", interrupted.code)
        assertFalse(requireNotNull(interrupted.providerFailure).transportComplete)
        assertEquals(JsonPrimitive(false), interrupted.providerFailure?.failureDetails?.get("request_replay_allowed"))
    }

    @Test fun oversizedStreamIsDrainedBeforeItsCompletedLimitAllowsRepair() = runBlocking {
        var terminalObserved = false
        val result = failed(
            flow {
                emit(ProviderEvent.TextDelta("x".repeat(32_769)))
                emit(ProviderEvent.TextDelta("y".repeat(40_000)))
                terminalObserved = true
                emit(ProviderEvent.Completed)
            }
        )
        assertTrue(terminalObserved)
        assertEquals("GITHUB_EXTRACTION_OUTPUT_LIMIT", result.code)
        val interrupted = failed(
            flow {
                emit(ProviderEvent.TextDelta("x".repeat(32_769)))
                throw IOException("connection reset")
            }
        )
        assertEquals("CONNECTION_ABORTED", interrupted.code)
    }

    @Test fun deadlineRetainsTheFirstRecordedFailureEvenAfterLaterCompletionFrames() = runTest {
        val attempt = GitHubClaimExtraction.Attempt()
        val original = ProviderEvent.Failed("HTTP 429", errorCode = "429", transportComplete = true, invocationId = "original-extraction")
        val result = withTimeoutOrNull(100) {
            GitHubClaimExtraction.collect(
                request,
                {
                    session(
                        flow {
                            emit(original)
                            emit(ProviderEvent.Failed("Later limit", errorCode = "OUTPUT_LIMIT", transportComplete = true))
                            emit(ProviderEvent.Completed)
                            awaitCancellation()
                        }
                    )
                },
                Dispatchers.Unconfined,
                attempt
            )
        }
        assertEquals(null, result)
        assertSame(original, attempt.failureAtDeadline())
    }

    @Test fun coroutineCancellationRemainsCancellation() = runBlocking {
        val cancelled = CancellationException("caller stopped")
        try {
            collect(flow { throw cancelled })
            throw AssertionError("Expected cancellation")
        } catch (actual: CancellationException) {
            assertSame(cancelled, actual)
        }
    }

    @Test fun forbiddenToolFrameCannotBecomeAFormatRetry() = runBlocking {
        val result = failed(flowOf(ProviderEvent.ToolCall("write", "github_write", JsonObject(emptyMap())), ProviderEvent.Completed))
        assertEquals("TOOL_PROTOCOL_INVALID_FRAME", result.code)
        assertFalse(result.repairAllowed)
        val original = ProviderEvent.Failed("Inspect the saved job", errorCode = "GATEWAY_OUTCOME_UNKNOWN", failureDetails = buildJsonObject { put("remote_acceptance", "UNKNOWN") })
        val unknown = failed(flowOf(original, ProviderEvent.ToolCall("write", "github_write", JsonObject(emptyMap()))))
        assertSame(original, unknown.providerFailure)
        assertFalse(unknown.repairAllowed)
    }
}
