package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileFailureRecordTest {
    @Test fun structuredToolRejectionBlocksReplayAndDoesNotSpendAnotherBudget() {
        fun failure(reconcile: Boolean) = ProfileFailureRecord.fromProvider(
            "Provider payload failed",
            "PROVIDER_PAYLOAD_ERROR",
            buildJsonObject {
                put("provider_tool_rejection", "TOOL_USE_FAILED")
                put("request_replay_allowed", true)
                put("requires_reconciliation", reconcile)
            }
        )
        assertEquals(listOf("REFRESH_TOOL_CATALOG"), failure(false).recoveryActions)
        assertEquals(false, failure(false).requestReplayAllowed)
        assertFalse(failure(false).retryAllowed)
        assertTrue(failure(true).recoveryActions.isEmpty())
    }

    @Test fun providerRouteAndSamplerFailuresNeedAConfigurationCheckInsteadOfBlindReplay() {
        fun rejection(status: Int, extra: String) = ProfileFailureRecord.fromProvider(
            "Provider returned error",
            "PROVIDER_GENERATION_FAILED",
            kotlinx.serialization.json.Json.parseToJsonElement(
                """{"failed_stage":"model_invocation","http_status":$status,"payload_contract":"CHAT_COMPLETIONS","dispatched":true,"remote_acceptance":"NO",$extra}"""
            ) as kotlinx.serialization.json.JsonObject
        )
        val route = rejection(404, """"provider_rejection_category":"UNAVAILABLE"""")
        val sampling = rejection(400, """"provider_rejection_category":"INVALID_REQUEST","provider_parameter":"top_p"""")
        assertEquals("ROUTE_UNAVAILABLE", route.category)
        assertEquals("SAMPLING_PARAMETER_REJECTED", sampling.category)
        assertEquals(route.category, ProfileFailureRecord.classify("OpenRouter found no matching provider endpoint (HTTP 404).").category)
        for (failure in listOf(route, sampling)) {
            assertFalse(failure.retryAllowed)
            assertEquals(false, failure.requestReplayAllowed)
            assertEquals("model_invocation", failure.phase)
            assertEquals(RemoteRequestAcceptance.NO, failure.remoteAcceptance)
            assertTrue("RETRY_AFTER_CONFIGURATION_CHANGE" in failure.recoveryActions)
        }
    }

    @Test fun outputLimitsPreserveProviderReplayEvidenceWithoutAuthorizingARetry() {
        for (code in listOf("OUTPUT_LIMIT", "REASONING_BUDGET_EXHAUSTED")) {
            for (reported in listOf(null, false, true)) {
                val details = buildJsonObject {
                    put("failed_stage", "response_stream")
                    reported?.let { put("request_replay_allowed", it) }
                }
                val failure = ProfileFailureRecord.fromProvider("The response reached its output limit.", code, details)
                assertEquals(code, failure.category)
                assertEquals("response_stream", failure.phase)
                // An invented veto would also block a text-only continuation from the saved answer.
                assertEquals(reported, failure.requestReplayAllowed)
                assertFalse(failure.retryAllowed)
            }
        }
    }

    @Test fun providerReadinessFailuresRemainDistinctFromPrivacyRejections() {
        for (reason in dev.chungjungsoo.gptmobile.data.repository.ProviderReadinessFailure.entries) {
            val failure = ProfileFailureRecord.fromProvider(reason.guidance, reason.name)
            assertEquals(reason.name, failure.category)
            assertFalse(failure.retryAllowed)
        }
    }

    @Test fun answerValidationFailureSurvivesStorageWithoutGrantingRetryOrBorrowingProviderText() {
        for (code in listOf("ANSWER_REQUEST_UNSATISFIED", "ANSWER_REWRITE_UNAVAILABLE", "ANSWER_REWRITE_REQUESTED_TOOLS")) {
            val details = kotlinx.serialization.json.Json.parseToJsonElement("""{"failed_stage":"answer_review","failure_origin":"APPLICATION","retryable":false,"logical_continuation_allowed":false}""") as kotlinx.serialization.json.JsonObject
            val failure = ProfileFailureRecord.fromProvider("Review failed; quoted HTTP 429 and timeout text is not provider evidence.", code, details)
            val saved = kotlinx.serialization.json.Json.decodeFromString<ProfileFailureRecord>(kotlinx.serialization.json.Json.encodeToString(ProfileFailureRecord.serializer(), failure))
            assertEquals(code, saved.category)
            assertEquals("answer_review", saved.phase)
            assertFalse(saved.retryAllowed)
            assertEquals(false, saved.requestReplayAllowed)
            assertEquals(null, saved.retryAfterMillis)
            assertEquals(code, dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportCodes.known(code))
            val legacy = ProfileFailureRecord.classify(code)
            assertEquals(code, legacy.category)
            assertFalse(legacy.retryAllowed)
        }
    }

    @Test fun missingConversationRequiresSourceCorrectionWithoutAutomaticReplay() {
        val details = kotlinx.serialization.json.Json.parseToJsonElement("""{"failed_stage":"planning","attempt_dispatch_state":"NOT_DISPATCHED","retryable":false,"request_replay_allowed":false,"recovery_action":"RESTORE_REQUESTED_CONVERSATION"}""") as kotlinx.serialization.json.JsonObject
        val observed = ProfileFailureRecord.fromProvider("The requested conversation is absent from the prepared input.", "CONTEXT_SUBJECT_INCOMPLETE", details)
        val restored = kotlinx.serialization.json.Json.decodeFromString<ProfileFailureRecord>(kotlinx.serialization.json.Json.encodeToString(ProfileFailureRecord.serializer(), observed))
        assertEquals("CONTEXT_SUBJECT_INCOMPLETE", restored.category)
        assertEquals("planning", restored.phase)
        assertEquals(listOf("RESTORE_REQUESTED_CONVERSATION"), restored.recoveryActions)
        assertFalse(restored.retryAllowed)
        assertEquals(false, restored.requestReplayAllowed)
        assertEquals(null, restored.dispatched)
        assertFalse(ProfileFailureRecord.classify("CONTEXT_SUBJECT_INCOMPLETE").retryAllowed)
    }

    @Test fun providerPayloadRejectionIsTypedAndDoesNotAuthorizeRetry() {
        val details = kotlinx.serialization.json.Json.parseToJsonElement("""{"failed_stage":"response_stream","provider_tool_rejection":"TOOL_USE_FAILED","remote_acceptance":"YES","generation_completed":false,"retryable":true,"request_replay_allowed":false}""") as kotlinx.serialization.json.JsonObject
        val failure = ProfileFailureRecord.fromProvider("Tool use failed", "PROVIDER_PAYLOAD_ERROR", details)
        assertEquals("PROVIDER_PAYLOAD_ERROR", failure.category)
        assertEquals("response_stream", failure.phase)
        assertFalse(failure.retryAllowed)
        assertEquals(false, failure.requestReplayAllowed)
        assertFalse(ProfileFailureRecord.classify("PROVIDER_PAYLOAD_ERROR").retryAllowed)
    }

    @Test fun ownedClaimCheckpointRetainsItsRecoveryWithoutAuthorizingPrimaryReplay() {
        val details = kotlinx.serialization.json.Json.parseToJsonElement("""{"failed_stage":"claim_extraction","review_stage":"claim_extraction","http_status":429,"remote_acceptance":"NO","request_replay_allowed":true,"retry_at_ms":2103,"recovery_action":"RESUME_UNFINISHED_EXTRACTION_BATCHES_AFTER_RETRY_AT","provider_wait_no_wait_reason":"CLAIM_EXTRACTION_CHECKPOINT_REQUIRED","provider_wait_decision_state":"NOT_SCHEDULED","provider_wait_scheduler_state":"NOT_SCHEDULED","provider_wait_persisted":false,"private_data":"discard"}""") as kotlinx.serialization.json.JsonObject
        val record = ProfileFailureRecord.fromProvider("Provider rate limit", "429", details)
        val encoded = kotlinx.serialization.json.Json.encodeToString(ProfileFailureRecord.serializer(), record)
        val saved = kotlinx.serialization.json.Json.decodeFromString<ProfileFailureRecord>(encoded)
        assertEquals("RATE_LIMIT", saved.category)
        assertEquals("claim_extraction", saved.phase)
        assertFalse(saved.retryAllowed)
        assertEquals(false, saved.requestReplayAllowed)
        assertEquals(2103L, saved.retryAfterMillis)
        assertEquals(listOf("RESUME_UNFINISHED_EXTRACTION_BATCHES_AFTER_RETRY_AT"), saved.recoveryActions)
        assertTrue(ProviderWaitSchedulingResult.claimExtractionCheckpoint(saved.recoveryDetails))
        assertFalse(encoded.contains("discard"))
        val incomplete = ProfileFailureRecord.fromProvider("Provider rate limit", "429", kotlinx.serialization.json.JsonObject(details - "provider_wait_persisted"))
        assertFalse(ProviderWaitSchedulingResult.claimExtractionCheckpoint(incomplete.recoveryDetails))
    }

    @Test fun taskIdentityAdmissionPreservesTheAcceptedContractRecoveryAction() {
        for (action in listOf("RESTORE_ACCEPTED_TASK_CONTRACT", "RESTORE_ACCEPTED_TASK_CRITERIA", "AUTHORIZE_NEW_TIME_WINDOW")) {
            val details = kotlinx.serialization.json.Json.parseToJsonElement("""{"failed_stage":"admission","dispatched":false,"retryable":false,"request_replay_allowed":false,"next_action":"$action"}""") as kotlinx.serialization.json.JsonObject
            val record = ProfileFailureRecord.fromProvider("The accepted task contract is unavailable", "GITHUB_TASK_IDENTITY_CHANGED", details)
            val saved = kotlinx.serialization.json.Json.decodeFromString<ProfileFailureRecord>(kotlinx.serialization.json.Json.encodeToString(ProfileFailureRecord.serializer(), record))
            assertEquals("GITHUB_TASK_IDENTITY_CHANGED", saved.category)
            assertEquals("admission", saved.phase)
            assertFalse(saved.retryAllowed)
            assertEquals(false, saved.requestReplayAllowed)
            assertEquals(listOf(action), saved.recoveryActions)
        }
        assertFalse(ProfileFailureRecord.classify("GITHUB_TASK_IDENTITY_CHANGED").retryAllowed)
    }

    @Test fun internalVerifierFailureSurvivesSerializationWithoutBecomingMissingEvidenceOrRetryable() {
        val details = kotlinx.serialization.json.Json.parseToJsonElement("""{"failed_stage":"verification","recovery_action":"INSPECT_VERIFICATION_FAILURE","retryable":false,"request_replay_allowed":false}""") as kotlinx.serialization.json.JsonObject
        val failure = ProfileFailureRecord.fromProvider("An internal verification fault; historical HTTP 429 text is not a current rejection", "GITHUB_VERIFICATION_INTERNAL_ERROR", details)
        val restored = kotlinx.serialization.json.Json.decodeFromString<ProfileFailureRecord>(kotlinx.serialization.json.Json.encodeToString(ProfileFailureRecord.serializer(), failure))
        assertEquals("GITHUB_VERIFICATION_INTERNAL_ERROR", restored.category)
        assertEquals("verification", restored.phase)
        assertEquals(listOf("INSPECT_VERIFICATION_FAILURE"), restored.recoveryActions)
        assertTrue(restored.isTaskVerification)
        assertFalse(restored.retryAllowed)
        assertEquals(false, restored.requestReplayAllowed)
        assertEquals(null, restored.dispatched)
        assertEquals(null, restored.retryAfterMillis)
        val legacy = ProfileFailureRecord.classify("GITHUB_VERIFICATION_INTERNAL_ERROR")
        assertEquals(restored.category, legacy.category)
        assertFalse(legacy.retryAllowed)
    }

    @Test fun typedEngineeringRejectionRetainsSafeDetailsAcrossProcessSerialization() {
        val details = kotlinx.serialization.json.Json.parseToJsonElement("""{"reasonCode":"ENGINEERING_BUDGET_INVALID","invalid_fields":["execution_budget","private-field"],"failed_stage":"request_validation","http_status":409,"message":"private gateway reply"}""") as kotlinx.serialization.json.JsonObject
        val failure = ProfileFailureRecord.fromProvider("The saved request was rejected", "ENGINEERING_STATE_OR_INPUT_CHANGED", details)
        val encoded = kotlinx.serialization.json.Json.encodeToString(ProfileFailureRecord.serializer(), failure)
        val restored = kotlinx.serialization.json.Json.decodeFromString(ProfileFailureRecord.serializer(), encoded)
        assertEquals("ENGINEERING_STATE_OR_INPUT_CHANGED", restored.category)
        assertEquals("request_validation", restored.phase)
        assertEquals(kotlinx.serialization.json.JsonPrimitive("ENGINEERING_BUDGET_INVALID"), restored.engineeringRejection?.get("reasonCode"))
        assertEquals(kotlinx.serialization.json.Json.parseToJsonElement("""["execution_budget"]"""), restored.engineeringRejection?.get("invalid_fields"))
        assertFalse(restored.retryAllowed)
        assertEquals(false, restored.requestReplayAllowed)
        assertFalse(encoded.contains("private"))
        val unrelated = ProfileFailureRecord.fromProvider("A provider error", "PROVIDER_INVOCATION_FAILED", details)
        assertEquals(null, unrelated.engineeringRejection)
        val unknown = ProfileFailureRecord.fromProvider("Rejected", "ENGINEERING_STATE_OR_INPUT_CHANGED", kotlinx.serialization.json.Json.parseToJsonElement("""{"reasonCode":"PRIVATE_REASON"}""") as kotlinx.serialization.json.JsonObject)
        assertEquals(null, unknown.engineeringRejection)
    }

    @Test fun baselineInputIsAnExplicitTaskPrerequisiteAfterSerialization() {
        val details = kotlinx.serialization.json.Json.parseToJsonElement("""{"failed_stage":"review_comparison","dispatched":false,"next_action":"SELECT_REVIEW_BASELINE"}""") as kotlinx.serialization.json.JsonObject
        val failure = ProfileFailureRecord.fromProvider("Choose a baseline commit or tag", "REVIEW_INPUT_REQUIRED", details)
        val restored = kotlinx.serialization.json.Json.decodeFromString(ProfileFailureRecord.serializer(), kotlinx.serialization.json.Json.encodeToString(ProfileFailureRecord.serializer(), failure))
        assertTrue(restored.isUserInputRequired)
        assertFalse(restored.retryAllowed)
        assertEquals(false, restored.requestReplayAllowed)
        assertFalse(restored.copy(dispatched = null).isUserInputRequired)
        assertFalse(restored.copy(category = "PROVIDER_INVOCATION_FAILED").isUserInputRequired)
    }

    @Test fun durableChoicePauseRetainsItsInputStageWithoutOfferingGenericRetry() {
        val details = kotlinx.serialization.json.Json.parseToJsonElement("""{"failed_stage":"user_decision","dispatched":false,"request_replay_allowed":false,"recovery_action":"ANSWER_SAVED_CHOICE"}""") as kotlinx.serialization.json.JsonObject
        val failure = ProfileFailureRecord.fromProvider("The choice is saved", "GITHUB_CHOICE_PENDING", details)
        val restored = kotlinx.serialization.json.Json.decodeFromString(ProfileFailureRecord.serializer(), kotlinx.serialization.json.Json.encodeToString(ProfileFailureRecord.serializer(), failure))
        assertTrue(restored.isUserInputRequired)
        assertEquals("user_decision", restored.phase)
        assertFalse(restored.retryAllowed)
        assertEquals(false, restored.requestReplayAllowed)
        assertTrue(ProfileFailureRecord.reviewRetryBlock("GITHUB_CHOICE_PENDING").orEmpty().contains("saved choice"))
    }

    @Test fun typedReviewPrerequisitesKeepTheirCategoryWithoutDependingOnErrorProse() {
        val details = kotlinx.serialization.json.Json.parseToJsonElement("""{"failed_stage":"review_comparison","dispatched":false,"dispatch_state":"NOT_DISPATCHED","remote_acceptance":"NO","retryable":false,"request_replay_allowed":false,"next_action":"SELECT_REVIEW_BASELINE"}""") as kotlinx.serialization.json.JsonObject
        for (code in listOf("REVIEW_INPUT_REQUIRED", "GITHUB_REVIEW_COMPARISON_REQUIRED")) {
            for (message in listOf("", "Which commit or tag should be the review baseline?")) {
                val failure = ProfileFailureRecord.fromProvider(message, code, details)
                val restored = kotlinx.serialization.json.Json.decodeFromString<ProfileFailureRecord>(kotlinx.serialization.json.Json.encodeToString(ProfileFailureRecord.serializer(), failure))
                assertEquals("REVIEW_INPUT_REQUIRED", restored.category)
                assertEquals("review_comparison", restored.phase)
                assertEquals(false, restored.dispatched)
                assertEquals(RemoteRequestAcceptance.NO, restored.remoteAcceptance)
                assertFalse(restored.retryAllowed)
                assertEquals(false, restored.requestReplayAllowed)
                assertEquals(listOf("SELECT_REVIEW_BASELINE"), restored.recoveryActions)
            }
        }
        assertTrue(ProfileFailureRecord.reviewRetryBlock("REVIEW_INPUT_REQUIRED review_comparison")!!.contains("Baseline:"))
        assertFalse(ProfileFailureRecord.reviewRetryBlock("REVIEW_INPUT_REQUIRED")!!.contains("Baseline:"))
    }

    @Test fun typedProviderCooldownKeepsTheSameDeadlineAsTheIncidentAndLocalRejection() {
        val retryAt = 1_800_000_030_156L
        for (dispatched in listOf(true, false)) {
            val details = kotlinx.serialization.json.buildJsonObject {
                put("failed_stage", kotlinx.serialization.json.JsonPrimitive(if (dispatched) "model_invocation" else "provider_admission"))
                put("http_status", kotlinx.serialization.json.JsonPrimitive(429))
                put("dispatched", kotlinx.serialization.json.JsonPrimitive(dispatched))
                put("dispatch_state", kotlinx.serialization.json.JsonPrimitive(if (dispatched) "FAILED" else "PRECHECK_REJECTED"))
                put("remote_acceptance", kotlinx.serialization.json.JsonPrimitive("NO"))
                put("retry_after_ms", kotlinx.serialization.json.JsonPrimitive(30_156))
                put("retry_at_ms", kotlinx.serialization.json.JsonPrimitive(retryAt))
            }
            val failure = ProfileFailureRecord.fromProvider("Request unavailable", "429", details)
            assertEquals("RATE_LIMIT", failure.category)
            assertEquals(retryAt, failure.retryAfterMillis)
            assertEquals(dispatched, failure.dispatched)
            assertEquals(if (dispatched) "FAILED" else "PRECHECK_REJECTED", failure.dispatchState)
        }
    }

    @Test fun unknownModelInvocationFailureRetainsItsDomainWithoutGrantingRetryFromProse() {
        val details = kotlinx.serialization.json.Json.parseToJsonElement("""{"failed_stage":"model_invocation","retryable":true,"request_replay_allowed":true}""") as kotlinx.serialization.json.JsonObject
        val failure = ProfileFailureRecord.fromProvider("An old HTTP 503 may have been retried. No request was dispatched; retryAfterMs=2000", "PROVIDER_INVOCATION_FAILED", details)
        val restored = kotlinx.serialization.json.Json.decodeFromString<ProfileFailureRecord>(kotlinx.serialization.json.Json.encodeToString(ProfileFailureRecord.serializer(), failure))
        assertEquals("PROVIDER_INVOCATION_FAILED", restored.category)
        assertEquals("model_invocation", restored.phase)
        assertFalse(restored.retryAllowed)
        assertEquals(null, restored.dispatched)
        assertEquals(null, restored.retryAfterMillis)
        assertEquals(false, restored.requestReplayAllowed)
        assertEquals(RemoteRequestAcceptance.UNKNOWN, restored.remoteAcceptance)

        val typedDispatch = kotlinx.serialization.json.Json.parseToJsonElement("""{"failed_stage":"model_invocation","dispatched":true,"remote_acceptance":"YES"}""") as kotlinx.serialization.json.JsonObject
        val dispatched = ProfileFailureRecord.fromProvider("No request was dispatched", "PROVIDER_INVOCATION_FAILED", typedDispatch)
        assertEquals(true, dispatched.dispatched)
        assertEquals(RemoteRequestAcceptance.YES, dispatched.remoteAcceptance)
        assertFalse(dispatched.retryAllowed)

        val uncertain = ProfileFailureRecord.fromProvider("RECONCILIATION_REQUIRED: a previous operation has no receipt", "PROVIDER_INVOCATION_FAILED", details)
        assertEquals("TOOL_OUTCOME_UNKNOWN", uncertain.category)
        assertFalse(uncertain.retryAllowed)
        assertEquals(false, uncertain.requestReplayAllowed)
    }

    @Test fun githubVerificationAndReviewPhasesAndActionsSurviveSerializationWithoutRetryAuthorization() {
        for ((stage, action) in listOf("acceptance_verification" to "RESUME_UNFINISHED_WORK", "review_comparison" to "SELECT_REVIEW_BASELINE", "review_comparison" to "RESTORE_REVIEW_COMPARISON_EVIDENCE", "approval" to null)) {
            val details = kotlinx.serialization.json.buildJsonObject {
                put("failed_stage", kotlinx.serialization.json.JsonPrimitive(stage))
                action?.let { put(if (stage == "review_comparison") "next_action" else "recovery_action", kotlinx.serialization.json.JsonPrimitive(it)) }
            }
            val code = if (stage == "approval") "WAITING_FOR_APPROVAL" else "GITHUB_TASK_INCOMPLETE"
            val failure = ProfileFailureRecord.fromProvider("Unfinished task", code, details)
            val restored = kotlinx.serialization.json.Json.decodeFromString<ProfileFailureRecord>(kotlinx.serialization.json.Json.encodeToString(ProfileFailureRecord.serializer(), failure))
            assertEquals(stage, restored.phase)
            assertEquals(listOfNotNull(action), restored.recoveryActions)
            assertFalse(restored.retryAllowed)
            assertEquals(null, restored.requestReplayAllowed)
            assertEquals(null, restored.dispatched)
            assertEquals(null, restored.invocationId)
            assertEquals(RemoteRequestAcceptance.UNKNOWN, restored.remoteAcceptance)
        }
    }

    @Test fun reconciliationGuidanceCannotWeakenAnUnknownRemoteOutcome() {
        val details = kotlinx.serialization.json.Json.parseToJsonElement("""{"failed_stage":"acceptance_verification","recovery_action":"RECONCILE_REMOTE_OUTCOME","dispatched":false,"remote_acceptance":"NO","retryable":true,"request_replay_allowed":true}""") as kotlinx.serialization.json.JsonObject
        val failure = ProfileFailureRecord.fromProvider("An earlier operation has no result", "RECONCILIATION_REQUIRED", details)
        val restored = kotlinx.serialization.json.Json.decodeFromString<ProfileFailureRecord>(kotlinx.serialization.json.Json.encodeToString(ProfileFailureRecord.serializer(), failure))
        assertEquals("TOOL_OUTCOME_UNKNOWN", restored.category)
        assertEquals("tool_dispatch", restored.phase)
        assertEquals(listOf("RECONCILE_REMOTE_OUTCOME"), restored.recoveryActions)
        assertFalse(restored.retryAllowed)
        assertEquals(false, restored.requestReplayAllowed)
        assertEquals(null, restored.dispatched)
        assertEquals(RemoteRequestAcceptance.UNKNOWN, restored.remoteAcceptance)
    }

    @Test fun explicitRecoveryActionTakesPrecedenceAndPrivateActionsRemainExcluded() {
        val explicit = kotlinx.serialization.json.Json.parseToJsonElement("""{"recovery_action":"RESUME_UNFINISHED_WORK","next_action":"SELECT_REVIEW_BASELINE"}""") as kotlinx.serialization.json.JsonObject
        assertEquals(listOf("RESUME_UNFINISHED_WORK"), ProfileFailureRecord.fromProvider("", "GITHUB_TASK_INCOMPLETE", explicit).recoveryActions)
        for (raw in listOf("""{"recovery_action":"https://private.example/path","next_action":"SELECT_REVIEW_BASELINE"}""", """{"next_action":"REPLAY_MUTATION","allowed_recovery_actions":["private-action",42]}""")) {
            val details = kotlinx.serialization.json.Json.parseToJsonElement(raw) as kotlinx.serialization.json.JsonObject
            assertEquals(emptyList<String>(), ProfileFailureRecord.fromProvider("", "GITHUB_TASK_INCOMPLETE", details).recoveryActions)
        }
    }

    @Test fun typedPrivacyRejectionKeepsItsSetupRecoveryEvenWithoutMessageText() {
        val api = dev.chungjungsoo.gptmobile.data.openrouter.PrivacyAdmissionException("private account policy").asApiError("run-privacy")
        val failure = ProfileFailureRecord.fromProvider("", api.errorCode, api.failureDetails)
        assertEquals("PRIVACY_CONFIGURATION", failure.category)
        assertEquals("provider_admission", failure.phase)
        assertEquals(false, failure.dispatched)
        assertEquals(RemoteRequestAcceptance.NO, failure.remoteAcceptance)
        assertFalse(failure.retryAllowed)
        assertEquals(null, failure.invocationId)
        assertEquals(listOf("RETRY_AFTER_CONFIGURATION_CHANGE"), failure.recoveryActions)
    }

    @Test fun unavailableSavedViewRequiresSourceProofWithoutEnablingGenericRetry() {
        val details = kotlinx.serialization.json.Json.parseToJsonElement("""{"retryable":true,"source_read_recovery":{"available":true}}""") as kotlinx.serialization.json.JsonObject
        val failure = ProfileFailureRecord.fromProvider("The saved view expired", "SAVED_VIEW_UNAVAILABLE", details)
        assertTrue(failure.isSavedViewUnavailable)
        assertFalse(failure.retryAllowed)
        assertEquals("inventory_pagination", failure.phase)
        assertFalse(ProfileFailureRecord.classify("SAVED_VIEW_CURSOR_ALTERED").isSavedViewUnavailable)
        assertFalse(ProfileFailureRecord.classify("SAVED_VIEW_WRONG_OPERATION").isSavedViewUnavailable)
    }

    @Test fun laterVerificationCodesAreMatchedAgainstTheActualFailureBeforeChoosingAStopReason() {
        for (code in listOf("GITHUB_EXTRACTION_OUTPUT_LIMIT", "GITHUB_EXTRACTION_INVALID_RESPONSE", "GITHUB_EXTRACTION_SCHEMA_REPAIR_EXHAUSTED", "GITHUB_EXTRACTION_REPAIR_STATE_INVALID", "GITHUB_EXTRACTION_INPUT_LIMIT", "GITHUB_TOOL_BUDGET_EXHAUSTED", "VERIFICATION_RESERVE_REACHED", "SAVED_VIEW_CURSOR_ALTERED", "DEPENDENCY_DEFERRED")) {
            assertEquals(code, ProfileFailureRecord.classify("$code: retained verification work").category)
        }
    }

    @Test fun explicitDispatchAndPositiveAcceptanceSurviveFailureClassification() {
        for (facts in listOf("\"dispatch_state\":\"DISPATCHED\"", "\"remote_acceptance\":\"YES\"")) {
            val details = kotlinx.serialization.json.Json.parseToJsonElement("""{"invocation_id":"request-1",$facts}""") as kotlinx.serialization.json.JsonObject
            val failure = ProfileFailureRecord.fromProvider("Bounded output ended", "COMPLETION_REPAIR_BUDGET_EXHAUSTED", details)
            assertEquals(true, failure.dispatched)
            assertEquals("request-1", failure.invocationId)
            assertEquals("provider_generation", failure.phase)
            assertEquals("FAILED", AgentRunTerminalDiagnostics.from("FAILED", failure).executionState)
            assertFalse(failure.retryAllowed)
        }
        val explicitPrecheck = kotlinx.serialization.json.Json.parseToJsonElement("""{"dispatch_state":"NOT_DISPATCHED","remote_acceptance":"YES"}""") as kotlinx.serialization.json.JsonObject
        val rejected = ProfileFailureRecord.fromProvider("Admission stopped", "REQUEST_REJECTED", explicitPrecheck)
        assertEquals(false, rejected.dispatched)
        assertEquals(RemoteRequestAcceptance.NO, rejected.remoteAcceptance)
    }

    @Test fun engineeringPreflightRetainsItsReasonAndRequiresChangedPrerequisites() {
        for (code in listOf("ACCEPTANCE_PRODUCER_REQUIRED", "TYPED_ACCEPTANCE_PRODUCER_REQUIRED", "VERIFICATION_PR_REQUIRED")) {
            val failure = ProfileFailureRecord.fromProvider("Configure the approved evidence mapping", code)
            assertEquals(code, failure.category)
            assertEquals("admission", failure.phase)
            assertTrue(failure.isEngineeringSetup)
            assertFalse(failure.retryAllowed)
            assertFalse(failure.isTaskVerification)
        }
    }

    @Test fun exactEngineeringPrerequisiteOverridesIncidentalDiagnosticCodesAfterPersistence() {
        for (code in dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringPrerequisites.codes) {
            val action = dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringPrerequisites.recoveryAction(code)
            val details = kotlinx.serialization.json.buildJsonObject {
                put("failed_stage", kotlinx.serialization.json.JsonPrimitive("admission"))
                put("dispatched", kotlinx.serialization.json.JsonPrimitive(false))
                put("remote_acceptance", kotlinx.serialization.json.JsonPrimitive("NO"))
                put("request_replay_allowed", kotlinx.serialization.json.JsonPrimitive(false))
                put("recovery_action", kotlinx.serialization.json.JsonPrimitive(action))
            }
            val failure = ProfileFailureRecord.fromProvider("Earlier ACCEPTANCE_PRODUCER_REQUIRED; TYPED_ACCEPTANCE_PRODUCER_REQUIRED; HTTP 429", code, details)
            val restored = kotlinx.serialization.json.Json.decodeFromString(ProfileFailureRecord.serializer(), kotlinx.serialization.json.Json.encodeToString(ProfileFailureRecord.serializer(), failure))
            assertEquals(code, restored.category)
            assertEquals("admission", restored.phase)
            assertTrue(restored.isEngineeringSetup)
            assertTrue(restored.isUnsentSetup)
            assertFalse(restored.isTaskVerification)
            assertFalse(restored.retryAllowed)
            assertEquals(false, restored.requestReplayAllowed)
            assertEquals(listOf(action), restored.recoveryActions)
        }
    }

    @Test fun prerequisiteTextMatchesCompleteCodesWithoutAcceptingUnknownExtensions() {
        for (code in dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringPrerequisites.codes) {
            for (text in listOf("[$code]: prerequisites missing", "(${code.lowercase(java.util.Locale.ROOT)}); prerequisites missing")) {
                val failure = ProfileFailureRecord.classify(text)
                assertEquals(code, failure.category)
                assertEquals("admission", failure.phase)
                assertFalse(failure.retryAllowed)
            }
            for (unknown in listOf("FUTURE_$code", "${code}_FUTURE", "X$code", "${code}9", "é$code", "${code}字")) {
                assertFalse(ProfileFailureRecord.classify("[$unknown]").isEngineeringSetup)
                assertFalse(ProfileFailureRecord.fromProvider("Unrecognized prerequisite", unknown).isEngineeringSetup)
                assertEquals(code, ProfileFailureRecord.classify("$unknown; $code").category)
            }
        }
    }

    @Test fun exactEngineeringPrerequisiteCannotEraseAnEarlierUnknownOperation() {
        val details = kotlinx.serialization.json.buildJsonObject {
            put("failed_stage", kotlinx.serialization.json.JsonPrimitive("admission"))
            put("dispatched", kotlinx.serialization.json.JsonPrimitive(false))
            put("remote_acceptance", kotlinx.serialization.json.JsonPrimitive("NO"))
            put("request_replay_allowed", kotlinx.serialization.json.JsonPrimitive(false))
        }
        for (unknown in listOf("GATEWAY_OUTCOME_UNKNOWN", "TOOL_OUTCOME_UNKNOWN")) {
            val failure = ProfileFailureRecord.fromProvider("$unknown: reconcile the original operation", "TYPED_ACCEPTANCE_PRODUCER_REQUIRED", details)
            assertEquals(unknown, failure.category)
            assertEquals(RemoteRequestAcceptance.UNKNOWN, failure.remoteAcceptance)
            assertFalse(failure.isUnsentSetup)
            assertFalse(failure.retryAllowed)
            assertEquals(false, failure.requestReplayAllowed)
        }
    }

    @Test fun taskVerificationNeverCreatesProviderRetryOrCooldownEligibility() {
        for (code in listOf("GITHUB_TASK_INCOMPLETE", "GITHUB_EVIDENCE_REQUIRED", "GITHUB_EVIDENCE_RETENTION_INCOMPLETE", "REPLAY_EVIDENCE_REQUIRED")) {
            val failure = ProfileFailureRecord.fromProvider("Retained task evidence mentions a prior HTTP 429; cooldown remaining: 60000", code)
            assertTrue(failure.isTaskVerification)
            assertFalse(failure.retryAllowed)
            assertEquals(null, failure.retryAfterMillis)
            val task = requireNotNull(TaskVerificationFailure.from(failure))
            val restored = kotlinx.serialization.json.Json.decodeFromString<TaskVerificationFailure>(kotlinx.serialization.json.Json.encodeToString(TaskVerificationFailure.serializer(), task))
            assertEquals(failure.category, restored.category)
            assertEquals("verification", restored.phase)
        }
        val uncertain = ProfileFailureRecord.fromProvider("TOOL_OUTCOME_UNKNOWN: reconcile the submitted mutation", "GITHUB_TASK_INCOMPLETE")
        assertEquals(null, TaskVerificationFailure.from(uncertain))
        assertEquals("TOOL_OUTCOME_UNKNOWN", uncertain.category)
        assertFalse(uncertain.retryAllowed)
    }

    @Test fun extractionStaleEvidenceAndBudgetStopsKeepDistinctVerificationRecoveryReasons() {
        val cases = mapOf(
            "GITHUB_EXTRACTION_OUTPUT_LIMIT" to "claim_extraction",
            "GITHUB_EVIDENCE_ADVANCED_DURING_VERIFICATION" to "verification",
            "GITHUB_TOOL_BUDGET_EXHAUSTED" to "verification"
        )
        for ((code, phase) in cases) {
            val failure = ProfileFailureRecord.fromProvider("The saved task stopped at $code", code)
            assertEquals(code, failure.category)
            assertEquals(phase, failure.phase)
            assertTrue(failure.isTaskVerification)
            assertFalse(failure.retryAllowed)
            assertEquals(null, failure.retryAfterMillis)
        }
    }

    @Test fun gatewayContractReceiptsRetainStageAndDoNotBecomeRetryableConnectionFailures() {
        val details = kotlinx.serialization.json.Json.parseToJsonElement("""{"failed_stage":"tool_continuation","dispatch_state":"not_dispatched","retryable":false}""") as kotlinx.serialization.json.JsonObject
        val failure = ProfileFailureRecord.fromProvider("The saved connection needs tool results", "client_tool_results_required", details)
        val restored = kotlinx.serialization.json.Json.decodeFromString<ProfileFailureRecord>(kotlinx.serialization.json.Json.encodeToString(ProfileFailureRecord.serializer(), failure))
        assertEquals("CLIENT_TOOL_RESULTS_REQUIRED", restored.category)
        assertEquals("tool_continuation", restored.phase)
        assertEquals(false, restored.dispatched)
        assertEquals(RemoteRequestAcceptance.NO, restored.remoteAcceptance)
        assertFalse(restored.retryAllowed)
        val terminal = ProfileFailureRecord.fromProvider("Terminal result unavailable on this connection", "terminal_job_not_resumable")
        assertEquals("TERMINAL_JOB_NOT_RESUMABLE", terminal.category)
        assertFalse(terminal.retryAllowed)
        assertFalse(ProfileFailureRecord.fromProvider("Temporary connection problem", details = details).retryAllowed)
        val newRejection = ProfileFailureRecord.fromProvider("A connection cannot accept this request", "future_contract_error", kotlinx.serialization.json.Json.parseToJsonElement("""{"http_status":422,"failed_stage":"request_validation","retryable":false}""") as kotlinx.serialization.json.JsonObject)
        assertEquals("REQUEST_REJECTED", newRejection.category)
        assertEquals("request_validation", newRejection.phase)
        assertFalse(newRejection.retryAllowed)
    }

    @Test fun typedLocalRejectionRetainsItsActualPrecheckFactsAfterPersistence() {
        for (code in listOf("DISPATCH_POLICY_CHANGED", "POLICY_STALE", "STALE_INVENTORY")) {
            val details = kotlinx.serialization.json.buildJsonObject {
                put("failed_stage", kotlinx.serialization.json.JsonPrimitive("tool_precheck"))
                put("dispatched", kotlinx.serialization.json.JsonPrimitive(false))
            }
            val failure = ProfileFailureRecord.fromProvider("Connection reset; HTTP 502", code, details)
            val restored = kotlinx.serialization.json.Json.decodeFromString<ProfileFailureRecord>(kotlinx.serialization.json.Json.encodeToString(ProfileFailureRecord.serializer(), failure))
            assertEquals(if (code == "STALE_INVENTORY") code else "POLICY_STALE", restored.category)
            assertFalse(restored.retryAllowed)
            assertEquals(false, restored.dispatched)
            assertEquals(RemoteRequestAcceptance.NO, restored.remoteAcceptance)
            assertEquals("tool_precheck", restored.phase)
            assertEquals("PRECHECK_REJECTED", AgentRunTerminalDiagnostics.from("FAILED", restored).executionState)
        }
    }

    @Test fun localFailureCodeAndProviderProseCannotInventARejectionReceipt() {
        for (code in listOf("DISPATCH_POLICY_CHANGED", "POLICY_STALE", "STALE_INVENTORY")) {
            val failure = ProfileFailureRecord.fromProvider("dispatched=false; No request was dispatched", code)
            assertFalse(failure.retryAllowed)
            assertEquals(null, failure.dispatched)
            assertEquals(RemoteRequestAcceptance.UNKNOWN, failure.remoteAcceptance)
        }
    }

    @Test fun unboundExecutorAndMissingSchemaKeepTheExactLocalPrecheckAfterPersistence() {
        for (code in listOf("REQUIRED_TOOL_EXECUTOR_UNAVAILABLE", "REQUIRED_TOOL_SCHEMA_UNAVAILABLE")) {
            val details = kotlinx.serialization.json.buildJsonObject {
                put("failed_stage", kotlinx.serialization.json.JsonPrimitive("tool_readiness"))
                put("dispatched", kotlinx.serialization.json.JsonPrimitive(false))
                put("recovery_action", kotlinx.serialization.json.JsonPrimitive("REFRESH_TOOL_CATALOG"))
            }
            val record = ProfileFailureRecord.fromProvider("Tool unavailable", code, details)
            val restored = kotlinx.serialization.json.Json.decodeFromString<ProfileFailureRecord>(kotlinx.serialization.json.Json.encodeToString(ProfileFailureRecord.serializer(), record))
            assertEquals(code, restored.category)
            assertEquals("tool_readiness", restored.phase)
            assertEquals(false, restored.dispatched)
            assertEquals(RemoteRequestAcceptance.NO, restored.remoteAcceptance)
            assertFalse(restored.retryAllowed)
            assertEquals(listOf("REFRESH_TOOL_CATALOG"), restored.recoveryActions)
        }
    }

    @Test fun inventoryPaginationAndReadinessRetainTheirOwnStagesAfterPersistence() {
        val pending = RequiredToolReadinessFailure("ACQUISITION_PENDING", "github_ci__github_api", "Catalog acquisition is pending.")
        val timedOut = RequiredToolReadinessFailure("ACQUISITION_TIMED_OUT", "github_ci__github_api", "Catalog acquisition timed out.")
        for (blocked in listOf(pending, timedOut)) {
            val record = ProfileFailureRecord.fromProvider("The connection is still selected", blocked.errorCode, blocked.failureDetails)
            val restored = kotlinx.serialization.json.Json.decodeFromString<ProfileFailureRecord>(kotlinx.serialization.json.Json.encodeToString(ProfileFailureRecord.serializer(), record))
            assertEquals(blocked.errorCode, restored.category)
            assertEquals("tool_readiness", restored.phase)
            assertEquals(false, restored.dispatched)
            assertEquals(RemoteRequestAcceptance.NO, restored.remoteAcceptance)
            assertEquals(blocked === timedOut, restored.retryAllowed)
        }
        val pagination = ProfileFailureRecord.fromProvider(
            "Restart with the exact correction call",
            "STALE_INVENTORY",
            kotlinx.serialization.json.buildJsonObject {
                put("failed_stage", kotlinx.serialization.json.JsonPrimitive("inventory_pagination"))
                put("dispatched", kotlinx.serialization.json.JsonPrimitive(false))
                put("retryable", kotlinx.serialization.json.JsonPrimitive(false))
            }
        )
        assertEquals("inventory_pagination", pagination.phase)
        assertEquals("STALE_INVENTORY", pagination.category)
        assertEquals(RemoteRequestAcceptance.NO, pagination.remoteAcceptance)
        assertFalse(pagination.retryAllowed)
    }

    @Test fun earlierUnknownOutcomeOutranksAConflictingAuthorityPrecheck() {
        val details = kotlinx.serialization.json.buildJsonObject {
            put("failed_stage", kotlinx.serialization.json.JsonPrimitive("tool_precheck"))
            put("dispatched", kotlinx.serialization.json.JsonPrimitive(false))
        }
        for (unknown in listOf("TOOL_OUTCOME_UNKNOWN", "DISPATCH_OUTCOME_UNKNOWN", "RECONCILIATION_REQUIRED", "GATEWAY_OUTCOME_UNKNOWN")) {
            val failure = ProfileFailureRecord.fromProvider("$unknown: reconcile the prior request", "POLICY_STALE", details)
            assertEquals(if (unknown == "GATEWAY_OUTCOME_UNKNOWN") unknown else "TOOL_OUTCOME_UNKNOWN", failure.category)
            assertFalse(failure.retryAllowed)
            assertFalse(failure.dispatched == false)
            assertEquals(RemoteRequestAcceptance.UNKNOWN, failure.remoteAcceptance)
            assertEquals(if (unknown == "GATEWAY_OUTCOME_UNKNOWN") "gateway_dispatch" else "tool_dispatch", failure.phase)
        }
    }

    @Test fun typedCircuitFailureDoesNotInferDispatchFromCodeOrProviderText() {
        for (message in listOf("Service temporarily unavailable", "CIRCUIT_BREAKER_OPEN: dispatched=false; No request was dispatched")) {
            val failure = ProfileFailureRecord.fromProvider(message, "CIRCUIT_BREAKER_OPEN")
            assertEquals("CIRCUIT_BREAKER_OPEN", failure.category)
            assertEquals(null, failure.dispatched)
            assertEquals(RemoteRequestAcceptance.UNKNOWN, failure.remoteAcceptance)
            assertEquals("stage_not_recorded", failure.phase)
        }
    }

    @Test fun actualCircuitRejectionRetainsAdmissionReceiptAndCooldownAfterPersistence() {
        val breaker = dev.chungjungsoo.gptmobile.data.network.error.CircuitBreaker(failureThreshold = 1, cooldownMs = 5000, timeProvider = { 1000L })
        breaker.onFailure(IllegalStateException("previous request failed"))
        var requestExecuted = false
        val error = try {
            breaker.execute { requestExecuted = true }
            throw AssertionError("The open circuit should reject the request")
        } catch (failure: dev.chungjungsoo.gptmobile.data.network.error.CircuitBreakerOpenException) {
            failure
        }
        assertFalse(requestExecuted)
        val before = System.currentTimeMillis()
        val failure = ProfileFailureRecord.fromProvider("Service temporarily unavailable", "CIRCUIT_BREAKER_OPEN", error.failureDetails())
        val after = System.currentTimeMillis()
        val restored = kotlinx.serialization.json.Json.decodeFromString<ProfileFailureRecord>(kotlinx.serialization.json.Json.encodeToString(ProfileFailureRecord.serializer(), failure))
        assertEquals("CIRCUIT_BREAKER_OPEN", restored.category)
        assertEquals(false, restored.dispatched)
        assertEquals(RemoteRequestAcceptance.NO, restored.remoteAcceptance)
        assertEquals("provider_admission", restored.phase)
        assertTrue(requireNotNull(restored.retryAfterMillis) in (before + 5000)..(after + 5000))
    }

    @Test fun gatewayUncertaintyOverridesConflictingCircuitRejectionReceipt() {
        val receipt = dev.chungjungsoo.gptmobile.data.network.error.CircuitBreakerOpenException(3000L).failureDetails()
        for (code in listOf("GATEWAY_OUTCOME_UNKNOWN", "REMOTE_OUTCOME_UNKNOWN")) {
            val failure = ProfileFailureRecord.fromProvider("$code: reconcile the prior request", "CIRCUIT_BREAKER_OPEN", receipt)
            assertEquals("GATEWAY_OUTCOME_UNKNOWN", failure.category)
            assertFalse(failure.retryAllowed)
            assertEquals(true, failure.dispatched)
            assertEquals(RemoteRequestAcceptance.UNKNOWN, failure.remoteAcceptance)
            assertEquals("gateway_dispatch", failure.phase)
            assertEquals(null, failure.retryAfterMillis)
        }
    }

    @Test
    fun typedUnknownOutcomesCannotBecomeRetryableTimeouts() {
        for (code in listOf("GATEWAY_OUTCOME_UNKNOWN", "REMOTE_OUTCOME_UNKNOWN", "GATEWAY_TOOL_OUTCOME_UNKNOWN", "TOOL_RESULT_ID_MISMATCH")) {
            val failure = ProfileFailureRecord.fromProvider("Request timed out", code)
            assertFalse(code, failure.retryAllowed)
            assertTrue(failure.category in setOf("GATEWAY_OUTCOME_UNKNOWN", "TOOL_OUTCOME_UNKNOWN"))
        }
    }

    @Test
    fun typedParsingFailureDoesNotEncourageUnchangedRetry() {
        val failure = ProfileFailureRecord.fromProvider("Response unavailable", "PARSING_ERROR")
        assertEquals("SERIALIZATION_ERROR", failure.category)
        assertFalse(failure.retryAllowed)
    }

    @Test fun gatewayOutcomeUnknownRemainsNonRetryableAfterDurableClassification() {
        for (code in listOf("GATEWAY_OUTCOME_UNKNOWN", "REMOTE_OUTCOME_UNKNOWN")) {
            val failure = ProfileFailureRecord.classify("$code: connection timed out; HTTP 502; retryAfterMs=2000")
            val restored = kotlinx.serialization.json.Json.decodeFromString<ProfileFailureRecord>(kotlinx.serialization.json.Json.encodeToString(ProfileFailureRecord.serializer(), failure))
            assertEquals("GATEWAY_OUTCOME_UNKNOWN", restored.category)
            assertFalse(restored.retryAllowed)
            assertEquals(true, restored.dispatched)
            assertEquals(RemoteRequestAcceptance.UNKNOWN, restored.remoteAcceptance)
            assertEquals("gateway_dispatch", restored.phase)
        }
    }

    @Test fun reviewRetryAdmissionAllowsRealRecoveryAndExplainsExhaustion() {
        assertEquals(null, ProfileFailureRecord.reviewRetryBlock(null))
        assertEquals(null, ProfileFailureRecord.reviewRetryBlock("Connection reset by peer"))
        assertEquals(null, ProfileFailureRecord.reviewRetryBlock("GITHUB_REVIEW_INVALID_VERDICT: One explicit retry can resume answer review"))
        assertTrue(ProfileFailureRecord.reviewRetryBlock("Saved review requires new evidence: GITHUB_REVIEW_INVALID_VERDICT")!!.contains("updated prompt"))
        assertTrue(ProfileFailureRecord.reviewRetryBlock("GITHUB_REVIEW_REQUIRED: the unchanged draft will not be reviewed again")!!.contains("retained"))
    }

    @Test fun deterministicReviewAndPrivacyFailuresRequireChangedInputs() {
        for (message in listOf("Saved review requires new evidence or a changed draft: GITHUB_REVIEW_INVALID_VERDICT", "POLICY_RESTRICTED: no matching privacy endpoint", "PERSONAL_DATA_LOCAL_ONLY")) {
            assertFalse(ProfileFailureRecord.classify(message).retryAllowed)
        }
        assertTrue(ProfileFailureRecord.classify("GITHUB_REVIEW_INVALID_VERDICT: The reviewer did not return a valid verdict after one format repair. One explicit retry can resume answer review").retryAllowed)
    }

    @Test fun missingSerializerRequiresAConfigurationChange() {
        val failure = ProfileFailureRecord.classify("Serializer for subclass 'TreeMap' is not found in the polymorphic scope of 'SortedMap'.")
        assertEquals("INCOMPATIBLE_CONFIGURATION", failure.category)
        assertFalse(failure.retryAllowed)
    }

    @Test fun ordinaryTransportInterruptionRemainsRetryable() {
        assertTrue(ProfileFailureRecord.classify("Connection reset by peer").retryAllowed)
    }

    @Test fun typedFailureKeepsItsActualPhaseAndDispatchStateAfterSerialization() {
        val details = kotlinx.serialization.json.buildJsonObject {
            put("failed_stage", kotlinx.serialization.json.JsonPrimitive("verification"))
            put("dispatched", kotlinx.serialization.json.JsonPrimitive(true))
        }
        val failure = ProfileFailureRecord.fromProvider("The objective still has pending evidence", "GITHUB_TASK_INCOMPLETE", details)
        val restored = kotlinx.serialization.json.Json.decodeFromString<ProfileFailureRecord>(kotlinx.serialization.json.Json.encodeToString(ProfileFailureRecord.serializer(), failure))
        assertEquals("TASK_INCOMPLETE", restored.category)
        assertEquals("verification", restored.phase)
        assertEquals(true, restored.dispatched)
    }

    @Test fun wrappedDnsFailureNeverBecomesAnUnexplainedIncompleteRun() {
        val failure = ProfileFailureRecord.classify("java.net.UnknownHostException: host cannot be resolved")
        assertEquals("DNS_RESOLUTION_FAILED", failure.category)
        assertEquals("dns_resolution", failure.phase)
        assertTrue(failure.retryAllowed)
    }

    @Test fun typedTransportStageAndPreflightRejectionAreRetained() {
        val details = kotlinx.serialization.json.buildJsonObject {
            put("failed_stage", kotlinx.serialization.json.JsonPrimitive("dns"))
            put("dispatched", kotlinx.serialization.json.JsonPrimitive(false))
        }
        val failure = ProfileFailureRecord.fromProvider("The endpoint is unavailable", "DNS_RESOLUTION_FAILED", details)
        assertEquals("DNS_RESOLUTION_FAILED", failure.category)
        assertEquals("dns", failure.phase)
        assertEquals(false, failure.dispatched)
    }

    @Test fun nativeConnectionPreflightKeepsItsKnownNoDispatchFact() {
        val details = kotlinx.serialization.json.buildJsonObject {
            put("failed_stage", kotlinx.serialization.json.JsonPrimitive("connection_preflight"))
            put("inference_dispatched", kotlinx.serialization.json.JsonPrimitive(false))
        }
        val failure = ProfileFailureRecord.fromProvider("Local endpoint unavailable", details = details)
        assertEquals("connection_preflight", failure.phase)
        assertEquals(false, failure.dispatched)
        assertEquals("PRECHECK_REJECTED", AgentRunTerminalDiagnostics.from("FAILED", failure).executionState)
    }

    @Test fun arbitraryStageTextIsNotPublishedAsStructuredDiagnostics() {
        val details = kotlinx.serialization.json.buildJsonObject { put("failed_stage", kotlinx.serialization.json.JsonPrimitive("https://private.example/path?secret=value")) }
        val failure = ProfileFailureRecord.fromProvider("connection reset", details = details)
        assertEquals("transport", failure.phase)
    }

    @Test fun ambiguousToolOutcomeAndTlsFailureRequireRecoveryBeforeRetry() {
        assertFalse(ProfileFailureRecord.fromProvider("Request timed out", "DISPATCH_OUTCOME_UNKNOWN").retryAllowed)
        assertFalse(ProfileFailureRecord.fromProvider("Secure connection rejected", "TLS_FAILURE").retryAllowed)
    }

    @Test fun genericProviderHttpFailuresRetainConfigurationRecovery() {
        for ((status, category) in listOf(403 to "ACCESS_FORBIDDEN", 410 to "ENDPOINT_RETIRED")) {
            val details = kotlinx.serialization.json.Json.parseToJsonElement("""{"failed_stage":"model_invocation","http_status":$status,"dispatched":true,"remote_acceptance":"UNKNOWN","retryable":true,"request_replay_allowed":true}""") as kotlinx.serialization.json.JsonObject
            val code = if (status == 403) "SOURCE_ACCESS_BLOCKED" else "SOURCE_UNAVAILABLE"
            val failure = ProfileFailureRecord.fromProvider("Provider request rejected", code, details)
            assertEquals(category, failure.category)
            assertEquals("model_invocation", failure.phase)
            assertEquals(true, failure.dispatched)
            assertFalse(failure.retryAllowed)
            assertEquals(false, failure.requestReplayAllowed)
            assertEquals(null, failure.retryAfterMillis)
            assertEquals(listOf("RETRY_AFTER_CONFIGURATION_CHANGE"), failure.recoveryActions)
        }
    }

    /** #4198 and #4203: the same missing model was reported and retried in every turn. */
    @Test fun aModelThatTheProviderDoesNotOfferIsNamedInsteadOfAnIncompleteReply() {
        fun record(fields: String, message: String = "Provider request rejected", code: String? = "404") = ProfileFailureRecord.fromProvider(
            message,
            code,
            kotlinx.serialization.json.Json.parseToJsonElement("""{"failed_stage":"model_invocation","http_status":404,"dispatched":true,"remote_acceptance":"NO"$fields}""") as kotlinx.serialization.json.JsonObject
        )
        val missing = record(""","payload_contract":"CHAT_COMPLETIONS","provider_rejection_category":"NOT_FOUND"""")
        assertEquals("MODEL_UNAVAILABLE", missing.category)
        assertTrue("The person can retry after changing a setting at the provider", missing.retryAllowed)
        assertEquals(RemoteRequestAcceptance.NO, missing.remoteAcceptance)
        val restricted = record(""","payload_contract":"CHAT_COMPLETIONS","provider_rejection_category":"PERMISSION"""", "POLICY_RESTRICTED: Your account settings exclude every provider of this model (HTTP 404).")
        assertEquals("PRIVACY_CONFIGURATION", restricted.category)
        assertFalse(record(""","payload_contract":"GATEWAY_GENERATION"""").category == "MODEL_UNAVAILABLE")
        assertEquals("MODEL_UNAVAILABLE", ProfileFailureRecord.classify("OpenRouter returned HTTP 404 for chat generation. Check this profile’s model ID and provider routing.").category)
        assertFalse(ProfileFailureRecord.classify("EXECUTION_MODEL_UNAVAILABLE").category == "MODEL_UNAVAILABLE")
        assertFalse(ProfileFailureRecord.classify("The page returned HTTP 404.").category == "MODEL_UNAVAILABLE")
    }

    @Test fun localAccessRefusalStaysUndispatchedAndRequiresConfigurationChange() {
        val details = kotlinx.serialization.json.Json.parseToJsonElement("""{"failed_stage":"provider_admission","dispatched":false,"remote_acceptance":"NO","request_replay_allowed":true}""") as kotlinx.serialization.json.JsonObject
        val failure = ProfileFailureRecord.fromProvider("Access rejected", "ACCESS_FORBIDDEN", details)
        assertEquals("ACCESS_FORBIDDEN", failure.category)
        assertEquals("provider_admission", failure.phase)
        assertEquals(false, failure.dispatched)
        assertFalse(failure.retryAllowed)
        assertEquals(false, failure.requestReplayAllowed)
        assertEquals(listOf("RETRY_AFTER_CONFIGURATION_CHANGE"), failure.recoveryActions)
    }

    @Test fun upstreamOutageRetainsTheOriginalDeadlineWithoutGrantingReplay() {
        val deadline = System.currentTimeMillis() + 5000
        fun record(stage: String, status: Int) = ProfileFailureRecord.fromProvider(
            "Unexpected response",
            status.toString(),
            kotlinx.serialization.json.Json.parseToJsonElement(
                """{"failed_stage":"$stage","http_status":$status,"dispatched":true,"remote_acceptance":"UNKNOWN","retry_after_ms":5000,"retry_at_ms":$deadline,"retryable":false,"request_replay_allowed":false}"""
            ) as kotlinx.serialization.json.JsonObject
        )
        for (status in listOf(502, 503, 504)) {
            val outage = record("model_invocation", status)
            assertEquals("UPSTREAM_UNAVAILABLE", outage.category)
            assertEquals(deadline, outage.retryAfterMillis)
            assertEquals(RemoteRequestAcceptance.UNKNOWN, outage.remoteAcceptance)
            assertFalse(outage.retryAllowed)
            assertEquals(false, outage.requestReplayAllowed)
        }
        assertEquals(null, record("tool_precheck", 503).retryAfterMillis)
        assertEquals(null, record("model_invocation", 400).retryAfterMillis)
    }

    @Test fun unrelatedToolStatusCannotBecomeAProviderEndpointFailure() {
        val details = kotlinx.serialization.json.Json.parseToJsonElement("""{"failed_stage":"tool_precheck","http_status":410,"dispatched":false}""") as kotlinx.serialization.json.JsonObject
        val failure = ProfileFailureRecord.fromProvider("Tool prerequisite missing", "GITHUB_PAGINATION_INCOMPLETE", details)
        assertFalse(failure.category == "ENDPOINT_RETIRED")
    }
}
