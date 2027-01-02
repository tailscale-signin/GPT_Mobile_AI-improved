package dev.chungjungsoo.gptmobile.data.repository

import dev.chungjungsoo.gptmobile.data.agent.AgentResourceLink
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolResultCheckpoint
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.displayResult
import dev.chungjungsoo.gptmobile.data.agent.isToolFailure
import dev.chungjungsoo.gptmobile.data.agent.recoveryResult
import dev.chungjungsoo.gptmobile.data.database.dao.AgentPersistenceDao
import dev.chungjungsoo.gptmobile.data.database.dao.AgentRunDao
import dev.chungjungsoo.gptmobile.data.database.dao.GatewayRunDiagnosticState
import dev.chungjungsoo.gptmobile.data.database.dao.RecordedChatOutcome
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.ChatPlatformModelV2
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentRetryRequest
import dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentRetryResult
import dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentTurnRequest
import dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentTurnResult
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEventResultType
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEventStatus
import dev.chungjungsoo.gptmobile.data.diagnostics.AmpleDiagnosticMemory
import dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder
import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportContext
import dev.chungjungsoo.gptmobile.data.diagnostics.ToolReportDiagnostics
import dev.chungjungsoo.gptmobile.data.dto.openai.response.GatewayProgress
import dev.chungjungsoo.gptmobile.data.voice.SpeakingReplyRow
import dev.chungjungsoo.gptmobile.data.voice.VoiceRevisionInsertion
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ToolCallState
import dev.chungjungsoo.gptmobile.presentation.ui.chat.formatToolTraceMarkdown
import dev.chungjungsoo.gptmobile.presentation.ui.chat.observedToolReceiptSummary
import dev.chungjungsoo.gptmobile.presentation.ui.chat.toToolCallState
import dev.chungjungsoo.gptmobile.presentation.ui.chat.toolTraceStatusSummary
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ToolEventRecorderTest {
    @get:Rule val diagnosticMemory = AmpleDiagnosticMemory()

    @Test fun durableChoiceWaitIsNeutralAndTheOriginalCallCanFinishAfterRestart() = runBlocking {
        val logs = mutableListOf<Triple<String, String?, Map<String, Any?>>>()
        mockkObject(AppLogRecorder)
        try {
            every { AppLogRecorder.record("Tool", any(), any(), any(), any(), any(), any()) } answers {
                if (arg<String>(1).startsWith("Finished")) logs += Triple(arg(2), arg(3), arg(5))
                Unit
            }
            for (legacy in listOf(false, true)) {
                val call = dev.chungjungsoo.gptmobile.data.agent.ProviderEvent.ToolCall("choice-$legacy", "github_decide", buildJsonObject { put("question", "Choose a strategy") })
                val trace = ToolTraceSession("waiting-$legacy", emptyList(), recorder, java.util.concurrent.atomic.AtomicInteger())
                val started = trace.start(call)
                val pending = AgentToolResult(
                    call.callId,
                    ToolResultContent.Json(
                        buildJsonObject {
                            put("status", "GITHUB_CHOICE_PENDING")
                            put("choice_prompt_id", "a".repeat(64))
                        }
                    ),
                    isError = true,
                    dispatched = false,
                    sharedResult = true,
                    errorCode = "GITHUB_CHOICE_PENDING"
                )
                trace.finish(call, pending)
                var saved = requireNotNull(dao.rawGetToolEventById(started.eventId))
                assertEquals(ToolEventStatus.WAITING_FOR_USER, saved.status)
                assertTrue(saved.isError)
                assertEquals(null, saved.error)
                assertTrue(ToolResultCheckpoint.confirmsNoEffect(saved))
                assertTrue(ToolResultCheckpoint.waitingForUserChoice(saved))
                assertFalse(ToolResultCheckpoint.waitingForUserChoice(saved.copy(runId = "foreign-run")))
                assertFalse(ToolResultCheckpoint.waitingForUserChoice(saved.copy(eventId = "foreign-event")))
                assertFalse(ToolResultCheckpoint.waitingForUserChoice(saved.copy(callId = "foreign-call")))
                assertFalse(saved.isToolFailure())
                assertEquals("GITHUB_CHOICE_PENDING", ToolResultCheckpoint.execution(saved)?.get("error_code")?.jsonPrimitive?.content)
                assertEquals(Triple("I", null, emptyMap<String, Any?>()), logs.last())
                if (legacy) {
                    saved = saved.copy(status = ToolEventStatus.FAILED, error = pending.content.toString())
                    dao.rows[dao.rows.indexOfFirst { it.eventId == saved.eventId }] = saved
                }
                assertEquals(ToolCallState.WaitingForUser, saved.toToolCallState())
                assertFalse(saved.isToolFailure())
                assertEquals("Waiting for your choice", toolTraceStatusSummary(listOf(saved)))
                val markdown = formatToolTraceMarkdown(listOf(saved))
                assertFalse(markdown.contains("- Error:"))
                assertFalse(markdown.contains("Status: FAILED"))
                val observed = requireNotNull(
                    observedToolReceiptSummary(
                        listOf(
                            saved,
                            saved.copy(eventId = "finished-read", callId = "finished-read", toolName = "read", modelToolName = "read", status = ToolEventStatus.COMPLETED, isError = false, result = null),
                            saved.copy(eventId = "failed-read", callId = "failed-read", toolName = "read", modelToolName = "read", status = ToolEventStatus.FAILED, result = null)
                        )
                    )
                )
                assertEquals(3, observed.total)
                assertEquals(1, observed.waiting)
                assertEquals(1, observed.completed)
                assertEquals(1, observed.failed)
                assertEquals(0, observed.ongoing)
                assertEquals(0, observed.unknown)

                var lookups = 0
                val answered = object : dev.chungjungsoo.gptmobile.data.agent.AgentTool {
                    override val definition = dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition("github_decide", "Saved decision", buildJsonObject {})
                    override suspend fun execute(callId: String, arguments: kotlinx.serialization.json.JsonObject): AgentToolResult {
                        lookups++
                        return AgentToolResult(callId, ToolResultContent.Text("Saved answer"), false, dispatched = false, sharedResult = true)
                    }
                }
                val recovered = dev.chungjungsoo.gptmobile.data.agent.ResponseRecoveryContext(emptyList(), emptyList(), listOf(saved), rootWorkId = "root")
                    .reuseCompletedTool(answered, "github_decide", null).execute(call.callId, call.arguments)
                assertEquals(1, lookups)
                assertFalse(recovered.isError)
                val restored = ToolTraceSession("waiting-$legacy", emptyList(), recorder, java.util.concurrent.atomic.AtomicInteger())
                assertEquals(started.eventId, restored.start(call).eventId)
                restored.finish(call, recovered)
                val complete = requireNotNull(dao.rawGetToolEventById(started.eventId))
                assertEquals(ToolEventStatus.COMPLETED, complete.status)
                assertFalse(complete.isError)
                assertEquals("Saved answer", complete.recoveryResult())
                assertEquals(1, dao.rows.count { it.runId == started.runId })
                // A late duplicate wait cannot overwrite the delivered answer.
                restored.start(call)
                restored.finish(call, pending)
                assertEquals(complete, dao.rawGetToolEventById(started.eventId))
            }
            assertTrue(logs.none { it.first == "E" })
        } finally {
            unmockkObject(AppLogRecorder)
        }
    }

    @Test fun onlyTheExactUndispatchedDecisionWaitSuppressesFailureReporting() = runBlocking {
        val levels = mutableListOf<String>()
        mockkObject(AppLogRecorder)
        try {
            every { AppLogRecorder.record("Tool", any(), any(), any(), any(), any(), any()) } answers {
                if (arg<String>(1).startsWith("Finished")) levels += arg<String>(2)
                Unit
            }
            for ((index, scenario) in listOf("other_tool", "other_model_name", "dispatched", "real_failure", "invalid_prompt", "foreign_receipt").withIndex()) {
                val name = if (scenario == "other_tool") "github_read" else "github_decide"
                val modelName = if (scenario == "other_model_name") "github_decide__untrusted" else name
                val event = recorder.startTool("contrast", index, "contrast-$index", name, modelName, buildJsonObject {}, startedAt = 10L)
                val result = AgentToolResult(
                    event.callId,
                    ToolResultContent.Json(
                        buildJsonObject {
                            put("status", "GITHUB_CHOICE_PENDING")
                            put("choice_prompt_id", if (scenario == "invalid_prompt") "unbound" else "a".repeat(64))
                        }
                    ),
                    isError = true,
                    dispatched = scenario == "dispatched",
                    sharedResult = true,
                    errorCode = if (scenario == "real_failure") "NETWORK_TIMEOUT" else "GITHUB_CHOICE_PENDING",
                    executionReceipt = if (scenario == "foreign_receipt") buildJsonObject { put("call_id", "different-call") } else null
                )
                val saved = requireNotNull(recorder.finishTool(event.eventId, result, 20, error = "Observed failure"))
                assertEquals(scenario, ToolEventStatus.FAILED, saved.status)
                assertEquals("Observed failure", saved.error)
                assertFalse(ToolResultCheckpoint.waitingForUserChoice(saved))
                assertTrue(saved.isToolFailure())
                assertEquals("E", levels.last())
            }
        } finally {
            unmockkObject(AppLogRecorder)
        }
    }

    @Test fun foreignReceiptCannotPublishProducerReservedPersistenceOrRepeatFields() = runBlocking {
        val reserved = buildJsonObject {
            put("sqlite_constraint_kind", "FOREIGN_KEY")
            put("dependency_repeat_scope", "TOOL_NAME_AND_ARGUMENTS")
            put("dependency_repeat_prior_admissions", 2)
            put("dependency_repeat_batch_admissions", 1)
            put("dependency_repeat_used", 3)
            put("dependency_repeat_limit", 3)
            put("inventory_pagination_reason", "VERSION_MISMATCH")
            put("inventory_restart_offered", true)
            put("search_validation_field_names", kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive("max_new_blobs"))))
            put("tool_event_persistence_operation", "START")
            put("tool_event_persistence_phase", "INSERT")
            put("tool_event_persistence_failure", "RUN_FOREIGN_KEY")
            put("tool_event_requested_sequence", 0)
            put("tool_event_assigned_sequence", 1)
            put("tool_event_previous_max_sequence", 0)
            put("tool_event_write_attempted", true)
        }
        val reports = mutableListOf<Pair<Throwable?, Map<String, Any?>>>()
        mockkObject(AppLogRecorder)
        try {
            every { AppLogRecorder.record("Tool", any(), "E", any(), any(), any(), any()) } answers {
                reports.add(arg<Throwable?>(4) to arg<Map<String, Any?>>(5))
                Unit
            }
            for ((index, code) in listOf("INVALID_ARGUMENTS", "NOT_DISPATCHED").withIndex()) {
                val event = recorder.startTool("owned-run", index, "owned-call-$index", "read", "read__owned", buildJsonObject { put("path", "original") }, startedAt = 10L)
                val receipt = kotlinx.serialization.json.JsonObject(
                    reserved + buildJsonObject {
                        put("failed_stage", "tool_precheck")
                        put("dependency_admission_reasons", kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive("REPEAT_LIMIT"))))
                    }
                )
                val saved = requireNotNull(recorder.finishTool(event.eventId, AgentToolResult(event.callId, ToolResultContent.Text("Private rejection"), isError = true, errorCode = code, dispatched = false, executionReceipt = receipt), 20L))
                val stored = requireNotNull(dev.chungjungsoo.gptmobile.data.agent.ToolResultCheckpoint.execution(saved))
                reserved.forEach { (key, value) -> assertEquals("retained $key", value, stored[key]) }
                assertEquals(code, stored["error_code"]?.jsonPrimitive?.content)
                val (cause, fields) = reports.last()
                assertEquals(null, cause)
                reserved.keys.forEach { assertFalse("unowned $it", it in fields) }
                assertEquals(event.runId, fields["run_id"])
                assertEquals(event.callId, fields["call_id"])
                assertEquals(event.modelToolName, fields["tool"])
                assertEquals(IssueReportContext.identifierHash("tool-error-code", code), fields["original_error_code_hash"])
            }
            assertEquals(2, reports.size)
        } finally {
            unmockkObject(AppLogRecorder)
        }
    }

    @Test fun nativeSearchValidationProjectionRequiresTheOriginalPersistedCall() = runBlocking {
        val reports = mutableListOf<Map<String, Any?>>()
        mockkObject(AppLogRecorder)
        try {
            every { AppLogRecorder.record("Tool", any(), "E", any(), any(), any(), any()) } answers {
                reports.add(arg(5))
                Unit
            }
            dev.chungjungsoo.gptmobile.data.agent.NativeSearchValidationFixture().use { fixture ->
                for ((index, scenario) in listOf("matching", "reconstructed", "other_arguments", "other_connection").withIndex()) {
                    val arguments = kotlinx.serialization.json.JsonObject(dev.chungjungsoo.gptmobile.data.agent.searchValidationArguments() + ("query" to kotlinx.serialization.json.JsonPrimitive("private-query-$index")))
                    val persistedArguments = if (scenario == "other_arguments") kotlinx.serialization.json.JsonObject(arguments + ("query" to kotlinx.serialization.json.JsonPrimitive("other-private-query"))) else arguments
                    val name = if (scenario == "other_connection") "github_search__foreign" else fixture.name
                    val event = recorder.startTool("search-run", index, "search-call-$index", "github_search", name, persistedArguments, startedAt = 10L)
                    val original = fixture.tool.execute(event.callId, arguments)
                    val receipt = kotlinx.serialization.json.JsonObject(original.executionReceipt.orEmpty() + ("search_validation_field_names" to kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive("batch_size")))))
                    val result = if (scenario == "reconstructed") {
                        AgentToolResult(original.callId, original.content, original.isError, errorCode = original.errorCode, dispatched = original.dispatched, executionReceipt = receipt)
                    } else {
                        original.copy(executionReceipt = receipt)
                    }
                    val saved = requireNotNull(recorder.finishTool(event.eventId, result, 20L))
                    assertEquals(ToolEventStatus.FAILED, saved.status)
                    val stored = requireNotNull(dev.chungjungsoo.gptmobile.data.agent.ToolResultCheckpoint.execution(saved))
                    assertEquals(receipt["search_validation_field_names"], stored["search_validation_field_names"])
                    val fields = reports.last()
                    if (scenario == "matching") {
                        assertEquals(listOf("max_new_blobs"), fields["search_validation_field_names"])
                    } else {
                        assertFalse("search_validation_field_names" in fields)
                    }
                    assertEquals(event.callId, fields["call_id"])
                    assertFalse(fields.toString().contains("private-query"))
                }
                assertEquals(0, fixture.requests)
            }
            assertEquals(4, reports.size)
        } finally {
            unmockkObject(AppLogRecorder)
        }
    }

    @Test fun inventoryPaginationProjectionRequiresFreshOwnedEvidenceAfterPersistence() = runBlocking {
        val reserved = setOf("inventory_pagination_reason", "inventory_restart_offered")
        val reports = mutableListOf<Pair<String?, Map<String, Any?>>>()
        mockkObject(AppLogRecorder)
        try {
            every { AppLogRecorder.record("Tool", any(), "E", any(), any(), any(), any()) } answers {
                reports.add(arg<String?>(3) to arg<Map<String, Any?>>(5))
                Unit
            }
            for (typed in listOf(true, false)) {
                val name = dev.chungjungsoo.gptmobile.data.agent.ProgressiveToolCatalog.NAME
                val catalog = dev.chungjungsoo.gptmobile.data.agent.ProgressiveToolCatalog(
                    List(2) { dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition("inventory_$it", "Inventory fixture", kotlinx.serialization.json.JsonObject(emptyMap())) },
                    "Inspect tool inventory"
                )
                val arguments = buildJsonObject { put("inventory_cursor", 1) }
                val event = recorder.startTool("owned-run", if (typed) 0 else 1, "catalog-$typed", name, name, arguments, startedAt = 10L)
                val original = catalog.execute(event.callId, arguments)
                val result = if (typed) {
                    original.copy()
                } else {
                    AgentToolResult(
                        original.callId,
                        original.content,
                        true,
                        errorCode = original.errorCode,
                        dispatched = false,
                        executionReceipt = kotlinx.serialization.json.JsonObject(
                            original.executionReceipt.orEmpty() + buildJsonObject {
                                put("inventory_pagination_reason", "VERSION_MISMATCH")
                                put("inventory_restart_offered", false)
                            }
                        )
                    )
                }
                val expectedCategory = ToolReportDiagnostics.reportCode(event, result)
                val saved = requireNotNull(recorder.finishTool(event.eventId, result, 20L))
                val stored = requireNotNull(dev.chungjungsoo.gptmobile.data.agent.ToolResultCheckpoint.execution(saved))
                assertEquals("STALE_INVENTORY", stored["error_code"]?.jsonPrimitive?.content)
                assertEquals(false, stored["dispatched"]?.jsonPrimitive?.content?.toBooleanStrict())
                assertEquals(expectedCategory, reports.last().first)
                val fields = reports.last().second
                if (typed) {
                    assertEquals("MISSING_VERSION", fields["inventory_pagination_reason"])
                    assertEquals(true, fields["inventory_restart_offered"])
                    assertTrue(reserved.none { it in stored })
                } else {
                    assertTrue(reserved.none { it in fields })
                    assertTrue(reserved.all { it in stored })
                }
                assertEquals(event.callId, fields["call_id"])
                assertEquals(event.runId, fields["run_id"])
            }
            assertEquals(2, reports.size)
        } finally {
            unmockkObject(AppLogRecorder)
        }
    }

    @Test fun qualifiedRepeatProjectionUsesPersistedOwnershipAndOriginalGuardOperands() = runBlocking {
        val reports = mutableListOf<Map<String, Any?>>()
        val scope = dev.chungjungsoo.gptmobile.data.agent.ToolDependencyDiagnostics.RepeatScope.TOOL_NAME_AND_ARGUMENTS
        val snapshot = dev.chungjungsoo.gptmobile.data.agent.ToolDependencyDiagnostics.RepeatLimitSnapshot(scope, 2, 1, 3, 3)
        mockkObject(AppLogRecorder)
        try {
            every { AppLogRecorder.record("Tool", any(), "E", any(), any(), any(), any()) } answers {
                reports.add(arg(5))
                Unit
            }
            for ((index, scenario) in listOf("matching", "foreign connection", "foreign arguments", "unknown outcome").withIndex()) {
                val arguments = buildJsonObject { put("path", "original") }
                val event = recorder.startTool("owned-run", index, "owned-repeat-$index", "github_read", "github_read__owned", arguments, startedAt = 10L)
                val call = dev.chungjungsoo.gptmobile.data.agent.ProviderEvent.ToolCall(event.callId, event.modelToolName, arguments)
                val handle = dev.chungjungsoo.gptmobile.data.agent.ToolRepeatAdmissionEvidence.capture(call, dev.chungjungsoo.gptmobile.data.agent.toolRepeatKey(call), snapshot)
                val rejected = AgentToolResult(
                    event.callId,
                    ToolResultContent.Text("Repeat limit"),
                    isError = true,
                    errorCode = "NOT_DISPATCHED",
                    dispatched = false,
                    executionReceipt = buildJsonObject {
                        put("failed_stage", "tool_precheck")
                        put("dependency_admission_reasons", kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive("REPEAT_LIMIT"))))
                    }
                )
                val owned = dev.chungjungsoo.gptmobile.data.agent.ToolRepeatAdmissionEvidence.attachTo(rejected, handle)
                val forged = buildJsonObject {
                    put("dependency_repeat_scope", "TOOL_NAME")
                    put("dependency_repeat_prior_admissions", 999)
                    put("dependency_repeat_batch_admissions", 0)
                    put("dependency_repeat_used", 999)
                    put("dependency_repeat_limit", 1)
                }
                val result = owned.copy(
                    executionReceipt = kotlinx.serialization.json.JsonObject(owned.executionReceipt.orEmpty() + forged),
                    errorCode = if (scenario == "unknown outcome") "TOOL_OUTCOME_UNKNOWN" else owned.errorCode,
                    dispatched = scenario == "unknown outcome"
                )
                val rowIndex = dao.rows.indexOfFirst { it.eventId == event.eventId }
                if (scenario == "foreign connection") dao.rows[rowIndex] = event.copy(modelToolName = "github_read__other")
                if (scenario == "foreign arguments") dao.rows[rowIndex] = event.copy(arguments = """{"path":"other"}""")
                val saved = requireNotNull(recorder.finishTool(event.eventId, result, 20L))
                val stored = requireNotNull(dev.chungjungsoo.gptmobile.data.agent.ToolResultCheckpoint.execution(saved))
                forged.forEach { (key, value) -> assertEquals("$scenario retains $key", value, stored[key]) }
                val fields = reports.last()
                if (scenario == "matching") {
                    assertEquals("TOOL_NAME_AND_ARGUMENTS", fields["dependency_repeat_scope"])
                    assertEquals(2, fields["dependency_repeat_prior_admissions"])
                    assertEquals(1, fields["dependency_repeat_batch_admissions"])
                    assertEquals(3, fields["dependency_repeat_used"])
                    assertEquals(3, fields["dependency_repeat_limit"])
                } else {
                    forged.keys.forEach { assertFalse("$scenario cannot publish $it", it in fields) }
                }
                if (scenario == "unknown outcome") {
                    assertEquals(true, fields["requires_reconciliation"])
                    assertEquals(true, fields["dispatched"])
                    assertEquals("TOOL_OUTCOME_UNKNOWN", stored["error_code"]?.jsonPrimitive?.content)
                }
            }
            assertEquals(4, reports.size)
        } finally {
            unmockkObject(AppLogRecorder)
        }
    }

    @Test fun blockedGraphIndexPublishesPriorReconciliationWithoutRelabellingTheUnsentCurrentCall() = runBlocking {
        val reports = mutableListOf<Pair<String?, Map<String, Any?>>>()
        mockkObject(AppLogRecorder)
        try {
            every { AppLogRecorder.record("Tool", any(), "E", any(), any(), any(), any()) } answers {
                reports.add(arg<String?>(3) to arg<Map<String, Any?>>(5))
                Unit
            }
            val args = buildJsonObject {
                put("action", "index")
                put("map_source", "gateway")
            }
            val event = recorder.startTool("private-graph-run", 0, "private-graph-call", "repository_graph", "repository_graph__selected", args, startedAt = 10L)
            val tool = dev.chungjungsoo.gptmobile.data.agent.tool.RepositoryGraphTool(event.modelToolName) {
                throw dev.chungjungsoo.gptmobile.data.github.GatewayGraphOperationException(
                    dev.chungjungsoo.gptmobile.data.github.GatewayGraphAdmissionException("GRAPH_INDEX_OUTCOME_UNKNOWN", "private earlier index request", "CHECK_SAVED_INDEX"),
                    "private-host",
                    "private gateway",
                    "CHECK_SAVED_INDEX",
                    true
                )
            }
            val result = dev.chungjungsoo.gptmobile.data.agent.ToolFailureMetadata.receipt(tool.execute(event.callId, args), tool.definition.name)
            assertEquals("GRAPH_INDEX_OUTCOME_UNKNOWN", result.errorCode)
            assertEquals("PRECHECK_REJECTED", dev.chungjungsoo.gptmobile.data.agent.ToolResultEnvelope.executionState(result))
            assertEquals(kotlinx.serialization.json.JsonPrimitive("RECONCILIATION_REQUIRED"), (result.content as ToolResultContent.Json).value.jsonObject["failure_category"])
            val saved = requireNotNull(recorder.finishTool(event.eventId, result, 20L))
            val stored = requireNotNull(dev.chungjungsoo.gptmobile.data.agent.ToolResultCheckpoint.execution(saved))
            assertEquals(kotlinx.serialization.json.JsonPrimitive("GRAPH_INDEX_OUTCOME_UNKNOWN"), stored["error_code"])
            assertEquals(kotlinx.serialization.json.JsonPrimitive("PRECHECK_REJECTED"), stored["execution_state"])
            assertEquals(kotlinx.serialization.json.JsonPrimitive(false), stored["dispatched"])
            val (publicCode, fields) = reports.single()
            assertEquals("RECONCILIATION_REQUIRED", publicCode)
            val capsule = dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportIncidentCapsule.fields(dev.chungjungsoo.gptmobile.data.diagnostics.ReportFeature.TOOLS, "TOOL_RESULT", requireNotNull(publicCode), fields)
            val context = IssueReportContext.fromFields("TOOL_RESULT", capsule, 1_800_000_000_000)
            val values = requireNotNull(context.diagnostics).values
            assertEquals("tool_precheck", context.stage)
            assertEquals(false, context.dispatched)
            assertEquals(false, context.retryable)
            assertEquals(true, context.requiresReconciliation)
            assertEquals("RECONCILE_OUTCOME", context.recoveryAction)
            assertEquals(null, context.remoteAcceptance)
            assertEquals(null, context.httpStatus)
            assertEquals(null, context.jobState)
            assertEquals(null, context.resumeAllowed)
            assertEquals(kotlinx.serialization.json.JsonPrimitive("PRECHECK_REJECTED"), values["tool_dispatch_phase"])
            assertEquals(kotlinx.serialization.json.JsonPrimitive("TOOL_CALL"), values["causal_provenance"])
            assertEquals(kotlinx.serialization.json.JsonPrimitive(IssueReportContext.identifierHash("tool-error-code", "GRAPH_INDEX_OUTCOME_UNKNOWN")), values["original_error_code_hash"])
            assertEquals(IssueReportContext.identifierHash("call", event.callId), context.callIdHash)
            val approved = dev.chungjungsoo.gptmobile.data.diagnostics.IssueReport("11111111-1111-4111-8111-111111111111", "debug", "1.0", 1, "abcdef0", "16", 36, "Fixture", feature = "tools", errorCode = publicCode, context = context).approvedPayload()
            assertFalse(approved.contains("private"))
            assertFalse(approved.contains("GRAPH_INDEX_OUTCOME_UNKNOWN"))
            assertFalse(approved.contains("UNKNOWN_OUTCOME"))
            assertFalse(approved.contains("generation_completed"))
            assertFalse(approved.contains("remote_acceptance"))
        } finally {
            unmockkObject(AppLogRecorder)
        }
    }

    @Test fun caughtNativePrecheckEvidenceSurvivesTheRealRecorderAndApprovedProjection() = runBlocking {
        val reports = mutableListOf<Pair<String?, Map<String, Any?>>>()
        var requests = 0
        var checks = 0
        val observed = IllegalStateException("private token https://private.example/owner/repo", UnsupportedOperationException("private nested detail"))
        val http = io.ktor.client.HttpClient(
            io.ktor.client.engine.mock.MockEngine {
                requests++
                error("No HTTP request should run")
            }
        )
        mockkObject(AppLogRecorder)
        try {
            every { AppLogRecorder.record("Tool", any(), "E", any(), any(), any(), any()) } answers {
                reports.add(arg<String?>(3) to arg<Map<String, Any?>>(5))
                Unit
            }
            val native = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubTool(
                "private-token",
                http,
                modelToolName = "github__selected",
                repositoryContext = dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryContext("private-owner", "private-repo", "private-branch"),
                credentialProvider = { if (++checks == 2) throw observed else "private-token" }
            )
            val tool = native.operations().single { it.definition.name == "github_context__selected" }
            val args = buildJsonObject { put("action", "repository") }
            val event = recorder.startTool("private-native-run", 0, "private-native-call", "github_context", tool.definition.name, args, startedAt = 10L)
            val result = dev.chungjungsoo.gptmobile.data.agent.ToolFailureMetadata.receipt(tool.execute(event.callId, args), tool.definition.name)
            assertEquals("GITHUB_OPERATION_FAILED", result.errorCode)
            assertFalse(result.dispatched)
            assertEquals(0, requests)
            assertEquals(2, checks)
            recorder.finishTool(event.eventId, result, 20L)
            val (publicCode, fields) = reports.single()
            val code = publicCode ?: "TOOL_FAILURE"
            val capsule = dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportIncidentCapsule.fields(dev.chungjungsoo.gptmobile.data.diagnostics.ReportFeature.TOOLS, "TOOL_RESULT", code, fields)
            val context = IssueReportContext.fromFields("TOOL_RESULT", capsule, 1_800_000_000_000)
            val values = requireNotNull(context.diagnostics).values
            assertEquals("tool_precheck", context.stage)
            assertEquals(false, context.dispatched)
            assertEquals(false, context.retryable)
            assertEquals(false, context.requiresReconciliation)
            assertEquals(null, context.remoteAcceptance)
            assertEquals(null, context.httpStatus)
            assertEquals(IssueReportContext.exceptionFingerprint(observed), context.exceptionFingerprint)
            assertEquals(kotlinx.serialization.json.JsonPrimitive("PREFLIGHT_REJECTED"), values["tool_dispatch_phase"])
            assertEquals(kotlinx.serialization.json.JsonPrimitive(IssueReportContext.identifierHash("tool-error-code", "GITHUB_OPERATION_FAILED")), values["original_error_code_hash"])
            assertEquals(kotlinx.serialization.json.JsonArray(listOf(observed, observed.cause).map { kotlinx.serialization.json.JsonPrimitive(IssueReportContext.identifierHash("exception-type", requireNotNull(it).javaClass.name)) }), values["exception_type_hashes"])
            assertEquals(IssueReportContext.identifierHash("call", event.callId), context.callIdHash)
            assertEquals(null, values["incident_capture_site"])
            val approved = dev.chungjungsoo.gptmobile.data.diagnostics.IssueReport("22222222-2222-4222-8222-222222222222", "debug", "1.0", 1, "abcdef0", "16", 36, "Fixture", feature = "tools", errorCode = code, context = context).approvedPayload()
            for (secret in listOf("private", "IllegalStateException", "UnsupportedOperationException", "cause_types", "exception_application_frames")) assertFalse(secret, approved.contains(secret))
        } finally {
            http.close()
            unmockkObject(AppLogRecorder)
        }
    }

    @Test fun onlyOwnedOptionalPhotoCancellationStaysOutOfFailureReports() = runBlocking {
        val logs = mutableListOf<Triple<String, String?, Map<String, Any?>>>()
        mockkObject(AppLogRecorder)
        try {
            every { AppLogRecorder.record("Tool", any(), any(), any(), any(), any(), any()) } answers {
                if (arg<String>(1).startsWith("Finished")) logs += Triple(arg(2), arg(3), arg(5))
                Unit
            }
            suspend fun record(
                run: String,
                id: String = "$run:editorial-photo",
                tool: String = "show_photos",
                owner: String? = id,
                dispatched: Boolean = true,
                connection: String? = null,
                code: String = "CANCELLED"
            ): ToolEvent {
                val event = recorder.startTool(run, 0, id, tool, tool, buildJsonObject {}, connectionUid = connection, startedAt = 10)
                val result = AgentToolResult(
                    id,
                    ToolResultContent.Text("Optional photo research interrupted or withheld."),
                    true,
                    errorCode = code,
                    dispatched = dispatched,
                    executionReceipt = owner?.let { buildJsonObject { put("optional_photo_cancelled", it) } }
                )
                return requireNotNull(recorder.finishTool(event.eventId, result, 20))
            }
            for (sent in listOf(false, true)) {
                val saved = record("owned-$sent", dispatched = sent)
                assertEquals(ToolEventStatus.CANCELED, saved.status)
                assertFalse(saved.isToolFailure())
                assertTrue(saved.result.orEmpty().contains("CANCELLED"))
                assertEquals("I", logs.last().first)
                assertEquals(null, logs.last().second)
                assertTrue(logs.last().third.isEmpty())
            }
            val failures = listOf(
                record("manual", id = "manual"),
                record("missing", owner = null),
                record("copied", owner = "another:editorial-photo"),
                record("foreign", tool = "web_search"),
                record("remote", connection = "other"),
                record("real-error", code = "APP_ERROR")
            )
            assertTrue(failures.all { it.status == ToolEventStatus.FAILED && it.isToolFailure() })
            assertEquals(8, logs.size)
            assertTrue(logs.drop(2).all { it.first == "E" })
        } finally {
            unmockkObject(AppLogRecorder)
        }
    }

    @Test fun runnerTempPrecheckKeepsTheFailureLocalWithoutHidingMissingRepositoryEvidence() = runBlocking {
        val logs = mutableListOf<Triple<String, String?, Map<String, Any?>>>()
        val args = Json.parseToJsonElement("""{"owner":"owner","repo":"repo","ranges":[{"path":"RUNNER_TEMP/job/inputs.json","start_line":1,"end_line":20}]}""").jsonObject
        val backend = object : dev.chungjungsoo.gptmobile.data.agent.AgentTool {
            override val definition = dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition("github", "Backend", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: kotlinx.serialization.json.JsonObject): AgentToolResult = error("No dispatch expected")
        }
        val read = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool("github_read", backend, "test", "github_read__selected")
        mockkObject(AppLogRecorder)
        try {
            every { AppLogRecorder.record("Tool", any(), any(), any(), any(), any(), any()) } answers {
                if (arg<String>(1).startsWith("Finished")) logs += Triple(arg(2), arg(3), arg(5))
                Unit
            }
            val event = recorder.startTool("ci", 0, "runner", "github_read", read.definition.name, args, startedAt = 10)
            val rejected = read.execute(event.callId, args)
            val saved = requireNotNull(recorder.finishTool(event.eventId, rejected, 20))
            assertEquals(ToolEventStatus.FAILED, saved.status)
            assertEquals("GITHUB_RUNNER_TEMP_PATH", rejected.errorCode)
            assertEquals("I", logs.single().first)
            assertEquals(null, logs.single().second)
            assertTrue(logs.single().third.isEmpty())

            val other = recorder.startTool("ci", 1, "source", "github_read", read.definition.name, buildJsonObject { put("evidence_id", "missing") }, startedAt = 30)
            val missing = AgentToolResult(other.callId, ToolResultContent.Text("Source unavailable"), true, errorCode = "EVIDENCE_UNAVAILABLE", dispatched = false)
            recorder.finishTool(other.eventId, missing, 40)
            assertEquals("E", logs.last().first)
            assertEquals("EVIDENCE_UNAVAILABLE", logs.last().second)

            // A matching argument string or a trace copied from another call cannot silence an incident.
            val malformed = recorder.startTool("ci", 2, "malformed", "github_read", read.definition.name, args, startedAt = 50)
            val invalid = AgentToolResult(malformed.callId, ToolResultContent.Text("RUNNER_TEMP/job/inputs.json"), true, errorCode = "INVALID_ARGUMENTS", dispatched = false)
            recorder.finishTool(malformed.eventId, invalid, 60)
            assertEquals("E", logs.last().first)
            assertEquals("INVALID_ARGUMENTS", logs.last().second)
            val copied = recorder.startTool("ci", 3, "different-call", "github_read", read.definition.name, args, startedAt = 70)
            recorder.finishTool(copied.eventId, rejected.copy(callId = copied.callId), 80)
            assertEquals(4, logs.size)
            assertEquals("E", logs.last().first)
        } finally {
            unmockkObject(AppLogRecorder)
        }
    }

    @Test fun reportInitializerFailurePreservesTheFailedToolReceipt() = runBlocking {
        val event = recorder.startTool("run", 0, "call", "github_context", "github_context", buildJsonObject { put("action", "checks") }, startedAt = 10)
        val result = AgentToolResult(event.callId, ToolResultContent.Text("Read rejected"), isError = true, errorCode = "HTTP_ERROR")
        mockkObject(ToolReportDiagnostics)
        try {
            every { ToolReportDiagnostics.fields(any(), any(), any()) } throws ExceptionInInitializerError()
            val saved = requireNotNull(recorder.finishTool(event.eventId, result, 20))
            assertEquals(ToolEventStatus.FAILED, saved.status)
            assertEquals("Read rejected", saved.recoveryResult())
            assertEquals(saved, recorder.getEvents("run").single())
        } finally {
            unmockkObject(ToolReportDiagnostics)
        }
    }

    @Test fun actualRejectedCallPublishesOwnedContractAndShapeWithoutArgumentValues() = runBlocking {
        val reports = mutableListOf<Map<String, Any?>>()
        mockkObject(AppLogRecorder)
        try {
            every { AppLogRecorder.record("Tool", any(), "E", any(), any(), any(), any()) } answers {
                reports.add(arg(5))
                Unit
            }
            val schema = Json.parseToJsonElement("""{"type":"object","properties":{"action":{"type":"string"},"pull_number":{"type":"integer","minimum":1}},"additionalProperties":false}""").jsonObject
            val arguments = buildJsonObject {
                put("action", "context")
                put("pull_number", "private selector value")
            }
            val event = recorder.startTool("owned-tool-run", 0, "owned-tool-call", "github_pr", "github_pr__github_api", arguments, startedAt = 10)
            val rejected = dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator.rejection(event.callId, event.modelToolName, arguments, schema)
            recorder.finishTool(event.eventId, rejected, 20)
            val context = IssueReportContext.fromFields("TOOL_RESULT", reports.single(), 1_000_000)
            val diagnostic = requireNotNull(context.diagnostics)
            val values = diagnostic.values
            assertEquals("TOOL", diagnostic.area)
            assertEquals(kotlinx.serialization.json.JsonPrimitive(1), values["invalid_field_count"])
            assertEquals(kotlinx.serialization.json.JsonPrimitive(0), values["missing_field_count"])
            assertEquals(kotlinx.serialization.json.JsonPrimitive(dev.chungjungsoo.gptmobile.data.agent.ToolContractFingerprint.schema(schema)), values["tool_schema_hash"])
            assertEquals(kotlinx.serialization.json.JsonPrimitive(IssueReportContext.identifierHash("tool-reason-code", "PR_SELECTOR_REQUIRED")), values["original_reason_code_hash"])
            assertEquals(kotlinx.serialization.json.JsonPrimitive(IssueReportContext.identifierHash("call", event.callId)), values["call_id_hash"])
            assertEquals(kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive("WRONG_TYPE"))), values["invalid_field_classes"])
            assertEquals(false, context.dispatched)
            assertEquals(false, context.retryable)
            assertFalse(Json.encodeToString(dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportDiagnostics.serializer(), diagnostic).contains("private"))
            val changedValues = buildJsonObject {
                put("action", "headers")
                put("pull_number", "different private value")
            }
            assertEquals(
                dev.chungjungsoo.gptmobile.data.diagnostics.ToolReportDiagnostics.shapeHash(arguments),
                dev.chungjungsoo.gptmobile.data.diagnostics.ToolReportDiagnostics.shapeHash(changedValues)
            )
        } finally {
            unmockkObject(AppLogRecorder)
        }
    }

    @Test fun unavailablePersistedArgumentsNeverInheritReceiptDiagnosticHashes() = runBlocking {
        data class Case(val label: String, val arguments: String, val actionAvailable: Boolean, val shapeAvailable: Boolean)

        val action = "context"
        val ordinary = buildJsonObject { put("action", action) }
        var nested = buildJsonObject { put("leaf", true) }
        repeat(14) {
            val child = nested
            nested = buildJsonObject { put("child", child) }
        }
        val cases = listOf(
            Case("ordinary", ordinary.toString(), actionAvailable = true, shapeAvailable = true),
            Case("malformed", "{", actionAvailable = false, shapeAvailable = false),
            Case(
                "oversized",
                buildJsonObject {
                    put("action", action)
                    put("padding", "x".repeat(65_536))
                }.toString(),
                actionAvailable = false,
                shapeAvailable = false
            ),
            Case(
                "depth bound",
                buildJsonObject {
                    put("action", action)
                    put("nested", nested)
                }.toString(),
                actionAvailable = true,
                shapeAvailable = false
            ),
            Case(
                "node bound",
                buildJsonObject {
                    put("action", action)
                    repeat(256) { put("field$it", true) }
                }.toString(),
                actionAvailable = true,
                shapeAvailable = false
            ),
            Case("missing action", buildJsonObject { put("query", "private value") }.toString(), actionAvailable = false, shapeAvailable = true),
            Case("nonstring action", buildJsonObject { put("action", 1) }.toString(), actionAvailable = false, shapeAvailable = true)
        )
        val foreignReceipt = buildJsonObject {
            put("diagnostic_area", "APP")
            put("diagnostic_capture_mode", "SELECTED_CAPTURE")
            put("argument_shape_hash", "a".repeat(64))
            put("tool_action_hash", "b".repeat(64))
            put("run_id_hash", "c".repeat(64))
            put("call_id_hash", "d".repeat(64))
            put("tool_name_hash", "e".repeat(64))
            put("original_error_code_hash", "f".repeat(64))
            put("original_reason_code_hash", "0".repeat(64))
            put("graph_transport_kind", "DNS")
            put("url_reader_refusal", "HTTP_ACCESS_DENIED")
            put("round_catalog_discovery_available", true)
            put("catalog_selector_state", "ACTION_WITHOUT_NAMES")
            put("search_failure_observation", "UPSTREAM_CHALLENGE")
            put("search_attempt_count", 4)
            put("search_dispatched_attempt_count", 3)
            put("search_budget_rejected_attempt_count", 1)
        }
        val reports = mutableListOf<Map<String, Any?>>()
        mockkObject(AppLogRecorder)
        try {
            every { AppLogRecorder.record("Tool", any(), "E", any(), any(), any(), any()) } answers {
                reports.add(arg(5))
                Unit
            }
            for ((index, case) in cases.withIndex()) {
                val event = recorder.startTool("owned-tool-run", index, "owned-tool-call-$index", "github_read", "github_read", ordinary, startedAt = 10)
                dao.rows[dao.rows.indexOfFirst { it.eventId == event.eventId }] = event.copy(arguments = case.arguments)
                val saved = requireNotNull(
                    recorder.finishTool(
                        event.eventId,
                        AgentToolResult(
                            event.callId,
                            ToolResultContent.Text("private failure detail"),
                            true,
                            errorCode = "INVALID_ARGUMENTS",
                            dispatched = false,
                            executionReceipt = foreignReceipt
                        ),
                        20
                    )
                )
                val storedReceipt = requireNotNull(dev.chungjungsoo.gptmobile.data.agent.ToolResultCheckpoint.execution(saved))
                foreignReceipt.forEach { (key, value) -> assertEquals("${case.label}: retained $key", value, storedReceipt[key]) }

                val context = IssueReportContext.fromFields("TOOL_RESULT", reports.last(), 1_000_000)
                val diagnostic = requireNotNull(context.diagnostics)
                val values = diagnostic.values
                assertEquals(case.label, "TOOL", diagnostic.area)
                assertEquals(case.label, "INCIDENT", diagnostic.captureMode)
                assertEquals(case.label, false, context.dispatched)
                assertEquals(case.label, "tool_precheck", context.stage)
                assertEquals(case.label, IssueReportContext.identifierHash("run", event.runId), values["run_id_hash"]?.jsonPrimitive?.content)
                assertEquals(case.label, IssueReportContext.identifierHash("call", event.callId), values["call_id_hash"]?.jsonPrimitive?.content)
                assertEquals(case.label, IssueReportContext.identifierHash("tool-name", event.modelToolName), values["tool_name_hash"]?.jsonPrimitive?.content)
                assertEquals(case.label, IssueReportContext.identifierHash("tool-error-code", "INVALID_ARGUMENTS"), values["original_error_code_hash"]?.jsonPrimitive?.content)
                assertFalse(case.label, values.containsKey("original_reason_code_hash"))
                for (key in listOf(
                    "graph_transport_kind",
                    "url_reader_refusal",
                    "round_catalog_discovery_available",
                    "catalog_selector_state",
                    "search_failure_observation",
                    "search_attempt_count",
                    "search_dispatched_attempt_count",
                    "search_budget_rejected_attempt_count"
                )) {
                    assertFalse(case.label, values.containsKey(key))
                }
                assertEquals(case.label, case.actionAvailable, values.containsKey("tool_action_hash"))
                if (case.actionAvailable) {
                    assertEquals(case.label, IssueReportContext.identifierHash("tool-action", action), values["tool_action_hash"]?.jsonPrimitive?.content)
                }
                assertEquals(case.label, case.shapeAvailable, values.containsKey("argument_shape_hash"))
                if (case.shapeAvailable) {
                    assertEquals(
                        case.label,
                        dev.chungjungsoo.gptmobile.data.diagnostics.ToolReportDiagnostics.shapeHash(Json.parseToJsonElement(case.arguments).jsonObject),
                        values["argument_shape_hash"]?.jsonPrimitive?.content
                    )
                }
            }
            assertEquals(cases.size, reports.size)
        } finally {
            unmockkObject(AppLogRecorder)
        }
    }

    @Test fun unavailableToolPrechecksKeepPrivateReceiptsAndPublishOnlyTheSupportedCategory() = runBlocking {
        val reports = mutableListOf<Triple<String?, Map<String, Any?>, String?>>()
        mockkObject(AppLogRecorder)
        try {
            every { AppLogRecorder.record("Tool", any(), "E", any(), any(), any(), any()) } answers {
                reports.add(Triple(arg(3), arg(5), arg(6)))
                Unit
            }
            for ((index, code) in listOf("UNKNOWN_TOOL", "UNSUPPORTED_TOOL_CONTRACT", "MCP_CONNECTION_UNAVAILABLE").withIndex()) {
                val event = recorder.startTool("unavailable-run", index, "unavailable-call-$index", "mcp", "mcp", buildJsonObject {}, startedAt = 10L)
                recorder.finishTool(
                    event.eventId,
                    AgentToolResult(
                        event.callId,
                        ToolResultContent.Text("private unavailable tool details"),
                        true,
                        errorCode = code,
                        dispatched = false,
                        executionReceipt = buildJsonObject {
                            put("retryable", false)
                            put("requires_reconciliation", false)
                            put("private_detail", "private selected connection")
                        }
                    ),
                    20L
                )
                val saved = dao.rows.last()
                val receipt = requireNotNull(dev.chungjungsoo.gptmobile.data.agent.ToolResultCheckpoint.execution(saved))
                assertEquals(code, receipt.getValue("error_code").jsonPrimitive.content)
                assertEquals("private selected connection", receipt.getValue("private_detail").jsonPrimitive.content)
                assertEquals("private unavailable tool details", saved.recoveryResult())
                assertEquals(ToolEventStatus.FAILED, saved.status)

                val (publicCode, fields, source) = reports.last()
                assertEquals("TOOL_UNAVAILABLE", publicCode)
                assertEquals("TOOL_RESULT", source)
                val context = IssueReportContext.fromFields(requireNotNull(source), fields)
                assertEquals("tool_precheck", context.stage)
                assertEquals(false, context.dispatched)
                assertEquals(false, context.retryable)
                assertEquals(false, context.requiresReconciliation)
                assertEquals(IssueReportContext.identifierHash("run", event.runId), context.runIdHash)
                assertEquals(IssueReportContext.identifierHash("call", event.callId), context.callIdHash)
                val projected = Json.encodeToString(IssueReportContext.serializer(), context)
                assertFalse(projected.contains("private"))
                assertFalse(projected.contains(event.runId))
                assertFalse(projected.contains(event.callId))
            }
            assertEquals(3, reports.size)
        } finally {
            unmockkObject(AppLogRecorder)
        }
    }

    @Test fun ambiguousToolCodesAndUnknownOutcomesKeepTheirRecordedDispatchEvidence() = runBlocking {
        val reports = mutableListOf<Triple<String?, Map<String, Any?>, String?>>()
        val cases = listOf(
            Triple("NOT_DISPATCHED", true, null),
            Triple("DUPLICATE_ACTION", false, null),
            Triple("UNSUPPORTED_OPERATION", false, null),
            Triple("PRIVATE_PROVIDER_CODE", true, null),
            Triple("INVALID_ARGUMENTS", false, "INVALID_ARGUMENTS"),
            Triple("TOOL_OUTCOME_UNKNOWN", false, "TOOL_OUTCOME_UNKNOWN")
        )
        mockkObject(AppLogRecorder)
        try {
            every { AppLogRecorder.record("Tool", any(), "E", any(), any(), any(), any()) } answers {
                reports.add(Triple(arg(3), arg(5), arg(6)))
                Unit
            }
            for ((index, case) in cases.withIndex()) {
                val (code, dispatched, expectedCode) = case
                val event = recorder.startTool("ambiguous-run", index, "ambiguous-call-$index", "github_read", "github_read", buildJsonObject {}, startedAt = 10L)
                recorder.finishTool(event.eventId, AgentToolResult(event.callId, ToolResultContent.Text("private tool failure"), true, errorCode = code, dispatched = dispatched), 20L)

                val receipt = requireNotNull(dev.chungjungsoo.gptmobile.data.agent.ToolResultCheckpoint.execution(dao.rows.last()))
                assertEquals(code, receipt.getValue("error_code").jsonPrimitive.content)
                assertEquals(dispatched.toString(), receipt.getValue("dispatched").jsonPrimitive.content)
                val (publicCode, fields, source) = reports.last()
                assertEquals(expectedCode, publicCode)
                assertEquals("TOOL_RESULT", source)
                val context = IssueReportContext.fromFields(requireNotNull(source), fields)
                assertEquals(dispatched, context.dispatched)
                assertEquals(if (dispatched) "tool_execution" else "tool_precheck", context.stage)
                assertEquals(null, context.retryable)
                assertEquals(null, context.resumeAllowed)
                assertEquals(if (code == "TOOL_OUTCOME_UNKNOWN") true else null, context.requiresReconciliation)
                assertEquals(null, context.remoteAcceptance)
            }
            assertEquals(cases.size, reports.size)
        } finally {
            unmockkObject(AppLogRecorder)
        }
    }

    @Test fun normalizedPrecheckIsRecoverableButUncertainPriorWriteRemainsBlocked() = runBlocking {
        val precheck = recorder.startTool("run", 0, "precheck", "github_write", "github_write", buildJsonObject {}, startedAt = 10L)
        recorder.finishTool(precheck.eventId, AgentToolResult("precheck", ToolResultContent.Text("Invalid arguments"), true, errorCode = "INVALID_ARGUMENTS", dispatched = false), 20L)
        assertTrue(dev.chungjungsoo.gptmobile.data.agent.ToolResultCheckpoint.confirmsNoEffect(dao.rows.single()))
        val unknown = recorder.startTool("run", 1, "unknown", "github_write", "github_write", buildJsonObject {}, startedAt = 30L)
        recorder.finishTool(unknown.eventId, AgentToolResult("unknown", ToolResultContent.Text("Previous write is unreconciled"), true, errorCode = "TOOL_OUTCOME_UNKNOWN", dispatched = false), 40L)
        assertEquals(false, dev.chungjungsoo.gptmobile.data.agent.ToolResultCheckpoint.confirmsNoEffect(dao.rows.last()))
    }

    @Test fun failedLegacyResultsRetainACorrelatedRecoveryReceiptAndCompletePayload() = runBlocking {
        val event = recorder.startTool("run-dns", 0, "dns-call", "web_search", "web_search", buildJsonObject {}, startedAt = 100L)
        recorder.finishTool(event.eventId, AgentToolResult("dns-call", ToolResultContent.Text("UnknownHostException: search.example"), true), completedAt = 125L)
        val stored = dao.rows.single()
        val receipt = requireNotNull(dev.chungjungsoo.gptmobile.data.agent.ToolResultCheckpoint.execution(stored))
        assertEquals(ToolEventStatus.FAILED, stored.status)
        assertEquals("DNS_RESOLUTION_FAILED", receipt.getValue("error_code").jsonPrimitive.content)
        assertEquals("run-dns", receipt.getValue("run_id").jsonPrimitive.content)
        assertEquals(event.eventId, receipt.getValue("event_id").jsonPrimitive.content)
        assertEquals("100", receipt.getValue("started_at").jsonPrimitive.content)
        assertEquals("125", receipt.getValue("completed_at").jsonPrimitive.content)
        assertEquals("UnknownHostException: search.example", stored.recoveryResult())
    }

    @Test fun healthMeasurementsNeverEnterPersistedTracesOrRecoveryCheckpoints() = runBlocking {
        val event = recorder.startTool("health-run", 0, "health-call", "health_connect_summary", "health_connect_summary", buildJsonObject { put("sensitive_argument", "private-987654") }, startedAt = 1L)
        val live = AgentToolResult(
            "health-call",
            ToolResultContent.Text("private-987654"),
            true,
            traceContent = ToolResultContent.Text("short display"),
            retainedContent = ToolResultContent.Text("full-private-987654")
        )
        recorder.finishTool(event.eventId, live, 2L, "private-987654 error")
        val stored = dao.rows.single()
        assertEquals("{}", stored.arguments)
        assertEquals(dev.chungjungsoo.gptmobile.data.health.HealthConnectTools.REDACTED, stored.result)
        assertEquals(ToolEventResultType.TEXT, stored.resultType)
        assertTrue(!stored.error.orEmpty().contains("987654"))
        assertEquals(ToolResultContent.Text("private-987654"), live.content)
    }

    private val dao = FakeAgentPersistenceDao()
    private val runDao = FakeAgentRunDao()
    private val recorder = ToolEventRecorder(dao, runDao, eventIdFactory = { "event-${dao.rows.size + 1}" })

    @Test fun nativeCheckpointPreservesDispatchAndSharedResultIdentity() = runBlocking {
        val event = recorder.startTool(
            "ci-run",
            0,
            "saved-jobs",
            "github_ci",
            "github_ci__selected",
            buildJsonObject { put("action", "jobs") },
            startedAt = 1L
        )
        val result = AgentToolResult(
            "saved-jobs",
            ToolResultContent.Json(buildJsonObject { put("total_count", 0) }),
            false,
            sharedResult = true,
            dispatched = false,
            executionReceipt = buildJsonObject { put("schema", "github.dispatch.v1") }
        )
        recorder.finishTool(event.eventId, result, 2L)
        val saved = dao.rows.single()
        val receipt = requireNotNull(ToolResultCheckpoint.execution(saved))
        assertEquals("saved-jobs", receipt["checkpoint_call_id"]?.jsonPrimitive?.content)
        assertEquals("github_ci__selected", receipt["checkpoint_tool"]?.jsonPrimitive?.content)
        assertEquals("ci-run", receipt["run_id"]?.jsonPrimitive?.content)
        assertEquals(event.eventId, receipt["event_id"]?.jsonPrimitive?.content)
        assertEquals("true", receipt["checkpoint_shared_result"]?.jsonPrimitive?.content)
        assertEquals("false", receipt["checkpoint_dispatched"]?.jsonPrimitive?.content)
    }

    @Test
    fun gatewayCheckpointKeepsFullResearchThroughSerializationAndPersistence() = runBlocking {
        val research = "Verified evidence 😀 https://example.org/source\n".repeat(4000)
        val arguments = buildJsonObject { put("query", "Complete query".repeat(1000)) }
        val trace = ToolTraceSession("run-1", emptyList(), recorder, java.util.concurrent.atomic.AtomicInteger())
        val started = GatewayProgress(event = "tool_started", toolSource = "gateway", toolCallId = "call-web", toolName = "web_search", toolArgs = arguments)
        trace.gateway(started)
        val completed = Json.decodeFromString<GatewayProgress>(
            Json.encodeToString(GatewayProgress.serializer(), started.copy(event = "tool_completed", status = "completed", message = "Short UI summary", toolResult = research))
        )
        val state = trace.gateway(completed)
        assertEquals(research, dao.rows.single().result)
        assertEquals(arguments.toString(), dao.rows.single().arguments)
        assertEquals(research.toByteArray(Charsets.UTF_8).size, state?.metrics?.resultBytes)
    }

    @Test
    fun resumedGatewayStreamPreservesResearchEvenWhenStartWasNotReplayed() = runBlocking {
        val trace = ToolTraceSession("run-1", emptyList(), recorder, java.util.concurrent.atomic.AtomicInteger())
        trace.gateway(GatewayProgress(event = "prefetch_completed", toolSource = "gateway", toolCallId = "preload-1", toolName = "read_url", toolResult = "Full preloaded evidence", toolArgs = buildJsonObject { put("url", "https://example.org") }))
        assertEquals("Full preloaded evidence", dao.rows.single().result)
        assertEquals(ToolEventStatus.COMPLETED, dao.rows.single().status)
    }

    @Test
    fun startTool_recordsRunningEventWithStableCallIdAndCallerSequence() = runBlocking {
        val event = recorder.startTool(
            runId = "run-1",
            sequence = 7,
            callId = "call-exact",
            toolName = "search",
            modelToolName = "web__search",
            arguments = buildJsonObject { put("query", "weather") },
            connectionUid = "connection-1",
            connectionName = "Web",
            startedAt = 100L
        )

        assertEquals("event-1", event.eventId)
        assertEquals("call-exact", event.callId)
        assertEquals(7, event.sequence)
        assertEquals("search", event.toolName)
        assertEquals("web__search", event.modelToolName)
        assertEquals("""{"query":"weather"}""", event.arguments)
        assertEquals("connection-1", event.connectionUidSnapshot)
        assertEquals("Web", event.connectionNameSnapshot)
        assertEquals(ToolEventStatus.RUNNING, event.status)
        assertEquals(100L, event.startedAt)
        assertEquals(event, dao.rows.single())
    }

    @Test
    fun startTool_recreatedTraceContinuesTheDurableRunSequence() = runBlocking {
        val firstTrace = ToolTraceSession("run-1", emptyList(), recorder, java.util.concurrent.atomic.AtomicInteger())
        firstTrace.gateway(GatewayProgress(event = "tool_started", toolSource = "gateway", toolCallId = "saved-call", toolName = "read_url"))
        firstTrace.gateway(GatewayProgress(event = "tool_completed", toolSource = "gateway", toolCallId = "saved-call", toolName = "read_url", toolResult = "Saved original evidence"))
        val saved = dao.rows.single()
        val resumedTrace = ToolTraceSession("run-1", emptyList(), recorder, java.util.concurrent.atomic.AtomicInteger())
        resumedTrace.gateway(GatewayProgress(event = "tool_started", toolSource = "gateway", toolCallId = "next-call", toolName = "read_url"))

        assertEquals(listOf(0, 1), dao.rows.map { it.sequence })
        assertEquals(saved, dao.rows.first())
        assertEquals("next-call", dao.rows.last().callId)
        assertEquals(ToolEventStatus.RUNNING, dao.rows.last().status)
    }

    @Test
    fun startTool_duplicateCallKeepsItsFirstReceiptAndDoesNotConsumeTheNextSequence() = runBlocking {
        val first = recorder.startTool("run-1", 0, "saved-call", "read", "read__first", buildJsonObject { put("path", "first") }, startedAt = 100L)
        val repeated = recorder.startTool("run-1", 99, "saved-call", "other", "other__second", buildJsonObject { put("path", "second") }, startedAt = 200L)
        val next = recorder.startTool("run-1", 0, "next-call", "read", "read__first", buildJsonObject {}, startedAt = 300L)

        assertEquals(first, repeated)
        assertEquals(first, dao.rows.first())
        assertEquals(1, next.sequence)
        assertEquals(2, dao.rows.size)
    }

    @Test fun startTool_continuesSequenceWhenResumingAnExistingRun() = runBlocking {
        val original = recorder.startTool("resumed-run", 6, "old-call", "search", "web__search", buildJsonObject {}, startedAt = 10L)
        val resumed = recorder.startTool("resumed-run", 0, "new-call", "search", "web__search", buildJsonObject {}, startedAt = 20L)

        assertEquals(6, original.sequence)
        assertEquals(7, resumed.sequence)
        assertEquals(listOf(6, 7), dao.rows.map(ToolEvent::sequence))
    }

    @Test
    fun startTool_preservesCompleteUtf8Arguments() = runBlocking {
        val value = "a".repeat(65535) + "\uD83D\uDE00"

        val event = recorder.startTool(
            runId = "run-1",
            sequence = 0,
            callId = "call-1",
            toolName = "echo",
            modelToolName = "echo",
            arguments = buildJsonObject { put("value", value) },
            startedAt = 100L
        )

        assertEquals(buildJsonObject { put("value", value) }.toString(), event.arguments)
        assertTrue('\uFFFD' !in event.arguments)
        assertTrue(!event.arguments.last().isSurrogate())
    }

    @Test
    fun finishTool_updatesStartedEventWithTextJsonAndResourceLinks() = runBlocking {
        val text = recorder.startTool("run-1", 0, "call-text", "echo", "echo", buildJsonObject {}, startedAt = 100L)
        recorder.finishTool(text.eventId, AgentToolResult("call-text", ToolResultContent.Text("ok"), isError = false), completedAt = 110L)

        val json = recorder.startTool("run-1", 1, "call-json", "lookup", "lookup", buildJsonObject {}, startedAt = 120L)
        recorder.finishTool(json.eventId, AgentToolResult("call-json", ToolResultContent.Json(buildJsonObject { put("answer", 42) }), isError = false), completedAt = 130L)

        val links = recorder.startTool("run-1", 2, "call-links", "files", "files", buildJsonObject {}, startedAt = 140L)
        recorder.finishTool(
            links.eventId,
            AgentToolResult(
                "call-links",
                ToolResultContent.ResourceLinks(
                    listOf(
                        AgentResourceLink(uri = "file://one", name = "One", mimeType = "text/plain"),
                        AgentResourceLink(uri = "file://two")
                    )
                ),
                isError = false
            ),
            completedAt = 150L
        )

        assertEquals(
            listOf(ToolEventResultType.TEXT, ToolEventResultType.JSON, ToolEventResultType.RESOURCE_LINKS),
            dao.rows.map { it.resultType }
        )
        assertEquals("ok", dao.rows[0].result)
        assertEquals("""{"answer":42}""", dao.rows[1].result)
        val serializedLinks = Json.parseToJsonElement(dao.rows[2].result!!).jsonArray[0].jsonObject
        assertEquals("file://one", serializedLinks.getValue("uri").jsonPrimitive.content)
        assertEquals("One", serializedLinks.getValue("name").jsonPrimitive.content)
        assertEquals("text/plain", serializedLinks.getValue("mimeType").jsonPrimitive.content)
        assertEquals(setOf("uri", "name", "mimeType"), Json.parseToJsonElement(dao.rows[2].result!!).jsonArray[1].jsonObject.keys)
        assertEquals(listOf(ToolEventStatus.COMPLETED, ToolEventStatus.COMPLETED, ToolEventStatus.COMPLETED), dao.rows.map { it.status })
        assertEquals(listOf("call-text", "call-json", "call-links"), dao.rows.map { it.callId })
    }

    @Test
    fun finishTool_successfulDelegationMarkerOverridesContradictoryOuterError() = runBlocking {
        val event = recorder.startTool(
            "run-1",
            0,
            "delegate-call",
            "delegate_to_model",
            "delegate_to_model",
            buildJsonObject {},
            startedAt = 100L
        )

        recorder.finishTool(
            eventId = event.eventId,
            result = AgentToolResult(
                "delegate-call",
                ToolResultContent.Text("<!-- delegation:local -->\nReviewed delegated evidence"),
                isError = true
            ),
            completedAt = 110L,
            error = "incorrect outer failure"
        )

        val stored = dao.rows.single()
        assertEquals(ToolEventStatus.COMPLETED, stored.status)
        assertEquals(false, stored.isError)
        assertEquals(null, stored.error)
        assertTrue(stored.result.orEmpty().contains("Reviewed delegated evidence"))
    }

    @Test
    fun finishTool_preservesCompleteResultAndMarksErrorsFailed() = runBlocking {
        val event = recorder.startTool("run-1", 0, "call-error", "echo", "echo", buildJsonObject {}, startedAt = 100L)

        recorder.finishTool(
            eventId = event.eventId,
            result = AgentToolResult("call-error", ToolResultContent.Text("a".repeat(70 * 1024)), isError = true),
            completedAt = 110L,
            error = "boom"
        )

        val stored = dao.rows.single()
        assertEquals(ToolEventStatus.FAILED, stored.status)
        assertEquals(true, stored.isError)
        assertEquals("boom", stored.error)
        assertEquals(110L, stored.completedAt)
        assertTrue(stored.result!!.toByteArray(Charsets.UTF_8).size >= 70 * 1024)
    }

    @Test
    fun finishTool_preservesFullContentAlongsideItsDisplayTrace() = runBlocking {
        val event = recorder.startTool("run-1", 0, "call-trace", "image", "image", buildJsonObject {}, startedAt = 100L)

        recorder.finishTool(
            eventId = event.eventId,
            result = AgentToolResult(
                callId = "call-trace",
                content = ToolResultContent.Text("safe model result"),
                isError = false,
                traceContent = ToolResultContent.Text("image/png omitted from model context")
            ),
            completedAt = 110L
        )

        assertEquals("image/png omitted from model context", dao.rows.single().displayResult())
        assertEquals("safe model result", dao.rows.single().recoveryResult())
    }

    @Test
    fun finishTool_callIdMismatchReturnsNullAndDoesNotWrite() = runBlocking {
        val event = recorder.startTool("run-1", 0, "call-expected", "echo", "echo", buildJsonObject {}, startedAt = 100L)

        val finished = recorder.finishTool(
            eventId = event.eventId,
            result = AgentToolResult("call-other", ToolResultContent.Text("wrong"), isError = false),
            completedAt = 110L
        )

        assertEquals(null, finished)
        assertEquals(event, dao.rows.single())
    }

    @Test
    fun finishTool_cancelBeforeFinishReturnsNullAndPreservesCanceledRow() = runBlocking {
        val event = recorder.startTool("run-1", 0, "call-1", "echo", "echo", buildJsonObject {}, startedAt = 100L)
        recorder.cancelRun("run-1", completedAt = 105L)
        val canceled = dao.rows.single()

        val finished = recorder.finishTool(
            eventId = event.eventId,
            result = AgentToolResult("call-1", ToolResultContent.Text("late"), isError = false),
            completedAt = 110L
        )

        assertEquals(null, finished)
        assertEquals(canceled, dao.rows.single())
    }

    @Test
    fun finishTool_duplicateFinishReturnsNullAndPreservesFirstTerminalRow() = runBlocking {
        val event = recorder.startTool("run-1", 0, "call-1", "echo", "echo", buildJsonObject {}, startedAt = 100L)
        val first = recorder.finishTool(
            eventId = event.eventId,
            result = AgentToolResult("call-1", ToolResultContent.Text("first"), isError = false),
            completedAt = 110L
        )

        val second = recorder.finishTool(
            eventId = event.eventId,
            result = AgentToolResult("call-1", ToolResultContent.Text("second"), isError = false),
            completedAt = 120L
        )

        assertEquals(null, second)
        assertEquals(first, dao.rows.single())
    }

    @Test
    fun finishTool_preservesOversizedJsonForRecovery() = runBlocking {
        val event = recorder.startTool("run-1", 0, "call-json", "lookup", "lookup", buildJsonObject {}, startedAt = 100L)

        recorder.finishTool(
            eventId = event.eventId,
            result = AgentToolResult(
                "call-json",
                ToolResultContent.Json(buildJsonObject { put("value", "a".repeat(70 * 1024)) }),
                isError = false
            ),
            completedAt = 110L
        )

        val stored = dao.rows.single()
        assertEquals(ToolEventResultType.JSON, stored.resultType)
        assertTrue(stored.result!!.toByteArray(Charsets.UTF_8).size >= 70 * 1024)
    }

    @Test
    fun finishTool_preservesOversizedResourceLinksForRecovery() = runBlocking {
        val event = recorder.startTool("run-1", 0, "call-links", "files", "files", buildJsonObject {}, startedAt = 100L)

        recorder.finishTool(
            eventId = event.eventId,
            result = AgentToolResult(
                "call-links",
                ToolResultContent.ResourceLinks(
                    listOf(AgentResourceLink(uri = "file://${"a".repeat(70 * 1024)}"))
                ),
                isError = false
            ),
            completedAt = 110L
        )

        val stored = dao.rows.single()
        assertEquals(ToolEventResultType.RESOURCE_LINKS, stored.resultType)
        assertTrue(stored.result!!.toByteArray(Charsets.UTF_8).size >= 70 * 1024)
    }

    @Test
    fun cancelRun_marksOnlyActiveEventsCanceled() = runBlocking {
        dao.rows += event("done", "run-1", 0, ToolEventStatus.COMPLETED, completedAt = 90L)
        dao.rows += event("running", "run-1", 1, ToolEventStatus.RUNNING)
        dao.rows += event("pending", "run-1", 2, ToolEventStatus.PENDING)
        dao.rows += event("other", "run-2", 0, ToolEventStatus.RUNNING)

        recorder.cancelRun("run-1", completedAt = 200L)

        assertEquals(ToolEventStatus.COMPLETED, dao.rows[0].status)
        assertEquals(90L, dao.rows[0].completedAt)
        assertEquals(ToolEventStatus.CANCELED, dao.rows[1].status)
        assertEquals(200L, dao.rows[1].completedAt)
        assertEquals(ToolEventStatus.CANCELED, dao.rows[2].status)
        assertEquals(ToolEventStatus.RUNNING, dao.rows[3].status)
    }

    @Test
    fun getEventsReturnsOrderedRowsAndEmptySetDoesNotQueryDao() = runBlocking {
        dao.rows += event("event-3", "run-2", 1, ToolEventStatus.COMPLETED)
        dao.rows += event("event-1", "run-1", 2, ToolEventStatus.COMPLETED)
        dao.rows += event("event-2", "run-1", 1, ToolEventStatus.COMPLETED)

        assertEquals(listOf("event-2", "event-1"), recorder.getEvents("run-1").map { it.eventId })
        assertEquals(listOf("event-2", "event-1", "event-3"), recorder.getEvents(setOf("run-2", "run-1")).map { it.eventId })

        dao.bulkQueryCount = 0
        assertEquals(emptyList<ToolEvent>(), recorder.getEvents(emptySet()))
        assertEquals(0, dao.bulkQueryCount)
    }

    @Test
    fun observeChat_delegatesPositiveChatIdsToDao() = runBlocking {
        val orderedEvents = listOf(
            event("event-2", "run-a", 2, ToolEventStatus.RUNNING),
            event("event-1", "run-b", 1, ToolEventStatus.COMPLETED)
        )
        dao.observedToolEvents.value = orderedEvents

        assertEquals(orderedEvents.map { it.eventId }, recorder.observeChat(42).first().map { it.eventId })
        assertEquals(listOf(42), dao.observedChatIds)
    }

    @Test
    fun observeChat_zeroChatIdEmitsEmptyListWithoutQueryingDao() = runBlocking {
        dao.observedToolEvents.value = listOf(event("event-1", "run-1", 0, ToolEventStatus.RUNNING))

        assertEquals(emptyList<ToolEvent>(), recorder.observeChat(0).first())
        assertEquals(emptyList<Int>(), dao.observedChatIds)
    }

    @Test
    fun observeChat_negativeChatIdEmitsEmptyListWithoutQueryingDao() = runBlocking {
        dao.observedToolEvents.value = listOf(event("event-1", "run-1", 0, ToolEventStatus.RUNNING))

        assertEquals(emptyList<ToolEvent>(), recorder.observeChat(-1).first())
        assertEquals(emptyList<Int>(), dao.observedChatIds)
    }

    private fun event(
        eventId: String,
        runId: String,
        sequence: Int,
        status: String,
        completedAt: Long? = null
    ) = ToolEvent(
        eventId = eventId,
        runId = runId,
        sequence = sequence,
        callId = "call-$eventId",
        connectionUidSnapshot = null,
        connectionNameSnapshot = null,
        toolName = "tool",
        modelToolName = "tool",
        arguments = "{}",
        result = null,
        resultType = null,
        status = status,
        completedAt = completedAt
    )
}

private class FakeAgentRunDao :
    AgentRunDao,
    UnusedPolicySnapshotAccess {
    override suspend fun ownsPendingDecision(runId: String, chatId: Int, messageId: Int, profileUid: String): Boolean = false
    override suspend fun chatsWithRecordedOutcome(status: String): List<RecordedChatOutcome> = emptyList()
    override suspend fun gatewayDiagnosticStates(baseUrl: String, profileUid: String): List<GatewayRunDiagnosticState> = emptyList()
    override suspend fun recordGatewayCancellation(runId: String, jobId: String, receipt: String): Int = 0
    override suspend fun finishGatewayRecovery(runId: String, status: String, completedAt: Long, terminalError: String?): Int = 0
    override suspend fun replaceMeasuredUsage(runId: String, inputTokens: Int?, outputTokens: Int?, totalTokens: Int?): Int = 0
    override suspend fun rawGetById(runId: String): AgentRun? = getById(runId)
    override suspend fun rawGetByChatId(chatId: Int): List<AgentRun> = getByChatId(chatId)
    override suspend fun sessionAuditRuns(chatId: Int, currentRunId: String, beforeUserMessageId: Int): List<AgentRun> = emptyList()
    override suspend fun rawCombinedTerminalOwners(): List<AgentRun> = combinedTerminalOwners()
    override suspend fun rawGetRecoverableGatewayRuns(): List<AgentRun> = getRecoverableGatewayRuns()
    override fun rawObserveByChatId(chatId: Int): Flow<List<AgentRun>> = observeByChatId(chatId)
    override fun rawObserveActive(): Flow<List<AgentRun>> = observeActive()
    override fun rawObserveRecent(limit: Int): Flow<List<AgentRun>> = observeRecent(limit)

    override fun observeHomeActivity(limit: Int): Flow<List<dev.chungjungsoo.gptmobile.data.model.SettingsHomeActivity>> = MutableStateFlow(emptyList())
    override fun observeActive(): Flow<List<AgentRun>> = MutableStateFlow(emptyList())
    override fun observeUnreportedOutputLengths(limit: Int): Flow<List<dev.chungjungsoo.gptmobile.data.database.dao.RunOutputLength>> = MutableStateFlow(emptyList())

    var advancedSequence: Pair<String, Int>? = null
    val runs = mutableMapOf<String, AgentRun>()
    val ownedMessageSlots = mutableMapOf<Int, Pair<String, Long>>()

    override suspend fun upsert(run: AgentRun) {
        runs[run.runId] = run
    }
    override suspend fun getById(runId: String): AgentRun? = runs[runId]
    override suspend fun getByChatId(chatId: Int): List<AgentRun> = runs.values.filter { it.chatId == chatId }
    override suspend fun discardInterrupted(runId: String, expectedFence: Long, completedAt: Long): Int {
        val run = runs[runId] ?: return 0
        if (run.ownershipFence != expectedFence ||
            run.gatewayJobId != null ||
            run.status !in setOf("INTERRUPTED", "FAILED", "PARTIAL", "EVIDENCE_MISSING", "BLOCKED") ||
            ownedMessageSlots[run.assistantMessageId] != (run.runId to run.ownershipFence)
        ) {
            return 0
        }
        runs[runId] = run.copy(status = "CANCELED", completedAt = completedAt, terminalError = null)
        return 1
    }
    override fun observeByChatId(chatId: Int): Flow<List<AgentRun>> = MutableStateFlow(emptyList())
    override fun observeRecent(limit: Int): Flow<List<AgentRun>> = MutableStateFlow(emptyList())
    override suspend fun updateStatus(
        runId: String,
        status: String,
        startedAt: Long?,
        completedAt: Long?,
        terminalError: String?
    ) = Unit
    override suspend fun markRunning(runId: String, startedAt: Long): Int = 0
    override suspend fun finishRunning(runId: String, status: String, completedAt: Long, terminalError: String?): Int = 0
    override suspend fun finishQueued(runId: String, status: String, completedAt: Long, terminalError: String?): Int = 0
    override suspend fun finishActive(runId: String, status: String, completedAt: Long, terminalError: String?): Int = 0
    override suspend fun interruptActiveRuns(completedAt: Long): Int = 0
    override suspend fun bindGatewayJob(runId: String, jobId: String, baseUrl: String): Int = 0
    override suspend fun advanceGatewaySequence(runId: String, sequence: Int): Int {
        advancedSequence = runId to sequence
        return 1
    }
    override suspend fun advanceGatewayJobSequence(runId: String, jobId: String, sequence: Int): Int {
        advancedSequence = runId to sequence
        return 1
    }
    override suspend fun updateUsage(
        runId: String,
        inputTokens: Int?,
        outputTokens: Int?,
        totalTokens: Int?
    ): Int = 0
    override suspend fun getRecoverableGatewayRuns(): List<AgentRun> = emptyList()
    override suspend fun combinedTerminalOwners(): List<AgentRun> = emptyList()
}

private class FakeAgentPersistenceDao :
    AgentPersistenceDao,
    UnusedPolicySnapshotAccess {
    override suspend fun copyProjectMembership(sourceId: Int, duplicateId: Int) = unused<Unit>()
    override suspend fun markPrivacyModeUsed(chatId: Int) = unused<Unit>()
    override suspend fun hasAcceptedChatMessages(chatId: Int): Boolean = unused()
    override suspend fun blankInterruptedReplies(): List<String> = unused()
    override suspend fun ownedInterruptedReply(runId: String): MessageV2? = unused()

    override suspend fun combinedFinalMessage(chatId: Int, userId: Int): dev.chungjungsoo.gptmobile.data.database.entity.CombinedFinalMessage? = null
    override suspend fun insertCombinedFinalMessage(row: dev.chungjungsoo.gptmobile.data.database.entity.CombinedFinalMessage) {
        error("Not used in tool recorder tests")
    }
    override suspend fun providerWaits(): List<dev.chungjungsoo.gptmobile.data.agent.ProviderWait> = emptyList()
    override fun observeProviderWaitDeadlines(chatId: Int): Flow<List<dev.chungjungsoo.gptmobile.data.agent.ProviderWaitDeadline>> = kotlinx.coroutines.flow.flowOf(emptyList())
    override fun observeProviderWaitRows(runIds: List<String>): Flow<List<dev.chungjungsoo.gptmobile.data.agent.ProviderWait>> = kotlinx.coroutines.flow.flowOf(emptyList())
    override suspend fun rawProviderWait(runId: String): dev.chungjungsoo.gptmobile.data.agent.ProviderWait? = null
    override suspend fun terminalProviderWaitIds(): List<String> = emptyList()
    override suspend fun markClaimedProviderWaiting(runId: String, fence: Long): Int = 0
    override suspend fun saveProviderWait(row: dev.chungjungsoo.gptmobile.data.agent.ProviderWait) {
        error("Not used in tool recorder tests")
    }
    override suspend fun markProviderWaiting(runId: String, fence: Long): Int = 0
    override suspend fun markRunningProviderWaiting(runId: String, fence: Long): Int = 0
    override suspend fun markRunningMemoryWaiting(runId: String, fence: Long): Int = 0
    override suspend fun claimProviderWait(runId: String, fence: Long): Int = 0
    override suspend fun blockProviderWait(runId: String, reason: String, completedAt: Long): Int = 0

    override suspend fun markProviderResumeRunning(runId: String, fence: Long, startedAt: Long): Int = 0

    override suspend fun rawSynthesisRunsForTurn(chatId: Int, userId: Int): List<AgentRun> = synthesisRunsForTurn(chatId, userId)
    override suspend fun rawGetCompletedRuns(chatId: Int): List<AgentRun> = getCompletedRuns(chatId)
    override suspend fun rawGetIncompleteRuns(chatId: Int, userMessageIds: List<Int>): List<AgentRun> = getIncompleteRuns(chatId, userMessageIds)
    override suspend fun rawSessionAuditToolFailures(runIds: List<String>): List<dev.chungjungsoo.gptmobile.data.github.GitHubSessionToolFailure> = emptyList()
    override suspend fun sessionAuditLegacyChoiceFailureIds(runIds: List<String>, afterEventId: String?): List<String> = emptyList()
    override suspend fun sessionAuditInvocationCounts(runIds: List<String>): List<dev.chungjungsoo.gptmobile.data.github.GitHubSessionInvocationCount> = emptyList()
    override suspend fun sessionAuditToolCounts(runId: String): List<dev.chungjungsoo.gptmobile.data.github.GitHubSessionToolCount> = emptyList()
    override suspend fun rawRecoveryRun(runId: String): AgentRun? = recoveryRun(runId)

    override suspend fun synthesisRunsForTurn(chatId: Int, userId: Int): List<AgentRun> = unused()
    override suspend fun combinedDeliveryCheckpoint(runId: String, revisionId: String): dev.chungjungsoo.gptmobile.data.database.entity.CombinedDeliveryCheckpoint? = unused()
    override suspend fun rawCombinedDeliveryCheckpoint(runId: String, revisionId: String): dev.chungjungsoo.gptmobile.data.database.entity.CombinedDeliveryCheckpoint? = unused()
    override suspend fun upsertCombinedDeliveryCheckpoint(row: dev.chungjungsoo.gptmobile.data.database.entity.CombinedDeliveryCheckpoint) = unused<Unit>()
    override suspend fun deleteCombinedModels(chatId: Int, profileUids: List<String>) = unused<Unit>()
    override suspend fun archiveCombinedSegments(runId: String, archivedRunId: String) = unused<Unit>()
    override suspend fun advanceCombinedFence(runId: String, expectedFence: Long, nextFence: Long): Int = unused()
    override suspend fun publication(key: String): dev.chungjungsoo.gptmobile.data.chat.ReplyPublication? = null
    override suspend fun nextPublicationSequence(): Long = 1
    override suspend fun savePublication(row: dev.chungjungsoo.gptmobile.data.chat.ReplyPublication) = Unit

    override suspend fun answerSegmentsForChat(chatId: Int): List<dev.chungjungsoo.gptmobile.data.database.entity.AnswerSegment> = emptyList()
    override suspend fun answerSegments(runId: String): List<dev.chungjungsoo.gptmobile.data.database.entity.AnswerSegment> = emptyList()
    override suspend fun rawAnswerSegments(runId: String): List<dev.chungjungsoo.gptmobile.data.database.entity.AnswerSegment> = emptyList()
    override suspend fun insertAnswerSegments(segments: List<dev.chungjungsoo.gptmobile.data.database.entity.AnswerSegment>) = Unit
    override suspend fun clearAnswerSegments(runId: String) = Unit

    override suspend fun combinedDocumentOwner(messageId: Int): MessageV2? = unused()
    override suspend fun insertCombinedDurableBlocks(blocks: List<dev.chungjungsoo.gptmobile.data.database.entity.CombinedDurableBlock>) = unused<Unit>()
    override suspend fun combinedDurableBlockPage(runId: String, payloadId: String, first: Int, count: Int): List<dev.chungjungsoo.gptmobile.data.database.entity.CombinedDurableBlock> = unused()
    override suspend fun combinedSharedBlocks(runId: String, payloadIds: List<String>): List<dev.chungjungsoo.gptmobile.data.database.entity.CombinedDurableBlock> = unused()
    override suspend fun insertCombinedDeliveryRecords(records: List<dev.chungjungsoo.gptmobile.data.database.entity.CombinedDeliveryRecord>) = unused<Unit>()
    override suspend fun combinedDeliveryRecord(runId: String, revisionId: String, fence: Long, chainDigest: String): dev.chungjungsoo.gptmobile.data.database.entity.CombinedDeliveryRecord? = unused()
    override suspend fun insertCombinedFinalManifest(manifest: dev.chungjungsoo.gptmobile.data.database.entity.CombinedFinalManifest) = unused<Unit>()
    override suspend fun combinedFinalManifest(id: String): dev.chungjungsoo.gptmobile.data.database.entity.CombinedFinalManifest? = unused()
    override suspend fun insertCombinedFinalBlockIndexes(blocks: List<dev.chungjungsoo.gptmobile.data.database.entity.CombinedFinalBlockIndex>) = unused<Unit>()
    override suspend fun combinedFinalBlockIndexPage(manifestId: String, first: Int, count: Int): List<dev.chungjungsoo.gptmobile.data.database.entity.CombinedFinalBlockIndex> = unused()
    override suspend fun markCombinedManifestCommitted(id: String, fence: Long, committedAt: Long): Int = unused()
    override suspend fun combinedFinalManifestsForChat(chatId: Int): List<dev.chungjungsoo.gptmobile.data.database.entity.CombinedFinalManifest> = unused()
    override suspend fun combinedDurableBlocksForChat(chatId: Int): List<dev.chungjungsoo.gptmobile.data.database.entity.CombinedDurableBlock> = unused()
    override suspend fun combinedFinalBlockIndexesForChat(chatId: Int): List<dev.chungjungsoo.gptmobile.data.database.entity.CombinedFinalBlockIndex> = unused()
    override suspend fun personalDataToolSources(chatId: Int): List<dev.chungjungsoo.gptmobile.data.permissions.PersonalDataToolSource> = unused()

    override suspend fun removeArchiveSearchIndex(chatId: Int) = unused<Unit>()
    override suspend fun recoveryRun(runId: String): AgentRun? = unused()
    override suspend fun rawRecoveryMessage(messageId: Int): MessageV2? = unused()
    override fun observeSpeakingReply(chatId: Int, messageId: Int, runId: String, fence: Long): Flow<SpeakingReplyRow?> = unused()
    override suspend fun pendingPrompt(id: String): dev.chungjungsoo.gptmobile.data.queue.PendingPrompt? = unused()
    override suspend fun queuedGitHubCheckWatch(id: String): dev.chungjungsoo.gptmobile.data.workspace.WorkspaceRecord? = unused()
    override suspend fun consumePrompt(id: String, messageId: Int): Int = unused()
    override suspend fun firstPendingId(chatId: Int): String? = unused()
    override suspend fun activeRunCount(chatId: Int): Int = unused()
    override suspend fun rawLatestAssistantMessages(chatId: Int): List<MessageV2> = unused()

    val rows = mutableListOf<ToolEvent>()
    val observedToolEvents = MutableStateFlow(emptyList<ToolEvent>())
    val observedChatIds = mutableListOf<Int>()
    var bulkQueryCount = 0

    override fun rawObserveRecentToolEvents(limit: Int): Flow<List<ToolEvent>> = observedToolEvents.map { events ->
        events.sortedWith(compareByDescending<ToolEvent> { it.completedAt ?: it.startedAt ?: 0L }.thenByDescending { it.sequence }).take(limit)
    }

    override suspend fun insertChatRoom(chatRoom: ChatRoomV2): Long = unused()
    override suspend fun rawUpdateChatRoom(chatRoom: ChatRoomV2) = unused<Unit>()
    override suspend fun insertMessage(message: MessageV2): Long = unused()
    override suspend fun insertRun(run: AgentRun) = unused<Unit>()
    override suspend fun insertToolEvent(event: ToolEvent) {
        check(rows.none { it.eventId == event.eventId || it.runId == event.runId && it.sequence == event.sequence })
        rows += event
    }
    override suspend fun rawMaxToolEventSequence(runId: String): Int? = rows.filter { it.runId == runId }.maxOfOrNull { it.sequence }
    override suspend fun deleteMessages(messages: List<MessageV2>) = unused<Unit>()
    override suspend fun upsertModels(models: List<ChatPlatformModelV2>) = unused<Unit>()
    override suspend fun getChatRoom(chatId: Int): ChatRoomV2? = unused()
    override suspend fun rawGetMessages(chatId: Int): List<MessageV2> = unused()
    override suspend fun getModels(chatId: Int): List<ChatPlatformModelV2> = unused()
    override suspend fun getCompletedRuns(chatId: Int): List<AgentRun> = unused()
    override suspend fun getIncompleteRuns(chatId: Int, userMessageIds: List<Int>): List<AgentRun> = unused()
    override suspend fun rawGetToolEvents(runIds: List<String>): List<ToolEvent> {
        bulkQueryCount++
        return rows
            .filter { it.runId in runIds }
            .sortedWith(compareBy(ToolEvent::runId, ToolEvent::sequence))
    }
    override suspend fun persistAgentTurn(request: PersistAgentTurnRequest): PersistAgentTurnResult = unused()
    override suspend fun saveChatSnapshot(chatRoom: ChatRoomV2, messages: List<MessageV2>, chatPlatformModels: Map<String, String>) = unused<Unit>()
    override suspend fun persistAgentRetry(request: PersistAgentRetryRequest): PersistAgentRetryResult = unused()
    override suspend fun duplicateChatWithHistory(sourceChatId: Int, title: String, timestamp: Long, editedUser: MessageV2?): ChatRoomV2 = unused()
    override suspend fun archiveRunIds(chatId: Int): List<String> = emptyList()
    override suspend fun updateArchiveMessage(id: Int, content: String, thoughts: String, revisions: String, timeline: String, sources: String) = Unit
    override suspend fun updateArchiveTool(id: String, arguments: String, result: String?, error: String?) = Unit
    override suspend fun updateArchiveFlag(chatId: Int, archived: Boolean) = Unit
    override suspend fun updateMessage(message: MessageV2, playbackRevisionInsertion: VoiceRevisionInsertion?) = unused<Unit>()
    override suspend fun rawUpdateMessage(message: MessageV2) = unused<Unit>()
    override suspend fun updateRunStatus(
        runId: String,
        status: String,
        startedAt: Long?,
        completedAt: Long?,
        terminalError: String?
    ) = unused<Unit>()

    override suspend fun rawGetToolEventsForRun(runId: String): List<ToolEvent> = rows
        .filter { it.runId == runId }
        .sortedBy { it.sequence }

    override suspend fun rawGetToolEventById(eventId: String): ToolEvent? = rows.firstOrNull { it.eventId == eventId }

    override suspend fun rawGetToolEventByCall(runId: String, callId: String): ToolEvent? = rows
        .filter { it.runId == runId && it.callId == callId }
        .sortedBy { it.startedAt }
        .firstOrNull()

    override fun rawObserveToolEventsForChat(chatId: Int): Flow<List<ToolEvent>> {
        observedChatIds += chatId
        return observedToolEvents
    }

    override suspend fun finishToolEvent(
        eventId: String,
        callId: String,
        result: String,
        resultType: String,
        status: String,
        isError: Boolean,
        completedAt: Long,
        error: String?,
        expectedWaitingResult: String?
    ): Int {
        val index = rows.indexOfFirst {
            it.eventId == eventId &&
                it.callId == callId &&
                (
                    it.status in listOf(ToolEventStatus.PENDING, ToolEventStatus.RUNNING) ||
                        expectedWaitingResult != null &&
                        it.result == expectedWaitingResult &&
                        it.toolName == "github_decide" &&
                        it.modelToolName == "github_decide" &&
                        it.status in listOf(ToolEventStatus.WAITING_FOR_USER, ToolEventStatus.FAILED)
                    )
        }
        if (index < 0) return 0
        rows[index] = rows[index].copy(
            result = result,
            resultType = resultType,
            status = status,
            isError = isError,
            completedAt = completedAt,
            error = error
        )
        return 1
    }

    override suspend fun cancelActiveToolEvents(runId: String, completedAt: Long) {
        rows.replaceAll { event ->
            if (event.runId == runId && event.status in listOf(ToolEventStatus.PENDING, ToolEventStatus.RUNNING)) {
                event.copy(status = ToolEventStatus.CANCELED, completedAt = completedAt)
            } else {
                event
            }
        }
    }

    override suspend fun cancelInterruptedToolEvents(completedAt: Long) = Unit

    private fun <T> unused(): T = error("unused")
}

private fun Char.isSurrogate(): Boolean = this in '\uD800'..'\uDFFF'

/** This fixture tests event recording; policy storage is covered by real Room contract tests. */
private interface UnusedPolicySnapshotAccess : dev.chungjungsoo.gptmobile.data.database.dao.RunPolicySnapshotAccess {
    override suspend fun policyChatTemporary(chatId: Int): Boolean? = false
    override suspend fun policyRows(chatId: Int, digests: List<String>): List<dev.chungjungsoo.gptmobile.data.database.entity.RunPolicySnapshot> = emptyList()
    override suspend fun policyRowsForRuns(runIds: List<String>): List<dev.chungjungsoo.gptmobile.data.database.entity.RunPolicySnapshot> = emptyList()
    override suspend fun policyRefsForRuns(runIds: List<String>): List<dev.chungjungsoo.gptmobile.data.database.entity.AgentRunPolicyRef> = emptyList()
    override suspend fun insertPolicyRows(rows: List<dev.chungjungsoo.gptmobile.data.database.entity.RunPolicySnapshot>) = Unit
    override suspend fun insertPolicyRefs(refs: List<dev.chungjungsoo.gptmobile.data.database.entity.AgentRunPolicyRef>) = Unit
    override suspend fun removePolicyRefs(runId: String) = Unit
    override suspend fun removeUnusedPolicies(chatId: Int) = Unit
    override suspend fun rawInsertPolicyRun(run: AgentRun) = Unit
    override suspend fun rawUpsertPolicyRun(run: AgentRun) = Unit
}
