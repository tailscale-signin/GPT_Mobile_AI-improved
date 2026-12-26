package dev.chungjungsoo.gptmobile.data.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TimelinePanelsTest {
    private val request = "History of the mission"
    private fun data(size: Int) = AnswerDataset(
        1,
        "timeline",
        "Mission",
        listOf("Date", "Event"),
        (1..size).map { listOf("Year $it", "Event $it") },
        notes = (1..size).map { "Note $it" },
        units = (1..size).map { "U$it" },
        sources = listOf(AnswerDatasetSource("Record", "https://example.org/log"))
    )

    @Test fun supportedJsonTimelinesMeetTheRequestWithoutASecondWriterPass() {
        val prompt = "Give me a timeline of Apollo missions."
        val json = Json.encodeToString(AnswerDataset.serializer(), data(2))
        for (language in listOf("json", "")) {
            val text = "```$language\n$json\n```"
            assertEquals(data(2), VisualFenceAdapter.parse(language, json))
            assertTrue(AnswerVisualCompletion.failures(prompt, text).isEmpty())
            assertEquals(listOf("REQUESTED_TIMELINE_MISSING"), AnswerVisualCompletion.failures(prompt, text.replace(json, "{}")))
            assertEquals(listOf("REQUESTED_GRAPH_MISSING"), AnswerVisualCompletion.failures("Show a graph of these results", text))
        }
    }

    @Test fun standaloneVisualsCountOnlyForTheRequestedKind() {
        val prompt = "Give me a timeline of Apollo missions."
        val graph = "Show a graph of these results"
        val timeline = Json.encodeToString(AnswerDataset.serializer(), data(2))
        val bars = """{"type":"bar","data":{"labels":["A","B"],"datasets":[{"data":[1,2]}]}}"""
        assertTrue(AnswerVisualCompletion.failures(prompt, "  $timeline\n").isEmpty())
        assertTrue(AnswerVisualCompletion.failures(prompt, "<!-- chat_subject: Apollo missions -->\n$timeline").isEmpty())
        assertTrue(AnswerVisualCompletion.failures(graph, bars).isEmpty())
        assertEquals(listOf("REQUESTED_TIMELINE_MISSING"), AnswerVisualCompletion.failures(prompt, bars))
        assertEquals(listOf("REQUESTED_GRAPH_MISSING"), AnswerVisualCompletion.failures(graph, timeline))
        assertEquals(listOf("REQUESTED_TIMELINE_MISSING"), AnswerVisualCompletion.failures(prompt, "{}"))
        assertEquals(listOf("REQUESTED_TIMELINE_MISSING"), AnswerVisualCompletion.failures(prompt, "Example $timeline"))
    }

    @Test fun explicitFormatsSuppressTimelineHintsAndCompletionRepairs() {
        for (format in listOf("in plain text, without visuals", "as a Markdown table", "without any visuals", "in CSV", "as a numbered list")) {
            val prompt = "Give me a timeline of Apollo missions $format."
            assertFalse(prompt, TimelinePanels.required(prompt))
            assertEquals(prompt, "", AdaptiveAnswerLayout.instruction(prompt))
            assertTrue(prompt, AnswerVisualCompletion.failures(prompt, "1968 Apollo 8. 1969 Apollo 11.").isEmpty())
        }
        assertTrue(TimelinePanels.required("Give me a timeline of Apollo missions."))
    }

    @Test fun promptAndRendererAgreeAndNoSingleRowIsStranded() {
        val prompt = AdaptiveAnswerLayout.instruction(request)
        assertTrue(prompt.contains("2 to 12") && prompt.contains("80") && prompt.contains("200") && prompt.contains("4 to 6"))
        for (size in listOf(13, 19, 24, 25, 38, 96)) {
            val dataset = data(size)
            val original = Json.encodeToString(AnswerDataset.serializer(), dataset)
            assertNull(AnswerDataset.parse(original))
            val draft = "Introduction.\n```gptmobile-visual\n$original\n```\nConclusion."
            val result = requireNotNull(TimelinePanels.repair(request, draft))
            assertFalse(result.omitted)
            assertTrue(result.text.startsWith("Introduction.\n") && result.text.endsWith("\nConclusion."))
            val panels = mutableListOf<AnswerDataset>()
            AnswerDatasetProjection.scan(result.text) { _, _, first, last ->
                panels += requireNotNull(AnswerDataset.parse(result.text.substring(first, last)))
            }
            assertTrue(panels.all { it.rows.size in 2..12 && it.sources == dataset.sources })
            assertEquals(dataset.rows, panels.flatMap { it.rows })
            assertEquals(dataset.notes, panels.flatMap { it.notes })
            assertEquals(dataset.units, panels.flatMap { it.units })
            assertEquals(dataset.rowSources, panels.flatMap { it.rowSources })
            assertTrue(AnswerVisualCompletion.failures("Give me a timeline", result.text).isEmpty())
            assertNull(TimelinePanels.repair(request, result.text))
        }
    }

    @Test fun onlyOneMissingArrayTerminatorMayBeRestored() {
        val raw = Json.encodeToString(AnswerDataset.serializer(), data(19).copy(notes = emptyList(), units = emptyList(), sources = emptyList(), rowSources = emptyList()))
        val broken = "```gpt-ui\n${raw.dropLast(2)}}\n```"
        assertEquals(2, AnswerDatasetProjection.visualRanges(requireNotNull(TimelinePanels.repair(request, broken)).text).size)
        assertNull(TimelinePanels.repair(request, broken.replace("gpt-ui", "json")))
        assertNull(TimelinePanels.repair(request, "~~~~markdown\n$broken\n~~~~"))
        assertNull(TimelinePanels.repair(request, broken.replace("Event 1", "x".repeat(201))))
        assertNull(TimelinePanels.repair(request, "```gpt-ui\n${"[".repeat(20000)}}\n```"))
    }

    @Test fun preserveRequiredAndUnclosedContent() {
        val prose = "The launch was postponed because the vehicle required more testing. A successful launch followed in spring."
        val text = "$prose\n```gpt-ui\n{}\n```\nAfter."
        assertTrue(requireNotNull(TimelinePanels.repair(request, text)).omitted)
        assertNull(TimelinePanels.repair("Give a timeline", text))
        assertNull(TimelinePanels.repair(request, text.substringBeforeLast("```")))
        assertTrue("REQUESTED_TIMELINE_MISSING" in AnswerVisualCompletion.failures("Give a timeline", prose))
        assertTrue(AnswerVisualCompletion.failures("What is a timeline?", prose).isEmpty())
        assertTrue(TimelinePanels.required("Give me a timeline without pictures."))
        assertFalse(TimelinePanels.required("Do not show a timeline."))
        assertFalse(TimelinePanels.required("Explain without a timeline."))
    }
}
