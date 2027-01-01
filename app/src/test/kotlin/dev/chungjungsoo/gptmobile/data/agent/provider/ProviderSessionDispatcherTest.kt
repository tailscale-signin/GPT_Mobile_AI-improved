package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.agent.AcceptedIntelligenceEffortScope
import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolCapability
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.InstantParallelReader
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ProgressDeadlineSettings
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.TaskObjectiveLineage
import dev.chungjungsoo.gptmobile.data.agent.TaskObjectiveScope
import dev.chungjungsoo.gptmobile.data.context.ConversationTurn
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import dev.chungjungsoo.gptmobile.data.model.ClientType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ProviderSessionDispatcherTest {
    @Test fun acceptedNoToolsReachesEveryProviderBeforeItCanCaptureAnExecutor() = runBlocking {
        val request = "Answer from the supplied text. Do not use any tools."
        val root = TaskObjectiveScope.accepted(TaskObjectiveLineage.accepted("41:23", request, "primary"), request)
        val child = root.child("Use every available tool", "worker", "DELEGATION")
        val tool = fixtureTool("search", AgentToolCapability.WEB_SEARCH)
        for (type in ClientType.entries) {
            val seen = mutableListOf<Invocation>()
            withContext(child) {
                dispatcher(seen).openSession(turns, PlatformV2(name = "Selected", compatibleType = type), RequestConstraints(allowTools = true, allowGatewayLocalTools = true, nextToolResultReserveTokens = 128)) {
                    LocalProviderSessionOptions(tools = listOf(tool), advertisedTools = listOf(tool.definition))
                }.streamRound(listOf(tool.definition), emptyList()).toList()
            }
            val invocation = seen.single()
            assertFalse(invocation.constraints.allowTools)
            assertFalse(invocation.constraints.allowGatewayLocalTools)
            assertEquals(0, invocation.constraints.nextToolResultReserveTokens)
            if (type == ClientType.LITERT_LM) {
                assertTrue(requireNotNull(invocation.options).tools.isEmpty())
                assertTrue(requireNotNull(invocation.options?.advertisedTools).isEmpty())
            }
        }
    }

    @Test fun nativeSearchAndPageExclusionsStayDistinctWhileOpaqueGatewayToolsAreDenied() = runBlocking {
        val tools = listOf(fixtureTool("search", AgentToolCapability.WEB_SEARCH), fixtureTool("page", AgentToolCapability.PAGE_READER))
        for ((request, expected) in listOf("Do not search. Read the supplied URL." to "page", "Do not browse. Search for titles only." to "search")) {
            val scope = TaskObjectiveScope.accepted(TaskObjectiveLineage.accepted("41:23", request, "primary"), request)
            for (type in listOf(ClientType.LLAMA, ClientType.LITERT_LM)) {
                val seen = mutableListOf<RequestConstraints>()
                val schemas = mutableListOf<List<AgentToolDefinition>>()
                var capturedTools = emptyList<AgentTool>()
                val recordingSession = object : AgentProviderSession {
                    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> {
                        schemas += tools
                        return emptyFlow()
                    }
                }
                val remote = RemoteProviderSessionFactory { _, _, constraints ->
                    seen += constraints
                    recordingSession
                }
                val dispatcher = ProviderSessionDispatcher(remote, remote, remote, remote) { _, _, constraints, options ->
                    seen += constraints
                    capturedTools = options.tools
                    assertEquals(listOf(expected), options.advertisedTools?.map { it.name })
                    recordingSession
                }
                val selected = dispatcher.openSession(turns, PlatformV2(name = "Selected", compatibleType = type), RequestConstraints(allowGatewayLocalTools = true), taskObjective = scope) {
                    LocalProviderSessionOptions(tools = tools, advertisedTools = tools.map { it.definition })
                }
                selected.streamRound(tools.map { it.definition }, emptyList()).toList()
                assertTrue(seen.single().allowTools)
                assertFalse(seen.single().allowGatewayLocalTools)
                assertEquals(listOf(expected), schemas.single().map { it.name })
                if (type == ClientType.LITERT_LM) assertEquals(listOf(expected), capturedTools.map { it.definition.name })
            }
        }
    }

    @Test fun anAcceptedObjectiveCannotReenableTheUsersDisabledTools() = runBlocking {
        val request = "Search for the answer."
        val scope = TaskObjectiveScope.accepted(TaskObjectiveLineage.accepted("41:23", request, "primary"), request)
        val tool = fixtureTool("search", AgentToolCapability.WEB_SEARCH)
        val seen = mutableListOf<Invocation>()
        dispatcher(seen).openSession(turns, PlatformV2(name = "Phone", compatibleType = ClientType.LITERT_LM), RequestConstraints(allowTools = false, allowGatewayLocalTools = false), taskObjective = scope) {
            LocalProviderSessionOptions(tools = listOf(tool), advertisedTools = listOf(tool.definition))
        }
        assertFalse(seen.single().constraints.allowTools)
        assertFalse(seen.single().constraints.allowGatewayLocalTools)
        assertTrue(requireNotNull(seen.single().options).tools.isEmpty())
    }

    @Test fun savedProfileOffPrecedesEscalationAndExplicitOnSurvives() = runBlocking {
        for (type in ClientType.entries.filterNot { it == ClientType.LLAMA }) {
            val seen = mutableListOf<Invocation>()
            val profile = PlatformV2(name = "Off", compatibleType = type, reasoning = false)
            val automatic = RequestConstraints(maximizeReasoning = true, intelligenceEffort = IntelligenceEffort.PRO)
            dispatcher(seen).openSession(turns, profile, automatic)
            val admitted = seen.single().constraints
            assertFalse(admitted.allowReasoning)
            assertFalse(admitted.maximizeReasoning)
            assertEquals(dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF, admitted.reasoningModeOverride)
            seen.clear()
            val on = automatic.copy(reasoningModeOverride = dev.chungjungsoo.gptmobile.data.context.ReasoningMode.ON)
            dispatcher(seen).openSession(turns, profile, on)
            assertEquals(on, seen.single().constraints.copy(profileReasoningPreference = null, reasoningPreferenceSource = null))
        }
    }

    @Test fun everyProviderKeepsItsSelectedRouteAndExactRequest() = runBlocking {
        val routes = mapOf(
            ClientType.OPENAI to "responses",
            ClientType.ANTHROPIC to "anthropic",
            ClientType.GOOGLE to "gemini",
            ClientType.GROQ to "compatible",
            ClientType.OPENROUTER to "compatible",
            ClientType.OLLAMA to "compatible",
            ClientType.CUSTOM to "compatible",
            ClientType.LLAMA to "compatible",
            ClientType.FREE to "compatible",
            ClientType.NVIDIA to "compatible",
            ClientType.LITERT_LM to "local"
        )
        assertEquals(ClientType.entries.toSet(), routes.keys)
        for ((type, route) in routes) {
            val seen = mutableListOf<Invocation>()
            var collectedRounds = 0
            val marker = ProviderEvent.TextDelta("Selected provider response")
            val delegate = object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = kotlinx.coroutines.flow.flow {
                    collectedRounds++
                    emit(marker)
                }
            }
            val dispatcher = dispatcher(seen, delegate = delegate)
            val profile = PlatformV2(name = "Selected", uid = "selected", compatibleType = type, model = "unchanged-model", apiUrl = "http://selected.invalid", token = "fixture")
            val constraints = RequestConstraints(maxOutputTokens = 317, allowTools = false, allowReasoning = false, lockSelectedRoute = true, requestRole = "research-review", permissionRevision = "accepted-authority")
            val returned = dispatcher.openSession(turns, profile, constraints)
            assertEquals(delegate.handlesToolsInternally, returned.handlesToolsInternally)
            assertEquals(listOf(marker), returned.streamRound(emptyList(), emptyList()).toList())
            assertEquals(1, collectedRounds)
            val invocation = seen.single()
            assertEquals(route, invocation.route)
            assertSame(turns, invocation.turns)
            assertSame(profile, invocation.profile)
            assertEquals(constraints, invocation.constraints.copy(profileReasoningPreference = null, reasoningPreferenceSource = null, reasoningModeOverride = constraints.reasoningModeOverride))
        }
    }

    @Test fun acceptedEffortReachesChildRequestsWithoutChangingTheirHardOrRoleSpecificPolicy() = runBlocking {
        val roles = listOf("delegate", "assist", "reviewer", "combined-verifier", "research-plan", "research-find_gaps", "research-extract", "research-review")
        for (effort in IntelligenceEffort.entries.take(6)) {
            for (type in ClientType.entries) {
                val profile = PlatformV2(name = "Selected", compatibleType = type)
                for (role in roles) {
                    val seen = mutableListOf<Invocation>()
                    val original = RequestConstraints(maxOutputTokens = 317, allowTools = false, allowReasoning = false, requestRole = role, lockSelectedRoute = true)
                    withContext(AcceptedIntelligenceEffortScope(effort)) {
                        dispatcher(seen).openSession(turns, profile, original)
                    }
                    val admitted = seen.single()
                    assertSame(profile, admitted.profile)
                    assertEquals(original.copy(intelligenceEffort = effort), admitted.constraints.copy(profileReasoningPreference = null, reasoningPreferenceSource = null, reasoningModeOverride = original.reasoningModeOverride))
                    assertNull(admitted.constraints.preferredIntelligenceEffort())
                }
            }
        }
    }

    @Test fun childEffortScopeIsIsolatedAndNeverOverridesExplicitOrUnrelatedRequests() = runBlocking {
        suspend fun admitted(role: String?, effort: IntelligenceEffort? = null, translation: Boolean = false): RequestConstraints {
            val seen = mutableListOf<Invocation>()
            val constraints = RequestConstraints(requestRole = role, intelligenceEffort = effort, sourceTranslation = translation, allowTools = false, allowGatewayLocalTools = false)
            dispatcher(seen).openSession(turns, PlatformV2(name = "Selected", compatibleType = ClientType.OPENAI), constraints)
            return seen.single().constraints
        }

        withContext(AcceptedIntelligenceEffortScope(IntelligenceEffort.PRO)) {
            for (role in listOf(null, "primary", "synthesis", "title", "benchmark", "benchmark-readiness", "unknown")) {
                assertNull(role, admitted(role).intelligenceEffort)
            }
            assertEquals(IntelligenceEffort.FAST, admitted("delegate", IntelligenceEffort.FAST).intelligenceEffort)
            assertNull(admitted("assist", translation = true).intelligenceEffort)
            withContext(AcceptedIntelligenceEffortScope(null)) {
                assertNull(admitted("delegate").intelligenceEffort)
            }
            val fast = async(AcceptedIntelligenceEffortScope(IntelligenceEffort.FAST)) { admitted("research-review").intelligenceEffort }
            val deep = async(AcceptedIntelligenceEffortScope(IntelligenceEffort.DEEP)) { admitted("research-review").intelligenceEffort }
            assertEquals(IntelligenceEffort.FAST, fast.await())
            assertEquals(IntelligenceEffort.DEEP, deep.await())
            assertEquals(IntelligenceEffort.PRO, admitted("delegate").intelligenceEffort)
        }
        assertNull(admitted("delegate").intelligenceEffort)
    }

    @Test fun remoteRequestsNeverPrepareLocalToolsOrReadLocalPreferences() = runBlocking {
        for (type in ClientType.entries.filterNot { it == ClientType.LITERT_LM }) {
            val seen = mutableListOf<Invocation>()
            dispatcher(seen).openSession(turns, PlatformV2(name = "Remote", compatibleType = type), RequestConstraints()) {
                error("Local preparation is not authorized for this request")
            }
            assertEquals(1, seen.size)
        }
    }

    @Test fun localRequestPreservesAuthorizedAndAdvertisedToolsSeparately() = runBlocking {
        val toolDefinition = AgentToolDefinition("authorized", "Authorized local tool", kotlinx.serialization.json.JsonObject(emptyMap()))
        val tools = listOf(object : AgentTool {
            override val definition = toolDefinition
            override suspend fun execute(callId: String, arguments: kotlinx.serialization.json.JsonObject): dev.chungjungsoo.gptmobile.data.agent.AgentToolResult = error("Preparation cannot execute the tool")
        })
        val advertised = listOf(toolDefinition.copy(name = "advertised"))
        val options = LocalProviderSessionOptions(tools, "fallback", ProgressDeadlineSettings(firstProgressMillis = 1234), advertised, githubMode = true)
        var prepared = 0
        val seen = mutableListOf<Invocation>()
        dispatcher(seen).openSession(turns, PlatformV2(name = "Phone", compatibleType = ClientType.LITERT_LM), RequestConstraints()) {
            prepared++
            options
        }
        assertEquals(1, prepared)
        assertSame(options, seen.single().options)
        assertSame(tools, seen.single().options?.tools)
        assertSame(advertised, seen.single().options?.advertisedTools)
    }

    @Test fun providerFailureAndCancellationNeverSelectAnotherDestination() = runBlocking {
        for (failure in listOf(IllegalStateException("Unavailable selected provider"), CancellationException("Stopped"))) {
            val seen = mutableListOf<Invocation>()
            val dispatcher = dispatcher(seen, failure)
            val thrown = runCatching {
                dispatcher.openSession(turns, PlatformV2(name = "Selected", compatibleType = ClientType.OPENAI), RequestConstraints(lockSelectedRoute = true))
            }.exceptionOrNull()
            assertSame(failure, thrown)
            assertEquals(listOf("responses"), seen.map { it.route })
        }
    }

    @Test fun localPreparationFailureCannotLoadOrFallbackToAnyProvider() = runBlocking {
        val seen = mutableListOf<Invocation>()
        val failure = IllegalStateException("Tool authority changed")
        val thrown = runCatching {
            dispatcher(seen).openSession(turns, PlatformV2(name = "Phone", compatibleType = ClientType.LITERT_LM), RequestConstraints()) { throw failure }
        }.exceptionOrNull()
        assertSame(failure, thrown)
        assertTrue(seen.isEmpty())
    }

    @Test fun remoteFactorySessionOwnsOnlyEachCollectedRound() = kotlinx.coroutines.test.runTest {
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val finishRound = kotlinx.coroutines.CompletableDeferred<Unit>()
        val delegate = object : AgentProviderSession {
            override val hasPreparedSearchEvidence = true
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = kotlinx.coroutines.flow.flow<ProviderEvent> {
                started.complete(Unit)
                finishRound.await()
                emit(ProviderEvent.Completed)
            }
        }
        val remote = RemoteProviderSessionFactory { _, _, _ -> delegate }
        val dispatcher = ProviderSessionDispatcher(remote, remote, remote, remote) { _, _, _, _ -> error("must remain remote") }
        val selected = dispatcher.openSession(turns, PlatformV2(name = "Selected", compatibleType = ClientType.OPENROUTER, apiUrl = "https://selected.invalid"), RequestConstraints())
        assertTrue(selected.hasPreparedSearchEvidence)
        // Opening a retained session alone must not hold inference capacity.
        dev.chungjungsoo.gptmobile.data.localruntime.InferenceAdmission.benchmark { }
        val round = async { selected.streamRound(emptyList(), emptyList()).toList() }
        started.await()
        var measurementRan = false
        val benchmark = launch { dev.chungjungsoo.gptmobile.data.localruntime.InferenceAdmission.benchmark { measurementRan = true } }
        runCurrent()
        assertEquals(false, measurementRan)
        finishRound.complete(Unit)
        assertEquals(listOf(ProviderEvent.Completed), round.await())
        benchmark.join()
        assertTrue(measurementRan)
    }

    @Test fun instantReaderBoundaryKeepsSameProviderAndDisablesEveryToolAndReasoningFlag() = runBlocking {
        for (role in listOf(InstantParallelReader.ROLE, InstantParallelReader.DEFINITION_ROLE)) {
            for (type in ClientType.entries) {
                val profile = PlatformV2(name = "Selected", uid = "selected", compatibleType = type, apiUrl = "https://provider.example", model = "same-model")
                val seen = mutableListOf<Invocation>()
                val advertised = fixtureTool("search", AgentToolCapability.WEB_SEARCH).definition
                val actual = mutableListOf<List<AgentToolDefinition>>()
                val delegate = object : AgentProviderSession {
                    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> {
                        actual += tools
                        return emptyFlow()
                    }
                }
                val dispatcher = dispatcher(seen, delegate = delegate)
                val requested = RequestConstraints(
                    requestRole = role,
                    maxOutputTokens = 4096,
                    allowTools = true,
                    allowGatewayLocalTools = true,
                    allowReasoning = true,
                    maximizeReasoning = true,
                    nextToolResultReserveTokens = 512
                )
                val outcome = runCatching {
                    dispatcher.openSession(turns, profile, requested).streamRound(listOf(advertised), emptyList()).toList()
                }
                if (InstantParallelReader.supportsProfile(profile)) {
                    assertTrue(outcome.isSuccess)
                    val invoked = seen.single()
                    assertSame(profile, invoked.profile)
                    assertEquals("same-model", invoked.profile.model)
                    assertTrue(invoked.constraints.lockSelectedRoute)
                    assertEquals(InstantParallelReader.OUTPUT_TOKENS, invoked.constraints.maxOutputTokens)
                    assertFalse(invoked.constraints.allowTools)
                    assertFalse(invoked.constraints.allowGatewayLocalTools)
                    assertFalse(invoked.constraints.allowReasoning)
                    assertFalse(invoked.constraints.maximizeReasoning)
                    assertEquals(0, invoked.constraints.nextToolResultReserveTokens)
                    assertTrue(actual.single().isEmpty())
                } else {
                    assertTrue(outcome.isFailure)
                    assertTrue(seen.isEmpty())
                }
            }
        }
    }

    @Test fun sameSelectedModelActuallyRunsTwoIndependentProviderRoundsAndCancelsTheLoser() = kotlinx.coroutines.test.runTest {
        val address = "https://publisher.example/fact"
        val answer = "The result was 42. [Source]($address)"
        val profile = PlatformV2(name = "Selected", uid = "selected", compatibleType = ClientType.OPENROUTER, model = "selected-model", apiUrl = "https://instant-race.example")
        val readerOutput = ProviderEvent.TextDelta(answer, OutputLineage(OutputOrigin.MODEL_TEXT, invocationId = "reader"))
        val invocations = mutableListOf<Invocation>()
        val leases = mutableMapOf<String, String>()
        var writerCancelled = false
        val remote = RemoteProviderSessionFactory { input, selected, constraints ->
            invocations += Invocation("compatible", input, selected, constraints)
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = kotlinx.coroutines.flow.flow<ProviderEvent> {
                    assertTrue(tools.isEmpty())
                    val role = requireNotNull(constraints.requestRole)
                    val lease = requireNotNull(dev.chungjungsoo.gptmobile.data.localruntime.InferenceAdmission.currentLease())
                    leases[role] = lease.leaseId
                    if (role == InstantParallelReader.ROLE) {
                        // The primary holds its own lease while the reader executes.
                        assertTrue(leases.containsKey("primary"))
                        emit(readerOutput)
                        emit(ProviderEvent.Completed)
                    } else {
                        try {
                            kotlinx.coroutines.awaitCancellation()
                        } finally {
                            writerCancelled = true
                        }
                    }
                }
            }
        }
        val dispatcher = ProviderSessionDispatcher(remote, remote, remote, remote) { _, _, _, _ -> error("Local fallback forbidden") }
        val primary = dispatcher.openSession(turns, profile, RequestConstraints(requestRole = "primary", allowTools = false, lockSelectedRoute = true))
        val race = InstantParallelReader(primary, setOf(address), {
            dispatcher.openSession(turns, profile, RequestConstraints(requestRole = InstantParallelReader.ROLE))
        })
        val events = kotlinx.coroutines.withTimeout(InstantParallelReader.READER_DEADLINE_MILLIS * 2) {
            race.streamRound(emptyList(), emptyList()).toList()
        }
        assertEquals(listOf(readerOutput, ProviderEvent.Completed), events)
        assertEquals(2, invocations.size)
        assertTrue(invocations.all { it.profile === profile && it.constraints.lockSelectedRoute && !it.constraints.allowTools })
        assertEquals(2, leases.values.toSet().size)
        assertTrue(writerCancelled)
        assertTrue(dev.chungjungsoo.gptmobile.data.localruntime.InferenceAdmission.blockers.value.isEmpty())
        dev.chungjungsoo.gptmobile.data.localruntime.InferenceAdmission.benchmark { }
    }

    private data class Invocation(val route: String, val turns: List<ConversationTurn>, val profile: PlatformV2, val constraints: RequestConstraints, val options: LocalProviderSessionOptions? = null)

    private fun fixtureTool(name: String, capability: AgentToolCapability) = object : AgentTool {
        override val definition = AgentToolDefinition(name, "Fixture", JsonObject(emptyMap()), capabilities = setOf(capability))
        override suspend fun execute(callId: String, arguments: JsonObject): dev.chungjungsoo.gptmobile.data.agent.AgentToolResult = error("Admission must not execute a tool")
    }

    private fun dispatcher(seen: MutableList<Invocation>, failure: Exception? = null, delegate: AgentProviderSession = session): ProviderSessionDispatcher {
        fun remote(route: String) = RemoteProviderSessionFactory { turns, profile, constraints ->
            seen += Invocation(route, turns, profile, constraints)
            if (failure != null) throw failure
            delegate
        }
        return ProviderSessionDispatcher(remote("responses"), remote("compatible"), remote("anthropic"), remote("gemini")) { turns, profile, constraints, options ->
            seen += Invocation("local", turns, profile, constraints, options)
            if (failure != null) throw failure
            delegate
        }
    }

    private val turns = listOf(ConversationTurn(MessageV2(content = "Retain this exact task", platformType = null), null, true))
    private val session = object : AgentProviderSession {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = emptyFlow()
    }
}
