package dev.chungjungsoo.gptmobile.data.workspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskArtifactWorkspaceTest {
    private val record = WorkspaceArtifactRecordRow("saved-check", "github_checks", "Approved test results", 3, "run", 10, 1000, 2, 7, 400)
    private val message = WorkspaceArtifactMessageRow(11, 3, 10, "run", 7, -1, 1, 0, "[]", 2, true, "COMPLETED")
    private val research = WorkspaceResearchArtifactRow("research-source:run:S1", "Source title", "Research source", 3, 10, "run", "root", "a".repeat(64), "b".repeat(64), 1100)

    @Test fun allArtifactKindsRetainOneOriginalTaskAndDistinctContentOwners() {
        val attached = message.copy(attachmentsJson = """[{"displayName":"table.csv","mimeType":"text/csv","sizeBytes":27}]""", attachmentsLength = 70)
        val catalog = TaskArtifactWorkspace.project(3, listOf(record), listOf(attached), listOf(research))
        assertEquals(setOf("Check results", "Response", "File", "Research source"), catalog.references.map { it.kind }.toSet())
        assertTrue(catalog.references.all { it.chatId == 3 && it.taskMessageId == 10 })
        assertEquals(4, catalog.references.map { it.id }.distinct().size)
        assertEquals(setOf(TaskArtifactOwner.WORKSPACE_RECORD, TaskArtifactOwner.MESSAGE, TaskArtifactOwner.RESEARCH), catalog.references.map { it.owner }.toSet())
        assertTrue(catalog.complete)
    }

    @Test fun crossConversationAndUnboundRunRowsNeverEnterTheTaskCatalog() {
        val catalog = TaskArtifactWorkspace.project(
            3,
            listOf(record.copy(chatId = 4), record.copy(taskMessageId = null)),
            listOf(message.copy(chatId = 4)),
            listOf(research.copy(chatId = 4))
        )
        assertTrue(catalog.references.isEmpty())
        assertNull(TaskArtifactWorkspace.record(3, record.copy(kind = "memory_benchmark")))
        assertNull(TaskArtifactWorkspace.record(3, record.copy(runFence = null)))
    }

    @Test fun changedRecordVersionOwnerOrTaskCannotOpenFromAnOlderListing() {
        val original = requireNotNull(TaskArtifactWorkspace.record(3, record))
        assertTrue(TaskArtifactWorkspace.unchanged(original, TaskArtifactWorkspace.record(3, record), 3))
        for (changed in listOf(
            record.copy(version = 3),
            record.copy(runFence = 8),
            record.copy(runId = "different"),
            record.copy(taskMessageId = 12),
            record.copy(updatedAt = 1001),
            record.copy(payloadLength = 401)
        )) {
            assertFalse(TaskArtifactWorkspace.unchanged(original, TaskArtifactWorkspace.record(3, changed), 3))
        }
        assertFalse(TaskArtifactWorkspace.unchanged(original, original, 4))
        assertFalse(TaskArtifactWorkspace.unchanged(original, null, 3))
    }

    @Test fun attachmentCatalogContainsNoPrivatePathsExtractedTextOrProviderIdentifiers() {
        val json = """[{"displayName":"report.pdf","mimeType":"application/pdf","sizeBytes":99,"localFilePath":"/private/secret.pdf","preparedFilePath":"/private/prepared.pdf","extractedText":"PRIVATE_BODY","providerRefs":[{"remoteId":"SECRET_REMOTE_ID"}]}]"""
        val rows = TaskArtifactWorkspace.message(3, message.copy(attachmentsJson = json, attachmentsLength = json.length.toLong()))
        val visible = rows.toString()
        assertTrue(visible.contains("report.pdf"))
        assertFalse(visible.contains("/private/"))
        assertFalse(visible.contains("PRIVATE_BODY"))
        assertFalse(visible.contains("SECRET_REMOTE_ID"))
    }

    @Test fun selectedResponseRevisionAndReplacementRunInvalidateTheOldReference() {
        val original = TaskArtifactWorkspace.message(3, message).single()
        for (changed in listOf(message.copy(revisionIndex = 0), message.copy(runId = "new-run"), message.copy(ownerFence = 8))) {
            assertFalse(TaskArtifactWorkspace.unchanged(original, TaskArtifactWorkspace.message(3, changed).single(), 3))
        }
    }

    @Test fun sourceAuthorityVersionAndTaskMustStillMatch() {
        val original = requireNotNull(TaskArtifactWorkspace.research(3, research, setOf(10)))
        assertNull(TaskArtifactWorkspace.research(3, research, setOf(12)))
        assertNull(TaskArtifactWorkspace.research(3, research.copy(authorityDigest = "unverified"), setOf(10)))
        for (changed in listOf(research.copy(authorityDigest = "c".repeat(64)), research.copy(sourceVersion = "d".repeat(64)), research.copy(rootWorkId = "different-root"))) {
            assertFalse(TaskArtifactWorkspace.unchanged(original, TaskArtifactWorkspace.research(3, changed, setOf(10)), 3))
        }
        val unrelated = requireNotNull(TaskArtifactWorkspace.research(3, research.copy(runId = "other-run"), setOf(10)))
        assertNotEquals(original.id, unrelated.id)
    }

    @Test fun unassignedConversationReferencesRemainUnassigned() {
        val unassigned = record.copy(runId = null, taskMessageId = null, runFence = null, kind = "evidence")
        val catalog = TaskArtifactWorkspace.project(3, listOf(unassigned), emptyList(), emptyList())
        assertNull(catalog.references.single().taskMessageId)
        assertNull(catalog.references.single().runId)
    }

    @Test fun oversizedAttachmentMetadataRetainsAnHonestOriginalMessageReference() {
        val oversized = message.copy(attachmentsJson = "[" + "x".repeat(32768), attachmentsLength = 90000)
        val catalog = TaskArtifactWorkspace.project(3, emptyList(), listOf(oversized), emptyList())
        assertFalse(catalog.complete)
        assertEquals("11", catalog.references.single { it.kind == "Files" }.locator)
        assertFalse(catalog.references.single { it.kind == "Files" }.metadataComplete)
    }

    @Test fun boundedPageDoesNotClaimCompleteHistoryOrCreateNewContent() {
        val records = (0..TaskArtifactWorkspace.RECORD_LIMIT).map { record.copy(id = "record-$it", updatedAt = it.toLong()) }
        val catalog = TaskArtifactWorkspace.project(3, records, emptyList(), emptyList())
        assertFalse(catalog.complete)
        assertEquals(TaskArtifactWorkspace.RECORD_LIMIT, catalog.references.size)
        assertTrue(catalog.references.all { it.owner == TaskArtifactOwner.WORKSPACE_RECORD })
        val sourceLimited = TaskArtifactWorkspace.project(3, listOf(record), emptyList(), listOf(research.copy(metadataComplete = false)))
        assertFalse(sourceLimited.complete)
    }
}
