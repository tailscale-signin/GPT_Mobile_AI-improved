package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.repository.ChatRepository
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.research.ResearchSessionStore
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CombinedSynthesisPlannerTest {
    private val chats = mockk<ChatRepository>()
    private val settings = mockk<SettingRepository>()
    private val research = mockk<ResearchSessionStore>()
    private val policy = CombinedRequestedPolicy(participantUids = listOf("p", "h"), requestedModels = mapOf("p" to "m", "h" to "m"), requestedPolicyDigest = "policy", userPrompt = "Request")
    private val context = CombinedExecutionContext(policy, rootBudgetId = "root", chatId = 1)
    private val accepted = CombinedAcceptedTurn(context = context, tools = ChatMcpToolConfig(combined = context))
    private val user = MessageV2(id = 2, chatId = 1, platformType = null, content = "Request")
    private val primary = MessageV2(id = 3, chatId = 1, linkedMessageId = 2, platformType = "p", content = "Useful contribution.", currentRunId = "p-run")
    private val helper = MessageV2(id = 4, chatId = 1, linkedMessageId = 2, platformType = "h", content = "", currentRunId = "h-run")
    private val planner = CombinedSynthesisPlanner(chats, settings, research)

    // These tests exercise eligible writers, not missing-credential fallback.
    // Keep the synthetic routes separate from process-wide provider observations.
    private fun writerProfile(uid: String, name: String = uid, maxTokens: Int? = null) = PlatformV2(
        uid = uid,
        name = name,
        enabled = true,
        apiUrl = "https://combined-planner.invalid/$uid/v1",
        token = "fixture",
        model = "m",
        maxTokens = maxTokens
    )

    private fun fixture(helperState: String = "RUNNING") {
        coEvery { chats.unavailableCombinedWriters(any()) } returns emptySet()
        coEvery { research.recoveryTurn(1, any(), any()) } returns emptyList()
        coEvery { settings.getFeatureSettings() } returns dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings()
        coEvery { chats.fetchMessagesV2(1) } returns listOf(user, primary, helper)
        every { chats.observeAgentRuns(1) } returns flowOf(
            listOf(
                AgentRun("p-run", 1, 2, 3, "p", "CUSTOM", "m", "COMPLETED", synthesisSnapshot = accepted.encode()),
                AgentRun("h-run", 1, 2, 4, "h", "CUSTOM", "m", helperState, synthesisSnapshot = accepted.encode())
            )
        )
        coEvery { chats.isCombinedTurnCancelled("root") } returns false
    }

    @Test fun excludedQuotaWaitIsRemovedOnlyFromThisFrozenMergeWhileChatMembershipAndAcceptedPolicyStayIntact() = runTest {
        fixture("WAITING_PROVIDER_LIMIT")
        val requested = CombinedPolicyResolver.accept(dev.chungjungsoo.gptmobile.data.model.ConversationCombinedSettings(), listOf("p", "h"), mapOf("p" to "m", "h" to "m"), user.content, singlePass = true, preferredOwnerUid = "p")
        val execution = CombinedExecutionContext(requested, CombinedPolicyResolver.resolve(requested), "root", chatId = 1)
        val frozenTurn = CombinedAcceptedTurn(context = execution, tools = ChatMcpToolConfig(combined = execution))
        coEvery { chats.combinedActiveMembers(1) } returns setOf("p", "h")
        coEvery { chats.fetchMessagesV2(1) } returns listOf(user, primary, helper.copy(content = "An excluded partial detail remains in the saved profile reply."))
        every { chats.observeAgentRuns(1) } returns flowOf(
            listOf(
                AgentRun("p-run", 1, 2, 3, "p", "CUSTOM", "m", "COMPLETED", synthesisSnapshot = frozenTurn.encode()),
                AgentRun("h-run", 1, 2, 4, "h", "CUSTOM", "m", "WAITING_PROVIDER_LIMIT", synthesisSnapshot = frozenTurn.encode())
            )
        )
        coEvery { settings.fetchPlatformV2s() } returns listOf(writerProfile("p", "Primary"))
        coEvery { research.exportTurn(1, any(), any()) } returns emptyList()
        every { chats.observeToolEvents(1) } returns flowOf(emptyList())
        val decisions = mockk<CombinedCollectionDecisionStore>()
        coEvery { decisions.excludedProfiles("root") } returns setOf("h")
        coEvery { decisions.pending("root", any()) } returns emptySet()
        coEvery { decisions.chosenWriter("root") } returns null
        every { decisions.decisions } returns kotlinx.coroutines.flow.MutableStateFlow(mapOf("root" to CombinedCollectionDecision("root", excludedProfileUids = setOf("h"))))
        coEvery { chats.persistAgentRetry(any()) } answers {
            val request = firstArg<dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentRetryRequest>()
            val snapshot = kotlinx.serialization.json.Json.decodeFromString<CombinedInputSnapshot>(request.run.synthesisSnapshot!!)
            assertEquals(listOf("p"), snapshot.sources.map { it.platformUid })
            assertEquals(primary.content, snapshot.sources.single().content)
            assertEquals(CombinedClaimSemantics.CURRENT_EXTRACTION, snapshot.sources.single().claimExtractionVersion)
            assertEquals(listOf("p", "h"), snapshot.combined!!.requested.participantUids)
            assertEquals(requested.requestedPolicyDigest, snapshot.combined!!.requested.requestedPolicyDigest)
            val assistant = request.assistantMessage.copy(content = "", currentRunId = request.run.runId)
            dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentRetryResult(assistant, AgentRun(request.run.runId, 1, 2, 3, "p", "CUSTOM", "m", synthesisKey = request.run.synthesisKey, synthesisSnapshot = request.run.synthesisSnapshot))
        }
        val next = CombinedSynthesisPlanner(chats, settings, research, decisions).prepare(1, 2, "root")
        assertNotNull(next)
        assertEquals("p", next!!.platform.uid)
        coVerify(exactly = 0) { chats.updateChatPlatforms(any(), any()) }
        coVerify(exactly = 1) { chats.persistAgentRetry(any()) }
    }

    @Test fun finalContributorCanPersistAndDispatchSynthesisWithoutAChatViewModel() = runTest {
        fixture("COMPLETED")
        coEvery { settings.fetchPlatformV2s() } returns listOf(writerProfile("p", "Primary"))
        coEvery { research.exportTurn(1, any(), any()) } returns emptyList()
        every { chats.observeToolEvents(1) } returns flowOf(emptyList())
        coEvery { chats.persistAgentRetry(any()) } answers {
            val request = firstArg<dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentRetryRequest>()
            assertTrue(request.freezeCombinedSources)
            val assistant = request.assistantMessage.copy(content = "", currentRunId = request.run.runId)
            dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentRetryResult(
                assistant,
                AgentRun(request.run.runId, 1, 2, 3, "p", "CUSTOM", "m", synthesisKey = request.run.synthesisKey, synthesisSnapshot = request.run.synthesisSnapshot)
            )
        }
        val next = planner.prepare(1, 2, "root")
        assertNotNull(next)
        assertEquals("p", next!!.platform.uid)
        assertEquals(CombinedRunRole.SYNTHESIS, next.chatToolConfig?.combined?.role)
        assertTrue(next.assistantMessages.last().isEmpty())
        assertEquals(2, next.userMessages.last().id)
        coVerify(exactly = 1) { chats.persistAgentRetry(any()) }
    }

    @Test fun quotaBlockedPrimaryElectsAnAcceptedHealthyWriterWithoutRepeatingCollection() = runTest {
        fixture("COMPLETED")
        coEvery { chats.fetchMessagesV2(1) } returns listOf(user, primary, helper.copy(content = "A retained useful contribution from the other model."))
        coEvery { settings.fetchPlatformV2s() } returns listOf(
            writerProfile("p", "Primary"),
            writerProfile("h", "Helper")
        )
        coEvery { chats.unavailableCombinedWriters(any()) } returns setOf("p")
        coEvery { research.exportTurn(1, any(), any()) } returns emptyList()
        every { chats.observeToolEvents(1) } returns flowOf(emptyList())
        coEvery { chats.persistAgentRetry(any()) } answers {
            val request = firstArg<dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentRetryRequest>()
            val snapshot = kotlinx.serialization.json.Json.decodeFromString<CombinedInputSnapshot>(request.run.synthesisSnapshot!!)
            assertEquals(setOf("p", "h"), snapshot.sources.map { it.platformUid }.toSet())
            assertEquals(policy.requestedPolicyDigest, snapshot.combined!!.requested.requestedPolicyDigest)
            assertEquals("h", snapshot.profileUid)
            val assistant = request.assistantMessage.copy(content = "", currentRunId = request.run.runId)
            dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentRetryResult(
                assistant,
                AgentRun(request.run.runId, 1, 2, 4, "h", "CUSTOM", "m", synthesisKey = request.run.synthesisKey, synthesisSnapshot = request.run.synthesisSnapshot)
            )
        }
        val next = requireNotNull(planner.prepare(1, 2, "root"))
        assertEquals("h", next.platform.uid)
        assertTrue(next.platform.disableAllTools)
        coVerify(exactly = 1) { chats.persistAgentRetry(any()) }
    }

    @Test fun allKnownUnavailableWritersPersistLocalCompilationInsteadOfLosingSuccessfulContributions() = runTest {
        fixture("COMPLETED")
        coEvery { settings.fetchPlatformV2s() } returns listOf(writerProfile("p", "Primary"))
        coEvery { chats.unavailableCombinedWriters(any()) } returns setOf("p")
        coEvery { research.exportTurn(1, any(), any()) } returns emptyList()
        every { chats.observeToolEvents(1) } returns flowOf(emptyList())
        coEvery { chats.publishCombinedEvidenceFallback(any()) } returns true
        coEvery { chats.persistAgentRetry(any()) } answers {
            val request = firstArg<dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentRetryRequest>()
            val snapshot = kotlinx.serialization.json.Json.decodeFromString<CombinedInputSnapshot>(request.run.synthesisSnapshot!!)
            assertEquals("PROVIDER_WRITERS_UNAVAILABLE_LOCAL_ASSEMBLY", snapshot.localAssemblyReason)
            assertEquals(primary.content, snapshot.sources.single().content)
            assertNull(snapshot.writerRequestPlan)
            dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentRetryResult(
                request.assistantMessage.copy(content = "", currentRunId = request.run.runId),
                AgentRun(request.run.runId, 1, 2, 3, "p", "CUSTOM", "m", synthesisKey = request.run.synthesisKey, synthesisSnapshot = request.run.synthesisSnapshot)
            )
        }
        assertNull(planner.prepare(1, 2, "root"))
        coVerify(exactly = 1) { chats.publishCombinedEvidenceFallback(any()) }
    }

    @Test fun excludingThePrimaryRequiresAnExplicitNewWriterAndCannotRotateToAHealthyHelper() = runTest {
        fixture("COMPLETED")
        val requested = CombinedPolicyResolver.accept(dev.chungjungsoo.gptmobile.data.model.ConversationCombinedSettings(), listOf("p", "h"), mapOf("p" to "m", "h" to "m"), user.content, singlePass = true, preferredOwnerUid = "p")
        val execution = CombinedExecutionContext(requested, CombinedPolicyResolver.resolve(requested), "root", chatId = 1)
        val frozenTurn = CombinedAcceptedTurn(context = execution, tools = ChatMcpToolConfig(combined = execution))
        coEvery { chats.combinedActiveMembers(1) } returns setOf("p", "h")
        coEvery { chats.fetchMessagesV2(1) } returns listOf(user, primary, helper.copy(content = "A complete contribution from the remaining helper."))
        every { chats.observeAgentRuns(1) } returns flowOf(
            listOf(
                AgentRun("p-run", 1, 2, 3, "p", "CUSTOM", "m", "FAILED", synthesisSnapshot = frozenTurn.encode()),
                AgentRun("h-run", 1, 2, 4, "h", "CUSTOM", "m", "COMPLETED", synthesisSnapshot = frozenTurn.encode())
            )
        )
        coEvery { settings.fetchPlatformV2s() } returns listOf(writerProfile("h", "Helper"))
        every { chats.observeToolEvents(1) } returns flowOf(emptyList())
        coEvery { chats.markCombinedMergeUnavailable(1, 2, "root", any()) } returns Unit
        val decisions = mockk<CombinedCollectionDecisionStore>()
        coEvery { decisions.excludedProfiles("root") } returns setOf("p")
        coEvery { decisions.pending("root", any()) } returns emptySet()
        coEvery { decisions.chosenWriter("root") } returns null
        assertNull(CombinedSynthesisPlanner(chats, settings, research, decisions).prepare(1, 2, "root"))
        coVerify(exactly = 1) { chats.markCombinedMergeUnavailable(1, 2, "root", match { it?.contains("Choose a remaining primary") == true }) }
        coVerify(exactly = 0) { chats.persistAgentRetry(any()) }
    }

    @Test fun failedTerminalHelperCannotHoldUpUsableContributions() = runTest {
        fixture("FAILED")
        val requested = CombinedPolicyResolver.accept(dev.chungjungsoo.gptmobile.data.model.ConversationCombinedSettings(), listOf("p", "h"), mapOf("p" to "m", "h" to "m"), user.content, singlePass = true)
        val execution = CombinedExecutionContext(requested, CombinedPolicyResolver.resolve(requested), "root", chatId = 1)
        val accepted = CombinedAcceptedTurn(context = execution, tools = ChatMcpToolConfig(combined = execution))
        coEvery { chats.combinedActiveMembers(1) } returns setOf("p", "h")
        every { chats.observeAgentRuns(1) } returns flowOf(
            listOf(
                AgentRun("p-run", 1, 2, 3, "p", "CUSTOM", "m", "COMPLETED", synthesisSnapshot = accepted.encode()),
                AgentRun("h-run", 1, 2, 4, "h", "CUSTOM", "m", "FAILED", synthesisSnapshot = accepted.encode())
            )
        )
        coEvery { settings.fetchPlatformV2s() } returns listOf(writerProfile("p", "Primary"))
        coEvery { research.exportTurn(1, any(), any()) } returns emptyList()
        every { chats.observeToolEvents(1) } returns flowOf(emptyList())
        coEvery { chats.persistAgentRetry(any()) } answers {
            val request = firstArg<dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentRetryRequest>()
            assertTrue(request.freezeCombinedSources)
            val assistant = request.assistantMessage.copy(content = "", currentRunId = request.run.runId)
            dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentRetryResult(
                assistant,
                AgentRun(request.run.runId, 1, 2, 3, "p", "CUSTOM", "m", synthesisKey = request.run.synthesisKey, synthesisSnapshot = request.run.synthesisSnapshot)
            )
        }
        val next = planner.prepare(1, 2, "root")
        assertNotNull(next)
        assertEquals("p", next!!.platform.uid)
        assertEquals(CombinedRunRole.SYNTHESIS, next.chatToolConfig?.combined?.role)
        assertTrue(next.assistantMessages.last().isEmpty())
        assertEquals(2, next.userMessages.last().id)
        coVerify(exactly = 1) { chats.persistAgentRetry(any()) }
    }

    @Test fun participantBarrierUsesPersistedRunsBeforeAnySynthesisPreparation() = runTest {
        fixture()
        assertNull(planner.prepare(1, 2, "root"))
        coVerify(exactly = 0) { settings.fetchPlatformV2s() }
        coVerify(exactly = 0) { chats.persistAgentRetry(any()) }
    }

    @Test fun acceptedMajorityFreezesOnlyCompletedRepliesAndLeavesThePendingAttemptAlone() = runTest {
        fixture("COMPLETED")
        val prefs = CombinedSynthesisPreferences(sourceDiversity = 75, quorumSynthesis = true).applyTo(dev.chungjungsoo.gptmobile.data.model.ConversationCombinedSettings())
        val requested = CombinedPolicyResolver.accept(prefs, listOf("p", "h", "slow"), mapOf("p" to "m", "h" to "m", "slow" to "m"), user.content, singlePass = true, preferredOwnerUid = "p")
        val execution = CombinedExecutionContext(requested, CombinedPolicyResolver.resolve(requested), "root", chatId = 1)
        val frozenTurn = CombinedAcceptedTurn(context = execution, tools = ChatMcpToolConfig(combined = execution, allToolsDisabled = true))
        val completedHelper = helper.copy(content = "A second useful contribution.")
        val pending = MessageV2(id = 5, chatId = 1, linkedMessageId = 2, platformType = "slow", content = "An unfinished stream must not enter the corpus", currentRunId = "slow-1")
        coEvery { chats.combinedActiveMembers(1) } returns setOf("p", "h", "slow")
        coEvery { chats.fetchMessagesV2(1) } returns listOf(user, primary, completedHelper, pending)
        every { chats.observeAgentRuns(1) } returns flowOf(
            listOf(
                AgentRun("p-run", 1, 2, 3, "p", "CUSTOM", "m", "COMPLETED", synthesisSnapshot = frozenTurn.encode()),
                AgentRun("h-run", 1, 2, 4, "h", "CUSTOM", "m", "COMPLETED", synthesisSnapshot = frozenTurn.encode()),
                AgentRun("slow-1", 1, 2, 5, "slow", "CUSTOM", "m", "RUNNING", synthesisSnapshot = frozenTurn.encode())
            )
        )
        coEvery { settings.fetchPlatformV2s() } returns listOf("p", "h", "slow").map { writerProfile(it) }
        every { chats.observeToolEvents(1) } returns flowOf(emptyList())
        coEvery { research.exportTurn(1, any(), any()) } returns emptyList()
        coEvery { chats.persistAgentRetry(any()) } answers {
            val request = firstArg<dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentRetryRequest>()
            val snapshot = kotlinx.serialization.json.Json.decodeFromString<CombinedInputSnapshot>(request.run.synthesisSnapshot!!)
            assertEquals(setOf("p", "h"), snapshot.sources.map { it.platformUid }.toSet())
            assertEquals(mapOf("slow" to "slow-1"), snapshot.collectionQuorum?.deferredAttempts)
            assertTrue(snapshot.systemPrompt.contains("do not claim every contributor"))
            assertTrue(snapshot.sources.none { it.content.contains("unfinished stream") })
            assertEquals(requested.requestedPolicyDigest, snapshot.combined!!.requested.requestedPolicyDigest)
            val assistant = request.assistantMessage.copy(content = "", currentRunId = request.run.runId)
            dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentRetryResult(assistant, AgentRun(request.run.runId, 1, 2, 3, "p", "CUSTOM", "m", synthesisKey = request.run.synthesisKey, synthesisSnapshot = request.run.synthesisSnapshot))
        }
        val next = requireNotNull(planner.prepare(1, 2, "root"))
        assertTrue(next.platform.disableAllTools)
        coVerify(exactly = 1) { chats.persistAgentRetry(any()) }
        coVerify(exactly = 0) { chats.updateChatPlatforms(any(), any()) }
    }

    @Test fun aLargerAcceptedWriterReceivesTheSameWholeCorpusBeforeIncrementalInspection() = runTest {
        fixture("COMPLETED")
        val prefs = CombinedSynthesisPreferences(incrementalSynthesis = true).applyTo(dev.chungjungsoo.gptmobile.data.model.ConversationCombinedSettings())
        val requested = CombinedPolicyResolver.accept(prefs, listOf("p", "h"), mapOf("p" to "m", "h" to "m"), user.content, singlePass = true, preferredOwnerUid = "p")
        val execution = CombinedExecutionContext(requested, CombinedPolicyResolver.resolve(requested), "root", chatId = 1)
        val frozenTurn = CombinedAcceptedTurn(context = execution, tools = ChatMcpToolConfig(combined = execution, allToolsDisabled = true))
        // Make the corpus demonstrably larger than the primary ceiling; the earlier 180-line
        // fixture could fit after improvements to the compact writer envelope.
        val largePrimary = primary.copy(
            content = (1..1000).joinToString("\n") { "Reach R$it carries sediment from tributary T$it, past marker M$it, toward floodplain F$it." }
        )
        // The source must survive the real contribution-screening boundary, not merely be large.
        assertTrue(dev.chungjungsoo.gptmobile.presentation.ui.chat.CombinedContributionUsability.assess("COMPLETED", largePrimary.content, request = user.content).admitted)
        assertTrue(dev.chungjungsoo.gptmobile.data.context.ContextBudgetService.estimate(largePrimary.content) > 8192)
        val completeHelper = helper.copy(content = "The river also deposits sediment on the floodplain.")
        coEvery { chats.combinedActiveMembers(1) } returns setOf("p", "h")
        coEvery { chats.fetchMessagesV2(1) } returns listOf(user, largePrimary, completeHelper)
        every { chats.observeAgentRuns(1) } returns flowOf(
            listOf(
                AgentRun("p-run", 1, 2, 3, "p", "CUSTOM", "m", "COMPLETED", synthesisSnapshot = frozenTurn.encode()),
                AgentRun("h-run", 1, 2, 4, "h", "CUSTOM", "m", "COMPLETED", synthesisSnapshot = frozenTurn.encode())
            )
        )
        coEvery { settings.fetchPlatformV2s() } returns listOf("p", "h").map { writerProfile(it, maxTokens = 16384) }
        coEvery { settings.getFeatureSettings() } returns dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings(tokenBudget = dev.chungjungsoo.gptmobile.data.context.TokenBudgetSettings(contextTokens = 262144, profileContextCeilings = mapOf("p" to 8192, "h" to 262144)))
        every { chats.observeToolEvents(1) } returns flowOf(emptyList())
        coEvery { research.exportTurn(1, any(), any()) } returns emptyList()
        coEvery { chats.persistAgentRetry(any()) } answers {
            val request = firstArg<dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentRetryRequest>()
            val snapshot = kotlinx.serialization.json.Json.decodeFromString<CombinedInputSnapshot>(request.run.synthesisSnapshot!!)
            assertEquals("h", snapshot.profileUid)
            assertEquals(largePrimary.content, snapshot.sources.single { it.platformUid == "p" }.content)
            assertEquals(completeHelper.content, snapshot.sources.single { it.platformUid == "h" }.content)
            assertEquals("ESTIMATED_FIT_REQUIRES_WIRE_ADMISSION", snapshot.writerRequestPlan?.capacityState)
            assertEquals("p", snapshot.combined?.requested?.preferredOwnerUid)
            assertEquals(requested.requestedPolicyDigest, snapshot.combined!!.requested.requestedPolicyDigest)
            snapshot.bindAcceptedStage()
            dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentRetryResult(request.assistantMessage.copy(content = "", currentRunId = request.run.runId), AgentRun(request.run.runId, 1, 2, 4, "h", "CUSTOM", "m", synthesisKey = request.run.synthesisKey, synthesisSnapshot = request.run.synthesisSnapshot))
        }
        assertEquals("h", requireNotNull(planner.prepare(1, 2, "root")).platform.uid)
        coVerify(exactly = 1) { chats.persistAgentRetry(any()) }
    }

    @Test fun cancelledAcceptedRootCannotDispatchAfterAllContributorsSettle() = runTest {
        fixture("COMPLETED")
        coEvery { chats.isCombinedTurnCancelled("root") } returns true
        assertNull(planner.prepare(1, 2, "root"))
        coVerify(exactly = 0) { chats.persistAgentRetry(any()) }
    }

    @Test fun persistedWriterMakesDuplicateHandoffANoOp() = runTest {
        fixture("COMPLETED")
        coEvery { chats.fetchMessagesV2(1) } returns listOf(user, primary.copy(currentRunId = "combined-synthesis:owner"), helper)
        assertNull(planner.prepare(1, 2, "root"))
        coVerify(exactly = 0) { chats.persistAgentRetry(any()) }
    }
}
