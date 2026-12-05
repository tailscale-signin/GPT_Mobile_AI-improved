package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.database.entity.AssistantRevision
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import dev.chungjungsoo.gptmobile.data.diagnostics.outputFingerprint
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantOutputProvenanceTest {
    @Test fun applicationReportExportAndClipboardRetainOriginWithoutInventingProviderTiming() {
        val message = message("## Result\n\nSaved evidence.", OutputOrigin.APPLICATION_REPORT)
        val exported = assistantExportDocument(message, ChatExportFormat.MARKDOWN)
        assertTrue(exported.startsWith("Application report\n\n"))
        assertTrue(exported.contains("\"origin\":\"APPLICATION_REPORT\""))
        assertFalse(exported.contains("invocation_id"))
        val copied = assistantOutputProvenance(message, message.content)
        assertEquals("Application report", copied.label)
        assertTrue(copied.clipboardMetadata().values.single().contains("APPLICATION_REPORT"))
        assertEquals(JsonPrimitive(outputFingerprint(message.content).sha256), copied.metadata["output_sha256"])
        assertTrue(copied.metadata.toString().contains("No latency"))
    }

    @Test fun historicalExportUsesItsOwnRunAndDoesNotBorrowLiveInvocationOrFence() {
        val old = message("Selected report", OutputOrigin.APPLICATION_REPORT)
        val live = message("Live answer", OutputOrigin.MODEL_TEXT, "live-invocation").copy(
            currentRunId = "live-run",
            ownershipFence = 99,
            activeRevisionIndex = 0,
            revisions = listOf(AssistantRevision(old.content, createdAt = 1, runId = "old-run", timeline = old.timeline))
        )
        val provenance = assistantOutputProvenance(live, "Selected report")
        assertEquals(JsonPrimitive("old-run"), provenance.metadata["run_id"])
        assertNull(provenance.metadata["ownership_fence"])
        assertFalse(provenance.metadata.toString().contains("live-invocation"))
        assertFalse(assistantExportDocument(live, ChatExportFormat.PLAIN_TEXT).contains("Live answer"))
    }

    @Test fun retainedModelAuthorshipDoesNotBecomeANewModelInvocation() {
        val message = message("Saved model answer", OutputOrigin.RETAINED_CONTENT).let {
            it.copy(timeline = listOf(it.timeline.single().copy(retainedOutputLineage = OutputLineage(OutputOrigin.MODEL_TEXT, "original-invocation"))))
        }
        val part = assistantOutputProvenance(message, message.content).metadata.getValue("parts").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive("RETAINED_CONTENT"), part["origin"])
        assertEquals(JsonPrimitive("MODEL_TEXT"), part["authorship_origin"])
        assertEquals(JsonPrimitive("original-invocation"), part["retained_invocation_id"])
        assertNull(part["invocation_id"])
    }

    @Test fun mismatchedTimelineOrCopiedSourceRemainsUnattributed() {
        val original = message("Recorded answer", OutputOrigin.MODEL_TEXT, "invocation")
        for ((message, text) in listOf(original to "Another contributor's text", original.copy(content = "Replacement") to "Replacement")) {
            val provenance = assistantOutputProvenance(message, text)
            assertEquals("Response · origin not recorded", provenance.label)
            assertEquals(JsonPrimitive(false), provenance.metadata["lineage_complete"])
            assertNull(provenance.metadata["run_id"])
            assertTrue(provenance.metadata.getValue("parts").jsonArray.isEmpty())
        }
    }

    @Test fun mixedPartsRemainDistinctAndLargeLineageIsExplicitlyBounded() {
        val parts = List(40) { index ->
            AssistantTimelineItem(AssistantTimelineItemType.TEXT, "part$index ", outputLineage = OutputLineage(if (index % 2 == 0) OutputOrigin.MODEL_TEXT else OutputOrigin.APPLICATION_REPORT, "invocation-$index".takeIf { index % 2 == 0 }))
        }
        val message = MessageV2(content = parts.joinToString("") { it.content }, platformType = "p", currentRunId = "run", timeline = parts)
        val provenance = assistantOutputProvenance(message, message.content)
        assertEquals("Mixed response", provenance.label)
        assertEquals(JsonPrimitive(40), provenance.metadata["total_parts"])
        assertEquals(JsonPrimitive(32), provenance.metadata["included_parts"])
        assertEquals(JsonPrimitive(false), provenance.metadata["lineage_complete"])
        assertTrue(provenance.metadata.toString().length < 16 * 1024)
    }

    private fun message(text: String, origin: OutputOrigin, invocation: String? = null) = MessageV2(
        content = text,
        platformType = "p",
        currentRunId = "run",
        ownershipFence = 7,
        timeline = listOf(AssistantTimelineItem(AssistantTimelineItemType.TEXT, text, outputLineage = OutputLineage(origin, invocation)))
    )
}
