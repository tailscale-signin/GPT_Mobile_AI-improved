package dev.chungjungsoo.gptmobile.data.preview

import dev.chungjungsoo.gptmobile.data.agent.interruptedConversationReport
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEventStatus
import dev.chungjungsoo.gptmobile.data.preview.PreviewFixtures.answer
import dev.chungjungsoo.gptmobile.data.preview.PreviewFixtures.event
import dev.chungjungsoo.gptmobile.data.preview.PreviewFixtures.finding
import dev.chungjungsoo.gptmobile.data.preview.PreviewFixtures.input
import dev.chungjungsoo.gptmobile.data.preview.PreviewFixtures.note
import dev.chungjungsoo.gptmobile.data.preview.PreviewFixtures.project
import dev.chungjungsoo.gptmobile.data.preview.PreviewFixtures.tool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewNotesTest {
    private val opening = note("Starting on “Compare three phones for travel” I’ll gather the options first, then compare them.", PreviewNotes.OPENING_ID)

    @Test fun theOpeningNamesTheRequestInTwoToFiveLines() {
        for (request in listOf("Is Hulk Hogan dead?", "Fix the crash in the login screen", "Compare the best three phones for travel " + "and battery life ".repeat(40))) {
            val text = requireNotNull(PreviewNotes.opening(request))
            assertTrue(text, text.startsWith("Starting on “" + request.take(20)))
            assertTrue("${text.length} characters", text.length in 60..PreviewSummaryEngine.MAXIMUM_CHARACTERS)
        }
        assertTrue(requireNotNull(PreviewNotes.opening("Fix this bug in the parser ```val secret = 1```")).let { "secret" !in it && "cause" in it })
    }

    @Test fun greetingsAndTinyMessagesNeedNoOpening() {
        for (request in listOf("", "Hello", "Thanks!", "ok then")) assertNull(request, PreviewNotes.opening(request))
    }

    @Test fun theOpeningIsThereBeforeAnyTaskAndIsNeverAStep() {
        val feed = project(input(timeline = listOf(opening), active = true))
        assertEquals(opening.content, feed.opening?.text)
        assertEquals("Thinking", feed.groups.single().headline)
        assertTrue(feed.groups.single().activities.isEmpty())
        val worked = project(input(listOf(event(1, "web_search")), listOf(opening, tool(1), answer("Done."))))
        assertEquals("It stays above the work after the answer", feed.opening, worked.opening)
        assertEquals(1, worked.groups.single().activities.size)
    }

    @Test fun aPlainReplyKeepsNoOpening() {
        assertNull(project(input(timeline = listOf(opening, answer("Yes.")), active = true).copy(answerVisible = true)).opening)
        assertNull(project(input(timeline = listOf(opening, answer("Yes.")))).opening)
    }

    @Test fun theModelsOwnFirstIntentionServesAsTheOpening() {
        val timeline = listOf(finding("I’ll compare the failing jobs with the last good run. I’ll start with the newest log."), tool(1))
        val feed = project(input(listOf(event(1, "github_ci")), timeline))
        assertEquals("I’ll compare the failing jobs with the last good run. I’ll start with the newest log.", feed.opening?.text)
        assertEquals(1, feed.groups.single().activities.size)
    }

    @Test fun aSummaryFollowsTheTaskThatHoldsItsStepAndNeverMovesAnything() {
        val events = listOf(event(1, "web_search"), event(2, "read_url"), event(3, "web_search"), event(4, "read_url", status = ToolEventStatus.RUNNING))
        val steps = events.map { tool(it.sequence) }
        val text = "Two phones support both networks. The cheaper one has the longer battery life."
        val before = project(input(events, steps, active = true)).groups
        // It can arrive after the next task has already started.
        val after = project(input(events, steps + note(text, PreviewNotes.summaryId(3)), active = true)).groups
        assertEquals(before.map { it.id }, after.map { it.id })
        assertEquals(before.map { it.activities }, after.map { it.activities })
        assertEquals(listOf(null, null, text, null), after.map { it.summary?.text })
    }

    @Test fun aSummaryThatTheAnswerRepeatsIsNotShownTwice() {
        val text = "Two phones support both networks. The cheaper one has the longer battery life."
        val saved = input(listOf(event(1, "web_search")), listOf(tool(1), note(text, PreviewNotes.summaryId(1))))
        assertNotNull(project(saved).groups.single().summary)
        assertNull(project(saved.copy(answer = "## Result\n\n$text\n\nBuy the cheaper one.")).groups.single().summary)
    }

    @Test fun privateValuesNeverReachTheOpeningOrASummary() {
        val timeline = listOf(note("Starting on “Write to Marisol Vega today” I’ll draft it first.", PreviewNotes.OPENING_ID), tool(1), note("Marisol Vega answered the first message. The second one is still open.", PreviewNotes.summaryId(1)))
        val feed = project(input(listOf(event(1, "web_search")), timeline).copy(privateValues = listOf("Marisol Vega")))
        assertFalse(feed.toString().contains("Marisol Vega"))
    }

    @Test fun anInterruptedAnswerReportsProgressAndNotTheOpening() {
        assertFalse(interruptedConversationReport(listOf(opening)).contains("Starting on"))
    }
}
