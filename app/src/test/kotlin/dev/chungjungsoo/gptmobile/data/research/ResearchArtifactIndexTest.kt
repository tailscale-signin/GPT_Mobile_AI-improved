package dev.chungjungsoo.gptmobile.data.research

import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ResearchArtifactIndexTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun source(directory: File, run: String, updatedAt: Long = 100, chatId: Int = 3, title: String = "Saved research"): File =
        File(directory, digest(run.toByteArray()) + ".json").apply {
            writeText("""{"runId":"$run","chatId":$chatId,"turnId":"root","authority":"accepted-owner","snapshot":{"task":"$title","rootWorkId":"root","originatingUserMessageId":7,"complete":true,"updatedAt":$updatedAt,"sources":[{"bodyChunks":["missing-original-body.chunk"],"text":"PRIVATE_SOURCE_BODY"}]}}""")
        }

    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test fun seekPagesReachEveryOlderSessionWithTiedDatesAndKeepForeignChatsOut() {
        val directory = temporary.newFolder()
        (0..30).forEach { source(directory, "run-${it.toString().padStart(2, '0')}", 100 - it / 7L) }
        source(directory, "foreign", 1000, 4)
        val index = ResearchSessionIndex(directory)
        var cursor: ResearchArtifactCursor? = null
        val seen = mutableListOf<String>()
        do {
            val page = index.artifactPage(3, cursor, 4)
            assertTrue(page.entries.size <= 4)
            assertTrue(page.entries.all { it.chatId == 3 && it.taskMessageId == 7 })
            seen += page.entries.map { it.runId }
            cursor = page.next
        } while (cursor != null)
        assertEquals((0..30).map { "run-${it.toString().padStart(2, '0')}" }, seen)
        assertEquals(seen.size, seen.distinct().size)
    }

    @Test fun oldSidecarsRefreshMetadataWithoutDecodingBodiesOrChangingOriginalBytes() {
        val directory = temporary.newFolder()
        val original = source(directory, "run", title = "Evidence with unicode é")
        val bytes = original.readBytes()
        val sidecar = File(directory, original.nameWithoutExtension + ".sessionmeta")
        sidecar.writeText("""{"runId":"stale","chatId":4,"modified":${original.lastModified()},"bytes":${original.length()}}""")
        val row = ResearchSessionIndex(directory).artifactPage(3, null, 1).entries.single()
        assertEquals("run", row.runId)
        assertEquals("Evidence with unicode é", row.title)
        assertEquals(digest(bytes), row.sourceVersion)
        assertEquals(digest(bytes), digest(original.readBytes()))
        assertFalse(sidecar.readText().contains("PRIVATE_SOURCE_BODY"))
        assertFalse(File(directory, "missing-original-body.chunk").exists())
    }

    @Test fun openVerificationRejectsSameLengthAndTimestampContentReplacement() {
        val directory = temporary.newFolder()
        val original = source(directory, "run", title = "Old title")
        val index = ResearchSessionIndex(directory)
        val first = requireNotNull(index.metadata(original))
        val stamp = original.lastModified()
        val length = original.length()
        original.writeText(original.readText().replace("Old title", "New title").replace("\"chatId\":3", "\"chatId\":4"))
        assertEquals(length, original.length())
        assertTrue(original.setLastModified(stamp))
        val verified = requireNotNull(index.metadata(original, verifyContent = true))
        assertEquals(4, verified.chatId)
        assertEquals("New title", verified.title)
        assertNotEquals(first.sourceVersion, verified.sourceVersion)
        assertTrue(index.artifactPage(3, null, 2).entries.isEmpty())
    }

    @Test fun malformedSavedRecordIsPreservedAndCannotCreateAContinuation() {
        val directory = temporary.newFolder()
        val broken = File(directory, "broken.json").apply { writeText("{future-unreadable-record") }
        val bytes = broken.readBytes()
        val index = ResearchSessionIndex(directory)
        assertNull(index.metadata(broken))
        val page = index.artifactPage(3, null, 2)
        assertTrue(page.entries.isEmpty())
        assertNull(page.next)
        assertEquals(digest(bytes), digest(broken.readBytes()))
    }

    @Test fun nonzeroForeignSnapshotOwnerCannotEnterThePageOrOpenMetadata() {
        val directory = temporary.newFolder()
        val original = source(directory, "foreign-snapshot")
        original.writeText(original.readText().replace("\"rootWorkId\":\"root\"", "\"rootWorkId\":\"root\",\"taskChatId\":4"))
        val bytes = original.readBytes()
        val index = ResearchSessionIndex(directory)
        assertTrue(index.artifactPage(3, null, 4).entries.isEmpty())
        assertNull(index.metadata(original, verifyContent = true))
        assertEquals(digest(bytes), digest(original.readBytes()))
        val legacy = source(directory, "legacy")
        assertEquals(3, requireNotNull(index.metadata(legacy)).chatId)
        val matching = source(directory, "matching")
        matching.writeText(matching.readText().replace("\"rootWorkId\":\"root\"", "\"rootWorkId\":\"root\",\"taskChatId\":3"))
        assertEquals(3, requireNotNull(index.metadata(matching)).taskChatId)
    }

    @Test fun pageLimitsAreEnforcedAtTheMetadataOwner() {
        val index = ResearchSessionIndex(temporary.newFolder())
        for (limit in listOf(0, 25, Int.MAX_VALUE)) {
            var rejected = false
            try {
                index.artifactPage(3, null, limit)
            } catch (_: IllegalArgumentException) {
                rejected = true
            }
            assertTrue(rejected)
        }
    }
}
