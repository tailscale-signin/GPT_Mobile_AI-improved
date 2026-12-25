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

    @Test fun savedTasksDescribeTheirPauseInsteadOfAFailedRequest() {
        assertEquals("Waiting for your choice. Progress is saved, so pick an option to continue.", friendlyFailureMessage("GITHUB_CHOICE_PENDING: Review the saved fixture plan"))
        assertEquals("GitHub is limiting requests. Progress is saved. Continue in a few minutes.", friendlyFailureMessage("GITHUB_CIRCUIT_OPEN · retry_after_ms=90000 timeout"))
        assertEquals("The pull request changed during the check. Continue to refresh the affected results.", friendlyFailureMessage("GITHUB_PR_HEAD_CHANGED"))
        assertEquals("Some checks are still unfinished. Verified findings are saved. Continue to finish the rest.", friendlyFailureMessage("GITHUB_TASK_INCOMPLETE"))
        assertEquals("This task used all of its allowed steps. Progress is saved.", friendlyFailureMessage("TOOL_BUDGET_EXHAUSTED"))
    }

    @Test fun statusDigitsInsideIdentifiersAreNotServiceErrors() {
        val generic = "Unable to complete the request. Please try again."
        for (text in listOf("commit 9f401ab2", "receipt saved-403c55ab", "view 7e429d10", "blob a402", "page-401-2")) assertEquals(text, generic, friendlyFailureMessage(text))
        assertEquals("Check your AI service connection in Settings.", friendlyFailureMessage("HTTP 401"))
        assertEquals("Check your AI service connection in Settings.", friendlyFailureMessage("status=403, forbidden"))
        assertEquals("Check your AI service allowance in Settings.", friendlyFailureMessage("(402)"))
        assertEquals("The AI service is busy. Please try again later.", friendlyFailureMessage("HTTP 429: slow down"))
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
