package dev.chungjungsoo.gptmobile.ui.component

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtifactEditsTest {
    @Test fun sourceCannotTerminateItsOwnRevisionFence() {
        val draft = artifactRevisionDraft("<p>demo</p>\n~~~~")
        assertTrue(draft.contains("~~~~~html\n<p>demo</p>\n~~~~\n~~~~~"))
        assertTrue(draft.endsWith("Requested changes: "))
    }

    @Test fun revisionPreservesSvgAndChecksTheCompleteEnvelope() {
        val draft = artifactRevisionDraft("<svg/>", svg = true)
        assertTrue(draft.contains("~~~~svg"))
        assertTrue(draft.startsWith("Revise this SVG preview"))
        assertTrue(artifactDraftFits(draft))
        assertFalse(artifactDraftFits(artifactRevisionDraft("x".repeat(65_500))))
        assertFalse(artifactDraftFits(artifactRevisionDraft("~".repeat(24_000))))
    }

    @Test fun changedDraftSurvivesSavingOtherCards() {
        val history = ArtifactHistory()
        history.open("draft", "original").edit("in progress")
        repeat(10) {
            val other = history.open("saved$it", "original")
            other.edit("saved")
            other.save()
        }
        assertEquals("in progress", history.open("draft", "original").draft)
    }

    @Test fun sourceBlocksPreserveLargeDocumentsAndUnicode() {
        val source = "x".repeat(2047) + "🚀" + "y".repeat(150_000) + "\r\n" + "<p>test</p>\n".repeat(5000)
        val blocks = artifactSourceBlocks(source)
        assertEquals(source, blocks.joinToString(""))
        assertTrue(blocks.all { it.length in 1..2048 && it.count { c -> c == '\n' } <= 48 })
        assertTrue(blocks.none { it.last().isHighSurrogate() || it.first().isLowSurrogate() })
        assertTrue(artifactSourceBlocks("").isEmpty())
    }

    @Test fun historyRetainsOriginalAndLimitsDrafts() {
        val edits = ArtifactEdits("original")
        repeat(9) {
            edits.edit("draft $it")
            edits.save()
            assertFalse(edits.changed)
        }
        assertEquals(5, edits.last)
        edits.select(0)
        assertEquals("original", edits.draft)
        edits.select(1)
        assertEquals("draft 4", edits.draft)
        edits.edit("x".repeat(MAX_ARTIFACT_CHARS + 1))
        assertFalse(edits.changed)
    }

    @Test fun historyDoesNotCrossCardsOrChats() {
        val history = ArtifactHistory()
        history.open("one", "a").edit("b")
        assertEquals("b", history.open("one", "a").draft)
        assertEquals("a", history.open("two", "a").draft)
        assertEquals("c", history.open("one", "c").draft)
        assertEquals("a", ArtifactHistory().open("one", "a").draft)
        repeat(30) { history.open("untouched$it", "a") }
        assertEquals("b", history.open("one", "a").draft)
        repeat(6) { history.open("other$it", "a").edit("changed") }
        assertEquals("a", history.open("one", "a").draft)
    }

    @Test fun duplicateCanBeEditedWithoutChangingTheOriginal() {
        val edits = ArtifactEdits("original")
        edits.duplicate()
        assertEquals(1, edits.index)
        edits.edit("revised")
        edits.save()
        edits.select(0)
        assertEquals("original", edits.draft)
        edits.select(edits.last)
        assertEquals("revised", edits.draft)
        repeat(20) { edits.duplicate() }
        assertEquals(5, edits.last)
        edits.select(0)
        assertEquals("original", edits.draft)
    }

    @Test fun untrustedSourceCannotCloseTheFrameOrGrantPermissions() {
        val source = "\" ></iframe><script>bad()</script>&quot;"
        val html = wrapInSandboxHtml(source)
        assertTrue(html.contains("sandbox=\"\""))
        assertTrue(html.contains("script-src 'none'"))
        assertFalse(html.contains("<script>"))
        assertTrue(html.contains("&amp;quot;"))
        val active = wrapInSandboxHtml(source, true, true)
        assertTrue(active.contains("sandbox=\"allow-scripts\""))
        assertFalse(active.contains("allow-same-origin"))
        assertTrue(active.contains("color-scheme:dark"))
        listOf("connect", "frame", "object", "worker").forEach {
            assertTrue(active.contains("$it-src 'none'"))
        }
    }
}
