package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.agent.COMBINED_RECOVERY_MARKER
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.ConversationMode
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.model.QuestionFrequency
import dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Exercise the same preference, ownership and answer builders used by the composer for each route. */
@RunWith(Parameterized::class)
class ClarificationRoutesTest(private val route: String, private val effort: IntelligenceEffort) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0} / {1}")
        fun cases(): List<Array<Any>> =
            listOf("Single", "Multi", "Combined", "GitHub", "Research", "Gateway", "Voice", "Private", "Temporary").flatMap { route ->
                IntelligenceEffort.entries.take(6).map { effort -> arrayOf<Any>(route, effort) }
            }
    }

    @Test fun choicesReachTheRightTurnAndSuppressRepeatedQuestions() {
        val combined = route == "Combined"
        val voice = route == "Voice"
        val multi = route == "Multi"
        val room = ChatRoomV2(
            id = 17,
            title = route,
            enabledPlatform = if (multi || combined) listOf("a", "b") else listOf("a"),
            conversationMode = when (route) {
                "Combined" -> ConversationMode.COMBINED
                "Gateway" -> ConversationMode.GATEWAY
                else -> ConversationMode.STANDARD
            },
            privacyModeEnabled = route == "Private",
            isTemporary = route == "Temporary"
        )
        assertEquals(route in setOf("Private", "Temporary"), room.ephemeralQuestions())
        val draft = when (route) {
            "Research" -> "Research the fastest smartphones"
            "GitHub" -> "Review this repository"
            else -> "Design a settings screen"
        }
        val guidance = QuestionFrequency.MORE.instruction(8192, draft, effort, voice)
        assertTrue(guidance.contains("Choose one:"))
        assertTrue(guidance.contains("Select one or more:"))
        assertEquals(voice, guidance.contains("spoken question"))
        assertEquals(!voice, guidance.contains("Select up to 2:"))
        assertEquals(!voice, guidance.contains("Select 2–3:"))
        val preference = requireNotNull(draftClarification(draft, QuestionFrequency.MORE, true, route == "GitHub", route == "Research"))
        val selection = if (preference.prompt.multiple) listOf(1, 0) else listOf(1)
        val chosen = requireNotNull(preference.prompt.choiceText(selection, "Keep it concise"))
        val request = "$draft\n\n${preference.field}: $chosen"
        assertFalse(QuestionFrequency.MORE.instruction(8192, request, effort, voice).contains("Choose one:"))
        assertNull(draftClarification(request, QuestionFrequency.MORE, true, route == "GitHub", route == "Research"))

        val timeline = if (voice) listOf(AssistantTimelineItem(AssistantTimelineItemType.NOTICE, voiceResponsePolicy = VoiceResponsePolicy.RESPONSIVE)) else emptyList()
        val user = MessageV2(id = 1, chatId = room.id, platformType = null, content = draft, timeline = timeline)
        val body = "Which details? Select one or more:\n1. CPU\n2. Battery"
        val text = when (route) {
            "Combined" -> "$body\n\n$COMBINED_RECOVERY_MARKER\nWhich hidden question? Choose one:\n1. Hide\n2. Skip"
            "Voice" -> "Which details? Choose one:\n1. CPU\n2. Battery"
            else -> "<!-- chat_subject: Devices -->\n\n$body"
        }
        val uid = if (multi || combined) "b" else "a"
        val runId = if (combined) "combined-synthesis:run" else "run"
        val reply = MessageV2(id = 3, chatId = room.id, platformType = uid, linkedMessageId = 1, content = text, currentRunId = runId, ownershipFence = 7)
        val other = reply.copy(id = 2, platformType = "a", currentRunId = null, content = "Which details? Choose one:\n1. Unrelated\n2. Earlier")
        val rows = if (multi || combined) listOf(other, reply) else listOf(reply)
        val run = AgentRun(runId, room.id, 1, 3, uid, "api", "model", AgentRunStatus.COMPLETED, gatewayJobId = "job".takeIf { route == "Gateway" }, ownershipFence = 7)
        val tab = if (multi) 1 else 0
        val owner = requireNotNull(clarificationSource(user, rows, tab, combined, mapOf(runId to run)))
        assertEquals(reply, owner)
        assertTrue(room.acceptsClarification(owner, room.activePlatform, emptySet(), null))
        assertFalse(room.acceptsClarification(owner, room.activePlatform, room.activePlatform.toSet(), null))
        if (multi) assertFalse(room.acceptsClarification(owner, room.activePlatform, emptySet(), "a"))
        if (combined) assertFalse(room.acceptsClarification(other, room.activePlatform, emptySet(), null))
        val question = requireNotNull(actionableClarification(owner.content, combined))
        assertEquals(listOf("CPU", "Battery"), question.options.map { it.label })
        val answer = requireNotNull(question.answerText(if (voice) listOf(1) else listOf(1, 0), "Latest results"))
        assertEquals(if (voice) "For the previous question, I choose Battery\nLatest results" else "For the previous question, I choose CPU, Battery\nLatest results", answer)
        val range = requireNotNull(actionableClarification("Which details? Choose 2–3:\n1. Price\n2. Battery\n3. Speed\n4. Camera", combined))
        assertNull(range.answerText(listOf(0)))
        assertNull(range.answerText(listOf(0, 1, 2, 3)))
        assertEquals("For the previous question, I choose Price, Battery, Camera", range.answerText(listOf(3, 1, 0)))
        val priorities = requireNotNull(actionableClarification("Which priorities? Choose exactly two:\n1. Price\n2. Battery\n3. Speed", combined))
        assertNull(priorities.answerText(listOf(1)))
        assertNull(priorities.answerText(listOf(0, 1, 2)))
        assertEquals("For the previous question, I choose Price, Speed", priorities.answerText(listOf(2, 0)))
        if (route == "Research") {
            val offer = ReplyQuestion(user, owner, question, androidx.compose.runtime.mutableStateOf(true))
            val brief = requireNotNull(offer.researchBrief(listOf(1), "Latest results"))
            assertEquals("$draft\n\nResearch preference: Battery\nLatest results", brief)
            assertTrue(QuestionFrequency.MORE.instruction(8192, brief, effort).contains("Do not repeat"))
        }
        assertTrue(QuestionFrequency.MORE.instruction(8192, answer, effort, voice).contains("Do not repeat"))
        assertNull(clarificationSource(user, rows, tab, combined, mapOf(runId to run.copy(status = AgentRunStatus.WAITING_FOR_APPROVAL))))
        assertNull(clarificationSource(user, rows, tab, combined, mapOf(runId to run.copy(ownershipFence = 8))))
        if (voice) {
            val translated = user.copy(timeline = listOf(timeline.single().copy(voiceResponsePolicy = VoiceResponsePolicy.TRANSLATE_FRENCH)))
            assertNull(clarificationSource(translated, rows, tab, combined, mapOf(runId to run)))
        }
    }
}
