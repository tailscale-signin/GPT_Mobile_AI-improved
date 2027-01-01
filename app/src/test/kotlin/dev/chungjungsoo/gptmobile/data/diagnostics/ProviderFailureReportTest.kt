package dev.chungjungsoo.gptmobile.data.diagnostics

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.github.GitHubCooldownActive
import dev.chungjungsoo.gptmobile.data.github.GitHubRateLimitManager
import dev.chungjungsoo.gptmobile.data.github.GitHubRateLimitResponseEvidence
import dev.chungjungsoo.gptmobile.data.github.GitHubRequestRejected
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.research.researchHash
import io.ktor.http.headersOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderFailureReportTest {
    @Test fun answerValidationFailuresRemainTextApplicationReceiptsThroughCapture() {
        for (code in IssueReportCodes.answerValidationCauses) {
            val failure = ProviderEvent.Failed(
                "The original draft is retained.",
                errorCode = code,
                invocationId = "answer-request",
                failureDetails = buildJsonObject {
                    put("failed_stage", "answer_review")
                    put("failure_origin", "APPLICATION")
                    put("retryable", false)
                    put("logical_continuation_allowed", false)
                }
            )
            val receipt = ProviderFailureReceipt.from(profile, "primary", failure)
            assertTrue(receipt.valid())
            assertEquals(code, receipt.errorCode)
            assertEquals(ProviderFailureStage.ANSWER_REVIEW, receipt.stage)
            assertEquals(ProviderResponseFormat.TEXT, receipt.responseFormat)
            assertEquals(FailureDomain.APPLICATION_VERIFICATION, receipt.failureDomain)
            assertEquals("answer-request", receipt.invocationId)
            assertEquals(false, receipt.requestReplayAllowed)
            assertEquals(false, receipt.logicalContinuationAllowed)
            assertNull(receipt.dispatched)
            val context = IssueReportContext.fromFields("CHAT_FAILURE", ProviderFailureReport.fields("run", failure, receipt), 1_000L)
            val capture = requireNotNull(context.diagnostics)
            assertEquals(JsonPrimitive(code), capture.values["provider_failure_code"])
            assertEquals(JsonPrimitive("APPLICATION_VERIFICATION"), capture.values["provider_failure_domain"])
            assertTrue(IssueReportCodes.ANSWER_VALIDATION_CAUSES_FEATURE in capture.requiredServiceFeatures())
        }
    }

    @Test fun quotaCaptureRetainsItsOwningOpaqueConfigurationThroughTheIncidentCapsule() {
        val original = profile.copy(uid = "quota-capture-profile", token = "fixture-old-credential", apiUrl = "https://fixture.invalid/v1")
        val event = dev.chungjungsoo.gptmobile.data.network.error.ProviderStreamFailure.event("insufficient_quota", "Private provider message", httpStatus = 200)
        val failure = ProviderEvent.Failed(event.message, errorCode = event.code, failureDetails = event.failureDetails, invocationId = "quota-capture-invocation")
        val receipt = ProviderFailureReceipt.from(original, "primary", failure)
        val captured = requireNotNull(receipt.configurationHash)
        val replacement = original.copy(token = "fixture-replacement-credential", providerConnectionUid = "replacement-connection")
        val replacementReceipt = ProviderFailureReceipt.from(replacement, "primary", failure)
        assertNotEquals(captured, replacementReceipt.configurationHash)
        assertEquals(replacementReceipt.configurationHash, ProviderFailureReceipt.from(replacement, "primary", failure).configurationHash)
        val fields = ProviderFailureReport.fields("quota-capture-run", failure, receipt)
        val capsule = IssueReportIncidentCapsule.fields(ReportFeature.CHAT, "CHAT_FAILURE", "SOURCE_PAYMENT_REQUIRED", fields)
        val diagnostics = requireNotNull(IssueReportContext.fromFields("CHAT_FAILURE", capsule, 1000).diagnostics)
        assertEquals(JsonPrimitive(captured), diagnostics.values[ProviderQuotaIncidentGrouping.CONFIGURATION_FIELD])
        assertEquals(JsonPrimitive(researchHash(original.uid)), diagnostics.values["profile_hash"])
        assertEquals(JsonPrimitive(researchHash(original.model)), diagnostics.values["model_hash"])
        assertEquals(JsonPrimitive("BUDGET"), diagnostics.values["provider_failure_kind"])
        assertEquals(JsonPrimitive(false), diagnostics.values["request_replay_allowed"])
        assertTrue(ProviderQuotaIncidentGrouping.FEATURE in diagnostics.requiredServiceFeatures())
        assertTrue(receipt.valid())
        assertFalse(receipt.copy(configurationHash = "private configuration").valid())
        val serialized = IssueReport.json.encodeToString(ProviderFailureReceipt.serializer(), receipt)
        assertFalse(serialized.contains("fixture-old-credential"))
        assertFalse(serialized.contains("fixture-replacement-credential"))
        val legacy = ProviderFailureReport.fields("legacy-run", failure, receipt.copy(configurationHash = null))
        assertFalse(legacy.containsKey(ProviderQuotaIncidentGrouping.CONFIGURATION_FIELD))
    }

    @Test fun extractionCheckpointHandoffDoesNotBecomeAnUnexplainedMissingWaitDecision() {
        val details = buildJsonObject {
            put("failed_stage", "claim_extraction")
            put("review_stage", "claim_extraction")
            put("recovery_action", "RESUME_UNFINISHED_EXTRACTION_BATCHES_AFTER_RETRY_AT")
            put("provider_wait_no_wait_reason", "CLAIM_EXTRACTION_CHECKPOINT_REQUIRED")
            put("provider_wait_decision_state", "NOT_SCHEDULED")
            put("provider_wait_scheduler_state", "NOT_SCHEDULED")
            put("provider_wait_persisted", false)
            put("http_status", 429)
            put("request_replay_allowed", false)
        }
        val failure = ProviderEvent.Failed("private provider detail", errorCode = "429", failureDetails = details)
        fun projection(value: ProviderEvent.Failed) = ProviderFailureReport.fields("run", value, ProviderFailureReceipt.from(profile, "github-review", value))
        val fields = projection(failure)
        assertEquals(JsonPrimitive("CLAIM_EXTRACTION_CHECKPOINT_REQUIRED"), fields["provider_wait_no_wait_reason"])
        assertEquals(JsonPrimitive("NOT_SCHEDULED"), fields["provider_wait_decision_state"])
        assertEquals(JsonPrimitive(false), fields["provider_wait_persisted"])
        val captured = requireNotNull(IssueReportDiagnostics.fromFields("CHAT_FAILURE", fields, 1_800_000_000_000))
        assertEquals(fields["provider_wait_no_wait_reason"], captured.values["provider_wait_no_wait_reason"])
        assertTrue(RepositoryOperationReportContract.FEATURE in captured.requiredServiceFeatures())
        assertFalse(captured.toString().contains("private"))
        for (field in listOf("failed_stage", "review_stage", "recovery_action", "provider_wait_no_wait_reason", "provider_wait_decision_state", "provider_wait_scheduler_state", "provider_wait_persisted")) {
            val unrelated = failure.copy(failureDetails = kotlinx.serialization.json.JsonObject(details - field))
            assertEquals(field, JsonPrimitive("DECISION_UNAVAILABLE"), projection(unrelated)["provider_wait_no_wait_reason"])
        }
    }

    @Test fun incompleteComparisonIsAnApplicationGuardAndCannotBorrowModelUsage() {
        val failure = dev.chungjungsoo.gptmobile.data.github.GitHubReviewComparison.blockedFailure(
            dev.chungjungsoo.gptmobile.data.github.GitHubReviewComparison.Plan(
                buildJsonObject { put("detail", "Comparison pages remain pending") },
                null
            )
        )
        val receipt = ProviderFailureReceipt.from(profile, "github-review", failure.copy(invocationId = "delivery-owner"), ProviderEvent.Usage(outputTokens = 18_634, invocationId = "delivery-owner"))
        assertEquals("GITHUB_REVIEW_COMPARISON_REQUIRED", receipt.errorCode)
        assertEquals(FailureDomain.APPLICATION_VERIFICATION, receipt.failureDomain)
        assertEquals(ProviderFailureStage.ENGINEERING_GUARD, receipt.stage)
        assertEquals(ProviderResponseFormat.TEXT, receipt.responseFormat)
        assertEquals(false, receipt.dispatched)
        assertNull(receipt.outputTokens)
        assertNull(receipt.usageInvocationId)
        assertTrue(receipt.valid())
        val report = ProviderFailureReport.fields("run", failure, receipt)
        val diagnostics = requireNotNull(IssueReportContext.fromFields("CHAT_FAILURE", report, 1000).diagnostics)
        assertEquals(JsonPrimitive("GITHUB_REVIEW_COMPARISON_REQUIRED"), diagnostics.values["provider_failure_code"])
        assertEquals(JsonPrimitive("APPLICATION_VERIFICATION"), diagnostics.values["provider_failure_domain"])
        assertNotNull(diagnostics.validated())
    }

    @Test fun failedComparisonPrerequisiteRetainsToolFailureRatherThanBlamingAProvider() {
        val failure = ProviderEvent.Failed(
            "Read rejected",
            errorCode = "HTTP_ERROR",
            failureDetails = buildJsonObject {
                put("failed_stage", "review_comparison")
                put("inference_dispatched", false)
                put("dispatched", true)
                put("http_status", 403)
            }
        )
        val receipt = ProviderFailureReceipt.from(profile, "github-review", failure)
        assertEquals("HTTP_ERROR", receipt.errorCode)
        assertEquals(FailureDomain.TOOL_EXECUTION, receipt.failureDomain)
        assertEquals(ProviderFailureStage.ENGINEERING_GUARD, receipt.stage)
        assertEquals(true, receipt.dispatched)
        assertEquals(403, receipt.httpStatus)
    }

    @Test fun publicProviderHashesKeepActualUpstreamIdentityAndCanonicalClassificationSeparate() {
        val observedHashes = mutableSetOf<String>()
        for (upstream in listOf("private-upstream-a", "private-upstream-b", "private-upstream-with-type", "401", "503")) {
            val event = dev.chungjungsoo.gptmobile.data.network.error.ProviderStreamFailure.event(
                upstream,
                "Private provider message",
                type = "server_error".takeIf { upstream.endsWith("with-type") },
                details = buildJsonObject { put("upstream_error_code_hash", "a".repeat(64)) },
                httpStatus = 200
            )
            val failure = ProviderEvent.Failed(event.message, errorCode = event.code, failureDetails = event.failureDetails)
            val fields = ProviderFailureReport.fields("run", failure, ProviderFailureReceipt.from(profile, "primary", failure))
            val expected = requireNotNull(IssueReportContext.identifierHash("provider-error-code", upstream))
            assertEquals(JsonPrimitive(expected), fields["original_error_code_hash"])
            assertEquals(JsonPrimitive(200), fields["http_status"])
            val context = IssueReportContext.fromFields("CHAT_FAILURE", fields, 1000)
            assertEquals(200, context.httpStatus)
            val diagnostics = requireNotNull(context.diagnostics)
            assertEquals(JsonPrimitive(expected), diagnostics.values["original_error_code_hash"])
            assertEquals(JsonPrimitive(event.code), diagnostics.values["provider_failure_code"])
            assertFalse(diagnostics.values.containsKey("http_status"))
            assertFalse(diagnostics.values.containsKey("upstream_error_code_hash"))
            if (upstream.startsWith("private")) {
                assertFalse(diagnostics.toString().contains(upstream))
                assertNull(diagnostics.values["upstream_error_code"])
            } else {
                assertEquals(JsonPrimitive(upstream), diagnostics.values["upstream_error_code"])
            }
            observedHashes += expected
        }
        assertEquals(5, observedHashes.size)
        val withoutUpstream = ProviderEvent.Failed("Typed provider failure", errorCode = "PROVIDER_GENERATION_FAILED")
        val fallback = ProviderFailureReport.fields("run", withoutUpstream, ProviderFailureReceipt.from(profile, "primary", withoutUpstream))
        assertEquals(JsonPrimitive(IssueReportContext.identifierHash("provider-error-code", withoutUpstream.errorCode)), fallback["original_error_code_hash"])
    }

    @Test fun semanticStreamCauseSurvivesReceiptAndPublicProjection() {
        for ((upstream, expected) in listOf("insufficient_quota" to "BILLING_UNAVAILABLE", "server_error" to "PROVIDER_UNAVAILABLE")) {
            val event = dev.chungjungsoo.gptmobile.data.network.error.ProviderStreamFailure.event(upstream, "private prompt", httpStatus = 200, streamEventType = "response.failed", providerResponseId = "resp_fixture")
            val failure = ProviderEvent.Failed(event.message, errorCode = event.code, failureDetails = event.failureDetails)
            val receipt = ProviderFailureReceipt.from(profile, "primary", failure)
            assertEquals(expected, receipt.errorCode)
            assertEquals(FailureDomain.PROVIDER, receipt.failureDomain)
            val capture = requireNotNull(IssueReportContext.fromFields("CHAT_FAILURE", ProviderFailureReport.fields("run", failure, receipt), 1000).diagnostics)
            assertEquals(JsonPrimitive(expected), capture.values["provider_failure_code"])
            assertEquals(JsonPrimitive("response.failed"), capture.values["stream_event_type"])
            assertTrue(capture.values["provider_response_id_hash"] != null)
            assertFalse(capture.toString().contains("resp_fixture"))
        }
        val admission = ProviderEvent.Failed(
            "Task contract unavailable",
            errorCode = "GITHUB_TASK_IDENTITY_CHANGED",
            failureDetails = buildJsonObject {
                put("failed_stage", "admission")
                put("dispatched", false)
            }
        )
        val receipt = ProviderFailureReceipt.from(profile, "primary", admission)
        assertEquals("GITHUB_TASK_IDENTITY_CHANGED", receipt.errorCode)
        assertEquals(ProviderFailureStage.ADMISSION, receipt.stage)
        assertEquals(FailureDomain.APPLICATION_VERIFICATION, receipt.failureDomain)
    }

    @Test fun internalVerificationFaultKeepsItsCodeDomainAndPhaseThroughProviderReporting() {
        val failure = dev.chungjungsoo.gptmobile.data.github.GitHubVerificationFault.partial(
            ClassCastException("private payload"),
            dev.chungjungsoo.gptmobile.data.github.GitHubVerificationFault.Phase.ACCEPTANCE_RENDERING,
            emptyMap(),
            null
        ).failure
        val receipt = ProviderFailureReceipt.from(profile, "github-delivery", failure)
        assertEquals("GITHUB_VERIFICATION_INTERNAL_ERROR", receipt.errorCode)
        assertEquals(FailureDomain.APPLICATION_VERIFICATION, receipt.failureDomain)
        assertEquals(ProviderFailureStage.CLAIM_VERIFICATION, receipt.stage)
        val fields = ProviderFailureReport.fields("run", failure, receipt)
        val capture = requireNotNull(IssueReportContext.fromFields("CHAT_FAILURE", fields, 1_000L).diagnostics)
        assertEquals(JsonPrimitive("GITHUB_VERIFICATION_INTERNAL_ERROR"), capture.values["provider_failure_code"])
        assertEquals(JsonPrimitive("APPLICATION_VERIFICATION"), capture.values["provider_failure_domain"])
        assertEquals(JsonPrimitive("ACCEPTANCE_RENDERING"), capture.values["verification_phase"])
        assertFalse(capture.toString().contains("private payload"))
    }

    @Test
    fun toolProtocolFrameReportOnlyRetainsAClosedParserReason() {
        val failure = dev.chungjungsoo.gptmobile.data.agent.provider.toolCall("call", "weather", "{")
            .single() as ProviderEvent.Failed
        val receipt = ProviderFailureReceipt.from(profile, "primary", failure)
        val fields = ProviderFailureReport.fields("run", failure, receipt)
        assertEquals(JsonPrimitive("MALFORMED_JSON"), fields["tool_protocol_frame_kind"])
        val diagnostic = requireNotNull(IssueReportContext.fromFields("CHAT_FAILURE", fields, 1_000L).diagnostics)
        assertEquals(JsonPrimitive("MALFORMED_JSON"), diagnostic.values["tool_protocol_frame_kind"])
        assertTrue("TOOL_PROTOCOL_FRAME_DIAGNOSTICS_V1" in diagnostic.requiredServiceFeatures())
        val unrelated = failure.copy(errorCode = "CONTEXT_CAPACITY_EXCEEDED")
        val other = ProviderFailureReport.fields("run", unrelated, ProviderFailureReceipt.from(profile, "primary", unrelated))
        assertFalse("tool_protocol_frame_kind" in other)
    }

    @Test
    fun selectedModelLoadingRetainsGatewayObservationsAtProviderAdmission() {
        val failure = ProviderEvent.Failed(
            "The selected model is loading.",
            errorCode = "SELECTED_MODEL_LOADING",
            failureDetails = buildJsonObject {
                put("failed_stage", "provider_admission")
                put("gateway_model_state", "LOADING")
                put("gateway_model_advertised", true)
                put("gateway_model_loaded", false)
            }
        )
        val fields = ProviderFailureReport.fields("run", failure, ProviderFailureReceipt.from(profile, "primary", failure))
        val capture = requireNotNull(IssueReportContext.fromFields("CHAT_FAILURE", fields, 1_000L).diagnostics)
        assertTrue(IssueReportDiagnostics.SELECTED_MODEL_ADMISSION_FEATURE in capture.requiredServiceFeatures())
        val values = capture.values
        assertEquals(JsonPrimitive("SELECTED_MODEL_LOADING"), values["provider_failure_code"])
        assertEquals(JsonPrimitive("LOADING"), values["gateway_model_state"])
        assertEquals(JsonPrimitive(true), values["gateway_model_advertised"])
        assertEquals(JsonPrimitive(false), values["gateway_model_loaded"])
    }

    private val profile = PlatformV2(uid = "private-profile", name = "Private selected profile", model = "private-model", compatibleType = ClientType.LLAMA)

    private fun profileSelectionError(registered: Boolean = true) = dev.chungjungsoo.gptmobile.data.context.GitHubProfileSelectionRejected(
        profileMatches = false,
        registeredProfilePresent = registered,
        modelMatches = false.takeIf { registered },
        requestedProfileHash = researchHash(profile.uid),
        requestedModelHash = researchHash(profile.model),
        selectedProfileHash = researchHash("PRIVATE_CONFIGURED_PROFILE"),
        registeredModelHash = researchHash("PRIVATE_REGISTERED_MODEL").takeIf { registered }
    )

    private fun assertSelectionDispatchUnavailable(context: IssueReportContext) {
        assertNull(context.dispatched)
        assertNull(context.remoteAcceptance)
        assertTrue("dispatched" in context.unavailableFields)
        assertTrue("remoteAcceptance" in context.unavailableFields)
        val report = IssueReport(
            "11111111-1111-4111-8111-111111111111", "debug", "1.0", 1, "abcdef0", "16", 36, "Fixture",
            feature = "chat", errorCode = "GITHUB_PROFILE_LOCKED", context = context
        )
        val payload = report.approvedPayload()
        val serialized = IssueReport.json.parseToJsonElement(payload).jsonObject.getValue("context").jsonObject
        assertFalse(serialized.containsKey("dispatched"))
        assertFalse(serialized.containsKey("remoteAcceptance"))
        val values = requireNotNull(context.diagnostics).values
        assertTrue(setOf("attempt_dispatch_state", "dispatch_state", "execution_dispatch_state", "dispatched", "remote_acceptance", "partial_output_preserved").none { it in values })
        assertFalse(payload.contains("PRIVATE_"))
    }

    private fun assertProfileSelectionProjection(partial: Boolean) {
        for (registered in listOf(false, true)) {
            val error = profileSelectionError(registered)
            val detail = requireNotNull(dev.chungjungsoo.gptmobile.data.network.providerExceptionDetails(error, partial))
            val evidence = requireNotNull(detail.failureDetails)
            assertEquals(false, detail.retryable)
            assertEquals(JsonPrimitive(false), evidence["retryable"])
            assertEquals(JsonPrimitive(false), evidence["request_replay_allowed"])
            val direct = IssueReportContext.fromFields("CHAT_FAILURE", evidence, 1_000L)
            assertSelectionDispatchUnavailable(direct)
            assertTrue(setOf("attempt_dispatch_state", "dispatch_state", "dispatchState", "executionState", "dispatched", "inference_dispatched", "remote_acceptance", "remoteAcceptance", "partial_output_preserved").none { it in evidence })
            assertEquals(false, direct.retryable)
            assertEquals("RETRY_AFTER_CONFIGURATION_CHANGE", direct.recoveryAction)
            val failure = ProviderEvent.Failed(detail.message.orEmpty(), errorCode = detail.code, failureDetails = evidence)
            val receipt = ProviderFailureReceipt.from(profile, "primary", failure)
            val fields = ProviderFailureReport.fields("private-run", failure, receipt)
            assertSelectionDispatchUnavailable(IssueReportContext.fromFields("CHAT_FAILURE", fields, 1_000L))
            val projected = IssueReportContext.fromFields("CHAT_FAILURE", evidence + fields, 1_000L)
            assertSelectionDispatchUnavailable(projected)
            assertEquals(false, projected.retryable)
            assertEquals("RETRY_AFTER_CONFIGURATION_CHANGE", projected.recoveryAction)
            val capture = requireNotNull(projected.diagnostics)
            assertEquals(JsonPrimitive(false), capture.values["request_replay_allowed"])
            assertEquals(ProviderFailureStage.ADMISSION, receipt.stage)
            assertEquals(FailureDomain.APPLICATION_VERIFICATION, receipt.failureDomain)
            assertNull(receipt.dispatched)
            assertEquals(dev.chungjungsoo.gptmobile.data.agent.RemoteRequestAcceptance.UNKNOWN, receipt.remoteAcceptance)
            assertEquals(false, receipt.requestReplayAllowed)
            assertEquals(JsonPrimitive(researchHash(profile.uid)), capture.values["profile_hash"])
            assertEquals(JsonPrimitive(researchHash(profile.model)), capture.values["model_hash"])
            for (key in IssueReportDiagnostics.profileSelectionFields) assertEquals(key, error.failureFields()[key], capture.values[key])
            assertTrue("PROFILE_SELECTION_EVIDENCE_V1" in capture.requiredServiceFeatures())
            val unrelated = failure.copy(errorCode = "CONTEXT_CAPACITY_EXCEEDED")
            val otherFields = ProviderFailureReport.fields("private-run", unrelated, ProviderFailureReceipt.from(profile, "primary", unrelated))
            assertTrue(IssueReportDiagnostics.profileSelectionFields.none { it in otherFields })
        }
    }

    @Test fun profileSelectionProjectionWithFreshInputKeepsDispatchUnavailable() = assertProfileSelectionProjection(false)

    @Test fun profileSelectionProjectionWithPartialInputKeepsDispatchUnavailable() = assertProfileSelectionProjection(true)

    @Test fun resumedSelectionFailureWithFreshFenceKeepsEarlierZeroOutput429Evidence() {
        val earlierFence = dev.chungjungsoo.gptmobile.data.context.PreparationReplayFence()
        earlierFence.dispatched()
        val earlier = IssueReportContext.fromFields(
            "CHAT_FAILURE",
            mapOf(
                "diagnostic_area" to "PROVIDER",
                "provider_kind" to "LLAMA",
                "failed_stage" to "provider_generation",
                "provider_failure_code" to "PROVIDER_RATE_LIMITED",
                "http_status" to 429,
                "dispatched" to earlierFence.hasAttempted,
                "remote_acceptance" to "NO",
                "output_tokens" to 0
            ),
            1_000L
        )
        val retained = IssueReport.json.encodeToString(IssueReportContext.serializer(), earlier)
        val resumedFence = dev.chungjungsoo.gptmobile.data.context.PreparationReplayFence()
        assertTrue(earlierFence.hasAttempted)
        assertFalse(resumedFence.hasAttempted)
        val detail = requireNotNull(dev.chungjungsoo.gptmobile.data.network.providerExceptionDetails(profileSelectionError(), resumedFence.hasAttempted))
        val direct = IssueReportContext.fromFields("CHAT_FAILURE", requireNotNull(detail.failureDetails), 2_000L)
        assertSelectionDispatchUnavailable(direct)
        val failure = ProviderEvent.Failed(detail.message.orEmpty(), errorCode = detail.code, failureDetails = detail.failureDetails)
        val projected = IssueReportContext.fromFields("CHAT_FAILURE", requireNotNull(detail.failureDetails) + ProviderFailureReport.fields("same-run", failure, ProviderFailureReceipt.from(profile, "primary", failure)), 2_000L)
        assertSelectionDispatchUnavailable(projected)
        assertEquals(true, earlier.dispatched)
        assertEquals("NO", earlier.remoteAcceptance)
        assertEquals(429, earlier.httpStatus)
        assertEquals(JsonPrimitive(0), requireNotNull(earlier.diagnostics).values["output_tokens"])
        assertEquals(retained, IssueReport.json.encodeToString(IssueReportContext.serializer(), earlier))
    }

    @Test fun profileSelectionReceiptDoesNotOverrideAnUncertainRemoteOutcome() {
        for (partial in listOf(false, true)) {
            val detail = requireNotNull(dev.chungjungsoo.gptmobile.data.network.providerExceptionDetails(profileSelectionError(), partial))
            val failure = ProviderEvent.Failed(
                "GATEWAY_OUTCOME_UNKNOWN: retained remote operation",
                errorCode = detail.code,
                failureDetails = detail.failureDetails
            )
            val receipt = ProviderFailureReceipt.from(profile, "primary", failure)
            assertEquals(ProviderFailureStage.GENERATION, receipt.stage)
            assertEquals(FailureDomain.UNKNOWN, receipt.failureDomain)
            assertEquals(true, receipt.dispatched)
            assertEquals(dev.chungjungsoo.gptmobile.data.agent.RemoteRequestAcceptance.UNKNOWN, receipt.remoteAcceptance)
            assertEquals(false, receipt.requestReplayAllowed)
        }
    }

    private fun cooldownError(secondary: Boolean = false, resetEpochSeconds: Long = 130L): GitHubCooldownActive {
        val manager = GitHubRateLimitManager()
        if (secondary) {
            manager.record(headersOf("X-RateLimit-Resource" to listOf("PRIVATE_UNRELATED_RESOURCE"), "X-RateLimit-Remaining" to listOf("17")), nowMillis = 90_000L)
            manager.cooldown(30L, 100_000L)
        } else {
            manager.record(headersOf("X-RateLimit-Resource" to listOf("core"), "X-RateLimit-Remaining" to listOf("0"), "X-RateLimit-Reset" to listOf(resetEpochSeconds.toString())), nowMillis = 100_000L)
        }
        val error = runCatching { manager.requireAvailable(if (secondary) "search" else "core", 110L) }.exceptionOrNull() as GitHubCooldownActive
        manager.record(headersOf("X-RateLimit-Resource" to listOf("PRIVATE_LATER_RESOURCE"), "X-RateLimit-Remaining" to listOf("9")), nowMillis = 120_000L)
        return error
    }

    private fun assertCooldownDispatchUnavailable(context: IssueReportContext, error: GitHubCooldownActive) {
        assertNull(context.dispatched)
        assertNull(context.remoteAcceptance)
        assertNull(context.httpStatus)
        assertTrue(context.unavailableFields.containsAll(listOf("dispatched", "remoteAcceptance", "httpStatus")))
        val capture = requireNotNull(context.diagnostics)
        for (key in IssueReportDiagnostics.githubCooldownFields) assertEquals(key, error.failureFields()[key], capture.values[key])
        assertTrue("GH_COOLDOWN_V1" in capture.requiredServiceFeatures())
        assertEquals(JsonPrimitive(false), capture.values["request_replay_allowed"])
        assertTrue(setOf("attempt_dispatch_state", "dispatch_state", "execution_dispatch_state", "dispatched", "remote_acceptance", "partial_output_preserved").none { it in capture.values })
        val report = IssueReport(
            "11111111-1111-4111-8111-111111111111", "debug", "1.0", 1, "abcdef0", "16", 36, "Fixture",
            feature = "chat", errorCode = "GITHUB_COOLDOWN_ACTIVE", context = context
        )
        val payload = report.approvedPayload()
        val serialized = IssueReport.json.parseToJsonElement(payload).jsonObject.getValue("context").jsonObject
        assertTrue(listOf("dispatched", "remoteAcceptance", "httpStatus").none { it in serialized })
        assertFalse(payload.contains("PRIVATE_"))
    }

    @Test fun actualCooldownProjectionRetainsCapturedEvidenceAndUnknownDispatchForBothInputs() {
        for (secondary in listOf(false, true)) {
            val error = cooldownError(secondary)
            assertEquals(20_000L, error.delayMillis)
            assertEquals(130_000L, error.retryNotBeforeMillis)
            assertEquals(if (secondary) null else 100_000L, error.observedAtMillis)
            assertEquals(if (secondary) null else 0L, error.remainingRequests)
            for (captured in listOf(error, GitHubRequestRejected(0, "PRIVATE_WRAPPER").apply { initCause(error) })) {
                for (partial in listOf(false, true)) {
                    val detail = requireNotNull(dev.chungjungsoo.gptmobile.data.network.providerExceptionDetails(captured, partial))
                    val evidence = requireNotNull(detail.failureDetails)
                    assertEquals(false, detail.retryable)
                    assertEquals(JsonPrimitive(false), evidence["retryable"])
                    assertTrue(setOf("attempt_dispatch_state", "dispatch_state", "dispatchState", "executionState", "dispatched", "inference_dispatched", "remote_acceptance", "remoteAcceptance", "partial_output_preserved", "http_status").none { it in evidence })
                    val direct = IssueReportContext.fromFields("CHAT_FAILURE", evidence, 1_000L)
                    assertCooldownDispatchUnavailable(direct, error)
                    assertEquals("repository_admission", direct.stage)
                    assertEquals(false, direct.retryable)
                    assertEquals("RETRY_AFTER_BACKOFF", direct.recoveryAction)
                    assertEquals(20_000L, direct.retryAfterMillis)
                    val failure = ProviderEvent.Failed(detail.message.orEmpty(), errorCode = detail.code, failureDetails = evidence)
                    val receipt = ProviderFailureReceipt.from(profile, "primary", failure)
                    assertEquals(ProviderFailureStage.ADMISSION, receipt.stage)
                    assertEquals(FailureDomain.APPLICATION_VERIFICATION, receipt.failureDomain)
                    assertNull(receipt.dispatched)
                    assertNull(receipt.httpStatus)
                    assertEquals(dev.chungjungsoo.gptmobile.data.agent.RemoteRequestAcceptance.UNKNOWN, receipt.remoteAcceptance)
                    assertEquals(false, receipt.requestReplayAllowed)
                    val fields = ProviderFailureReport.fields("private-run", failure, receipt)
                    val reportOnly = IssueReportContext.fromFields("CHAT_FAILURE", fields, 1_000L)
                    assertCooldownDispatchUnavailable(reportOnly, error)
                    assertEquals("repository_admission", reportOnly.stage)
                    assertEquals(false, reportOnly.retryable)
                    assertEquals("RETRY_AFTER_BACKOFF", reportOnly.recoveryAction)
                    assertEquals(20_000L, reportOnly.retryAfterMillis)
                    val projected = IssueReportContext.fromFields("CHAT_FAILURE", evidence + fields, 1_000L)
                    assertCooldownDispatchUnavailable(projected, error)
                    assertEquals(false, projected.retryable)
                    assertEquals("RETRY_AFTER_BACKOFF", projected.recoveryAction)
                    assertEquals(20_000L, projected.retryAfterMillis)
                    val unrelated = failure.copy(errorCode = "CONTEXT_CAPACITY_EXCEEDED")
                    val otherFields = ProviderFailureReport.fields("private-run", unrelated, ProviderFailureReceipt.from(profile, "primary", unrelated))
                    assertTrue(IssueReportDiagnostics.githubCooldownFields.none { it in otherFields })
                }
            }
        }
    }

    @Test fun longCooldownReportKeepsActualDelayWithoutClampingTheOlderRetryField() {
        val error = cooldownError(resetEpochSeconds = Long.MAX_VALUE)
        assertTrue(error.delayMillis > 86_400_000L)
        for (partial in listOf(false, true)) {
            val detail = requireNotNull(dev.chungjungsoo.gptmobile.data.network.providerExceptionDetails(error, partial))
            val evidence = requireNotNull(detail.failureDetails)
            assertFalse(evidence.containsKey("retry_after_ms"))
            val failure = ProviderEvent.Failed(detail.message.orEmpty(), errorCode = detail.code, failureDetails = evidence)
            val fields = evidence + ProviderFailureReport.fields("private-run", failure, ProviderFailureReceipt.from(profile, "primary", failure))
            val context = IssueReportContext.fromFields("CHAT_FAILURE", fields, 1_000L)
            assertCooldownDispatchUnavailable(context, error)
            assertNull(context.retryAfterMillis)
            assertTrue("retryAfterMillis" in context.unavailableFields)
            assertEquals(JsonPrimitive(error.delayMillis), context.diagnostics?.values?.get("github_cooldown_delay_ms"))
            assertEquals(JsonPrimitive(error.retryNotBeforeMillis), context.diagnostics?.values?.get("github_cooldown_deadline_ms"))
        }
    }

    @Test fun cooldownReceiptRequiresItsObservedStageAndPreservesUnknownOutcomePrecedence() {
        val error = cooldownError()
        for (partial in listOf(false, true)) {
            val detail = requireNotNull(dev.chungjungsoo.gptmobile.data.network.providerExceptionDetails(error, partial))
            val failure = ProviderEvent.Failed("GATEWAY_OUTCOME_UNKNOWN: retained remote operation", errorCode = detail.code, failureDetails = detail.failureDetails)
            val receipt = ProviderFailureReceipt.from(profile, "primary", failure)
            assertEquals(ProviderFailureStage.GENERATION, receipt.stage)
            assertEquals(FailureDomain.UNKNOWN, receipt.failureDomain)
            assertEquals(true, receipt.dispatched)
            assertEquals(dev.chungjungsoo.gptmobile.data.agent.RemoteRequestAcceptance.UNKNOWN, receipt.remoteAcceptance)
            assertEquals(false, receipt.requestReplayAllowed)
            val withoutStage = failure.copy(message = detail.message.orEmpty(), failureDetails = kotlinx.serialization.json.JsonObject(requireNotNull(detail.failureDetails) - "failed_stage"))
            val unobserved = ProviderFailureReceipt.from(profile, "primary", withoutStage)
            assertEquals(ProviderFailureStage.GENERATION, unobserved.stage)
            assertEquals(FailureDomain.UNKNOWN, unobserved.failureDomain)
            assertNull(unobserved.dispatched)
        }
    }

    private fun rateResponseError(code: String, measured: Boolean): GitHubRequestRejected {
        val primary = code == "GITHUB_PRIMARY_RATE_LIMITED"
        val status = if (primary) 403 else 429
        val headers = when {
            !measured -> headersOf()
            primary -> headersOf("X-RateLimit-Resource" to listOf("core"), "X-RateLimit-Remaining" to listOf("0"), "X-RateLimit-Reset" to listOf("130"))
            else -> headersOf("X-RateLimit-Resource" to listOf("search"), "X-RateLimit-Remaining" to listOf("7"), "Retry-After" to listOf("20"))
        }
        return GitHubRequestRejected(status, "PRIVATE_HTTP_BODY_AND_TOKEN", requireNotNull(GitHubRateLimitResponseEvidence.fromResponse(status, code, headers, 100_000L)))
    }

    @Test fun actualGitHubRateResponseProjectionRetainsItsOwnHttpAndOptionalCooldownEvidence() {
        for (code in listOf("GITHUB_PRIMARY_RATE_LIMITED", "GITHUB_SECONDARY_RATE_LIMITED")) {
            for (measured in listOf(false, true)) {
                val error = rateResponseError(code, measured)
                for (partial in listOf(false, true)) {
                    val detail = requireNotNull(dev.chungjungsoo.gptmobile.data.network.providerExceptionDetails(error, partial, nowMillis = 999_000L))
                    val evidence = requireNotNull(detail.failureDetails)
                    assertEquals(code, detail.code)
                    assertEquals(false, detail.retryable)
                    assertTrue(setOf("attempt_dispatch_state", "dispatch_state", "dispatchState", "executionState", "dispatched", "inference_dispatched", "remote_acceptance", "remoteAcceptance", "partial_output_preserved").none { it in evidence })
                    val failure = ProviderEvent.Failed(detail.message.orEmpty(), errorCode = detail.code, failureDetails = evidence)
                    val receipt = ProviderFailureReceipt.from(profile, "primary", failure)
                    assertEquals("LLAMA", receipt.provider)
                    assertEquals(ProviderFailureStage.GENERATION, receipt.stage)
                    assertEquals(FailureDomain.TOOL_EXECUTION, receipt.failureDomain)
                    assertEquals("tool_execution", receipt.causeStage)
                    assertEquals(error.status, receipt.httpStatus)
                    assertNull(receipt.dispatched)
                    assertEquals(dev.chungjungsoo.gptmobile.data.agent.RemoteRequestAcceptance.UNKNOWN, receipt.remoteAcceptance)
                    assertEquals(false, receipt.requestReplayAllowed)
                    val fields = ProviderFailureReport.fields("private-run", failure, receipt)
                    for (projected in listOf(evidence, fields, evidence + fields)) {
                        val context = IssueReportContext.fromFields("CHAT_FAILURE", projected + mapOf("provider_kind" to "LLAMA"), 1_000L)
                        val capture = requireNotNull(context.diagnostics)
                        assertEquals("LLAMA", context.provider)
                        assertEquals("tool_execution", context.stage)
                        assertEquals(error.status, context.httpStatus)
                        assertNull(context.dispatched)
                        assertNull(context.remoteAcceptance)
                        assertTrue(context.unavailableFields.containsAll(listOf("dispatched", "remoteAcceptance")))
                        assertEquals(false, context.retryable)
                        assertEquals("RETRY_AFTER_BACKOFF", context.recoveryAction)
                        assertEquals(
                            if (!measured) {
                                null
                            } else if (code == "GITHUB_PRIMARY_RATE_LIMITED") {
                                30_000L
                            } else {
                                20_000L
                            },
                            context.retryAfterMillis
                        )
                        assertEquals(JsonPrimitive(code), capture.values["provider_failure_code"])
                        assertEquals(JsonPrimitive("TOOL_EXECUTION"), capture.values["provider_failure_domain"])
                        assertEquals(JsonPrimitive(false), capture.values["request_replay_allowed"])
                        for (key in IssueReportDiagnostics.githubCooldownFields) assertEquals(key, error.evidence?.get(key), capture.values[key])
                        assertEquals(JsonPrimitive(100_000L), capture.values["github_cooldown_observed_at_ms"])
                        assertTrue("GH_COOLDOWN_V1" in capture.requiredServiceFeatures())
                        val report = IssueReport(
                            "11111111-1111-4111-8111-111111111111", "debug", "1.0", 1, "abcdef0", "16", 36, "Fixture",
                            feature = "chat", errorCode = code, context = context
                        )
                        val payload = report.approvedPayload()
                        val serialized = IssueReport.json.parseToJsonElement(payload).jsonObject.getValue("context").jsonObject
                        assertFalse(serialized.containsKey("dispatched"))
                        assertFalse(serialized.containsKey("remoteAcceptance"))
                        assertFalse(payload.contains("PRIVATE_"))
                    }
                }
            }
        }
    }

    @Test fun githubRateReceiptDoesNotOverrideUnknownOutcomeOrInferToolDomainFromCodeAlone() {
        for (code in listOf("GITHUB_PRIMARY_RATE_LIMITED", "GITHUB_SECONDARY_RATE_LIMITED")) {
            val error = rateResponseError(code, measured = true)
            val detail = requireNotNull(dev.chungjungsoo.gptmobile.data.network.providerExceptionDetails(error, false))
            val failure = ProviderEvent.Failed("GATEWAY_OUTCOME_UNKNOWN: retained remote operation", errorCode = detail.code, failureDetails = detail.failureDetails)
            val uncertain = ProviderFailureReceipt.from(profile, "primary", failure)
            assertEquals(ProviderFailureStage.GENERATION, uncertain.stage)
            assertFalse(uncertain.failureDomain == FailureDomain.TOOL_EXECUTION)
            assertEquals(true, uncertain.dispatched)
            assertEquals(dev.chungjungsoo.gptmobile.data.agent.RemoteRequestAcceptance.UNKNOWN, uncertain.remoteAcceptance)
            assertEquals(false, uncertain.requestReplayAllowed)
            for (missing in listOf("failed_stage", "http_status")) {
                val incomplete = failure.copy(message = detail.message.orEmpty(), failureDetails = kotlinx.serialization.json.JsonObject(requireNotNull(detail.failureDetails) - missing))
                assertFalse(ProviderFailureReceipt.from(profile, "primary", incomplete).failureDomain == FailureDomain.TOOL_EXECUTION)
            }
        }
    }

    @Test fun gatewayConflictReportIdentifiesTheBlockingHandoffWithoutClaimingLocalOwnership() {
        val details = requireNotNull(
            dev.chungjungsoo.gptmobile.data.network.structuredProviderFailure(
                """{"error":{"code":"conversation_conflict","failed_stage":"conversation_admission","dispatched":false,"active_job_kind":"generation","active_job_state":"WAITING_FOR_CLIENT_TOOL","conversation_id":"private-conversation","conversation_revision":7,"pending_client_tool_count":2}}""",
                409
            )
        )
        val failure = ProviderEvent.Failed("private prompt", errorCode = "CONVERSATION_CONFLICT", failureDetails = details)
        val receipt = ProviderFailureReceipt.from(profile, "primary", failure)
        val fields = ProviderFailureReport.fields("run", failure, receipt)
        val capture = requireNotNull(IssueReportDiagnostics.fromFields("CHAT_FAILURE", fields, 1000))
        assertEquals(ProviderFailureStage.ADMISSION, receipt.stage)
        assertEquals(JsonPrimitive("CONVERSATION_CONFLICT"), capture.values["provider_failure_code"])
        assertEquals(JsonPrimitive("generation"), capture.values["conflict_active_job_kind"])
        assertEquals(JsonPrimitive(7), capture.values["conflict_conversation_revision"])
        assertEquals(JsonPrimitive(2), capture.values["conflict_pending_tool_count"])
        assertEquals(JsonPrimitive(IssueReportContext.identifierHash("conversation", "private-conversation")), capture.values["conflict_conversation_hash"])
        assertTrue("SESSION_RECOVERY_DIAGNOSTICS_V1" in capture.requiredServiceFeatures())
        assertTrue("CONVERSATION_CONFLICT_EVIDENCE_V1" in capture.requiredServiceFeatures())
        assertEquals(JsonPrimitive("UNREPORTED"), capture.values["conflict_active_job_provenance"])
        assertEquals(JsonPrimitive("NOT_REPORTED"), capture.values["conflict_pending_tool_state"])
        assertEquals(JsonPrimitive("ACTIVE_JOB_NOT_REPORTED"), capture.values["conflict_stream_job_relation"])
        assertFalse(capture.toString().contains("private"))
    }

    @Test fun conflictJobRelationUsesOnlyVerifiedStreamMetadataAndKeepsPendingIdentityHashed() {
        val failure = ProviderEvent.Failed(
            "private prompt",
            errorCode = "CONVERSATION_CONFLICT",
            failureDetails = buildJsonObject {
                put("active_job_id", "private-active-job")
                put("active_job_provenance", "CONVERSATION_ACTIVE_JOB")
                put("pending_client_tool_state", "IDENTIFIED")
                put("pending_client_tool_count", 2)
                put("pending_client_tool_ids_hash", "a".repeat(64))
                put("client_tool_handoff_sequence", 3)
            }
        )
        val receipt = ProviderFailureReceipt.from(profile, "primary", failure)
        for ((metadata, relation) in listOf(
            null to "NO_VERIFIED_STREAM_JOB",
            dev.chungjungsoo.gptmobile.data.network.gateway.GatewayResponseMetadata(jobId = "private-active-job") to "NO_VERIFIED_STREAM_JOB",
            dev.chungjungsoo.gptmobile.data.network.gateway.GatewayResponseMetadata(jobId = "private-active-job", transportVerified = true) to "MATCHES_VERIFIED_STREAM_JOB",
            dev.chungjungsoo.gptmobile.data.network.gateway.GatewayResponseMetadata(jobId = "private-other-job", transportVerified = true) to "DIFFERS_VERIFIED_STREAM_JOB"
        )) {
            val fields = ProviderFailureReport.fields("run", failure, receipt, metadata = metadata)
            val capture = requireNotNull(IssueReportDiagnostics.fromFields("CHAT_FAILURE", fields, 1000))
            assertEquals(JsonPrimitive(relation), capture.values["conflict_stream_job_relation"])
            assertEquals(JsonPrimitive("a".repeat(64)), capture.values["conflict_pending_tool_ids_hash"])
            assertEquals(JsonPrimitive(3), capture.values["conflict_handoff_sequence"])
            assertEquals(JsonPrimitive("IDENTIFIED"), capture.values["conflict_pending_tool_state"])
            assertEquals(JsonPrimitive("CONVERSATION_ACTIVE_JOB"), capture.values["conflict_active_job_provenance"])
            assertFalse(capture.toString().contains("private"))
        }
    }

    @Test fun capacityComponentAndProvenanceEvidenceSurvivesTheFailureProjection() {
        val evidence = buildJsonObject {
            put("admission_system_tokens", 2000)
            put("admission_history_tokens", 2500)
            put("admission_current_request_tokens", 500)
            put("admission_tool_result_tokens", 400)
            put("admission_response_schema_tokens", 100)
            put("admission_envelope_tokens", 547)
            put("admission_route_context_tokens", 5632)
            put("admission_configured_context_tokens", 8192)
            put("admission_catalog_context_tokens", 32768)
            put("admission_input_ceiling_tokens", 5632)
            put("admission_output_ceiling_tokens", 4096)
            put("admission_capacity_age_ms", 1000)
            put("admission_capacity_provenance", "VERIFIED_ROUTE")
        }
        val failure = ProviderEvent.Failed("private prompt", errorCode = "CONTEXT_CAPACITY_EXCEEDED", failureDetails = evidence)
        val receipt = ProviderFailureReceipt.from(profile, "primary", failure)
        val fields = ProviderFailureReport.fields("run", failure, receipt, configured = ProviderEvent.RequestConfigured(configuredProfileOutputTokens = 0))
        val capture = requireNotNull(IssueReportDiagnostics.fromFields("CHAT_FAILURE", fields, 1000))
        evidence.forEach { (key, value) -> assertEquals(key, value, capture.values[key]) }
        assertEquals(JsonPrimitive(0), capture.values["configured_output_limit"])
        assertFalse("effective_output_limit" in capture.values)
        assertTrue("CAPACITY_ADMISSION_EVIDENCE_V1" in capture.requiredServiceFeatures())
        assertTrue(capture.isValid())
        assertFalse(capture.toString().contains("private"))
    }

    @Test fun upstream429ReportsHeaderOrBackoffAndCountWithoutInferringScheduledRecovery() {
        for ((source, expected) in listOf("RETRY_AFTER" to "PROVIDER_HEADER", "APP_BACKOFF" to "LOCAL_BACKOFF", "untrusted" to null)) {
            val failure = ProviderEvent.Failed(
                "rate limited",
                errorCode = "PROVIDER_RATE_LIMITED",
                failureDetails = buildJsonObject {
                    put("retry_source", source)
                    put("consecutive_rejections", 2)
                }
            )
            val fields = ProviderFailureReport.fields("run", failure, ProviderFailureReceipt.from(profile, "primary", failure))
            assertEquals(expected?.let(::JsonPrimitive), fields["retry_delay_source"])
            assertEquals(JsonPrimitive(2), fields["provider_consecutive_rejections"])
            assertNull(fields["recovery_observation"])
        }
    }

    @Test fun cooldownReportDistinguishesWaitEligibilityFromCheckpointAvailability() {
        val limit = dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision(
            provider = "LLAMA",
            profileUid = profile.uid,
            model = profile.model,
            retryAt = 2_000L,
            scope = "model",
            category = "rate_limit",
            knownNotAccepted = true,
            consecutiveRejections = 3
        )
        val failure = ProviderEvent.Failed("private", errorCode = "PROVIDER_RATE_LIMITED", providerLimit = limit)
        val receipt = ProviderFailureReceipt.from(profile, "primary", failure, null)
        val fields = ProviderFailureReport.fields("run", failure, receipt)
        assertEquals(JsonPrimitive(true), fields["provider_wait_eligible"])
        assertEquals(JsonPrimitive(false), fields["provider_checkpoint_present"])
        assertEquals(JsonPrimitive(3), fields["provider_consecutive_rejections"])
        val foreign = ProviderFailureReport.fields("run", failure.copy(providerLimit = limit.copy(profileUid = "other")), receipt)
        assertNull(foreign["provider_wait_eligible"])
        assertEquals(JsonPrimitive("ROUTE_MISMATCH"), foreign["provider_wait_no_wait_reason"])
    }

    @Test fun everyRateLimitReportExplainsMissingOrUnsafeWaitDecisionsIncludingStreamed429() {
        for (httpStatus in listOf(200, 429)) {
            val failure = ProviderEvent.Failed(
                "Provider request limit reached.",
                errorCode = "429",
                failureDetails = buildJsonObject {
                    put("http_status", httpStatus)
                    put("provider_failure_kind", "RATE_LIMIT")
                    put("provider_semantic_status", 429)
                    put("failed_stage", "response_stream")
                }
            )
            val missing = ProviderFailureReport.fields("run", failure, ProviderFailureReceipt.from(profile, "primary", failure))
            assertEquals(JsonPrimitive(httpStatus), missing["http_status"])
            assertEquals(JsonPrimitive(429), missing["provider_semantic_status"])
            assertEquals(JsonPrimitive("INELIGIBLE"), missing["provider_wait_decision_state"])
            assertEquals(JsonPrimitive("DECISION_UNAVAILABLE"), missing["provider_wait_no_wait_reason"])
            assertNull(missing["provider_wait_persisted"])
            val decision = dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision("LLAMA", profile.uid, profile.model, 2_000, "quota", "PROVIDER_RATE_LIMITED", false)
            val rejected = failure.copy(providerLimit = decision)
            val unsafe = ProviderFailureReport.fields("run", rejected, ProviderFailureReceipt.from(profile, "primary", rejected))
            assertEquals(JsonPrimitive("REJECTION_NOT_REPLAY_SAFE"), unsafe["provider_wait_no_wait_reason"])
            val eligible = rejected.copy(providerLimit = decision.copy(knownNotAccepted = true))
            val offered = ProviderFailureReport.fields("run", eligible, ProviderFailureReceipt.from(profile, "primary", eligible))
            assertEquals(JsonPrimitive("ELIGIBLE"), offered["provider_wait_decision_state"])
            assertNull(offered["provider_wait_no_wait_reason"])
            assertNull(offered["provider_wait_persisted"])
        }
    }

    @Test fun billingSemanticsOnHttp429CannotAcquireQuotaWaitEvidence() {
        val failure = ProviderEvent.Failed(
            "Provider allowance exhausted.",
            errorCode = "BILLING_UNAVAILABLE",
            failureDetails = buildJsonObject {
                put("http_status", 429)
                put("provider_failure_kind", "BUDGET")
            }
        )
        val fields = ProviderFailureReport.fields("run", failure, ProviderFailureReceipt.from(profile, "primary", failure))
        assertEquals(JsonPrimitive(429), fields["http_status"])
        assertNull(fields["provider_wait_decision_state"])
        assertNull(fields["provider_wait_no_wait_reason"])
    }

    @Test fun manualBudgetDelayKeepsItsDurationBoundThroughPublicProjection() {
        fun failure(delay: Long): ProviderEvent.Failed {
            val event = dev.chungjungsoo.gptmobile.data.network.error.ProviderStreamFailure.event(
                "402",
                "private timing canary",
                httpStatus = 402,
                metadata = buildJsonObject {
                    put("limit_source", "openrouter_in_flight_budget")
                    put("reason", "in_flight_budget_exhausted")
                },
                knownNotAccepted = true,
                retryAfterMillis = delay
            )
            return ProviderEvent.Failed(event.message, errorCode = event.code, failureDetails = event.failureDetails)
        }
        fun project(value: ProviderEvent.Failed) = ProviderFailureReport.fields("run", value, ProviderFailureReceipt.from(profile, "primary", value))
        for (delay in listOf(1L, 18_000_000L, 86_400_000L)) {
            val fields = project(failure(delay))
            val diagnostics = requireNotNull(IssueReportContext.fromFields("CHAT_FAILURE", fields, 1_000L).diagnostics)
            assertEquals(JsonPrimitive("MANUAL_AFTER_PROVIDER_DELAY"), fields["provider_budget_retry"])
            assertEquals(JsonPrimitive(delay), fields["retry_delay_ms"])
            assertEquals(JsonPrimitive("PROVIDER_HEADER"), fields["retry_delay_source"])
            assertEquals(JsonPrimitive(delay), diagnostics.values["retry_delay_ms"])
            assertEquals(JsonPrimitive("PROVIDER_HEADER"), diagnostics.values["retry_delay_source"])
            assertNotNull(diagnostics.validated())
            assertNull(fields["provider_wait_decision_state"])
            assertNull(fields["provider_wait_persisted"])
            assertFalse(diagnostics.toString().contains("private timing canary"))
        }
        val valid = failure(12_000L)
        for (invalid in listOf(JsonPrimitive(0), JsonPrimitive(-1), JsonPrimitive(86_400_001), JsonPrimitive("18000000"), JsonPrimitive(true), JsonPrimitive(1.5), JsonNull, JsonObject(emptyMap()), JsonArray(emptyList()))) {
            val fields = project(valid.copy(failureDetails = JsonObject(requireNotNull(valid.failureDetails) + ("retry_after_ms" to invalid))))
            val diagnostics = requireNotNull(IssueReportContext.fromFields("CHAT_FAILURE", fields, 1_000L).diagnostics)
            assertNull(invalid.toString(), fields["retry_delay_ms"])
            assertNull(invalid.toString(), fields["retry_delay_source"])
            assertNull(diagnostics.values["retry_delay_ms"])
            assertNull(diagnostics.values["retry_delay_source"])
            assertNotNull(diagnostics.validated())
        }
    }

    @Test fun typedTransportWaitRefusalSurvivesThePublicReportButArbitraryTextDoesNot() {
        for (reason in listOf("GATEWAY_COMMAND_PRESENT", "REMOTE_OUTCOME_UNKNOWN", "RETRY_DEADLINE_UNAVAILABLE", "private provider text")) {
            val failure = ProviderEvent.Failed(
                "Provider limit reached.",
                errorCode = "429",
                failureDetails = buildJsonObject {
                    put("http_status", 429)
                    put("provider_failure_kind", "RATE_LIMIT")
                    put("provider_wait_no_wait_reason", reason)
                }
            )
            val fields = ProviderFailureReport.fields("run", failure, ProviderFailureReceipt.from(profile, "primary", failure))
            val expected = reason.takeUnless { it == "private provider text" } ?: "DECISION_UNAVAILABLE"
            assertEquals(JsonPrimitive(expected), fields["provider_wait_no_wait_reason"])
            assertEquals(JsonPrimitive(expected), ExecutionCompletionDiagnostics.validValue("provider_wait_no_wait_reason", fields.getValue("provider_wait_no_wait_reason")))
            assertFalse(fields.toString().contains("private provider text"))
        }
    }

    @Test fun actualStreamExportsCompletionBudgetCauseCapAndOwnedUsageWithoutAnotherRequest() = runBlocking {
        val failure = ProviderEvent.Failed(
            "private provider detail",
            errorCode = "COMPLETION_REPAIR_BUDGET_EXHAUSTED",
            failureDetails = buildJsonObject {
                put("failed_stage", "provider_generation")
                put("http_status", 200)
                put("job_id", "private-job")
                put("gateway_recovery", Json.parseToJsonElement("""{"schema_version":1,"attempts":2,"completed_attempts":1,"failed_attempt":2,"attempt_receipts":[{"attempt":1,"finish_reason":"LENGTH","status":"COMPLETED","backend_response_observed":true},{"attempt":2,"output_allowance":40,"finish_reason":"LENGTH","visible_output_bytes":0,"reasoning_output_bytes":512,"terminal_error_code":"completion_repair_budget_exhausted","terminal_status_code":200,"status":"FAILED"}]}"""))
            }
        )
        val events = listOf(
            ProviderEvent.RequestConfigured(configuredProfileOutputTokens = 1024, effectiveOutputTokens = 256, serializedOutputTokens = 128),
            ProviderEvent.RequestConfigured(toolExecutionMode = dev.chungjungsoo.gptmobile.data.context.ToolExecutionMode.NONE),
            ProviderEvent.RequestConfigured(actualRuntime = "LITERT_LM", actualAccelerator = "CPU"),
            ProviderEvent.Usage(inputTokens = 30, outputTokens = 80, reasoningTokens = 70, outputSource = "gateway_reported"),
            ProviderEvent.Usage(finishReason = "length"),
            failure
        )
        val source = Session(events)
        val observed = withContext(RequestDispatchContext(emptySet(), "owned-run", "owned-invocation")) {
            withProviderFailureReceipts(source, "owned-run", profile, "primary").streamRound(emptyList(), emptyList()).toList()
        }.filterIsInstance<ProviderEvent.Failed>().single()
        val context = IssueReportContext.fromFields("CHAT_FAILURE", observed.failureDetails.orEmpty(), 1_000_000)
        val diagnostic = requireNotNull(context.diagnostics)
        val values = diagnostic.values
        assertEquals(1, source.calls)
        assertEquals(failure.errorCode, observed.errorCode)
        assertEquals(JsonPrimitive(researchHash(profile.model)), values["model_hash"])
        assertEquals(JsonPrimitive(1024), values["configured_output_limit"])
        assertEquals(JsonPrimitive(128), values["effective_output_limit"])
        assertEquals(JsonPrimitive(30), values["input_tokens"])
        assertEquals(JsonPrimitive(80), values["output_tokens"])
        assertEquals(JsonPrimitive(70), values["reasoning_tokens"])
        assertEquals(JsonPrimitive("gateway_reported"), values["usage_source"])
        assertEquals(JsonPrimitive("LENGTH"), values["finish_reason"])
        assertEquals(JsonPrimitive(2), values["backend_attempts"])
        assertEquals(JsonPrimitive(2), values["backend_failed_attempt"])
        assertEquals(JsonPrimitive(40), values["backend_output_limit"])
        assertEquals(JsonPrimitive("LAST_BACKEND_ATTEMPT"), values["output_byte_scope"])
        assertEquals(JsonPrimitive(512), values["reasoning_output_bytes"])
        assertEquals(JsonPrimitive(IssueReportContext.identifierHash("backend-error-code", "completion_repair_budget_exhausted")), values["backend_terminal_code_hash"])
        assertEquals(JsonPrimitive(IssueReportContext.identifierHash("invocation", "owned-invocation")), values["invocation_id_hash"])
        assertFalse(Json.encodeToString(IssueReportDiagnostics.serializer(), diagnostic).contains("private"))
        assertTrue(diagnostic.isValid())
    }

    @Test fun observedOutputBoundariesAndToolProposalsStayContentFree() {
        val configuration = ProviderEvent.RequestConfigured(
            configuredProfileOutputTokens = 32_768,
            requestedOutputTokens = 256,
            effectiveOutputTokens = 256,
            serializedOutputTokens = 256,
            reasoningControlReceipt = dev.chungjungsoo.gptmobile.data.network.ReasoningControlReceipt(true, "private", true, "private")
        )
        val proposal = ProviderEvent.ToolCall(
            "private",
            "github_read__private",
            buildJsonObject {
                put("action", "ranges")
                put("path", "private.kt")
            }
        )
        val operation = ProviderInvocationEvidence.operationHash(proposal)
        val details = buildJsonObject {
            put("provider_tool_rejection", "TOOL_USE_FAILED")
            put("rejected_tool_catalog_sha256", "a".repeat(64))
            put("rejected_tool_choice", "AUTO")
            put("rejected_tool_count", 14)
            put("raw", "private")
        }
        fun observe(request: ProviderEvent.RequestConfigured?, role: String = "github-recovery-read") =
            ProviderInvocationEvidence.observe(role, request, details, 0, 4412, operation)
        val boundary = observe(configuration)
        assertTrue(boundary.valid())
        assertEquals("github-recovery-read", boundary.role)
        assertEquals("REQUEST_REDUCTION", boundary.limitObservation)
        assertEquals(true, boundary.disableReasoningTransmitted)
        assertEquals(4412L, boundary.reasoningBytes)
        assertEquals("AUTO", boundary.toolChoice)
        assertEquals(14, boundary.toolCount)
        assertEquals("a".repeat(64), boundary.toolCatalogSha256)
        assertEquals(researchHash("provider.proposal.v1|github_read|ranges"), boundary.lastProposedOperationSha256)
        assertFalse(Json.encodeToString(ProviderInvocationEvidence.serializer(), boundary).contains("private"))
        assertNull(observe(null, "private").role)
        assertNull(observe(null).limitObservation)
        assertEquals("SERIALIZATION_REDUCTION", observe(configuration.copy(effectiveOutputTokens = 1024)).limitObservation)
        assertEquals("ADMISSION_REDUCTION", observe(configuration.copy(requestedOutputTokens = 2048)).limitObservation)
        assertEquals("PROVIDER_CEILING_MATCH", observe(configuration.copy(requestedOutputTokens = 2048, providerOutputCeiling = 256)).limitObservation)
        assertFalse(boundary.copy(role = "private").valid())
        assertFalse(boundary.copy(toolCatalogSha256 = "private").valid())
        assertFalse(boundary.copy(toolChoice = "private").valid())
    }

    @Test fun unrelatedUsageCannotSupplyTokensAndDeliveryCannotRelabelTheSourceProfile() = runBlocking {
        val source = Session(
            listOf(
                ProviderEvent.RequestConfigured(configuredProfileOutputTokens = 256, effectiveOutputTokens = 128),
                ProviderEvent.RequestConfigured(configuredProfileOutputTokens = 9000, effectiveOutputTokens = 8192, serializedOutputTokens = 4096, invocationId = "other-invocation"),
                ProviderEvent.RequestConfigured(toolExecutionMode = dev.chungjungsoo.gptmobile.data.context.ToolExecutionMode.NONE),
                ProviderEvent.Usage(outputTokens = 9876, reasoningTokens = 9000, invocationId = "other-invocation"),
                ProviderEvent.Failed("failed", errorCode = "CONNECTION_ABORTED", invocationId = "owned-invocation")
            )
        )
        val inner = withProviderFailureReceipts(source, "owned-run", profile, "primary")
        val outer = withProviderFailureReceipts(inner, "owned-run", profile.copy(uid = "other-profile", model = "other-model"), "github-delivery")
        val failure = withContext(RequestDispatchContext(emptySet(), "owned-run", "owned-invocation")) {
            outer.streamRound(emptyList(), emptyList()).toList().filterIsInstance<ProviderEvent.Failed>().single()
        }
        val fields = requireNotNull(failure.failureDetails)
        assertNull(fields["output_tokens"])
        assertNull(fields["reasoning_tokens"])
        assertEquals(JsonPrimitive(researchHash(profile.model)), fields["model_hash"])
        assertEquals(JsonPrimitive(256), fields["configured_output_limit"])
        assertEquals(JsonPrimitive(128), fields["effective_output_limit"])
        assertEquals(1, source.calls)
    }

    @Test fun localBudgetRefusalKeepsEarlierHttpAndUsageOffItsReceipt() = runBlocking {
        val timing = dev.chungjungsoo.gptmobile.data.network.ProviderResponseTiming(httpStatus = 502, serverRequestId = "previous-request")
        val local = ProviderEvent.Failed(
            "Stopped at local budget",
            errorCode = "BUDGET_RESTRICTED",
            failureDetails = buildJsonObject {
                put("provider_local_budget_block", true)
                put("failed_stage", "provider_admission")
                put("request_replay_allowed", false)
            }
        )
        val source = Session(listOf(ProviderEvent.Usage(providerResponseTiming = timing, outputTokens = 32), local))
        val events = withContext(RequestDispatchContext(emptySet(), "run", "same-invocation")) {
            withProviderFailureReceipts(source, "run", profile, "primary").streamRound(emptyList(), emptyList()).toList()
        }
        assertEquals(32, events.filterIsInstance<ProviderEvent.Usage>().single().outputTokens)
        val fields = requireNotNull(events.filterIsInstance<ProviderEvent.Failed>().single().failureDetails)
        assertEquals(JsonPrimitive("BUDGET_RESTRICTED"), fields["provider_failure_code"])
        assertEquals(JsonPrimitive("APPLICATION"), fields["failure_origin"])
        assertEquals(JsonPrimitive("ADMISSION"), fields["provider_failure_stage"])
        assertEquals(JsonPrimitive("APPLICATION_VERIFICATION"), fields["provider_failure_domain"])
        assertEquals(JsonPrimitive(false), fields["request_replay_allowed"])
        for (key in listOf("http_status", "server_request_id", "generation_id", "output_tokens")) assertNull(key, fields[key])
    }

    @Test fun successfulHttpResponseDoesNotClassifyAnUnknownLogicalFailureAsHttpError() {
        val failure = ProviderEvent.Failed("incomplete answer", failureDetails = buildJsonObject { put("http_status", 200) })
        val receipt = ProviderFailureReceipt.from(profile, "primary", failure)
        assertEquals(200, receipt.httpStatus)
        assertEquals("UNCLASSIFIED_PROVIDER_FAILURE", receipt.errorCode)
    }

    @Test fun eachRoundAndMissingOwnerKeepUnknownMeasurementsUnknown() = runBlocking {
        val source = Session(listOf(ProviderEvent.Failed("no usage", errorCode = "PROVIDER_INVOCATION_FAILED")))
        val wrapped = withProviderFailureReceipts(source, "run", profile, "primary")
        repeat(2) {
            val failure = wrapped.streamRound(emptyList(), emptyList()).toList().filterIsInstance<ProviderEvent.Failed>().single()
            val fields = requireNotNull(failure.failureDetails)
            assertNull(fields["configured_output_limit"])
            assertNull(fields["output_tokens"])
            assertNull(fields["visible_output_bytes"])
            assertNull(fields["invocation_id_hash"])
        }
        val approval = ProviderEvent.Failed("approval pending", errorCode = "WAITING_FOR_APPROVAL")
        val result = withProviderFailureReceipts(Session(listOf(approval)), "run", profile, "github-delivery")
            .streamRound(emptyList(), emptyList()).toList().single()
        assertEquals(approval, result)
    }

    @Test fun owningPreflightFailureRetainsHeaderIdentityAcceptanceAndUsageBeforeDelivery() = runBlocking {
        val timing = dev.chungjungsoo.gptmobile.data.network.ProviderResponseTiming(httpStatus = 200, serverRequestId = "request-observed", responseHeadersMs = 45)
        val source = Session(
            listOf(
                ProviderEvent.GatewayMetadataCaptured(dev.chungjungsoo.gptmobile.data.network.gateway.GatewayResponseMetadata(requestId = "request-observed", transportVerified = true)),
                ProviderEvent.Usage(providerResponseTiming = timing),
                ProviderEvent.Usage(outputTokens = 2048, outputSource = "gateway_reported", finishReason = "length"),
                ProviderEvent.Failed("No visible verdict", errorCode = "COMPLETION_REPAIR_BUDGET_EXHAUSTED", failureDetails = buildJsonObject { put("failed_stage", "provider_generation") })
            )
        )
        val failure = withContext(RequestDispatchContext(emptySet(), "run", "owned-probe")) {
            withProviderFailureReceipts(source, "run", profile, "github-review-preflight-output-retry").streamRound(emptyList(), emptyList()).toList().filterIsInstance<ProviderEvent.Failed>().single()
        }
        assertEquals("owned-probe", failure.invocationId)
        assertEquals(JsonPrimitive(true), failure.failureDetails?.get("dispatched"))
        assertEquals(JsonPrimitive("YES"), failure.failureDetails?.get("remote_acceptance"))
        assertEquals(JsonPrimitive("request-observed"), failure.failureDetails?.get("server_request_id"))
        assertEquals(JsonPrimitive(200), failure.failureDetails?.get("http_status"))
        assertEquals(JsonPrimitive(2048), failure.failureDetails?.get("output_tokens"))
        assertEquals(JsonPrimitive("REVIEW_COMPATIBILITY"), failure.failureDetails?.get("provider_failure_stage"))
        assertFalse(failure.transportComplete)
        assertNull(failure.failureDetails?.get("generation_completed"))
        val context = IssueReportContext.fromFields("CHAT_FAILURE", failure.failureDetails.orEmpty(), 1000)
        assertEquals(true, context.dispatched)
        assertEquals("YES", context.remoteAcceptance)
        assertEquals(JsonPrimitive(IssueReportContext.identifierHash("server-request", "request-observed")), context.diagnostics?.values?.get("server_request_id_hash"))
        assertFalse(context.toString().contains("request-observed"))
    }

    @Test fun foreignOrUnverifiedMetadataCannotSupplyFailureAcceptanceOrIdentity() = runBlocking {
        for (mode in listOf("foreign", "unverified", "delivery")) {
            val source = Session(
                listOf(
                    ProviderEvent.GatewayMetadataCaptured(dev.chungjungsoo.gptmobile.data.network.gateway.GatewayResponseMetadata(requestId = "unrelated-request", transportVerified = mode != "unverified")),
                    ProviderEvent.Usage(providerResponseTiming = dev.chungjungsoo.gptmobile.data.network.ProviderResponseTiming(httpStatus = 200, serverRequestId = "unrelated-request"), invocationId = "different-invocation"),
                    ProviderEvent.Failed("Failed", errorCode = "COMPLETION_REPAIR_BUDGET_EXHAUSTED", invocationId = if (mode == "foreign") "foreign-invocation" else "owned-invocation")
                )
            )
            val failure = withContext(RequestDispatchContext(emptySet(), "run", "owned-invocation")) {
                withProviderFailureReceipts(source, "run", profile, if (mode == "delivery") "github-delivery" else "primary").streamRound(emptyList(), emptyList()).toList().filterIsInstance<ProviderEvent.Failed>().single()
            }
            assertNull(failure.failureDetails?.get("server_request_id"))
            assertNull(failure.failureDetails?.get("http_status"))
            assertNull(failure.failureDetails?.get("dispatched"))
            assertNull(failure.failureDetails?.get("remote_acceptance"))
        }
    }

    @Test fun explicitUnknownOutcomeIsNotConvertedToRejectedOrCompletedByLaterHeaders() = runBlocking {
        val original = ProviderEvent.Failed(
            "Uncertain earlier attempt",
            errorCode = "GATEWAY_OUTCOME_UNKNOWN",
            failureDetails = buildJsonObject {
                put("requires_reconciliation", true)
                put("remote_acceptance", "UNKNOWN")
                put("request_replay_allowed", false)
            }
        )
        val failure = withContext(RequestDispatchContext(emptySet(), "run", "owned-invocation")) {
            withProviderFailureReceipts(Session(listOf(ProviderEvent.Usage(providerResponseTiming = dev.chungjungsoo.gptmobile.data.network.ProviderResponseTiming(httpStatus = 409)), original)), "run", profile, "primary")
                .streamRound(emptyList(), emptyList()).toList().filterIsInstance<ProviderEvent.Failed>().single()
        }
        assertEquals(JsonPrimitive("UNKNOWN"), failure.failureDetails?.get("remote_acceptance"))
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("request_replay_allowed"))
        assertNull(failure.failureDetails?.get("generation_completed"))
        assertFalse(failure.transportComplete)
    }

    @Test fun finishOnlyUsageDoesNotSuppressFailureAttachedMeasuredTokens() {
        val failure = ProviderEvent.Failed(
            "Probe exhausted",
            errorCode = "COMPLETION_REPAIR_BUDGET_EXHAUSTED",
            invocationId = "probe",
            failureDetails = buildJsonObject {
                put("gateway_recovery", Json.parseToJsonElement("""{"usage_origin":"PROVIDER_REPORTED","usage_estimated":false,"attempts":1,"attempt_usage":[{"prompt_tokens":509,"completion_tokens":2048}]}"""))
            }
        )
        val receipt = ProviderFailureReceipt.from(profile, "github-review-preflight", failure, ProviderEvent.Usage(finishReason = "length", invocationId = "probe"))
        assertEquals(2048, receipt.outputTokens)
        assertEquals("gateway_reported", receipt.outputTokenSource)
        assertEquals(ProviderFinishCategory.LENGTH, receipt.finishReason)
        assertEquals("probe", receipt.usageInvocationId)
    }

    private class Session(private val events: List<ProviderEvent>) : AgentProviderSession {
        var calls = 0
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> {
            calls++
            return events.asFlow()
        }
    }

    @Test fun pendingGatewayResultsReportSafeHandoffIdentityWithoutReplayingCalls() {
        val failure = ProviderEvent.Failed(
            "private gateway handoff details",
            errorCode = "CLIENT_TOOL_RESULTS_REQUIRED",
            failureDetails = buildJsonObject {
                put("active_job_kind", "generation")
                put("active_job_provenance", "CONVERSATION_ACTIVE_JOB")
                put("active_job_id", "private-job-123")
                put("conversation_id", "private-conversation")
                put("conversation_revision", 7)
                put("pending_client_tool_count", 2)
                put("pending_client_tool_state", "IDENTIFIED")
                put("pending_client_tool_ids_hash", "a".repeat(64))
                put("client_tool_handoff_sequence", 3)
            }
        )
        val receipt = ProviderFailureReceipt.from(profile, "primary", failure)
        assertEquals("CLIENT_TOOL_RESULTS_REQUIRED", receipt.errorCode)
        assertTrue(receipt.valid())
        val fields = ProviderFailureReport.fields("run", failure, receipt)
        val diagnostics = requireNotNull(IssueReportDiagnostics.fromFields("CHAT_FAILURE", fields, 1_800_000_000_000L))
        assertEquals(JsonPrimitive("CLIENT_TOOL_RESULTS_REQUIRED"), diagnostics.values["provider_failure_code"])
        assertEquals(JsonPrimitive(2), diagnostics.values["conflict_pending_tool_count"])
        assertEquals(JsonPrimitive(3), diagnostics.values["conflict_handoff_sequence"])
        assertEquals(JsonPrimitive("IDENTIFIED"), diagnostics.values["conflict_pending_tool_state"])
        assertEquals(JsonPrimitive("a".repeat(64)), diagnostics.values["conflict_pending_tool_ids_hash"])
        assertEquals(JsonPrimitive("NO_VERIFIED_STREAM_JOB"), diagnostics.values["conflict_stream_job_relation"])
        assertTrue("SESSION_RECOVERY_DIAGNOSTICS_V1" in diagnostics.requiredServiceFeatures())
        assertTrue("CONVERSATION_CONFLICT_EVIDENCE_V1" in diagnostics.requiredServiceFeatures())
        assertFalse(diagnostics.toString().contains("private-job"))
        assertFalse(diagnostics.toString().contains("private gateway"))
        assertTrue(diagnostics.isValid())
    }

    @Test fun capacityFailuresRemainTypedAndCarryOwningBudget() {
        for (code in listOf("CAPACITY_UNVERIFIED", "INPUT_CAPACITY_EXCEEDED", "OUTPUT_CAPACITY_EXCEEDED", "CONTEXT_CAPACITY_EXCEEDED")) {
            val failure = ProviderEvent.Failed(
                "private prompt",
                errorCode = code,
                failureDetails = buildJsonObject {
                    put("admission_prompt_tokens", 9639)
                    put("admission_safety_tokens", 2409)
                    put("admission_output_tokens", 4096)
                    put("admission_capacity_tokens", 5632)
                    put("admission_dominant_component", "tool_schemas")
                    put("admission_dominant_tokens", 4414)
                    put("admission_measurement", "UTF8_ESTIMATE")
                }
            )
            val receipt = ProviderFailureReceipt.from(profile, "primary", failure, null)
            val fields = ProviderFailureReport.fields("run", failure, receipt)
            val capture = requireNotNull(IssueReportDiagnostics.fromFields("CHAT_FAILURE", fields, 1000))
            assertEquals(code, IssueReportCodes.select(failure.errorCode, "CHAT_FAILED"))
            assertEquals(JsonPrimitive(code), capture.values["provider_failure_code"])
            assertEquals(JsonPrimitive(5632), capture.values["admission_capacity_tokens"])
            assertEquals(JsonPrimitive("tool_schemas"), capture.values["admission_dominant_component"])
            assertTrue("ADMISSION_DIAGNOSTICS_V1" in capture.requiredServiceFeatures())
            assertFalse(capture.toString().contains("private prompt"))
        }
    }
}
