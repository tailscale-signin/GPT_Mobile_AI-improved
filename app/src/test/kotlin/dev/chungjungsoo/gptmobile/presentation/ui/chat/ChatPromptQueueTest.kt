package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import dev.chungjungsoo.gptmobile.data.agent.ActiveAgentRun
import dev.chungjungsoo.gptmobile.data.agent.AgentRunCoordinator
import dev.chungjungsoo.gptmobile.data.agent.AgentRunNotice
import dev.chungjungsoo.gptmobile.data.agent.AgentRunRequest
import dev.chungjungsoo.gptmobile.data.agent.CombinedExecutionContext
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.AgentToolBinding
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.ConversationMode
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentRetryRequest
import dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentRetryResult
import dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentTurnRequest
import dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentTurnResult
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionAuthType
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionType
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.WebSearchMode
import dev.chungjungsoo.gptmobile.data.model.WebSearchOptions
import dev.chungjungsoo.gptmobile.data.queue.DurablePromptQueue
import dev.chungjungsoo.gptmobile.data.queue.PendingPromptPayload
import dev.chungjungsoo.gptmobile.data.repository.ChatRepository
import dev.chungjungsoo.gptmobile.data.repository.LocalModelRepository
import dev.chungjungsoo.gptmobile.data.repository.ModelCatalogRepository
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.repository.ToolConnectionRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@OptIn(ExperimentalCoroutinesApi::class)
class ChatPromptQueueTest {
    private val dispatcher = StandardTestDispatcher()
    private val store = ViewModelStore()
    private val messages = MutableStateFlow<List<MessageV2>>(emptyList())
    private val runs = MutableStateFlow<List<AgentRun>>(emptyList())
    private val activeRuns = MutableStateFlow<Map<String, ActiveAgentRun>>(emptyMap())
    private val submissions = mutableListOf<PersistAgentTurnRequest>()
    private val starts = mutableListOf<List<AgentRunRequest>>()
    private val synthesisGate = CompletableDeferred<Unit>()
    private val synthesisMerged = CompletableDeferred<Unit>()
    private val combinedSynthesisStarted = CompletableDeferred<Unit>()
    private val queuedTurnStarted = CompletableDeferred<Unit>()
    private var synthesisCompletionGate: CompletableDeferred<Unit>? = null
    private var membershipGate: CompletableDeferred<Unit>? = null
    private var failMembershipUpdate = false
    private var nextId = 10

    @Before
    fun setup() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun cleanup() {
        store.clear()
        Dispatchers.resetMain()
    }

    @Test fun designPopupWaitsForUserAndSendsTheSelectedSectionsExactlyOnce() = runTest(dispatcher) {
        val model = createViewModel()
        runCurrent()
        completePersistedRuns()
        activeRuns.value = emptyMap()
        runCurrent()
        val draft = "Design a settings screen"
        model.question.setTextAndPlaceCursorAtEnd(draft)
        model.requestComposerSend(false)
        val offer = requireNotNull(model.draftQuestion.value)
        assertTrue(submissions.isEmpty())
        assertEquals(draft, model.question.text.toString())
        model.chooseDraftQuestion(offer, listOf(2, 0))
        model.chooseDraftQuestion(offer, null)
        runCurrent()
        assertEquals(listOf("$draft\n\nDesign direction: Appearance, Privacy"), submissions.map { it.userMessage.content })
        assertEquals(null, model.draftQuestion.value)
    }

    @Test fun customDesignDetailsJoinTheSelectedOptionsOnlyAfterSend() = runTest(dispatcher) {
        val model = createViewModel()
        runCurrent()
        completePersistedRuns()
        activeRuns.value = emptyMap()
        runCurrent()
        val draft = "Design an onboarding screen"
        model.question.setTextAndPlaceCursorAtEnd(draft)
        model.requestComposerSend(false)
        val offer = requireNotNull(model.draftQuestion.value)
        model.chooseDraftQuestion(offer, emptyList(), "   ")
        model.chooseDraftQuestion(offer, listOf(12), "Keep the layout compact")
        assertEquals(offer, model.draftQuestion.value)
        assertEquals(draft, model.question.text.toString())
        assertTrue(submissions.isEmpty())
        model.chooseDraftQuestion(offer, listOf(1, 0), "Keep the layout compact")
        model.chooseDraftQuestion(offer, null)
        runCurrent()
        assertEquals(listOf("$draft\n\nDesign direction: Welcome message, Feature tour\nKeep the layout compact"), submissions.map { it.userMessage.content })
    }

    @Test fun designPopupPreservesChangedDraftAndAllowsSkippingTheChoice() = runTest(dispatcher) {
        val model = createViewModel()
        runCurrent()
        completePersistedRuns()
        activeRuns.value = emptyMap()
        runCurrent()
        model.question.setTextAndPlaceCursorAtEnd("Design a dashboard")
        model.requestComposerSend(false)
        val old = requireNotNull(model.draftQuestion.value)
        val updated = "Design a menu"
        model.question.setTextAndPlaceCursorAtEnd(updated)
        model.chooseDraftQuestion(old, listOf(1))
        runCurrent()
        assertEquals(updated, model.question.text.toString())
        assertTrue(submissions.isEmpty())
        model.requestComposerSend(false)
        model.chooseDraftQuestion(requireNotNull(model.draftQuestion.value), null)
        runCurrent()
        assertEquals(listOf(updated), submissions.map { it.userMessage.content })
    }

    @Test fun researchChoiceRefinesThePlanBeforeReviewAndCannotSubmitDirectly() = runTest(dispatcher) {
        val model = createViewModel()
        runCurrent()
        messages.value = emptyList()
        runs.value = emptyList()
        activeRuns.value = emptyMap()
        runCurrent()
        model.setConversationResearch(dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection(researchToggle = true, depth = 50))
        val original = "Research the fastest smartphones"
        model.question.setTextAndPlaceCursorAtEnd(original)
        assertTrue(model.offerDraftQuestion(voice = false, beforeResearchReview = true))
        val offer = requireNotNull(model.draftQuestion.value)
        val reviews = mutableListOf<String>()
        model.chooseDraftQuestion(offer, listOf(1))
        assertEquals(original, model.question.text.toString())
        repeat(2) {
            model.chooseDraftQuestion(offer, listOf(1)) { reviews.add(model.question.text.toString()) }
        }
        runCurrent()
        assertEquals(listOf("$original\n\nComparison scope: Android only"), reviews)
        assertEquals(null, model.draftQuestion.value)
        assertTrue(submissions.isEmpty())
        assertTrue(!model.offerDraftQuestion(voice = false))
    }

    @Test fun laterResearchQuestionsReturnToReviewWithoutStartingAnotherStudy() = runTest(dispatcher) {
        val savedBrief = "Research the fastest smartphones"
        val continuation = dev.chungjungsoo.gptmobile.data.model.ResearchContinuation(
            "report",
            7,
            "work",
            dev.chungjungsoo.gptmobile.data.research.researchHash(savedBrief)
        )
        val state = SavedStateHandle(mapOf("pendingResearchContinuation" to kotlinx.serialization.json.Json.encodeToString(continuation)))
        val model = createViewModel(state = state)
        runCurrent()
        completePersistedRuns()
        val body = "Which phones? Choose one:\n1. Android only — Include GPU benchmarks\n2. iPhones only"
        messages.value = messages.value.map { if (it.platformType == null) it.copy(content = "Study smartphone performance") else it.copy(content = body) }
        activeRuns.value = emptyMap()
        runCurrent()
        model.setConversationResearch(dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection(researchToggle = true, depth = 50))
        model.question.setTextAndPlaceCursorAtEnd(savedBrief)
        assertTrue(!model.offerDraftQuestion(voice = false, beforeResearchReview = true))
        model.question.setTextAndPlaceCursorAtEnd("")
        val latest = model.groupedMessages.value
        val offer = ReplyQuestion(
            latest.userMessages.last(),
            latest.assistantMessages.last().single(),
            requireNotNull(actionableClarification(body)),
            androidx.compose.runtime.mutableStateOf(true)
        )
        model.answerClarification(offer, listOf(0))
        assertTrue(offer.open)
        val reviews = mutableListOf<String>()
        repeat(2) {
            model.answerClarification(offer, listOf(0), "Last year") { reviews.add(model.question.text.toString()) }
        }
        runCurrent()
        assertEquals(listOf("Study smartphone performance\n\nResearch preference: Android only\nLast year"), reviews)
        assertTrue(submissions.isEmpty())
        assertEquals(null, state.get<String>("pendingResearchContinuation"))
        model.question.setTextAndPlaceCursorAtEnd(savedBrief)
        assertTrue(model.offerDraftQuestion(voice = false, beforeResearchReview = true))
    }

    @Test fun pendingChoiceCannotSendUnderChangedWebPreferences() = runTest(dispatcher) {
        val model = createViewModel()
        runCurrent()
        completePersistedRuns()
        activeRuns.value = emptyMap()
        runCurrent()
        val draft = "Design a settings screen"
        model.question.setTextAndPlaceCursorAtEnd(draft)
        model.requestComposerSend(voice = false)
        val offer = requireNotNull(model.draftQuestion.value)
        model.setComposerWebSearch(dev.chungjungsoo.gptmobile.data.model.WebSearchOptions(mode = dev.chungjungsoo.gptmobile.data.model.WebSearchMode.OFF))
        model.chooseDraftQuestion(offer, listOf(0))
        runCurrent()
        assertEquals(draft, model.question.text.toString())
        assertTrue(submissions.isEmpty())
    }

    @Test fun queuedVoiceDraftRequiresTheReviewedLanguageAndPlaybackSettings() = runTest(dispatcher) {
        val queue = mockk<DurablePromptQueue>(relaxed = true)
        val saved = mutableListOf<PendingPromptPayload>()
        every { queue.observe(7) } returns flowOf(emptyList())
        every { queue.gatewayStates } returns MutableStateFlow(emptyMap())
        every { queue.pausedProfiles(7) } returns emptySet()
        coEvery { queue.enqueue(7, any(), capture(saved), any()) } returns Unit
        val model = createViewModel(queue = queue)
        runCurrent()
        val draft = "Include the train schedule"
        model.question.setTextAndPlaceCursorAtEnd(draft)
        model.requestComposerSend(voice = true)
        val first = requireNotNull(model.promptDelivery.value)
        assertTrue(first.canQueue)
        assertFalse(first.canFollowUp)
        model.voiceReplyPolicy = dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePolicy.TRANSLATE_FRENCH
        model.choosePromptDelivery(first, followUp = false)
        runCurrent()
        assertTrue(saved.isEmpty())
        assertEquals(draft, model.question.text.toString())

        model.voiceReplyPolicy = dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePolicy.REPLY_EUROPEAN_PORTUGUESE
        model.requestComposerSend(voice = true)
        val second = requireNotNull(model.promptDelivery.value)
        val playback = requireNotNull(
            dev.chungjungsoo.gptmobile.data.voice.VoicePortuguesePlayback.capture(
                model.voiceReplyPolicy,
                "portuguese-m1",
                dev.chungjungsoo.gptmobile.data.voice.VoiceLanguageOutput.SPOKEN,
                dev.chungjungsoo.gptmobile.data.voice.VoicePortugueseProfile()
            )
        )
        model.voicePortuguesePlayback = playback
        model.choosePromptDelivery(second, followUp = false)
        runCurrent()
        assertTrue(saved.isEmpty())
        assertTrue(submissions.isEmpty())
        assertEquals(draft, model.question.text.toString())
        model.requestComposerSend(voice = true)
        model.choosePromptDelivery(requireNotNull(model.promptDelivery.value), followUp = false)
        runCurrent()
        assertEquals(model.voiceReplyPolicy, saved.single().tools.voiceResponsePolicy)
        assertEquals(playback, saved.single().tools.voicePortuguesePlayback)
        assertEquals(null, saved.single().followUpRunId)
        assertTrue(model.question.text.isEmpty())
    }

    @Test fun changingToTranslationInvalidatesTheVoiceOfferWithoutLosingTheDraft() = runTest(dispatcher) {
        val model = createViewModel()
        runCurrent()
        completePersistedRuns()
        activeRuns.value = emptyMap()
        runCurrent()
        val original = "Design a settings screen"
        model.question.setTextAndPlaceCursorAtEnd(original)
        model.requestComposerSend(voice = true)
        val offer = requireNotNull(model.draftQuestion.value)
        assertTrue(offer.voice)
        model.voiceReplyPolicy = dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePolicy.TRANSLATE_FRENCH
        model.chooseDraftQuestion(offer, listOf(0))
        runCurrent()
        assertTrue(submissions.isEmpty())
        assertEquals(original, model.question.text.toString())
        assertEquals(null, model.draftQuestion.value)
        assertTrue(!model.offerDraftQuestion(voice = true))
    }

    @Test fun replyQuestionRechecksTheAnswerAndDraftBeforeSubmitting() = runTest(dispatcher) {
        val model = createViewModel()
        runCurrent()
        completePersistedRuns()
        val text = "Which phones? Choose one:\n1. Android only — Compare CPU and GPU\n2. iPhones only"
        messages.value = messages.value.map { if (it.platformType == null) it else it.copy(content = text) }
        activeRuns.value = emptyMap()
        runCurrent()
        val latest = model.groupedMessages.value
        val offer = ReplyQuestion(
            latest.userMessages.last(),
            latest.assistantMessages.last().single(),
            requireNotNull(parseChatClarification(text)),
            androidx.compose.runtime.mutableStateOf(true)
        )
        model.question.setTextAndPlaceCursorAtEnd("Keep this draft")
        model.answerClarification(offer, listOf(0))
        assertEquals("Keep this draft", model.question.text.toString())
        model.question.setTextAndPlaceCursorAtEnd("")
        val stale = ReplyQuestion(offer.user, offer.answer.copy(content = "Revised"), offer.prompt, androidx.compose.runtime.mutableStateOf(true))
        model.bindGitHubApprovalPending(true)
        model.answerClarification(offer, listOf(0))
        assertTrue(offer.open)
        assertTrue(!model.canAnswerVoiceQuestion(offer.user))
        model.bindGitHubApprovalPending(false)
        val altered = offer.prompt.copy(question = "A different question?")
        model.answerClarification(ReplyQuestion(offer.user, offer.answer, altered, androidx.compose.runtime.mutableStateOf(true)), listOf(0))
        model.answerClarification(stale, listOf(0))
        model.answerClarification(offer, listOf(0, 1))
        assertTrue(submissions.isEmpty())
        model.answerClarification(offer, listOf(0))
        model.answerClarification(offer, listOf(1))
        runCurrent()
        assertEquals(listOf("For the previous question, I choose Android only"), submissions.map { it.userMessage.content })
    }

    @Test fun choosingQueueRequiresAnExplicitTapAndCannotDispatchTwice() = runTest(dispatcher) {
        val model = createViewModel()
        runCurrent()
        model.question.setTextAndPlaceCursorAtEnd("Save for later")
        model.requestComposerSend(voice = false)
        val choice = requireNotNull(model.promptDelivery.value)
        assertEquals(0, model.queuedPromptCount.value)
        assertEquals("Save for later", model.question.text.toString())
        model.choosePromptDelivery(choice, followUp = false)
        model.choosePromptDelivery(choice, followUp = false)
        assertEquals(null, model.promptDelivery.value)
        // The accepted draft is saved after its Gateway check, not inside the tap.
        runCurrent()
        assertEquals(1, model.queuedPromptCount.value)
        assertTrue(model.question.text.isEmpty())
        completePersistedRuns()
        activeRuns.value = emptyMap()
        runCurrent()
        assertEquals(listOf("Save for later"), submissions.map { it.userMessage.content })
    }

    @Test fun queuedForcedSearchKeepsItsKeywordsWhenTheDraftChangesDuringSave() = runTest(dispatcher) {
        val queue = mockk<DurablePromptQueue>(relaxed = true)
        val accepted = mutableListOf<PendingPromptPayload>()
        val saved = CompletableDeferred<Unit>()
        every { queue.observe(7) } returns flowOf(emptyList())
        every { queue.gatewayStates } returns MutableStateFlow(emptyMap())
        every { queue.pausedProfiles(7) } returns emptySet()
        coEvery { queue.enqueue(7, any(), capture(accepted), any()) } coAnswers { saved.await() }
        val model = createViewModel(queue = queue)
        runCurrent()
        val web = WebSearchOptions(mode = WebSearchMode.SEARCH, query = "library hours")
        model.question.setTextAndPlaceCursorAtEnd("When does it open?")
        model.setComposerWebSearch(web)
        model.requestComposerSend(false)
        model.choosePromptDelivery(requireNotNull(model.promptDelivery.value), followUp = false)
        runCurrent()
        assertEquals(web, accepted.single().tools.webSearch)
        assertEquals(web, model.composerWebSearch.value)
        model.question.setTextAndPlaceCursorAtEnd("A different draft")
        saved.complete(Unit)
        runCurrent()
        assertEquals("A different draft", model.question.text.toString())
        assertEquals(null, model.composerWebSearch.value)
        assertEquals(web, accepted.single().tools.webSearch)
    }

    @Test fun oneFollowUpTargetsOnlyTheLiveRunAndAStaleChoiceLeavesTheDraftIntact() = runTest(dispatcher) {
        val queue = mockk<DurablePromptQueue>(relaxed = true)
        val accepted = mutableListOf<PendingPromptPayload>()
        every { queue.observe(7) } returns flowOf(emptyList())
        every { queue.gatewayStates } returns MutableStateFlow(emptyMap())
        every { queue.pausedProfiles(7) } returns emptySet()
        coEvery { queue.enqueue(7, any(), capture(accepted), any()) } returns Unit
        val model = createViewModel(queue = queue)
        runCurrent()
        model.question.setTextAndPlaceCursorAtEnd("Include a test for the second case")
        model.requestComposerSend(false)
        val offer = requireNotNull(model.promptDelivery.value)
        assertTrue(offer.canFollowUp)
        model.choosePromptDelivery(offer, true)
        model.choosePromptDelivery(offer, false)
        runCurrent()
        assertEquals(activeRuns.value.keys.single(), accepted.single().followUpRunId)
        model.question.setTextAndPlaceCursorAtEnd("Update the validation rules too")
        model.requestComposerSend(false)
        val stale = requireNotNull(model.promptDelivery.value)
        activeRuns.value = emptyMap()
        model.choosePromptDelivery(stale, true)
        runCurrent()
        assertEquals(1, accepted.size)
        assertEquals("Update the validation rules too", model.question.text.toString())
    }

    @Test fun terminalRoomUpdateRejectsALateFollowUpAndQueueStillUsesFifoAfterProgressEnds() = runTest(dispatcher) {
        val queue = mockk<DurablePromptQueue>(relaxed = true)
        val saved = mutableListOf<PendingPromptPayload>()
        every { queue.observe(7) } returns flowOf(emptyList())
        every { queue.gatewayStates } returns MutableStateFlow(emptyMap())
        every { queue.pausedProfiles(7) } returns emptySet()
        coEvery { queue.enqueue(7, any(), capture(saved), any()) } returns Unit
        val model = createViewModel(queue = queue)
        runCurrent()
        val text = "Include the final measurements"
        model.question.setTextAndPlaceCursorAtEnd(text)
        model.requestComposerSend(false)
        val live = requireNotNull(model.promptDelivery.value)
        assertTrue(live.canFollowUp)
        completePersistedRuns()
        runCurrent()
        model.choosePromptDelivery(live, true)
        runCurrent()
        assertTrue(saved.isEmpty())
        assertEquals(text, model.question.text.toString())

        model.requestComposerSend(false)
        val queueOnly = requireNotNull(model.promptDelivery.value)
        assertTrue(queueOnly.canQueue)
        assertFalse(queueOnly.canFollowUp)
        activeRuns.value = emptyMap()
        runCurrent()
        model.choosePromptDelivery(queueOnly, false)
        model.choosePromptDelivery(queueOnly, false)
        runCurrent()
        assertEquals(null, saved.single().followUpRunId)
        assertTrue(submissions.isEmpty())
        assertTrue(model.question.text.isEmpty())
    }

    @Test fun gatewayBindingWhileTheChoiceIsOpenPreservesTheDraftAndOnlyAllowsQueue() = runTest(dispatcher) {
        val queue = mockk<DurablePromptQueue>(relaxed = true)
        val saved = mutableListOf<PendingPromptPayload>()
        every { queue.observe(7) } returns flowOf(emptyList())
        every { queue.gatewayStates } returns MutableStateFlow(emptyMap())
        every { queue.pausedProfiles(7) } returns emptySet()
        coEvery { queue.enqueue(7, any(), capture(saved), any()) } returns Unit
        val model = createViewModel(queue = queue)
        runCurrent()
        val text = "Include examples"
        model.question.setTextAndPlaceCursorAtEnd(text)
        model.requestComposerSend(false)
        val original = requireNotNull(model.promptDelivery.value)
        assertTrue(original.canFollowUp)
        runs.value = runs.value.map { it.copy(gatewayJobId = "remote") }
        runCurrent()
        model.choosePromptDelivery(original, true)
        runCurrent()
        assertTrue(saved.isEmpty())
        assertEquals(text, model.question.text.toString())
        model.requestComposerSend(false)
        val updated = requireNotNull(model.promptDelivery.value)
        assertFalse(updated.canFollowUp)
        assertTrue(updated.canQueue)
    }

    @Test fun changingOrDismissingTheChoiceKeepsTheLatestDraft() = runTest(dispatcher) {
        val model = createViewModel()
        runCurrent()
        model.question.setTextAndPlaceCursorAtEnd("Draft")
        model.requestComposerSend(voice = false)
        val choice = requireNotNull(model.promptDelivery.value)
        model.question.setTextAndPlaceCursorAtEnd("Updated")
        model.choosePromptDelivery(choice, followUp = false)
        model.requestComposerSend(voice = false)
        val updated = requireNotNull(model.promptDelivery.value)
        model.dismissPromptDelivery(updated)
        model.choosePromptDelivery(updated, followUp = false)
        assertEquals("Updated", model.question.text.toString())
        assertEquals(0, model.queuedPromptCount.value)
        assertTrue(submissions.isEmpty())
    }

    @Test fun unavailableSavedFreeProfileKeepsTheDraftAndCreatesNoRunOrQueuedPrompt() = runTest(dispatcher) {
        val model = createViewModel(freeProvider = dev.chungjungsoo.gptmobile.data.model.FreeAiProvider.OPENCODE)
        runCurrent()
        completePersistedRuns()
        activeRuns.value = emptyMap()
        runCurrent()
        send(model, "Keep this draft")
        assertTrue(submissions.isEmpty())
        assertTrue(starts.isEmpty())
        assertEquals(0, model.queuedPromptCount.value)
        assertEquals("Keep this draft", model.question.text.toString())
        assertTrue(model.freeProviderNotice.value!!.contains("removed"))
    }

    @Test
    fun `queue drains when coordinator releases completed run and keeps the current draft`() = runTest(dispatcher) {
        val model = createViewModel()
        runCurrent()
        send(model, "Second prompt")
        send(model, "Third prompt")
        model.question.setTextAndPlaceCursorAtEnd("Unsent draft")
        assertEquals(2, model.queuedPromptCount.value)

        completePersistedRuns()
        runCurrent()
        assertTrue(submissions.isEmpty())
        activeRuns.value = emptyMap()
        runCurrent()

        assertEquals(listOf("Second prompt"), submissions.map { it.userMessage.content })
        assertEquals("Unsent draft", model.question.text.toString())
        assertEquals(1, model.queuedPromptCount.value)
        completePersistedRuns()
        runCurrent()
        activeRuns.value = emptyMap()
        runCurrent()

        assertEquals(listOf("Second prompt", "Third prompt"), submissions.map { it.userMessage.content })
        assertEquals("Unsent draft", model.question.text.toString())
        assertEquals(0, model.queuedPromptCount.value)
    }

    @Test
    fun `queue waits for persisted completion when coordinator finishes first`() = runTest(dispatcher) {
        val model = createViewModel()
        runCurrent()
        send(model, "Follow up")
        activeRuns.value = emptyMap()
        runCurrent()
        assertTrue(submissions.isEmpty())

        completePersistedRuns()
        runCurrent()
        assertEquals(listOf("Follow up"), submissions.map { it.userMessage.content })
        assertEquals(0, model.queuedPromptCount.value)
    }

    @Test
    fun `queue waits until background message grouping catches up`() = runTest(dispatcher) {
        val grouping = PausableDispatcher(dispatcher)
        val model = createViewModel(groupingDispatcher = grouping)
        runCurrent()
        send(model, "Follow up")
        grouping.paused = true
        completePersistedRuns()
        runCurrent()
        activeRuns.value = emptyMap()
        runCurrent()
        assertTrue(submissions.isEmpty())
        assertEquals(1, model.queuedPromptCount.value)

        grouping.resume()
        runCurrent()
        assertEquals(listOf("Follow up"), submissions.map { it.userMessage.content })
        assertEquals(0, model.queuedPromptCount.value)
    }

    @Test
    fun `queued prompt waits through combined synthesis persistence and generation`() = runTest(dispatcher) {
        synthesisCompletionGate = CompletableDeferred()
        val model = createViewModel(combined = true)
        runCurrent()
        send(model, "Follow up")
        completePersistedRuns()
        runCurrent()
        activeRuns.value = emptyMap()
        runCurrent()
        assertTrue(submissions.isEmpty())
        assertTrue(starts.isEmpty())

        synthesisGate.complete(Unit)
        combinedSynthesisStarted.await()
        synthesisMerged.complete(Unit)
        runCurrent()
        assertTrue(submissions.isEmpty())
        assertTrue(starts.single().any { it.runId.startsWith("combined-") })

        synthesisCompletionGate!!.complete(Unit)
        val combinedRunId = starts.single().single().runId
        messages.value = messages.value.map { if (it.currentRunId == combinedRunId) it.copy(content = "Combined response") else it }
        runs.value = runs.value.map { if (it.runId == combinedRunId) it.copy(status = AgentRunStatus.COMPLETED) else it }
        activeRuns.value = emptyMap()
        runCurrent()
        queuedTurnStarted.await()
        runCurrent()
        assertEquals(2, starts.size)
        assertTrue(starts.first().any { it.runId.startsWith("combined-") })
        assertFalse(starts.last().any { it.runId.startsWith("combined-") })
        assertEquals(listOf("Follow up"), submissions.map { it.userMessage.content })
        assertTrue(runs.value.any { it.runId.startsWith("combined-") && it.status == AgentRunStatus.COMPLETED })
    }

    private fun send(model: ChatViewModel, text: String) {
        model.question.setTextAndPlaceCursorAtEnd(text)
        model.askQuestion()
        dispatcher.scheduler.runCurrent()
    }

    @Test
    fun `queue waits while every profile is paused and resumes without losing the draft`() = runTest(dispatcher) {
        val model = createViewModel()
        runCurrent()
        model.togglePlatformDisabled("profile-1")
        send(model, "Queued while paused")
        model.question.setTextAndPlaceCursorAtEnd("Next draft")
        completePersistedRuns()
        activeRuns.value = emptyMap()
        runCurrent()
        assertTrue(submissions.isEmpty())
        assertEquals(1, model.queuedPromptCount.value)
        model.togglePlatformDisabled("profile-1")
        runCurrent()
        assertEquals(listOf("Queued while paused"), submissions.map { it.userMessage.content })
        assertEquals("Next draft", model.question.text.toString())
        assertEquals(0, model.queuedPromptCount.value)
    }

    @Test
    fun `sending during attachment preparation keeps the draft and does not enqueue incomplete content`() = runTest(dispatcher) {
        val model = createViewModel()
        runCurrent()
        val context = ApplicationProvider.getApplicationContext<Application>()
        val file = java.io.File(context.cacheDir, "preparing.txt").apply { writeText("Document content") }
        try {
            model.addSelectedFile(file.absolutePath)
            model.question.setTextAndPlaceCursorAtEnd("Read this document")
            model.askQuestion()
            assertEquals("Read this document", model.question.text.toString())
            assertEquals(0, model.queuedPromptCount.value)
            assertTrue(submissions.isEmpty())
        } finally {
            store.clear()
            file.delete()
        }
    }

    @Test
    fun `adding a profile releases a paused queue only after membership is saved and refreshes its tools`() = runTest(dispatcher) {
        val model = createViewModel(availableProfileCount = 2)
        runCurrent()
        model.availableChatTools.first { it.isNotEmpty() }
        model.togglePlatformDisabled("profile-1")
        send(model, "Waiting for another profile")
        model.question.setTextAndPlaceCursorAtEnd("Unsent draft")
        completePersistedRuns()
        activeRuns.value = emptyMap()
        runCurrent()
        assertTrue(submissions.isEmpty())
        assertTrue(model.availableChatTools.value.none { it.id == "profile-2-tools:search" })

        membershipGate = CompletableDeferred()
        model.setPlatformMembership("profile-2", true)
        runCurrent()
        assertEquals(listOf("profile-1"), model.activePlatformUids.value)
        assertTrue(submissions.isEmpty())
        membershipGate!!.complete(Unit)
        runCurrent()

        assertEquals(listOf("Waiting for another profile"), submissions.map { it.userMessage.content })
        assertEquals(listOf("profile-2"), starts.single().map { it.platform.uid })
        assertEquals(listOf("profile-1", "profile-2"), model.enabledPlatformsInChat)
        assertEquals("Unsent draft", model.question.text.toString())
        // Catalog reads use Dispatchers.IO, which runCurrent does not drain.
        model.availableChatTools.first { tools -> tools.any { it.id == "profile-2-tools:search" } }
        assertEquals(0, model.queuedPromptCount.value)
    }

    @Test
    fun `rapid membership updates use the last selection before starting queued work`() = runTest(dispatcher) {
        val model = createViewModel(availableProfileCount = 3)
        runCurrent()
        model.togglePlatformDisabled("profile-1")
        completePersistedRuns()
        activeRuns.value = emptyMap()
        runCurrent()
        membershipGate = CompletableDeferred()

        model.setPlatformMembership("profile-2", true)
        runCurrent()
        model.setPlatformMembership("profile-3", true)
        model.setPlatformMembership("profile-2", false)
        send(model, "Use the final selection")
        runCurrent()
        assertTrue(submissions.isEmpty())
        membershipGate!!.complete(Unit)
        runCurrent()

        assertEquals(listOf("profile-1", "profile-3"), model.activePlatformUids.value)
        assertEquals(listOf("profile-3"), starts.single().map { it.platform.uid })
        assertTrue(model.availableChatTools.value.none { it.id == "profile-2-tools:search" })
    }

    @Test
    fun `failed membership changes keep the paused queue intact for a successful retry`() = runTest(dispatcher) {
        val model = createViewModel(availableProfileCount = 2)
        runCurrent()
        model.togglePlatformDisabled("profile-1")
        send(model, "Keep this prompt")
        completePersistedRuns()
        activeRuns.value = emptyMap()
        runCurrent()
        failMembershipUpdate = true
        model.setPlatformMembership("profile-2", true)
        runCurrent()

        assertEquals(listOf("profile-1"), model.activePlatformUids.value)
        assertEquals(setOf("profile-1"), model.disabledPlatformUids.value)
        assertEquals(1, model.queuedPromptCount.value)
        assertTrue(submissions.isEmpty())
        failMembershipUpdate = false
        model.setPlatformMembership("profile-2", true)
        runCurrent()

        assertEquals(listOf("Keep this prompt"), submissions.map { it.userMessage.content })
        assertEquals(0, model.queuedPromptCount.value)
    }

    @Test
    fun `pending optional palette persistence cannot delay profile selection or queued membership`() = runTest(dispatcher) {
        val paletteGate = CompletableDeferred<Unit>()
        try {
            val model = createViewModel(availableProfileCount = 2, paletteGate = paletteGate)
            runCurrent()
            model.setPlatformMembership("profile-2", true)
            runCurrent()
            model.selectNextMessageProfile("profile-2")
            assertEquals("profile-2", model.nextMessageProfileUid.value)
            assertEquals(listOf("profile-1", "profile-2"), model.activePlatformUids.value)
            assertFalse(paletteGate.isCompleted)
            send(model, "Selected while colors are pending")
            completePersistedRuns()
            activeRuns.value = emptyMap()
            runCurrent()
            assertEquals(listOf("profile-2"), starts.single().map { it.platform.uid })
        } finally {
            paletteGate.complete(Unit)
        }
    }

    @Test
    fun `durable broadcasts freeze unpaused recipients without changing one-message or fully paused queues`() = runTest(dispatcher) {
        val queue = mockk<DurablePromptQueue>(relaxed = true)
        val saved = mutableListOf<PendingPromptPayload>()
        var paused = emptySet<String>()
        every { queue.observe(7) } returns flowOf(emptyList())
        every { queue.gatewayStates } returns MutableStateFlow(emptyMap())
        every { queue.pausedProfiles(7) } answers { paused }
        every { queue.setPausedProfiles(7, any()) } answers { paused = secondArg() }
        coEvery { queue.enqueue(7, any(), capture(saved), any()) } returns Unit
        val model = createViewModel(queue = queue, availableProfileCount = 2)
        runCurrent()
        model.setPlatformMembership("profile-2", true)
        runCurrent()

        model.togglePlatformDisabled("profile-2")
        model.question.setTextAndPlaceCursorAtEnd("Send only to the unpaused profile")
        model.requestComposerSend(false)
        val offer = requireNotNull(model.promptDelivery.value)
        assertFalse(offer.canFollowUp)
        model.choosePromptDelivery(offer, followUp = false)
        runCurrent()
        assertEquals(listOf("profile-1"), saved.single().profileUids)
        assertEquals(null, saved.single().followUpRunId)

        model.togglePlatformDisabled("profile-2")
        send(model, "Broadcast to both profiles")
        model.selectNextMessageProfile("profile-2")
        send(model, "Send to the selected profile once")
        model.togglePlatformDisabled("profile-1")
        model.togglePlatformDisabled("profile-2")
        send(model, "Wait for the paused profiles")

        val members = listOf("profile-1", "profile-2")
        assertEquals(listOf(listOf("profile-1"), members, listOf("profile-2"), members), saved.map { it.profileUids })
        assertEquals(members, model.activePlatformUids.value)
        assertTrue(submissions.isEmpty())
    }

    @Test
    fun `queued one-message choice snapshots its profile and preserves membership`() = runTest(dispatcher) {
        val model = createViewModel(availableProfileCount = 2)
        runCurrent()
        model.setPlatformMembership("profile-2", true)
        runCurrent()
        model.selectNextMessageProfile("profile-2")
        send(model, "Use this profile once")
        assertEquals(null, model.nextMessageProfileUid.value)
        assertEquals(listOf("profile-1", "profile-2"), model.activePlatformUids.value)
        completePersistedRuns()
        activeRuns.value = emptyMap()
        runCurrent()
        assertEquals(listOf("profile-2"), starts.single().map { it.platform.uid })
        assertEquals(listOf("profile-1", "profile-2"), model.activePlatformUids.value)
    }

    @Test
    fun `removed one-message queue target waits without losing its accepted prompt`() = runTest(dispatcher) {
        val model = createViewModel(availableProfileCount = 2)
        runCurrent()
        model.setPlatformMembership("profile-2", true)
        runCurrent()
        model.selectNextMessageProfile("profile-2")
        send(model, "Wait for my selected profile")
        model.setPlatformMembership("profile-2", false)
        runCurrent()
        completePersistedRuns()
        activeRuns.value = emptyMap()
        runCurrent()
        assertTrue(submissions.isEmpty())
        assertEquals(1, model.queuedPromptCount.value)
        model.setPlatformMembership("profile-2", true)
        runCurrent()
        assertEquals(listOf("profile-2"), starts.single().map { it.platform.uid })
        assertEquals(0, model.queuedPromptCount.value)
    }

    @Test
    fun `one-message choice rejects profiles outside membership and combined mode`() = runTest(dispatcher) {
        val model = createViewModel(availableProfileCount = 2)
        runCurrent()
        model.selectNextMessageProfile("profile-2")
        assertEquals(null, model.nextMessageProfileUid.value)
        val combined = createViewModel(combined = true)
        runCurrent()
        combined.selectNextMessageProfile("profile-1")
        assertEquals(null, combined.nextMessageProfileUid.value)
    }

    private fun completePersistedRuns() {
        messages.value = messages.value.map { message ->
            if (message.platformType != null) message.copy(content = "Finished response") else message
        }
        runs.value = runs.value.map { it.copy(status = AgentRunStatus.COMPLETED) }
    }

    private class PausableDispatcher(private val delegate: CoroutineDispatcher) : CoroutineDispatcher() {
        var paused = false
        private val pending = ArrayDeque<Pair<CoroutineContext, Runnable>>()
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (paused) pending.addLast(context to block) else delegate.dispatch(context, block)
        }
        fun resume() {
            paused = false
            while (pending.isNotEmpty()) {
                val (context, block) = pending.removeFirst()
                delegate.dispatch(context, block)
            }
        }
    }

    private fun createViewModel(queue: DurablePromptQueue? = null, combined: Boolean = false, availableProfileCount: Int = if (combined) 2 else 1, groupingDispatcher: CoroutineDispatcher = dispatcher, paletteGate: CompletableDeferred<Unit>? = null, freeProvider: dev.chungjungsoo.gptmobile.data.model.FreeAiProvider? = null, state: SavedStateHandle = SavedStateHandle()): ChatViewModel {
        val profiles = (1..availableProfileCount).map { index ->
            PlatformV2(
                uid = "profile-$index",
                name = "Profile $index",
                enabled = true,
                compatibleType = ClientType.OPENROUTER,
                apiUrl = "https://openrouter.ai/api/v1",
                model = "model-$index"
            ).let { profile ->
                if (freeProvider?.isRetired == true) {
                    // Model an existing saved route; retired providers cannot create a new one.
                    profile.copy(compatibleType = ClientType.FREE, apiUrl = freeProvider.apiUrl, model = freeProvider.model)
                } else {
                    freeProvider?.applyTo(profile) ?: profile
                }
            }
        }
        val members = profiles.take(if (combined) 2 else 1)
        val room = ChatRoomV2(
            id = 7,
            title = "Queue test",
            enabledPlatform = members.map { it.uid },
            activePlatform = members.map { it.uid },
            conversationMode = if (combined) ConversationMode.COMBINED else ConversationMode.STANDARD
        )
        messages.value = listOf(MessageV2(id = 1, chatId = 7, content = "First prompt", platformType = null)) + members.mapIndexed { index, profile ->
            MessageV2(id = index + 2, chatId = 7, content = "", platformType = profile.uid, currentRunId = "first-$index")
        }
        runs.value = members.mapIndexed { index, profile ->
            AgentRun("first-$index", 7, 1, index + 2, profile.uid, profile.compatibleType.name, profile.model, AgentRunStatus.RUNNING)
        }
        activeRuns.value = runs.value.associate { it.runId to ActiveAgentRun(it.runId, 7, it.profileUid, it.assistantMessageId) }
        val repository = mockk<ChatRepository>(relaxed = true)
        every { repository.observeMessagesV2(7) } returns messages
        every { repository.observeMessageWindow(7, any()) } returns messages
        every { repository.observeTurnCount(7) } returns messages.map { rows -> rows.count { it.platformType == null } }
        every { repository.observeAgentRuns(7) } returns runs
        every { repository.observeProviderWaitDeadlines(7) } returns flowOf(emptyList())
        every { repository.observeToolEvents(7) } returns flowOf(emptyList())
        coEvery { repository.fetchChatRoom(7) } returns room
        coEvery { repository.fetchMessageReferencesV2(7) } answers { messages.value }
        coEvery { repository.fetchMessagesV2(7) } answers { messages.value }
        coEvery { repository.fetchChatPlatformModels(7) } returns profiles.associate { it.uid to it.model }
        // This queue fixture uses a pass-through planner; relaxed context mocks cannot be serialized.
        coEvery { repository.prepareCombinedTurn(any(), any(), any(), any(), any()) } answers {
            firstArg<CombinedExecutionContext>()
        }
        coEvery { repository.updateChatPlatforms(any(), any()) } coAnswers {
            membershipGate?.await()
            check(!failMembershipUpdate) { "Database unavailable" }
            val current = firstArg<ChatRoomV2>()
            val active = secondArg<List<String>>()
            current.copy(enabledPlatform = (current.enabledPlatform + active).distinct(), activePlatform = active)
        }
        coEvery { repository.persistAgentTurn(any()) } answers {
            val request = firstArg<PersistAgentTurnRequest>()
            submissions += request
            val user = request.userMessage.copy(id = nextId++, chatId = 7)
            val assistants = request.runs.map { draft ->
                MessageV2(id = nextId++, chatId = 7, content = "", platformType = draft.profileUid, currentRunId = draft.runId)
            }
            val persistedRuns = request.runs.zip(assistants).map { (draft, message) ->
                AgentRun(draft.runId, 7, user.id, message.id, draft.profileUid, draft.providerSnapshot, draft.modelSnapshot)
            }
            messages.value = messages.value + user + assistants
            runs.value = runs.value + persistedRuns
            PersistAgentTurnResult(request.chatRoom, user, assistants, persistedRuns)
        }
        coEvery { repository.persistAgentRetry(any()) } coAnswers {
            val request = firstArg<PersistAgentRetryRequest>()
            synthesisGate.await()
            val assistant = request.assistantMessage.copy(currentRunId = request.run.runId, content = "")
            val run = AgentRun(request.run.runId, 7, request.userMessage.id, assistant.id, request.run.profileUid, request.run.providerSnapshot, request.run.modelSnapshot)
            messages.value = messages.value.map { if (it.id == assistant.id) assistant else it }
            runs.value = runs.value + run
            PersistAgentRetryResult(assistant, run)
        }
        coEvery { repository.updateAgentMessage(any()) } coAnswers {
            val updated = firstArg<MessageV2>()
            messages.value = messages.value.map { if (it.id == updated.id) updated else it }
            if (updated.currentRunId?.startsWith("combined-") == true) synthesisMerged.complete(Unit)
        }
        coEvery { repository.finishQueuedAgentRun(any(), any(), any(), any()) } coAnswers {
            val id = firstArg<String>()
            if (id.startsWith("combined-")) synthesisCompletionGate?.await()
            runs.value = runs.value.map { if (it.runId == id) it.copy(status = AgentRunStatus.COMPLETED) else it }
            true
        }
        val settings = mockk<SettingRepository>(relaxed = true)
        coEvery { settings.fetchPlatformV2s() } returns profiles
        coEvery { settings.getFeatureSettings() } returns AppFeatureSettings()
        if (paletteGate != null) {
            coEvery { settings.mutateFeatureSettings(any()) } coAnswers {
                paletteGate.await()
                firstArg<(AppFeatureSettings) -> AppFeatureSettings>()(AppFeatureSettings())
            }
        }
        every { settings.observeDebugMode() } returns flowOf(false)
        every { settings.observeFeatureSettings() } returns flowOf(AppFeatureSettings(automaticConversationTitles = false))
        val coordinator = mockk<AgentRunCoordinator>(relaxed = true)
        coEvery { coordinator.gatewayConversationWriteBlocker(any()) } returns null
        coEvery { coordinator.gatewayOwnsConversation(any()) } returns false
        coEvery { coordinator.gatewayOwnsRequest(any()) } returns false
        coEvery { coordinator.withChatGate(any<Int>(), any<suspend () -> ChatRoomV2>()) } coAnswers { secondArg<suspend () -> ChatRoomV2>().invoke() }
        every { coordinator.activeRuns } returns activeRuns
        every { coordinator.streamMessages } returns MutableStateFlow(emptyMap())
        every { coordinator.notices } returns MutableSharedFlow<AgentRunNotice>()
        every { coordinator.start(any()) } answers {
            val requests = firstArg<List<AgentRunRequest>>()
            starts += requests
            activeRuns.value = activeRuns.value + requests.associate { it.runId to ActiveAgentRun(it.runId, 7, it.platform.uid) }
            if (requests.any { it.runId.startsWith("combined-") }) {
                combinedSynthesisStarted.complete(Unit)
            } else {
                queuedTurnStarted.complete(Unit)
            }
        }
        val localModels = mockk<LocalModelRepository>(relaxed = true)
        every { localModels.observeAll() } returns flowOf(emptyList())
        val catalog = mockk<ModelCatalogRepository>(relaxed = true)
        coEvery { catalog.getCachedVisibleEntries() } returns emptyList()
        val tools = mockk<ToolConnectionRepository>(relaxed = true)
        coEvery { tools.getAllConnections() } returns listOf(
            ToolConnection("profile-2-tools", "research", "Research", ToolConnectionType.MCP, "https://example.com/mcp", ToolConnectionAuthType.NONE, null, null)
        )
        coEvery { tools.listBindingsByProfile("profile-2") } returns listOf(
            AgentToolBinding("binding", "profile-2", "profile-2-tools", "search")
        )
        val completions = mockk<dev.chungjungsoo.gptmobile.data.chat.GenerationCompletionStore>(relaxed = true)
        every { completions.items } returns MutableStateFlow(emptyList())
        return ChatViewModel(
            savedStateHandle = state.apply {
                this["chatRoomId"] = 7
                this["enabledPlatforms"] = members.joinToString(",") { it.uid }
            },
            context = ApplicationProvider.getApplicationContext(),
            chatRepository = repository,
            settingRepository = settings,
            delegationRecoveryInteractions = dev.chungjungsoo.gptmobile.data.agent.tool.DelegationRecoveryInteractions(mockk(relaxed = true)),
            attachmentUploadCoordinator = mockk(relaxed = true),
            agentRunCoordinator = coordinator,
            toolConnectionRepository = tools,
            localModelRepository = localModels,
            modelCatalogRepository = catalog,
            freeModelToolConsentStore = dev.chungjungsoo.gptmobile.data.permissions.FreeModelToolConsentStore(
                ApplicationProvider.getApplicationContext()
            ),
            conversationReadStateStore = dev.chungjungsoo.gptmobile.data.chat.ConversationReadStateStore(completions),
            generationCompletionStore = completions,
            conversationExitWork = mockk(relaxed = true),
            durablePromptQueue = queue,
            messageGroupingDispatcher = groupingDispatcher
        ).also { store.put("chat", it) }
    }
}
