package dev.chungjungsoo.gptmobile.data.workspace

import dev.chungjungsoo.gptmobile.data.research.ResearchArtifactCursor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskArtifactPagingTest {
    private fun record(index: Int) = WorkspaceArtifactRecordRow("r-$index", "evidence", "Saved reference", 3, null, null, 1000, 1, null, 4)
    private fun message(index: Int) = WorkspaceArtifactMessageRow(index, 3, index, null, 0, -1, 1000, 0, "[]", 2, true, null)

    @Test fun continuationUsesLastConsumedRowAndNeverSkipsTheLookahead() {
        val records = (0..TaskArtifactPaging.RECORD_PAGE).map(::record)
        val messages = (1..TaskArtifactPaging.MESSAGE_PAGE + 1).map(::message)
        val next = requireNotNull(TaskArtifactPaging.next(TaskArtifactPageCursor(), records, messages, ResearchArtifactCursor(100, "run")))
        assertEquals("r-${TaskArtifactPaging.RECORD_PAGE - 1}", next.records?.id)
        assertEquals(TaskArtifactPaging.MESSAGE_PAGE, next.messages?.messageId)
        assertEquals(ResearchArtifactCursor(100, "run"), next.research)
        assertFalse(next.recordsFinished)
        assertFalse(next.messagesFinished)
        assertFalse(next.researchFinished)
    }

    @Test fun exhaustedOwnersStayFinishedWhileOtherOwnersHaveOlderPages() {
        val current = TaskArtifactPageCursor(recordsFinished = true, researchFinished = true)
        val next = requireNotNull(TaskArtifactPaging.next(current, emptyList(), (1..TaskArtifactPaging.MESSAGE_PAGE + 1).map(::message), null))
        assertTrue(next.recordsFinished)
        assertTrue(next.researchFinished)
        assertFalse(next.messagesFinished)
        assertNull(TaskArtifactPaging.next(next, emptyList(), listOf(message(6)), null))
    }

    @Test fun exactBoundaryHasNoInventedContinuationAndInvalidOverfetchIsRejected() {
        assertNull(TaskArtifactPaging.next(TaskArtifactPageCursor(), (1..TaskArtifactPaging.RECORD_PAGE).map(::record), (1..TaskArtifactPaging.MESSAGE_PAGE).map(::message), null))
        var rejected = false
        try {
            TaskArtifactPaging.next(TaskArtifactPageCursor(), (0..TaskArtifactPaging.RECORD_PAGE + 1).map(::record), emptyList(), null)
        } catch (_: IllegalArgumentException) {
            rejected = true
        }
        assertTrue(rejected)
    }

    @Test fun everySelectedReferenceFitsTheCatalogEvenWithMaximumAttachmentFanout() {
        val attachments = (1..64).joinToString(prefix = "[", postfix = "]") { "{\"displayName\":\"file-$it\"}" }
        val records = (1..TaskArtifactPaging.RECORD_PAGE).map(::record)
        val messages = (1..TaskArtifactPaging.MESSAGE_PAGE).map { message(it).copy(attachmentsJson = attachments, attachmentsLength = attachments.length.toLong()) }
        val research = (1..TaskArtifactPaging.RESEARCH_PAGE).map {
            WorkspaceResearchArtifactRow("research:$it", "Saved research", "Research findings", 3, 100 + it, "run-$it", "root-$it", "a".repeat(64), "b".repeat(64), 1000)
        }
        val catalog = TaskArtifactWorkspace.project(3, records, messages, research, research.mapNotNull { it.taskMessageId }.toSet())
        assertEquals(TaskArtifactPaging.RECORD_PAGE + TaskArtifactPaging.MESSAGE_PAGE * 65 + TaskArtifactPaging.RESEARCH_PAGE, catalog.references.size)
        assertTrue(catalog.complete)
        assertTrue(catalog.references.size <= TaskArtifactWorkspace.REFERENCE_LIMIT)
    }

    @Test fun historicalResearchTaskDoesNotDependOnTheCurrentMessagePage() {
        val research = WorkspaceResearchArtifactRow("research:old", "Older findings", "Research findings", 3, 2, "old-run", "root", "a".repeat(64), "b".repeat(64), 1)
        assertTrue(TaskArtifactWorkspace.project(3, emptyList(), listOf(message(100)), listOf(research)).references.none { it.owner == TaskArtifactOwner.RESEARCH })
        val catalog = TaskArtifactWorkspace.project(3, emptyList(), listOf(message(100)), listOf(research), setOf(2))
        assertEquals(2, catalog.references.single { it.owner == TaskArtifactOwner.RESEARCH }.taskMessageId)
    }
}
