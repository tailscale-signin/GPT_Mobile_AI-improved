package dev.chungjungsoo.gptmobile.data.diagnostics

import android.app.Application
import android.database.sqlite.SQLiteConstraintException
import dev.chungjungsoo.gptmobile.data.agent.GitHubHandoffReconciliationEvidence
import dev.chungjungsoo.gptmobile.data.agent.GitHubToolHandoff
import dev.chungjungsoo.gptmobile.data.agent.ToolHandoffReceipt
import dev.chungjungsoo.gptmobile.data.context.ConfiguredDispatchAuthority
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class IssueReportIncidentCapsuleTest {
    @get:Rule val diagnosticMemory = AmpleDiagnosticMemory()

    private val time = 1_800_000_000_000L

    @Test fun tlsPhaseSurvivesApprovedReportWithClosedTypesAndExplicitReceiverSupport() {
        val values = mapOf(
            "diagnostic_area" to "PROVIDER",
            "tls_failure_kind" to "PROTOCOL",
            "tls_last_observed_phase" to "REQUEST_BODY_COMPLETE",
            "tls_request_body_completed" to true,
            "tls_connection_reused" to true,
            "tls_version" to "TLSv1.3",
            "tls_http_protocol" to "h2"
        )
        val context = capture(ReportFeature.CHAT, "CHAT_FAILURE", "TLS_FAILURE", values)
        val diagnostics = requireNotNull(context.diagnostics)
        assertEquals(JsonPrimitive("PROTOCOL"), diagnostics.values["tls_failure_kind"])
        assertEquals(JsonPrimitive("REQUEST_BODY_COMPLETE"), diagnostics.values["tls_last_observed_phase"])
        assertTrue(IssueReportIncidentCapsule.TLS_TRANSPORT_PHASE_FEATURE in diagnostics.requiredServiceFeatures())
        val approved = report(context).approvedPayload()
        assertTrue(approved.contains("\"tls_request_body_completed\":true"))
        for (field in IssueReportIncidentCapsule.tlsTransportPhaseFields) {
            assertNull(diagnostics.copy(values = diagnostics.values + (field to JsonPrimitive("private endpoint or certificate"))).validated())
        }
        val legacy = capture(ReportFeature.CHAT, "CHAT_FAILURE", "TLS_FAILURE", mapOf("diagnostic_area" to "PROVIDER", "tls_failure_kind" to "PROTOCOL"))
        assertFalse(IssueReportIncidentCapsule.TLS_TRANSPORT_PHASE_FEATURE in requireNotNull(legacy.diagnostics).requiredServiceFeatures())
    }

    @Test fun modelInvocationSurvivesGenericErrorWithoutReplacingToolCausality() {
        val boundary = IssueReportIncidentCapsule.boundaryFields(IssueReportIncidentCapsule.ExceptionCaptureSite.CHAT_REPOSITORY_ERROR_VALUE)
        val linked = IssueReportIncidentCapsule.invocationFields("model-one", boundary)
        assertEquals(JsonPrimitive("MODEL_INVOCATION"), linked["causal_provenance"])
        assertEquals(JsonPrimitive("model-one"), linked["causal_id"])
        val tool = JsonObject(boundary + mapOf("causal_id" to JsonPrimitive("tool-one"), "causal_provenance" to JsonPrimitive("TOOL_CALL")))
        assertEquals(tool, IssueReportIncidentCapsule.invocationFields("model-one", tool))
        assertEquals(boundary, IssueReportIncidentCapsule.invocationFields(null, boundary))
    }

    @Test fun opaqueFailedEventRetainsOnlyProducerPresenceFlagsAndItsCaptureBoundary() {
        val boundary = IssueReportIncidentCapsule.boundaryFields(
            IssueReportIncidentCapsule.ExceptionCaptureSite.AGENT_FAILED_EVENT
        )
        val evidence = boundary + IssueReportIncidentCapsule.failedEventFields.associateWith { JsonPrimitive(false) } +
            mapOf("run_id" to JsonPrimitive("private-run"))
        val context = capture(ReportFeature.CHAT, "CHAT_FAILURE", "CHAT_FAILED", evidence)
        val diagnostic = requireNotNull(context.diagnostics)
        assertEquals(JsonPrimitive("AGENT_FAILED_EVENT"), diagnostic.values["incident_capture_site"])
        assertEquals(JsonPrimitive("CAPTURE_BOUNDARY_ONLY"), diagnostic.values["incident_phase_provenance"])
        val feature = IssueReportIncidentCapsule.FAILED_EVENT_OUTPUT_FEATURE
        assertTrue(feature in diagnostic.requiredServiceFeatures())
        val names = IssueReportIncidentCapsule.failedEventOutputFields
        val withoutFlags = diagnostic.copy(values = diagnostic.values - names)
        assertFalse(feature in withoutFlags.requiredServiceFeatures())
        assertTrue(feature in withoutFlags.copy(omittedFields = names.sorted()).requiredServiceFeatures())
        for (key in IssueReportIncidentCapsule.failedEventFields) {
            assertEquals(JsonPrimitive(false), diagnostic.values[key])
            assertNull(diagnostic.copy(values = diagnostic.values + (key to JsonPrimitive("private-value"))).validated())
        }
        assertEquals(JsonPrimitive("UNAVAILABLE"), diagnostic.values["causal_provenance"])
        assertFalse(report(context).approvedPayload().contains("private-run"))
    }

    @Test fun sqliteConstraintReportsOnlyAClosedConstraintCategory() {
        val error = IllegalStateException(
            "private run details",
            SQLiteConstraintException("UNIQUE constraint failed: tool_events.run_id, tool_events.sequence (code 2067 SQLITE_CONSTRAINT_UNIQUE)")
        )
        val observed = IssueReportIncidentCapsule.exceptionFields(error, IssueReportIncidentCapsule.ExceptionCaptureSite.CHAT_REPOSITORY_TERMINAL_CATCH)
        val context = capture(ReportFeature.CHAT, "CHAT_FAILURE", "CHAT_FAILED", observed)
        val diagnostic = requireNotNull(context.diagnostics)
        assertEquals(JsonPrimitive("UNIQUE"), diagnostic.values["sqlite_constraint_kind"])
        assertTrue("INCIDENT_FAILURE_DETAILS_V1" in diagnostic.requiredServiceFeatures())
        assertTrue(IssueReportIncidentCapsule.SQLITE_CONSTRAINT_FEATURE in diagnostic.requiredServiceFeatures())
        assertNull(IssueReportIncidentCapsule.validValue("sqlite_constraint_kind", JsonPrimitive("tool_events.run_id")))
        val approved = report(context).approvedPayload()
        assertTrue(approved.contains("\"sqlite_constraint_kind\":\"UNIQUE\""))
        assertFalse(approved.contains("tool_events"))
        assertFalse(approved.contains("private run details"))
    }

    @Test fun handoffProducerProjectsRemainingPendingEvidenceIntoApprovedBytesWithoutRawIdentities() {
        val checkpoint = buildJsonObject {
            put("state", "TOOL_HANDOFF")
            put("pending_calls", JsonArray(listOf("private-settled-invocation", "private-pending-invocation").map(::JsonPrimitive)))
            put("context", buildJsonObject { put("tool_checkpoint_binding", "private-tool-binding") })
        }
        fun receipt(id: String, pending: Boolean) = ToolHandoffReceipt(
            "private-$id-call",
            "private-$id-invocation",
            "a".repeat(64),
            "b".repeat(64),
            dispatched = true,
            errorCode = if (pending) "GATEWAY_OUTCOME_UNKNOWN" else null,
            requiresReconciliation = pending
        )
        val pending = receipt("pending", true)
        val replay = listOf(pending, receipt("unrelated", false))
        val durable = listOf(receipt("settled", false), pending)
        val reconciled = GitHubToolHandoff.reconcile(checkpoint, replay + durable, emptySet())
        assertEquals(setOf("private-pending-invocation"), GitHubToolHandoff.pending(reconciled))
        val observed = GitHubHandoffReconciliationEvidence.capture(reconciled, replay, durable, "private-tool-binding", "e".repeat(64), "d".repeat(64))
        assertEquals(IssueReportIncidentCapsule.handoffReconciliationFields, observed.keys)
        val context = capture(ReportFeature.CHAT, "CHAT_FAILURE", "RECONCILIATION_REQUIRED", observed)
        val diagnostics = requireNotNull(context.diagnostics)
        assertEquals("INCIDENT", diagnostics.area)
        assertEquals(3, diagnostics.schemaVersion)
        assertEquals(7, context.schemaVersion)
        observed.forEach { (key, value) -> assertEquals(key, value, diagnostics.values[key]) }
        assertEquals(JsonPrimitive("TOOL_HANDOFF"), diagnostics.values["handoff_checkpoint_state"])
        assertEquals(JsonPrimitive("RETURNED_RECEIPTS"), diagnostics.values["handoff_durable_lookup"])
        assertEquals(JsonPrimitive(2), diagnostics.values["handoff_replay_receipt_count"])
        assertEquals(JsonPrimitive(2), diagnostics.values["handoff_durable_receipt_count"])
        for (key in listOf("handoff_replay_matched_count", "handoff_durable_matched_count", "handoff_retained_matched_count")) assertEquals(JsonPrimitive(1), diagnostics.values[key])
        assertEquals(diagnostics.values["handoff_tool_binding_hash"], diagnostics.values["handoff_saved_tool_binding_hash"])
        assertTrue("HANDOFF_RECONCILIATION_EVIDENCE_V1" in diagnostics.requiredServiceFeatures())
        assertNull(context.dispatched)
        assertNull(context.retryable)
        assertNull(context.remoteAcceptance)
        assertNull(context.callIdHash)
        assertNull(context.invocationIdHash)
        assertNull(context.exceptionFingerprint)
        val approved = report(context).approvedPayload()
        assertFalse(approved.contains("private-"))
        assertFalse(approved.contains("e".repeat(64)))
        assertFalse(approved.contains("d".repeat(64)))
        assertTrue(IssueReportContext.validDiagnosticsIn(IssueReport.json.parseToJsonElement(approved).jsonObject["context"]))
        assertEquals(approved, IssueReport.json.decodeFromString(IssueReport.serializer(), approved).approvedPayload())
    }

    @Test fun handoffReconciliationContractRejectsMalformedValuesAndOtherAreas() {
        val diagnostics = requireNotNull(capture(ReportFeature.CHAT, "CHAT_FAILURE", "RECONCILIATION_REQUIRED", emptyMap()).diagnostics)
        val fields = IssueReportIncidentCapsule.handoffReconciliationFields
        assertEquals(11, fields.size)
        for (key in fields) {
            val valid = when {
                key.endsWith("_count") -> listOf(JsonPrimitive(0), JsonPrimitive(1024))
                key.endsWith("_hash") -> listOf(JsonPrimitive("a".repeat(64)))
                key == "handoff_checkpoint_state" -> listOf("TOOL_HANDOFF", "TOOL_RESULTS_READY").map(::JsonPrimitive)
                else -> listOf("RETURNED_EMPTY", "RETURNED_RECEIPTS").map(::JsonPrimitive)
            }
            for (value in valid) assertTrue("$key=$value", diagnostics.copy(values = diagnostics.values + (key to value)).isValid())
            val invalid: List<JsonElement> = listOf(JsonNull, JsonObject(emptyMap()), JsonArray(emptyList()), JsonPrimitive(true), JsonPrimitive("private-value")) + when {
                key.endsWith("_count") -> listOf(JsonPrimitive(-1), JsonPrimitive(1025), JsonPrimitive("1"), JsonPrimitive(1.5))
                key.endsWith("_hash") -> listOf(JsonPrimitive("A".repeat(64)), JsonPrimitive("a".repeat(63)), JsonPrimitive(1))
                else -> listOf(JsonPrimitive(1))
            }
            for (value in invalid) assertNull("$key=$value", diagnostics.copy(values = diagnostics.values + (key to value)).validated())
            for (area in listOf("TOOL", "ACCEPTANCE", "GATEWAY", "PROVIDER", "APP", "VOICE")) {
                val other = requireNotNull(capture(ReportFeature.CHAT, "CHAT_FAILURE", "RECONCILIATION_REQUIRED", mapOf("diagnostic_area" to area)).diagnostics)
                assertTrue(other.isValid())
                assertNull("$area $key value", other.copy(values = other.values + (key to valid.first())).validated())
                assertNull("$area $key omission", other.copy(omittedFields = listOf(key)).validated())
            }
        }
        assertFalse("HANDOFF_RECONCILIATION_EVIDENCE_V1" in diagnostics.requiredServiceFeatures())
        assertNull(diagnostics.copy(values = diagnostics.values + ("handoff_tool_binding" to JsonPrimitive("private-binding"))).validated())
        val omitted = diagnostics.copy(omittedFields = fields.sorted())
        assertTrue(omitted.isValid())
        assertTrue("HANDOFF_RECONCILIATION_EVIDENCE_V1" in omitted.requiredServiceFeatures())
        assertNull(omitted.copy(schemaVersion = 2).validated())
    }

    @Test fun emptyChatDeliveryPreservesObservedStateAndCountsWithoutInventingThrowableOrDispatch() {
        val observed = IssueReportIncidentCapsule.boundaryFields(IssueReportIncidentCapsule.ExceptionCaptureSite.CHAT_FLOW_EMPTY_ANSWER)
        for (answer in listOf("EMPTY_CONTENT", "NO_ANSWER_CONTENT", "GITHUB_ANSWER_PENDING")) {
            val fields = observed + mapOf(
                "failed_stage" to "delivery", "failure_origin" to "APPLICATION", "chat_delivery_terminal" to "DONE", "chat_delivery_answer_state" to answer,
                "chat_delivery_content_bytes" to 0, "chat_delivery_thinking_bytes" to 80, "chat_delivery_success_events" to 1,
                "chat_delivery_tool_events" to 2, "chat_delivery_progress_events" to 3, "chat_delivery_github_rounds" to 4, "chat_delivery_counts_capped" to false,
                "content" to "private-answer", "thinking" to "private-thinking", "tool_arguments" to "private-tool-arguments"
            )
            val context = capture(ReportFeature.CHAT, "CHAT_FAILURE", "CHAT_FAILED", fields)
            val diagnostic = requireNotNull(context.diagnostics)
            assertEquals("INCIDENT", diagnostic.area)
            assertEquals("delivery", context.stage)
            assertEquals(JsonPrimitive("delivery"), diagnostic.values["incident_phase"])
            assertEquals(JsonPrimitive("APPLICATION"), diagnostic.values["incident_origin"])
            assertEquals(JsonPrimitive("CHAT_FLOW_EMPTY_ANSWER"), diagnostic.values["incident_capture_site"])
            assertEquals(JsonPrimitive(answer), diagnostic.values["chat_delivery_answer_state"])
            assertEquals(JsonPrimitive(80), diagnostic.values["chat_delivery_thinking_bytes"])
            assertEquals(JsonPrimitive(false), diagnostic.values["chat_delivery_counts_capped"])
            assertEquals(9, diagnostic.values.keys.intersect(IssueReportIncidentCapsule.chatDeliveryFields).size)
            assertTrue("CHAT_DELIVERY_EVIDENCE_V1" in diagnostic.requiredServiceFeatures())
            assertNull(context.dispatched)
            assertNull(context.retryable)
            assertNull(context.remoteAcceptance)
            assertNull(context.exceptionFingerprint)
            assertNull(diagnostic.values["exception_type_hashes"])
            assertNull(diagnostic.values["causal_id_hash"])
            assertEquals(JsonPrimitive("UNAVAILABLE"), diagnostic.values["causal_provenance"])
            val approved = report(context).approvedPayload()
            assertFalse(approved.contains("private-"))
            assertTrue(IssueReportContext.validDiagnosticsIn(IssueReport.json.parseToJsonElement(approved).jsonObject["context"]))
        }
    }

    @Test fun chatDeliveryContractRejectsPrivateEnumsInvalidCountsAndNonIncidentObservations() {
        val diagnostics = requireNotNull(capture(ReportFeature.CHAT, "CHAT_FAILURE", "CHAT_FAILED", emptyMap()).diagnostics)
        for (key in IssueReportIncidentCapsule.chatDeliveryFields) {
            val valid = when (key) {
                "chat_delivery_terminal" -> listOf(JsonPrimitive("DONE"))
                "chat_delivery_answer_state" -> listOf("EMPTY_CONTENT", "NO_ANSWER_CONTENT", "GITHUB_ANSWER_PENDING").map(::JsonPrimitive)
                "chat_delivery_counts_capped" -> listOf(JsonPrimitive(false), JsonPrimitive(true))
                else -> listOf(JsonPrimitive(0), JsonPrimitive(16_000_000))
            }
            valid.forEach { assertTrue("$key=$it", diagnostics.copy(values = diagnostics.values + (key to it)).isValid()) }
            val invalid: List<JsonElement> = listOf(JsonNull, JsonArray(emptyList()), JsonObject(emptyMap()), JsonPrimitive("private-text")) + when (key) {
                "chat_delivery_counts_capped" -> listOf(JsonPrimitive("false"), JsonPrimitive(0))
                "chat_delivery_terminal", "chat_delivery_answer_state" -> listOf(JsonPrimitive(0), JsonPrimitive(true))
                else -> listOf(JsonPrimitive(-1), JsonPrimitive(16_000_001), JsonPrimitive("1"), JsonPrimitive(1.0), JsonPrimitive(true))
            }
            invalid.forEach { assertNull("$key=$it", diagnostics.copy(values = diagnostics.values + (key to it)).validated()) }
            for (area in listOf("TOOL", "ACCEPTANCE", "GATEWAY", "PROVIDER", "APP", "VOICE")) {
                val other = requireNotNull(capture(ReportFeature.CHAT, "CHAT_FAILURE", "CHAT_FAILED", mapOf("diagnostic_area" to area)).diagnostics)
                assertTrue(other.isValid())
                assertNull(other.copy(values = other.values + (key to valid.first())).validated())
                assertNull(other.copy(omittedFields = listOf(key)).validated())
                assertNull(other.copy(values = other.values + ("incident_capture_site" to JsonPrimitive("CHAT_FLOW_EMPTY_ANSWER"))).validated())
            }
        }
        assertFalse("CHAT_DELIVERY_EVIDENCE_V1" in diagnostics.requiredServiceFeatures())
        assertFalse("CHAT_DELIVERY_EVIDENCE_V1" in diagnostics.copy(omittedFields = listOf("incident_capture_site")).requiredServiceFeatures())
        val siteOnly = diagnostics.copy(values = diagnostics.values + ("incident_capture_site" to JsonPrimitive("CHAT_FLOW_EMPTY_ANSWER")))
        assertTrue(siteOnly.isValid())
        assertTrue("CHAT_DELIVERY_EVIDENCE_V1" in siteOnly.requiredServiceFeatures())
        val omitted = diagnostics.copy(omittedFields = IssueReportIncidentCapsule.chatDeliveryFields.sorted())
        assertTrue(omitted.isValid())
        assertTrue("CHAT_DELIVERY_EVIDENCE_V1" in omitted.requiredServiceFeatures())
    }

    @Test fun protocolRecoveryOutcomeIsClosedAndContainsNoPrivateArguments() {
        val allowed = listOf(
            "TEXT_FALLBACK_EXHAUSTED",
            "TOOL_RETRY_EXHAUSTED",
            "BACKEND_HANDLED_TOOLS",
            "SINGLE_PASS_NOT_RETRYABLE",
            "NO_SAFE_REPAIR"
        )
        for (outcome in allowed) {
            val context = capture(
                ReportFeature.CHAT,
                "CHAT_FAILURE",
                "TOOL_PROTOCOL_INVALID_FRAME",
                mapOf(
                    "diagnostic_area" to "PROVIDER",
                    "provider_failure_code" to "TOOL_PROTOCOL_INVALID_FRAME",
                    "tool_protocol_recovery_outcome" to outcome,
                    "raw_arguments" to "PRIVATE_TOOL_ARGS"
                )
            )
            val diagnostic = requireNotNull(context.diagnostics)
            assertEquals(JsonPrimitive(outcome), diagnostic.values["tool_protocol_recovery_outcome"])
            assertTrue("TOOL_PROTOCOL_FRAME_DIAGNOSTICS_V1" in diagnostic.requiredServiceFeatures())
            assertFalse(report(context).approvedPayload().contains("PRIVATE_TOOL_ARGS"))
        }
        val base = requireNotNull(
            capture(
                ReportFeature.CHAT,
                "CHAT_FAILURE",
                "TOOL_PROTOCOL_INVALID_FRAME",
                mapOf("diagnostic_area" to "PROVIDER")
            ).diagnostics
        )
        for (invalid in listOf("PRIVATE_TOOL_ARGS", "UNKNOWN", "", "tool_retry_exhausted")) {
            assertNull(base.copy(values = base.values + ("tool_protocol_recovery_outcome" to JsonPrimitive(invalid))).validated())
        }
        for (area in listOf("TOOL", "ACCEPTANCE", "GATEWAY", "INCIDENT", "VOICE", "APP")) {
            val other = requireNotNull(
                capture(
                    ReportFeature.CHAT,
                    "CHAT_FAILURE",
                    "TOOL_PROTOCOL_INVALID_FRAME",
                    mapOf("diagnostic_area" to area)
                ).diagnostics
            )
            assertNull(other.copy(values = other.values + ("tool_protocol_recovery_outcome" to JsonPrimitive(allowed.first()))).validated())
        }
    }

    @Test fun claimFreshnessPreservesObservedEmptyAndClosedPredicatesWithoutInventingMissingObservations() {
        val key = "acceptance_claim_freshness_predicates"
        val predicates = listOf("OBSERVATION_TIME_UNAVAILABLE", "OBSERVATION_TIME_FUTURE", "MUTABLE_AGE_EXCEEDED", "MUTABLE_EPOCH_MISMATCH")
        val base = mapOf("diagnostic_area" to "ACCEPTANCE", "failed_stage" to "verification")
        for (observed in (0..4).map { predicates.take(it) } + listOf(predicates.reversed())) {
            val context = capture(
                ReportFeature.CHAT,
                "CHAT_FAILURE",
                "GITHUB_TASK_INCOMPLETE",
                base + mapOf(key to observed, "claim_path" to "private/path", "observed_timestamp" to "private-timestamp", "freshness_predicates" to listOf("private-value"))
            )
            val diagnostics = requireNotNull(context.diagnostics)
            assertEquals("ACCEPTANCE", diagnostics.area)
            assertEquals(JsonArray(observed.map(::JsonPrimitive)), diagnostics.values[key])
            assertTrue("CLAIM_FRESHNESS_EVIDENCE_V1" in diagnostics.requiredServiceFeatures())
            val approved = report(context).approvedPayload()
            assertFalse(approved.contains("private"))
            assertFalse(approved.contains("\"freshness_predicates\""))
            assertFalse(approved.contains("observed_timestamp"))
            assertTrue(IssueReportContext.validDiagnosticsIn(IssueReport.json.parseToJsonElement(approved).jsonObject["context"]))
            assertEquals(approved, IssueReport.json.decodeFromString(IssueReport.serializer(), approved).approvedPayload())
        }
        val unavailable = requireNotNull(capture(ReportFeature.CHAT, "CHAT_FAILURE", "GITHUB_TASK_INCOMPLETE", base).diagnostics)
        assertNull(unavailable.values[key])
        assertFalse(key in unavailable.omittedFields)
        assertFalse("CLAIM_FRESHNESS_EVIDENCE_V1" in unavailable.requiredServiceFeatures())
        val omitted = unavailable.copy(omittedFields = listOf(key))
        assertTrue(omitted.isValid())
        assertTrue("CLAIM_FRESHNESS_EVIDENCE_V1" in omitted.requiredServiceFeatures())
    }

    @Test fun claimFreshnessRejectsDuplicatesOversizedPrivateAndNonAcceptanceEvidence() {
        val key = "acceptance_claim_freshness_predicates"
        val predicate = JsonPrimitive("MUTABLE_AGE_EXCEEDED")
        val diagnostics = requireNotNull(capture(ReportFeature.CHAT, "CHAT_FAILURE", "GITHUB_TASK_INCOMPLETE", mapOf("diagnostic_area" to "ACCEPTANCE")).diagnostics)
        val invalid = listOf(
            JsonNull, JsonPrimitive("MUTABLE_AGE_EXCEEDED"), JsonPrimitive(true), JsonPrimitive(1), JsonObject(emptyMap()),
            JsonArray(listOf(predicate, predicate)), JsonArray(List(5) { predicate }), JsonArray(listOf(JsonPrimitive("private-predicate"))),
            JsonArray(listOf(JsonPrimitive("mutable_age_exceeded"))), JsonArray(listOf(JsonPrimitive(true))), JsonArray(listOf(JsonPrimitive(1))),
            JsonArray(listOf(JsonNull)), JsonArray(listOf(JsonArray(emptyList()))), JsonArray(listOf(JsonObject(emptyMap())))
        )
        for (value in invalid) assertNull(value.toString(), diagnostics.copy(values = diagnostics.values + (key to value)).validated())
        for (area in listOf("TOOL", "INCIDENT", "GATEWAY", "PROVIDER", "APP", "VOICE")) {
            val other = requireNotNull(capture(ReportFeature.CHAT, "CHAT_FAILURE", "CHAT_FAILED", mapOf("diagnostic_area" to area)).diagnostics)
            assertTrue(other.isValid())
            assertNull(other.copy(values = other.values + (key to JsonArray(emptyList()))).validated())
            assertNull(other.copy(values = other.values + (key to JsonArray(listOf(predicate)))).validated())
            assertNull(other.copy(omittedFields = listOf(key)).validated())
        }
    }

    @Test fun changedDevicePrivacyIsReportedAtTheObservedDeliveryBoundary() {
        val fields = mapOf(
            "changed_policy_fields" to listOf("devicePrivacy"),
            "failed_stage" to "delivery",
            "authority_failed_stage" to "delivery",
            "resume_required" to true
        )
        val diagnostics = requireNotNull(capture(ReportFeature.CHAT, "CHAT_FAILURE", "POLICY_STALE", fields).diagnostics)
        assertTrue(diagnostics.isValid())
        assertTrue(IssueReportDiagnostics.DEVICE_PRIVACY_POLICY_FEATURE in diagnostics.requiredServiceFeatures())
        assertEquals(JsonArray(listOf(JsonPrimitive("devicePrivacy"))), diagnostics.values["changed_policy_fields"])
        assertEquals(JsonArray(listOf(JsonPrimitive("PRIVACY"))), diagnostics.values["dispatch_policy_sections"])
        assertEquals(JsonPrimitive("delivery"), diagnostics.values["dispatch_policy_stage"])
        assertEquals(JsonPrimitive("OBSERVED"), diagnostics.values["changed_policy_observation"])
        assertEquals(JsonPrimitive(true), diagnostics.values["dispatch_policy_resume_required"])
    }

    @Test fun dispatchPolicyReportRetainsClosedSectionsAndRequiresCompatibleService() {
        val context = capture(
            ReportFeature.CHAT,
            "CHAT_FAILURE",
            "RECONCILIATION_REQUIRED",
            mapOf(
                "failed_stage" to "tool_dispatch",
                "authority_invalidation_code" to "DISPATCH_POLICY_CHANGED",
                "blocked_stage" to "delivery",
                "changed_policy_fields" to listOf("profile.secretRef", "providerPermissions", "tools", "profile.apiUrl", "private-section"),
                "profile.secretRef" to "PRIVATE_SECRET_VALUE",
                "profile.apiUrl" to "https://PRIVATE_HOST.example/token",
                "resume_required" to true
            )
        )
        val diagnostics = requireNotNull(context.diagnostics)
        assertEquals(JsonArray(listOf("PROFILE", "PERMISSIONS", "TOOLS").map(::JsonPrimitive)), diagnostics.values["dispatch_policy_sections"])
        assertEquals(JsonPrimitive("delivery"), diagnostics.values["dispatch_policy_stage"])
        assertEquals(JsonPrimitive(true), diagnostics.values["dispatch_policy_resume_required"])
        assertEquals(JsonArray(listOf("profile.apiUrl", "profile.secretRef", "providerPermissions", "tools").map(::JsonPrimitive)), diagnostics.values["changed_policy_fields"])
        assertEquals(JsonPrimitive(5), diagnostics.values["changed_policy_field_count"])
        assertEquals(JsonPrimitive(1), diagnostics.values["changed_policy_unknown_count"])
        assertEquals(JsonPrimitive("PARTIAL"), diagnostics.values["changed_policy_observation"])
        assertEquals(setOf(IncidentEpisodeDiagnostics.FEATURE, "DISPATCH_POLICY_DIAGNOSTICS_V1", "CHANGED_POLICY_FIELDS_V1"), diagnostics.requiredServiceFeatures())
        val payload = report(context).approvedPayload()
        assertFalse(payload.contains("PRIVATE_"))
        assertFalse(payload.contains("private-section"))
    }

    @Test fun changedPolicyProjectionKeepsOnlyClosedNamesAndPreciseBoundedCounts() {
        val known = IssueReportIncidentCapsule.policyFieldNames.sorted().take(12)
        val raw = JsonArray(known.map(::JsonPrimitive) + listOf(JsonPrimitive(known.first()), JsonPrimitive("profile.PRIVATE_SCOPE"), JsonPrimitive(7), JsonObject(mapOf("PRIVATE_NAME" to JsonPrimitive("PRIVATE_VALUE")))))
        val context = capture(ReportFeature.TOOLS, "TOOL_RESULT", "DISPATCH_POLICY_CHANGED", mapOf("changed_policy_fields" to raw, "changed_policy_unknown_count" to 999))
        val diagnostics = requireNotNull(context.diagnostics)
        val values = diagnostics.values
        assertEquals(JsonArray(known.take(8).map(::JsonPrimitive)), values["changed_policy_fields"])
        assertEquals(JsonPrimitive(16), values["changed_policy_field_count"])
        assertEquals(JsonPrimitive(1), values["changed_policy_unknown_count"])
        assertEquals(JsonPrimitive(2), values["changed_policy_malformed_count"])
        assertEquals(JsonPrimitive(4), values["changed_policy_omitted_count"])
        assertEquals(JsonPrimitive("PARTIAL"), values["changed_policy_observation"])
        val approved = report(context).approvedPayload()
        assertFalse(approved.contains("PRIVATE_"))
        assertEquals(approved, report(context).approvedPayload())
        assertNull(diagnostics.copy(values = values + ("changed_policy_fields" to JsonArray(listOf(JsonPrimitive("profile.PRIVATE_SCOPE"))))).validated())
        assertNull(diagnostics.copy(values = values + ("changed_policy_observation" to JsonPrimitive("OBSERVED"))).validated())
        assertNull(diagnostics.copy(values = values - "changed_policy_unknown_count").validated())
    }

    @Test fun contextVariantPolicyNameSurvivesWithoutExportingItsValueOrUnknownLookalikes() {
        val field = "githubProfileOverride.contextVariant"
        val known = capture(
            ReportFeature.CHAT,
            "CHAT_FAILURE",
            "DISPATCH_POLICY_CHANGED",
            mapOf("changed_policy_fields" to listOf(field), field to "PRIVATE_CONTEXT_SELECTION")
        )
        val diagnostic = requireNotNull(known.diagnostics)
        assertTrue(diagnostic.isValid())
        assertEquals(JsonArray(listOf(JsonPrimitive(field))), diagnostic.values["changed_policy_fields"])
        assertEquals(JsonPrimitive("OBSERVED"), diagnostic.values["changed_policy_observation"])
        assertEquals(JsonPrimitive(0), diagnostic.values["changed_policy_unknown_count"])
        assertFalse(report(known).approvedPayload().contains("PRIVATE_CONTEXT_SELECTION"))
        assertNull(diagnostic.values["request_replay_allowed"])
        for (unknown in listOf("$field.PRIVATE_SELECTION", "$field=SEMANTIC")) {
            assertNull(IssueReportIncidentCapsule.validValue("changed_policy_fields", JsonArray(listOf(JsonPrimitive(unknown)))))
            val partial = capture(ReportFeature.CHAT, "CHAT_FAILURE", "DISPATCH_POLICY_CHANGED", mapOf("changed_policy_fields" to listOf(field, unknown)))
            val values = requireNotNull(partial.diagnostics).values
            assertEquals(JsonArray(listOf(JsonPrimitive(field))), values["changed_policy_fields"])
            assertEquals(JsonPrimitive(2), values["changed_policy_field_count"])
            assertEquals(JsonPrimitive(1), values["changed_policy_unknown_count"])
            assertEquals(JsonPrimitive("PARTIAL"), values["changed_policy_observation"])
            assertFalse(report(partial).approvedPayload().contains(unknown))
        }
    }

    @Test fun intelligencePolicyNamesFromAuthorityRetainOnlyClosedChangeEvidence() {
        val additions = mapOf(
            "intelligenceLevel" to JsonPrimitive("MAXIMUM_INTELLIGENCE"),
            "nextActionPolicy" to JsonPrimitive("SHADOW"),
            "evidenceElaboration" to JsonPrimitive(false),
            "recoveryConsultConsent" to JsonPrimitive("PRIVATE_RECOVERY_CONSENT"),
            "engineeringTeamConsent" to JsonPrimitive("PRIVATE_TEAM_CONSENT"),
            "recoveryExecutionConsent" to JsonPrimitive("PRIVATE_EXECUTION_CONSENT"),
            "primaryPatchReviewConsent" to JsonPrimitive("PRIVATE_PATCH_REVIEW_CONSENT")
        )
        for ((name, setting) in additions) {
            val field = "githubProfileOverride.$name"
            val after = JsonObject(mapOf("githubProfileOverride" to JsonObject(mapOf(name to setting))))
            val changed = ConfiguredDispatchAuthority.githubOverrideChanges(JsonObject(emptyMap()), after)
            assertEquals(listOf(field), changed)
            val context = capture(
                ReportFeature.CHAT,
                "CHAT_FAILURE",
                "DISPATCH_POLICY_CHANGED",
                mapOf("changed_policy_fields" to changed, field to "PRIVATE_POLICY_VALUE")
            )
            val diagnostic = requireNotNull(context.diagnostics)
            assertTrue(diagnostic.isValid())
            assertEquals(JsonArray(listOf(JsonPrimitive(field))), diagnostic.values["changed_policy_fields"])
            assertEquals(JsonPrimitive("OBSERVED"), diagnostic.values["changed_policy_observation"])
            assertEquals(JsonPrimitive(0), diagnostic.values["changed_policy_unknown_count"])
            assertNull(diagnostic.values[field])
            assertNull(diagnostic.values["request_replay_allowed"])
            val approved = report(context).approvedPayload()
            assertFalse(approved.contains("PRIVATE_"))
            assertFalse(approved.contains("MAXIMUM_INTELLIGENCE"))
            for (unknown in listOf("$field.PRIVATE_SELECTION", "$field=PRIVATE_POLICY_VALUE", name)) {
                assertNull(IssueReportIncidentCapsule.validValue("changed_policy_fields", JsonArray(listOf(JsonPrimitive(unknown)))))
                val partial = capture(ReportFeature.CHAT, "CHAT_FAILURE", "DISPATCH_POLICY_CHANGED", mapOf("changed_policy_fields" to listOf(field, unknown)))
                val values = requireNotNull(partial.diagnostics).values
                assertEquals(JsonArray(listOf(JsonPrimitive(field))), values["changed_policy_fields"])
                assertEquals(JsonPrimitive(2), values["changed_policy_field_count"])
                assertEquals(JsonPrimitive(1), values["changed_policy_unknown_count"])
                assertEquals(JsonPrimitive("PARTIAL"), values["changed_policy_observation"])
                assertFalse(report(partial).approvedPayload().contains("PRIVATE_"))
            }
        }
    }

    @Test fun missingMalformedAndOversizedPolicyEvidenceStayDistinctFromObservedEmptyLists() {
        val missing = requireNotNull(capture(ReportFeature.CHAT, "CHAT_FAILURE", "DISPATCH_POLICY_CHANGED", emptyMap()).diagnostics).values
        assertTrue(missing.keys.none { it.startsWith("changed_policy_") })
        for (raw in listOf(null, "PRIVATE_VALUE", true, JsonPrimitive(7), JsonObject(mapOf("PRIVATE_NAME" to JsonPrimitive("PRIVATE_VALUE"))))) {
            val context = capture(ReportFeature.CHAT, "CHAT_FAILURE", "DISPATCH_POLICY_CHANGED", mapOf("changed_policy_fields" to raw))
            val values = requireNotNull(context.diagnostics).values
            assertEquals(JsonPrimitive("MALFORMED"), values["changed_policy_observation"])
            assertNull(values["changed_policy_fields"])
            assertNull(values["changed_policy_field_count"])
            assertFalse(report(context).approvedPayload().contains("PRIVATE_"))
        }
        val empty = requireNotNull(capture(ReportFeature.CHAT, "CHAT_FAILURE", "DISPATCH_POLICY_CHANGED", mapOf("changed_policy_fields" to emptyList<String>())).diagnostics).values
        assertEquals(JsonPrimitive("OBSERVED"), empty["changed_policy_observation"])
        assertEquals(JsonPrimitive(0), empty["changed_policy_field_count"])
        assertNull(empty["changed_policy_fields"])
        val oversized = requireNotNull(capture(ReportFeature.CHAT, "CHAT_FAILURE", "DISPATCH_POLICY_CHANGED", mapOf("changed_policy_fields" to List(257) { "PRIVATE_VALUE" })).diagnostics).values
        assertEquals(JsonPrimitive("MALFORMED"), oversized["changed_policy_observation"])
        assertEquals(JsonPrimitive(257), oversized["changed_policy_field_count"])
        assertNull(oversized["changed_policy_fields"])
        assertNull(oversized["changed_policy_unknown_count"])
    }

    @Test fun everyKnownPolicyNameSurvivesWithoutChangingAuthorityOrUnknownOutcomeEvidence() {
        assertEquals(91, IssueReportIncidentCapsule.policyFieldNames.size)
        val searchNames = setOf("profileBehavior.webSearch", "profileBehavior.webSearchPresets")
        val crawlerNames = setOf("profileBehavior.crawlerSettingsVersion", "profileBehavior.crawlerIntelligence")
        for (field in IssueReportIncidentCapsule.policyFieldNames) {
            val context = capture(
                ReportFeature.CHAT,
                "CHAT_FAILURE",
                "RECONCILIATION_REQUIRED",
                mapOf("changed_policy_fields" to listOf(field), "requires_reconciliation" to true, "failed_stage" to "tool_dispatch")
            )
            val diagnostic = requireNotNull(context.diagnostics)
            val values = diagnostic.values
            assertEquals(field.startsWith("profileBehavior."), IssueReportDiagnostics.PROFILE_BEHAVIOR_FEATURE in diagnostic.requiredServiceFeatures())
            assertEquals(field in crawlerNames, IssueReportDiagnostics.CRAWLER_POLICY_FEATURE in diagnostic.requiredServiceFeatures())
            assertEquals(field in searchNames, IssueReportDiagnostics.WEB_SEARCH_POLICY_FEATURE in diagnostic.requiredServiceFeatures())
            assertEquals(JsonArray(listOf(JsonPrimitive(field))), values["changed_policy_fields"])
            assertEquals(JsonPrimitive("OBSERVED"), values["changed_policy_observation"])
            assertEquals(true, context.requiresReconciliation)
            assertNull(context.dispatched)
            assertNull(context.retryable)
            assertNull(context.remoteAcceptance)
            assertNull(values["request_replay_allowed"])
            assertNull(IssueReportIncidentCapsule.identity(context, "RECONCILIATION_REQUIRED"))
        }
    }

    @Test fun caughtExceptionRetainsBoundedOriginEvidenceWithoutInventingFailurePhase() {
        val error = IllegalStateException("private-message https://private.example/token", java.io.IOException("private-inner"))
        error.stackTrace = arrayOf(StackTraceElement("dev.chungjungsoo.gptmobile.data.repository.ChatRepositoryImpl", "completeChat", "private-file", 2591))
        error.cause!!.stackTrace = arrayOf(StackTraceElement("outside.private.Package", "privateMethod", "private-file", 99))
        val observed = IssueReportIncidentCapsule.exceptionFields(error, IssueReportIncidentCapsule.ExceptionCaptureSite.CHAT_REPOSITORY_TERMINAL_CATCH)
        val context = capture(ReportFeature.CHAT, "CHAT_FAILURE", "CHAT_FAILED", observed + mapOf("run_id" to "private-run", "provider_kind" to "OPENROUTER"))
        val values = requireNotNull(context.diagnostics).values
        assertEquals(JsonPrimitive("CHAT_REPOSITORY_TERMINAL_CATCH"), values["incident_capture_site"])
        assertEquals(JsonPrimitive("CAPTURE_BOUNDARY_ONLY"), values["incident_phase_provenance"])
        assertEquals(JsonPrimitive("unknown"), values["incident_phase"])
        assertEquals(
            JsonArray(listOf("java.lang.IllegalStateException", "java.io.IOException").map { JsonPrimitive(requireNotNull(IssueReportContext.identifierHash("exception-type", it))) }),
            values["exception_type_hashes"]
        )
        assertEquals(
            IssueReportContext.fromFields("EXCEPTION", occurredAtMillis = time).withException("IllegalStateException", listOf("dev.chungjungsoo.gptmobile.data.repository.ChatRepositoryImpl.completeChat:2591")).exceptionFingerprint,
            context.exceptionFingerprint
        )
        assertNull(context.stage)
        assertNull(context.httpStatus)
        assertNull(context.dispatched)
        assertNull(context.remoteAcceptance)
        assertNull(context.retryable)
        assertNull(context.invocationIdHash)
        assertNull(IssueReportIncidentCapsule.identity(context, "CHAT_FAILED"))
        val approved = report(context).approvedPayload()
        assertFalse(approved.contains("private"))
        assertFalse(approved.contains("IllegalStateException"))
        assertFalse(approved.contains("ChatRepositoryImpl.completeChat"))
        assertFalse(approved.contains("cause_types"))
        assertEquals(approved, report(context).approvedPayload())
    }

    @Test fun newCaptureBoundariesPreserveTheObservedSiteWithoutInventingAThrowableOrDispatch() {
        for (site in listOf(IssueReportIncidentCapsule.ExceptionCaptureSite.PROVIDER_ADAPTER_STREAM_CATCH, IssueReportIncidentCapsule.ExceptionCaptureSite.CHAT_REPOSITORY_ERROR_VALUE)) {
            val observed = IssueReportIncidentCapsule.boundaryFields(site)
            assertEquals(setOf("incident_capture_site", "incident_phase_provenance"), observed.keys)
            val context = capture(ReportFeature.CHAT, "CHAT_FAILURE", "CHAT_FAILED", observed)
            val diagnostic = requireNotNull(context.diagnostics)
            assertEquals(JsonPrimitive(site.name), diagnostic.values["incident_capture_site"])
            assertEquals(JsonPrimitive("CAPTURE_BOUNDARY_ONLY"), diagnostic.values["incident_phase_provenance"])
            assertEquals(JsonPrimitive("unknown"), diagnostic.values["incident_phase"])
            assertEquals(setOf(IncidentEpisodeDiagnostics.FEATURE, "CAPTURE_BOUNDARY_EVIDENCE_V1"), diagnostic.requiredServiceFeatures())
            assertNull(context.exceptionFingerprint)
            assertNull(diagnostic.values["exception_type_hashes"])
            assertNull(context.stage)
            assertNull(context.dispatched)
            assertNull(context.retryable)
            assertNull(context.remoteAcceptance)
            val approved = report(context).withCapturedException(observed).approvedPayload()
            assertFalse(approved.contains("errorType"))
            assertTrue(IssueReportContext.validDiagnosticsIn(IssueReport.json.parseToJsonElement(approved).jsonObject["context"]))
        }
    }

    @Test fun legacyCaptureVocabularyDoesNotRequireTheAdditiveHostedCapability() {
        for (site in listOf(IssueReportIncidentCapsule.ExceptionCaptureSite.CHAT_REPOSITORY_TERMINAL_CATCH, IssueReportIncidentCapsule.ExceptionCaptureSite.CHAT_REPOSITORY_PREFLIGHT, IssueReportIncidentCapsule.ExceptionCaptureSite.OPENAI_ADAPTER_STREAM_CATCH)) {
            val context = capture(ReportFeature.CHAT, "CHAT_FAILURE", "CHAT_FAILED", IssueReportIncidentCapsule.boundaryFields(site))
            assertFalse("CAPTURE_BOUNDARY_EVIDENCE_V1" in requireNotNull(context.diagnostics).requiredServiceFeatures())
        }
    }

    @Test fun exceptionObservationRejectsOpenCaptureNamesAndMalformedFingerprints() {
        val observed = IssueReportIncidentCapsule.exceptionFields(IllegalArgumentException("private"), IssueReportIncidentCapsule.ExceptionCaptureSite.OPENAI_ADAPTER_STREAM_CATCH)
        val context = capture(ReportFeature.CHAT, "CHAT_FAILURE", "CHAT_FAILED", observed)
        val diagnostic = requireNotNull(context.diagnostics)
        assertNull(diagnostic.copy(values = diagnostic.values + ("incident_capture_site" to JsonPrimitive("private-site"))).validated())
        assertNull(diagnostic.copy(values = diagnostic.values + ("incident_phase_provenance" to JsonPrimitive("ASSUMED_PROVIDER_DISPATCH"))).validated())
        assertNull(IssueReportContext.fromFields("CHAT_FAILURE", mapOf("exception_fingerprint" to "private-stack")).exceptionFingerprint)
        val changed = IllegalArgumentException("private-changed-message").also { it.stackTrace = emptyArray() }
        val same = IllegalArgumentException("private-different-message").also { it.stackTrace = emptyArray() }
        assertEquals(IssueReportContext.exceptionFingerprint(changed), IssueReportContext.exceptionFingerprint(same))
    }

    @Test fun genericChatFailureStatesMissingEvidenceWithoutInventingProviderPhaseOrReplay() {
        val context = capture(ReportFeature.CHAT, "CHAT_FAILURE", "CHAT_FAILED", mapOf("run_id" to "private-run", "provider" to "OPENROUTER", "message" to "private-message", "token" to "private-token"))
        val values = requireNotNull(context.diagnostics).values
        assertEquals(7, context.schemaVersion)
        assertEquals(JsonPrimitive("unknown"), values["incident_phase"])
        assertEquals(JsonPrimitive("UNAVAILABLE"), values["causal_provenance"])
        assertEquals(JsonPrimitive("CAUSAL_EVIDENCE_UNAVAILABLE"), values["incident_evidence_status"])
        assertNull(context.stage)
        assertNull(context.dispatched)
        assertNull(context.retryable)
        assertNull(values["request_replay_allowed"])
        assertNull(IssueReportIncidentCapsule.identity(context, "CHAT_FAILED"))
        assertFalse(report(context).approvedPayload().contains("private"))
    }

    @Test fun sameAuthorizationGateKeepsOneCausalIdentityAcrossProjectionsAndRunBoundaries() {
        val permission = "a".repeat(64)
        val gate = mapOf("run_id" to "run-one", "causal_id" to "blocked-call", "causal_provenance" to "TOOL_CALL", "causal_failure_code" to "PERMISSION_DENIED", "tool_permission_revision_hash" to permission)
        val tool = capture(ReportFeature.TOOLS, "TOOL_RESULT", "PERMISSION_DENIED", gate + ("phase" to "tool_execution"))
        val chat = capture(ReportFeature.CHAT, "CHAT_FAILURE", "CHAT_FAILED", gate)
        assertEquals(JsonPrimitive(permission), requireNotNull(tool.diagnostics).values["tool_permission_revision_hash"])
        assertEquals(IssueReportIncidentCapsule.identity(tool, "PERMISSION_DENIED"), IssueReportIncidentCapsule.identity(chat, "CHAT_FAILED"))
        assertNotEquals(IssueReportIncidentCapsule.identity(chat, "CHAT_FAILED"), IssueReportIncidentCapsule.identity(capture(ReportFeature.CHAT, "CHAT_FAILURE", "CHAT_FAILED", gate + ("run_id" to "run-two")), "CHAT_FAILED"))
        assertNull(capture(ReportFeature.TOOLS, "TOOL_RESULT", "PERMISSION_DENIED", gate + ("tool_permission_revision_hash" to "private permission text")).diagnostics?.values?.get("tool_permission_revision_hash"))
    }

    @Test fun exactPropagatedToolCauseJoinsLayersButDifferentCallsRunsAndMissingIdsDoNot() {
        val fields = mapOf("run_id" to "run-one", "call_id" to "call-one", "phase" to "tool_execution")
        val tool = capture(ReportFeature.TOOLS, "TOOL_RESULT", "GITHUB_VALIDATION_FAILED", fields)
        val propagated = mapOf("run_id" to "run-one", "causal_id" to "call-one", "causal_provenance" to "TOOL_CALL", "causal_failure_code" to "GITHUB_VALIDATION_FAILED", "failed_stage" to "review_comparison")
        val chat = capture(ReportFeature.CHAT, "CHAT_FAILURE", "CHAT_FAILED", propagated)
        val identity = IssueReportIncidentCapsule.identity(tool, "GITHUB_VALIDATION_FAILED")
        assertEquals(identity, IssueReportIncidentCapsule.identity(chat, "CHAT_FAILED"))
        assertNotEquals(identity, IssueReportIncidentCapsule.identity(capture(ReportFeature.CHAT, "CHAT_FAILURE", "CHAT_FAILED", propagated + ("run_id" to "run-two")), "CHAT_FAILED"))
        assertNotEquals(identity, IssueReportIncidentCapsule.identity(capture(ReportFeature.CHAT, "CHAT_FAILURE", "CHAT_FAILED", propagated + ("causal_id" to "call-two")), "CHAT_FAILED"))
        assertNull(IssueReportIncidentCapsule.identity(capture(ReportFeature.CHAT, "CHAT_FAILURE", "CHAT_FAILED", propagated - "causal_id"), "CHAT_FAILED"))
        val approved = report(tool).approvedPayload()
        capture(ReportFeature.CHAT, "CHAT_FAILURE", "CHAT_FAILED", propagated + ("http_status" to 422))
        assertEquals(approved, report(tool).approvedPayload())
    }

    @Test fun localRecoveryKeepsHistorical429SeparateFromItsCurrentRefusalAndObservedScheduling() {
        val context = capture(
            ReportFeature.CHAT,
            "CHAT_FAILURE",
            "CHAT_FAILED",
            mapOf(
                "run_id" to "private-run", "failure_origin" to "local_recovery", "recovery_code" to "PROVIDER_WAIT_EVIDENCE_UNAVAILABLE", "failed_stage" to "lifecycle",
                "original_interruption" to mapOf("code" to "429", "details" to mapOf("http_status" to 429, "message" to "private provider response")),
                "provider_wait_state" to "CHECKPOINT_UNAVAILABLE", "recovery_observation" to "TERMINAL", "provider_wait_persisted" to false, "recovery_authority" to "UNVERIFIED"
            )
        )
        assertEquals("PROVIDER_RATE_LIMITED", context.originalFailureCode)
        assertEquals(429, context.originalHttpStatus)
        assertNull(context.httpStatus)
        assertEquals("PROVIDER_WAIT_EVIDENCE_UNAVAILABLE", context.reasonCode)
        val values = requireNotNull(context.diagnostics).values
        assertEquals(JsonPrimitive("LOCAL_RECOVERY"), values["incident_origin"])
        assertEquals(JsonPrimitive(false), values["provider_wait_persisted"])
        assertNull(values["request_replay_allowed"])
        assertFalse(report(context).approvedPayload().contains("private"))
    }

    @Test fun publicToolValidationKeepsOnlyClosedNamesTypesAndHashesAndRejectsMalformedShapes() {
        val hash = "a".repeat(64)
        val context = capture(
            ReportFeature.TOOLS,
            "TOOL_RESULT",
            "INVALID_ARGUMENTS",
            mapOf(
                "run_id" to "private-run", "call_id" to "private-call", "phase" to "tool_precheck", "native_tool_action" to "create",
                "validation_field_names" to listOf("issue_number"), "validation_path_hashes" to listOf(hash), "unknown_field_hashes" to listOf(hash), "unknown_field_count" to 1,
                "argument_field_names" to listOf("action", "issue_number"), "argument_field_types" to listOf("STRING", "STRING"),
                "saved_view_owner_operation" to "github_issue", "saved_view_scope_hash" to hash, "saved_view_cursor_issued" to true,
                "github_error_resources" to listOf("PullRequest"), "github_error_fields" to listOf("head"), "github_error_codes" to listOf("invalid"),
                "private_raw_arguments" to "private-title", "resolved_argument_field_names" to listOf("private_field"), "resolved_argument_field_types" to listOf("STRING")
            )
        )
        val diagnostics = requireNotNull(context.diagnostics)
        assertEquals(JsonPrimitive("create"), diagnostics.values["native_tool_action"])
        assertEquals(JsonArray(listOf(JsonPrimitive("issue_number"))), diagnostics.values["validation_field_names"])
        assertNull(diagnostics.values["resolved_argument_field_names"])
        assertNull(diagnostics.values["resolved_argument_field_types"])
        assertFalse(report(context).approvedPayload().contains("private"))
        assertNull(diagnostics.copy(values = diagnostics.values + ("github_error_fields" to JsonArray(listOf(JsonPrimitive("private-secret"))))).validated())
        assertNull(diagnostics.copy(values = diagnostics.values + ("request_body" to JsonPrimitive("private-body"))).validated())
    }

    @Test fun sourceDigestValidationReportsItsFieldAndTypeWithoutItsValue() {
        val context = capture(
            ReportFeature.TOOLS,
            "TOOL_RESULT",
            "INVALID_ARGUMENTS",
            mapOf(
                "phase" to "tool_precheck",
                "native_tool_action" to "logs",
                "validation_field_names" to listOf("expected_source_sha256"),
                "argument_field_names" to listOf("action", "expected_source_sha256"),
                "argument_field_types" to listOf("STRING", "STRING"),
                "expected_source_sha256" to "private-invalid-value"
            )
        )
        val diagnostics = requireNotNull(context.diagnostics)
        assertEquals(JsonArray(listOf(JsonPrimitive("expected_source_sha256"))), diagnostics.values["validation_field_names"])
        assertEquals(JsonArray(listOf(JsonPrimitive("STRING"), JsonPrimitive("STRING"))), diagnostics.values["argument_field_types"])
        assertNull(diagnostics.values["expected_source_sha256"])
        assertFalse(report(context).approvedPayload().contains("private-invalid-value"))
    }

    @Test fun crowdedReadOnlyReportKeepsSeparateMissingLinksWithinTheApprovalBudget() {
        // Same pressure as #4469 with synthetic IDs. A generic blocker repeated three
        // times should not leave a single identifiable criterion in this report.
        val hash = "a".repeat(64)
        val ids = listOf("b", "c", "d").map { it.repeat(64) }
        val fields = mapOf(
            "diagnostic_area" to "ACCEPTANCE", "run_id_hash" to hash, "checkpoint_hash" to hash,
            "task_kind" to "READ_ONLY", "acceptance_evaluator_branch" to "INFORMATIONAL_CLAIMS", "acceptance_mismatch" to "NO_MATCHING_CLAIMS",
            "eligible_receipt_count" to 0, "excluded_receipt_count" to 0, "receipt_count_scope" to "LINKED_CRITERION_EVIDENCE",
            "unmet_criterion_id_hashes" to ids, "unmet_criterion_reason_hashes" to List(3) { hash },
            "unmet_criterion_categories" to List(3) { "CI_OBSERVATION" }, "unmet_criterion_states" to List(3) { "NOT_TESTED" },
            "unmet_criterion_blockers" to List(3) { "MATCHING_EVIDENCE_MISSING" }, "unmet_criterion_count" to 3, "unmet_criterion_omitted_count" to 0,
            "unmet_requirement_count" to 3, "unmet_capability_count" to 0, "used_calls" to 0, "verification_reserve" to 0, "unresolved_outcomes" to 0
        )
        val small = requireNotNull(IssueReportDiagnostics.fromFields("CHAT_FAILURE", fields, time))
        assertTrue(small.omittedFields.isEmpty())
        assertEquals(JsonArray(ids.map(::JsonPrimitive)), small.values["unmet_criterion_id_hashes"])
        val incident = fields + mapOf(
            "acceptance_publication_source" to "CLAIM_EXTRACTION", "acceptance_extraction_observation" to "COMPLETED", "acceptance_draft_state" to "PRESENT",
            "acceptance_publication_entry" to "RETAINED_OBSERVATIONS", "acceptance_extraction_planned_batches" to 1, "acceptance_receipt_snapshot_count" to 15,
            "acceptance_claim_count" to 7, "acceptance_verified_claim_count" to 5, "acceptance_unmeasured_claim_count" to 1,
            "acceptance_approval_blocked_total" to 0, "acceptance_input_blocked_total" to 0, "acceptance_live_blocked_total" to 0, "acceptance_continuation_blocked_total" to 0,
            "acceptance_unresolved_claim_count" to 0, "acceptance_failed_operation_count" to 0, "acceptance_evidence_scope" to "RETAINED_VERDICT",
            "failed_event_provider_text_seen" to false, "failed_event_answer_emitted" to true, "failed_event_code_present" to true,
            "failed_event_invocation_present" to false, "failed_event_details_present" to true, "incident_phase" to "unknown",
            "incident_capture_site" to "AGENT_FAILED_EVENT", "incident_phase_provenance" to "CAPTURE_BOUNDARY_ONLY", "causal_provenance" to "UNAVAILABLE",
            "causal_failure_code" to "GITHUB_TASK_INCOMPLETE", "incident_evidence_status" to "CAUSAL_EVIDENCE_UNAVAILABLE", "incident_origin" to "ACCEPTANCE",
            "recovery_observation" to "UNOBSERVED", "incident_process_session_hash" to hash, "incident_recurrence_group_hash" to hash, "incident_episode_basis" to "UNAVAILABLE",
            "observed_capability_pass_count" to 0, "qualification_downgrade_count" to 0, "required_capability_count" to 0, "verified_capability_count" to 0,
            "blocked_capability_count" to 0, "untested_capability_count" to 0, "acceptance_claim_freshness_predicates" to emptyList<String>(),
            "acceptance_applicability" to "REQUIRED", "acceptance_contract_state" to "RETAINED", "acceptance_plan_state" to "DEFINED",
            "acceptance_extraction_state" to "COMPLETED", "acceptance_coverage_state" to "RECEIPTS_RETAINED", "acceptance_empty_reason" to "CRITERIA_PRESENT",
            "acceptance_original_failure_present" to true
        )
        val report = requireNotNull(IssueReportDiagnostics.fromFields("CHAT_FAILURE", incident, time))
        val retained = (report.values.getValue("unmet_criterion_id_hashes") as JsonArray).size
        assertTrue(retained >= 2)
        for (key in listOf("unmet_criterion_id_hashes", "unmet_criterion_states", "unmet_criterion_categories")) {
            assertEquals(JsonArray((small.values.getValue(key) as JsonArray).take(retained)), report.values[key])
        }
        assertEquals(JsonPrimitive(3 - retained), report.values["unmet_criterion_omitted_count"])
        assertEquals(JsonPrimitive(hash), report.values["checkpoint_hash"])
        assertEquals(JsonPrimitive("NO_MATCHING_CLAIMS"), report.values["acceptance_mismatch"])
        for (key in listOf("unmet_criterion_reason_hashes", "unmet_criterion_blockers")) {
            assertEquals(key !in report.values, key in report.omittedFields)
        }
        val encoded = IssueReport.json.encodeToJsonElement(IssueReportDiagnostics.serializer(), report)
        assertTrue(encoded.toString().encodeToByteArray().size <= IssueReportDiagnostics.MAX_BYTES)
        assertEquals(report, IssueReportDiagnostics.fromJson(encoded))

        val blocked = incident + ("unmet_criterion_blockers" to List(3) { "WORKFLOW_RUN_OR_JOB_REQUIRED" })
        val specific = requireNotNull(IssueReportDiagnostics.fromFields("CHAT_FAILURE", blocked, time))
        assertEquals(JsonPrimitive("WORKFLOW_RUN_OR_JOB_REQUIRED"), (specific.values.getValue("unmet_criterion_blockers") as JsonArray).first())
    }

    @Test fun constrainedAcceptanceReportKeepsDifferentBlockersAheadOfReasonHashes() {
        val context = capture(
            ReportFeature.CHAT,
            "CHAT_FAILURE",
            "GITHUB_TASK_INCOMPLETE",
            mapOf(
                "diagnostic_area" to "ACCEPTANCE", "run_id" to "private-run", "failed_stage" to "acceptance_verification", "checkpoint_hash" to "a".repeat(64),
                "unmet_criterion_id_hashes" to List(8) { "b".repeat(64) }, "unmet_criterion_reason_hashes" to List(8) { "c".repeat(64) },
                "unmet_criterion_categories" to List(8) { "BUILD_REVISION_BINDING" }, "unmet_criterion_states" to List(8) { "NOT_TESTED" },
                "unmet_criterion_blockers" to List(8) { if (it == 0) "REPOSITORY_INPUT_REQUIRED" else "WORKFLOW_RUN_OR_JOB_REQUIRED" }, "unmet_criterion_count" to 11, "unmet_criterion_omitted_count" to 3,
                "evidence_ref_hashes" to List(8) { "d".repeat(64) },
                "effective_call_limit" to 256, "used_calls" to 82, "remaining_calls" to 174, "pending_continuations" to 16,
                "required_capability_count" to 53, "verified_capability_count" to 44, "blocked_capability_count" to 2, "untested_capability_count" to 7,
                "acceptance_capability_scope" to "FULL_CATALOG", "acceptance_pagination_mode" to "COMPLETE_INVENTORY_REQUESTED",
                "changed_policy_fields" to IssueReportIncidentCapsule.policyFieldNames.toList()
            )
        )
        val snapshot = requireNotNull(context.diagnostics)
        val ids = snapshot.values.getValue("unmet_criterion_id_hashes") as JsonArray
        val blockers = snapshot.values.getValue("unmet_criterion_blockers") as JsonArray
        assertTrue("unmet_criterion_reason_hashes" in snapshot.omittedFields)
        assertFalse("unmet_criterion_reason_hashes" in snapshot.values)
        assertEquals(2, blockers.distinct().size)
        assertEquals(ids.size, blockers.size)
        assertEquals(JsonPrimitive(11 - ids.size), snapshot.values["unmet_criterion_omitted_count"])
        assertTrue(snapshot.isValid())
        assertTrue(report(context).approvedPayload().encodeToByteArray().size <= IssueReport.MAX_PAYLOAD_BYTES)
    }

    @Test fun boundedAcceptanceCapsuleKeepsAnAlignedSampleAndHonestOmissionCount() {
        val context = capture(
            ReportFeature.CHAT,
            "CHAT_FAILURE",
            "GITHUB_TASK_INCOMPLETE",
            mapOf(
                "diagnostic_area" to "ACCEPTANCE", "run_id" to "private-run", "failed_stage" to "acceptance_verification", "checkpoint_hash" to "a".repeat(64),
                "unmet_criterion_id_hashes" to List(8) { "b".repeat(64) }, "unmet_criterion_reason_hashes" to List(8) { "c".repeat(64) },
                "unmet_criterion_categories" to List(8) { "BUILD_REVISION_BINDING" }, "unmet_criterion_states" to List(8) { "NOT_TESTED" },
                "unmet_criterion_blockers" to List(8) { "WORKFLOW_RUN_OR_JOB_REQUIRED" }, "unmet_criterion_count" to 11, "unmet_criterion_omitted_count" to 3,
                "evidence_ref_hashes" to List(8) { "d".repeat(64) },
                "effective_call_limit" to 256, "used_calls" to 82, "remaining_calls" to 174, "pending_continuations" to 16,
                "required_capability_count" to 53, "verified_capability_count" to 44, "blocked_capability_count" to 2, "untested_capability_count" to 7,
                "acceptance_capability_scope" to "FULL_CATALOG", "acceptance_pagination_mode" to "COMPLETE_INVENTORY_REQUESTED",
                "changed_policy_fields" to IssueReportIncidentCapsule.policyFieldNames.toList()
            )
        )
        val snapshot = requireNotNull(context.diagnostics)
        val retained = (snapshot.values.getValue("unmet_criterion_id_hashes") as JsonArray).size
        assertTrue(retained in 1..7)
        assertEquals(retained, (snapshot.values.getValue("unmet_criterion_states") as JsonArray).size)
        assertEquals(JsonPrimitive(11 - retained), snapshot.values["unmet_criterion_omitted_count"])
        val policyCount = IssueReportIncidentCapsule.policyFieldNames.size
        val retainedPolicyCount = (snapshot.values["changed_policy_fields"] as JsonArray).size
        assertEquals(8, retainedPolicyCount)
        assertEquals(JsonPrimitive(policyCount), snapshot.values["changed_policy_field_count"])
        assertEquals(JsonPrimitive(policyCount - retainedPolicyCount), snapshot.values["changed_policy_omitted_count"])
        assertEquals(JsonPrimitive("FULL_CATALOG"), snapshot.values["acceptance_capability_scope"])
        assertEquals(JsonPrimitive("COMPLETE_INVENTORY_REQUESTED"), snapshot.values["acceptance_pagination_mode"])
        assertTrue("ACCEPTANCE_SCOPE_EVIDENCE_V1" in snapshot.requiredServiceFeatures())
        assertFalse("acceptance_capability_scope" in snapshot.omittedFields)
        assertFalse("acceptance_pagination_mode" in snapshot.omittedFields)
        assertTrue(snapshot.isValid())
        assertTrue(IssueReport.json.encodeToString(IssueReportDiagnostics.serializer(), snapshot).encodeToByteArray().size <= IssueReportDiagnostics.MAX_BYTES)
        assertTrue(report(context).approvedPayload().encodeToByteArray().size <= IssueReport.MAX_PAYLOAD_BYTES)
    }

    @Test fun newCapsuleCannotBeSmuggledIntoAnOldSchemaAndLegacyApprovedBytesStayIdentical() {
        val context = capture(ReportFeature.CHAT, "CHAT_FAILURE", "CHAT_FAILED", emptyMap())
        val encoded = IssueReport.json.encodeToJsonElement(IssueReportContext.serializer(), context) as JsonObject
        assertTrue(IssueReportContext.validDiagnosticsIn(encoded))
        assertFalse(IssueReportContext.validDiagnosticsIn(JsonObject(encoded + ("schemaVersion" to JsonPrimitive(6)))))
        val legacy = report(IssueReportContext.fromFields("CHAT_FAILURE", mapOf("provider" to "OPENROUTER"), time)).approvedPayload()
        assertEquals(legacy, IssueReport.json.decodeFromString(IssueReport.serializer(), legacy).approvedPayload())
        assertFalse(legacy.contains("incident_phase"))
        assertEquals("GITHUB_VALIDATION_FAILED", IssueReportCodes.toolResult("GITHUB_PR_VALIDATION_FAILED"))
    }

    @Test fun providerRejectionAndPrivacyEvidenceRemainTypedAndBoundedWithoutRawPayloadOrPolicyChanges() {
        val context = capture(
            ReportFeature.CHAT,
            "CHAT_FAILURE",
            "REQUEST_REJECTED",
            mapOf(
                "diagnostic_area" to "PROVIDER", "run_id" to "private-run", "failed_stage" to "model_invocation", "http_status" to 410,
                "provider_rejection_category" to "GONE", "provider_error_type_hash" to "a".repeat(64), "provider_parameter" to "max_tokens", "payload_contract" to "ANTHROPIC_MESSAGES",
                "privacy_catalog_entries" to 8, "privacy_model_endpoint_count" to 2, "privacy_compatible_endpoint_count" to 0, "privacy_allowlist_excluded_count" to 2,
                "privacy_metadata_age_ms" to 3000L, "privacy_blockers" to listOf("PROVIDER_ALLOWLIST"), "raw_provider_error" to "private response"
            )
        )
        val values = requireNotNull(context.diagnostics).values
        assertEquals(JsonPrimitive("GONE"), values["provider_rejection_category"])
        assertEquals(JsonPrimitive(0), values["privacy_compatible_endpoint_count"])
        assertNull(values["privacy_fallbacks_allowed"])
        assertNull(values["request_replay_allowed"])
        assertFalse(report(context).approvedPayload().contains("private"))
        assertNull(IssueReportIncidentCapsule.validValue("provider_parameter", JsonPrimitive("private-parameter")))
        assertNull(IssueReportIncidentCapsule.validValue("privacy_blockers", JsonArray(List(5) { JsonPrimitive("PROVIDER_ALLOWLIST") })))
    }

    @Test fun claimExtractionReportRetainsClosedFailureEvidenceWithoutProviderOutput() {
        val context = capture(
            ReportFeature.CHAT,
            "CHAT_FAILURE",
            "GITHUB_TASK_INCOMPLETE",
            mapOf(
                "diagnostic_area" to "PROVIDER",
                "failed_stage" to "claim_extraction",
                "claim_extraction_failure_kind" to "SCHEMA_REJECTED",
                "claim_extraction_validation_stage" to "CLAIM_RECORD",
                "claim_extraction_response_characters" to 1024,
                "claim_extraction_max_claims" to 2,
                "claim_extraction_completed" to true,
                "raw_model_response" to "private-response-token"
            )
        )
        val values = requireNotNull(context.diagnostics).values
        assertEquals(JsonPrimitive("SCHEMA_REJECTED"), values["claim_extraction_failure_kind"])
        assertEquals(JsonPrimitive("CLAIM_RECORD"), values["claim_extraction_validation_stage"])
        assertEquals(JsonPrimitive(1024), values["claim_extraction_response_characters"])
        assertEquals(JsonPrimitive(2), values["claim_extraction_max_claims"])
        assertEquals(JsonPrimitive(true), values["claim_extraction_completed"])
        assertFalse(report(context).approvedPayload().contains("private-response-token"))
        assertNull(IssueReportIncidentCapsule.validValue("claim_extraction_failure_kind", JsonPrimitive("private-response-token")))
        assertNull(IssueReportIncidentCapsule.validValue("claim_extraction_max_claims", JsonPrimitive(-1)))
        assertNull(
            capture(
                ReportFeature.TOOLS,
                "TOOL_RESULT",
                "INVALID_ARGUMENTS",
                mapOf("diagnostic_area" to "TOOL", "claim_extraction_failure_kind" to "SCHEMA_REJECTED")
            ).diagnostics?.values?.get("claim_extraction_failure_kind")
        )
    }

    @Test fun everyClaimValidationStageSurvivesApprovedDiagnosticsWithoutAdmittingRawOutput() {
        val stages = setOf("CLAIM_LIST", "CLAIM_COUNT", "CLAIM_RECORD", "REQUIREMENT_MAP", "REQUIREMENT_IDS", "CLAIM_INDEXES", "CRITERION_MAPPING", "RECOMMENDATION_MAPPING", "ACCEPTANCE_MAP", "ACCEPTANCE_RECEIPTS", "QUESTIONS")
        assertEquals(stages, dev.chungjungsoo.gptmobile.data.github.GitHubClaimBatches.validationStages)
        for (stage in stages) {
            val context = capture(
                ReportFeature.CHAT,
                "CHAT_FAILURE",
                "GITHUB_TASK_INCOMPLETE",
                mapOf(
                    "diagnostic_area" to "PROVIDER",
                    "failed_stage" to "claim_extraction",
                    "claim_extraction_failure_kind" to "SCHEMA_REJECTED",
                    "claim_extraction_validation_stage" to stage,
                    "raw_model_response" to "private-response-token"
                )
            )
            assertEquals(stage, JsonPrimitive(stage), requireNotNull(context.diagnostics).values["claim_extraction_validation_stage"])
            val features = requireNotNull(context.diagnostics).requiredServiceFeatures()
            assertTrue("GITHUB_VALIDATION_CONTEXT_V1" in features)
            assertEquals(stage in IssueReportIncidentCapsule.claimRepairStages, IssueReportIncidentCapsule.CLAIM_REPAIR_FEATURE in features)
            val approved = report(context).approvedPayload()
            assertTrue(stage, approved.contains("\"claim_extraction_validation_stage\":\"$stage\""))
            assertFalse(approved.contains("private-response-token"))
        }
        for (invalid in listOf(
            JsonPrimitive("private-response-token"),
            JsonPrimitive("REQUIREMENT_IDS: private-response-token"),
            JsonPrimitive(1),
            JsonPrimitive(true),
            JsonNull,
            JsonArray(listOf(JsonPrimitive("REQUIREMENT_IDS"))),
            buildJsonObject { put("stage", "REQUIREMENT_IDS") }
        )) {
            assertNull(IssueReportIncidentCapsule.validValue("claim_extraction_validation_stage", invalid))
        }
    }

    @Test fun chatAcceptanceCanReportTheSharedBudgetWithoutClaimingToolDispatch() {
        val context = capture(
            ReportFeature.CHAT,
            "CHAT_FAILURE",
            "CHAT_FAILED",
            mapOf("failed_stage" to "acceptance_verification", "reason_code" to "COMBINED_BUDGET_EXHAUSTED")
        )
        val encoded = IssueReport.json.encodeToJsonElement(IssueReportContext.serializer(), context).jsonObject
        assertEquals("COMBINED_BUDGET_EXHAUSTED", context.reasonCode)
        assertTrue(IssueReportContext.validDiagnosticsIn(encoded))
        assertFalse(IssueReportContext.validDiagnosticsIn(JsonObject(encoded + ("stage" to JsonPrimitive("tool_precheck")))))
    }

    @Test fun toolPrecheckReportsSafeSchemaReasonsAndCopilotActionsWithoutPrivateArguments() {
        val reasons = listOf(
            "TOOL_ARGUMENT_SCHEMA_REJECTED",
            "TOOL_ARGUMENT_CONSTRAINT_REJECTED",
            "SAVED_VIEW_CURSOR_MALFORMED",
            "SAVED_VIEW_CONTEXT_MISMATCH"
        )
        for (reason in reasons) {
            val context = capture(
                ReportFeature.TOOLS,
                "TOOL_RESULT",
                "INVALID_ARGUMENTS",
                mapOf(
                    "diagnostic_area" to "TOOL",
                    "failed_stage" to "tool_precheck",
                    "dispatched" to false,
                    "requires_reconciliation" to false,
                    "operation" to "github_pr",
                    "reason_code" to reason,
                    "tool_reason_code" to reason.takeIf {
                        it in setOf("TOOL_ARGUMENT_SCHEMA_REJECTED", "TOOL_ARGUMENT_CONSTRAINT_REJECTED", "SAVED_VIEW_CONTEXT_MISMATCH")
                    },
                    "secret_args" to "private-GitHub-token"
                )
            )
            assertEquals(reason, context.reasonCode)
            assertTrue(requireNotNull(context.diagnostics).isValid())
            val approved = report(context).approvedPayload()
            assertTrue(IssueReportContext.validDiagnosticsIn(IssueReport.json.parseToJsonElement(approved).jsonObject["context"]))
            assertFalse(approved.contains("private-GitHub-token"))
        }
        for (action in listOf("agent_merge_status", "agent_merge_enable", "agent_merge_update", "agent_merge_disable")) {
            val context = capture(
                ReportFeature.TOOLS,
                "TOOL_RESULT",
                "INVALID_ARGUMENTS",
                mapOf(
                    "diagnostic_area" to "TOOL",
                    "failed_stage" to "tool_precheck",
                    "dispatched" to false,
                    "operation" to "github_pr",
                    "native_tool_action" to action,
                    "tool_action" to action,
                    "private_body" to "private-message-content"
                )
            )
            val diagnostic = requireNotNull(context.diagnostics)
            assertEquals(JsonPrimitive(action), diagnostic.values["native_tool_action"])
            assertEquals(JsonPrimitive(action), diagnostic.values["tool_action"])
            assertTrue(diagnostic.isValid())
            assertFalse(report(context).approvedPayload().contains("private-message-content"))
        }
    }

    private fun capture(feature: ReportFeature, source: String, code: String, fields: Map<String, Any?>) =
        IssueReportContext.fromFields(source, IssueReportIncidentCapsule.fields(feature, source, code, fields), time)

    private fun report(context: IssueReportContext) = IssueReport("11111111-1111-4111-8111-111111111111", "debug", "1.0", 1, "abcdef0", "16", 36, "Fixture", feature = "chat", errorCode = "CHAT_FAILED", context = context)
}
