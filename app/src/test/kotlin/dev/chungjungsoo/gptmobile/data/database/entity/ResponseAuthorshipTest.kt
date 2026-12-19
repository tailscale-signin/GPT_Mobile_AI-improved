package dev.chungjungsoo.gptmobile.data.database.entity

import dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ResponseAuthorshipTest {
    private val gateway = ResponseSource(ResponseTransport.GATEWAY, gatewayVerified = true)
    private fun text(origin: OutputOrigin, source: ResponseSource? = gateway) = AssistantTimelineItem(AssistantTimelineItemType.TEXT, "answer", responseSource = source, outputLineage = OutputLineage(origin, "invocation".takeIf { origin == OutputOrigin.MODEL_TEXT }))

    @Test fun applicationReportAfterGatewayInferenceDoesNotBecomeAiAuthorship() {
        val timeline = listOf(text(OutputOrigin.APPLICATION_REPORT))
        assertEquals("Application report · Gateway used", timeline.responseAuthorshipLabel())
        assertEquals(OutputOrigin.APPLICATION_REPORT, timeline.uniformOutputOrigin())
        val restored = Json.decodeFromString<List<AssistantTimelineItem>>(Json.encodeToString(timeline))
        assertEquals(timeline, restored)
        assertEquals("Application report · Gateway used", restored.responseAuthorshipLabel())
    }

    @Test fun mixedAndUnknownHistoryCannotAcquireOneModelsAuthorship() {
        assertEquals("Mixed response · Gateway used", listOf(text(OutputOrigin.MODEL_TEXT), text(OutputOrigin.APPLICATION_REPORT)).responseAuthorshipLabel())
        assertNull(listOf(text(OutputOrigin.MODEL_TEXT), text(OutputOrigin.APPLICATION_REPORT)).uniformOutputOrigin())
        assertNull(listOf(text(OutputOrigin.UNKNOWN, null)).responseAuthorshipLabel())
    }

    @Test fun applicationTailPreservesEarlierModelLineage() {
        val original = text(OutputOrigin.MODEL_TEXT)
        val result = listOf(original).appendChronologicalText("The operation stopped.")
        assertEquals(2, result.size)
        assertEquals(original, result.first())
        assertEquals(OutputOrigin.APPLICATION_REPORT, result.last().outputLineage?.origin)
        assertEquals(gateway, result.last().responseSource)
    }

    @Test fun exactReplayPreservesOriginalAuthorshipWithoutClaimingNewGeneration() {
        val original = text(OutputOrigin.MODEL_TEXT)
        val retained = original.copy(outputLineage = OutputLineage(OutputOrigin.RETAINED_CONTENT), retainedOutputLineage = original.outputLineage)
        val restored = Json.decodeFromString<List<AssistantTimelineItem>>(Json.encodeToString(listOf(retained)))
        assertEquals(OutputOrigin.RETAINED_CONTENT, restored.single().outputLineage?.origin)
        assertEquals(OutputOrigin.MODEL_TEXT, restored.single().authorshipOrigin())
        assertEquals("AI response · Gateway used", restored.responseAuthorshipLabel())
    }
}
