package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.withAssistantTextMarkupGuard
import dev.chungjungsoo.gptmobile.data.catalog.CatalogCapabilities
import dev.chungjungsoo.gptmobile.data.catalog.CatalogEntry
import dev.chungjungsoo.gptmobile.data.catalog.SocVariant
import dev.chungjungsoo.gptmobile.data.context.ConversationTurn
import dev.chungjungsoo.gptmobile.data.context.ToolExecutionMode
import dev.chungjungsoo.gptmobile.data.database.entity.LocalModel
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.diagnostics.AmpleDiagnosticMemory
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import dev.chungjungsoo.gptmobile.data.localruntime.DeviceHardwareState
import dev.chungjungsoo.gptmobile.data.localruntime.DeviceThermalState
import dev.chungjungsoo.gptmobile.data.localruntime.FakeLocalRuntime
import dev.chungjungsoo.gptmobile.data.localruntime.LocalAccelerators
import dev.chungjungsoo.gptmobile.data.localruntime.LocalEngineHolder
import dev.chungjungsoo.gptmobile.data.localruntime.LocalHistoryMessage
import dev.chungjungsoo.gptmobile.data.localruntime.LocalHistoryRole
import dev.chungjungsoo.gptmobile.data.localruntime.LocalInferenceMetrics
import dev.chungjungsoo.gptmobile.data.localruntime.LocalInferencePhase
import dev.chungjungsoo.gptmobile.data.localruntime.LocalModelCapabilities
import dev.chungjungsoo.gptmobile.data.localruntime.LocalNpuPackageException
import dev.chungjungsoo.gptmobile.data.localruntime.LocalRuntime
import dev.chungjungsoo.gptmobile.data.localruntime.LocalRuntimeEvent
import dev.chungjungsoo.gptmobile.data.localruntime.ScriptedToolInvocation
import dev.chungjungsoo.gptmobile.data.model.ChatAttachment
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.repository.FakeLocalModelRepository
import dev.chungjungsoo.gptmobile.data.repository.FakeModelCatalogRepository
import dev.chungjungsoo.gptmobile.data.repository.ModelCatalogRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class LiteRtLmAdapterTest {
    @get:Rule val diagnosticMemory = AmpleDiagnosticMemory()

    @Test fun serializedPreloadOverflowRetainsTypedUnsentCapacityFailureBeforeLoadingTheEngine() = runBlocking {
        val native = FakeLocalRuntime().apply {
            deviceRamGb = 16L
            capabilities = LocalModelCapabilities(contextTokens = 8192, backends = setOf("gpu"), tools = false)
        }
        val diagnostics = dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext(emptySet())
        val events = kotlinx.coroutines.withContext(diagnostics) {
            adapter(native).openSession(turns("Hi"), localPlatform().copy(systemPrompt = "\u0001".repeat(3300))).streamRound(emptyList(), emptyList()).toList()
        }
        assertEquals("CONTEXT_CAPACITY_EXCEEDED", events.filterIsInstance<ProviderEvent.Failed>().single().errorCode)
        assertTrue(native.loadEngineCalls.isEmpty())
        assertTrue(native.sendMessageCalls.isEmpty())
        assertTrue(diagnostics.receipts.isEmpty())
        assertEquals(1L, diagnostics.rejectedRequestReceipts.single().physicalRound)
        assertFalse(diagnostics.rejectedRequestReceipts.single().earlierRoundDispatched)
        assertTrue(diagnostics.provenEntirelyUnsent())
    }

    @Test fun malformedNativeCallbacksSpendOneSharedResultAllowanceWithoutDispatchingTools() = runBlocking {
        val name = "lookup_" + "x".repeat(249)
        var executed = 0
        val tool = lookupTool(name) { id, _ ->
            executed++
            AgentToolResult(id, ToolResultContent.Text("must not run"), false)
        }
        val native = FakeLocalRuntime().apply {
            deviceRamGb = 16L
            capabilities = LocalModelCapabilities(contextTokens = 8192, backends = setOf("gpu"), tools = true)
            scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta(""), LocalRuntimeEvent.Done), listOf(LocalRuntimeEvent.TextDelta("No valid read was performed."), LocalRuntimeEvent.Done))
            scriptedToolInvocations = listOf((1..12).map { ScriptedToolInvocation(name, "{" + " ".repeat(it), afterEventIndex = 0) })
        }
        val diagnostics = dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext(emptySet())
        val events = kotlinx.coroutines.withContext(diagnostics) {
            adapter(native).openSession(turns("Use $name"), localPlatform(), listOf(tool)).streamRound(emptyList(), emptyList()).toList()
        }
        val allowance = requireNotNull(diagnostics.receipts.first().promptBudget).toolResultReserveTokens * 2
        assertEquals(0, executed)
        assertTrue(native.toolExecutorResults.isNotEmpty())
        assertTrue(native.toolExecutorResults.sumOf { it.toByteArray(Charsets.UTF_8).size }.toLong() <= allowance)
        assertTrue(native.toolExecutorResults.size < 12)
        assertTrue(events.filterIsInstance<ProviderEvent.ToolResult>().filter { it.result.errorCode == "INVALID_ARGUMENTS" }.all { !it.result.dispatched })
        assertTrue(events.filterIsInstance<ProviderEvent.Notice>().any { it.message.contains("MODEL_EVIDENCE_LIMIT") })
    }

    @Test fun nameOnlyGitHubDiscoveryMountsOneReadAgainstTheComplete8192TokenEnvelope() = runBlocking {
        var reads = 0
        val definitions = listOf(
            dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.definition("github_context_inspect", "github_context_inspect__github_api"),
            dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.definition("github_ci", "github_ci__github_api"),
            dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.definition("github_pr_inspect", "github_pr_inspect__github_api")
        )
        val readsTools = definitions.map { declared ->
            object : AgentTool {
                override val definition = declared
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                    assertEquals("github_context_inspect__github_api", definition.name)
                    assertEquals(JsonPrimitive("status"), arguments["action"])
                    reads++
                    return AgentToolResult(callId, ToolResultContent.Text("Observed main at immutable revision abcdef with current checks pending."), false)
                }
            }
        }
        val catalogDefinition = dev.chungjungsoo.gptmobile.data.agent.ProgressiveToolCatalog(definitions, "Check repository branch status", githubMode = true).definition
        val directory = object : AgentTool {
            override val definition = catalogDefinition
            override suspend fun execute(callId: String, arguments: JsonObject) = AgentToolResult(
                callId,
                ToolResultContent.Json(
                    buildJsonObject {
                        put("available_next_round", kotlinx.serialization.json.JsonArray(definitions.map { buildJsonObject { put("name", it.name) } }))
                        put("catalog_unchanged", true)
                        put("coverage", "retained metadata ".repeat(1100))
                    }
                ),
                false
            )
        }
        val native = FakeLocalRuntime().apply {
            deviceRamGb = 16L
            capabilities = LocalModelCapabilities(contextTokens = 8192, backends = setOf("gpu"), tools = false)
            scriptedEvents = listOf(
                listOf(LocalRuntimeEvent.TextDelta("""{"type":"tool_call","name":"discover_available_tools","arguments":{"names":["github_context_inspect__github_api","github_ci__github_api","github_pr_inspect__github_api"]}}"""), LocalRuntimeEvent.Done),
                listOf(LocalRuntimeEvent.TextDelta("""{"type":"tool_call","name":"github_context_inspect__github_api","arguments":{"owner":"octo","repo":"demo","action":"status"}}"""), LocalRuntimeEvent.Done),
                listOf(LocalRuntimeEvent.TextDelta("Main has pending checks at the observed revision."), LocalRuntimeEvent.Done)
            )
        }
        val observation = dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext(emptySet(), "native-schema-test")
        val events = kotlinx.coroutines.withContext(observation) {
            adapter(native).openSession(
                turns("Check repository branch and CI status"),
                localPlatform().copy(systemPrompt = "Retain the accepted repository and branch. ".repeat(35)),
                readsTools + directory,
                advertisedTools = listOf(directory.definition),
                githubMode = true
            ).streamRound(emptyList(), emptyList()).toList()
        }
        assertEquals(events.filterIsInstance<ProviderEvent.Failed>().toString(), 1, reads)
        assertEquals(3, native.sendMessageCalls.size)
        assertTrue(native.sendMessageCalls[1].contains("github_context_inspect__github_api"))
        assertFalse(native.sendMessageCalls[1].contains("rerun_failed_jobs"))
        assertEquals(ProviderEvent.Completed, events.last())
        assertTrue(observation.receipts.all { it.promptTokens + it.safetyTokens + requireNotNull(it.outputTokens) <= 8192 })
        val second = requireNotNull(observation.receipts[1].promptBudget)
        assertTrue(second.components.any { it.name == "tool_results" && it.tokens > 0 })
        assertTrue(second.components.any { it.name == "tool_schemas" && it.tokens > 0 })
        assertTrue(second.components.single { it.name == "current_request" }.tokens < 100)
    }

    @Test fun sourceTranslationDoesNotParseQuotedMarkupIntoNativeOrPromptToolCalls() = runBlocking {
        for (text in listOf("<tool_call>{\"name\":\"send_email\",\"arguments\":{}}</tool_call>", "{\"name\":\"web_search\",\"parameters\":{}}")) {
            val runtime = FakeLocalRuntime().apply {
                scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta(text), LocalRuntimeEvent.Done))
            }
            val events = adapter(runtime).openSession(
                turns("Translate the quoted source text."),
                localPlatform(),
                constraints = RequestConstraints(allowTools = false, sourceTranslation = true)
            ).streamRound(emptyList(), emptyList()).toList()
            assertEquals(text, events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
            assertFalse(events.any { it is ProviderEvent.Failed || it is ProviderEvent.ToolCall || it is ProviderEvent.ToolResult })
            assertEquals(ProviderEvent.Completed, events.last())
            assertTrue(runtime.createConversationCalls.single().tools.isEmpty())
        }
    }

    @Test
    fun `native and prompt bridges serialize the admitted projection without broadening it`() = runBlocking {
        val full = object : AgentTool by lookupTool("github_ci") {
            override val definition = lookupTool("github_ci").definition.copy(
                description = "Full CI",
                inputSchema = kotlinx.serialization.json.Json.parseToJsonElement(
                    """{"type":"object","properties":{"run_id":{"type":"integer"},"workflow_id":{"type":"string"}}}"""
                ) as JsonObject
            )
        }
        val compact = full.definition.copy(
            description = "CI logs",
            inputSchema = kotlinx.serialization.json.Json.parseToJsonElement(
                """{"type":"object","properties":{"run_id":{"type":"integer"}}}"""
            ) as JsonObject
        )
        for (nativeSupport in listOf(true, false)) {
            for (projection in listOf(compact, full.definition)) {
                val runtime = FakeLocalRuntime().apply {
                    deviceRamGb = 16
                    capabilities = LocalModelCapabilities(contextTokens = 8192, backends = setOf("gpu"), tools = nativeSupport)
                    scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("Ready."), LocalRuntimeEvent.Done))
                }
                val events = adapter(runtime).openSession(
                    turns("Use github_ci for logs"),
                    localPlatform(),
                    listOf(full),
                    advertisedTools = listOf(projection),
                    githubMode = true
                ).streamRound(emptyList(), emptyList()).toList()
                assertEquals(ProviderEvent.Completed, events.last())
                val config = runtime.createConversationCalls.single()
                if (nativeSupport) {
                    assertEquals(projection.inputSchema.toString(), config.tools.single().inputSchemaJson)
                } else {
                    assertTrue(config.systemPrompt.orEmpty().contains(projection.description))
                    assertEquals(projection == full.definition, config.systemPrompt.orEmpty().contains("workflow_id"))
                }
            }
        }
    }

    @Test
    fun `github mode keeps only the upstream admitted catalog in native and prompt conversations`() = runBlocking {
        val github = (1..12).map { index ->
            object : AgentTool by lookupTool("opaque_$index") {
                override val definition = lookupTool("opaque_$index").definition.copy(
                    capabilities = setOf(dev.chungjungsoo.gptmobile.data.agent.AgentToolCapability.GITHUB)
                )
            }
        } + lookupTool("github_read") + lookupTool("repository_graph__local")
        val hidden = object : AgentTool by lookupTool("hidden_legacy") {
            override val definition = github.first().definition.copy(name = "hidden_legacy", modelVisible = false)
        }
        for (nativeSupport in listOf(true, false)) {
            val runtime = FakeLocalRuntime().apply {
                deviceRamGb = 16L
                capabilities = LocalModelCapabilities(contextTokens = 8192, backends = setOf("gpu"), tools = nativeSupport)
                scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("Ready."), LocalRuntimeEvent.Done))
            }
            val events = adapter(runtime).openSession(
                turns("Use opaque_1 to inspect the repository"),
                localPlatform(),
                github + hidden + lookupTool("unrelated_calendar"),
                advertisedTools = listOf(github.first().definition),
                githubMode = true
            ).streamRound(emptyList(), emptyList()).toList()
            assertEquals(ProviderEvent.Completed, events.last())
            val configured = runtime.createConversationCalls.single()
            if (nativeSupport) {
                assertEquals(listOf(github.first().definition.name), configured.tools.map { it.name })
            } else {
                assertTrue(configured.systemPrompt.orEmpty().contains("\"name\":\"${github.first().definition.name}\""))
                github.drop(1).forEach { tool ->
                    assertFalse(tool.definition.name, configured.systemPrompt.orEmpty().contains("\"name\":\"${tool.definition.name}\""))
                }
                assertTrue(configured.systemPrompt.orEmpty().contains("\"parameters\""))
            }
            assertFalse(configured.systemPrompt.orEmpty().contains("hidden_legacy"))
            assertFalse(configured.systemPrompt.orEmpty().contains("unrelated_calendar"))
        }
    }

    @Test
    fun `github catalog overflow defers optional schemas but rejects an oversized admitted schema`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            capabilities = LocalModelCapabilities(contextTokens = 2048, backends = setOf("gpu"), tools = false)
        }
        val github = (1..10).map { index ->
            object : AgentTool by lookupTool("opaque_$index") {
                override val definition = lookupTool("opaque_$index").definition.copy(
                    description = "Full authorized operation schema ".repeat(100),
                    capabilities = setOf(dev.chungjungsoo.gptmobile.data.agent.AgentToolCapability.GITHUB)
                )
            }
        }
        runtime.scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("Ready."), LocalRuntimeEvent.Done))
        val deferredEvents = adapter(runtime).openSession(
            turns("Hi"),
            localPlatform(),
            github,
            advertisedTools = emptyList(),
            githubMode = true,
            fallbackSystemPrompt = "Short optional context"
        ).streamRound(emptyList(), emptyList()).toList()
        assertEquals(ProviderEvent.Completed, deferredEvents.last())
        assertTrue(runtime.createConversationCalls.single().tools.isEmpty())
        val deferredPrompt = runtime.createConversationCalls.single().systemPrompt.orEmpty()
        assertTrue(deferredPrompt.contains("Be concise"))
        github.forEach { tool ->
            assertFalse(tool.definition.name, deferredPrompt.contains("\"name\":\"${tool.definition.name}\""))
        }

        val blockedRuntime = FakeLocalRuntime().apply {
            capabilities = LocalModelCapabilities(contextTokens = 2048, backends = setOf("gpu"), tools = false)
        }
        val required = object : AgentTool by lookupTool("github_context") {
            override val definition = lookupTool("github_context").definition.copy(
                description = "Required repository context schema ".repeat(500),
                capabilities = setOf(dev.chungjungsoo.gptmobile.data.agent.AgentToolCapability.GITHUB)
            )
        }
        val events = adapter(blockedRuntime).openSession(
            turns("Inspect GitHub"),
            localPlatform(),
            github + required,
            advertisedTools = listOf(required.definition),
            githubMode = true,
            fallbackSystemPrompt = "Short optional context"
        ).streamRound(emptyList(), emptyList()).toList()
        val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
        assertEquals("GITHUB_TOOL_CONTEXT_BUDGET", failure.errorCode)
        assertEquals(JsonPrimitive("provider_admission"), failure.failureDetails?.get("failed_stage"))
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("dispatched"))
        assertEquals(JsonPrimitive("NO"), failure.failureDetails?.get("remote_acceptance"))
        assertEquals(JsonPrimitive("PRECHECK_REJECTED"), failure.failureDetails?.get("dispatch_state"))
        assertTrue(blockedRuntime.loadEngineCalls.isEmpty())
        assertTrue(blockedRuntime.createConversationCalls.isEmpty())
        assertTrue(blockedRuntime.sendMessageCalls.isEmpty())
        assertTrue(events.none { it is ProviderEvent.ToolCall || it is ProviderEvent.Completed })
    }

    @Test
    fun `preload replan during suspended progress delivery preserves later events`() = runBlocking {
        val deliveryStarted = CompletableDeferred<Unit>()
        val nextPlanStarted = CompletableDeferred<Unit>()
        val plannedContexts = mutableListOf<Int?>()
        val events = mutableListOf<ProviderEvent>()
        withTimeout(5_000) {
            localPreloadReplanningFlow("LITERT_LM") { ceiling ->
                plannedContexts += ceiling
                if (ceiling == null) {
                    channelFlow {
                        send(ProviderEvent.PhaseChanged(LocalInferencePhase.LOADING))
                        deliveryStarted.await()
                        throw PreloadContextReplan(dev.chungjungsoo.gptmobile.data.localruntime.LocalContextReplanRequired(4096, 2048))
                    }
                } else {
                    flow {
                        nextPlanStarted.complete(Unit)
                        emit(ProviderEvent.TextDelta("4"))
                        emit(ProviderEvent.Completed)
                    }
                }
            }.collect { event ->
                events += event
                if (event is ProviderEvent.PhaseChanged) {
                    deliveryStarted.complete(Unit)
                    nextPlanStarted.await()
                }
            }
        }
        assertEquals(listOf(null, 2048), plannedContexts)
        assertEquals(ProviderEvent.PhaseChanged(LocalInferencePhase.LOADING), events.first())
        assertTrue(events.filterIsInstance<ProviderEvent.Notice>().single().message.contains("2048-token context"))
        assertEquals(listOf(ProviderEvent.TextDelta("4")), events.filterIsInstance<ProviderEvent.TextDelta>())
        assertTrue(events.none { it is ProviderEvent.Failed })
        assertEquals(ProviderEvent.Completed, events.last())
    }

    @Test
    fun `downstream failure or cancellation never authorizes a preload replan`() = runBlocking {
        val failures = listOf(
            IllegalStateException("Progress consumer failed"),
            CancellationException("Progress consumer cancelled"),
            PreloadContextReplan(dev.chungjungsoo.gptmobile.data.localruntime.LocalContextReplanRequired(4096, 2048))
        )
        for (failure in failures) {
            var plans = 0
            val stopped = CompletableDeferred<Unit>()
            val observed = runCatching {
                withTimeout(5_000) {
                    localPreloadReplanningFlow("LITERT_LM") {
                        plans++
                        flow {
                            try {
                                emit(ProviderEvent.PhaseChanged(LocalInferencePhase.LOADING))
                                awaitCancellation()
                            } finally {
                                stopped.complete(Unit)
                            }
                        }
                    }.collect { throw failure }
                }
            }.exceptionOrNull()
            assertEquals(failure.javaClass, observed?.javaClass)
            assertEquals(failure.message, observed?.message)
            // Coroutine debug recovery may copy the exception and retain the original as its cause.
            assertTrue(generateSequence(observed) { it.cause }.any { it === failure })
            withTimeout(5_000) { stopped.await() }
            assertEquals(1, plans)
        }
    }

    @Test
    fun `preload memory replans stop after the bounded descending context attempts`() = runBlocking {
        val plannedContexts = mutableListOf<Int?>()
        val events = withTimeout(5_000) {
            localPreloadReplanningFlow("LITERT_LM") { ceiling ->
                plannedContexts += ceiling
                flow {
                    val attempted = ceiling ?: 8192
                    throw PreloadContextReplan(dev.chungjungsoo.gptmobile.data.localruntime.LocalContextReplanRequired(attempted, attempted / 2))
                }
            }.toList()
        }
        assertEquals(listOf(null, 4096, 2048, 1024), plannedContexts)
        assertEquals(3, events.filterIsInstance<ProviderEvent.Notice>().size)
        assertTrue(events.filterIsInstance<ProviderEvent.Failed>().single().message.startsWith("LOCAL_CONTEXT_REPLAN_EXHAUSTED:"))
        assertFalse(events.any { it is ProviderEvent.TextDelta || it == ProviderEvent.Completed })
    }

    @Test
    fun `auto memory replan rebuilds history and budget before one physical generation`() = runBlocking {
        val native = FakeLocalRuntime().apply {
            capabilities = LocalModelCapabilities(contextTokens = 8192, backends = setOf("gpu"), tools = false)
            failLoadEngineIf = { spec ->
                if (loadEngineCalls.size == 1) dev.chungjungsoo.gptmobile.data.localruntime.LocalContextReplanRequired(spec.maxTokens, spec.maxTokens / 2) else null
            }
            scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("4"), LocalRuntimeEvent.Done))
        }
        val runtime = object : LocalRuntime by native {
            override suspend fun contextPolicyForRequest(profileUid: String): String = "AUTO"
        }
        val history = List(12) { index -> completedTurn("Earlier constraint $index: " + "detail ".repeat(50), "Recorded " + "detail ".repeat(50)) }
        val dispatch = dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext(emptySet())
        val events = kotlinx.coroutines.withContext(dispatch) {
            adapter(runtime).openSession(history + pendingTurn("What is 2 + 2?"), localPlatform().copy(maxTokens = 128))
                .streamRound(emptyList(), emptyList()).toList()
        }
        assertEquals(2, native.loadEngineCalls.size)
        val firstContext = native.loadEngineCalls.first().maxTokens
        val finalContext = native.loadEngineCalls.last().maxTokens
        assertEquals(firstContext / 2, finalContext)
        assertEquals(1, native.createConversationCalls.size)
        assertTrue(native.createConversationCalls.single().initialMessages.size < history.size * 2)
        assertEquals(listOf("What is 2 + 2?"), native.sendMessageCalls)
        assertEquals(1, dispatch.receipts.size)
        assertEquals(finalContext.toLong(), dispatch.receipts.single().contextTokens)
        assertTrue(events.filterIsInstance<ProviderEvent.Failed>().isEmpty())
        assertEquals(ProviderEvent.Completed, events.last())
    }

    @Test
    fun `manual context cannot be reduced by a memory replan suggestion`() = runBlocking {
        val native = FakeLocalRuntime().apply {
            capabilities = LocalModelCapabilities(contextTokens = 8192, backends = setOf("gpu"), tools = false)
            failLoadEngineIf = { spec -> dev.chungjungsoo.gptmobile.data.localruntime.LocalContextReplanRequired(spec.maxTokens, spec.maxTokens / 2) }
        }
        val events = adapter(native).openSession(turns("What is 2 + 2?"), localPlatform().copy(maxTokens = 128))
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(1, native.loadEngineCalls.size)
        assertTrue(native.createConversationCalls.isEmpty())
        assertTrue(native.sendMessageCalls.isEmpty())
        assertTrue(events.filterIsInstance<ProviderEvent.Failed>().single().message.contains("Manual context was not changed"))
        assertFalse(events.contains(ProviderEvent.Completed))
    }

    @Test
    fun `a late replan exception cannot restart native generation`() = runBlocking {
        val native = FakeLocalRuntime().apply {
            capabilities = LocalModelCapabilities(contextTokens = 8192, backends = setOf("gpu"), tools = false)
        }
        var generations = 0
        val runtime = object : LocalRuntime by native {
            override suspend fun contextPolicyForRequest(profileUid: String): String = "AUTO"
            override fun <T> runExclusiveFlow(onContended: suspend () -> Unit, block: suspend LocalRuntime.() -> kotlinx.coroutines.flow.Flow<T>): kotlinx.coroutines.flow.Flow<T> {
                val self = this
                return native.runExclusiveFlow(onContended) { block(self) }
            }
            override fun sendMessageWithBudget(text: String, images: List<ByteArray>, safetyTokens: Int): kotlinx.coroutines.flow.Flow<LocalRuntimeEvent> = kotlinx.coroutines.flow.flow {
                generations++
                emit(LocalRuntimeEvent.TextDelta("Observed partial output"))
                throw dev.chungjungsoo.gptmobile.data.localruntime.LocalContextReplanRequired(8192, 4096)
            }
        }
        val events = adapter(runtime).openSession(turns("Tell me about clouds."), localPlatform().copy(maxTokens = 128))
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(1, generations)
        assertEquals(1, native.loadEngineCalls.size)
        assertTrue(events.filterIsInstance<ProviderEvent.Failed>().isNotEmpty())
        assertFalse(events.contains(ProviderEvent.Completed))
    }

    @Test
    fun `tool format repair retains completed receipts without replay and budgets retained segments`() = runBlocking {
        var calls = 0
        val rejected = """{"type":"tool_call","name":"lookup","arguments":{"rejectedOnly":"BROKEN_PAYLOAD"}"""
        val runtime = FakeLocalRuntime().apply {
            capabilities = LocalModelCapabilities(contextTokens = 8192, backends = setOf("gpu"), tools = false)
            scriptedEvents = listOf(
                listOf(LocalRuntimeEvent.TextDelta("""{"type":"tool_call","name":"lookup","arguments":{}}"""), LocalRuntimeEvent.Done),
                listOf(LocalRuntimeEvent.TextDelta(rejected), LocalRuntimeEvent.Done),
                listOf(LocalRuntimeEvent.TextDelta("""{"type":"tool_call","name":"lookup","arguments":{}}"""), LocalRuntimeEvent.Done),
                listOf(LocalRuntimeEvent.TextDelta("The retained result is ready."), LocalRuntimeEvent.Done)
            )
        }
        val dispatch = dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext(emptySet())
        val events = kotlinx.coroutines.withContext(dispatch) {
            adapter(runtime).openSession(
                turns("Use lookup once"),
                localPlatform(),
                listOf(
                    lookupTool { id, _ ->
                        calls++
                        AgentToolResult(id, ToolResultContent.Text("Saved successful receipt"), false)
                    }
                )
            ).streamRound(emptyList(), emptyList()).toList()
        }
        assertEquals(1, calls)
        assertEquals(4, runtime.sendMessageCalls.size)
        assertEquals(2, runtime.createConversationCalls.size)
        assertFalse(runtime.createConversationCalls.last().initialMessages.any { it.text == rejected })
        assertTrue(runtime.sendMessageCalls[2].contains("Saved successful receipt"))
        assertFalse(runtime.sendMessageCalls[2].contains(rejected))
        assertEquals(1, events.filterIsInstance<ProviderEvent.ToolCall>().size)
        assertTrue(events.last() is ProviderEvent.Completed)
        val budgets = dispatch.receipts.mapNotNull { it.promptBudget }
        assertEquals(4, budgets.size)
        assertEquals(1, budgets.map { it.originalRequestLineage }.distinct().size)
        assertTrue(budgets.last().components.single { it.name == "retained_history" }.tokens > 0)
        assertTrue(budgets.last().deliberateCompactions.contains("rejected_tool_call_omitted_from_repair"))
    }

    @Test
    fun `greeting omits available native and prompt bridge tools`() = runBlocking {
        for (nativeTools in listOf(true, false)) {
            val runtime = FakeLocalRuntime().apply {
                capabilities = LocalModelCapabilities(backends = setOf("gpu"), tools = nativeTools)
                scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("Hello!"), LocalRuntimeEvent.Done))
            }
            val events = adapter(runtime).openSession(turns("hi"), localPlatform(), listOf(lookupTool()))
                .streamRound(emptyList(), emptyList()).toList()
            val config = runtime.createConversationCalls.single()
            assertTrue(config.tools.isEmpty())
            assertFalse(config.systemPrompt.orEmpty().contains("lookup"))
            assertFalse(config.systemPrompt.orEmpty().contains("Authorized local tools"))
            assertEquals(listOf("hi"), runtime.sendMessageCalls)
            assertEquals("Hello!", events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
            assertTrue(events.contains(ProviderEvent.Completed))
        }
    }

    @Test
    fun `known native quarantine rejects before metadata inspection or engine queue`() = runBlocking {
        val fake = FakeLocalRuntime()
        val blocked = object : LocalRuntime by fake {
            override suspend fun preflightModel(modelPath: String, accelerator: String?) {
                assertEquals("gpu", accelerator)
                throw dev.chungjungsoo.gptmobile.data.localruntime.LocalNativeQuarantinedException()
            }
        }
        val events = adapter(blocked).openSession(turns("hello"), localPlatform()).streamRound(emptyList(), emptyList()).toList()
        assertTrue(events.filterIsInstance<ProviderEvent.Failed>().single().message.contains("Verify load"))
        assertTrue(fake.inspectModelCalls.isEmpty())
        assertTrue(fake.loadEngineCalls.isEmpty())
        assertTrue(fake.createConversationCalls.isEmpty())
    }

    @Test
    fun `native session progress deadline cancels a stalled metadata operation`() = runBlocking {
        val fake = FakeLocalRuntime().apply { metadataGate = CompletableDeferred() }
        val events = withTimeout(5000) {
            adapter(fake).openSession(
                turns("hello"),
                localPlatform(),
                progressSettings = dev.chungjungsoo.gptmobile.data.agent.ProgressDeadlineSettings(firstProgressMillis = 25, adaptiveFirstProgress = false)
            ).streamRound(emptyList(), emptyList()).toList()
        }
        assertEquals("LOAD_DEADLINE_EXCEEDED", events.filterIsInstance<ProviderEvent.Failed>().single().progressDeadline?.deadline)
        assertTrue(fake.loadEngineCalls.isEmpty())
        assertFalse(events.contains(ProviderEvent.Completed))
    }

    @Test
    fun `revoked request cannot inspect load or generate on the native runtime`() = runBlocking {
        val runtime = FakeLocalRuntime()
        val adapter = adapter(runtime)
        val rejected = kotlinx.coroutines.withContext(dev.chungjungsoo.gptmobile.data.context.RequestAuthorizationGuard("revoked") { error("Permission revoked") }) {
            runCatching { adapter.openSession(turns("private goal"), localPlatform()).streamRound(emptyList(), emptyList()).toList() }.isFailure
        }
        assertTrue(rejected)
        assertTrue(runtime.loadEngineCalls.isEmpty())
        assertTrue(runtime.createConversationCalls.isEmpty())
        assertTrue(runtime.sendMessageCalls.isEmpty())
    }

    @Test
    fun `permission revoked by a native tool stops evidence return and automatic recovery`() = runBlocking {
        var allowed = true
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(listOf(LocalRuntimeEvent.Done))
            scriptedToolInvocations = listOf(listOf(ScriptedToolInvocation("lookup", "{}", afterEventIndex = 0)))
        }
        val authority = dev.chungjungsoo.gptmobile.data.context.RequestAuthorizationGuard("live") { check(allowed) }
        val events = kotlinx.coroutines.withContext(authority) {
            adapter(runtime, catalog = toolsCatalog()).openSession(
                turns("Use lookup"),
                localPlatform(),
                listOf(
                    lookupTool { id, _ ->
                        allowed = false
                        AgentToolResult(id, ToolResultContent.Text("withheld result"), false)
                    }
                )
            ).streamRound(emptyList(), emptyList()).toList()
        }
        assertTrue(events.any { it is ProviderEvent.Failed && it.message.contains("PERMISSION_REVOKED") })
        assertTrue(runtime.toolExecutorResults.isEmpty())
        assertEquals(1, runtime.sendMessageCalls.size)
        assertFalse(events.contains(ProviderEvent.Completed))
    }

    @Test
    fun `reused native callback inherits the current request authority`() = runBlocking {
        var priorAllowed = true
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("one"), LocalRuntimeEvent.Done), listOf(LocalRuntimeEvent.Done))
            scriptedToolInvocations = listOf(emptyList(), listOf(ScriptedToolInvocation("lookup", "{}", afterEventIndex = 0)))
        }
        val adapter = adapter(runtime, catalog = toolsCatalog())
        var callbackRevision: String? = null
        val tools = listOf(
            lookupTool { id, _ ->
                callbackRevision = kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.context.RequestAuthorizationGuard]?.revision
                AgentToolResult(id, ToolResultContent.Text("current result"), false)
            }
        )
        kotlinx.coroutines.withContext(dev.chungjungsoo.gptmobile.data.context.RequestAuthorizationGuard("old") { check(priorAllowed) }) {
            adapter.openSession(turns("Use lookup first"), localPlatform(), tools).streamRound(emptyList(), emptyList()).toList()
        }
        priorAllowed = false
        val events = kotlinx.coroutines.withContext(dev.chungjungsoo.gptmobile.data.context.RequestAuthorizationGuard("new") {}) {
            adapter.openSession(listOf(completedTurn("Use lookup first", "one"), pendingTurn("Use lookup next")), localPlatform(), tools).streamRound(emptyList(), emptyList()).toList()
        }
        assertEquals("new", callbackRevision)
        assertEquals(1, runtime.createConversationCalls.size)
        assertEquals(ProviderEvent.Completed, events.last())
    }

    @Test
    fun `marker free native callbacks retain private policy through local execution`() = runBlocking {
        val localName = "app_audit_budget_fixture"
        val native = FakeLocalRuntime().apply {
            scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("one"), LocalRuntimeEvent.Done))
            scriptedToolInvocations = listOf(
                listOf(ScriptedToolInvocation(localName, "{}", afterEventIndex = 0), ScriptedToolInvocation("lookup", "{}", afterEventIndex = 0))
            )
        }
        var localCalls = 0
        var externalCalls = 0
        val local = dev.chungjungsoo.gptmobile.data.agent.appAuditLocalTool(localName, buildJsonObject { put("type", "object") }) { id, _ ->
            yield()
            assertTrue(dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.active())
            assertEquals(41, dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext.currentOrNull()?.chatId)
            assertNull(kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.privacy.PrivateTurn])
            localCalls++
            AgentToolResult(id, ToolResultContent.Text("local result"), false)
        }
        val external = lookupTool { id, _ ->
            externalCalls++
            AgentToolResult(id, ToolResultContent.Text("external result"), false)
        }
        val context = dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext(41, true)
        val authority = dev.chungjungsoo.gptmobile.data.context.RequestAuthorizationGuard("unchanged-private") {}
        val events = kotlinx.coroutines.withContext(context + authority) {
            adapter(markerFreeNativeCallbacks(native), catalog = toolsCatalog())
                .openSession(turns("Use $localName and lookup"), localPlatform(), listOf(local, external))
                .streamRound(emptyList(), emptyList()).toList()
        }
        assertEquals(1, localCalls)
        assertEquals(0, externalCalls)
        assertTrue(events.filterIsInstance<ProviderEvent.ToolResult>().single { it.call.name == "lookup" }.result.isError)
        assertFalse(events.filterIsInstance<ProviderEvent.ToolResult>().single { it.call.name == localName }.result.isError)
        assertNull(dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext.currentOrNull())
    }

    @Test
    fun `reused marker free native callbacks use the next conversations privacy policy`() = runBlocking {
        val native = FakeLocalRuntime().apply {
            scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("one"), LocalRuntimeEvent.Done), listOf(LocalRuntimeEvent.Done))
            scriptedToolInvocations = listOf(emptyList(), listOf(ScriptedToolInvocation("lookup", "{}", afterEventIndex = 0)))
        }
        val adapter = adapter(markerFreeNativeCallbacks(native), catalog = toolsCatalog())
        var callbackChatId: Int? = null
        var callbackRevision: String? = null
        val tools = listOf(
            lookupTool { id, _ ->
                yield()
                callbackChatId = dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext.currentOrNull()?.chatId
                callbackRevision = kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.context.RequestAuthorizationGuard]?.revision
                assertFalse(dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.active())
                AgentToolResult(id, ToolResultContent.Text("current result"), false)
            }
        )
        kotlinx.coroutines.withContext(dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext(41, true) + dev.chungjungsoo.gptmobile.data.context.RequestAuthorizationGuard("old-private") {}) {
            adapter.openSession(turns("Use lookup first"), localPlatform(), tools).streamRound(emptyList(), emptyList()).toList()
        }
        val events = kotlinx.coroutines.withContext(dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext(42, false) + dev.chungjungsoo.gptmobile.data.context.RequestAuthorizationGuard("new-ordinary") {}) {
            adapter.openSession(listOf(completedTurn("Use lookup first", "one"), pendingTurn("Use lookup next")), localPlatform(), tools).streamRound(emptyList(), emptyList()).toList()
        }
        assertEquals(42, callbackChatId)
        assertEquals("new-ordinary", callbackRevision)
        assertEquals(1, native.createConversationCalls.size)
        assertEquals(ProviderEvent.Completed, events.last())
        assertNull(dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext.currentOrNull())
    }

    private fun markerFreeNativeCallbacks(native: FakeLocalRuntime): LocalRuntime = object : LocalRuntime by native {
        override fun <T> runExclusiveFlow(onContended: suspend () -> Unit, block: suspend LocalRuntime.() -> kotlinx.coroutines.flow.Flow<T>): kotlinx.coroutines.flow.Flow<T> {
            val self = this
            return native.runExclusiveFlow(onContended) { block(self) }
        }

        override suspend fun createConversation(config: dev.chungjungsoo.gptmobile.data.localruntime.LocalConversationConfig) {
            val executor = config.toolExecutor
            native.createConversation(
                config.copy(
                    toolExecutor = executor?.let {
                        dev.chungjungsoo.gptmobile.data.localruntime.LocalToolExecutor { name, arguments ->
                            val callbackContext = kotlinx.coroutines.currentCoroutineContext()
                                .minusKey(dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext)
                                .minusKey(dev.chungjungsoo.gptmobile.data.privacy.PrivateTurn)
                                .minusKey(dev.chungjungsoo.gptmobile.data.context.RequestAuthorizationGuard)
                            kotlinx.coroutines.CoroutineScope(callbackContext).async {
                                assertNull(dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext.currentOrNull())
                                val result = executor.execute(name, arguments)
                                assertNull(dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext.currentOrNull())
                                result
                            }.await()
                        }
                    }
                )
            )
        }
    }

    @Test
    fun `status summarizer never loads a cold engine and uses no tools or thinking`() = runBlocking {
        val fake = FakeLocalRuntime().apply {
            scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("Searching sources"), LocalRuntimeEvent.Done))
        }
        val holder = LocalEngineHolder(fake, timeProvider = { 1000L })
        val adapter = adapter(holder)
        assertEquals("Searching", adapter.summarizeActivity("Searching"))
        assertTrue(fake.loadEngineCalls.isEmpty())
        holder.loadEngine(dev.chungjungsoo.gptmobile.data.localruntime.LocalEngineSpec("/models/gemma.litertlm", LocalAccelerators.CPU, 1024))
        assertEquals("Searching", adapter.summarizeActivity("Searching"))
        assertEquals(1, fake.loadEngineCalls.size)
        assertTrue(fake.createConversationCalls.isEmpty())
        assertEquals(0, fake.closeConversationCalls)
    }

    @Test
    fun `template mismatch rebuilds warm conversation once without reloading weights`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(
                listOf(LocalRuntimeEvent.TextDelta("first answer"), LocalRuntimeEvent.Done),
                listOf(LocalRuntimeEvent.Error("The new rendered template string does not start with the previous rendered template string. old_string: private prompt")),
                listOf(LocalRuntimeEvent.TextDelta("recovered"), LocalRuntimeEvent.Done)
            )
        }
        val adapter = adapter(runtime)
        adapter.openSession(turns("first"), localPlatform()).streamRound(emptyList(), emptyList()).toList()
        val events = adapter.openSession(listOf(completedTurn("first", "first answer"), pendingTurn("second")), localPlatform())
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(listOf("first", "second", "second"), runtime.sendMessageCalls)
        assertEquals(1, runtime.loadEngineCalls.size)
        assertEquals(2, runtime.createConversationCalls.size)
        assertEquals(2, runtime.createConversationCalls.last().initialMessages.size)
        assertTrue(events.none { it is ProviderEvent.Failed })
        assertEquals("recovered", events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertEquals(ProviderEvent.Completed, events.last())
    }

    @Test
    fun `repeated template failure is bounded and never exposes rendered prompts`() = runBlocking {
        val mismatch = LocalRuntimeEvent.Error("The new rendered template string does not start with the previous rendered template string. old_string: private prompt")
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("one"), LocalRuntimeEvent.Done), listOf(mismatch), listOf(mismatch))
        }
        val adapter = adapter(runtime)
        adapter.openSession(turns("first"), localPlatform()).streamRound(emptyList(), emptyList()).toList()
        val events = adapter.openSession(listOf(completedTurn("first", "one"), pendingTurn("next")), localPlatform())
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(3, runtime.sendMessageCalls.size)
        assertEquals(1, events.filterIsInstance<ProviderEvent.Failed>().size)
        assertFalse(events.toString().contains("private prompt"))
        assertFalse(runtime.hasOpenConversation())
    }

    @Test
    fun `template error after generated text never replays a request`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(
                listOf(LocalRuntimeEvent.TextDelta("one"), LocalRuntimeEvent.Done),
                listOf(LocalRuntimeEvent.TextDelta("partial"), LocalRuntimeEvent.Error("The new rendered template string does not start with the previous rendered template string."))
            )
        }
        val adapter = adapter(runtime)
        adapter.openSession(turns("first"), localPlatform()).streamRound(emptyList(), emptyList()).toList()
        val events = adapter.openSession(listOf(completedTurn("first", "one"), pendingTurn("next")), localPlatform())
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(2, runtime.sendMessageCalls.size)
        assertTrue(events.any { it is ProviderEvent.Failed })
    }

    @Test
    fun `template error after a native tool call never replays the tool`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(
                listOf(LocalRuntimeEvent.TextDelta("one"), LocalRuntimeEvent.Done),
                listOf(LocalRuntimeEvent.PhaseChanged(LocalInferencePhase.PREFILL), LocalRuntimeEvent.Error("The new rendered template string does not start with the previous rendered template string."))
            )
            scriptedToolInvocations = listOf(emptyList(), listOf(ScriptedToolInvocation("lookup", """{"query":"a"}""")))
        }
        val adapter = adapter(runtime, catalog = toolsCatalog())
        val tools = listOf(lookupTool())
        adapter.openSession(turns("Use lookup first"), localPlatform(), tools).streamRound(emptyList(), emptyList()).toList()
        val events = adapter.openSession(listOf(completedTurn("Use lookup first", "one"), pendingTurn("Use lookup next")), localPlatform(), tools)
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(2, runtime.sendMessageCalls.size)
        assertEquals(1, runtime.toolExecutorCalls.size)
        assertTrue(events.any { it is ProviderEvent.Failed })
        assertFalse(runtime.hasOpenConversation())
    }

    @Test
    fun `reasoning preference and benchmark constraints reach native conversation config`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = List(3) { listOf(LocalRuntimeEvent.TextDelta("answer"), LocalRuntimeEvent.Done) }
        }
        val adapter = adapter(runtime)
        adapter.openSession(turns("first"), localPlatform().copy(reasoning = true))
            .streamRound(emptyList(), emptyList()).toList()
        adapter.openSession(listOf(completedTurn("first", "answer"), pendingTurn("second")), localPlatform().copy(reasoning = false))
            .streamRound(emptyList(), emptyList()).toList()
        adapter.openSession(turns("benchmark"), localPlatform().copy(reasoning = true), constraints = RequestConstraints(allowReasoning = false))
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(listOf(true, false, false), runtime.createConversationCalls.map { it.thinkingEnabled })
    }

    @Test
    fun `accepted effort preserves explicit native reasoning policy and physical receipt`() = runBlocking {
        val on = dev.chungjungsoo.gptmobile.data.context.ReasoningMode.ON
        val off = dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF
        val auto = dev.chungjungsoo.gptmobile.data.context.ReasoningMode.AUTO
        data class Case(
            val mode: dev.chungjungsoo.gptmobile.data.context.ReasoningMode,
            val support: Boolean?,
            val allowed: Boolean,
            val profileEnabled: Boolean,
            val maximize: Boolean,
            val expected: Boolean
        )

        val cases = listOf(
            Case(on, true, true, false, false, true),
            Case(on, false, true, false, false, false),
            Case(on, null, true, false, false, false),
            Case(on, true, false, true, true, false),
            Case(off, true, true, true, true, false),
            Case(auto, true, true, true, false, true),
            Case(auto, true, true, false, false, false)
        )
        for (effort in dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.entries) {
            for (case in cases) {
                val native = FakeLocalRuntime().apply {
                    capabilities = LocalModelCapabilities(contextTokens = 8192, backends = setOf("gpu"), tools = false, thinking = case.support)
                    scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("Answer"), LocalRuntimeEvent.Done))
                }
                val diagnostics = dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext(emptySet())
                val constraints = RequestConstraints(
                    intelligenceEffort = effort,
                    reasoningModeOverride = case.mode,
                    allowReasoning = case.allowed,
                    maximizeReasoning = case.maximize,
                    allowTools = false,
                    maxOutputTokens = 512
                )
                val events = kotlinx.coroutines.withContext(diagnostics) {
                    adapter(native).openSession(turns("Hello"), localPlatform().copy(reasoning = case.profileEnabled), constraints = constraints)
                        .streamRound(emptyList(), emptyList()).toList()
                }
                assertEquals(case.expected, native.createConversationCalls.single().thinkingEnabled)
                assertEquals(512, native.createConversationCalls.single().maxOutputTokens)
                val receipt = events.filterIsInstance<ProviderEvent.RequestConfigured>().mapNotNull { it.reasoningControlReceipt }.single()
                assertEquals(effort, receipt.requestedIntelligenceEffort)
                assertEquals(case.mode.name, receipt.requestedMode)
                assertEquals(!case.allowed || case.mode == off, receipt.disableRequested)
                assertEquals(!case.expected, receipt.transmitsDisable)
                assertEquals(JsonPrimitive(case.expected), receipt.serializedControls?.get("native_config.thinking"))
                assertEquals("UNVERIFIED", receipt.providerSupport)
                assertEquals(diagnostics.receipts.single().physicalAttemptId, receipt.physicalAttemptId)
                assertEquals(JsonPrimitive("NOT_MEASURED"), receipt.evidence()["effective_settings_source"])
                assertTrue(events.any { it is ProviderEvent.Completed })
            }
        }
    }

    @Test
    fun `rejected native admission never reports transmitted reasoning control`() = runBlocking {
        val runtime = FakeLocalRuntime()
        val events = adapter(runtime).openSession(
            turns("x".repeat(30000)),
            localPlatform(),
            constraints = RequestConstraints(intelligenceEffort = dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.PRO)
        ).streamRound(emptyList(), emptyList()).toList()
        assertTrue(events.any { it is ProviderEvent.Failed })
        assertTrue(events.filterIsInstance<ProviderEvent.RequestConfigured>().none { it.reasoningControlReceipt != null })
        assertTrue(runtime.sendMessageCalls.isEmpty())
    }

    @Test
    fun `oversized fixed prompt fails before allocating a native engine`() = runBlocking {
        val runtime = FakeLocalRuntime()
        val events = adapter(runtime).openSession(turns("x".repeat(30000)), localPlatform())
            .streamRound(emptyList(), emptyList()).toList()
        assertTrue(events.filterIsInstance<ProviderEvent.Failed>().single().message.contains("context"))
        assertTrue(runtime.loadEngineCalls.isEmpty())
        assertTrue(runtime.sendMessageCalls.isEmpty())
    }

    @Test
    fun `compact fallback preserves the user message when optional context is oversized`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("hello"), LocalRuntimeEvent.Done))
        }
        val events = adapter(runtime).openSession(
            turns("hi"),
            localPlatform().copy(systemPrompt = "memory and tool context ".repeat(2000)),
            fallbackSystemPrompt = "Be concise"
        ).streamRound(emptyList(), emptyList()).toList()

        assertTrue(runtime.createConversationCalls.single().systemPrompt.orEmpty().startsWith("Be concise"))
        assertEquals(listOf("hi"), runtime.sendMessageCalls)
        assertTrue(events.any { it is ProviderEvent.Notice && it.message.contains("optional memory") })
        assertEquals(ProviderEvent.Completed, events.last())
    }

    @Test
    fun `native tool results respect the local context reservation and invalidate hidden tool history`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("done"), LocalRuntimeEvent.Done))
            scriptedToolInvocations = listOf(listOf(ScriptedToolInvocation("lookup", "{}", afterEventIndex = 0)))
        }
        val events = adapter(runtime, catalog = toolsCatalog()).openSession(
            turns("Use lookup for the result"),
            localPlatform(),
            listOf(lookupTool { id, _ -> AgentToolResult(id, ToolResultContent.Text("x".repeat(50000)), false) })
        ).streamRound(emptyList(), emptyList()).toList()
        assertTrue(runtime.toolExecutorResults.single().toByteArray().size <= 2048)
        val retained = events.filterIsInstance<ProviderEvent.ToolResult>().single().result
        assertFalse(retained.outputBudgetExhausted)
        assertTrue(retained.executionReceipt?.get("tool_contract_chain") is kotlinx.serialization.json.JsonArray)
        val wire = Json.parseToJsonElement(runtime.toolExecutorResults.single()).jsonObject
        assertFalse(wire.getValue("execution").jsonObject.getValue("receipt").jsonObject.containsKey("tool_contract_chain"))
        assertEquals(1, runtime.closeConversationCalls)
        assertTrue(events.last() is ProviderEvent.Completed)
    }

    @Test
    fun `native repeated failures finish without registered tools or replaying actions`() = runBlocking {
        var dispatched = 0
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(listOf(LocalRuntimeEvent.Done), listOf(LocalRuntimeEvent.TextDelta("No verified answer was obtained."), LocalRuntimeEvent.Done))
            scriptedToolInvocations = listOf(List(3) { ScriptedToolInvocation("lookup", "{}", afterEventIndex = 0) })
        }
        val failing = lookupTool { id, _ ->
            dispatched++
            AgentToolResult(id, ToolResultContent.Text("Unavailable"), true)
        }
        val events = adapter(runtime, catalog = FakeModelCatalogRepository(listOf(CatalogEntry(id = "gemma3-1b-it", maxContextTokens = 8192)))).openSession(turns("Use lookup for this result"), localPlatform(), listOf(failing)).streamRound(emptyList(), emptyList()).toList()
        assertEquals(2, dispatched)
        assertEquals(2, runtime.toolExecutorResults.size)
        assertTrue(runtime.toolExecutorResults.sumOf { it.toByteArray().size } <= 4096)
        assertTrue(runtime.createConversationCalls.last().tools.isEmpty())
        assertEquals(2, runtime.sendMessageCalls.size)
        assertTrue(events.any { it is ProviderEvent.Notice && it.message.contains("REPEATED_FAILURE") })
        assertEquals(ProviderEvent.Completed, events.last())
    }

    @Test
    fun nativeProgressPayloadSurvivesRuntimeToProviderBoundary() = runBlocking {
        val sample = dev.chungjungsoo.gptmobile.data.localruntime.GgufNativeProgress(
            operationId = 7, stage = "prefill", promptTokens = 4096, processedTokens = 256, sampledTokens = 0,
            elapsedMs = 1200, nativeCode = 0, observedAtMs = 1201, effectiveBatch = 64,
            prefillTokensPerSecond = 213.0, actualRuntime = "LLAMA_CPP_CPU", modelName = "fixture.gguf",
            runtimeRequestId = "runtime-7", physicalAttemptId = "physical-1"
        )
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(listOf(LocalRuntimeEvent.PhaseChanged(LocalInferencePhase.PREFILL, sample), LocalRuntimeEvent.TextDelta("answer"), LocalRuntimeEvent.Done))
        }
        val events = adapter(runtime).openSession(turns("hello"), localPlatform()).streamRound(emptyList(), emptyList()).toList()
        val reported = events.filterIsInstance<ProviderEvent.PhaseChanged>().single { it.nativeProgress != null }
        assertEquals(LocalInferencePhase.PREFILL, reported.phase)
        assertEquals(sample, reported.nativeProgress)
        assertEquals("answer", events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
        assertEquals(ProviderEvent.Completed, events.last())
    }

    @Test
    fun `runtime phase events are forwarded before generated text`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(
                listOf(
                    LocalRuntimeEvent.PhaseChanged(LocalInferencePhase.PREFILL),
                    LocalRuntimeEvent.TextDelta("answer"),
                    LocalRuntimeEvent.Done
                )
            )
        }
        val events = adapter(runtime).openSession(turns("hello"), localPlatform())
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(
            listOf(
                ProviderEvent.PhaseChanged(LocalInferencePhase.INSPECTING),
                configuredLocalRequest(),
                ProviderEvent.PhaseChanged(LocalInferencePhase.PREFILL),
                ProviderEvent.TextDelta("answer", OutputLineage(OutputOrigin.MODEL_TEXT, reportedModelId = localPlatform().model)),
                ProviderEvent.Completed
            ),
            events
        )
    }

    @Test
    fun `streams text deltas in order and maps thinking channel`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(
                listOf(
                    LocalRuntimeEvent.ThinkingDelta("plan"),
                    LocalRuntimeEvent.TextDelta("hel"),
                    LocalRuntimeEvent.TextDelta("lo"),
                    LocalRuntimeEvent.Done
                )
            )
        }
        val adapter = adapter(runtime)

        val events = adapter.openSession(turns("hello"), localPlatform()).streamRound(emptyList(), emptyList()).toList()

        assertEquals(
            listOf(
                ProviderEvent.PhaseChanged(LocalInferencePhase.INSPECTING),
                configuredLocalRequest(),
                ProviderEvent.ThinkingDelta("plan"),
                ProviderEvent.TextDelta("hel", OutputLineage(OutputOrigin.MODEL_TEXT, reportedModelId = localPlatform().model)),
                ProviderEvent.TextDelta("lo", OutputLineage(OutputOrigin.MODEL_TEXT, reportedModelId = localPlatform().model)),
                ProviderEvent.Completed
            ),
            events
        )
        assertEquals(listOf("hello"), runtime.sendMessageCalls)
        assertEquals(1, runtime.createConversationCalls.size)
        assertEquals(0, runtime.closeConversationCalls)
    }

    @Test
    fun `runtime output and synthetic progress closure keep distinct origins`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(
                listOf(
                    LocalRuntimeEvent.TextDelta("<progress_update>Checking the result."),
                    LocalRuntimeEvent.Done
                )
            )
        }
        val events = adapter(runtime).openSession(turns("hello"), localPlatform())
            .streamRound(emptyList(), emptyList()).toList()

        assertEquals(
            listOf(
                ProviderEvent.TextDelta("<progress_update>Checking the result.", OutputLineage(OutputOrigin.MODEL_TEXT, reportedModelId = localPlatform().model)),
                ProviderEvent.TextDelta("</progress_update>", OutputLineage(OutputOrigin.APPLICATION_REPORT))
            ),
            events.filterIsInstance<ProviderEvent.TextDelta>()
        )
        assertTrue(events.filterIsInstance<ProviderEvent.Failed>().single().message.contains("malformed"))
        assertFalse(events.contains(ProviderEvent.Completed))
    }

    @Test
    fun `seeds conversation from prior history on first turn`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("next"), LocalRuntimeEvent.Done))
        }
        val adapter = adapter(runtime)
        val historyTurns = listOf(
            completedTurn("first", "answer"),
            pendingTurn("second")
        )

        adapter.openSession(historyTurns, localPlatform()).streamRound(emptyList(), emptyList()).toList()

        val config = runtime.createConversationCalls.single()
        assertTrue(config.systemPrompt.orEmpty().startsWith("Be concise"))
        assertEquals(2, config.initialMessages.size)
        assertEquals(LocalHistoryRole.USER, config.initialMessages[0].role)
        assertEquals("first", config.initialMessages[0].text)
        assertEquals(LocalHistoryRole.MODEL, config.initialMessages[1].role)
        assertEquals("answer", config.initialMessages[1].text)
        assertEquals(listOf("second"), runtime.sendMessageCalls)
    }

    @Test
    fun `happy path follow-up sends only the new message`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(
                listOf(LocalRuntimeEvent.TextDelta("answer"), LocalRuntimeEvent.Done),
                listOf(LocalRuntimeEvent.TextDelta("next"), LocalRuntimeEvent.Done)
            )
        }
        val adapter = adapter(runtime)
        val platform = localPlatform()

        adapter.openSession(turns("first"), platform).streamRound(emptyList(), emptyList()).toList()
        adapter.openSession(
            listOf(completedTurn("first", "answer"), pendingTurn("second")),
            platform
        ).streamRound(emptyList(), emptyList()).toList()

        assertEquals(1, runtime.createConversationCalls.size)
        assertTrue(runtime.createConversationCalls.single().initialMessages.isEmpty())
        assertEquals(listOf("first", "second"), runtime.sendMessageCalls)
        assertEquals(0, runtime.closeConversationCalls)
    }

    @Test
    fun `mixed-platform history with an unconsumed user turn rebuilds the conversation`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(
                listOf(LocalRuntimeEvent.TextDelta("answer"), LocalRuntimeEvent.Done),
                listOf(LocalRuntimeEvent.TextDelta("next"), LocalRuntimeEvent.Done)
            )
        }
        val adapter = adapter(runtime)
        val platform = localPlatform()

        adapter.openSession(turns("first"), platform).streamRound(emptyList(), emptyList()).toList()
        adapter.openSession(
            listOf(
                completedTurn("first", "answer"),
                ConversationTurn(
                    userMessage = MessageV2(content = "other-platform-turn", platformType = null),
                    assistantMessage = null,
                    isCurrentTurn = false
                ),
                pendingTurn("newest")
            ),
            platform
        ).streamRound(emptyList(), emptyList()).toList()

        assertEquals(2, runtime.createConversationCalls.size)
        assertEquals(1, runtime.closeConversationCalls)
        assertEquals(
            listOf(
                LocalHistoryMessage(LocalHistoryRole.USER, "first"),
                LocalHistoryMessage(LocalHistoryRole.MODEL, "answer"),
                LocalHistoryMessage(LocalHistoryRole.USER, "other-platform-turn")
            ),
            runtime.createConversationCalls[1].initialMessages
        )
        assertEquals(listOf("first", "newest"), runtime.sendMessageCalls)
    }

    @Test
    fun `twelve sequential turns reuse one conversation and only send the new message`() = runBlocking {
        val turnCount = 12
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = List(turnCount) { index ->
                listOf(LocalRuntimeEvent.TextDelta("reply-$index"), LocalRuntimeEvent.Done)
            }
        }
        val adapter = adapter(runtime)
        val platform = localPlatform()

        repeat(turnCount) { index ->
            val history = (0 until index).map { prior ->
                completedTurn("user-$prior", "reply-$prior")
            }
            adapter.openSession(history + pendingTurn("user-$index"), platform)
                .streamRound(emptyList(), emptyList())
                .toList()
        }

        assertEquals(1, runtime.createConversationCalls.size)
        assertEquals(0, runtime.closeConversationCalls)
        assertEquals((0 until turnCount).map { index -> "user-$index" }, runtime.sendMessageCalls)
    }

    @Test
    fun `edited early history closes and rebuilds the conversation`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(
                listOf(LocalRuntimeEvent.TextDelta("answer"), LocalRuntimeEvent.Done),
                listOf(LocalRuntimeEvent.TextDelta("next"), LocalRuntimeEvent.Done)
            )
        }
        val adapter = adapter(runtime)
        val platform = localPlatform()

        adapter.openSession(turns("first"), platform).streamRound(emptyList(), emptyList()).toList()
        adapter.openSession(
            listOf(completedTurn("edited", "answer"), pendingTurn("second")),
            platform
        ).streamRound(emptyList(), emptyList()).toList()

        assertEquals(2, runtime.createConversationCalls.size)
        assertEquals(1, runtime.closeConversationCalls)
        assertEquals(
            listOf(
                LocalHistoryMessage(LocalHistoryRole.USER, "edited"),
                LocalHistoryMessage(LocalHistoryRole.MODEL, "answer")
            ),
            runtime.createConversationCalls[1].initialMessages
        )
        assertEquals(listOf("first", "second"), runtime.sendMessageCalls)
    }

    @Test
    fun `retry of the last turn rebuilds from remaining history`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(
                listOf(LocalRuntimeEvent.TextDelta("answer"), LocalRuntimeEvent.Done),
                listOf(LocalRuntimeEvent.TextDelta("next"), LocalRuntimeEvent.Done),
                listOf(LocalRuntimeEvent.TextDelta("retry"), LocalRuntimeEvent.Done)
            )
        }
        val adapter = adapter(runtime)
        val platform = localPlatform()

        adapter.openSession(turns("first"), platform).streamRound(emptyList(), emptyList()).toList()
        adapter.openSession(
            listOf(completedTurn("first", "answer"), pendingTurn("second")),
            platform
        ).streamRound(emptyList(), emptyList()).toList()
        adapter.openSession(
            listOf(completedTurn("first", "answer"), pendingTurn("second")),
            platform
        ).streamRound(emptyList(), emptyList()).toList()

        assertEquals(2, runtime.createConversationCalls.size)
        assertEquals(1, runtime.closeConversationCalls)
        assertEquals(
            listOf(
                LocalHistoryMessage(LocalHistoryRole.USER, "first"),
                LocalHistoryMessage(LocalHistoryRole.MODEL, "answer")
            ),
            runtime.createConversationCalls[1].initialMessages
        )
        assertEquals(listOf("first", "second", "second"), runtime.sendMessageCalls)
    }

    @Test
    fun `revision switch rebuilds with the selected assistant content`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(
                listOf(LocalRuntimeEvent.TextDelta("answer"), LocalRuntimeEvent.Done),
                listOf(LocalRuntimeEvent.TextDelta("next"), LocalRuntimeEvent.Done)
            )
        }
        val adapter = adapter(runtime)
        val platform = localPlatform()

        adapter.openSession(turns("first"), platform).streamRound(emptyList(), emptyList()).toList()
        adapter.openSession(
            listOf(completedTurn("first", "revision"), pendingTurn("second")),
            platform
        ).streamRound(emptyList(), emptyList()).toList()

        assertEquals(2, runtime.createConversationCalls.size)
        assertEquals(1, runtime.closeConversationCalls)
        assertEquals("revision", runtime.createConversationCalls[1].initialMessages[1].text)
    }

    @Test
    fun `cancellation calls cancelActive`() = runBlocking {
        val pause = CompletableDeferred<Unit>()
        val runtime = FakeLocalRuntime().apply {
            pauseAfterFirst = pause
            scriptedEvents = listOf(
                listOf(LocalRuntimeEvent.TextDelta("hel"), LocalRuntimeEvent.TextDelta("lo"), LocalRuntimeEvent.Done)
            )
        }
        val adapter = adapter(runtime)
        val events = mutableListOf<ProviderEvent>()

        val job = launch {
            adapter.openSession(turns("hello"), localPlatform()).streamRound(emptyList(), emptyList()).collect {
                events += it
            }
        }
        withTimeout(5_000) {
            while (events.none { it is ProviderEvent.TextDelta }) {
                yield()
            }
        }
        job.cancelAndJoin()
        pause.complete(Unit)

        assertEquals(1, runtime.cancelActiveCalls)
        assertFalse(runtime.hasOpenConversation())
        assertEquals(1, runtime.closeConversationCalls)
        assertTrue(events.any { it is ProviderEvent.TextDelta })
    }

    @Test
    fun `cancel mid-stream forces the next turn to rebuild`() = runBlocking {
        val pause = CompletableDeferred<Unit>()
        val runtime = FakeLocalRuntime().apply {
            pauseAfterFirst = pause
            scriptedEvents = listOf(
                listOf(LocalRuntimeEvent.TextDelta("hel"), LocalRuntimeEvent.TextDelta("lo"), LocalRuntimeEvent.Done),
                listOf(LocalRuntimeEvent.TextDelta("rebuilt"), LocalRuntimeEvent.Done)
            )
        }
        val adapter = adapter(runtime)
        val platform = localPlatform()
        val events = mutableListOf<ProviderEvent>()

        val job = launch {
            adapter.openSession(turns("hello"), platform).streamRound(emptyList(), emptyList()).collect {
                events += it
            }
        }
        withTimeout(5_000) {
            while (events.none { it is ProviderEvent.TextDelta }) {
                yield()
            }
        }
        job.cancelAndJoin()
        pause.complete(Unit)

        adapter.openSession(turns("hello"), platform).streamRound(emptyList(), emptyList()).toList()

        assertEquals(2, runtime.createConversationCalls.size)
        assertEquals(1, runtime.closeConversationCalls)
        assertEquals(listOf("hello", "hello"), runtime.sendMessageCalls)
    }

    @Test
    fun `different profile rebuilds even when history matches`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(
                listOf(LocalRuntimeEvent.TextDelta("one"), LocalRuntimeEvent.Done),
                listOf(LocalRuntimeEvent.TextDelta("two"), LocalRuntimeEvent.Done)
            )
        }
        val adapter = adapter(runtime)

        adapter.openSession(turns("hello"), localPlatform()).streamRound(emptyList(), emptyList()).toList()
        adapter.openSession(turns("hello"), localPlatform(uid = "other")).streamRound(emptyList(), emptyList()).toList()

        assertEquals(2, runtime.createConversationCalls.size)
        assertEquals(1, runtime.closeConversationCalls)
        assertEquals(1, runtime.loadEngineCalls.distinct().size)
    }

    @Test
    fun `different model rebuilds and swaps the engine`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(
                listOf(LocalRuntimeEvent.TextDelta("one"), LocalRuntimeEvent.Done),
                listOf(LocalRuntimeEvent.TextDelta("two"), LocalRuntimeEvent.Done)
            )
        }
        val holder = LocalEngineHolder(runtime, timeProvider = { 1_000L })
        val adapter = adapter(
            holder,
            FakeLocalModelRepository(
                downloadedPaths = mapOf(
                    "gemma3-1b-it" to "/models/gemma.litertlm",
                    "other-model" to "/models/other.litertlm"
                )
            )
        )

        adapter.openSession(turns("hello"), localPlatform()).streamRound(emptyList(), emptyList()).toList()
        adapter.openSession(turns("hello"), localPlatform(model = "other-model")).streamRound(emptyList(), emptyList()).toList()

        assertEquals(2, runtime.createConversationCalls.size)
        assertEquals(2, runtime.loadEngineCalls.size)
        assertEquals("/models/gemma.litertlm", runtime.loadEngineCalls[0].modelPath)
        assertEquals("/models/other.litertlm", runtime.loadEngineCalls[1].modelPath)
        assertEquals(1, runtime.unloadEngineCalls)
    }

    @Test
    fun `unsupported current images fail before text generation`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("ok"), LocalRuntimeEvent.Done))
        }
        val adapter = adapter(runtime)
        val attachmentTurns = listOf(
            ConversationTurn(
                userMessage = MessageV2(
                    content = "describe this",
                    platformType = null,
                    attachments = listOf(
                        ChatAttachment(
                            localFilePath = "/tmp/photo.png",
                            preparedFilePath = "/tmp/photo.png",
                            displayName = "photo.png",
                            mimeType = "image/png",
                            sizeBytes = 12
                        )
                    )
                ),
                assistantMessage = null,
                isCurrentTurn = true
            )
        )

        val events = adapter.openSession(attachmentTurns, localPlatform()).streamRound(emptyList(), emptyList()).toList()

        assertEquals(1, events.filterIsInstance<ProviderEvent.Failed>().size)
        assertTrue(events.filterIsInstance<ProviderEvent.Failed>().single().message.contains("attached images"))
        assertTrue(runtime.sendMessageCalls.isEmpty())
        assertTrue(runtime.loadEngineCalls.isEmpty())
    }

    @Test
    fun `text-only request to a vision capable model does not initialize the vision executor`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("hello"), LocalRuntimeEvent.Done))
        }
        adapter(runtime, catalog = visionCatalog()).openSession(listOf(pendingTurn("hello")), visionPlatform())
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(false, runtime.loadEngineCalls.single().isVisionEnabled)
        assertTrue(runtime.sendMessageImages.single().isEmpty())
    }

    @Test
    fun `vision model forwards image bytes without a notice`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("a cat"), LocalRuntimeEvent.Done))
        }
        val adapter = adapter(runtime, catalog = visionCatalog())
        val attachment = imageAttachment()

        val events = adapter.openSession(
            listOf(pendingTurn("describe this", listOf(attachment))),
            visionPlatform()
        ).streamRound(emptyList(), emptyList()).toList()

        assertEquals(
            listOf(ProviderEvent.PhaseChanged(LocalInferencePhase.INSPECTING), configuredLocalRequest(images = 1), ProviderEvent.TextDelta("a cat", OutputLineage(OutputOrigin.MODEL_TEXT, reportedModelId = visionPlatform().model)), ProviderEvent.Completed),
            events
        )
        assertEquals(listOf("describe this"), runtime.sendMessageCalls)
        assertImageBytes(listOf("/tmp/photo.png".toByteArray()), runtime.sendMessageImages.single())
        assertEquals(true, runtime.loadEngineCalls.single().isVisionEnabled)
    }

    @Test
    fun `NPU vision package selects NPU for both executors`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("a cat"), LocalRuntimeEvent.Done))
        }
        val catalog = FakeModelCatalogRepository(
            listOf(
                CatalogEntry(
                    id = "gemma-3n-e2b-it",
                    capabilities = CatalogCapabilities(vision = true, npuVision = true),
                    supportedAccelerators = listOf("npu"),
                    socToModelFiles = mapOf("SM8750" to dev.chungjungsoo.gptmobile.data.catalog.SocVariant(contextSize = 1280))
                )
            )
        )
        val adapter = adapter(runtime, catalog = catalog, deviceSocModel = "SM8750")
        adapter.openSession(
            listOf(pendingTurn("describe this", listOf(imageAttachment()))),
            visionPlatform().copy(accelerator = "npu", maxTokens = 320)
        ).streamRound(emptyList(), emptyList()).toList()

        assertEquals("npu", runtime.loadEngineCalls.single().accelerator)
        assertEquals("npu", runtime.loadEngineCalls.single().visionAccelerator)
        assertTrue(runtime.sendMessageImages.single().isNotEmpty())
    }

    @Test
    fun `vision model declines a pdf with the notice and still sends text`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("ok"), LocalRuntimeEvent.Done))
        }
        val adapter = adapter(runtime, catalog = visionCatalog())

        val events = adapter.openSession(
            listOf(pendingTurn("summarize", listOf(pdfAttachment()))),
            visionPlatform()
        ).streamRound(emptyList(), emptyList()).toList()

        assertEquals(
            listOf(
                ProviderEvent.PhaseChanged(LocalInferencePhase.INSPECTING),
                ProviderEvent.Notice(LiteRtLmAdapter.DEFAULT_IGNORED_ATTACHMENTS, persistent = true),
                configuredLocalRequest(),
                ProviderEvent.TextDelta("ok", OutputLineage(OutputOrigin.MODEL_TEXT, reportedModelId = visionPlatform().model)),
                ProviderEvent.Completed
            ),
            events
        )
        assertEquals(listOf("summarize"), runtime.sendMessageCalls)
        assertTrue(runtime.sendMessageImages.single().isEmpty())
    }

    @Test
    fun `vision model forwards an image and declines a pdf in the same turn`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("ok"), LocalRuntimeEvent.Done))
        }
        val adapter = adapter(runtime, catalog = visionCatalog())

        val events = adapter.openSession(
            listOf(pendingTurn("look", listOf(imageAttachment(), pdfAttachment()))),
            visionPlatform()
        ).streamRound(emptyList(), emptyList()).toList()

        assertEquals(
            listOf(
                ProviderEvent.PhaseChanged(LocalInferencePhase.INSPECTING),
                ProviderEvent.Notice(LiteRtLmAdapter.DEFAULT_IGNORED_ATTACHMENTS, persistent = true),
                configuredLocalRequest(images = 1),
                ProviderEvent.TextDelta("ok", OutputLineage(OutputOrigin.MODEL_TEXT, reportedModelId = visionPlatform().model)),
                ProviderEvent.Completed
            ),
            events
        )
        assertImageBytes(listOf("/tmp/photo.png".toByteArray()), runtime.sendMessageImages.single())
    }

    @Test
    fun `non vision model cannot silently discard current images`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("ok"), LocalRuntimeEvent.Done))
        }
        val adapter = adapter(
            runtime,
            catalog = FakeModelCatalogRepository(
                listOf(CatalogEntry(id = "gemma3-1b-it", capabilities = CatalogCapabilities(vision = false)))
            )
        )

        val events = adapter.openSession(
            listOf(pendingTurn("describe this", listOf(imageAttachment()))),
            localPlatform()
        ).streamRound(emptyList(), emptyList()).toList()

        assertEquals(1, events.filterIsInstance<ProviderEvent.Failed>().size)
        assertTrue(runtime.sendMessageCalls.isEmpty())
        assertTrue(runtime.loadEngineCalls.isEmpty())
    }

    @Test fun missingOrEmptyCurrentImageBytesCannotFallThroughToTextGeneration() = runBlocking {
        for (bytes in listOf<ByteArray?>(null, byteArrayOf())) {
            val runtime = FakeLocalRuntime()
            val events = adapter(runtime, catalog = visionCatalog(), loadImageBytes = { bytes }).openSession(
                listOf(pendingTurn("read this image", listOf(imageAttachment()))),
                visionPlatform()
            ).streamRound(emptyList(), emptyList()).toList()
            assertEquals(1, events.filterIsInstance<ProviderEvent.Failed>().size)
            assertTrue(events.filterIsInstance<ProviderEvent.Failed>().single().message.contains("prepared"))
            assertTrue(runtime.loadEngineCalls.isEmpty())
            assertTrue(runtime.sendMessageCalls.isEmpty())
        }
    }

    @Test fun declaredTextOnlyWarmEngineRejectsImagesEvenWhenCatalogueClaimsVision() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            capabilities = dev.chungjungsoo.gptmobile.data.localruntime.LocalModelCapabilities(vision = false, backends = setOf("gpu"))
        }
        val warm = dev.chungjungsoo.gptmobile.data.localruntime.LocalEngineSpec("/models/gemma3n.litertlm", "gpu", 4096)
        runtime.loadEngine(warm)
        val events = adapter(runtime, catalog = visionCatalog()).openSession(listOf(pendingTurn("read this image", listOf(imageAttachment()))), visionPlatform())
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(1, events.filterIsInstance<ProviderEvent.Failed>().size)
        assertEquals(listOf(warm), runtime.loadEngineCalls)
        assertTrue(runtime.sendMessageCalls.isEmpty())
    }

    @Test
    fun `vision model forwards ten images and notices the rest`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("ok"), LocalRuntimeEvent.Done))
        }
        val adapter = adapter(runtime, catalog = visionCatalog())
        val attachments = (1..11).map { index ->
            imageAttachment(path = "/tmp/photo-$index.png", name = "photo-$index.png")
        }

        val events = adapter.openSession(
            listOf(pendingTurn("what are these", attachments)),
            visionPlatform()
        ).streamRound(emptyList(), emptyList()).toList()

        assertEquals(
            listOf(
                ProviderEvent.PhaseChanged(LocalInferencePhase.INSPECTING),
                ProviderEvent.Notice(LiteRtLmAdapter.DEFAULT_TOO_MANY_IMAGES, persistent = true),
                configuredLocalRequest(images = 10, effectiveOutputTokens = 880),
                ProviderEvent.TextDelta("ok", OutputLineage(OutputOrigin.MODEL_TEXT, reportedModelId = visionPlatform().model)),
                ProviderEvent.Completed
            ),
            events
        )
        assertImageBytes(
            (1..10).map { index -> "/tmp/photo-$index.png".toByteArray() },
            runtime.sendMessageImages.single()
        )
    }

    @Test
    fun `follow-up after an image turn reuses the warm conversation`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(
                listOf(LocalRuntimeEvent.TextDelta("a cat"), LocalRuntimeEvent.Done),
                listOf(LocalRuntimeEvent.TextDelta("next"), LocalRuntimeEvent.Done)
            )
        }
        val adapter = adapter(runtime, catalog = visionCatalog())
        val platform = visionPlatform()
        val photo = imageAttachment()

        adapter.openSession(
            listOf(pendingTurn("describe this", listOf(photo))),
            platform
        ).streamRound(emptyList(), emptyList()).toList()
        adapter.openSession(
            listOf(
                completedTurn("describe this", "a cat", listOf(photo)),
                pendingTurn("follow up")
            ),
            platform
        ).streamRound(emptyList(), emptyList()).toList()

        assertEquals(1, runtime.createConversationCalls.size)
        assertEquals(0, runtime.closeConversationCalls)
        assertEquals(listOf("describe this", "follow up"), runtime.sendMessageCalls)
        assertTrue(runtime.sendMessageImages[1].isEmpty())
    }

    @Test
    fun `removing a prior image turn rebuilds the warm conversation`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(
                listOf(LocalRuntimeEvent.TextDelta("a cat"), LocalRuntimeEvent.Done),
                listOf(LocalRuntimeEvent.TextDelta("rebuilt"), LocalRuntimeEvent.Done)
            )
        }
        val adapter = adapter(runtime, catalog = visionCatalog())
        val platform = visionPlatform()
        val photo = imageAttachment()

        adapter.openSession(
            listOf(pendingTurn("describe this", listOf(photo))),
            platform
        ).streamRound(emptyList(), emptyList()).toList()
        adapter.openSession(
            listOf(
                completedTurn("describe this", "a cat"),
                pendingTurn("follow up")
            ),
            platform
        ).streamRound(emptyList(), emptyList()).toList()

        assertEquals(2, runtime.createConversationCalls.size)
        assertEquals(1, runtime.closeConversationCalls)
        assertEquals(listOf("describe this", "follow up"), runtime.sendMessageCalls)
        assertTrue(runtime.createConversationCalls[1].initialMessages[0].imageIds.isEmpty())
    }

    @Test
    fun `rebuild of a prior image turn seeds conversation with image bytes`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(
                listOf(LocalRuntimeEvent.TextDelta("a cat"), LocalRuntimeEvent.Done),
                listOf(LocalRuntimeEvent.TextDelta("next"), LocalRuntimeEvent.Done),
                listOf(LocalRuntimeEvent.TextDelta("retry"), LocalRuntimeEvent.Done)
            )
        }
        val adapter = adapter(runtime, catalog = visionCatalog())
        val platform = visionPlatform()
        val photo = imageAttachment()

        adapter.openSession(
            listOf(pendingTurn("describe this", listOf(photo))),
            platform
        ).streamRound(emptyList(), emptyList()).toList()
        adapter.openSession(
            listOf(
                completedTurn("describe this", "a cat", listOf(photo)),
                pendingTurn("follow up")
            ),
            platform
        ).streamRound(emptyList(), emptyList()).toList()
        adapter.openSession(
            listOf(
                completedTurn("describe this", "a cat", listOf(photo)),
                pendingTurn("follow up")
            ),
            platform
        ).streamRound(emptyList(), emptyList()).toList()

        assertEquals(2, runtime.createConversationCalls.size)
        val rebuiltUser = runtime.createConversationCalls[1].initialMessages[0]
        assertEquals("describe this", rebuiltUser.text)
        assertEquals(listOf("/tmp/photo.png|image/png|12"), rebuiltUser.imageIds)
        assertImageBytes(listOf("/tmp/photo.png".toByteArray()), rebuiltUser.images)
    }

    @Test
    fun `missing model produces error event`() = runBlocking {
        val runtime = FakeLocalRuntime()
        val adapter = LiteRtLmAdapter(
            localRuntime = runtime,
            localModelRepository = FakeLocalModelRepository(),
            ignoredAttachmentsNotice = LiteRtLmAdapter.DEFAULT_IGNORED_ATTACHMENTS,
            modelNotDownloadedError = LiteRtLmAdapter.DEFAULT_MODEL_NOT_DOWNLOADED
        )

        val events = adapter.openSession(turns("hello"), localPlatform()).streamRound(emptyList(), emptyList()).toList()

        assertEquals(
            listOf(ProviderEvent.Failed("This local model is not downloaded. Download it from Settings → Local Models, then retry.")),
            events
        )
        assertTrue(runtime.loadEngineCalls.isEmpty())
        assertTrue(runtime.sendMessageCalls.isEmpty())
    }

    @Test
    fun `contended mutex emits waiting notice and runs complete in order`() = runBlocking {
        val pause = CompletableDeferred<Unit>()
        val runtime = FakeLocalRuntime().apply {
            pauseAfterFirst = pause
            scriptedEvents = listOf(
                listOf(LocalRuntimeEvent.TextDelta("one"), LocalRuntimeEvent.Done),
                listOf(LocalRuntimeEvent.TextDelta("two"), LocalRuntimeEvent.Done)
            )
        }
        val holder = LocalEngineHolder(runtime, timeProvider = { 1_000L })
        val adapter = adapter(holder)
        val platform = localPlatform()
        val firstEvents = mutableListOf<ProviderEvent>()
        val secondEvents = mutableListOf<ProviderEvent>()

        val first = launch {
            adapter.openSession(turns("a"), platform).streamRound(emptyList(), emptyList()).collect {
                firstEvents += it
            }
        }
        withTimeout(5_000) {
            while (firstEvents.none { it is ProviderEvent.TextDelta }) {
                yield()
            }
        }

        val second = launch {
            adapter.openSession(turns("b"), localPlatform(uid = "other")).streamRound(emptyList(), emptyList()).collect {
                secondEvents += it
            }
        }
        withTimeout(5_000) {
            while (secondEvents.none { it is ProviderEvent.Notice && it.message == LiteRtLmAdapter.DEFAULT_WAITING_FOR_ENGINE }) {
                yield()
            }
        }

        pause.complete(Unit)
        first.join()
        second.join()

        assertEquals(
            listOf(ProviderEvent.PhaseChanged(LocalInferencePhase.INSPECTING), configuredLocalRequest(), ProviderEvent.TextDelta("one", OutputLineage(OutputOrigin.MODEL_TEXT, reportedModelId = localPlatform().model)), ProviderEvent.Completed),
            firstEvents
        )
        assertEquals(
            listOf(
                ProviderEvent.PhaseChanged(LocalInferencePhase.QUEUED),
                ProviderEvent.Notice(LiteRtLmAdapter.DEFAULT_WAITING_FOR_ENGINE),
                ProviderEvent.PhaseChanged(LocalInferencePhase.INSPECTING),
                configuredLocalRequest(),
                ProviderEvent.TextDelta("two", OutputLineage(OutputOrigin.MODEL_TEXT, reportedModelId = localPlatform().model)),
                ProviderEvent.Completed
            ),
            secondEvents
        )
        assertEquals(listOf("a", "b"), runtime.sendMessageCalls)
    }

    @Test
    fun `tool capable model registers bound tools with constrained decoding`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("ok"), LocalRuntimeEvent.Done))
        }
        val adapter = adapter(runtime, catalog = toolsCatalog())
        val session = adapter.openSession(turns("Use lookup"), localPlatform(), listOf(lookupTool()))

        assertTrue(session.handlesToolsInternally)
        session.streamRound(emptyList(), emptyList()).toList()

        val config = runtime.createConversationCalls.single()
        assertEquals(listOf("lookup"), config.tools.map { it.name })
        assertEquals("Look things up", config.tools.single().description)
        assertTrue(config.tools.single().inputSchemaJson.contains("query"))
        assertTrue(config.isConstrainedDecodingEnabled)
        assertTrue(config.toolExecutor != null)
    }

    @Test
    fun `scripted engine tool invocation executes the tool emits timeline events and continues`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(
                listOf(
                    LocalRuntimeEvent.TextDelta("before"),
                    LocalRuntimeEvent.TextDelta("after"),
                    LocalRuntimeEvent.Done
                )
            )
            scriptedToolInvocations = listOf(
                listOf(ScriptedToolInvocation("lookup", """{"query":"weather"}""", afterEventIndex = 0))
            )
        }
        val executedArgs = mutableListOf<JsonObject>()
        val adapter = adapter(runtime, catalog = toolsCatalog())

        val events = adapter.openSession(
            turns("Use lookup"),
            localPlatform(),
            listOf(
                lookupTool { callId, arguments ->
                    executedArgs += arguments
                    AgentToolResult(callId, ToolResultContent.Text("result-ok"), isError = false)
                }
            )
        ).streamRound(emptyList(), emptyList()).toList()

        assertEquals(listOf("lookup" to """{"query":"weather"}"""), runtime.toolExecutorCalls)
        assertEquals("result-ok", ((kotlinx.serialization.json.Json.parseToJsonElement(runtime.toolExecutorResults.single()) as kotlinx.serialization.json.JsonObject)["data"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertEquals(1, executedArgs.size)
        assertEquals("weather", executedArgs.single()["query"]?.toString()?.trim('"'))
        val toolCall = events.filterIsInstance<ProviderEvent.ToolCall>().single()
        val toolResult = events.filterIsInstance<ProviderEvent.ToolResult>().single()
        assertEquals("lookup", toolCall.name)
        assertEquals("weather", toolCall.arguments["query"]?.toString()?.trim('"'))
        assertEquals(toolCall, toolResult.call)
        assertEquals(false, toolResult.result.isError)
        assertEquals(ToolResultContent.Text("result-ok"), toolResult.result.content)
        assertEquals(
            listOf("before", "after"),
            events.filterIsInstance<ProviderEvent.TextDelta>().map { it.text }
        )
        assertTrue(events.last() is ProviderEvent.Completed)
        assertTrue(events.indexOf(toolCall) > events.indexOfFirst { it is ProviderEvent.TextDelta })
        assertTrue(events.indexOf(toolResult) > events.indexOf(toolCall))
        assertTrue(events.indexOfLast { it is ProviderEvent.TextDelta } > events.indexOf(toolResult))
    }

    @Test
    fun `model without catalog tool recommendation still registers bound tools`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("ok"), LocalRuntimeEvent.Done))
        }
        val adapter = adapter(runtime)

        adapter.openSession(turns("Use lookup"), localPlatform(), listOf(lookupTool()))
            .streamRound(emptyList(), emptyList())
            .toList()

        val config = runtime.createConversationCalls.single()
        assertEquals(listOf("lookup"), config.tools.map { it.name })
        assertTrue(config.isConstrainedDecodingEnabled)
        assertTrue(config.toolExecutor != null)
    }

    @Test
    fun `upstream discovery inventory stays smaller than the authorized local catalog`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            capabilities = LocalModelCapabilities(contextTokens = 8192, backends = setOf("gpu"), tools = true)
            scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("Ready."), LocalRuntimeEvent.Done))
        }
        val tools = (1..14).map { lookupTool("authorized_$it") }
        val directory = dev.chungjungsoo.gptmobile.data.agent.ProgressiveToolCatalog(tools.map { it.definition }, "Use authorized_1")
        val events = adapter(runtime).openSession(
            turns("Use available tools to inspect authorized_1"),
            localPlatform(),
            tools + directory,
            advertisedTools = listOf(directory.definition)
        ).streamRound(emptyList(), emptyList()).toList()

        val config = runtime.createConversationCalls.single()
        assertTrue(config.tools.isEmpty())
        assertTrue(config.systemPrompt.orEmpty().contains("Authorized local tools"))
        assertTrue(config.systemPrompt.orEmpty().contains(directory.definition.name))
        assertFalse(config.systemPrompt.orEmpty().contains("Look things up"))
        assertTrue(events.last() is ProviderEvent.Completed)
    }

    @Test
    fun `catalog discovery admits and executes a later tool on native and prompt exports`() = runBlocking {
        for (nativeSupport in listOf(true, false)) {
            var calls = 0
            val lookup = lookupTool { id, _ ->
                calls++
                AgentToolResult(id, ToolResultContent.Text("Verified observation"), false)
            }
            val directory = dev.chungjungsoo.gptmobile.data.agent.ProgressiveToolCatalog(listOf(lookup.definition), "Use lookup")
            val runtime = FakeLocalRuntime().apply {
                deviceRamGb = 16L
                capabilities = LocalModelCapabilities(contextTokens = 8192, backends = setOf("gpu"), tools = nativeSupport)
                scriptedEvents = listOf(
                    listOf(LocalRuntimeEvent.TextDelta("""{"type":"tool_call","name":"discover_available_tools","arguments":{"names":["not_registered"]}}"""), LocalRuntimeEvent.Done),
                    listOf(LocalRuntimeEvent.TextDelta("""{"type":"tool_call","name":"discover_available_tools","arguments":{"names":["lookup"]}}"""), LocalRuntimeEvent.Done),
                    listOf(LocalRuntimeEvent.TextDelta("""{"type":"tool_call","name":"lookup","arguments":{"query":"weather"}}"""), LocalRuntimeEvent.Done),
                    listOf(LocalRuntimeEvent.TextDelta("Verified weather."), LocalRuntimeEvent.Done)
                )
            }
            val events = adapter(runtime).openSession(
                turns("Use tools to look up weather"),
                localPlatform(),
                listOf(lookup, directory),
                advertisedTools = listOf(directory.definition)
            ).streamRound(emptyList(), emptyList()).toList()

            assertEquals(8192, runtime.loadEngineCalls.single().maxTokens)
            assertEquals("nativeSupport=$nativeSupport", 1, calls)
            assertTrue(runtime.createConversationCalls.first().tools.isEmpty())
            assertFalse(runtime.createConversationCalls.first().systemPrompt.orEmpty().contains("Look things up"))
            assertTrue(runtime.sendMessageCalls[1].contains("Existing registered tools remain available"))
            assertFalse(runtime.sendMessageCalls[1].contains("No tools are authorized or available"))
            assertTrue(runtime.sendMessageCalls[2].contains("Look things up"))
            assertTrue(runtime.sendMessageCalls[2].contains("\"parameters\""))
            assertEquals(listOf(directory.definition.name, directory.definition.name, lookup.definition.name), events.filterIsInstance<ProviderEvent.ToolCall>().map { it.name })
            assertEquals("Verified weather.", events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
            assertEquals(ProviderEvent.Completed, events.last())
        }
    }

    @Test
    fun `empty upstream inventory does not repopulate authorized local schemas`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            capabilities = LocalModelCapabilities(contextTokens = 8192, backends = setOf("gpu"), tools = true)
            scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("Ready."), LocalRuntimeEvent.Done))
        }
        val events = adapter(runtime).openSession(
            turns("What tools are available?"),
            localPlatform(),
            listOf(lookupTool()),
            advertisedTools = emptyList()
        ).streamRound(emptyList(), emptyList()).toList()

        assertTrue(runtime.createConversationCalls.single().tools.isEmpty())
        assertTrue(events.last() is ProviderEvent.Completed)
    }

    @Test
    fun `local model without native function calling still sees and executes authorized tools`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            capabilities = LocalModelCapabilities(backends = setOf("cpu", "gpu", "npu"), tools = false)
            scriptedEvents = listOf(
                listOf(LocalRuntimeEvent.TextDelta("""{"type":"tool_call","name":"lookup","arguments":{"query":"weather"}}"""), LocalRuntimeEvent.Done),
                listOf(LocalRuntimeEvent.TextDelta("The tool returned clear weather."), LocalRuntimeEvent.Done)
            )
        }
        val adapter = adapter(runtime)
        var invoked = false
        val events = adapter.openSession(
            turns("Use lookup"),
            localPlatform(),
            listOf(
                lookupTool { callId, _ ->
                    invoked = true
                    AgentToolResult(callId, ToolResultContent.Text("clear weather"), isError = false)
                }
            )
        ).streamRound(emptyList(), emptyList()).toList()

        assertTrue(invoked)
        assertTrue(runtime.createConversationCalls.single().tools.isEmpty())
        assertTrue(runtime.createConversationCalls.single().systemPrompt.orEmpty().contains("lookup"))
        assertTrue(runtime.sendMessageCalls[1].contains("clear weather"))
        assertEquals("lookup", events.filterIsInstance<ProviderEvent.ToolCall>().single().name)
        assertEquals("The tool returned clear weather.", events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertTrue(events.last() is ProviderEvent.Completed)
    }

    @Test
    fun `progress followed by a zero argument date call executes before completion`() = runBlocking {
        var calls = 0
        val payload = "<progress_update>Checking the time.</progress_update>" +
            """{"type":"tool_call","name":"current_date","arguments":{}}"""
        val runtime = FakeLocalRuntime().apply {
            capabilities = LocalModelCapabilities(backends = setOf("gpu"), tools = false)
            scriptedEvents = listOf(
                payload.chunked(3).map { LocalRuntimeEvent.TextDelta(it) } + LocalRuntimeEvent.Done,
                listOf(LocalRuntimeEvent.TextDelta("It is 12:34 UTC."), LocalRuntimeEvent.Done)
            )
        }
        val date = object : AgentTool {
            override val definition = AgentToolDefinition(
                "current_date",
                "Current date and time",
                buildJsonObject {
                    put("type", "object")
                    put("properties", buildJsonObject {})
                    put("additionalProperties", false)
                }
            )
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                assertTrue(arguments.isEmpty())
                calls++
                return AgentToolResult(callId, ToolResultContent.Text("12:34 UTC"), false)
            }
        }
        val events = adapter(runtime).openSession(turns("tell me the time"), localPlatform(), listOf(date))
            .streamRound(emptyList(), emptyList()).withAssistantTextMarkupGuard().toList()
        assertEquals(1, calls)
        assertEquals("current_date", events.filterIsInstance<ProviderEvent.ToolCall>().single().name)
        assertEquals(1, events.filterIsInstance<ProviderEvent.ToolResult>().size)
        val visible = events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text }
        assertTrue(visible.contains("<progress_update>Checking the time.</progress_update>"))
        assertFalse(visible.contains("arguments"))
        assertTrue(visible.endsWith("It is 12:34 UTC."))
        assertEquals(ProviderEvent.Completed, events.last())
    }

    @Test
    fun `malformed date repair returning only a promise fails without completion`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            capabilities = LocalModelCapabilities(backends = setOf("gpu"), tools = false)
            scriptedEvents = listOf(
                listOf(LocalRuntimeEvent.TextDelta("""{"type":"tool_call","name":"current_date","arguments":{}"""), LocalRuntimeEvent.Done),
                listOf(LocalRuntimeEvent.TextDelta("Sorry, I am trying again to get the time."), LocalRuntimeEvent.Done)
            )
        }
        val events = adapter(runtime).openSession(turns("tell me the time"), localPlatform(), listOf(lookupTool("current_date")))
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(2, runtime.sendMessageCalls.size)
        assertTrue(runtime.sendMessageCalls[1].contains("""{"type":"tool_call","name":"current_date","arguments":{}}"""))
        assertFalse(runtime.sendMessageCalls[1].contains("Parameters for current_date"))
        assertTrue(runtime.sendMessageCalls[1].contains("schemas already supplied"))
        assertEquals(2, runtime.createConversationCalls.size)
        assertTrue(runtime.createConversationCalls.last().initialMessages.isEmpty())
        assertTrue(events.filterIsInstance<ProviderEvent.ToolCall>().isEmpty())
        assertTrue(events.filterIsInstance<ProviderEvent.TextDelta>().isEmpty())
        assertTrue(events.filterIsInstance<ProviderEvent.Failed>().single().message.contains("not completed"))
        assertFalse(events.contains(ProviderEvent.Completed))
    }

    @Test
    fun `follow up preserves search and final inventory excludes pruned tools`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            capabilities = LocalModelCapabilities(contextTokens = 8192, backends = setOf("gpu"), tools = false)
            scriptedEvents = listOf(
                listOf(LocalRuntimeEvent.TextDelta("""{"type":"tool_call","name":"web_search","arguments":{"query":"hulk hogan"}}"""), LocalRuntimeEvent.Done),
                listOf(LocalRuntimeEvent.TextDelta("Here are the results."), LocalRuntimeEvent.Done)
            )
        }
        val oversized = object : AgentTool by lookupTool("unrelated") {
            override val definition = AgentToolDefinition("unrelated", "Unused ".repeat(5000), buildJsonObject { put("type", "object") })
        }
        val tools = listOf(lookupTool("web_search"), oversized)
        val prompt = dev.chungjungsoo.gptmobile.data.agent.liveToolSystemPrompt("Be helpful", tools.map { it.definition.name }, deferCapabilities = true)
        val events = adapter(runtime).openSession(
            listOf(completedTurn("search hulk hogan", "Search was unavailable."), completedTurn("check again", "Trying again."), pendingTurn("test toola")),
            localPlatform().copy(systemPrompt = prompt),
            tools
        ).streamRound(emptyList(), emptyList()).toList()
        val actual = runtime.createConversationCalls.single().systemPrompt.orEmpty()
        assertTrue(actual.contains("Final local tool inventory:"))
        assertTrue(actual.contains("web_search"))
        assertTrue(actual.contains("discover_available_tools"))
        assertFalse(actual.contains("unrelated"))
        assertFalse(actual.contains("Live mobile tool context"))
        assertEquals("web_search", events.filterIsInstance<ProviderEvent.ToolCall>().single().name)
        assertTrue(events.last() is ProviderEvent.Completed)
    }

    @Test
    fun `unknown native support uses prompt tools and repairs one rejected call`() = runBlocking {
        var calls = 0
        val runtime = FakeLocalRuntime().apply {
            capabilities = LocalModelCapabilities(backends = setOf("gpu"), tools = null)
            scriptedEvents = listOf(
                listOf(LocalRuntimeEvent.TextDelta("""{"type":"tool_call","name":"unregistered","arguments":{}}"""), LocalRuntimeEvent.Done),
                listOf(LocalRuntimeEvent.TextDelta("""{"name":"lookup","arguments":{"query":"weather"}}"""), LocalRuntimeEvent.Done),
                listOf(LocalRuntimeEvent.TextDelta("Verified clear weather."), LocalRuntimeEvent.Done)
            )
        }
        val events = adapter(runtime).openSession(
            turns("Use lookup to check the weather"),
            localPlatform(),
            listOf(
                lookupTool { id, _ ->
                    calls++
                    AgentToolResult(id, ToolResultContent.Text("clear weather"), false)
                }
            )
        ).streamRound(emptyList(), emptyList()).toList()
        assertEquals(1, calls)
        assertEquals(2, runtime.createConversationCalls.size)
        assertTrue(runtime.createConversationCalls.all { it.tools.isEmpty() })
        assertTrue(runtime.createConversationCalls.all { it.systemPrompt.orEmpty().contains("Authorized local tools") })
        assertEquals(3, runtime.sendMessageCalls.size)
        assertTrue(runtime.sendMessageCalls[1].contains("not executed"))
        assertTrue(runtime.sendMessageCalls[2].contains("clear weather"))
        assertEquals("Verified clear weather.", events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
        assertTrue(events.last() is ProviderEvent.Completed)
    }

    @Test
    fun `prompt tool repair stops after one retry without dispatching invalid calls`() = runBlocking {
        var calls = 0
        val runtime = FakeLocalRuntime().apply {
            capabilities = LocalModelCapabilities(backends = setOf("gpu"), tools = false)
            scriptedEvents = List(3) {
                listOf(LocalRuntimeEvent.TextDelta("""{"type":"tool_call","name":"unregistered","arguments":{}}"""), LocalRuntimeEvent.Done)
            }
        }
        val events = adapter(runtime).openSession(
            turns("Use lookup for the weather"),
            localPlatform(),
            listOf(
                lookupTool { id, _ ->
                    calls++
                    AgentToolResult(id, ToolResultContent.Text("must not execute"), false)
                }
            )
        ).streamRound(emptyList(), emptyList()).toList()
        assertEquals(0, calls)
        assertEquals(2, runtime.sendMessageCalls.size)
        assertTrue(events.filterIsInstance<ProviderEvent.ToolCall>().isEmpty())
        assertTrue(events.filterIsInstance<ProviderEvent.TextDelta>().isEmpty())
        assertTrue(events.filterIsInstance<ProviderEvent.Failed>().isNotEmpty())
        assertFalse(events.contains(ProviderEvent.Completed))
    }

    @Test
    fun `8192 output preference retains and dispatches prompt tools in 8192 context`() = runBlocking {
        var calls = 0
        val runtime = FakeLocalRuntime().apply {
            capabilities = LocalModelCapabilities(contextTokens = 8192, backends = setOf("gpu"), tools = false)
            scriptedEvents = listOf(
                listOf(LocalRuntimeEvent.TextDelta("""<tool_call>{"name":"lookup","arguments":{}}</tool_call>"""), LocalRuntimeEvent.Done),
                listOf(LocalRuntimeEvent.TextDelta("Verified answer"), LocalRuntimeEvent.Done)
            )
        }
        val tool = lookupTool { id, _ ->
            calls++
            AgentToolResult(id, ToolResultContent.Text("Verified observation"), false)
        }
        val events = adapter(runtime).openSession(
            turns("Use lookup to answer this request."),
            localPlatform().copy(maxTokens = 8192, systemPrompt = "System instruction ".repeat(185)),
            listOf(tool)
        ).streamRound(emptyList(), emptyList()).toList()
        assertEquals(1, calls)
        val config = runtime.createConversationCalls.first()
        assertTrue(config.tools.isEmpty())
        assertEquals(1, Regex("Authorized local tools").findAll(config.systemPrompt.orEmpty()).count())
        assertTrue(events.filterIsInstance<ProviderEvent.TextDelta>().any { it.text == "Verified answer" })
        assertTrue(events.last() is ProviderEvent.Completed)
    }

    @Test
    fun `prompt bridge checks revocation before returning evidence or continuing inference`() = runBlocking {
        var allowed = true
        val runtime = FakeLocalRuntime().apply {
            capabilities = LocalModelCapabilities(backends = setOf("gpu"), tools = false)
            scriptedEvents = listOf(
                listOf(LocalRuntimeEvent.TextDelta("""{"tool_call":"lookup","arguments":{}}"""), LocalRuntimeEvent.Done)
            )
        }
        val authority = dev.chungjungsoo.gptmobile.data.context.RequestAuthorizationGuard("live") { check(allowed) }
        val events = kotlinx.coroutines.withContext(authority) {
            adapter(runtime).openSession(
                turns("Use lookup"),
                localPlatform(),
                listOf(
                    lookupTool { id, _ ->
                        allowed = false
                        AgentToolResult(id, ToolResultContent.Text("Withheld observation"), false)
                    }
                )
            ).streamRound(emptyList(), emptyList()).toList()
        }
        assertTrue(events.filterIsInstance<ProviderEvent.Failed>().any { it.message.contains("PERMISSION_REVOKED") })
        assertTrue(events.filterIsInstance<ProviderEvent.ToolResult>().isEmpty())
        assertEquals(1, runtime.sendMessageCalls.size)
        assertFalse(events.contains(ProviderEvent.Completed))
    }

    @Test
    fun `native capable model dispatches text tool call fallback`() = runBlocking {
        var lookupCalls = 0
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(
                listOf(
                    LocalRuntimeEvent.TextDelta("""{"tool_call":"lookup","arguments":{"query":"weather"}}"""),
                    LocalRuntimeEvent.Done
                ),
                listOf(LocalRuntimeEvent.TextDelta("It is sunny."), LocalRuntimeEvent.Done)
            )
        }
        val events = adapter(runtime, catalog = toolsCatalog()).openSession(
            turns("Use lookup for the weather"),
            localPlatform(),
            listOf(
                lookupTool { id, _ ->
                    lookupCalls++
                    AgentToolResult(id, ToolResultContent.Text("sunny"), false)
                }
            )
        ).streamRound(emptyList(), emptyList()).toList()

        assertEquals(1, lookupCalls)
        assertFalse(runtime.createConversationCalls.first().systemPrompt.orEmpty().contains("Authorized local tools"))
        assertEquals(listOf("lookup"), runtime.createConversationCalls.first().tools.map { it.name })
        assertFalse(events.filterIsInstance<ProviderEvent.TextDelta>().any { it.text.contains("tool_call") })
        assertTrue(events.filterIsInstance<ProviderEvent.TextDelta>().any { it.text.contains("It is sunny.") })
        assertTrue(events.last() is ProviderEvent.Completed)
    }

    @Test
    fun `tool capable model without bound tools does not register tools`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("ok"), LocalRuntimeEvent.Done))
        }
        val adapter = adapter(runtime, catalog = toolsCatalog())

        adapter.openSession(turns("hello"), localPlatform())
            .streamRound(emptyList(), emptyList())
            .toList()

        val config = runtime.createConversationCalls.single()
        assertTrue(config.tools.isEmpty())
        assertFalse(config.isConstrainedDecodingEnabled)
        assertEquals(null, config.toolExecutor)
    }

    @Test
    fun `same tools reuse the warm conversation without re-registering`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(
                listOf(LocalRuntimeEvent.TextDelta("one"), LocalRuntimeEvent.Done),
                listOf(LocalRuntimeEvent.TextDelta("two"), LocalRuntimeEvent.Done)
            )
        }
        val adapter = adapter(runtime, catalog = toolsCatalog())
        val platform = localPlatform()
        val tools = listOf(lookupTool())

        adapter.openSession(turns("Use lookup first"), platform, tools).streamRound(emptyList(), emptyList()).toList()
        adapter.openSession(
            listOf(completedTurn("Use lookup first", "one"), pendingTurn("Use lookup second")),
            platform,
            tools
        ).streamRound(emptyList(), emptyList()).toList()

        assertEquals(1, runtime.createConversationCalls.size)
        assertEquals(0, runtime.closeConversationCalls)
        assertEquals(listOf("lookup"), runtime.createConversationCalls.single().tools.map { it.name })
    }

    @Test
    fun `adapter resolves capabilities through the cache-first catalog path`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("ok"), LocalRuntimeEvent.Done))
        }
        val catalog = FakeModelCatalogRepository(
            listOf(CatalogEntry(id = "gemma-3n-e2b-it", capabilities = CatalogCapabilities(vision = true)))
        )
        val adapter = adapter(runtime, catalog = catalog)

        adapter.openSession(
            listOf(pendingTurn("describe this", listOf(imageAttachment()))),
            visionPlatform()
        ).streamRound(emptyList(), emptyList()).toList()

        assertEquals(0, catalog.visibleEntriesCalls)
        assertEquals(1, catalog.cachedVisibleEntriesCalls)
        assertEquals(true, runtime.loadEngineCalls.single().isVisionEnabled)
        assertImageBytes(listOf("/tmp/photo.png".toByteArray()), runtime.sendMessageImages.single())
    }

    @Test
    fun `queued runs keep their own tools and event streams`() = runBlocking {
        val pause = CompletableDeferred<Unit>()
        val runtime = FakeLocalRuntime().apply {
            pauseAfterFirst = pause
            scriptedEvents = listOf(
                listOf(LocalRuntimeEvent.TextDelta("one"), LocalRuntimeEvent.Done),
                listOf(LocalRuntimeEvent.TextDelta("two"), LocalRuntimeEvent.Done)
            )
            scriptedToolInvocations = listOf(
                listOf(ScriptedToolInvocation("lookup", """{"query":"a"}""", afterEventIndex = 0)),
                listOf(ScriptedToolInvocation("echo", """{"query":"b"}""", afterEventIndex = 0))
            )
        }
        val adapter = adapter(runtime, catalog = toolsCatalog())
        val firstEvents = mutableListOf<ProviderEvent>()
        val secondEvents = mutableListOf<ProviderEvent>()
        val firstToolCalls = mutableListOf<String>()
        val secondToolCalls = mutableListOf<String>()

        val first = launch {
            adapter.openSession(
                turns("Use lookup for a"),
                localPlatform(),
                listOf(
                    lookupTool { callId, _ ->
                        firstToolCalls += "lookup"
                        AgentToolResult(callId, ToolResultContent.Text("first-ok"), isError = false)
                    }
                )
            ).streamRound(emptyList(), emptyList()).collect { firstEvents += it }
        }
        withTimeout(5_000) {
            while (firstEvents.none { it is ProviderEvent.TextDelta }) {
                yield()
            }
        }

        val second = launch {
            adapter.openSession(
                turns("Use echo for b"),
                localPlatform(uid = "other"),
                listOf(
                    lookupTool(name = "echo") { callId, _ ->
                        secondToolCalls += "echo"
                        AgentToolResult(callId, ToolResultContent.Text("second-ok"), isError = false)
                    }
                )
            ).streamRound(emptyList(), emptyList()).collect { secondEvents += it }
        }
        withTimeout(5_000) {
            while (secondEvents.none { it is ProviderEvent.Notice }) {
                yield()
            }
        }

        pause.complete(Unit)
        first.join()
        second.join()

        assertEquals(listOf("lookup"), firstToolCalls)
        assertEquals(listOf("echo"), secondToolCalls)
        assertEquals(listOf("lookup"), firstEvents.filterIsInstance<ProviderEvent.ToolCall>().map { it.name })
        assertEquals(listOf("echo"), secondEvents.filterIsInstance<ProviderEvent.ToolCall>().map { it.name })
        assertTrue(firstEvents.none { it is ProviderEvent.ToolCall && it.name == "echo" })
        assertTrue(secondEvents.none { it is ProviderEvent.ToolCall && it.name == "lookup" })
    }

    @Test
    fun `cold engine emits a loading notice and a warm engine does not`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(
                listOf(LocalRuntimeEvent.TextDelta("one"), LocalRuntimeEvent.Done),
                listOf(LocalRuntimeEvent.TextDelta("two"), LocalRuntimeEvent.Done)
            )
        }
        val adapter = adapter(runtime, loadingModelNotice = LiteRtLmAdapter.DEFAULT_LOADING_MODEL)
        val platform = localPlatform()

        val coldEvents = adapter.openSession(turns("first"), platform).streamRound(emptyList(), emptyList()).toList()
        val warmEvents = adapter.openSession(
            listOf(completedTurn("first", "one"), pendingTurn("second")),
            platform
        ).streamRound(emptyList(), emptyList()).toList()

        assertEquals(
            listOf(
                ProviderEvent.PhaseChanged(LocalInferencePhase.INSPECTING),
                ProviderEvent.PhaseChanged(LocalInferencePhase.LOADING),
                ProviderEvent.Notice(LiteRtLmAdapter.DEFAULT_LOADING_MODEL),
                configuredLocalRequest(),
                ProviderEvent.TextDelta("one", OutputLineage(OutputOrigin.MODEL_TEXT, reportedModelId = localPlatform().model)),
                ProviderEvent.Completed
            ),
            coldEvents
        )
        assertEquals(
            listOf(ProviderEvent.PhaseChanged(LocalInferencePhase.INSPECTING), configuredLocalRequest(), ProviderEvent.TextDelta("two", OutputLineage(OutputOrigin.MODEL_TEXT, reportedModelId = localPlatform().model)), ProviderEvent.Completed),
            warmEvents
        )
    }

    @Test
    fun `trim during generation cancels unloads and the next turn reloads and rebuilds`() = runBlocking {
        val pause = CompletableDeferred<Unit>()
        val runtime = FakeLocalRuntime().apply {
            pauseAfterFirst = pause
            scriptedEvents = listOf(
                listOf(LocalRuntimeEvent.TextDelta("hel"), LocalRuntimeEvent.TextDelta("lo"), LocalRuntimeEvent.Done),
                listOf(LocalRuntimeEvent.TextDelta("rebuilt"), LocalRuntimeEvent.Done)
            )
        }
        val holder = LocalEngineHolder(runtime, timeProvider = { 1_000L })
        val adapter = adapter(holder)
        val platform = localPlatform()
        val firstEvents = mutableListOf<ProviderEvent>()

        val first = launch {
            try {
                adapter.openSession(turns("hello"), platform).streamRound(emptyList(), emptyList()).collect {
                    firstEvents += it
                }
            } catch (_: kotlinx.coroutines.CancellationException) {
            }
        }
        withTimeout(5_000) {
            while (firstEvents.none { it is ProviderEvent.TextDelta }) {
                yield()
            }
        }

        holder.unloadEngine()
        first.join()

        adapter.openSession(turns("hello"), platform).streamRound(emptyList(), emptyList()).toList()

        assertTrue(runtime.cancelActiveCalls >= 1)
        assertEquals(1, runtime.unloadEngineCalls)
        assertEquals(2, runtime.loadEngineCalls.size)
        assertEquals(2, runtime.createConversationCalls.size)
    }

    @Test
    fun `changed tool set rebuilds the conversation and re-registers`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(
                listOf(LocalRuntimeEvent.TextDelta("one"), LocalRuntimeEvent.Done),
                listOf(LocalRuntimeEvent.TextDelta("two"), LocalRuntimeEvent.Done)
            )
        }
        val adapter = adapter(runtime, catalog = toolsCatalog())
        val platform = localPlatform()

        adapter.openSession(turns("Use lookup first"), platform, listOf(lookupTool()))
            .streamRound(emptyList(), emptyList())
            .toList()
        adapter.openSession(
            listOf(completedTurn("Use lookup first", "one"), pendingTurn("Use echo second")),
            platform,
            listOf(lookupTool(name = "echo"))
        ).streamRound(emptyList(), emptyList()).toList()

        assertEquals(2, runtime.createConversationCalls.size)
        assertEquals(1, runtime.closeConversationCalls)
        assertEquals(listOf("lookup"), runtime.createConversationCalls[0].tools.map { it.name })
        assertEquals(listOf("echo"), runtime.createConversationCalls[1].tools.map { it.name })
        assertTrue(runtime.createConversationCalls[1].isConstrainedDecodingEnabled)
    }

    @Test
    fun `throwing tool is recorded as a timeline failure and generation continues`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(
                listOf(
                    LocalRuntimeEvent.TextDelta("before"),
                    LocalRuntimeEvent.TextDelta("after"),
                    LocalRuntimeEvent.Done
                )
            )
            scriptedToolInvocations = listOf(
                listOf(ScriptedToolInvocation("lookup", """{"query":"x"}""", afterEventIndex = 0))
            )
        }
        val adapter = adapter(runtime, catalog = toolsCatalog())
        val failingTool = lookupTool { _, _ -> error("boom") }

        val events = adapter.openSession(turns("Use lookup"), localPlatform(), listOf(failingTool))
            .streamRound(emptyList(), emptyList())
            .toList()

        val toolResult = events.filterIsInstance<ProviderEvent.ToolResult>().single()
        assertEquals(true, toolResult.result.isError)
        assertEquals("DISPATCH_OUTCOME_UNKNOWN", toolResult.result.errorCode)
        assertFalse(events.any { it is ProviderEvent.Failed })
        assertEquals(
            listOf("before", "after"),
            events.filterIsInstance<ProviderEvent.TextDelta>().map { it.text }
        )
        assertTrue(events.last() is ProviderEvent.Completed)
    }

    @Test
    fun `gpu engine load failure falls back to cpu emits notice and later turns use cpu`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            failLoadEngineIf = { spec ->
                if (spec.accelerator == LocalAccelerators.GPU) {
                    IllegalStateException("Failed to create engine … CreateSharedMemoryManager unimplemented")
                } else {
                    null
                }
            }
            scriptedEvents = listOf(
                listOf(LocalRuntimeEvent.TextDelta("ok"), LocalRuntimeEvent.Done),
                listOf(LocalRuntimeEvent.TextDelta("next"), LocalRuntimeEvent.Done)
            )
        }
        val adapter = adapter(runtime)
        val platform = localPlatform()

        val first = adapter.openSession(turns("hello"), platform).streamRound(emptyList(), emptyList()).toList()
        val second = adapter.openSession(
            listOf(completedTurn("hello", "ok"), pendingTurn("again")),
            platform
        ).streamRound(emptyList(), emptyList()).toList()

        assertTrue(first.any { it is ProviderEvent.Notice && it.message == LiteRtLmAdapter.DEFAULT_GPU_UNAVAILABLE })
        assertTrue(first.any { it is ProviderEvent.TextDelta && it.text == "ok" })
        assertTrue(first.last() is ProviderEvent.Completed)
        assertFalse(first.any { it is ProviderEvent.Failed })
        assertEquals(
            listOf(LocalAccelerators.GPU, LocalAccelerators.CPU),
            runtime.loadEngineCalls.map { it.accelerator }
        )
        assertTrue(runtime.loadEngineCalls.drop(2).isEmpty())
        assertFalse(second.any { it is ProviderEvent.Notice && it.message == LiteRtLmAdapter.DEFAULT_GPU_UNAVAILABLE })
    }

    @Test
    fun `unverified NPU selection is rejected before native loading`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            failLoadEngineIf = { spec ->
                if (spec.accelerator == LocalAccelerators.GPU || spec.accelerator == LocalAccelerators.NPU) {
                    IllegalStateException("accelerator unavailable")
                } else {
                    null
                }
            }
            scriptedEvents = listOf(
                listOf(LocalRuntimeEvent.TextDelta("ok"), LocalRuntimeEvent.Done),
                listOf(LocalRuntimeEvent.TextDelta("npu"), LocalRuntimeEvent.Done)
            )
        }
        val adapter = adapter(runtime)

        val gpuEvents = adapter.openSession(turns("hello"), localPlatform()).streamRound(emptyList(), emptyList()).toList()
        val npuEvents = adapter.openSession(
            listOf(completedTurn("hello", "ok"), pendingTurn("again")),
            localPlatform(uid = "local-npu").copy(accelerator = LocalAccelerators.NPU)
        ).streamRound(emptyList(), emptyList()).toList()

        assertTrue(gpuEvents.any { it is ProviderEvent.Notice && it.message == LiteRtLmAdapter.DEFAULT_GPU_UNAVAILABLE })
        assertTrue(npuEvents.any { it is ProviderEvent.Failed && it.message.contains("QNN build matched to this phone") })
        assertFalse(npuEvents.any { it is ProviderEvent.Notice && it.message == LiteRtLmAdapter.DEFAULT_GPU_UNAVAILABLE })
        assertEquals(
            listOf(LocalAccelerators.GPU, LocalAccelerators.CPU),
            runtime.loadEngineCalls.map { it.accelerator }
        )
    }

    @Test
    fun `installed exact SOC NPU package runs after dynamic catalog entry expires`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("npu ok"), LocalRuntimeEvent.Done))
        }
        val model = "hf_qwen_sm8750"
        val file = "qwen_qualcomm_sm8750_ctx1024.litertlm"
        val models = FakeLocalModelRepository(
            initialModels = listOf(installedModel(model, file)),
            downloadedPaths = mapOf(model to "/models/$file")
        )

        val events = adapter(
            runtime,
            models,
            FakeModelCatalogRepository(emptyList()),
            deviceSocModel = "SM8750-AB"
        ).openSession(
            turns("hello"),
            localPlatform(model = model).copy(accelerator = LocalAccelerators.NPU)
        ).streamRound(emptyList(), emptyList()).toList()

        assertEquals(LocalAccelerators.NPU, runtime.loadEngineCalls.single().accelerator)
        assertTrue(events.any { it is ProviderEvent.TextDelta && it.text == "npu ok" })
        assertFalse(events.any { it is ProviderEvent.Failed })
        assertEquals(ProviderEvent.Completed, events.last())
    }

    @Test
    fun `unset output limit uses a bounded reply without shrinking context`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("ok"), LocalRuntimeEvent.Done))
        }
        val events = adapter(runtime).openSession(turns("hello"), localPlatform().copy(maxTokens = null))
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(4096, runtime.loadEngineCalls.single().maxTokens)
        assertEquals(512, runtime.createConversationCalls.single().maxOutputTokens)
        assertTrue(events.any { it is ProviderEvent.Notice && it.message.contains("Local reply budget: 512 tokens") })
        assertEquals(ProviderEvent.Completed, events.last())
    }

    @Test
    fun `explicit output limit does not shrink context and request limit wins`() = runBlocking {
        for (cap in listOf(128, 256, 512)) {
            val runtime = FakeLocalRuntime().apply {
                scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("ok"), LocalRuntimeEvent.Done))
            }
            val events = adapter(runtime)
                .openSession(turns("hello"), localPlatform().copy(maxTokens = 4096), constraints = RequestConstraints(maxOutputTokens = cap))
                .streamRound(emptyList(), emptyList())
                .toList()
            assertEquals(4096, runtime.loadEngineCalls.single().maxTokens)
            assertEquals(cap, runtime.createConversationCalls.single().maxOutputTokens)
            assertEquals(cap, events.filterIsInstance<ProviderEvent.RequestConfigured>().single().effectiveOutputTokens)
        }
    }

    @Test
    fun `explicit output larger than context is clamped before model dispatch`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("ok"), LocalRuntimeEvent.Done))
        }
        val events = adapter(runtime).openSession(turns("hello"), localPlatform().copy(maxTokens = 8192))
            .streamRound(emptyList(), emptyList()).toList()
        val configured = events.filterIsInstance<ProviderEvent.RequestConfigured>().single()
        assertEquals(8192, configured.requestedOutputTokens)
        assertTrue(configured.effectiveOutputTokens!! in 1 until runtime.loadEngineCalls.single().maxTokens)
        assertEquals(configured.effectiveOutputTokens, runtime.createConversationCalls.single().maxOutputTokens)
        assertEquals(listOf("hello"), runtime.sendMessageCalls)
        assertEquals(ProviderEvent.Completed, events.last())
    }

    @Test
    fun `NPU context and reply budget respect the matching SOC variant`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("ok"), LocalRuntimeEvent.Done))
        }
        val adapter = adapter(
            runtime,
            catalog = FakeModelCatalogRepository(
                listOf(
                    CatalogEntry(
                        id = "gemma3-1b-it",
                        supportedAccelerators = listOf("gpu", "cpu", "npu"),
                        socToModelFiles = mapOf(
                            "SM8750" to SocVariant(modelFile = "npu.litertlm", contextSize = 1280)
                        )
                    )
                )
            ),
            deviceSocModel = "SM8750"
        )

        adapter.openSession(
            turns("hello"),
            localPlatform().copy(accelerator = LocalAccelerators.NPU, maxTokens = null)
        ).streamRound(emptyList(), emptyList()).toList()

        assertEquals(1280, runtime.loadEngineCalls.single().maxTokens)
        assertEquals(320, runtime.createConversationCalls.single().maxOutputTokens)
        assertEquals(LocalAccelerators.NPU, runtime.loadEngineCalls.single().accelerator)
    }

    @Test
    fun `high RAM device allows expanded 8192 context on GPU`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            deviceRamGb = 16L
            scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("ok"), LocalRuntimeEvent.Done))
        }
        val adapter = adapter(runtime)

        adapter.openSession(
            turns("hello"),
            localPlatform().copy(accelerator = LocalAccelerators.GPU, maxTokens = 512)
        ).streamRound(emptyList(), emptyList()).toList()

        assertEquals(8192, runtime.loadEngineCalls.single().maxTokens)
    }

    @Test
    fun `thermal state does not silently change requested context or sampling`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            deviceRamGb = 16L
            simulatedHardwareState = DeviceHardwareState(
                thermalState = DeviceThermalState.SEVERE,
                batteryPct = 50,
                isCharging = false
            )
            scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("ok"), LocalRuntimeEvent.Done))
        }
        val adapter = adapter(runtime)

        adapter.openSession(
            turns("hello"),
            localPlatform().copy(accelerator = LocalAccelerators.GPU, maxTokens = 512, topK = 40)
        ).streamRound(emptyList(), emptyList()).toList()

        // Production admission rejects unsafe work; the adapter preserves quality settings.
        assertEquals(8192, runtime.loadEngineCalls.single().maxTokens)
        assertEquals(40, runtime.createConversationCalls.single().sampler.topK)
    }

    @Test
    fun `thermal state does not silently discard history through a smaller budget`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            deviceRamGb = 16L
            simulatedHardwareState = DeviceHardwareState(
                thermalState = DeviceThermalState.SEVERE,
                batteryPct = 50,
                isCharging = false
            )
            scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("ok"), LocalRuntimeEvent.Done))
        }
        val adapter = adapter(runtime)
        // Admission and thermal policy must not silently shrink the requested history budget.
        val platform = localPlatform().copy(accelerator = LocalAccelerators.GPU, maxTokens = 512)

        val anchor = completedTurn("Anchor turn prompt setup", "Anchor reply")
        // Create 20 historical turns with 300 chars each (~6000 chars total, which exceeds 1024 tokens / ~4096 chars)
        val intermediateTurns = (1..20).map { i ->
            completedTurn("Intermediate user question turn $i ".repeat(10), "Intermediate answer $i with reply words filling context room 1234567890 1234567890")
        }
        val current = pendingTurn("Current user message")

        adapter.openSession(
            listOf(anchor) + intermediateTurns + current,
            platform
        ).streamRound(emptyList(), emptyList()).toList()

        val config = runtime.createConversationCalls.single()
        // Anchor must be preserved
        assertEquals("Anchor turn prompt setup", config.initialMessages[0].text)
        assertEquals("Anchor reply", config.initialMessages[1].text)
        // All history that fits the explicitly requested context remains available.
        assertEquals((intermediateTurns.size * 2) + 2, config.initialMessages.size)
    }

    @Test
    fun `high RAM device still respects NPU context clamp`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            deviceRamGb = 16L
            scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("ok"), LocalRuntimeEvent.Done))
        }
        val adapter = adapter(
            runtime,
            catalog = FakeModelCatalogRepository(
                listOf(
                    CatalogEntry(
                        id = "gemma3-1b-it",
                        supportedAccelerators = listOf("gpu", "cpu", "npu"),
                        socToModelFiles = mapOf(
                            "SM8750" to SocVariant(modelFile = "npu.litertlm", contextSize = 1280)
                        )
                    )
                )
            ),
            deviceSocModel = "SM8750"
        )

        adapter.openSession(
            turns("hello"),
            localPlatform().copy(accelerator = LocalAccelerators.NPU, maxTokens = 320)
        ).streamRound(emptyList(), emptyList()).toList()

        assertEquals(1280, runtime.loadEngineCalls.single().maxTokens)
    }

    @Test
    fun `context too small for required instructions fails before engine loading`() = runBlocking {
        val runtime = FakeLocalRuntime()
        val adapter = adapter(runtime, catalog = FakeModelCatalogRepository(listOf(CatalogEntry(id = "gemma3-1b-it", maxContextTokens = 256))))
        val events = adapter.openSession(turns("Current prompt"), localPlatform().copy(maxTokens = null))
            .streamRound(emptyList(), emptyList()).toList()

        assertTrue(events.filterIsInstance<ProviderEvent.Failed>().single().message.contains("context", ignoreCase = true))
        assertTrue(runtime.loadEngineCalls.isEmpty())
        assertTrue(runtime.createConversationCalls.isEmpty())
        assertTrue(runtime.sendMessageCalls.isEmpty())
        assertFalse(events.contains(ProviderEvent.Completed))
    }

    @Test
    fun `excessive turns beyond context budget are compacted preserving anchor Turn 0`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("ok"), LocalRuntimeEvent.Done))
        }
        val adapter = adapter(runtime, catalog = FakeModelCatalogRepository(listOf(CatalogEntry(id = "gemma3-1b-it", maxContextTokens = 512))))
        // Leave room for the required capability instructions and anchor, but not all history.
        val platform = localPlatform().copy(maxTokens = null)

        val anchor = completedTurn("Anchor prompt setup instructions", "Anchor reply confirmation")
        val middle1 = completedTurn("Intermediate step 1 with lots and lots of text that overflows", "Intermediate reply 1")
        val middle2 = completedTurn("Intermediate step 2 with lots and lots of text that overflows", "Intermediate reply 2")
        val recent = completedTurn("Recent step question", "Recent step reply")
        val current = pendingTurn("Current prompt")

        adapter.openSession(
            listOf(anchor, middle1, middle2, recent, current),
            platform
        ).streamRound(emptyList(), emptyList()).toList()

        val config = runtime.createConversationCalls.single()
        // Anchor (first user & model message) must be preserved
        assertEquals("Anchor prompt setup instructions", config.initialMessages[0].text)
        assertEquals("Anchor reply confirmation", config.initialMessages[1].text)
        // Preserve the anchor and retain only history that fits the complete request.
        // The compact path may retain recent turns that previously lost space to boilerplate.
        assertTrue(config.initialMessages.size in 2..6)
    }

    @Test
    fun `generation completion emits telemetry notice with live metrics`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(
                listOf(
                    LocalRuntimeEvent.TextDelta("Hello world"),
                    LocalRuntimeEvent.Metrics(
                        LocalInferenceMetrics(
                            timeToFirstTokenMs = 120L,
                            totalDurationMs = 500L,
                            totalChunks = 5,
                            totalCharacters = 44,
                            estimatedTokens = 11,
                            tokensPerSecond = 22.0
                        )
                    ),
                    LocalRuntimeEvent.Done
                )
            )
        }
        val adapter = adapter(runtime)

        val events = adapter.openSession(turns("hi"), localPlatform()).streamRound(emptyList(), emptyList()).toList()

        val notice = events.filterIsInstance<ProviderEvent.Notice>().singleOrNull { it.message.startsWith("Local:") }
        assertTrue(notice != null)
        assertTrue(notice!!.message.contains("Local: ~22.0 tok/s end-to-end · First callback 120ms · ~11 tokens"))
        assertTrue(events.last() is ProviderEvent.Completed)
    }

    @Test
    fun `telemetry notice appends throttling badge under severe thermal pressure`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            simulatedHardwareState = DeviceHardwareState(
                thermalState = DeviceThermalState.SEVERE,
                batteryPct = 40,
                isCharging = false
            )
            scriptedEvents = listOf(
                listOf(
                    LocalRuntimeEvent.TextDelta("Hello world"),
                    LocalRuntimeEvent.Metrics(
                        LocalInferenceMetrics(
                            timeToFirstTokenMs = 250L,
                            totalDurationMs = 1000L,
                            totalChunks = 4,
                            totalCharacters = 32,
                            estimatedTokens = 8,
                            tokensPerSecond = 8.0
                        )
                    ),
                    LocalRuntimeEvent.Done
                )
            )
        }
        val adapter = adapter(runtime)

        val events = adapter.openSession(turns("hi"), localPlatform()).streamRound(emptyList(), emptyList()).toList()

        val notice = events.filterIsInstance<ProviderEvent.Notice>().singleOrNull { it.message.startsWith("Local:") }
        assertTrue(notice != null)
        assertTrue(notice!!.message.contains("Local: ~8.0 tok/s end-to-end · First callback 250ms · ~8 tokens · ⚡ Throttled"))
    }

    @Test
    fun `cpu fallback failure retains the original GPU cause and secondary CPU failure`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            failLoadEngineIf = {
                IllegalStateException("Failed to create engine … CreateSharedMemoryManager unimplemented")
            }
        }
        val adapter = adapter(runtime)

        val events = adapter.openSession(turns("hello"), localPlatform()).streamRound(emptyList(), emptyList()).toList()

        val failed = events.filterIsInstance<ProviderEvent.Failed>().single()
        assertTrue(failed.message.startsWith(LiteRtLmAdapter.DEFAULT_ENGINE_LOAD_FAILED))
        assertTrue(failed.message.contains("GPU:"))
        assertTrue(failed.message.contains("CPU fallback:"))
        assertTrue(failed.message.contains("CreateSharedMemoryManager"))
        assertTrue(failed.message.indexOf("GPU:") < failed.message.indexOf("CPU fallback:"))
        val evidence = requireNotNull(failed.failureDetails)
        assertEquals(JsonPrimitive("PROVIDER_ADAPTER_STREAM_CATCH"), evidence["incident_capture_site"])
        assertEquals(JsonPrimitive("CAPTURE_BOUNDARY_ONLY"), evidence["incident_phase_provenance"])
        assertEquals(JsonPrimitive("LocalEngineLoadException"), evidence["exception_report_type"])
        assertTrue(evidence.containsKey("exception_fingerprint"))
        assertFalse(evidence.toString().contains("CreateSharedMemoryManager"))
        for (key in listOf("failed_stage", "dispatched", "http_status", "remote_acceptance", "retryable")) assertNull(evidence[key])
    }

    @Test
    fun `legacy GPU profile resolves downloaded edition with its own capabilities and context`() = runBlocking {
        val runtime = FakeLocalRuntime()
        val models = FakeLocalModelRepository(
            initialModels = listOf(installedModel("gemma3-1b-it", "gemma_SM8750.litertlm")),
            downloadedPaths = mapOf(
                "gemma3-1b-it" to "/models/gemma_SM8750.litertlm",
                "gemma3-1b-it-litert" to "/models/gemma-gpu.litertlm"
            )
        )
        val catalog = FakeModelCatalogRepository(
            listOf(
                CatalogEntry(id = "gemma3-1b-it", maxContextTokens = 1024, capabilities = CatalogCapabilities(vision = true)),
                CatalogEntry(id = "gemma3-1b-it-litert", maxContextTokens = 2048)
            )
        )
        val events = adapter(runtime, models, catalog).openSession(turns("hello"), localPlatform())
            .streamRound(emptyList(), emptyList()).toList()
        val spec = runtime.loadEngineCalls.single()
        assertEquals("/models/gemma-gpu.litertlm", spec.modelPath)
        assertEquals(2048, spec.maxTokens)
        assertFalse(spec.isVisionEnabled)
        assertTrue(events.last() is ProviderEvent.Completed)
    }

    @Test
    fun `legacy GPU profile still works after original NPU download is removed`() = runBlocking {
        val runtime = FakeLocalRuntime()
        val models = FakeLocalModelRepository(downloadedPaths = mapOf("gemma3-1b-it-litert" to "/models/gemma.litertlm"))
        val events = adapter(runtime, models).openSession(turns("hello"), localPlatform())
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals("/models/gemma.litertlm", runtime.loadEngineCalls.single().modelPath)
        assertTrue(events.last() is ProviderEvent.Completed)
    }

    @Test
    fun `known broken downloaded MiniCpm export fails before allocating native memory`() = runBlocking {
        val runtime = FakeLocalRuntime()
        val file = "MiniCPM5-1B-qualcomm-sm8750.litertlm"
        val model = "minicpm"
        val models = FakeLocalModelRepository(
            initialModels = listOf(installedModel(model, file)),
            downloadedPaths = mapOf(model to "/models/$file")
        )
        val catalog = FakeModelCatalogRepository(
            listOf(
                CatalogEntry(
                    id = model,
                    downloadUrl = "https://huggingface.co/Tdamre/MiniCPM5-1B-litert-lm/resolve/revision/$file",
                    supportedAccelerators = listOf("npu"),
                    socToModelFiles = mapOf("SM8750" to SocVariant(modelFile = file))
                )
            )
        )
        val events = adapter(runtime, models, catalog, deviceSocModel = "SM8750")
            .openSession(turns("hello"), localPlatform(model = model).copy(accelerator = "npu"))
            .streamRound(emptyList(), emptyList()).toList()
        assertTrue(events.filterIsInstance<ProviderEvent.Failed>().single().message.contains("QNN memory allocation"))
        assertTrue(runtime.loadEngineCalls.isEmpty())
    }

    @Test
    fun `NPU binding failure keeps its typed phase through the approved report`() = runBlocking {
        assertConnectionLoadReport(npu = true)
        assertConnectionLoadReport(npu = true, cancelledCause = true)
    }

    @Test
    fun `runtime managed engine binding failure keeps its typed phase through the approved report`() = runBlocking {
        assertConnectionLoadReport(npu = false)
    }

    private suspend fun assertConnectionLoadReport(npu: Boolean, cancelledCause: Boolean = false) {
        val original = if (cancelledCause) CancellationException("PRIVATE_NESTED_CANCELLATION") else IllegalStateException("PRIVATE_BINDING_CAUSE")
        val bindingFailure = dev.chungjungsoo.gptmobile.data.localruntime.LocalRuntimeConnectionException(original)
        val native = FakeLocalRuntime().apply {
            capabilities = LocalModelCapabilities(contextTokens = 4096, backends = setOf("gpu", "npu"), soc = "SM8750")
            failLoadEngineIf = { bindingFailure }
        }
        val runtime = object : LocalRuntime by native {
            override val handlesEngineFallback = true
        }
        val file = if (npu) "gemma_SM8750.litertlm" else "gemma.litertlm"
        val models = FakeLocalModelRepository(
            initialModels = listOf(installedModel("gemma3-1b-it", file)),
            downloadedPaths = mapOf("gemma3-1b-it" to "/models/$file")
        )
        val profile = localPlatform().copy(accelerator = if (npu) "npu" else "gpu")
        val runId = if (npu) "PRIVATE_NPU_RUN" else "PRIVATE_ENGINE_RUN"
        val invocationId = if (npu) "PRIVATE_NPU_INVOCATION" else "PRIVATE_ENGINE_INVOCATION"
        val source = adapter(runtime, models, deviceSocModel = "SM8750").openSession(turns("PRIVATE_PROMPT"), profile)
        val events = kotlinx.coroutines.withContext(dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext(emptySet(), runId, invocationId)) {
            dev.chungjungsoo.gptmobile.data.diagnostics.withProviderFailureReceipts(source, runId, profile, "primary")
                .streamRound(emptyList(), emptyList()).toList()
        }
        val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
        val evidence = requireNotNull(failure.failureDetails)
        assertEquals(invocationId, failure.invocationId)
        assertEquals(1, native.loadEngineCalls.size)
        assertTrue(native.createConversationCalls.isEmpty())
        assertTrue(native.sendMessageCalls.isEmpty())
        assertFalse(events.any { it == ProviderEvent.Completed })
        val expectedPhase = "connection_preflight".takeUnless { cancelledCause }
        assertEquals(expectedPhase?.let { JsonPrimitive(it) }, evidence["failed_stage"])
        val expectedType = if (npu) "LocalNpuPackageException" else "LocalEngineLoadException"
        assertEquals(JsonPrimitive(expectedType), evidence["exception_report_type"])
        assertTrue(evidence["cause_types"].toString().contains("LocalRuntimeConnectionException"))
        assertTrue(evidence["cause_types"].toString().contains(if (cancelledCause) "CancellationException" else "IllegalStateException"))
        val fields = dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportIncidentCapsule.fields(
            dev.chungjungsoo.gptmobile.data.diagnostics.ReportFeature.CHAT,
            "CHAT_FAILURE",
            "CHAT_FAILED",
            evidence
        )
        val context = dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportContext.fromFields("CHAT_FAILURE", fields, 1_000L)
        assertEquals(expectedPhase, context.stage)
        assertEquals(JsonPrimitive(expectedPhase ?: "unknown"), context.diagnostics?.values?.get("incident_phase"))
        // The coarse legacy category is not changed by manufacturing a dispatch verdict.
        assertEquals(JsonPrimitive("GENERATION"), context.diagnostics?.values?.get("provider_failure_stage"))
        assertNull(context.dispatched)
        assertNull(context.remoteAcceptance)
        assertNull(context.retryable)
        val report = dev.chungjungsoo.gptmobile.data.diagnostics.IssueReport(
            "11111111-1111-4111-8111-111111111111", "debug", "1.0", 1, "abcdef0", "14", 34, "Fixture",
            feature = "chat", errorCode = "CHAT_FAILED", context = context
        ).withCapturedException(fields)
        val payload = report.approvedPayload()
        val serialized = (dev.chungjungsoo.gptmobile.data.diagnostics.IssueReport.json.parseToJsonElement(payload) as JsonObject).getValue("context") as JsonObject
        val serializedValues = (serialized.getValue("diagnostics") as JsonObject).getValue("values") as JsonObject
        assertEquals(expectedPhase?.let { JsonPrimitive(it) }, serialized["stage"])
        assertEquals(JsonPrimitive(expectedPhase ?: "unknown"), serializedValues["incident_phase"])
        assertEquals(JsonPrimitive("GENERATION"), serializedValues["provider_failure_stage"])
        for (key in listOf("dispatched", "remoteAcceptance", "retryable")) assertFalse(serialized.containsKey(key))
        assertEquals(expectedType, report.errorType)
        assertTrue(report.frames.isNotEmpty())
        assertFalse(payload.contains("PRIVATE_"))
        for (key in listOf("dispatched", "remote_acceptance", "http_status", "retryable", "request_replay_allowed", "logical_continuation_allowed", "backend_attempts")) {
            assertNull(evidence[key])
            assertNull(context.diagnostics?.values?.get(key))
            assertFalse(serializedValues.containsKey(key))
        }
    }

    @Test
    fun `capacity rejection keeps operands and prior attempt history through approved reports`() = runBlocking {
        for (priorOutput in listOf<String?>(null, "", "Prior visible output")) {
            var rejectConversation = priorOutput == null
            var conversationAttempts = 0
            val native = FakeLocalRuntime().apply {
                scriptedEvents = listOf(
                    buildList {
                        priorOutput?.takeIf { it.isNotEmpty() }?.let { add(LocalRuntimeEvent.TextDelta(it)) }
                        add(LocalRuntimeEvent.Done)
                    }
                )
            }
            val runtime = object : LocalRuntime by native {
                override fun hasOpenConversation(): Boolean = !rejectConversation && native.hasOpenConversation()
                override suspend fun createConversation(config: dev.chungjungsoo.gptmobile.data.localruntime.LocalConversationConfig) {
                    conversationAttempts++
                    if (rejectConversation) throw observedCapacityRejection()
                    native.createConversation(config)
                }

                override fun <T> runExclusiveFlow(
                    onContended: suspend () -> Unit,
                    block: suspend LocalRuntime.() -> kotlinx.coroutines.flow.Flow<T>
                ): kotlinx.coroutines.flow.Flow<T> {
                    val observedRuntime = this
                    return native.runExclusiveFlow(onContended) { block(observedRuntime) }
                }
            }
            val profile = localPlatform()
            val session = adapter(runtime).openSession(turns("PRIVATE_REQUEST"), profile)
            val runId = "PRIVATE_CAPACITY_RUN_${priorOutput?.length ?: "none"}"
            val invocationId = "PRIVATE_CAPACITY_INVOCATION_${priorOutput?.length ?: "none"}"
            val reporting = dev.chungjungsoo.gptmobile.data.diagnostics.withProviderFailureReceipts(session, runId, profile, "primary")
            val failure = kotlinx.coroutines.withContext(dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext(emptySet(), runId, invocationId)) {
                if (priorOutput != null) {
                    val priorEvents = reporting.streamRound(emptyList(), emptyList()).toList()
                    assertEquals(1, native.sendMessageCalls.size)
                    assertEquals(priorOutput, priorEvents.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
                    rejectConversation = true
                }
                reporting.streamRound(emptyList(), emptyList()).toList().filterIsInstance<ProviderEvent.Failed>().single()
            }
            assertEquals(if (priorOutput == null) 1 else 2, conversationAttempts)
            assertEquals(if (priorOutput == null) 0 else 1, native.sendMessageCalls.size)
            assertEquals("CONTEXT_CAPACITY_EXCEEDED", failure.errorCode)
            val evidence = requireNotNull(failure.failureDetails)
            assertEquals(JsonPrimitive("RequestCapacityException"), evidence["exception_report_type"])
            assertEquals(JsonPrimitive("provider_admission"), evidence["failed_stage"])
            assertNull(evidence["partial_output_preserved"])
            if (priorOutput != null) {
                for (key in listOf("attempt_dispatch_state", "dispatch_state", "dispatched", "remote_acceptance")) assertNull(evidence[key])
            }
            val fields = dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportIncidentCapsule.fields(
                dev.chungjungsoo.gptmobile.data.diagnostics.ReportFeature.CHAT,
                "CHAT_FAILURE",
                "CHAT_FAILED",
                evidence
            )
            val context = dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportContext.fromFields("CHAT_FAILURE", fields, 1_000L)
            val values = requireNotNull(context.diagnostics).values
            assertEquals(JsonPrimitive(90), values["admission_prompt_tokens"])
            assertEquals(JsonPrimitive(10), values["admission_safety_tokens"])
            assertEquals(JsonPrimitive(64), values["admission_output_tokens"])
            assertEquals(JsonPrimitive(128), values["admission_capacity_tokens"])
            assertEquals(JsonPrimitive("UTF8_ESTIMATE"), values["admission_measurement"])
            assertEquals(JsonPrimitive("ADMISSION"), values["provider_failure_stage"])
            assertEquals(JsonPrimitive("provider_admission"), values["incident_phase"])
            assertEquals(if (priorOutput == null) false else null, context.dispatched)
            assertEquals(if (priorOutput == null) "NO" else null, context.remoteAcceptance)
            assertNull(values["partial_output_preserved"])
            val report = dev.chungjungsoo.gptmobile.data.diagnostics.IssueReport(
                "11111111-1111-4111-8111-111111111111", "debug", "1.0", 1, "abcdef0", "14", 34, "Fixture",
                feature = "chat", errorCode = "CHAT_FAILED", context = context
            ).withCapturedException(fields)
            assertEquals("RequestCapacityException", report.errorType)
            assertTrue(report.frames.isNotEmpty())
            val payload = report.approvedPayload()
            val serialized = (dev.chungjungsoo.gptmobile.data.diagnostics.IssueReport.json.parseToJsonElement(payload) as JsonObject).getValue("context") as JsonObject
            val serializedValues = (serialized.getValue("diagnostics") as JsonObject).getValue("values") as JsonObject
            assertEquals(JsonPrimitive("provider_admission"), serialized["stage"])
            for ((key, expected) in mapOf("admission_prompt_tokens" to 90, "admission_safety_tokens" to 10, "admission_output_tokens" to 64, "admission_capacity_tokens" to 128)) {
                assertEquals(JsonPrimitive(expected), serializedValues[key])
            }
            assertEquals(JsonPrimitive("UTF8_ESTIMATE"), serializedValues["admission_measurement"])
            assertEquals(JsonPrimitive("ADMISSION"), serializedValues["provider_failure_stage"])
            assertEquals(JsonPrimitive("CONTEXT_CAPACITY_EXCEEDED"), serializedValues["provider_failure_code"])
            assertEquals(JsonPrimitive("provider_admission"), serializedValues["incident_phase"])
            assertFalse(serializedValues.containsKey("partial_output_preserved"))
            if (priorOutput == null) {
                assertEquals(JsonPrimitive(false), serialized["dispatched"])
                assertEquals(JsonPrimitive("NO"), serialized["remoteAcceptance"])
            } else {
                assertFalse(serialized.containsKey("dispatched"))
                assertFalse(serialized.containsKey("remoteAcceptance"))
                for (key in listOf("attempt_dispatch_state", "dispatch_state", "dispatched", "remote_acceptance")) assertFalse(serializedValues.containsKey(key))
            }
            assertFalse(payload.contains("PRIVATE_"))
        }
    }

    /** The fixture runtime rejects a later conversation using the real typed admission guard. */
    private fun observedCapacityRejection(): dev.chungjungsoo.gptmobile.data.context.RequestCapacityException {
        val identity = dev.chungjungsoo.gptmobile.data.context.RuntimeFingerprint(
            "PRIVATE_PROFILE",
            "on-device",
            "local",
            "PRIVATE_MODEL",
            "PRIVATE_MODEL",
            "fixture",
            "fixture",
            "fixture"
        )
        val failure = runCatching {
            dev.chungjungsoo.gptmobile.data.context.RequestAdmission.prepare(
                "PRIVATE_CAPACITY_INPUT",
                "primary",
                dev.chungjungsoo.gptmobile.data.context.CapacitySnapshot(identity, 128, provenance = dev.chungjungsoo.gptmobile.data.context.CapacityProvenance.VERIFIED_ROUTE),
                dev.chungjungsoo.gptmobile.data.context.RequestMeasurement(90, 10, dev.chungjungsoo.gptmobile.data.context.TokenMeasurementKind.UTF8_ESTIMATE),
                64,
                "fixture-permission",
                requireKnownCapacity = true
            )
        }.exceptionOrNull()
        return failure as dev.chungjungsoo.gptmobile.data.context.RequestCapacityException
    }

    @Test
    fun `NPU package startup guidance is preserved without an incompatible CPU retry`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            failLoadEngineIf = { LocalNpuPackageException(IllegalStateException("native failure")) }
        }
        val events = adapter(runtime).openSession(turns("hello"), localPlatform())
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(1, runtime.loadEngineCalls.size)
        val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
        assertTrue(failure.message.contains("GPU / CPU edition"))
        val evidence = requireNotNull(failure.failureDetails)
        assertEquals(JsonPrimitive("PROVIDER_ADAPTER_STREAM_CATCH"), evidence["incident_capture_site"])
        assertEquals(JsonPrimitive("LocalNpuPackageException"), evidence["exception_report_type"])
        assertTrue(evidence.containsKey("exception_fingerprint"))
        assertFalse(evidence.toString().contains("native failure"))
        for (key in listOf("failed_stage", "dispatched", "http_status", "remote_acceptance", "retryable")) assertNull(evidence[key])
    }

    @Test
    fun `engine cancellation is rethrown without a captured failure`() = runBlocking {
        val cancelled = CancellationException("PRIVATE_ENGINE_CANCELLED")
        val runtime = FakeLocalRuntime().apply { failLoadEngineIf = { cancelled } }
        val observed = mutableListOf<ProviderEvent>()
        val failure = runCatching {
            adapter(runtime).openSession(turns("hello"), localPlatform())
                .streamRound(emptyList(), emptyList()).collect { observed += it }
        }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertTrue(generateSequence(failure) { it.cause }.any { it === cancelled })
        assertFalse(observed.any { it is ProviderEvent.Failed || it == ProviderEvent.Completed })
        assertEquals(1, runtime.loadEngineCalls.size)
    }

    @Test
    fun `failed generation closes its native session before returning`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(listOf(LocalRuntimeEvent.Error("context exhausted")))
        }
        val events = adapter(runtime).openSession(turns("hello"), localPlatform())
            .streamRound(emptyList(), emptyList()).toList()
        assertTrue(events.any { it is ProviderEvent.Failed })
        assertFalse(events.any { it is ProviderEvent.Completed })
        assertFalse(runtime.hasOpenConversation())
        assertEquals(1, runtime.closeConversationCalls)
    }

    @Test
    fun `three assist sessions close their own conversation and retain warm engine`() = runBlocking {
        val native = FakeLocalRuntime().apply { scriptedEvents = List(3) { listOf(LocalRuntimeEvent.TextDelta("[0]"), LocalRuntimeEvent.Done) } }
        val runtime = LocalEngineHolder(native) { 1000L }
        runtime.loadEngine(dev.chungjungsoo.gptmobile.data.localruntime.LocalEngineSpec("/models/gemma.litertlm", "gpu", 4096))
        val adapter = adapter(runtime)
        repeat(3) {
            val events = adapter.openSession(turns("select records"), localPlatform(), constraints = RequestConstraints(allowTools = false, requestRole = "assist")).streamRound(emptyList(), emptyList()).toList()
            assertTrue(events.last() is ProviderEvent.Completed)
            assertFalse(native.hasOpenConversation())
        }
        assertEquals(3, native.closeConversationCalls)
        assertEquals(1, native.loadEngineCalls.size)
    }

    @Test
    fun `assist without an admitted warm engine returns failure without loading`() = runBlocking {
        val native = FakeLocalRuntime()
        val events = adapter(LocalEngineHolder(native) { 1000L }).openSession(turns("select"), localPlatform(), constraints = RequestConstraints(allowTools = false, requestRole = "assist")).streamRound(emptyList(), emptyList()).toList()
        assertTrue(events.any { it is ProviderEvent.Failed })
        assertTrue(native.loadEngineCalls.isEmpty())
        assertTrue(native.sendMessageCalls.isEmpty())
    }

    @Test
    fun `assist shares the warm engine after interactive generation has stopped`() = runBlocking {
        val native = FakeLocalRuntime().apply { scriptedEvents = List(2) { listOf(LocalRuntimeEvent.TextDelta("answer"), LocalRuntimeEvent.Done) } }
        val adapter = adapter(LocalEngineHolder(native) { 1000L })
        adapter.openSession(turns("chat"), localPlatform()).streamRound(emptyList(), emptyList()).toList()
        val events = adapter.openSession(turns("assist"), localPlatform(), constraints = RequestConstraints(allowTools = false, requestRole = "assist")).streamRound(emptyList(), emptyList()).toList()
        assertFalse(events.any { it is ProviderEvent.Failed })
        assertEquals(1, native.loadEngineCalls.size)
        assertEquals(listOf("chat", "assist"), native.sendMessageCalls)
    }

    @Test
    fun `native counts survive output limit and missing speed through provider boundary`() = runBlocking {
        val metrics = LocalInferenceMetrics(segmentId = "segment", native = dev.chungjungsoo.gptmobile.data.localruntime.NativeInferenceMetrics(240, 37, 0.0, 0.0), finishReason = "length")
        val native = FakeLocalRuntime().apply {
            scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("partial"), LocalRuntimeEvent.Metrics(metrics), LocalRuntimeEvent.Metrics(metrics), LocalRuntimeEvent.Error("output limit")))
        }
        val events = adapter(native).openSession(turns("hello"), localPlatform()).streamRound(emptyList(), emptyList()).toList()
        val usage = events.filterIsInstance<ProviderEvent.Usage>().last()
        assertEquals(240, usage.inputTokens)
        assertEquals(37, usage.outputTokens)
        assertEquals("runtime_reported", usage.outputSource)
        assertEquals("length", usage.finishReason)
        assertTrue(events.any { it is ProviderEvent.Failed })
        assertFalse(events.any { it is ProviderEvent.Completed })
    }

    private fun installedModel(id: String, file: String) = LocalModel(
        catalogEntryId = id,
        commitHash = "revision",
        fileName = file,
        relativeDirectory = "$id/revision",
        totalBytes = 1_000_000
    )

    @Test
    fun `holding the fake mutex emits waiting notice before the run`() = runBlocking {
        val runtime = FakeLocalRuntime().apply {
            scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("ok"), LocalRuntimeEvent.Done))
        }
        runtime.generationMutex.lock()
        val adapter = adapter(runtime)
        val events = mutableListOf<ProviderEvent>()

        val job = launch {
            adapter.openSession(turns("hello"), localPlatform()).streamRound(emptyList(), emptyList()).collect {
                events += it
            }
        }
        withTimeout(5_000) {
            while (events.none { it is ProviderEvent.Notice && it.message == LiteRtLmAdapter.DEFAULT_WAITING_FOR_ENGINE }) {
                yield()
            }
        }

        runtime.generationMutex.unlock()
        job.join()

        assertEquals(
            listOf(
                ProviderEvent.PhaseChanged(LocalInferencePhase.QUEUED),
                ProviderEvent.Notice(LiteRtLmAdapter.DEFAULT_WAITING_FOR_ENGINE),
                ProviderEvent.PhaseChanged(LocalInferencePhase.INSPECTING),
                configuredLocalRequest(),
                ProviderEvent.TextDelta("ok", OutputLineage(OutputOrigin.MODEL_TEXT, reportedModelId = localPlatform().model)),
                ProviderEvent.Completed
            ),
            events
        )
    }

    @Test
    fun `cancelling a queued run does not cancel the active local response`() = runBlocking {
        val pause = CompletableDeferred<Unit>()
        val native = FakeLocalRuntime().apply {
            pauseAfterFirst = pause
            scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("active"), LocalRuntimeEvent.Done))
        }
        val adapter = adapter(LocalEngineHolder(native) { 1000L })
        val firstEvents = mutableListOf<ProviderEvent>()
        val queuedEvents = mutableListOf<ProviderEvent>()
        val active = launch {
            adapter.openSession(turns("first"), localPlatform()).streamRound(emptyList(), emptyList()).collect { firstEvents += it }
        }
        withTimeout(5000) { while (firstEvents.none { it is ProviderEvent.TextDelta }) yield() }
        val queued = launch {
            adapter.openSession(turns("second"), localPlatform(uid = "queued")).streamRound(emptyList(), emptyList()).collect { queuedEvents += it }
        }
        withTimeout(5000) { while (queuedEvents.none { it is ProviderEvent.Notice && it.message == LiteRtLmAdapter.DEFAULT_WAITING_FOR_ENGINE }) yield() }
        queued.cancelAndJoin()
        assertEquals(0, native.cancelActiveCalls)
        pause.complete(Unit)
        active.join()
        assertTrue(firstEvents.last() is ProviderEvent.Completed)
        assertEquals(listOf("first"), native.sendMessageCalls)
    }

    @Test
    fun `disabled runtime fallback is not bypassed by adapter CPU retry`() = runBlocking {
        val native = FakeLocalRuntime().apply {
            failLoadEngineIf = { dev.chungjungsoo.gptmobile.data.localruntime.LocalRuntimeFallbackDisabledException(IllegalStateException("QNN failed")) }
        }
        val events = adapter(native).openSession(turns("Use lookup"), localPlatform()).streamRound(emptyList(), emptyList()).toList()
        assertEquals(1, native.loadEngineCalls.size)
        assertTrue(events.filterIsInstance<ProviderEvent.Failed>().single().message.contains("fallback is disabled"))
    }

    private fun adapter(
        runtime: LocalRuntime,
        models: FakeLocalModelRepository = FakeLocalModelRepository(
            downloadedPaths = mapOf(
                "gemma3-1b-it" to "/models/gemma.litertlm",
                "gemma-3n-e2b-it" to "/models/gemma3n.litertlm"
            )
        ),
        catalog: ModelCatalogRepository = FakeModelCatalogRepository(),
        loadingModelNotice: String = "",
        deviceSocModel: String = "",
        loadImageBytes: suspend (ChatAttachment) -> ByteArray? = { attachment ->
            attachment.preparedFilePath.ifBlank { attachment.localFilePath }.toByteArray()
        }
    ) = LiteRtLmAdapter(
        localRuntime = runtime,
        localModelRepository = models,
        ignoredAttachmentsNotice = LiteRtLmAdapter.DEFAULT_IGNORED_ATTACHMENTS,
        modelNotDownloadedError = LiteRtLmAdapter.DEFAULT_MODEL_NOT_DOWNLOADED,
        tooManyImagesNotice = LiteRtLmAdapter.DEFAULT_TOO_MANY_IMAGES,
        loadingModelNotice = loadingModelNotice,
        modelCatalogRepository = catalog,
        deviceSocModel = deviceSocModel,
        loadImageBytes = loadImageBytes
    )

    private fun turns(text: String) = listOf(pendingTurn(text))

    private fun pendingTurn(text: String, attachments: List<ChatAttachment> = emptyList()) = ConversationTurn(
        userMessage = MessageV2(content = text, platformType = null, attachments = attachments),
        assistantMessage = null,
        isCurrentTurn = true
    )

    private fun completedTurn(
        user: String,
        assistant: String,
        attachments: List<ChatAttachment> = emptyList()
    ) = ConversationTurn(
        userMessage = MessageV2(content = user, platformType = null, attachments = attachments),
        assistantMessage = MessageV2(content = assistant, platformType = "local"),
        isCurrentTurn = false
    )

    private fun imageAttachment(
        path: String = "/tmp/photo.png",
        name: String = "photo.png"
    ) = ChatAttachment(
        localFilePath = path,
        preparedFilePath = path,
        displayName = name,
        mimeType = "image/png",
        sizeBytes = 12
    )

    private fun pdfAttachment() = ChatAttachment(
        localFilePath = "/tmp/doc.pdf",
        preparedFilePath = "/tmp/doc.pdf",
        displayName = "doc.pdf",
        mimeType = "application/pdf",
        sizeBytes = 100
    )

    private fun visionCatalog() = FakeModelCatalogRepository(
        listOf(CatalogEntry(id = "gemma-3n-e2b-it", capabilities = CatalogCapabilities(vision = true)))
    )

    private fun toolsCatalog() = FakeModelCatalogRepository(
        listOf(CatalogEntry(id = "gemma3-1b-it", capabilities = CatalogCapabilities(tools = true)))
    )

    private fun lookupTool(
        name: String = "lookup",
        execute: suspend (String, JsonObject) -> AgentToolResult = { callId, _ ->
            AgentToolResult(callId, ToolResultContent.Text("result-ok"), isError = false)
        }
    ): AgentTool = object : AgentTool {
        override val definition = AgentToolDefinition(
            name = name,
            description = "Look things up",
            inputSchema = buildJsonObject {
                put("type", "object")
                put(
                    "properties",
                    buildJsonObject {
                        put("query", buildJsonObject { put("type", "string") })
                    }
                )
            }
        )

        override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult = execute(callId, arguments)
    }

    @Test
    fun `Gemma tool-call markup executes only a registered tool on the QNN route`() = runBlocking {
        val native = FakeLocalRuntime().apply {
            capabilities = LocalModelCapabilities(backends = setOf("cpu", "npu"), tools = true, soc = "SM8750")
            scriptedEvents = listOf(
                listOf(LocalRuntimeEvent.TextDelta("<|tool_"), LocalRuntimeEvent.TextDelta("call>call:lookup{query:weather}"), LocalRuntimeEvent.Done),
                listOf(LocalRuntimeEvent.TextDelta("The tool returned clear weather."), LocalRuntimeEvent.Done)
            )
        }
        val runtime = object : LocalRuntime by native {
            override val state = kotlinx.coroutines.flow.MutableStateFlow(
                dev.chungjungsoo.gptmobile.data.localruntime.LocalRuntimeState(
                    backend = dev.chungjungsoo.gptmobile.data.model.LocalRuntimeBackend.QUALCOMM_QNN,
                    engineSpec = dev.chungjungsoo.gptmobile.data.localruntime.LocalEngineSpec("/models/gemma.litertlm", "npu", 4096)
                )
            )
        }
        var invoked = false
        val events = adapter(runtime, deviceSocModel = "SM8750").openSession(
            turns("Use lookup to check the weather"),
            localPlatform().copy(accelerator = "npu"),
            listOf(
                lookupTool { callId, arguments ->
                    invoked = true
                    assertEquals("weather", arguments["query"]?.toString()?.trim('"'))
                    AgentToolResult(callId, ToolResultContent.Text("clear weather"), isError = false)
                }
            )
        ).streamRound(emptyList(), emptyList()).toList()

        assertTrue(invoked)
        assertEquals("npu", native.loadEngineCalls.single().accelerator)
        assertEquals("lookup", events.filterIsInstance<ProviderEvent.ToolCall>().single().name)
        assertFalse(events.filterIsInstance<ProviderEvent.TextDelta>().any { "<|tool_call>" in it.text })
        assertEquals("The tool returned clear weather.", events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        val route = events.filterIsInstance<ProviderEvent.RequestConfigured>().last()
        assertEquals("LITERT_LM", route.configuredProfileType)
        assertEquals("QUALCOMM_QNN", route.actualRuntime)
        assertEquals("npu", route.actualAccelerator)
        assertTrue(events.last() is ProviderEvent.Completed)
    }

    private fun configuredLocalRequest(
        images: Int = 0,
        effectiveOutputTokens: Int = 1024
    ) = ProviderEvent.RequestConfigured(
        configuredProfileOutputTokens = 1024,
        requestedOutputTokens = 1024,
        effectiveOutputTokens = effectiveOutputTokens,
        configuredProfileType = ClientType.LITERT_LM.name,
        actualAccelerator = LocalAccelerators.GPU,
        artifactRuntime = "LITERT_MODEL",
        reasoningEffort = "disabled",
        inputImageCount = images,
        inputModalities = if (images > 0) setOf("text", "image") else setOf("text"),
        languageBackend = LocalAccelerators.GPU,
        visionBackend = LocalAccelerators.GPU.takeIf { images > 0 },
        finalResponseFormat = "unconstrained",
        toolExecutionMode = ToolExecutionMode.NONE
    )

    private fun visionPlatform() = localPlatform(model = "gemma-3n-e2b-it")

    private fun assertImageBytes(expected: List<ByteArray>, actual: List<ByteArray>) {
        assertEquals(expected.size, actual.size)
        expected.zip(actual).forEach { (expectedBytes, actualBytes) ->
            assertTrue(expectedBytes.contentEquals(actualBytes))
        }
    }

    private fun localPlatform(
        uid: String = "local",
        model: String = "gemma3-1b-it"
    ) = PlatformV2(
        uid = uid,
        name = "Local",
        compatibleType = ClientType.LITERT_LM,
        apiUrl = "",
        model = model,
        temperature = 0.8f,
        topP = 0.9f,
        topK = 32,
        // Keep the ordinary fixture within the 4096-token model's reply reserve;
        // tests above exercise unset, excessive and request-constrained budgets.
        maxTokens = 1024,
        accelerator = "gpu",
        systemPrompt = "Be concise"
    )

    @Test fun structuredRequestsDisableThinkingAndSpeculationBeforeLoadingWithoutAddingPrefixes() = runBlocking {
        val raw = "{\"answer\":\"ready\"}"
        val native = FakeLocalRuntime().apply { scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta(raw), LocalRuntimeEvent.Done)) }
        val schema = "{\"type\":\"object\",\"required\":[\"answer\"]}"
        val events = adapter(native).openSession(
            turns("Return the answer as JSON"),
            localPlatform().copy(reasoning = true),
            constraints = RequestConstraints(finalResponseSchemaJson = schema, requestRole = "benchmark")
        )
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(false, native.loadEngineCalls.single().speculativeDecoding)
        assertEquals(false, native.createConversationCalls.single().thinkingEnabled)
        assertEquals(false, native.createConversationCalls.single().speculativeDecoding)
        assertEquals(raw, events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
        assertTrue(events.any { it is ProviderEvent.Completed })
        assertFalse(events.any { it is ProviderEvent.Failed })
    }

    @Test fun duplicatedJsonIsRetainedAsFailureWithoutAnAutomaticBenchmarkRetry() = runBlocking {
        val raw = "{\"{\"answer\":\"ready\"}"
        val native = FakeLocalRuntime().apply { scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta(raw), LocalRuntimeEvent.Done)) }
        val events = adapter(native).openSession(
            turns("Return JSON"),
            localPlatform(),
            constraints = RequestConstraints(finalResponseSchemaJson = "{\"type\":\"object\"}", requestRole = "benchmark")
        )
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(raw, events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
        assertEquals(1, native.sendMessageCalls.size)
        assertTrue(events.filterIsInstance<ProviderEvent.Failed>().single().message.contains("STRUCTURED_OUTPUT_MALFORMED"))
        assertFalse(events.any { it is ProviderEvent.Completed })
    }

    @Test fun promptJsonUsesBudgetedSchemaAndRejectsChangedLoadedCompatibilityBeforeGeneration() = runBlocking {
        val mode = dev.chungjungsoo.gptmobile.data.localruntime.LocalStructuredOutputMode.PROMPT_JSON_VERIFIED_V1
        val native = FakeLocalRuntime().apply { scriptedEvents = listOf(listOf(LocalRuntimeEvent.TextDelta("{\"answer\":\"ready\"}"), LocalRuntimeEvent.Done)) }
        val schema = "{\"type\":\"object\",\"required\":[\"answer\"]}"
        val adapter = adapter(native)
        val constraints = RequestConstraints(
            finalResponseSchemaJson = schema,
            requestRole = "benchmark",
            structuredOutputMode = mode,
            structuredOutputCompatibilityKey = "verified-loaded-key",
            structuredOutputCompatibilityResolver = { "verified-loaded-key" }
        )
        val completed = adapter.openSession(turns("Return JSON"), localPlatform(), constraints = constraints).streamRound(emptyList(), emptyList()).toList()
        assertTrue(completed.any { it is ProviderEvent.Completed })
        assertTrue(native.createConversationCalls.single().systemPrompt.orEmpty().contains(schema))
        assertEquals("verified-loaded-key", native.createConversationCalls.single().structuredOutputCompatibilityKey)
        val changed = adapter.openSession(turns("Return JSON again"), localPlatform(), constraints = constraints.copy(structuredOutputCompatibilityResolver = { "changed-loaded-key" }))
            .streamRound(emptyList(), emptyList()).toList()
        assertTrue(changed.filterIsInstance<ProviderEvent.Failed>().single().message.contains("STRUCTURED_OUTPUT_COMPATIBILITY_CHANGED"))
        assertEquals(1, native.sendMessageCalls.size)
    }
}
