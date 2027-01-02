package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.github.GatewayConversationRepository
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringBinding
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringJob
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringRepository
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringRequest
import dev.chungjungsoo.gptmobile.data.github.GatewayExecutionPolicy
import dev.chungjungsoo.gptmobile.data.github.GatewayRouteDecision
import dev.chungjungsoo.gptmobile.data.github.GitHubChatProfileOverride
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.network.GitHubTransportCheckpoint
import dev.chungjungsoo.gptmobile.data.repository.ChatRepository
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GatewayTransportResumeRoutingTest {
    private val engineering = mockk<GatewayEngineeringRepository>()
    private val conversations = mockk<GatewayConversationRepository>()
    private val settings = mockk<SettingRepository>()
    private val chats = mockk<ChatRepository>()
    private val workspace = mockk<GatewayWorkspacePreflight>()
    private val service = GatewayChatSubmission(engineering, conversations, settings, chats, workspace)
    private val context = GitHubConversationContext("github", "owner", "repo", "selected", "a".repeat(40), "profile")
    private val request = AgentRunRequest(
        "accepted-run",
        4,
        MessageV2(id = 9, chatId = 4, content = "", platformType = "profile", linkedMessageId = 8),
        PlatformV2(uid = "profile", name = "Selected profile", enabled = true, compatibleType = ClientType.LLAMA, apiUrl = "http://192.168.1.4:8090/v1", model = "selected-model"),
        listOf(MessageV2(id = 8, chatId = 4, content = "Read the latest CI report", platformType = null)),
        emptyList(),
        ChatMcpToolConfig(github = context)
    )
    private val binding = GatewayEngineeringBinding(
        "profile",
        request.platform.apiUrl,
        GatewayEngineeringRequest("owner/repo", "selected", "trunk", request.userMessages.single().content, "selected-model", chatId = 4, requestId = "accepted-run", profileId = "profile"),
        localUserMessageId = 8,
        localAssistantMessageId = 9,
        localRunId = "accepted-run"
    )
    private val checkpoint = GitHubTransportCheckpoint("a".repeat(64), "b".repeat(64), 9_000_000_000_000L)

    @Before fun preferredGatewayIsEligibleForFreshReadTasks() {
        coEvery { conversations.pendingClientHandoff(any(), any(), any(), any()) } returns null
        coEvery { engineering.conversationWriteBlocker(4) } returns null
        coEvery { chats.researchPersistenceAllowed(4) } returns true
        coEvery { settings.getFeatureSettings() } returns AppFeatureSettings(
            githubProfileOverrides = mapOf("profile" to GitHubChatProfileOverride(engineeringGatewayProfileUid = "gateway", gatewayExecutionPolicy = GatewayExecutionPolicy.GATEWAY_PREFERRED))
        )
        coEvery { engineering.supportsDurableChat("profile") } returns true
        coEvery { engineering.submitBoundTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) } returns null
        coEvery { engineering.bindings(4) } returns emptyList()
        coEvery { workspace.defaultBranch(context) } returns "trunk"
    }

    @Test fun claimedReadWaitKeepsItsOriginalRouteWhenThePreferredGatewayBecomesReady() = runTest {
        val decisions = mutableListOf<GatewayRouteDecision>()
        coEvery { engineering.supportsDurableChat("profile") } returns false
        assertNull(service.submitIfSupported(request) { decisions += it })
        assertEquals("DURABLE_CHAT_UNSUPPORTED", decisions.last().reason)

        val wake = request.copy(providerGitHubTransportCheckpoint = checkpoint, providerWaitClaimId = "claimed-read")
        coEvery { engineering.supportsDurableChat("profile") } returns true
        assertNull(service.submitIfSupported(wake) { decisions += it })
        assertEquals("BOUND_GITHUB_TRANSPORT", decisions.last().reason)
        assertEquals("EXISTING", decisions.last().owner)
        assertEquals(false, decisions.last().dispatched)
        assertTrue(decisions.last().explanation().contains("exact saved GitHub read"))
        coVerify(exactly = 1) { engineering.supportsDurableChat("profile") }
        coVerify(exactly = 1) { engineering.submitBoundTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) }
        coVerify(exactly = 0) { engineering.submitTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) }
        coVerify(exactly = 0) { workspace.defaultBranch(any()) }
    }

    @Test fun aFreshEligibleReadStillStartsTheSelectedGatewayTask() = runTest {
        coEvery { engineering.submitTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) } returns binding
        assertNotNull(service.submitIfSupported(request))
        coVerify(exactly = 1) {
            engineering.submitTurn(4, context, "trunk", "selected", "Read the latest CI report", "accepted-run", 8, 9, "accepted-run", "read", "selected-model", null, null, ultraTeam = false, admissionAllowed = any())
        }
    }

    @Test fun claimedReadWaitReconcilesItsOriginalGatewayCommandBeforeReturningToTheClient() = runTest {
        val wake = request.copy(chatToolConfig = ChatMcpToolConfig(), providerGitHubTransportCheckpoint = checkpoint, providerWaitClaimId = "claimed-read")
        val job = GatewayEngineeringJob("job", "owner/repo", "selected", state = "RUNNING", revision = 1, createdAt = 1.0, deadline = 2.0, message = "Working")
        for (ownedJob in listOf(null, job)) {
            coEvery { engineering.bindings(4) } returns listOf(binding.copy(job = ownedJob))
            assertEquals(ownedJob != null, requireNotNull(service.submitIfSupported(wake)).accepted)
        }
        coVerify(exactly = 0) { engineering.supportsDurableChat(any()) }
        coVerify(exactly = 0) { engineering.submitBoundTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) }
        coVerify(exactly = 0) { engineering.submitTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) }
    }

    @Test fun transportDescriptorWithoutAClaimCannotStartNewEngineeringWork() = runTest {
        val unclaimed = request.copy(providerGitHubTransportCheckpoint = checkpoint)
        assertTrue(runCatching { service.submitIfSupported(unclaimed) }.exceptionOrNull()?.message.orEmpty().contains("GITHUB_TRANSPORT_CLAIM_REQUIRED"))
        coVerify(exactly = 0) { engineering.supportsDurableChat(any()) }
        coVerify(exactly = 0) { engineering.submitBoundTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) }
        coVerify(exactly = 0) { engineering.submitTurn(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), ultraTeam = any(), admissionAllowed = any()) }
    }
}
