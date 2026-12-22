package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class FriendlyFailurePresentationTest {
    @Test fun commonFailuresHaveSafeMessages() {
        assertEquals("No internet connection. Check your connection and try again.", friendlyFailureMessage("UnknownHostException private.host"))
        assertEquals("The request took too long. Please try again.", friendlyFailureMessage("timeout at https://private.example"))
        assertFalse(friendlyFailureMessage("WORKLOAD_BLOCKED: internal token").contains("WORKLOAD"))
    }

    @Test fun legacyFailuresPreservePartialAnswers() {
        assertEquals("Useful answer\n\nUnable to complete the request. Please try again.", friendlyLegacyResponse("Useful answer\n\n[Response stopped: WORKLOAD_BLOCKED]"))
        assertEquals("Unable to complete the request. Please try again.", friendlyLegacyResponse("Error: WORKLOAD_BLOCKED"))
    }

    @Test fun diagnosticTextIsOnlyVisibleInDebug() {
        val item = AssistantTimelineItem(AssistantTimelineItemType.TEXT, "WORKLOAD_BLOCKED: private", outputLineage = OutputLineage(origin = OutputOrigin.SYSTEM_ERROR))
        assertEquals("Unable to complete the request. Please try again.", assistantTextForDisplay(item, false))
        assertEquals(item.content, assistantTextForDisplay(item, true))
        val progress = item.copy(outputLineage = OutputLineage(origin = OutputOrigin.PROGRESS_NOTICE))
        assertEquals("", assistantTextForDisplay(progress, false))
        val authored = item.copy(content = "Error: is a word", outputLineage = OutputLineage(origin = OutputOrigin.MODEL_TEXT))
        assertEquals(authored.content, assistantTextForDisplay(authored, false))
    }
}
