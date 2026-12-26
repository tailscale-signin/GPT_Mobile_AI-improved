package dev.chungjungsoo.gptmobile.data.diagnostics

import dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

class DiagnosticFailureSummaryTest {
    @get:Rule val diagnosticMemory = AmpleDiagnosticMemory()

    @Test fun blockedMemoryRecoveryKeepsItsReasonWithoutBecomingAnActiveWait() {
        val cause = DiagnosticFailureEvidence(
            "provider_waits:run:3",
            "LOCAL_MEMORY_RECOVERY",
            Json.parseToJsonElement("""{"failure_code":"LOCAL_MEMORY_RESUME_BLOCKED","failure_origin":"LOCAL_RESOURCE","failed_stage":"tool_replay","task_state":"BLOCKED","task_outcome":"BLOCKED","next_action":"REVIEW_SAVED_RECOVERY","request_replay_allowed":false,"memory_resume_reason":"INPUT_CHANGED"}""").jsonObject
        )
        val older = DiagnosticFailureEvidence(
            "old",
            "VERIFICATION_CURRENT",
            buildJsonObject {
                put("failure_code", "429")
                put("completion_verified", true)
            }
        )
        val result = diagnosticFailureSummary("run", "BLOCKED", "LOCAL_MEMORY_RESUME_BLOCKED", "test", 153, "build", listOf(older, cause))
        assertEquals(JsonPrimitive("LOCAL_MEMORY_RESUME_BLOCKED"), result["latest_verdict"])
        assertEquals(JsonPrimitive("BLOCKED"), result["task_state"])
        assertEquals(JsonPrimitive("INPUT_CHANGED"), result["memory_resume_reason"])
        assertEquals(JsonPrimitive("LOCAL_MEMORY_RECOVERY"), result.getValue("field_sources").jsonObject["failure_code"])
        assertFalse(result.containsKey("observed_headroom_bytes"))
        val unavailable = diagnosticFailureSummary("run", "BLOCKED", "LOCAL_MEMORY_RESUME_BLOCKED", "test", 153, "build", listOf(older))
        assertEquals(JsonPrimitive("LOCAL_MEMORY_RESUME_BLOCKED"), unavailable["failure_code"])
        assertEquals(JsonPrimitive("REVIEW_SAVED_RECOVERY"), unavailable["recovery_action"])
        assertFalse(unavailable.containsKey("memory_resume_reason"))
    }

    @Test fun compactSummaryRetainsSanitizedConformanceAdmissionWithSourceIdentity() {
        val source = DiagnosticFailureEvidence(
            "verification",
            "VERIFICATION_CURRENT",
            buildJsonObject {
                put("failure_code", "GITHUB_CONFORMANCE_BUDGET_EXHAUSTED")
                put(
                    "conformance_admission",
                    buildJsonObject {
                        put("schema", "github.conformance-admission-diagnostic.v1")
                        put("plan_current", true)
                        put("remaining_tool_calls_known", true)
                        put("remaining_tool_calls", 2)
                        put("verification_reserve", 2)
                        put("receipt_set_digest", "a".repeat(64))
                        put("selected_call_sha256", "b".repeat(64))
                    }
                )
            }
        )
        val result = summary(null, listOf(source))
        val admission = result.getValue("conformance_admission").jsonObject
        assertEquals(JsonPrimitive(2), admission["remaining_tool_calls"])
        assertEquals(JsonPrimitive("a".repeat(64)), admission["receipt_set_digest"])
        assertEquals(JsonPrimitive("b".repeat(64)), admission["selected_call_sha256"])
        assertFalse(admission.containsKey("selected_next_call"))
        assertEquals(JsonPrimitive("VERIFICATION_CURRENT"), result.getValue("field_sources").jsonObject["conformance_admission"])
        assertEquals(JsonArray(listOf(JsonPrimitive("verification"))), result["source_record_ids"])
        val unsafe = source.copy(payload = JsonObject(source.payload + ("conformance_admission" to JsonObject(admission + ("selected_next_call" to buildJsonObject { put("private_argument", "not diagnostic evidence") })))))
        assertFalse(summary(null, listOf(unsafe)).containsKey("conformance_admission"))
    }

    @Test fun currentFencedMemoryWaitSupersedesOlderVerificationWithoutBorrowingItsInvocation() {
        val wait = DiagnosticFailureEvidence(
            "provider_waits:run:3",
            "LOCAL_MEMORY_WAIT",
            Json.parseToJsonElement(
                """{"failure_code":"JAVA_HEAP_WORK_DEFERRED","task_state":"WAITING_MEMORY","task_outcome":"WAITING_FOR_MEMORY","failure_origin":"LOCAL_RESOURCE","failed_stage":"tool_replay","next_action":"WAIT_FOR_MEMORY","request_replay_allowed":false,"required_headroom_bytes":16777216,"observed_headroom_bytes":1024,"memory_wait_created_at_millis":1000,"memory_wait_deadline_millis":30000,"memory_wait_attempts":2}"""
            ).jsonObject
        )
        val older = DiagnosticFailureEvidence(
            "verification",
            "VERIFICATION_CURRENT",
            Json.parseToJsonElement("""{"completion_verified":true,"failure_code":"429","task_state":"COMPLETED","invocation_id":"older-provider-invocation","dispatched":true}""").jsonObject
        )
        val result = diagnosticFailureSummary("run", "WAITING_MEMORY", null, "test", 153, "build", listOf(older, wait))
        assertEquals(JsonPrimitive("WAITING_MEMORY"), result["latest_verdict"])
        assertEquals(JsonPrimitive("WAITING_MEMORY"), result["task_state"])
        assertEquals(JsonPrimitive("JAVA_HEAP_WORK_DEFERRED"), result["failure_code"])
        assertEquals(JsonPrimitive("WAIT_FOR_MEMORY"), result["recovery_action"])
        assertEquals(JsonPrimitive(1024), result["observed_headroom_bytes"])
        assertEquals(JsonPrimitive(1000), result["memory_wait_created_at_millis"])
        assertEquals(JsonPrimitive(30000), result["memory_wait_deadline_millis"])
        assertEquals(JsonPrimitive(2), result["memory_wait_attempts"])
        assertEquals(JsonPrimitive("LOCAL_MEMORY_WAIT"), result.getValue("field_sources").jsonObject["failure_code"])
        assertEquals(JsonNull, result["invocation_id"])
        assertFalse(result.containsKey("dispatched"))
    }

    @Test fun compactMemoryWaitRetainsOnlyValidatedEvictionFromItsSelectedCause() {
        val observation = HeapEvictionObservation(2, 900, 120, 100).json()
        val extra = JsonObject(observation + ("private_field" to JsonPrimitive("private fixture")))
        val wait = DiagnosticFailureEvidence(
            "wait",
            "LOCAL_MEMORY_WAIT",
            buildJsonObject {
                put("failure_code", "JAVA_HEAP_WORK_DEFERRED")
                put("failure_origin", "LOCAL_RESOURCE")
                put("task_state", "WAITING_MEMORY")
                put("optional_cache_eviction", extra)
            }
        )
        fun project(evidence: List<DiagnosticFailureEvidence>) =
            diagnosticFailureSummary("run", "WAITING_MEMORY", null, "test", 153, "build", evidence)

        val result = project(listOf(wait))
        assertEquals(observation, result["optional_cache_eviction"])
        assertEquals(JsonPrimitive("LOCAL_MEMORY_WAIT"), result.getValue("field_sources").jsonObject["optional_cache_eviction"])
        assertFalse(result.toString().contains("private fixture"))
        val tampered = JsonObject(extra + ("observed_java_headroom_delta_bytes" to JsonPrimitive(900)))
        val invalid = wait.copy(payload = JsonObject(wait.payload + ("optional_cache_eviction" to tampered)))
        assertFalse(project(listOf(invalid)).containsKey("optional_cache_eviction"))
        val otherCause = wait.copy(payload = JsonObject(wait.payload + ("code" to JsonPrimitive("OTHER_FAILURE"))))
        assertFalse(project(listOf(otherCause)).containsKey("optional_cache_eviction"))
        val blocked = wait.copy(
            source = "LOCAL_MEMORY_RECOVERY",
            payload = JsonObject(wait.payload + ("failure_code" to JsonPrimitive("LOCAL_MEMORY_RESUME_BLOCKED")))
        )
        val refusal = diagnosticFailureSummary("run", "BLOCKED", "LOCAL_MEMORY_RESUME_BLOCKED", "test", 153, "build", listOf(blocked, wait))
        assertFalse(refusal.containsKey("optional_cache_eviction"))
    }

    @Test fun compactSummaryLimitsCausalReceiptIdsAcrossLargeRequirementArrays() {
        val record = DiagnosticFailureEvidence(
            "verification",
            "VERIFICATION_CURRENT",
            buildJsonObject {
                put("failure_code", "GITHUB_TASK_INCOMPLETE")
                put(
                    "requirements",
                    JsonArray(
                        listOf(
                            buildJsonObject {
                                put("state", "PENDING")
                                put("id", "pending")
                                put("receipt_ids", JsonArray((1..10000).map { JsonPrimitive("receipt-$it") }))
                            },
                            buildJsonObject {
                                put("state", "FAILED")
                                put("id", "later")
                            }
                        )
                    )
                )
            }
        )
        val result = summary(null, listOf(record))
        assertEquals(JsonPrimitive("pending"), result["failed_criterion"])
        assertEquals(JsonArray((1..12).map { JsonPrimitive("receipt-$it") }), result["causal_receipt_ids"])
    }

    @Test fun memoryAdmissionNumbersBelongOnlyToTheSelectedFailureAndKeepTheirSource() {
        val wait = DiagnosticFailureEvidence(
            "memory-wait",
            "VERIFICATION_CURRENT",
            Json.parseToJsonElement(
                """{"failure_code":"JAVA_HEAP_WORK_DEFERRED","failure_details":{"failure_origin":"LOCAL_RESOURCE","failed_stage":"tool_replay_preparation","required_headroom_bytes":16777216,"estimated_allocation_bytes":1048576,"observed_headroom_bytes":670336,"reserved_bytes":0,"next_action":"WAIT_FOR_MEMORY"}}"""
            ).jsonObject
        )
        val result = summary(null, listOf(wait))
        assertEquals(JsonPrimitive("LOCAL_RESOURCE"), result["failure_origin"])
        assertEquals(JsonPrimitive(16777216), result["required_headroom_bytes"])
        assertEquals(JsonPrimitive(1048576), result["estimated_allocation_bytes"])
        assertEquals(JsonPrimitive(670336), result["observed_headroom_bytes"])
        assertEquals(JsonPrimitive(0), result["reserved_bytes"])
        assertEquals(JsonPrimitive("WAIT_FOR_MEMORY"), result["recovery_action"])
        assertEquals(JsonPrimitive("VERIFICATION_CURRENT"), result.getValue("field_sources").jsonObject["observed_headroom_bytes"])

        val newer = DiagnosticFailureEvidence("newer", "VERIFICATION_CURRENT", buildJsonObject { put("failure_code", "OUTPUT_EVIDENCE_UNAVAILABLE") })
        val changedCause = summary(null, listOf(newer, wait.copy(source = "OUTPUT_CHECKPOINT")))
        assertEquals(JsonPrimitive("OUTPUT_EVIDENCE_UNAVAILABLE"), changedCause["failure_code"])
        assertEquals(JsonNull, changedCause["failed_stage"])
        assertEquals(JsonNull, changedCause["recovery_action"])
        assertFalse(changedCause.containsKey("failure_origin"))
        assertFalse(changedCause.containsKey("observed_headroom_bytes"))
        val completed = diagnosticFailureSummary("run", "COMPLETED", null, "test", 141, "build", listOf(wait))
        assertFalse(completed.containsKey("failure_origin"))
        assertFalse(completed.containsKey("observed_headroom_bytes"))
    }

    @Test fun causalIndexKeepsTheOriginalCodeAndRejectsOtherRunsAndAmbiguousReportIds() {
        val run = requireNotNull(IssueReportContext.identifierHash("run", "run-A"))
        val other = requireNotNull(IssueReportContext.identifierHash("run", "run-B"))
        fun report(number: Int, identity: String) = buildJsonObject {
            put("reportId", "00000000-0000-4000-8000-" + number.toString().padStart(12, '0'))
            put("errorCode", "GITHUB_OPERATION_FAILED")
            put(
                "context",
                buildJsonObject {
                    put("runIdHash", identity)
                    put("callIdHash", "a".repeat(64))
                    put("originalFailureCode", "READ_DEADLINE")
                    put("stage", "tool_execution")
                    put("source_text", "private text")
                }
            )
        }
        val input = listOf(report(1, run), report(1, run), report(2, other), report(3, run), report(3, other))
        val index = IssueReportCausalIndex.project("run-A", input)
        assertEquals(JsonPrimitive(1), index["report_count"])
        val linked = index.getValue("reports").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive("GITHUB_OPERATION_FAILED"), linked["reported_code"])
        assertEquals(JsonPrimitive("READ_DEADLINE"), linked["original_code"])
        assertFalse(index.toString().contains("private text"))
        assertEquals(JsonPrimitive("UNAVAILABLE"), IssueReportCausalIndex.project("run-A", null)["status"])
        assertEquals(JsonPrimitive("NO_RUN_IDENTITY"), IssueReportCausalIndex.project(null, input)["status"])
    }

    @Test fun dispatchTupleDoesNotCombineAnAdmissionRefusalWithAnotherTransportObservation() {
        val refusal = DiagnosticFailureEvidence("current", "VERIFICATION_CURRENT", Json.parseToJsonElement("""{"failure_code":"CONVERSATION_CONFLICT","dispatch_state":"NOT_DISPATCHED","dispatched":false,"http_request_dispatched":true,"upstream_inference_dispatched":false,"dispatch_scope":"UPSTREAM_INFERENCE"}""").jsonObject)
        val older = DiagnosticFailureEvidence("older", "MESSAGE_PROFILE_FAILURE", Json.parseToJsonElement("""{"dispatched":true,"remote_acceptance":"YES","dispatch_state":"DISPATCHED","dispatch_scope":"HTTP_REQUEST"}""").jsonObject)
        val result = summary(null, listOf(refusal, older))
        assertEquals(JsonPrimitive(false), result["dispatched"])
        assertEquals(JsonPrimitive("NOT_DISPATCHED"), result["dispatch_state"])
        assertEquals(JsonPrimitive(true), result["http_request_dispatched"])
        assertEquals(JsonPrimitive(false), result["upstream_inference_dispatched"])
        assertEquals(JsonPrimitive("UPSTREAM_INFERENCE"), result["dispatch_scope"])
        assertFalse(result.containsKey("remote_acceptance"))
    }

    @Test fun compactSummaryRetainsVerificationFaultFingerprintAndPhaseWithoutExceptionText() {
        val partial = dev.chungjungsoo.gptmobile.data.github.GitHubVerificationFault.partial(
            ClassCastException("private formatter payload"),
            dev.chungjungsoo.gptmobile.data.github.GitHubVerificationFault.Phase.ACCEPTANCE_RENDERING,
            emptyMap(),
            null
        )
        val result = summary(null, listOf(DiagnosticFailureEvidence("current", "VERIFICATION_CURRENT", partial.report)))
        assertEquals(JsonPrimitive("GITHUB_VERIFICATION_INTERNAL_ERROR"), result["failure_code"])
        assertEquals(JsonPrimitive("ACCEPTANCE_RENDERING"), result["verification_phase"])
        assertEquals(JsonPrimitive("INSPECT_VERIFICATION_FAILURE"), result["recovery_action"])
        assertEquals(partial.failure.failureDetails?.get("exception_fingerprint"), result["exception_fingerprint"])
        assertEquals(JsonArray(listOf(JsonPrimitive("java.lang.ClassCastException"))), result["cause_types"])
        assertFalse(result.toString().contains("private formatter payload"))
    }

    @Test fun failedRunSupersedesItsUnfinishedTaskProgressAndKeepsPartialEvidence() {
        val progress = DiagnosticFailureEvidence(
            "verification",
            "VERIFICATION_CURRENT",
            Json.parseToJsonElement("""{"task_state":"RUNNING","task_outcome":"PARTIAL","completion_verified":false}""").jsonObject
        )
        val failed = summary(null, listOf(progress))
        assertEquals(JsonPrimitive("FAILED"), failed["latest_verdict"])
        assertEquals(JsonPrimitive("FAILED"), failed["task_state"])
        assertEquals(JsonPrimitive("RUNNING"), failed["last_recorded_task_state"])
        assertEquals(JsonPrimitive("PARTIAL"), failed["task_outcome"])
        val sources = failed.getValue("field_sources").jsonObject
        assertEquals(JsonPrimitive("AGENT_RUN"), sources["task_state"])
        assertEquals(JsonPrimitive("VERIFICATION_CURRENT"), sources["last_recorded_task_state"])

        val running = diagnosticFailureSummary("run", "RUNNING", null, "test", 141, "build", listOf(progress))
        assertEquals(JsonPrimitive("RUNNING"), running["task_state"])
        assertFalse(running.containsKey("last_recorded_task_state"))
    }

    @Test fun durableEngineeringRejectionKeepsSanitizedReasonFieldsAndSourceInCompactSummary() {
        val original = ProfileFailureRecord.fromProvider(
            "Private gateway details",
            "ENGINEERING_STATE_OR_INPUT_CHANGED",
            buildJsonObject {
                put("reasonCode", "ENGINEERING_SOURCE_REVISION_REQUIRED")
                put("invalid_fields", JsonArray(listOf(JsonPrimitive("source_sha"), JsonPrimitive("private-token"))))
                put("failed_stage", "request_validation")
                put("dispatched", false)
            }
        )
        val restored = Json.decodeFromString<ProfileFailureRecord>(Json.encodeToString(ProfileFailureRecord.serializer(), original))
        val timeline = JsonArray(
            listOf(
                buildJsonObject {
                    put("type", "NOTICE")
                    put("modelAuthored", false)
                    put("profileFailure", Json.encodeToJsonElement(ProfileFailureRecord.serializer(), restored))
                }
            )
        )
        val evidence = requireNotNull(diagnosticMessageFailureEvidence(17, timeline))
        val result = summary(null, listOf(evidence))
        assertEquals(JsonPrimitive("ENGINEERING_STATE_OR_INPUT_CHANGED"), result["failure_code"])
        assertEquals(JsonPrimitive("ENGINEERING_SOURCE_REVISION_REQUIRED"), result["reason_code"])
        assertEquals(JsonArray(listOf(JsonPrimitive("source_sha"))), result["invalid_fields"])
        assertEquals(JsonPrimitive("MESSAGE_PROFILE_FAILURE"), result.getValue("field_sources").jsonObject["reason_code"])
        assertEquals(JsonPrimitive(false), result["dispatched"])
        assertFalse(result.toString().contains("private", ignoreCase = true))
        val completed = diagnosticFailureSummary("run", "COMPLETED", null, "test", 141, "build", listOf(evidence))
        assertFalse(completed.containsKey("reason_code"))
        assertFalse(completed.containsKey("invalid_fields"))
    }

    @Test fun latestLocalRecoveryFailureDoesNotBorrowTheOriginalProviderInvocation() {
        val original = buildJsonObject {
            put("code", "429")
            put(
                "details",
                buildJsonObject {
                    put("http_status", 429)
                    put("invocation_id", "original-invocation")
                    put("dispatched", true)
                }
            )
        }
        val recovery = dev.chungjungsoo.gptmobile.data.agent.ProviderRecoveryFailure("PROVIDER_WAIT_EVIDENCE_UNAVAILABLE", original)
        val output = recovery.block(
            buildJsonObject {
                put("state", "WAITING_PROVIDER_LIMIT")
                put("failure_code", "429")
                put("failure_details", original.getValue("details"))
                put("resume_allowed", true)
            }
        )
        val verification = DiagnosticFailureEvidence(
            "verification",
            "VERIFICATION_CURRENT",
            buildJsonObject {
                put("verification_failure", "429")
                put("task_outcome", "PARTIAL")
                put("completion_verified", false)
                put("invocation_id", "original-invocation")
            }
        )
        val result = summary("PROVIDER_WAIT_EVIDENCE_UNAVAILABLE", listOf(verification, DiagnosticFailureEvidence("output", "OUTPUT_CHECKPOINT", output)))
        assertEquals(JsonPrimitive("PROVIDER_WAIT_EVIDENCE_UNAVAILABLE"), result["failure_code"])
        assertEquals(JsonPrimitive("lifecycle"), result["failed_stage"])
        assertEquals(JsonPrimitive("BLOCKED"), result["task_outcome"])
        assertEquals(JsonPrimitive("REVIEW_SAVED_RECOVERY"), result["recovery_action"])
        assertEquals(JsonNull, result["invocation_id"])
        assertEquals(JsonPrimitive(false), result["dispatched"])
        assertEquals(original, result["original_interruption"])
        val olderTerminal = summary("PROVIDER_WAIT_CHECKPOINT_CHANGED", listOf(verification, DiagnosticFailureEvidence("output", "OUTPUT_CHECKPOINT", output)))
        assertEquals(JsonPrimitive("PROVIDER_WAIT_EVIDENCE_UNAVAILABLE"), olderTerminal["failure_code"])
        assertEquals(JsonPrimitive("RECOVERY_CHECKPOINT"), olderTerminal.getValue("field_sources").jsonObject["failure_code"])
        assertEquals(JsonPrimitive(false), olderTerminal["dispatched"])
    }

    @Test fun terminalRecoveryGuardOutranksSavedRateLimitWithoutBorrowingItsInvocation() {
        val interruption = DiagnosticFailureEvidence(
            "current",
            "VERIFICATION_CURRENT",
            Json.parseToJsonElement("""{"failure_code":"429","task_state":"PARTIAL","task_outcome":"PARTIAL","failed_stage":"model_invocation","invocation_id":"old-provider-attempt","retryable":true,"request_replay_allowed":true,"remote_acceptance":"NO","dispatched":true}""").jsonObject
        )
        val waiting = DiagnosticFailureEvidence(
            "output",
            "OUTPUT_CHECKPOINT",
            Json.parseToJsonElement("""{"state":"WAITING_PROVIDER_LIMIT","resume_allowed":true,"failure_details":{"code":"429","invocation_id":"old-provider-attempt","failed_stage":"model_invocation","retry_after_ms":120000}}""").jsonObject
        )
        for (code in listOf("PROVIDER_WAIT_CHECKPOINT_CHANGED", "RESEARCH_RECOVERY_ACTION_CHANGED")) {
            val result = summary("An unexpected error occurred: $code; private provider text", listOf(interruption, waiting))
            assertEquals(JsonPrimitive(code), result["latest_verdict"])
            assertEquals(JsonPrimitive(code), result["failure_code"])
            assertEquals(JsonPrimitive(code), result["stop_code"])
            assertEquals(JsonPrimitive("FAILED"), result["task_state"])
            assertEquals(JsonPrimitive("429"), result["prior_interruption_code"])
            assertEquals(JsonPrimitive("TERMINAL_ERROR"), result.getValue("field_sources").jsonObject["failure_code"])
            assertEquals(JsonPrimitive("VERIFICATION_CURRENT"), result.getValue("field_sources").jsonObject["prior_interruption_code"])
            assertEquals(JsonPrimitive("lifecycle"), result["failed_stage"])
            assertEquals(JsonPrimitive("REVIEW_SAVED_RECOVERY"), result["recovery_action"])
            assertEquals(JsonNull, result["invocation_id"])
            assertFalse(result.containsKey("dispatched"))
            assertFalse(result.containsKey("retryable"))
            assertFalse(result.containsKey("request_replay_allowed"))
            assertFalse(result.containsKey("remote_acceptance"))
            assertFalse(result.toString().contains("private provider text"))
        }
    }

    @Test fun completedRunDoesNotReviveHistoricalRecoveryGuard() {
        val result = diagnosticFailureSummary("run", "COMPLETED", "PROVIDER_WAIT_CHECKPOINT_CHANGED", "test", 141, "build", emptyList())
        assertEquals(JsonPrimitive("COMPLETED"), result["latest_verdict"])
        assertEquals(JsonNull, result["failure_code"])
        assertFalse(result.containsKey("prior_interruption_code"))
    }

    @Test fun incidentalGuardWordsDoNotReplaceTheRecordedFailureOrItsInvocation() {
        val failure = DiagnosticFailureEvidence(
            "current",
            "VERIFICATION_CURRENT",
            Json.parseToJsonElement("""{"failure_code":"HTTP_ERROR","failed_stage":"model_invocation","invocation_id":"actual-provider-attempt","dispatched":true}""").jsonObject
        )
        for (code in listOf("PROVIDER_WAIT_CHECKPOINT_CHANGED", "RESEARCH_RECOVERY_ACTION_CHANGED")) {
            val result = summary("An unexpected error occurred: Provider mentioned $code in its response", listOf(failure))
            assertEquals(JsonPrimitive("HTTP_ERROR"), result["latest_verdict"])
            assertEquals(JsonPrimitive("model_invocation"), result["failed_stage"])
            assertEquals(JsonPrimitive("actual-provider-attempt"), result["invocation_id"])
            assertEquals(JsonPrimitive(true), result["dispatched"])
            assertFalse(result.containsKey("prior_interruption_code"))
            for (terminal in listOf(code, "$code: Reconcile the retained results", "An unexpected error occurred: $code")) {
                assertEquals(JsonPrimitive(code), summary(terminal, emptyList())["latest_verdict"])
            }
        }
    }

    @Test fun ownedMessageFailureRetainsTypedGuardWithoutInventingDispatchOrTestEvidence() {
        val evidence = requireNotNull(diagnosticMessageFailureEvidence(14, Json.parseToJsonElement("""[{"type":"NOTICE","modelAuthored":false,"text":"private explanation","profileFailure":{"category":"ENGINEERING_STATE_OR_INPUT_CHANGED","phase":"engineering_guard","retryAllowed":false,"requestReplayAllowed":false}}]""")))
        val result = summary("private terminal explanation", listOf(evidence))
        assertEquals(JsonPrimitive("ENGINEERING_STATE_OR_INPUT_CHANGED"), result["failure_code"])
        assertEquals(JsonPrimitive("engineering_guard"), result["failed_stage"])
        assertEquals(JsonPrimitive(false), result["retryable"])
        assertEquals(JsonPrimitive(false), result["request_replay_allowed"])
        assertEquals(JsonPrimitive("MESSAGE_PROFILE_FAILURE"), result.getValue("field_sources").jsonObject["failure_code"])
        assertEquals(listOf(JsonPrimitive("messages_v2:14:profileFailure")), result.getValue("source_record_ids").jsonArray.toList())
        assertEquals(JsonNull, result["tested_sha"])
        assertEquals(JsonNull, result["invocation_id"])
        assertFalse(result.containsKey("dispatched"))
        assertFalse(result.toString().contains("private"))
    }

    @Test fun latestTypedMessagePreflightPreservesExplicitDispatchAndSingleRecovery() {
        val evidence = requireNotNull(diagnosticMessageFailureEvidence(4, Json.parseToJsonElement("""[{"type":"NOTICE","profileFailure":{"category":"REQUEST_REJECTED"}},{"type":"NOTICE","profileFailure":{"category":"GATEWAY_TRANSPORT_INTERRUPTED","phase":"connection_preflight","dispatched":false,"remoteAcceptance":"NO","retryAllowed":false,"requestReplayAllowed":false,"dispatchState":"PRECHECK_REJECTED","invocationId":"attempt-2","recoveryActions":["RETRY_AFTER_CONFIGURATION_CHANGE"]}}]""")))
        val result = summary(null, listOf(evidence))
        assertEquals(JsonPrimitive("GATEWAY_TRANSPORT_INTERRUPTED"), result["failure_code"])
        assertEquals(JsonPrimitive("connection_preflight"), result["failed_stage"])
        assertEquals(JsonPrimitive(false), result["dispatched"])
        assertEquals(JsonPrimitive("NO"), result["remote_acceptance"])
        assertEquals(JsonPrimitive("PRECHECK_REJECTED"), result["dispatch_state"])
        assertEquals(JsonPrimitive("attempt-2"), result["invocation_id"])
        assertEquals(JsonPrimitive("RETRY_AFTER_CONFIGURATION_CHANGE"), result["recovery_action"])
        assertEquals(JsonPrimitive("MESSAGE_PROFILE_FAILURE"), result.getValue("field_sources").jsonObject["dispatched"])
    }

    @Test fun messageProjectionRejectsAuthoredOrMalformedEvidenceAndDoesNotChooseBetweenRecoveryActions() {
        assertEquals(null, diagnosticMessageFailureEvidence(1, Json.parseToJsonElement("""[{"type":"NOTICE","modelAuthored":true,"profileFailure":{"category":"REQUEST_REJECTED"}}]""")))
        assertEquals(null, diagnosticMessageFailureEvidence(1, Json.parseToJsonElement("""[{"type":"NOTICE","profileFailure":{"category":"private arbitrary text"}}]""")))
        val evidence = requireNotNull(diagnosticMessageFailureEvidence(1, Json.parseToJsonElement("""[{"type":"NOTICE","profileFailure":{"category":"REQUEST_REJECTED","phase":"Private stage!","dispatched":"false","retryAllowed":"true","requestReplayAllowed":"false","remoteAcceptance":"private","invocationId":"https://private.invalid","recoveryActions":["SELECT_REF","CHANGE_REPOSITORY"]}}]""")))
        val result = summary(null, listOf(evidence))
        assertEquals(JsonPrimitive("REQUEST_REJECTED"), result["failure_code"])
        assertEquals(JsonNull, result["failed_stage"])
        assertEquals(JsonNull, result["invocation_id"])
        assertEquals(JsonNull, result["recovery_action"])
        assertFalse(result.containsKey("dispatched"))
        assertFalse(result.containsKey("retryable"))
        assertFalse(result.containsKey("request_replay_allowed"))
        assertFalse(result.containsKey("remote_acceptance"))
        assertFalse(result.toString().contains("private"))
    }

    @Test fun activeReviewKeepsCausalPrecedenceAndCompletedRunsExcludeMessageFailures() {
        val message = requireNotNull(diagnosticMessageFailureEvidence(14, Json.parseToJsonElement("""[{"type":"NOTICE","profileFailure":{"category":"REQUEST_REJECTED","phase":"provider_admission","invocationId":"message-attempt","dispatched":false,"recoveryActions":["SELECT_REF"]}}]""")))
        val active = summary(null, listOf(message, reviewFailure()))
        assertEquals(JsonPrimitive("COMPLETION_REPAIR_BUDGET_EXHAUSTED"), active["failure_code"])
        assertEquals(JsonNull, active["invocation_id"])
        assertEquals(JsonNull, active["failed_stage"])
        assertEquals(JsonNull, active["recovery_action"])
        assertFalse(active.containsKey("dispatched"))
        val completed = diagnosticFailureSummary("run", "COMPLETED", null, "test", 141, "build", listOf(message))
        assertEquals(JsonNull, completed["failure_code"])
        assertEquals(JsonArray(emptyList()), completed["source_record_ids"])
        val verified = summary(null, listOf(message, DiagnosticFailureEvidence("current", "VERIFICATION_CURRENT", buildJsonObject { put("completion_verified", true) })))
        assertEquals(JsonPrimitive("VERIFIED"), verified["latest_verdict"])
        assertEquals(JsonNull, verified["failure_code"])
        assertEquals(listOf(JsonPrimitive("current")), verified.getValue("source_record_ids").jsonArray.toList())
    }

    @Test fun typedToolResultFailureProvidesRecoveryWithoutInventingDispatchOrRevisionEvidence() {
        val summary = summary("CLIENT_TOOL_RESULTS_REQUIRED", emptyList())
        assertEquals("CLIENT_TOOL_RESULTS_REQUIRED", summary.getValue("failure_code").jsonPrimitive.content)
        assertEquals("RESUME_WITH_RETAINED_TOOL_RESULTS", summary.getValue("recovery_action").jsonPrimitive.content)
        assertEquals("TERMINAL_ERROR", summary.getValue("field_sources").jsonObject.getValue("failure_code").jsonPrimitive.content)
        assertEquals("FAILURE_CODE_POLICY", summary.getValue("field_sources").jsonObject.getValue("recovery_action").jsonPrimitive.content)
        assertEquals(JsonNull, summary["tested_sha"])
        assertEquals(JsonNull, summary["invocation_id"])
        assertFalse(summary.containsKey("dispatched"))
    }

    @Test fun legacyCompactOutputStopKeepsPolicySeparateFromEarlierProviderActivity() {
        val event = DiagnosticFailureEvidence(
            "event",
            "VERIFICATION_EVENT",
            Json.parseToJsonElement(
                """{"failure_code":"OUTPUT_CONTINUATION_BUDGET_EXHAUSTED","stop_code":"OUTPUT_LENGTH_CONTINUATION_LIMIT","task_outcome":"BLOCKED","completion_verified":false}"""
            ).jsonObject
        )
        val prior = DiagnosticFailureEvidence(
            "output",
            "OUTPUT_CHECKPOINT",
            Json.parseToJsonElement(
                """{"failure_code":"HTTP_ERROR","failed_stage":"model_invocation","invocation_id":"earlier","next_action":"REPLAY","dispatched":true,"request_replay_allowed":true,"continuations_used":3,"continuation_limit":3}"""
            ).jsonObject
        )
        val result = diagnosticFailureSummary("run", "BLOCKED", null, "test", 153, "build", listOf(event, prior))
        assertEquals(JsonPrimitive("OUTPUT_LENGTH_CONTINUATION_LIMIT"), result["stop_code"])
        assertEquals(JsonPrimitive("final_synthesis"), result["failed_stage"])
        assertEquals(JsonPrimitive("UPDATE_OUTPUT_CAPACITY_OR_REMAINING_REQUEST"), result["recovery_action"])
        assertEquals(JsonPrimitive("FAILURE_CODE_POLICY"), result.getValue("field_sources").jsonObject["failed_stage"])
        assertEquals(JsonPrimitive("FAILURE_CODE_POLICY"), result.getValue("field_sources").jsonObject["recovery_action"])
        assertEquals(JsonNull, result["invocation_id"])
        assertFalse(result.containsKey("dispatched"))
        assertFalse(result.containsKey("request_replay_allowed"))
        assertFalse(result.containsKey("continuations_used"))
        assertFalse(result.containsKey("continuation_limit"))

        val different = event.copy(payload = JsonObject(event.payload + ("stop_code" to JsonPrimitive("ANOTHER_STOP"))))
        val unrelated = diagnosticFailureSummary("run", "BLOCKED", null, "test", 153, "build", listOf(different))
        assertEquals(JsonNull, unrelated["recovery_action"])
        assertEquals(JsonNull, unrelated["failed_stage"])
    }

    @Test fun continuationEvidenceRefusesMalformedPairsUnknownActionsAndCompletedWork() {
        val row = Json.parseToJsonElement(
            """{"failure_code":"OUTPUT_CONTINUATION_BUDGET_EXHAUSTED","stop_code":"OUTPUT_LENGTH_CONTINUATION_LIMIT","task_outcome":"BLOCKED","completion_verified":false,"recovery_action":"private-action","failed_stage":"private-stage","detail":"private-detail","request_replay_allowed":true}"""
        ).jsonObject
        for (counts in listOf("{}", """{"continuations_used":2}""", """{"continuations_used":"2","continuation_limit":2}""", """{"continuations_used":1,"continuation_limit":2}""", """{"continuations_used":-1,"continuation_limit":-1}""", """{"continuations_used":999,"continuation_limit":999}""")) {
            val projected = requireNotNull(OutputContinuationDiagnosis.project(JsonObject(row + Json.parseToJsonElement(counts).jsonObject)))
            assertEquals(setOf("stop_code"), projected.keys)
        }
        val event = DiagnosticFailureEvidence("event", "VERIFICATION_EVENT", row)
        val result = diagnosticFailureSummary("run", "BLOCKED", null, "test", 153, "build", listOf(event))
        assertFalse(result.toString().contains("private-"))
        assertFalse(result.containsKey("request_replay_allowed"))
        assertEquals(null, OutputContinuationDiagnosis.project(JsonObject(row + ("completion_verified" to JsonPrimitive(true)))))
        assertEquals(null, OutputContinuationDiagnosis.project(JsonObject(row + ("task_outcome" to JsonPrimitive("COMPLETED")))))
    }

    @Test fun recordedRecoveryAndOutputStageRemainDistinctFromCompactEventPhase() {
        val event = DiagnosticFailureEvidence(
            "event",
            "VERIFICATION_EVENT",
            buildJsonObject {
                put("phase", "INTERRUPTED")
                put("task_state", "BLOCKED")
                put("failure_code", "CONVERSATION_CONFLICT")
            }
        )
        val output = DiagnosticFailureEvidence(
            "output",
            "OUTPUT_CHECKPOINT",
            buildJsonObject {
                put(
                    "failure_details",
                    buildJsonObject {
                        put("failed_stage", "message_admission")
                        put("recovery_action", "ATTACH_TO_ACTIVE_JOB")
                        put("invocation_id", "attempt")
                    }
                )
            }
        )
        val summary = summary(null, listOf(event, output))
        assertEquals("message_admission", summary.getValue("failed_stage").jsonPrimitive.content)
        assertEquals("ATTACH_TO_ACTIVE_JOB", summary.getValue("recovery_action").jsonPrimitive.content)
        assertEquals("OUTPUT_CHECKPOINT", summary.getValue("field_sources").jsonObject.getValue("recovery_action").jsonPrimitive.content)
    }

    @Test fun arbitraryErrorTextDoesNotBecomeAnInventedFailureCodeOrRecovery() {
        val summary = summary("The provider returned private unstructured details", emptyList())
        assertEquals("FAILED", summary.getValue("latest_verdict").jsonPrimitive.content)
        assertEquals(JsonNull, summary["failure_code"])
        assertEquals(JsonNull, summary["recovery_action"])
        assertFalse(summary.toString().contains("private unstructured details"))
    }

    @Test fun activeReviewFailureOwnsItsInvocationAfterSuccessfulGeneration() {
        val review = reviewFailure(
            buildJsonObject {
                put("invocation_id", "review-attempt")
                put("failed_stage", "provider_generation")
                put("recovery_action", "CHANGE_REVIEW_CONFIGURATION")
            }
        )
        val summary = summary(null, listOf(successfulOutput(), review))
        assertEquals(JsonPrimitive("COMPLETION_REPAIR_BUDGET_EXHAUSTED"), summary["failure_code"])
        assertEquals(JsonPrimitive("review-attempt"), summary["invocation_id"])
        assertEquals(JsonPrimitive("provider_generation"), summary["failed_stage"])
        assertEquals(JsonPrimitive("CHANGE_REVIEW_CONFIGURATION"), summary["recovery_action"])
        assertEquals(JsonPrimitive("REVIEW_CHECKPOINT"), summary.getValue("field_sources").jsonObject["invocation_id"])
        assertEquals(JsonPrimitive("review"), summary.getValue("source_record_ids").jsonArray.first())
    }

    @Test fun missingReviewerProvenanceCannotBorrowSuccessfulPrimaryInvocationStageOrRecovery() {
        val summary = summary(null, listOf(successfulOutput(), reviewFailure()))
        assertEquals(JsonNull, summary["invocation_id"])
        assertEquals(JsonNull, summary["failed_stage"])
        assertEquals(JsonNull, summary["recovery_action"])
        assertEquals(JsonPrimitive("COMPLETION_REPAIR_BUDGET_EXHAUSTED"), summary["latest_verdict"])
    }

    @Test fun resolvedReviewCheckpointCannotOverrideNewerSuccessEvenWithRetainedFailureFields() {
        for ((state, reviewState) in listOf("REVIEWED" to "PASS", "COMPLETED" to "FAILED")) {
            val review = reviewFailure(
                buildJsonObject {
                    put("state", state)
                    put("review_state", reviewState)
                }
            )
            val summary = summary(null, listOf(review))
            assertEquals(JsonNull, summary["failure_code"])
            assertEquals(JsonPrimitive("FAILED"), summary["latest_verdict"])
            assertEquals(emptyList<Any>(), summary.getValue("source_record_ids").jsonArray.toList())
        }
        val verified = DiagnosticFailureEvidence("current", "VERIFICATION_CURRENT", buildJsonObject { put("completion_verified", true) })
        val summary = summary(null, listOf(reviewFailure(), verified))
        assertEquals(JsonPrimitive("VERIFIED"), summary["latest_verdict"])
        assertEquals(JsonNull, summary["failure_code"])
        assertEquals(listOf(JsonPrimitive("current")), summary.getValue("source_record_ids").jsonArray.toList())
    }

    @Test fun completedRunExcludesStaleUnresolvedReviewCheckpoint() {
        val summary = diagnosticFailureSummary("run", "COMPLETED", null, "test", 141, "build", listOf(reviewFailure()))
        assertEquals(JsonPrimitive("COMPLETED"), summary["latest_verdict"])
        assertEquals(JsonNull, summary["failure_code"])
    }

    @Test fun observedHeadCannotBecomeTestedRevisionAndDistinctExplicitRevisionIsPreserved() {
        val observed = "a".repeat(40)
        val tested = "b".repeat(40)
        val current = DiagnosticFailureEvidence("current", "VERIFICATION_CURRENT", buildJsonObject { put("head_sha", observed) })
        val untested = summary(null, listOf(current))
        assertEquals(JsonNull, untested["tested_sha"])
        assertEquals(JsonPrimitive("NOT_RETAINED"), untested["tested_sha_status"])
        assertEquals(JsonPrimitive(observed), untested["observed_head_sha"])
        val measured = summary(null, listOf(current.copy(payload = JsonObject(current.payload + ("tested_sha" to JsonPrimitive(tested))))))
        assertEquals(JsonPrimitive(tested), measured["tested_sha"])
        assertEquals(JsonPrimitive(observed), measured["observed_head_sha"])
    }

    private fun successfulOutput() = DiagnosticFailureEvidence(
        "output",
        "OUTPUT_CHECKPOINT",
        buildJsonObject {
            put("state", "COMPLETED")
            put("invocation_id", "successful-primary")
            put("failed_stage", "primary_stage_must_not_be_borrowed")
            put("recovery_action", "PRIMARY_RECOVERY_MUST_NOT_BE_BORROWED")
        }
    )

    private fun reviewFailure(extra: JsonObject = JsonObject(emptyMap())) = DiagnosticFailureEvidence(
        "review",
        "REVIEW_CHECKPOINT",
        JsonObject(
            buildJsonObject {
                put("state", "BLOCKED")
                put("review_state", "FAILED")
                put("delivery_state", "WITHHELD")
                put("failure_code", "COMPLETION_REPAIR_BUDGET_EXHAUSTED")
                put("review_stage", "answer_review")
            } + extra
        )
    )

    private fun summary(error: String?, evidence: List<DiagnosticFailureEvidence>): JsonObject =
        diagnosticFailureSummary("run", "FAILED", error, "test", 141, "build", evidence, capturedAtMillis = 1)
}
