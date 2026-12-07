package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubTerminalDeliveryTest {
    @Test fun fallbackExplainsExpiredAllowanceBeforeShowingItsTechnicalDetails() = runTest {
        val failure = ProviderEvent.Failed(
            "Execution limit",
            errorCode = "GITHUB_EXECUTION_LIMIT",
            failureDetails = buildJsonObject {
                put("stop_reason", "ACCEPTED_TASK_DEADLINE_REACHED")
                put("next_action", "AUTHORIZE_NEW_TIME_WINDOW")
            }
        )
        val events = flowOf(provider(failure)).withGitHubTerminalDelivery(true).toList().filterIsInstance<AgentRunEvent.Provider>().map { it.event }
        val text = events.filterIsInstance<ProviderEvent.TextDelta>().single().text
        assertTrue(text.startsWith("The task's accepted time window has expired."))
        assertTrue(text.indexOf("Extend the saved task") < text.indexOf("GITHUB_EXECUTION_LIMIT"))
        assertEquals(failure, events.last())
        assertFalse(events.any { it is ProviderEvent.Completed })
    }

    @Test fun fallbackExplainsExtractionRecoveryWithoutReenteringTheModelOrReplacingFailure() = runTest {
        val failure = ProviderEvent.Failed("Private provider detail", errorCode = "GITHUB_EXTRACTION_SCHEMA_REPAIR_EXHAUSTED")
        var requests = 0
        val events = flowOf(provider(failure)).withGitHubTerminalDelivery(true) {
            requests++
            flowOf(it)
        }.toList().filterIsInstance<AgentRunEvent.Provider>().map { it.event }
        val text = events.filterIsInstance<ProviderEvent.TextDelta>().single().text
        assertEquals(1, requests)
        assertTrue(text.contains("Correct that prerequisite before continuing the unfinished batch"))
        assertFalse(text.contains("Private provider detail"))
        assertSame(failure, events.last())
    }

    @Test fun localMemoryWaitReachesTheCoordinatorWithoutTerminalTextOrRetainedModelDispatch() = runTest {
        val failure = dev.chungjungsoo.gptmobile.data.diagnostics.JavaHeapWorkDeferred(operation = "tool_replay", requiredHeadroomBytes = 32, estimatedAllocationBytes = 16, observedHeadroomBytes = 8)
        val delivered = mutableListOf<AgentRunEvent>()
        var retainedCalls = 0
        val caught = runCatching {
            flow<AgentRunEvent> {
                emit(AgentRunEvent.ToolResultsRestored(103))
                throw failure
            }
                .withGitHubTerminalDelivery(true) {
                    retainedCalls++
                    flowOf(it)
                }.collect { delivered += it }
        }.exceptionOrNull()
        assertSame(failure, caught)
        assertEquals(0, retainedCalls)
        assertEquals(listOf(AgentRunEvent.ToolResultsRestored(103)), delivered)
    }

    private fun provider(event: ProviderEvent) = AgentRunEvent.Provider(event)

    @Test fun terminalRestoreUsesTheAuthorizedUsefulReportBeforeItsGenericFallback() = runTest {
        val failure = ProviderEvent.Failed(
            "Continuation stopped",
            errorCode = "OUTPUT_CONTINUATION_UNAVAILABLE",
            taskOutcome = "PARTIAL",
            failureDetails = buildJsonObject {
                put(
                    "original_interruption",
                    buildJsonObject {
                        put("code", "429")
                        put("http_status", 429)
                    }
                )
                put("latest_interruption", buildJsonObject { put("code", "NETWORK_TIMEOUT") })
            }
        )
        var deliveries = 0
        val events = flowOf(AgentRunEvent.ToolResultsRestored(29), provider(failure)).withGitHubTerminalDelivery(true) { retained ->
            deliveries++
            flowOf(ProviderEvent.TextDelta("Retained diagnosis: no failed run in the selected revision's complete query; historical failures are separate."), retained)
        }.toList().filterIsInstance<AgentRunEvent.Provider>().map { it.event }
        assertEquals(1, deliveries)
        assertTrue(events.filterIsInstance<ProviderEvent.TextDelta>().single().text.startsWith("Retained diagnosis:"))
        assertEquals(failure, events.last())
        assertFalse(events.filterIsInstance<ProviderEvent.TextDelta>().any { it.text.contains("stopped before a verified final result") })
    }

    @Test fun interruptedBulkRestoreKeepsItsCountAndTypedRecoveryReachesTheCoordinator() = runTest {
        val events = flowOf(AgentRunEvent.ToolResultsRestored(92), provider(ProviderEvent.Failed("Stopped", errorCode = "GITHUB_RUN_INTERRUPTED")))
            .withGitHubTerminalDelivery(true).toList().filterIsInstance<AgentRunEvent.Provider>()
        val text = events.map { it.event }.filterIsInstance<ProviderEvent.TextDelta>().single().text
        assertTrue(text.contains("92 saved tool results"))
        assertFalse(text.contains("No tool result"))
        val limited = flowOf(AgentRunEvent.ToolResultsRestored(22), provider(ProviderEvent.Failed("HTTP 429", errorCode = "429")))
            .withGitHubTerminalDelivery(true).toList().filterIsInstance<AgentRunEvent.Provider>()
        val limitText = limited.map { it.event }.filterIsInstance<ProviderEvent.TextDelta>().single().text
        assertTrue(limitText.contains("request limit") && limitText.contains("22 saved tool results"))
        val original = ProviderRecoveryFailure("PROVIDER_WAIT_CHECKPOINT_CHANGED", buildJsonObject { put("code", "429") })
        val caught = runCatching { flow<AgentRunEvent> { throw original }.withGitHubTerminalDelivery(true).collect() }.exceptionOrNull()
        assertTrue(caught === original)
    }

    @Test fun interruptedTaskPublishesObservedFactsAndItsExactRecoveryStep() = runTest {
        val call = ProviderEvent.ToolCall(
            "pr-list",
            "github_pr",
            buildJsonObject {
                put("action", "list")
                put("state", "open")
            }
        )
        val result = AgentToolResult(
            call.callId,
            ToolResultContent.Json(
                buildJsonObject {
                    put("items", JsonArray(emptyList()))
                    put("has_more", false)
                    put("page", 1)
                }
            ),
            false
        )
        val failure = ProviderEvent.Failed(
            "Saved batch needs reconciliation",
            errorCode = "OUTPUT_CONTINUATION_PENDING_TOOLS",
            failureDetails = buildJsonObject {
                put("failed_stage", "tool_reconciliation")
                put("next_action", "RECONCILE_TOOL_RECEIPTS")
            }
        )
        val events = flowOf(AgentRunEvent.ToolFinished(call, result), provider(failure)).withGitHubTerminalDelivery(true).toList()
        val text = events.filterIsInstance<AgentRunEvent.Provider>().map { it.event }.filterIsInstance<ProviderEvent.TextDelta>().single().text
        assertTrue(text.contains("Open pull requests observed: 0 (complete captured list)"))
        assertTrue(text.contains("pr-list"))
        assertTrue(text.contains("tool_reconciliation"))
        assertTrue(text.contains("RECONCILE_TOOL_RECEIPTS"))
        assertTrue(text.contains("do not establish completion"))
        assertTrue(text.contains("Status: BLOCKED"))
    }

    @Test fun successfulReadsRemainFindingsWhenTypedExecutionStopsBlocked() = runTest {
        val call = ProviderEvent.ToolCall(
            "saved-pr-list",
            "github_pr",
            buildJsonObject {
                put("action", "list")
                put("state", "open")
            }
        )
        val result = AgentToolResult(
            call.callId,
            ToolResultContent.Json(
                buildJsonObject {
                    put("items", JsonArray(emptyList()))
                    put("has_more", false)
                }
            ),
            false,
            dispatched = true
        )
        for (code in listOf("OUTPUT_CONTINUATION_NO_PROGRESS", "WORKSPACE_EVIDENCE_CONFLICT")) {
            val failure = ProviderEvent.Failed(
                "Saved execution requires review.",
                errorCode = code,
                taskOutcome = "BLOCKED",
                failureDetails = buildJsonObject { put("failed_stage", if (code == "WORKSPACE_EVIDENCE_CONFLICT") "application_persistence" else "output_continuation") }
            )
            val events = flowOf(AgentRunEvent.ToolFinished(call, result), provider(failure)).withGitHubTerminalDelivery(true).toList()
            val delivered = events.filterIsInstance<AgentRunEvent.Provider>().map { it.event }
            val text = delivered.filterIsInstance<ProviderEvent.TextDelta>().single().text
            assertTrue(text.contains("Status: BLOCKED"))
            assertFalse(text.contains("Status: PARTIAL"))
            assertTrue(text.contains("Open pull requests observed: 0"))
            assertTrue(text.contains("saved-pr-list"))
            assertTrue(text.contains(code))
            assertTrue(delivered.filterIsInstance<ProviderEvent.Failed>().single() === failure)
        }
    }

    @Test fun failureWithoutTextProducesOneVisibleIncompleteResponseAndPreservesCause() = runTest {
        val failure = ProviderEvent.Failed("Llama is offline", errorCode = "LOCAL_SERVICE_UNREACHABLE")
        val events = flowOf(provider(failure), provider(failure), provider(ProviderEvent.Completed))
            .withGitHubTerminalDelivery(true).toList().filterIsInstance<AgentRunEvent.Provider>().map { it.event }
        assertEquals(1, events.filterIsInstance<ProviderEvent.TextDelta>().size)
        assertTrue(events.filterIsInstance<ProviderEvent.TextDelta>().single().text.contains("BLOCKED"))
        assertEquals(dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.SYSTEM_ERROR, events.filterIsInstance<ProviderEvent.TextDelta>().single().lineage.origin)
        assertEquals(listOf(failure), events.filterIsInstance<ProviderEvent.Failed>())
        assertFalse(events.any { it is ProviderEvent.Completed })
    }

    @Test fun knownRateLimitRejectionPreservesAnEmptyAnswerForDurableWaitAdmission() = runTest {
        val limit = dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision("OPENROUTER", "profile", "selected", 100_000, "scope", "PROVIDER_RATE_LIMITED", true, httpStatus = 429)
        val failure = ProviderEvent.Failed("HTTP 429", providerLimit = limit, invocationId = "actual")
        val events = flowOf(provider(failure)).withGitHubTerminalDelivery(true).toList()
        assertEquals(listOf(provider(failure)), events)
    }

    @Test fun aTypedProviderWaitDoesNotInvokeTheSavedReportCallback() = runTest {
        val limit = dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision("OPENROUTER", "profile", "selected", 100_000, "scope", "PROVIDER_RATE_LIMITED", true, httpStatus = 429)
        val failure = ProviderEvent.Failed("HTTP 429", providerLimit = limit, invocationId = "actual")
        val session = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = error("A pending durable wait cannot start a model round")
            override fun retainedFailureResponse(failure: ProviderEvent.Failed): Flow<ProviderEvent> = error("A pending durable wait must not publish a retained answer")
        }.withSingleRetainedFailureResponse()
        assertEquals(listOf(failure), session.retainedFailureResponse(failure).toList())
        val events = flowOf(provider(failure)).withGitHubTerminalDelivery(true, session::retainedFailureResponse).toList()
        assertEquals(listOf(provider(failure)), events)
    }

    @Test fun retainedFindingsDoNotReplaceAnUnknownWriteOutcomeWithCompletion() = runTest {
        val failure = ProviderEvent.Failed(
            "Reconcile the dispatched operation",
            errorCode = "RECONCILIATION_REQUIRED",
            taskOutcome = "PARTIAL",
            failureDetails = buildJsonObject {
                put("unknown_outcome", true)
                put("original_interruption", buildJsonObject { put("code", "NETWORK_TIMEOUT") })
            }
        )
        val events = flowOf(provider(failure)).withGitHubTerminalDelivery(true) {
            error("Reconciliation must not reenter a provider session")
        }.toList().filterIsInstance<AgentRunEvent.Provider>().map { it.event }
        assertSame(failure, events.last())
        assertFalse(events.any { it is ProviderEvent.Completed })
        assertEquals(1, events.filterIsInstance<ProviderEvent.TextDelta>().size)
    }

    @Test fun authorityInvalidationStopsSavedReportReadsAndSuppressesEarlierSourceFindings() = runTest {
        val call = ProviderEvent.ToolCall(
            "pr-list",
            "github_pr",
            buildJsonObject {
                put("action", "list")
                put("state", "open")
            }
        )
        val result = AgentToolResult(
            call.callId,
            ToolResultContent.Json(
                buildJsonObject {
                    put("items", JsonArray(emptyList()))
                    put("has_more", false)
                    put("page", 1)
                }
            ),
            false
        )
        val failures = (ToolFailureMetadata.authorityStopCodes + setOf("AUTH_REQUIRED", "FORBIDDEN", "PERSONAL_DATA_CONSENT_REQUIRED")).map {
            ProviderEvent.Failed("Permission revoked", errorCode = it)
        } + listOf(
            ProviderEvent.Failed("DISPATCH_POLICY_CHANGED: prior permission was revoked"),
            ProviderEvent.Failed("Configuration changed", taskOutcome = "CONFIGURATION_INVALIDATED"),
            ProviderEvent.Failed("Verify the previous write", errorCode = "RECONCILIATION_REQUIRED", failureDetails = buildJsonObject { put("authority_invalidation_code", "DISPATCH_POLICY_CHANGED") })
        )
        for (failure in failures) {
            val events = flowOf(AgentRunEvent.ToolFinished(call, result), provider(failure)).withGitHubTerminalDelivery(true) {
                error("Changed authority forbids session reentry")
            }.toList().filterIsInstance<AgentRunEvent.Provider>().map { it.event }
            assertSame(failure, events.last())
            assertFalse(events.any { it is ProviderEvent.Completed })
            assertFalse(events.filterIsInstance<ProviderEvent.TextDelta>().any { it.text.contains("Open pull requests observed") })
        }
    }

    @Test fun uncertainWritesKeepObservedReadFactsWithoutReenteringTheSession() = runTest {
        val call = ProviderEvent.ToolCall("observed", "github_pr", buildJsonObject { put("action", "list") })
        val result = AgentToolResult(
            call.callId,
            ToolResultContent.Json(
                buildJsonObject {
                    put("items", JsonArray(emptyList()))
                    put("has_more", false)
                    put("page", 1)
                }
            ),
            false
        )
        val failures = (ToolResultEnvelope.unknownOutcomeCodes + setOf("OUTPUT_CONTINUATION_PENDING_TOOLS", "EXECUTION_OPERATION_UNKNOWN_OUTCOME")).map {
            ProviderEvent.Failed("Reconcile the previous operation", errorCode = it, taskOutcome = "PARTIAL")
        } + ProviderEvent.Failed("GATEWAY_OUTCOME_UNKNOWN: The dispatched operation has no result", taskOutcome = "PARTIAL") +
            listOf("requires_reconciliation", "unknown_outcome", "command_outcome_unknown", "remote_outcome_unknown").map {
                ProviderEvent.Failed("Transport stopped", errorCode = "NETWORK_TIMEOUT", taskOutcome = "PARTIAL", failureDetails = buildJsonObject { put(it, true) })
            }
        for (failure in failures) {
            val events = flowOf(AgentRunEvent.ToolFinished(call, result), provider(failure)).withGitHubTerminalDelivery(true) {
                error("An uncertain write cannot reenter a retained session")
            }.toList().filterIsInstance<AgentRunEvent.Provider>().map { it.event }
            assertSame(failure, events.last())
            assertFalse(events.any { it is ProviderEvent.Completed })
            val text = events.filterIsInstance<ProviderEvent.TextDelta>().single().text
            assertTrue(text.contains("Open pull requests observed: 0 (complete captured list)"))
            assertTrue(text.contains("do not establish completion"))
            assertTrue(text.contains("uncertain writes must not be repeated"))
        }
    }

    @Test fun terminalFallbackIsAttemptedOncePerCollectionEvenWhenTheRunnerReceivesOnlyFailure() = runTest {
        val failure = ProviderEvent.Failed(
            "Continuation stopped",
            errorCode = "OUTPUT_CONTINUATION_UNAVAILABLE",
            failureDetails = buildJsonObject {
                put(
                    "original_interruption",
                    buildJsonObject {
                        put("code", "429")
                        put("retry_at_ms", 40_000)
                    }
                )
            }
        )
        var deliveries = 0
        val session = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = error("Retained delivery cannot start a model round")
            override fun retainedFailureResponse(failure: ProviderEvent.Failed): Flow<ProviderEvent> = flow {
                deliveries++
                emit(failure)
            }
        }
        val run = flow {
            val guarded = session.withSingleRetainedFailureResponse()
            val attemptedByRunner = flow<AgentRunEvent> {
                guarded.retainedFailureResponse(failure).collect { emit(provider(it)) }
            }
            emitAll(attemptedByRunner.withGitHubTerminalDelivery(true, guarded::retainedFailureResponse))
        }
        for (collection in 1..2) {
            val events = run.toList().filterIsInstance<AgentRunEvent.Provider>().map { it.event }
            assertEquals(collection, deliveries)
            assertSame(failure, events.last())
            assertEquals(1, events.filterIsInstance<ProviderEvent.TextDelta>().size)
            assertFalse(events.any { it is ProviderEvent.Completed })
        }
    }

    @Test fun retainedSessionGuardPreservesEachFailureAndNeverReopensInvalidAuthority() = runTest {
        var deliveries = 0
        val session = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = error("Retained delivery cannot start a model round")
            override fun retainedFailureResponse(failure: ProviderEvent.Failed): Flow<ProviderEvent> = flow {
                deliveries++
                emit(ProviderEvent.TextDelta("Saved authorized findings"))
                emit(failure)
            }
        }
        val invalid = ProviderEvent.Failed("The profile changed", errorCode = "DISPATCH_POLICY_CHANGED", taskOutcome = "CONFIGURATION_INVALIDATED")
        val later = ProviderEvent.Failed("Connection unavailable", errorCode = "LOCAL_SERVICE_UNREACHABLE")
        val guarded = session.withSingleRetainedFailureResponse()
        assertSame(invalid, guarded.retainedFailureResponse(invalid).toList().single())
        assertSame(later, guarded.retainedFailureResponse(later).toList().single())
        assertEquals(0, deliveries)
        val resumed = session.withSingleRetainedFailureResponse()
        val events = resumed.retainedFailureResponse(later).toList()
        assertEquals(1, deliveries)
        assertEquals("Saved authorized findings", (events.first() as ProviderEvent.TextDelta).text)
        assertSame(later, events.last())
    }

    @Test fun rateLimitWithoutDurableWaitKeepsItsActionableCauseAndFailureMetadata() = runTest {
        val failures = listOf(
            ProviderEvent.Failed("HTTP 429: provider rate limit reached. Resume after the provider cooldown.", errorCode = "429", invocationId = "rate-limit"),
            ProviderEvent.Failed(
                "Request rejected",
                errorCode = "HTTP_ERROR",
                failureDetails = buildJsonObject {
                    put("failed_stage", "model_invocation")
                    put("http_status", 429)
                    put("retry_after_ms", 30_000)
                },
                invocationId = "typed-rate-limit"
            )
        )
        for (failure in failures) {
            val events = flowOf(provider(failure)).withGitHubTerminalDelivery(true).toList().filterIsInstance<AgentRunEvent.Provider>().map { it.event }
            val text = events.filterIsInstance<ProviderEvent.TextDelta>().single()
            assertEquals("The AI provider reached its request limit. Wait for the cooldown, then resume.", text.text)
            assertEquals(failure.invocationId, text.lineage.invocationId)
            assertEquals(dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.SYSTEM_ERROR, text.lineage.origin)
            assertFalse(text.text.contains("BLOCKED"))
            assertFalse(text.text.contains("GITHUB_RUN_INTERRUPTED"))
            assertEquals(listOf(failure), events.filterIsInstance<ProviderEvent.Failed>())
            assertFalse(events.any { it is ProviderEvent.Completed })
        }
    }

    @Test fun thrownProviderRateLimitRetainsItsStatusAndCooldown() = runTest {
        val events = flow<AgentRunEvent> { throw dev.chungjungsoo.gptmobile.data.network.ProviderHttpFailure(429, 30_000) }
            .withGitHubTerminalDelivery(true).toList().filterIsInstance<AgentRunEvent.Provider>().map { it.event }
        val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
        assertEquals("429", failure.errorCode)
        assertEquals(kotlinx.serialization.json.JsonPrimitive(429), failure.failureDetails?.get("http_status"))
        assertEquals(kotlinx.serialization.json.JsonPrimitive(30_000), failure.failureDetails?.get("retry_after_ms"))
        assertTrue(events.filterIsInstance<ProviderEvent.TextDelta>().single().text.contains("request limit"))
    }

    @Test fun rateLimitNeverReplacesOrAppendsToAnExistingPartialAnswer() = runTest {
        val text = provider(ProviderEvent.TextDelta("The inspected source uses a shared queue."))
        val failure = ProviderEvent.Failed("HTTP 429: provider rate limit reached", errorCode = "429")
        val events = flowOf(text, provider(failure), provider(ProviderEvent.Completed)).withGitHubTerminalDelivery(true).toList()
        assertEquals(listOf(text, provider(failure)), events)
    }

    @Test fun rateLimitStatusCannotReplaceAnUncertainRemoteOutcome() = runTest {
        val failure = ProviderEvent.Failed(
            "Reconcile the dispatched operation",
            errorCode = "RECONCILIATION_REQUIRED",
            failureDetails = buildJsonObject { put("http_status", 429) }
        )
        val events = flowOf(provider(failure)).withGitHubTerminalDelivery(true).toList().filterIsInstance<AgentRunEvent.Provider>().map { it.event }
        val text = events.filterIsInstance<ProviderEvent.TextDelta>().single().text
        assertTrue(text.contains("RECONCILIATION_REQUIRED"))
        assertFalse(text.contains("cooldown"))
        assertEquals(listOf(failure), events.filterIsInstance<ProviderEvent.Failed>())
    }

    @Test fun deniedToolsCannotBePresentedAsPartiallyCompletedActions() = runTest {
        val call = ProviderEvent.ToolCall("denied", "github_commit", buildJsonObject {})
        val denied = AgentToolResult(call.callId, ToolResultContent.Text("Permission denied"), true, dispatched = false)
        val events = flowOf(AgentRunEvent.ToolFinished(call, denied), provider(ProviderEvent.Failed("Stopped")))
            .withGitHubTerminalDelivery(true).toList().filterIsInstance<AgentRunEvent.Provider>().map { it.event }
        val text = events.filterIsInstance<ProviderEvent.TextDelta>().single().text
        assertTrue(text.contains("BLOCKED"))
        assertTrue(text.contains("1 tool result was recorded"))
        assertFalse(text.contains("retained"))
    }

    @Test fun aDeliveredAnswerAndItsTerminalEventAreNeverRepeated() = runTest {
        val text = provider(ProviderEvent.TextDelta("Verified source findings"))
        val events = flowOf(text, provider(ProviderEvent.Completed), text, provider(ProviderEvent.Completed))
            .withGitHubTerminalDelivery(true).toList()
        assertEquals(listOf(text, provider(ProviderEvent.Completed)), events)
    }

    @Test fun interruptedFlowDistinguishesMissingTerminalFromACaughtFailure() = runTest {
        val sources = listOf(flowOf<AgentRunEvent>(), flow<AgentRunEvent> { throw IllegalStateException("private fixture text") })
        for ((index, source) in sources.withIndex()) {
            val events = source.withGitHubTerminalDelivery(true).toList().filterIsInstance<AgentRunEvent.Provider>()
            val failure = events.map { it.event }.filterIsInstance<ProviderEvent.Failed>().single()
            assertEquals("GITHUB_RUN_INTERRUPTED", failure.errorCode)
            val details = requireNotNull(failure.failureDetails)
            if (index == 0) {
                assertEquals(kotlinx.serialization.json.JsonPrimitive("delivery"), details["failed_stage"])
                assertFalse("exception_report_type" in details)
            } else {
                assertEquals(kotlinx.serialization.json.JsonPrimitive("IllegalStateException"), details["exception_report_type"])
                assertFalse(details.toString().contains("private fixture text"))
            }
            assertFalse("dispatched" in details)
            assertFalse("http_status" in details)
        }
    }

    @Test fun upstreamExceptionKeepsObservedToolActivityWithoutInventingDispatch() = runTest {
        val call = ProviderEvent.ToolCall("private-call", "github_read__account", buildJsonObject { put("path", "private/path.kt") })
        val events = flow<AgentRunEvent> {
            emit(AgentRunEvent.ToolResultsRestored(3))
            emit(AgentRunEvent.ToolStarted(call))
            throw IllegalStateException("private exception detail")
        }.withGitHubTerminalDelivery(true).toList()
        val failed = events.filterIsInstance<AgentRunEvent.Provider>().map { it.event }.filterIsInstance<ProviderEvent.Failed>().single()
        val details = requireNotNull(failed.failureDetails)
        assertEquals(kotlinx.serialization.json.JsonPrimitive("UPSTREAM_EXCEPTION"), details["github_run_stop_observation"])
        assertEquals(kotlinx.serialization.json.JsonPrimitive("TOOL_STARTED"), details["github_run_last_observed_stage"])
        assertEquals(kotlinx.serialization.json.JsonPrimitive(1), details["github_run_tool_started_events"])
        assertEquals(kotlinx.serialization.json.JsonPrimitive(0), details["github_run_tool_finished_events"])
        assertEquals(kotlinx.serialization.json.JsonPrimitive(3), details["github_run_restored_result_count"])
        assertFalse("dispatched" in details)
        assertFalse("retryable" in details)
        assertFalse(details.toString().contains("private-call"))
        assertFalse(details.toString().contains("private/path.kt"))
        assertFalse(details.toString().contains("private exception detail"))
    }

    @Test fun emptyCompletionAndUnexpectedExceptionsCannotLeaveAnEmptyAnswer() = runTest {
        val sources = listOf(flowOf(provider(ProviderEvent.Completed)), flow<AgentRunEvent> { throw IllegalStateException("storage failed") })
        for (source in sources) {
            val events = source.withGitHubTerminalDelivery(true).toList().filterIsInstance<AgentRunEvent.Provider>().map { it.event }
            assertTrue(events.filterIsInstance<ProviderEvent.TextDelta>().single().text.isNotBlank())
            assertEquals(1, events.filterIsInstance<ProviderEvent.Failed>().size)
            assertFalse(events.any { it is ProviderEvent.Completed })
        }
    }

    @Test fun unknownGatewayOutcomeSurvivesTerminalExceptionDelivery() = runTest {
        val events = flow<AgentRunEvent> { throw java.io.IOException("wrapped failure", java.io.IOException("GATEWAY_OUTCOME_UNKNOWN: connection reset")) }
            .withGitHubTerminalDelivery(true).toList().filterIsInstance<AgentRunEvent.Provider>().map { it.event }
        assertEquals("GATEWAY_OUTCOME_UNKNOWN", events.filterIsInstance<ProviderEvent.Failed>().single().errorCode)
        assertTrue(events.filterIsInstance<ProviderEvent.TextDelta>().single().text.contains("GATEWAY_OUTCOME_UNKNOWN"))
        assertFalse(events.any { it is ProviderEvent.Completed })
    }

    @Test fun retainedReportPreparationFailureStillDeliversTheOriginalIncompleteOutcome() = runTest {
        val original = ProviderEvent.Failed("Saved comparison missing", errorCode = "GITHUB_REVIEW_COMPARISON_REQUIRED")
        val events = flowOf(AgentRunEvent.ToolResultsRestored(12), provider(original))
            .withGitHubTerminalDelivery(true) { throw IllegalStateException("private saved page content") }
            .toList().filterIsInstance<AgentRunEvent.Provider>().map { it.event }
        val text = events.filterIsInstance<ProviderEvent.TextDelta>().single().text
        assertTrue(text.contains("12 saved tool results"))
        assertTrue(text.contains("GITHUB_REVIEW_COMPARISON_REQUIRED"))
        assertFalse(text.contains("private saved page content"))
        val failed = events.filterIsInstance<ProviderEvent.Failed>().single()
        assertEquals(original.errorCode, failed.errorCode)
        assertTrue(requireNotNull(failed.failureDetails).containsKey("retained_report_failure"))
        assertFalse(failed.failureDetails.toString().contains("private saved page content"))
        assertFalse(events.any { it is ProviderEvent.Completed })
    }

    @Test fun retainedReportInterruptedAfterTextPreservesTheVisiblePassage() = runTest {
        val original = ProviderEvent.Failed("Saved task interrupted", errorCode = "GITHUB_RUN_INTERRUPTED")
        val events = flowOf(provider(original)).withGitHubTerminalDelivery(true) {
            flow {
                emit(ProviderEvent.TextDelta("Retained finding."))
                throw java.io.IOException("report read interrupted")
            }
        }.toList().filterIsInstance<AgentRunEvent.Provider>().map { it.event }
        assertEquals("Retained finding.", events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertEquals(original.errorCode, events.filterIsInstance<ProviderEvent.Failed>().single().errorCode)
        assertFalse(events.any { it is ProviderEvent.Completed })
    }

    @Test fun retainedReportCancellationAndRevokedAuthorityReachTheCoordinator() = runTest {
        val original = ProviderEvent.Failed("Saved task interrupted", errorCode = "GITHUB_RUN_INTERRUPTED")
        for (error in listOf(CancellationException("cancelled"), IllegalStateException("DISPATCH_POLICY_CHANGED: revoked"))) {
            val delivered = mutableListOf<AgentRunEvent>()
            val caught = runCatching {
                flowOf(provider(original)).withGitHubTerminalDelivery(true) { throw error }.collect { delivered += it }
            }.exceptionOrNull()
            assertSame(error, caught)
            assertTrue(delivered.isEmpty())
        }
    }

    @Test fun retainedReportDoesNotCatchDownstreamPersistenceFailure() = runTest {
        val original = ProviderEvent.Failed("Saved task interrupted", errorCode = "GITHUB_RUN_INTERRUPTED")
        val error = IllegalStateException("collector persistence failed")
        val caught = runCatching {
            flowOf(provider(original)).withGitHubTerminalDelivery(true) { flowOf(ProviderEvent.TextDelta("finding")) }.collect { throw error }
        }.exceptionOrNull()
        assertSame(error, caught)
    }

    @Test fun cancellationAndCollectorFailureRemainTransparent() = runTest {
        val cancellation = CancellationException("cancelled")
        try {
            flow<AgentRunEvent> { throw cancellation }.withGitHubTerminalDelivery(true).collect()
            error("Cancellation must escape")
        } catch (caught: CancellationException) {
            assertTrue(caught === cancellation)
        }
        val downstream = IllegalStateException("collector failed")
        try {
            flowOf(provider(ProviderEvent.TextDelta("text"))).withGitHubTerminalDelivery(true).collect { throw downstream }
            error("Collector failure must escape")
        } catch (caught: IllegalStateException) {
            assertTrue(caught === downstream)
        }
    }
}
