package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.github.GatewayConversationRepository
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringBinding
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringJob
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringRepository
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringRequest
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringRequestRejected
import dev.chungjungsoo.gptmobile.data.github.GitHubChatProfileOverride
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import dev.chungjungsoo.gptmobile.data.github.GitHubWorkflowPreset
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.queue.GatewayQueuedSelection
import dev.chungjungsoo.gptmobile.data.repository.ChatRepository
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class GatewayChatSubmissionTest {
    private val engineering = mockk<GatewayEngineeringRepository>()
    private val conversations = mockk<GatewayConversationRepository>()
    private val settings = mockk<SettingRepository>()
    private val chats = mockk<ChatRepository>()
    private val workspace = mockk<GatewayWorkspacePreflight>()
    private val service = GatewayChatSubmission(engineering, conversations, settings, chats, workspace)
    private val context = GitHubConversationContext("github", "owner", "repo", "fix/selected", "a".repeat(40), "profile")
    private val request = AgentRunRequest(
        "stable-command",
        4,
        MessageV2(id = 9, chatId = 4, content = "", platformType = "profile", linkedMessageId = 8),
        PlatformV2(uid = "profile", name = "Selected profile", enabled = true, compatibleType = ClientType.LLAMA, apiUrl = "http://192.168.1.4:8090/v1", model = "chat-selected-model"),
        listOf(MessageV2(id = 8, chatId = 4, content = "Fix the failing parser test", platformType = null)),
        emptyList(),
        ChatMcpToolConfig(github = context)
    )
    private val binding = GatewayEngineeringBinding(
        "profile",
        request.platform.apiUrl,
        GatewayEngineeringRequest("owner/repo", "fix/selected", "trunk", request.userMessages.single().content, "chat-selected-model", chatId = 4, requestId = "stable-command", profileId = "profile"),
        localUserMessageId = 8,
        localAssistantMessageId = 9,
        localRunId = "stable-command"
    )

    @Before fun savedRoutePolicyIsAvailableForLocalDecisions() {
        coEvery { settings.getFeatureSettings() } returns AppFeatureSettings()
    }

    private fun supported() {
        coEvery { conversations.pendingClientHandoff(any(), any(), any(), any()) } returns null
        coEvery { engineering.conversationWriteBlocker(4) } returns null
        coEvery { chats.researchPersistenceAllowed(4) } returns true
        coEvery { settings.getFeatureSettings() } returns AppFeatureSettings(githubProfileOverrides = mapOf("profile" to GitHubChatProfileOverride(engineeringGatewayProfileUid = "gateway")))
        coEvery { engineering.supportsDurableChat("profile") } returns true
        coEvery { engineering.submitBoundTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) } returns null
        coEvery { engineering.bindings(4) } returns emptyList()
        coEvery { workspace.defaultBranch(context) } returns "trunk"
    }

    @Test fun freshInstructionCannotBypassTheOriginalOrdinaryClientHandoff() = runTest {
        supported()
        val saved = GatewayHandoffQueueBinding(4, "profile", request.platform.apiUrl, request.platform.model, "gateway", "owner", "conversation", 2, "original-job", "original-run", 1, 2)
        coEvery { conversations.pendingClientHandoff(4, "profile", request.platform.apiUrl, request.platform.model) } returns saved
        assertTrue(runCatching { service.submitIfSupported(request) }.exceptionOrNull()?.message.orEmpty().contains("GATEWAY_CLIENT_HANDOFF_PENDING"))
        coVerify(exactly = 0) { engineering.submitBoundTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) }
        coVerify(exactly = 0) { engineering.submitTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) }
    }

    @Test fun exactContinuationReturnsToTheOrdinaryProviderWithoutCreatingEngineeringWork() = runTest {
        supported()
        val saved = GatewayHandoffQueueBinding(4, "profile", request.platform.apiUrl, request.platform.model, "gateway", "owner", "conversation", 2, "original-job", "original-run", 8, 9)
        coEvery { conversations.pendingClientHandoff(4, "profile", request.platform.apiUrl, request.platform.model) } returns saved
        val control = request.userMessages.single().copy(id = 10, content = "Continue")
        assertNull(service.submitIfSupported(request.copy(userMessages = request.userMessages + control)))
        coVerify(exactly = 0) { engineering.submitBoundTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) }
        coVerify(exactly = 0) { engineering.submitTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) }
    }

    @Test fun dictatedCommandsInTranslationModeStayOnTheInferenceRoute() = runTest {
        val tools = requireNotNull(request.chatToolConfig).withVoicePolicy(
            dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePolicy.forLanguage("fr", translate = true)
        )
        assertNull(service.submitIfSupported(request.copy(chatToolConfig = tools)))
        coVerify(exactly = 0) { engineering.bindings(any()) }
    }

    @Test fun persistedTranslationMetadataBlocksEngineeringEvenWithoutTheConfigFlag() = runTest {
        val policy = dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePolicy.TRANSLATE_FRENCH
        val source = dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePresentation.attach(request.userMessages.single(), policy)
        assertNull(service.submitIfSupported(request.copy(userMessages = listOf(source))))
        coVerify(exactly = 0) { engineering.bindings(any()) }
        coVerify(exactly = 0) { engineering.supportsDurableChat(any()) }
        coVerify(exactly = 0) { chats.researchPersistenceAllowed(any()) }
    }

    @Test fun auditFollowUpReconcilesOnlyItsOwnSavedCommandBeforeLocalReporting() = runTest {
        val topic = request.userMessages.single().copy(content = "Audit this GitHub session")
        val followUp = topic.copy(id = 10, content = "Please analyze and report.")
        val report = request.copy(userMessages = listOf(topic, followUp), assistantMessage = request.assistantMessage.copy(id = 11, linkedMessageId = 10))
        val reportBinding = binding.copy(request = binding.request.copy(objective = followUp.content), localUserMessageId = 10, localAssistantMessageId = 11)
        coEvery { chats.researchPersistenceAllowed(4) } returns true
        coEvery { engineering.bindingHeaders(4) } returns emptyList()
        assertNull(service.submitIfSupported(report))
        coEvery { engineering.bindingHeaders(4) } returns listOf(reportBinding.copy(localRunId = "another", request = reportBinding.request.copy(requestId = "another")))
        assertNull(service.submitIfSupported(report))
        coEvery { engineering.bindingHeaders(4) } returns listOf(reportBinding)
        assertFalse(requireNotNull(service.submitIfSupported(report)).accepted)
        val job = GatewayEngineeringJob("job", "owner/repo", "fix/selected", state = "RUNNING", revision = 1, createdAt = 1.0, deadline = 2.0, message = "Working")
        coEvery { engineering.bindingHeaders(4) } returns listOf(reportBinding.copy(job = job))
        assertTrue(requireNotNull(service.submitIfSupported(report)).accepted)
        coVerify(exactly = 0) { engineering.supportsDurableChat(any()) }
        coVerify(exactly = 0) { engineering.submitBoundTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) }
    }

    @Test fun ambiguousOrForeignRetainedCommandsCannotBecomeLocalHandoffs() = runTest {
        supported()
        val foreign = binding.copy(request = binding.request.copy(profileId = "foreign"))
        val stale = binding.copy(request = binding.request.copy(objective = "Old task"))
        val wrongModel = binding.copy(request = binding.request.copy(model = "old-model"))
        for ((records, code) in listOf(
            listOf(binding, binding) to "GATEWAY_COMMAND_OWNERSHIP_AMBIGUOUS",
            listOf(foreign) to "GATEWAY_COMMAND_PROFILE_MISMATCH",
            listOf(stale) to "GATEWAY_COMMAND_TURN_MISMATCH",
            listOf(wrongModel) to "GATEWAY_COMMAND_TURN_MISMATCH"
        )) {
            coEvery { engineering.bindings(4) } returns records
            val failure = runCatching { service.submitIfSupported(request) }.exceptionOrNull()
            assertTrue(failure?.message.orEmpty().contains(code))
        }
        coVerify(exactly = 0) { engineering.submitBoundTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) }
        coVerify(exactly = 0) { engineering.submitTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) }
    }

    @Test fun retainedCommandCannotCrossTheSelectedRepositoryBranchOrConnection() = runTest {
        supported()
        val original = binding.copy(originalContext = context)
        val foreignRepository = original.copy(request = original.request.copy(repository = "owner/other"))
        val foreignBranch = original.copy(request = original.request.copy(sourceBranch = "other"))
        val foreignConnection = original.copy(originalContext = context.copy(connectionUid = "other"))
        for (record in listOf(foreignRepository, foreignBranch, foreignConnection)) {
            coEvery { engineering.bindings(4) } returns listOf(record)
            val failure = runCatching { service.submitIfSupported(request) }.exceptionOrNull()
            assertTrue(failure?.message.orEmpty().contains("GATEWAY_COMMAND_WORKSPACE_MISMATCH"))
        }
        coVerify(exactly = 0) { engineering.submitBoundTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) }
        coVerify(exactly = 0) { engineering.submitTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) }
    }

    @Test fun retainedCommandAllowsAnAdvancedSourceHeadAndServerOwnedWorkingBranch() = runTest {
        supported()
        val advanced = context.copy(commitSha = "b".repeat(40))
        val retained = binding.copy(
            originalContext = context,
            request = binding.request.copy(branch = "codex/gateway-owned", sourceBranch = context.ref, sourceSha = context.commitSha)
        )
        coEvery { engineering.bindings(4) } returns listOf(retained)
        val updated = request.copy(chatToolConfig = ChatMcpToolConfig(github = advanced))
        assertNotNull(service.submitIfSupported(updated))
        coVerify(exactly = 0) { engineering.submitTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) }
    }

    @Test fun rejectedSubmissionCannotAdoptAForeignReceiptDuringRecovery() = runTest {
        supported()
        val foreign = binding.copy(request = binding.request.copy(profileId = "foreign"))
        coEvery { engineering.bindings(4) } returnsMany listOf(emptyList(), listOf(foreign))
        coEvery { engineering.submitTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) } throws IllegalStateException("reply lost")
        val failure = runCatching { service.submitIfSupported(request) }.exceptionOrNull()
        assertTrue(failure?.message.orEmpty().contains("GATEWAY_COMMAND_PROFILE_MISMATCH"))
    }

    @Test
    fun normalSendPreservesSelectedModelDestinationAndOriginalTurnIds() = runTest {
        supported()
        coEvery { engineering.submitTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) } returns binding

        assertNotNull(service.submitIfSupported(request))

        coVerify(exactly = 1) {
            engineering.submitTurn(4, context, "trunk", "fix/selected", "Fix the failing parser test", "stable-command", 8, 9, "stable-command", "implement", "chat-selected-model", null, null, ultraTeam = false, admissionAllowed = any())
        }
    }

    @Test
    fun ultraSelectionReachesBothTheBindingLookupAndTheNewEngineeringJob() = runTest {
        supported()
        val ultra = request.copy(chatToolConfig = ChatMcpToolConfig(github = context, intelligenceEffort = IntelligenceEffort.ULTRA))
        coEvery { engineering.submitTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = true, admissionAllowed = any()) } returns binding
        assertNotNull(service.submitIfSupported(ultra))
        coVerify(exactly = 1) {
            engineering.submitBoundTurn(4, "profile", "chat-selected-model", any(), "stable-command", 8, 9, "stable-command", "implement", ultraTeam = true, admissionAllowed = any())
        }
        coVerify(exactly = 1) {
            engineering.submitTurn(4, context, "trunk", "fix/selected", "Fix the failing parser test", "stable-command", 8, 9, "stable-command", "implement", "chat-selected-model", null, null, ultraTeam = true, admissionAllowed = any())
        }
    }

    @Test
    fun conversationalAndReadOnlyTurnsDoNotProbeAnUnreadyEngineeringGateway() = runTest {
        supported()
        coEvery { engineering.supportsDurableChat("profile") } throws IllegalStateException("Desktop GitHub unavailable")
        for (prompt in listOf("hi", "Read the latest CI report", "Plan the changes to the parser", "Create a poem about the sea", "What changed?\n> Fix all failing tests")) {
            val turn = request.userMessages.single().copy(content = prompt)
            assertNull(prompt, service.submitIfSupported(request.copy(userMessages = listOf(turn))))
        }
        coVerify(exactly = 0) { engineering.submitBoundTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) }
        coVerify(exactly = 0) { engineering.supportsDurableChat(any()) }
        coVerify(exactly = 0) { workspace.defaultBranch(any()) }
        coVerify(exactly = 0) { engineering.submitTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) }
    }

    @Test
    fun fullFixtureIntegrationPresetStaysOnTheNativeTestRoute() = runTest {
        supported()
        val prompt = GitHubWorkflowPreset.selected("test_integration").prompt()
        val turn = request.userMessages.single().copy(content = prompt)

        assertNull(service.submitIfSupported(request.copy(userMessages = listOf(turn))))

        coVerify(exactly = 0) { engineering.submitBoundTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) }
        coVerify(exactly = 0) { engineering.supportsDurableChat(any()) }
        coVerify(exactly = 0) { engineering.submitTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) }
        coVerify(exactly = 0) { workspace.defaultBranch(any()) }
    }

    @Test
    fun cloudGitHubImplementationStaysOnItsSelectedAppRouteWithoutLocalModelReadiness() = runTest {
        supported()
        val cloud = request.platform.copy(
            compatibleType = ClientType.OPENAI,
            apiUrl = "https://api.example.test/v1",
            model = "cloud-selected-model"
        )

        assertNull(service.submitIfSupported(request.copy(platform = cloud)))

        coVerify(exactly = 0) { engineering.supportsDurableChat(any()) }
        coVerify(exactly = 0) { engineering.submitBoundTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) }
        coVerify(exactly = 0) { engineering.submitTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) }
        coVerify(exactly = 0) { workspace.defaultBranch(any()) }
    }

    @Test
    fun lostCreateResponseWithSavedCommandReturnsUnconfirmedHandoffAndNeverAProviderFallback() = runTest {
        supported()
        coEvery { engineering.bindings(4) } returnsMany listOf(emptyList(), listOf(binding))
        coEvery { engineering.submitTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) } throws IllegalStateException("reply lost")

        val handoff = requireNotNull(service.submitIfSupported(request))

        assertFalse(handoff.accepted)
        coVerify(exactly = 1) { engineering.submitTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) }
    }

    @Test
    fun definitiveRejectionDoesNotLeaveTheChatWaitingForAJobThatWasNeverAccepted() = runTest {
        supported()
        coEvery { engineering.bindings(4) } returnsMany listOf(emptyList(), listOf(binding))
        coEvery { engineering.submitTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) } throws GatewayEngineeringRequestRejected(409, "Conversation changed")

        try {
            service.submitIfSupported(request)
            fail("A definitive rejection must be shown instead of waiting indefinitely")
        } catch (expected: GatewayEngineeringRequestRejected) {
            assertEquals(409, expected.httpStatus)
        }
    }

    @Test
    fun rejectionAfterAnEarlierUncertainAttemptPreservesReadOnlyReconciliation() = runTest {
        supported()
        coEvery { engineering.bindings(4) } returnsMany listOf(emptyList(), listOf(binding))
        coEvery { engineering.submitTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) } throws GatewayEngineeringRequestRejected(409, "Conversation changed", commandOutcomeUnknown = true)

        val handoff = requireNotNull(service.submitIfSupported(request))

        assertFalse(handoff.accepted)
    }

    @Test
    fun anAlreadyRetainedReceiptWinsALaterRejection() = runTest {
        supported()
        val accepted = binding.copy(job = GatewayEngineeringJob("job", "owner/repo", "fix/selected", state = "RUNNING", revision = 1, createdAt = 1.0, deadline = 2.0, message = "Working"))
        coEvery { engineering.bindings(4) } returnsMany listOf(emptyList(), listOf(accepted))
        coEvery { engineering.submitTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) } throws GatewayEngineeringRequestRejected(409, "Already accepted")

        assertTrue(requireNotNull(service.submitIfSupported(request)).accepted)
    }

    @Test
    fun explicitStopForALostOrdinaryReceiptExplainsHowToCheckTheServerJob() = runTest {
        coEvery { engineering.bindings() } returns emptyList()
        coEvery { conversations.unconfirmedOrdinaryStops(setOf("stable-command")) } returns mapOf("stable-command" to 4)

        val notice = service.cancel(setOf("stable-command")).single()

        assertEquals(4, notice.chatId)
        assertEquals("stable-command", notice.runId)
        assertTrue(notice.persistent)
        assertTrue(notice.message.contains("Stop is not confirmed"))
        assertTrue(notice.message.contains("Open Jobs"))
        coVerify(exactly = 0) { engineering.control(any(), any(), any()) }
    }

    @Test
    fun importedEngineeringConversationUsesItsSavedBindingWithoutSelectingAnotherWorkspace() = runTest {
        supported()
        coEvery { engineering.submitBoundTurn(4, "profile", "chat-selected-model", any(), "stable-command", 8, 9, "stable-command", "implement", ultraTeam = false, admissionAllowed = any()) } returns binding

        assertNotNull(service.submitIfSupported(request.copy(chatToolConfig = ChatMcpToolConfig())))

        coVerify(exactly = 0) { workspace.defaultBranch(any()) }
        coVerify(exactly = 0) { engineering.supportsDurableChat(any()) }
        coVerify(exactly = 0) { engineering.submitTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) }
    }

    @Test
    fun temporaryChatAndLegacyEndpointNeverCreateDurableEngineeringWork() = runTest {
        coEvery { chats.researchPersistenceAllowed(4) } returns false
        assertNull(service.submitIfSupported(request))
        coVerify(exactly = 1) { settings.getFeatureSettings() }
        coVerify(exactly = 0) { engineering.conversationWriteBlocker(any()) }
        coVerify(exactly = 0) { engineering.supportsDurableChat(any()) }
        supported()
        coEvery { engineering.supportsDurableChat("profile") } returns false
        assertNull(service.submitIfSupported(request))
        coVerify(exactly = 0) { engineering.submitTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) }
    }

    @Test
    fun explicitGatewayChatKeepsItsOrdinaryWriteBlockerAndCannotBecomeEngineeringWork() = runTest {
        coEvery { chats.researchPersistenceAllowed(4) } returns true
        coEvery { settings.getFeatureSettings() } returns AppFeatureSettings(
            conversationGateway = mapOf(4 to GatewayQueuedSelection.capture(request.platform, request.platform.model))
        )
        coEvery { conversations.conversationWriteBlocker(4) } returns null
        assertNull(service.submitIfSupported(request))
        coEvery { conversations.conversationWriteBlocker(4) } returns "Restore the original Gateway account."
        try {
            service.submitIfSupported(request)
            fail("A retained ordinary Gateway binding must still block a changed destination")
        } catch (expected: IllegalStateException) {
            assertEquals("Restore the original Gateway account.", expected.message)
        }
        coVerify(exactly = 0) { engineering.conversationWriteBlocker(any()) }
        coVerify(exactly = 0) { engineering.submitBoundTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) }
        coVerify(exactly = 0) { engineering.submitTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) }
    }

    @Test
    fun disabledProfileToolsNeverStartASavedHostWorkflow() = runTest {
        supported()
        for (platform in listOf(request.platform.copy(disableAllTools = true), request.platform.copy(disableRemoteTools = true))) {
            assertNull(service.submitIfSupported(request.copy(platform = platform)))
        }
        coVerify(exactly = 0) { engineering.submitBoundTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) }
        coVerify(exactly = 0) { engineering.supportsDurableChat(any()) }
    }

    @Test
    fun aChangedRetainedBindingIsCheckedBeforeAnyLocalFallback() = runTest {
        supported()
        coEvery { engineering.conversationWriteBlocker(4) } returns "Restore the original gateway profile."
        try {
            service.submitIfSupported(request.copy(platform = request.platform.copy(disableAllTools = true)))
            fail("A changed retained binding must not become a local provider request")
        } catch (expected: IllegalStateException) {
            assertEquals("Restore the original gateway profile.", expected.message)
        }
        coVerify(exactly = 0) { engineering.submitBoundTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) }
    }

    @Test
    fun originalTurnCarriesTheCurrentMasterPermissionThroughSuspendedAdmission() = runTest {
        supported()
        var allowed = true
        coEvery { engineering.submitTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) } coAnswers {
            val check = arg<() -> Boolean>(14)
            assertTrue(check())
            allowed = false
            assertFalse(check())
            throw GatewayEngineeringRequestRejected(403, "Tools were disabled before dispatch")
        }
        try {
            service.submitIfSupported(request.copy(gatewayAdmissionAllowed = { allowed }))
            fail("Revoked tools must block the unsubmitted host command")
        } catch (expected: GatewayEngineeringRequestRejected) {
            assertEquals(403, expected.httpStatus)
        }
    }

    @Test
    fun unavailableCompatibleGatewayDoesNotFallBack() = runTest {
        supported()
        coEvery { engineering.supportsDurableChat("profile") } throws IllegalStateException("gateway unavailable")
        try {
            service.submitIfSupported(request)
            fail("Unavailable gateway must remain explicit")
        } catch (expected: IllegalStateException) {
            assertEquals("gateway unavailable", expected.message)
        }
        coVerify(exactly = 0) { engineering.submitTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) }
    }

    @Test
    fun defaultBranchImplementationKeepsItsPinnedSourceForTheServerWorkingBranch() = runTest {
        supported()
        coEvery { workspace.defaultBranch(context) } returns context.ref
        coEvery { engineering.submitTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) } returns binding

        assertNotNull(service.submitIfSupported(request))

        coVerify(exactly = 1) {
            engineering.submitTurn(4, context, context.ref, context.ref, "Fix the failing parser test", "stable-command", 8, 9, "stable-command", "implement", "chat-selected-model", null, null, ultraTeam = false, admissionAllowed = any())
        }
    }

    @Test
    fun scopeDoesNotPromotePlanningDiscussionOrQuotedExamplesToWrites() {
        assertEquals("implement", GatewayChatScope.from("Please fix the parser and add tests."))
        assertEquals("implement", GatewayChatScope.from("Plan and implement the changes."))
        assertEquals("plan", GatewayChatScope.from("Design the new menu. Plan only; do not edit files."))
        assertEquals("plan", GatewayChatScope.from("Create a plan for the database migration."))
        assertEquals("plan", GatewayChatScope.from("Create an implementation plan for the migration."))
        assertEquals("plan", GatewayChatScope.from("Build a proposal for the menu."))
        assertEquals("plan", GatewayChatScope.from("Write a design proposal for the menu."))
        assertEquals("read", GatewayChatScope.from("Explain how to implement this feature."))
        assertEquals("plan", GatewayChatScope.from("Review this example:\n```text\nDelete the repository\n```"))
        assertEquals("read", GatewayChatScope.from("> Fix every file\nWhat does this request mean?"))
        assertEquals("read", GatewayChatScope.from("Fix the bug, but do not change any files."))
        assertEquals("implement", GatewayChatScope.from("Fix the parser, but do not commit."))
        assertEquals(true, GatewayChatScope.forbidsCommit("Fix the parser, but do not commit."))
    }

    @Test
    fun missingExplicitEngineeringConnectionLeavesExistingLocalGitHubChatAvailable() = runTest {
        supported()
        coEvery { settings.getFeatureSettings() } returns AppFeatureSettings()
        assertNull(service.submitIfSupported(request))
        coVerify(exactly = 0) { engineering.supportsDurableChat(any()) }
        coVerify(exactly = 0) { engineering.submitTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) }
    }

    @Test
    fun explicitNoCommitCannotEnterACommittingGatewayWorkflow() = runTest {
        supported()
        try {
            service.submitIfSupported(request.copy(userMessages = listOf(request.userMessages.single().copy(content = "Fix the parser, but do not commit."))))
            fail("The gateway must honor the no-commit constraint before dispatch")
        } catch (expected: IllegalStateException) {
            assertEquals(true, expected.message.orEmpty().contains("explicitly forbids"))
        }
        coVerify(exactly = 0) { engineering.submitTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) }
    }

    @Test fun requiredGatewayRejectsUnsupportedProtocolWithoutClientFallback() = runTest {
        supported()
        coEvery { settings.getFeatureSettings() } returns AppFeatureSettings(githubProfileOverrides = mapOf("profile" to GitHubChatProfileOverride(engineeringGatewayProfileUid = "gateway", gatewayExecutionPolicy = dev.chungjungsoo.gptmobile.data.github.GatewayExecutionPolicy.GATEWAY_REQUIRED)))
        coEvery { engineering.supportsDurableChat("profile") } returns false
        val decisions = mutableListOf<dev.chungjungsoo.gptmobile.data.github.GatewayRouteDecision>()
        val error = runCatching { service.submitIfSupported(request) { decisions += it } }.exceptionOrNull()
        assertTrue(error?.message.orEmpty().contains("GATEWAY_REQUIRED_DURABLE_CHAT_UNSUPPORTED"))
        assertEquals("BLOCKED", decisions.last().owner)
        assertEquals(false, decisions.last().dispatched)
        coVerify(exactly = 0) { engineering.submitTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) }
    }

    @Test fun preferredGatewayUnsupportedProtocolRecordsFallbackBeforeDispatch() = runTest {
        supported()
        coEvery { settings.getFeatureSettings() } returns AppFeatureSettings(githubProfileOverrides = mapOf("profile" to GitHubChatProfileOverride(engineeringGatewayProfileUid = "gateway", gatewayExecutionPolicy = dev.chungjungsoo.gptmobile.data.github.GatewayExecutionPolicy.GATEWAY_PREFERRED)))
        coEvery { engineering.supportsDurableChat("profile") } returns false
        val decisions = mutableListOf<dev.chungjungsoo.gptmobile.data.github.GatewayRouteDecision>()
        assertNull(service.submitIfSupported(request) { decisions += it })
        assertEquals("DURABLE_CHAT_UNSUPPORTED", decisions.last().reason)
        assertEquals("CLIENT", decisions.last().owner)
        assertEquals(request.platform.model, decisions.last().modelId)
        assertEquals(false, decisions.last().dispatched)
    }

    @Test fun preferredReadKeepsItsScopeAndSelectedModelAtHostSubmission() = runTest {
        supported()
        coEvery { settings.getFeatureSettings() } returns AppFeatureSettings(githubProfileOverrides = mapOf("profile" to GitHubChatProfileOverride(engineeringGatewayProfileUid = "gateway", gatewayExecutionPolicy = dev.chungjungsoo.gptmobile.data.github.GatewayExecutionPolicy.GATEWAY_PREFERRED)))
        val prompt = "What is the repository status?"
        coEvery { engineering.submitTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) } returns binding.copy(request = binding.request.copy(objective = prompt))
        assertNotNull(service.submitIfSupported(request.copy(userMessages = listOf(request.userMessages.single().copy(content = prompt)))))
        coVerify(exactly = 1) { engineering.submitTurn(4, context, "trunk", "fix/selected", prompt, "stable-command", 8, 9, "stable-command", "read", "chat-selected-model", null, null, ultraTeam = false, admissionAllowed = any()) }
    }

    @Test fun requiredPrivateTurnCannotFallBackOrCreateSavedHostWork() = runTest {
        coEvery { settings.getFeatureSettings() } returns AppFeatureSettings(githubProfileOverrides = mapOf("profile" to GitHubChatProfileOverride(gatewayExecutionPolicy = dev.chungjungsoo.gptmobile.data.github.GatewayExecutionPolicy.GATEWAY_REQUIRED)))
        coEvery { chats.researchPersistenceAllowed(4) } returns false
        val decisions = mutableListOf<dev.chungjungsoo.gptmobile.data.github.GatewayRouteDecision>()
        assertTrue(runCatching { service.submitIfSupported(request) { decisions += it } }.exceptionOrNull() is dev.chungjungsoo.gptmobile.data.github.GatewayRouteRequiredException)
        assertEquals("BLOCKED", decisions.last().owner)
        assertEquals(false, decisions.last().dispatched)
        coVerify(exactly = 0) { engineering.bindings(any()) }
        coVerify(exactly = 0) { engineering.submitTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) }
    }

    @Test fun requiredGatewayCannotLoseAuthorityWhenTheRepositorySubjectIsImplicit() = runTest {
        supported()
        coEvery { settings.getFeatureSettings() } returns AppFeatureSettings(githubProfileOverrides = mapOf("profile" to GitHubChatProfileOverride(engineeringGatewayProfileUid = "gateway", gatewayExecutionPolicy = dev.chungjungsoo.gptmobile.data.github.GatewayExecutionPolicy.GATEWAY_REQUIRED)))
        val turn = request.copy(userMessages = listOf(request.userMessages.single().copy(content = "Check everything again")))
        val error = runCatching { service.submitIfSupported(turn) }.exceptionOrNull()
        assertTrue(error?.message.orEmpty().contains("GATEWAY_REQUIRED_REQUEST_SCOPE_UNRESOLVED"))
        coVerify(exactly = 0) { engineering.submitTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) }
    }
}
