package dev.chungjungsoo.gptmobile.data.accounting

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InvocationLedgerTest {
    @Test fun preparedSearchManifestReachesPersistedInvocationThroughFinalSerializer() = runTest {
        dev.chungjungsoo.gptmobile.data.diagnostics.LocalDiagnosticsPolicy.setEnabled(true)
        try {
            val saved = mutableListOf<ModelInvocation>()
            val dao = mockk<InvocationDao>(relaxed = true)
            every { dao.recent() } returns flowOf(emptyList())
            coEvery { dao.save(any()) } answers { saved += firstArg<ModelInvocation>() }
            val database = mockk<ChatDatabaseV2>()
            every { database.invocationDao() } returns dao
            val record = "[S1] https://publisher.example/report\nThe launch was not approved.\n"
            val source = dev.chungjungsoo.gptmobile.data.network.SearchEvidenceSource.capture("S1", "https://publisher.example/report", "The launch was not approved.", "The launch was not approved.", "PAGE_EXCERPT", true, record)
            val manifest = dev.chungjungsoo.gptmobile.data.network.SearchEvidenceDispatch(listOf(source))
            val native = object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    assertEquals(null, kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.network.SearchEvidenceDispatch])
                    val dispatch = requireNotNull(kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext])
                    val runtime = dev.chungjungsoo.gptmobile.data.context.RuntimeFingerprint("connection", "route", "credential", "model", "model", "epoch", "template", "allocation")
                    val admission = dev.chungjungsoo.gptmobile.data.context.RequestAdmission.prepare("payload", "primary", dev.chungjungsoo.gptmobile.data.context.CapacitySnapshot(runtime, 10000), dev.chungjungsoo.gptmobile.data.context.RequestMeasurement(1, 1, dev.chungjungsoo.gptmobile.data.context.TokenMeasurementKind.UTF8_ESTIMATE), 100, "permissions").receipt
                    dispatch.serialized("""{"messages":[{"role":"user","content":${kotlinx.serialization.json.JsonPrimitive(record)}}]}""", admission.copy(physicalAttemptId = "first"))
                    dispatch.armHttp()
                    requireNotNull(dispatch.takeHttpTrace()).mark(dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.REQUEST_BODY_END)
                    dispatch.serialized("""{"messages":[{"role":"user","content":"No retained source"}]}""", admission.copy(physicalAttemptId = "second"))
                    dispatch.armHttp()
                    emit(ProviderEvent.TextDelta("Qualified answer"))
                    emit(ProviderEvent.Completed)
                }
            }
            InvocationLedger(database).wrap(native, "run", "turn", "OPENAI", "selected", "primary", 10, 100, 4096, preparedSearchEvidence = manifest).streamRound(emptyList(), emptyList()).toList()
            val evidence = kotlinx.serialization.json.Json.parseToJsonElement(requireNotNull(saved.last().usageEvidenceJson)).jsonObject
            val attempts = evidence.getValue("search_source_delivery").jsonObject.getValue("attempts") as kotlinx.serialization.json.JsonArray
            assertEquals(listOf("first", "second"), attempts.map { it.jsonObject.getValue("physical_attempt_id").jsonPrimitive.content })
            assertEquals(listOf("true", "false"), attempts.map { it.jsonObject.getValue("serialized_evidence_complete").jsonPrimitive.content })
            assertEquals(listOf("REQUEST_BODY_SENT", "TRANSMISSION_UNVERIFIED"), attempts.map { it.jsonObject.getValue("transport").jsonPrimitive.content })
            assertTrue(attempts.all { it.jsonObject.getValue("factual_verification").jsonPrimitive.content == "NOT_ESTABLISHED_BY_SERIALIZATION" })
            assertTrue(!evidence.toString().contains("publisher.example") && !evidence.toString().contains("launch"))
        } finally {
            dev.chungjungsoo.gptmobile.data.diagnostics.LocalDiagnosticsPolicy.setEnabled(false)
        }
    }

    @Test fun preparedSearchManifestStillRequiresDiagnosticsAndNonPrivateDispatch() = runTest {
        for ((diagnostics, privateDispatch) in listOf(false to false, true to true)) {
            dev.chungjungsoo.gptmobile.data.diagnostics.LocalDiagnosticsPolicy.setEnabled(diagnostics)
            try {
                val saved = mutableListOf<ModelInvocation>()
                val dao = mockk<InvocationDao>(relaxed = true)
                every { dao.recent() } returns flowOf(emptyList())
                coEvery { dao.save(any()) } answers { saved += firstArg<ModelInvocation>() }
                val database = mockk<ChatDatabaseV2>()
                every { database.invocationDao() } returns dao
                val source = dev.chungjungsoo.gptmobile.data.network.SearchEvidenceSource.capture("S1", "https://example.test", "Private source", "Private source", "PAGE_EXCERPT", true, "Private source")
                val native = object : AgentProviderSession {
                    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                        val dispatch = requireNotNull(kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext])
                        val runtime = dev.chungjungsoo.gptmobile.data.context.RuntimeFingerprint("connection", "route", "credential", "model", "model", "epoch", "template", "allocation")
                        val admission = dev.chungjungsoo.gptmobile.data.context.RequestAdmission.prepare("payload", "primary", dev.chungjungsoo.gptmobile.data.context.CapacitySnapshot(runtime, 10000), dev.chungjungsoo.gptmobile.data.context.RequestMeasurement(1, 1, dev.chungjungsoo.gptmobile.data.context.TokenMeasurementKind.UTF8_ESTIMATE), 100, "permissions").receipt
                        dispatch.serialized("""{"messages":[{"role":"user","content":"Private source"}]}""", admission.copy(physicalAttemptId = "attempt"))
                        emit(ProviderEvent.Completed)
                    }
                }
                val privacy = if (privateDispatch) dev.chungjungsoo.gptmobile.data.privacy.PrivateDispatchContext.Builder(1, emptySet()).seal() else kotlin.coroutines.EmptyCoroutineContext
                withContext(privacy) {
                    InvocationLedger(database).wrap(native, "run", "turn", "OPENAI", "selected", "primary", 10, 100, 4096, preparedSearchEvidence = dev.chungjungsoo.gptmobile.data.network.SearchEvidenceDispatch(listOf(source))).streamRound(emptyList(), emptyList()).toList()
                }
                assertTrue(!requireNotNull(saved.last().usageEvidenceJson).contains("search_source_delivery"))
            } finally {
                dev.chungjungsoo.gptmobile.data.diagnostics.LocalDiagnosticsPolicy.setEnabled(false)
            }
        }
    }

    @Test fun selectedExplanationCompletesAccountingBeforeParticipationReadsItsReceipt() = runTest {
        val saved = mutableListOf<ModelInvocation>()
        val dao = mockk<InvocationDao>(relaxed = true)
        every { dao.recent() } returns flowOf(emptyList())
        coEvery { dao.save(any()) } answers { saved += firstArg<ModelInvocation>() }
        val database = mockk<ChatDatabaseV2>()
        every { database.invocationDao() } returns dao
        val config = dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig("http://100.64.0.2:8090/v1", "secret", profileUid = "selected", providerType = "LLAMA", selectedModel = "", requestRole = "github-final-explanation")
        val native = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                requireNotNull(kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext]).observePreparedRoute(config)
                emit(ProviderEvent.TextDelta("analysis", dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.MODEL_TEXT, reportedModelId = "server/default")))
                emit(ProviderEvent.Usage(actualRuntime = "llama.cpp", finishReason = "stop"))
                emit(ProviderEvent.Completed)
            }
        }
        val metered = InvocationLedger(database).wrap(native, "run", "turn", "LLAMA", "", "github-final-explanation", 16, 256, 4096, profileUid = "selected", forceAccounting = true)
        val result = dev.chungjungsoo.gptmobile.data.github.GitHubExplanationGeneration.collect(metered, 6144)
        assertTrue(result.completed)
        val terminal = saved.last()
        assertEquals("COMPLETED", terminal.status)
        assertEquals(result.lineage.invocationId, terminal.id)
        val proof = requireNotNull(InvocationExecutionEvidence.receipt(terminal))
        assertEquals(kotlinx.serialization.json.JsonPrimitive("server/default"), proof["reportedModelId"])
        assertEquals(kotlinx.serialization.json.JsonPrimitive(true), proof["generationCompleted"])
        assertTrue(InvocationExecutionEvidence.participation(terminal, "run", "selected", "") != null)
    }

    @Test fun onDeviceExplanationHasSelectedIdentityWithoutAnHttpSerializer() = runTest {
        val saved = mutableListOf<ModelInvocation>()
        val dao = mockk<InvocationDao>(relaxed = true)
        every { dao.recent() } returns flowOf(emptyList())
        coEvery { dao.save(any()) } answers { saved += firstArg<ModelInvocation>() }
        val database = mockk<ChatDatabaseV2>()
        every { database.invocationDao() } returns dao
        val native = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(
                ProviderEvent.TextDelta("analysis", dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.MODEL_TEXT)),
                ProviderEvent.Completed
            )
        }
        val metered = InvocationLedger(database).wrap(native, "run", "turn", "LITERT_LM", "local", "github-final-explanation", 16, 256, 4096, profileUid = "selected", forceAccounting = true)
        dev.chungjungsoo.gptmobile.data.github.GitHubExplanationGeneration.collect(metered, 6144)
        assertTrue(InvocationExecutionEvidence.participation(saved.last(), "run", "selected", "local") != null)
        assertTrue(InvocationExecutionEvidence.receipt(saved.last())?.get("httpRequestDispatched") != kotlinx.serialization.json.JsonPrimitive(true))
    }

    @Test fun accountingPreservesSessionProtocolAndItsReceiptRecovery() = runTest {
        val dao = mockk<InvocationDao>(relaxed = true)
        every { dao.recent() } returns flowOf(emptyList())
        val database = mockk<ChatDatabaseV2>()
        every { database.invocationDao() } returns dao
        val native = object : AgentProviderSession {
            override val allowsControlJsonText = true
            override val hasPreparedSearchEvidence = true
            override val isSourceTranslation = true
            override val handlesToolsInternally = true
            override val handlesToolResultRecovery = true
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = error("Receipt recovery must not dispatch")
            override suspend fun completeFromReceipts(exchanges: List<AgentToolExchange>) = flowOf(ProviderEvent.TextDelta("retained receipt"), ProviderEvent.Completed)
            override fun restoredLoopRounds() = 7
        }
        val wrapped = InvocationLedger(database).wrap(native, "run", "turn", "CUSTOM", "selected", "primary", 10, 100, 1_000)
        assertTrue(wrapped.allowsControlJsonText && wrapped.hasPreparedSearchEvidence && wrapped.isSourceTranslation)
        assertTrue(wrapped.handlesToolsInternally && wrapped.handlesToolResultRecovery)
        assertEquals(7, wrapped.restoredLoopRounds())
        assertEquals(listOf(ProviderEvent.TextDelta("retained receipt"), ProviderEvent.Completed), requireNotNull(wrapped.completeFromReceipts(emptyList())).toList())
    }

    @Test fun activeReviewReservesItsRetainedPromptAndOutputUnderTheOriginalOwner() = runTest {
        val dao = mockk<InvocationDao>(relaxed = true)
        every { dao.recent() } returns flowOf(emptyList())
        var reserved: ModelInvocation? = null
        coEvery { dao.reserve(any(), any(), any()) } answers { reserved = firstArg() }
        val database = mockk<ChatDatabaseV2>()
        every { database.invocationDao() } returns dao
        val session = object : AgentProviderSession {
            override val supportsIntelligenceRunControl = true
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(ProviderEvent.TextDelta("Reviewed"), ProviderEvent.Completed)
        }
        val request = dev.chungjungsoo.gptmobile.data.agent.IntelligenceRunRequestScope("original-run", 1, dev.chungjungsoo.gptmobile.data.agent.IntelligenceRunAction.THINK_DEEPER, "Retained answer ".repeat(40))
        val metered = InvocationLedger(database).wrap(session, "original-run", "original-turn", "OPENAI", "model", "primary", 10, 100, 4096)
        assertTrue(metered.supportsIntelligenceRunControl)
        withContext(request) { metered.streamRound(emptyList(), emptyList()).toList() }
        val record = requireNotNull(reserved)
        assertEquals("original-run", record.parentRunId)
        assertEquals("original-turn", record.turnKey)
        assertEquals(100, record.outputTokens)
        assertTrue(record.inputTokens > 10)
        coVerify(exactly = 1) { dao.reserve(any(), 4096, any()) }
    }

    @Test fun exhaustedActiveReviewBudgetNeverDispatchesOrManufacturesCompleted() = runTest {
        val dao = mockk<InvocationDao>(relaxed = true)
        every { dao.recent() } returns flowOf(emptyList())
        coEvery { dao.reserve(any(), any(), any()) } throws TokenAllowanceReached()
        val database = mockk<ChatDatabaseV2>()
        every { database.invocationDao() } returns dao
        var dispatched = 0
        val session = object : AgentProviderSession {
            override val supportsIntelligenceRunControl = true
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                dispatched++
                emit(ProviderEvent.Completed)
            }
        }
        val request = dev.chungjungsoo.gptmobile.data.agent.IntelligenceRunRequestScope("run", 1, dev.chungjungsoo.gptmobile.data.agent.IntelligenceRunAction.THINK_DEEPER, "Retained answer")
        val events = withContext(request) { InvocationLedger(database).wrap(session, "run", "turn", "OPENAI", "model", "primary", 10, 100, 100).streamRound(emptyList(), emptyList()).toList() }
        assertEquals(0, dispatched)
        assertEquals("POLICY_BLOCKED", (events.single() as ProviderEvent.Failed).errorCode)
    }

    @Test fun gatewayHttpRejectionKeepsStageScopedDispatchThroughAccountingAndFailureSummary() = runTest {
        val saved = mutableListOf<ModelInvocation>()
        val dao = mockk<InvocationDao>(relaxed = true)
        every { dao.recent() } returns flowOf(emptyList())
        coEvery { dao.save(any()) } answers { saved += firstArg<ModelInvocation>() }
        val database = mockk<ChatDatabaseV2>()
        every { database.invocationDao() } returns dao
        val ledger = InvocationLedger(database)
        val details = dev.chungjungsoo.gptmobile.data.network.structuredProviderFailure(
            """{"error":{"code":"CONVERSATION_CONFLICT","failed_stage":"conversation_admission","dispatch_state":"not_dispatched","retryable":false,"request_replay_allowed":false}}""",
            409
        )
        val error = dev.chungjungsoo.gptmobile.data.network.error.ProviderStreamFailure.event("CONVERSATION_CONFLICT", "Review the saved conversation", details = details, httpStatus = 409)
        val session = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(
                ProviderEvent.Failed(error.message, errorCode = error.code, failureDetails = error.failureDetails)
            )
        }
        ledger.wrap(session, "run", "turn", "LLAMA", "model", "primary", 10, 100, 1000).streamRound(emptyList(), emptyList()).toList()
        val record = saved.last { it.status == "FAILED" }
        val json = kotlinx.serialization.json.Json
        val failure = json.parseToJsonElement(requireNotNull(record.usageEvidenceJson)).jsonObject.getValue("failure").jsonObject
        assertEquals("false", failure.getValue("dispatched").jsonPrimitive.content)
        assertEquals("true", failure.getValue("httpRequestDispatched").jsonPrimitive.content)
        assertEquals("false", failure.getValue("upstreamInferenceDispatched").jsonPrimitive.content)
        val timeline = kotlinx.serialization.json.JsonArray(
            listOf(kotlinx.serialization.json.JsonObject(mapOf("type" to kotlinx.serialization.json.JsonPrimitive("NOTICE"), "profileFailure" to failure)))
        )
        val evidence = requireNotNull(dev.chungjungsoo.gptmobile.data.diagnostics.diagnosticMessageFailureEvidence(17, timeline))
        val summary = dev.chungjungsoo.gptmobile.data.diagnostics.diagnosticFailureSummary("run", "FAILED", null, "test", 1, "build", listOf(evidence))
        assertEquals("false", summary.getValue("dispatched").jsonPrimitive.content)
        assertEquals("true", summary.getValue("http_request_dispatched").jsonPrimitive.content)
        assertEquals("false", summary.getValue("upstream_inference_dispatched").jsonPrimitive.content)
        assertEquals("UPSTREAM_INFERENCE", summary.getValue("dispatch_scope").jsonPrimitive.content)
        assertEquals("NOT_DISPATCHED", summary.getValue("dispatch_state").jsonPrimitive.content)
        assertEquals("NO", summary.getValue("remote_acceptance").jsonPrimitive.content)
    }

    @Test fun nativeTransportFailurePersistsEachAdmittedProfileWithoutNeedingAProviderUsageEvent() = runTest {
        val saved = mutableListOf<ModelInvocation>()
        val dao = mockk<InvocationDao>(relaxed = true)
        every { dao.recent() } returns flowOf(emptyList())
        coEvery { dao.save(any()) } answers { saved += firstArg<ModelInvocation>() }
        val database = mockk<ChatDatabaseV2>()
        every { database.invocationDao() } returns dao
        val ledger = InvocationLedger(database)
        val session = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                val dispatch = requireNotNull(kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext])
                val runtime = dev.chungjungsoo.gptmobile.data.context.RuntimeFingerprint("connection", "route", "credential", "model", "model", "epoch", "template", "allocation")
                val admission = dev.chungjungsoo.gptmobile.data.context.RequestAdmission.prepare("payload", "primary", dev.chungjungsoo.gptmobile.data.context.CapacitySnapshot(runtime, 10000), dev.chungjungsoo.gptmobile.data.context.RequestMeasurement(1, 1, dev.chungjungsoo.gptmobile.data.context.TokenMeasurementKind.UTF8_ESTIMATE), 100, "permissions").receipt
                val config = dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig("https://private.example", "secret-credential", profileRevision = "a".repeat(64), configuredProfileReasoning = true)
                dispatch.serialized("""{"thinking":{"type":"adaptive"},"messages":"secret-prompt"}""", admission.copy(physicalAttemptId = "first"), config)
                dispatch.serialized("""{"thinking":{"type":"disabled"},"messages":"secret-prompt"}""", admission.copy(physicalAttemptId = "second", outputTokens = 50), config.copy(profileRevision = "b".repeat(64), configuredProfileReasoning = false, allowReasoning = false))
                throw java.io.IOException("Native transport failed before response headers")
            }
        }
        val failure = runCatching { ledger.wrap(session, "run", "turn", "ANTHROPIC", "model", "primary", 10, 100, 1000).streamRound(emptyList(), emptyList()).toList() }.exceptionOrNull()
        assertTrue(failure is java.io.IOException)
        val retained = saved.last { it.status == "FAILED" }
        val evidence = kotlinx.serialization.json.Json.parseToJsonElement(requireNotNull(retained.usageEvidenceJson)).jsonObject
        val attempts = evidence.getValue("serialized_requests") as kotlinx.serialization.json.JsonArray
        assertEquals(listOf("first", "second"), attempts.map { it.jsonObject.getValue("physical_attempt_id").jsonPrimitive.content })
        assertEquals(listOf("a".repeat(64), "b".repeat(64)), attempts.map { it.jsonObject.getValue("settings").jsonObject.getValue("profile_revision").jsonPrimitive.content })
        assertEquals(listOf("thinking.type=adaptive", "thinking.type=disabled"), attempts.map { it.jsonObject.getValue("settings").jsonObject.getValue("serialized_control").jsonPrimitive.content })
        assertEquals(attempts.last().jsonObject["settings"], evidence["request_settings"])
        assertTrue(attempts.all { it.jsonObject.getValue("settings").jsonObject["effective_reasoning"] == kotlinx.serialization.json.JsonNull })
        assertTrue(!evidence.toString().contains("secret") && !evidence.toString().contains("private.example"))
        assertEquals(null, retained.actualRuntime)
    }

    @Test fun terminalEvidencePersistsRequestedSerializedAndBackendObservationsIndependently() = runTest {
        val dao = mockk<InvocationDao>(relaxed = true)
        every { dao.recent() } returns flowOf(emptyList())
        val database = mockk<ChatDatabaseV2>()
        every { database.invocationDao() } returns dao
        val ledger = InvocationLedger(database)
        val receipt = dev.chungjungsoo.gptmobile.data.network.ReasoningControlReceipt(
            disableRequested = true,
            transmittedControl = "reasoning_effort=low",
            transmitsDisable = false,
            providerSupport = "EFFORT_ONLY",
            profileRevision = "a".repeat(64),
            configuredProfileReasoning = false,
            requestedMode = "OFF"
        )
        val provenance = dev.chungjungsoo.gptmobile.data.dto.openai.response.GatewayGenerationProvenance(1, "BACKEND_RESPONSE", "selected-model", "selected-model", "MATCHED", 200).evidence("selected-model")
        val session = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(
                ProviderEvent.Usage(reasoningControlReceipt = receipt, phase = dev.chungjungsoo.gptmobile.data.agent.ProviderUsagePhase.INITIAL),
                ProviderEvent.Usage(gatewayProvenance = provenance, providerResponseTiming = dev.chungjungsoo.gptmobile.data.network.ProviderResponseTiming(2, 7, 30), gatewayDeliveryTiming = dev.chungjungsoo.gptmobile.data.dto.openai.response.GatewayDeliveryTiming("gateway_asgi_stream", "completion_buffered", 1.0, 2.0, 20.0, 21.0, 22.0, 3), gatewayTiming = dev.chungjungsoo.gptmobile.data.dto.openai.response.GatewayGenerationTiming("physical_backend_request", 10.0, 20.0, 10.0, 30.0, 2.0, 5.0, "completion_buffered"), phase = dev.chungjungsoo.gptmobile.data.agent.ProviderUsagePhase.INTERIM),
                ProviderEvent.TextDelta("Retained answer"),
                ProviderEvent.Usage(inputTokens = 23, outputTokens = 11),
                ProviderEvent.Completed
            )
        }
        ledger.wrap(session, "run", "turn", "CUSTOM", "selected-model", "primary", 100, 500, 1000)
            .streamRound(emptyList(), emptyList()).collect { event ->
                if (event == ProviderEvent.Completed) {
                    val live = ledger.active.value.values.single()
                    val evidence = kotlinx.serialization.json.Json.parseToJsonElement(requireNotNull(live.usageEvidenceJson)).jsonObject
                    assertEquals(receipt.evidence(), evidence["request_settings"])
                    assertEquals(provenance, evidence["gateway_provenance"])
                    assertEquals("30", evidence.getValue("response_parsing").jsonObject.getValue("first_parsed_payload_ms").jsonPrimitive.content)
                    assertEquals(kotlinx.serialization.json.JsonNull, evidence.getValue("gateway_delivery").jsonObject["socket_flush_confirmed"])
                    val timing = evidence.getValue("gateway_timing").jsonObject
                    assertEquals("completion_buffered", timing.getValue("delivery_mode").jsonPrimitive.content)
                    assertEquals(kotlinx.serialization.json.JsonNull, timing["first_user_visible_text_ms"])
                    assertEquals(23L, live.observedInputTokens)
                    assertEquals(11L, live.observedOutputTokens)
                    assertEquals(null, live.actualRuntime)
                    assertTrue(!live.estimated)
                }
            }
        coVerify(atLeast = 1) { dao.save(match { it.usageEvidenceJson?.contains("request_settings") == true }) }
    }

    @Test fun terminalAccountingRetainsSupportedIncrementalDeliveryAndRejectsUnknownModes() = runTest {
        for (mode in listOf("completion_buffered", "incremental_final_answer", "unknown_mode")) {
            val saved = mutableListOf<ModelInvocation>()
            val dao = mockk<InvocationDao>(relaxed = true)
            every { dao.recent() } returns flowOf(emptyList())
            coEvery { dao.save(any()) } answers { saved += firstArg<ModelInvocation>() }
            val database = mockk<ChatDatabaseV2>()
            every { database.invocationDao() } returns dao
            val ledger = InvocationLedger(database)
            val session = object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(
                    ProviderEvent.TextDelta("Retained answer"),
                    ProviderEvent.Usage(
                        gatewayDeliveryTiming = dev.chungjungsoo.gptmobile.data.dto.openai.response.GatewayDeliveryTiming("gateway_asgi_stream", mode, 1.0, 2.0, 20.0, 21.0, 22.0, 3),
                        gatewayTiming = dev.chungjungsoo.gptmobile.data.dto.openai.response.GatewayGenerationTiming("physical_backend_request", 10.0, 20.0, 10.0, 30.0, 2.0, 5.0, mode)
                    ),
                    ProviderEvent.Completed
                )
            }
            ledger.wrap(session, "run", "turn", "CUSTOM", "selected-model", "primary", 100, 500, 1000)
                .streamRound(emptyList(), emptyList()).toList()
            val terminal = saved.last { it.status == "COMPLETED" }
            val evidence = kotlinx.serialization.json.Json.parseToJsonElement(requireNotNull(terminal.usageEvidenceJson)).jsonObject
            val timing = evidence.getValue("gateway_timing").jsonObject
            if (mode == "unknown_mode") {
                assertEquals(null, evidence["gateway_delivery"])
                assertEquals(null, timing["delivery_mode"])
            } else {
                val delivery = evidence.getValue("gateway_delivery").jsonObject
                assertEquals(mode, delivery.getValue("delivery_mode").jsonPrimitive.content)
                assertEquals(mode, timing.getValue("delivery_mode").jsonPrimitive.content)
                assertEquals(kotlinx.serialization.json.JsonNull, delivery["socket_flush_confirmed"])
            }
            assertEquals(kotlinx.serialization.json.JsonNull, timing["first_user_visible_text_ms"])
        }
    }

    @Test fun terminalDeliveryAlreadyExposesFinalLiveStatusAndSeparatelyMeasuredUsage() = runTest {
        for (failed in listOf(false, true)) {
            val dao = mockk<InvocationDao>(relaxed = true)
            every { dao.recent() } returns flowOf(emptyList())
            val database = mockk<ChatDatabaseV2>()
            every { database.invocationDao() } returns dao
            val ledger = InvocationLedger(database)
            val session = object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(
                    ProviderEvent.TextDelta("Retained answer"),
                    ProviderEvent.Usage(inputTokens = 23, outputTokens = 11),
                    if (failed) ProviderEvent.Failed("Verification transport stopped") else ProviderEvent.Completed
                )
            }
            var terminalObserved = false
            ledger.wrap(session, "run", "turn", "CUSTOM", "selected-model", "primary", 100, 500, 1000)
                .streamRound(emptyList(), emptyList()).collect { event ->
                    if (event is ProviderEvent.Completed || event is ProviderEvent.Failed) {
                        terminalObserved = true
                        val live = ledger.active.value.values.single()
                        assertEquals(if (failed) "FAILED" else "COMPLETED", live.status)
                        assertEquals(23L, live.observedInputTokens)
                        assertEquals(11L, live.observedOutputTokens)
                        val evidence = kotlinx.serialization.json.Json.parseToJsonElement(requireNotNull(live.usageEvidenceJson)).jsonObject
                        assertEquals("100", evidence.getValue("input_reservation").jsonPrimitive.content)
                        assertEquals("500", evidence.getValue("output_reservation").jsonPrimitive.content)
                        assertEquals("true", evidence.getValue("final_usage_complete").jsonPrimitive.content)
                        assertTrue(!live.estimated)
                    }
                }
            assertTrue(terminalObserved)
            assertTrue(ledger.active.value.isEmpty())
        }
    }

    @Test fun `empty visible completion is recorded as failed instead of completed`() = runTest {
        val saved = mutableListOf<ModelInvocation>()
        val dao = mockk<InvocationDao>(relaxed = true)
        every { dao.recent() } returns flowOf(emptyList())
        coEvery { dao.save(any()) } answers { saved += firstArg<ModelInvocation>() }
        val database = mockk<ChatDatabaseV2>()
        every { database.invocationDao() } returns dao
        val providerEvents = listOf(
            ProviderEvent.ThinkingDelta("private reasoning only"),
            ProviderEvent.Usage(inputTokens = 20, outputTokens = 30),
            ProviderEvent.Completed
        )
        val settings = mockk<dev.chungjungsoo.gptmobile.data.repository.SettingRepository>()
        coEvery { settings.getFeatureSettings() } returns dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings(
            spendBudget = SpendBudgetSettings(prices = mapOf("profile" to ModelPrice("model", 1_000_000, 2_000_000, "Test", System.currentTimeMillis())))
        )
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(*providerEvents.toTypedArray())
        }

        val events = InvocationLedger(database, settings).wrap(provider, "parent", "turn", "CUSTOM", "model", "primary", 100, 500, 1000, "profile")
            .streamRound(emptyList(), emptyList()).toList()

        val invocation = saved.single()
        assertTrue(invocation.id.isNotBlank())
        val expectedEvents = providerEvents.map { event ->
            if (event is ProviderEvent.Usage) event.copy(invocationId = invocation.id) else event
        }
        assertEquals(expectedEvents, events)
        assertEquals(setOf(invocation.id), events.filterIsInstance<ProviderEvent.Usage>().map { it.invocationId }.toSet())
        assertEquals("FAILED", invocation.status)
        assertEquals(80L, invocation.costMicros)
        assertEquals(30, invocation.outputTokens)
    }

    @Test fun localPollingEndPersistsRemoteWaitInsteadOfInventingAGenerationFailure() = runTest {
        val saved = mutableListOf<ModelInvocation>()
        val dao = mockk<InvocationDao>(relaxed = true)
        every { dao.recent() } returns flowOf(emptyList())
        coEvery { dao.save(any()) } answers { saved += firstArg<ModelInvocation>() }
        val database = mockk<ChatDatabaseV2>()
        every { database.invocationDao() } returns dao
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                val dispatch = requireNotNull(kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext])
                assertTrue(dispatch.queueInvocationId != null)
                emit(ProviderEvent.Failed("QUEUE_JOB_PENDING: remote receipt saved", errorCode = "QUEUE_JOB_PENDING"))
            }
        }
        InvocationLedger(database).wrap(provider, "parent", "turn", "FREE", "model", "primary", 100, 500, 1000).streamRound(emptyList(), emptyList()).toList()
        assertEquals("WAITING_REMOTE_JOB", saved.last().status)
    }

    @Test fun benchmarkAllowanceDenialsArePreDispatchPolicyFailuresWithoutAnswerText() = runTest {
        for (denial in listOf(SpendAllowanceReached("Spending allowance exhausted."), TokenAllowanceReached())) {
            val dao = mockk<InvocationDao>(relaxed = true)
            every { dao.recent() } returns flowOf(emptyList())
            coEvery { dao.reserve(any(), any(), any()) } throws denial
            val database = mockk<ChatDatabaseV2>()
            every { database.invocationDao() } returns dao
            var dispatched = false
            val provider = object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    dispatched = true
                    emit(ProviderEvent.TextDelta("must not run"))
                    emit(ProviderEvent.Completed)
                }
            }
            val wrapped = InvocationLedger(database).wrap(provider, "batch-run", "batch-run", "CUSTOM", "model", "benchmark", 100, 200, 1000)
            val events = wrapped.streamRound(emptyList(), emptyList()).toList()
            assertEquals(1, events.size)
            assertEquals("POLICY_BLOCKED", (events.single() as ProviderEvent.Failed).errorCode)
            val sample = dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkRunner({ _, _ -> wrapped }).run(
                dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkCase("instruction", "Instruction", "task", "Reply READY", "READY"),
                false
            )
            assertEquals(dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkOutcome.POLICY_BLOCKED, sample.outcome)
            assertEquals(false, sample.requestDispatched)
            assertEquals("admission", sample.failure?.stage)
            assertEquals("", sample.canonicalAnswer)
            assertEquals(0, sample.outputCharacters)
            assertTrue(!dispatched)
            coVerify(exactly = 0) { dao.save(any()) }
        }
    }

    @Test fun provenUnsentDnsAttemptRefundsReservationButAmbiguousDisconnectDoesNot() = runTest {
        for (proven in listOf(true, false)) {
            val saved = mutableListOf<ModelInvocation>()
            val dao = mockk<InvocationDao>(relaxed = true)
            every { dao.recent() } returns flowOf(emptyList())
            coEvery { dao.save(any()) } answers { saved += firstArg<ModelInvocation>() }
            val database = mockk<ChatDatabaseV2>()
            every { database.invocationDao() } returns dao
            val ledger = InvocationLedger(database)
            val session = object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    val dispatch = requireNotNull(kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext])
                    val runtime = dev.chungjungsoo.gptmobile.data.context.RuntimeFingerprint("connection", "route", "credential", "model", "model", "epoch", "template", "allocation")
                    val receipt = dev.chungjungsoo.gptmobile.data.context.RequestAdmission.prepare("payload", "delegate", dev.chungjungsoo.gptmobile.data.context.CapacitySnapshot(runtime, 10000), dev.chungjungsoo.gptmobile.data.context.RequestMeasurement(1, 1, dev.chungjungsoo.gptmobile.data.context.TokenMeasurementKind.UTF8_ESTIMATE), 10, "permissions").receipt.copy(physicalAttemptId = "physical-test")
                    dispatch.serialized("{}", receipt)
                    dispatch.armHttp()
                    val trace = requireNotNull(dispatch.takeHttpTrace())
                    trace.mark(dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.HTTP_CALL_START)
                    if (proven) {
                        trace.failed(java.net.UnknownHostException("unresolved.example"))
                    } else {
                        trace.connectionOrRequestStarted()
                        trace.failed(java.io.IOException("connection reset"))
                    }
                    emit(ProviderEvent.Failed("Transport failed"))
                }
            }
            ledger.wrap(session, "parent", "turn", "CUSTOM", "model", "delegate", 300, 100, 1000).streamRound(emptyList(), emptyList()).toList()
            val record = saved.single()
            assertEquals(if (proven) "NOT_DISPATCHED" else "FAILED", record.status)
            assertEquals(if (proven) 0 else 300, record.inputTokens)
            assertEquals(0, record.outputTokens)
            if (proven) assertEquals(0L, record.costMicros)
        }
    }

    @Test fun interimUsageRemainsEstimatedAndCannotShrinkObservedGeneratedOutput() = runTest {
        val saved = mutableListOf<ModelInvocation>()
        val dao = mockk<InvocationDao>(relaxed = true)
        every { dao.recent() } returns flowOf(emptyList())
        coEvery { dao.save(any()) } answers { saved += firstArg<ModelInvocation>() }
        val database = mockk<ChatDatabaseV2>()
        every { database.invocationDao() } returns dao
        val session = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(
                ProviderEvent.Usage(20, 1, 21, phase = dev.chungjungsoo.gptmobile.data.agent.ProviderUsagePhase.INITIAL),
                ProviderEvent.TextDelta("substantial partial output ".repeat(20)),
                ProviderEvent.Failed("Interrupted")
            )
        }
        InvocationLedger(database).wrap(session, "parent", "turn", "CUSTOM", "model", "delegate", 100, 500, 1000).streamRound(emptyList(), emptyList()).toList()
        assertTrue(saved.single().estimated)
        assertTrue(saved.single().outputTokens > 1)
        assertEquals("estimated", saved.single().outputTokenSource)
        val lanes = kotlinx.serialization.json.Json.parseToJsonElement(requireNotNull(saved.single().usageEvidenceJson)).jsonObject
        assertEquals("provider_reported_initial", lanes["output"]!!.jsonObject["source"]!!.jsonPrimitive.content)
        assertEquals(1L, saved.single().observedOutputTokens)
    }

    @Test fun `outcome attribution and reservations survive completion failure and cancellation`() = runTest {
        for (outcome in listOf("COMPLETED", "FAILED", "CANCELED", "INTERRUPTED")) {
            val saved = mutableListOf<ModelInvocation>()
            var reserved: ModelInvocation? = null
            val dao = mockk<InvocationDao>()
            every { dao.recent() } returns flowOf(emptyList())
            coEvery { dao.reserve(any(), any(), any()) } answers { reserved = firstArg() }
            coEvery { dao.save(any()) } answers {
                saved.add(firstArg())
                Unit
            }
            coEvery { dao.byId(any()) } answers { saved.lastOrNull { it.id == firstArg<String>() } }
            val database = mockk<ChatDatabaseV2>()
            every { database.invocationDao() } returns dao
            val ledger = InvocationLedger(database)
            val session = object : AgentProviderSession {
                override val handlesToolsInternally = false
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
                    emit(ProviderEvent.TextDelta("Hello"))
                    assertEquals(100, reserved!!.outputTokens)
                    assertEquals("profile", ledger.active.value.values.single().profileUid)
                    when (outcome) {
                        "COMPLETED" -> emit(ProviderEvent.Completed)
                        "FAILED" -> {
                            emit(ProviderEvent.Failed("Upstream"))
                            emit(ProviderEvent.Completed)
                        }
                        "CANCELED" -> throw CancellationException("User stopped")
                    }
                }
            }
            val result = runCatching { ledger.wrap(session, "parent", "turn", "provider", "model", "delegate", 10, 100, 1000, "profile").streamRound(emptyList(), emptyList()).toList() }
            if (outcome == "CANCELED") assertTrue(result.exceptionOrNull() is CancellationException) else result.getOrThrow()
            assertEquals(outcome, saved.single().status)
            assertEquals("profile", saved.single().profileUid)
            assertTrue(saved.single().outputTokens < 100)
            assertTrue(ledger.active.value.isEmpty())
        }
    }

    @Test fun `native exact counts replace estimates and survive failed assist`() = runTest {
        val saved = mutableListOf<ModelInvocation>()
        val dao = mockk<InvocationDao>(relaxed = true)
        every { dao.recent() } returns flowOf(emptyList())
        coEvery { dao.save(any()) } answers { saved += firstArg<ModelInvocation>() }
        val database = mockk<ChatDatabaseV2>()
        every { database.invocationDao() } returns dao
        val ledger = InvocationLedger(database)
        val session = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(
                ProviderEvent.TextDelta("partial"),
                ProviderEvent.Usage(outputTokens = 500, outputSource = "estimated"),
                ProviderEvent.Usage(inputTokens = 240, outputTokens = 37, inputSource = "runtime_reported", outputSource = "runtime_reported", actualRuntime = "LLAMA_CPP", finishReason = "length"),
                ProviderEvent.Failed("output limit")
            )
        }
        ledger.wrap(session, "parent", "turn", "LITERT_LM", "gguf-digest", "assist", 300, 100, 1000).streamRound(emptyList(), emptyList()).toList()
        assertEquals(37, saved.single().outputTokens)
        assertEquals("runtime_reported", saved.single().outputTokenSource)
        assertEquals("LLAMA_CPP", saved.single().actualRuntime)
        assertEquals("length", saved.single().finishReason)
        assertTrue(!saved.single().estimated)
    }

    @Test fun `ordinary requests do not collect or persist diagnostic history`() = runTest {
        dev.chungjungsoo.gptmobile.data.diagnostics.LocalDiagnosticsPolicy.setEnabled(false)
        val dao = mockk<InvocationDao>(relaxed = true)
        every { dao.recent() } returns flowOf(emptyList())
        val database = mockk<ChatDatabaseV2>()
        every { database.invocationDao() } returns dao
        val ledger = InvocationLedger(database)
        val events = listOf(ProviderEvent.TextDelta("Response"), ProviderEvent.Completed)
        val session = object : AgentProviderSession {
            override val handlesToolsInternally = false
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(*events.toTypedArray())
        }
        assertEquals(events, ledger.wrap(session, "parent", "turn", "provider", "model", "primary", 10, 100, Int.MAX_VALUE).streamRound(emptyList(), emptyList()).toList())
        assertTrue(ledger.active.value.isEmpty())
        coVerify(exactly = 0) { dao.reserve(any(), any(), any()) }
        coVerify(exactly = 0) { dao.save(any()) }
        ledger.recover()
        coVerify(exactly = 1) { dao.recover() }
        coVerify(exactly = 0) { dao.clear() }
    }

    @Test fun ordinaryUnbudgetedRequestsExposeOnlyAdmissionDetailsWithoutEnablingAccounting() = runTest {
        dev.chungjungsoo.gptmobile.data.diagnostics.LocalDiagnosticsPolicy.setEnabled(false)
        val dao = mockk<InvocationDao>(relaxed = true)
        every { dao.recent() } returns flowOf(emptyList())
        val database = mockk<ChatDatabaseV2>()
        every { database.invocationDao() } returns dao
        val ledger = InvocationLedger(database)
        val session = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                val dispatch = requireNotNull(kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext])
                assertEquals(null, dispatch.diagnosticRunId)
                val runtime = dev.chungjungsoo.gptmobile.data.context.RuntimeFingerprint("connection", "route", "credential", "model", "model", "epoch", "template", "allocation")
                val admission = dev.chungjungsoo.gptmobile.data.context.RequestAdmission.prepare("private payload", "primary", dev.chungjungsoo.gptmobile.data.context.CapacitySnapshot(runtime, 8192), dev.chungjungsoo.gptmobile.data.context.RequestMeasurement(100, 15, dev.chungjungsoo.gptmobile.data.context.TokenMeasurementKind.UTF8_ESTIMATE), 256, "permissions").receipt
                dispatch.serialized("private payload", admission)
                emit(ProviderEvent.RequestConfigured(configuredProfileOutputTokens = 16384, actualRuntime = "LITERT_LM"))
                emit(ProviderEvent.TextDelta("Response"))
                emit(ProviderEvent.Completed)
            }
        }
        val events = ledger.wrap(session, "private-run", "turn", "LITERT_LM", "model", "primary", 10, 100, Int.MAX_VALUE).streamRound(emptyList(), emptyList()).toList()
        val details = requireNotNull(events.filterIsInstance<ProviderEvent.Notice>().single().executionRequest)
        assertEquals(8192L, details.contextTokens)
        assertEquals(256L, details.outputTokens)
        assertTrue(details.invocationId.startsWith("execution-observation:"))
        assertTrue(!details.toString().contains("private"))
        assertTrue(events.filterIsInstance<ProviderEvent.Usage>().isEmpty())
        assertTrue(ledger.active.value.isEmpty())
        coVerify(exactly = 0) { dao.reserve(any(), any(), any()) }
        coVerify(exactly = 0) { dao.save(any()) }
    }

    @Test fun `debug mode persists unlimited requests and retains history when turned off`() = runTest {
        dev.chungjungsoo.gptmobile.data.diagnostics.LocalDiagnosticsPolicy.setEnabled(true)
        try {
            val saved = mutableListOf<ModelInvocation>()
            val dao = mockk<InvocationDao>(relaxed = true)
            every { dao.recent() } returns flowOf(emptyList())
            coEvery { dao.save(any()) } answers { saved += firstArg<ModelInvocation>() }
            val database = mockk<ChatDatabaseV2>()
            every { database.invocationDao() } returns dao
            val ledger = InvocationLedger(database)
            val session = object : AgentProviderSession {
                override val handlesToolsInternally = false
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(ProviderEvent.TextDelta("Hello"), ProviderEvent.Completed)
            }
            ledger.wrap(session, "parent", "turn", "provider", "model", "primary", 10, 100, Int.MAX_VALUE, "profile").streamRound(emptyList(), emptyList()).toList()
            assertEquals("COMPLETED", saved.single().status)
            assertEquals("profile", saved.single().profileUid)
            dev.chungjungsoo.gptmobile.data.diagnostics.LocalDiagnosticsPolicy.setEnabled(false)
            ledger.recover()
            coVerify(exactly = 1) { dao.recover() }
            coVerify(exactly = 0) { dao.clear() }
        } finally {
            dev.chungjungsoo.gptmobile.data.diagnostics.LocalDiagnosticsPolicy.setEnabled(false)
        }
    }
}
