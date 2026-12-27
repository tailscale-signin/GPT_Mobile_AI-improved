package dev.chungjungsoo.gptmobile.presentation.ui.chat

import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LegacyImageProjectionTest {
    private val source = "<svg width='160' height='40'><text x='2' y='24'>A+B (2)</text></svg>"
    private val percent = source.replace("<", "%3C").replace(">", "%3E")
    private val link = "![Test card](data:image/svg+xml,$percent)"

    @Test fun legacyMarkupIsOnlyDecodedForACompleteSnapshotAndNeverPassedToMarkdownOrPlainText() {
        val answer = "Summary\n$link\n\n[Source](https://example.org)"
        val projected = LegacyImageProjection.prepare(answer, false, "test")
        assertEquals(source, projected.slots.getValue("test0").xml)
        assertEquals("Test card", projected.slots.getValue("test0").label)
        assertTrue(projected.text.startsWith("Summary"))
        assertTrue(projected.text.endsWith("[Source](https://example.org)"))
        assertFalse("data:image" in projected.text)
        assertFalse("%3C" in LegacyImageProjection.readable(answer, false))
        for (i in answer.indices) {
            val partial = answer.take(i)
            val live = LegacyImageProjection.prepare(partial, true, "test")
            assertTrue(live.slots.isEmpty())
            assertFalse("%3C" in live.text)
            assertFalse("%3C" in LegacyImageProjection.readable(partial, true))
        }
    }

    @Test fun boundedInputAndDeliberateCode() {
        val encoded = Base64.getEncoder().encodeToString(source.toByteArray())
        val uri = "data:image/svg+xml;charset=utf-8;base64,$encoded"
        assertEquals(source, LegacyImageProjection.prepare(uri, false, "t").slots.getValue("t0").xml)
        val raw = LegacyImageProjection.prepare("data:image/svg+xml,$percent after", false, "bare")
        assertEquals(source, raw.slots.values.single().xml)
        assertTrue(raw.text.endsWith(" after"))
        val code = "~~~markdown\n$link\n~~~\n`$link`"
        assertEquals(code, LegacyImageProjection.prepare(code, false, "t").text)
        assertEquals(code, LegacyImageProjection.readable(code, true))
        val huge = "![x](data:image/svg+xml," + "%41".repeat(18000) + ")\nAfter"
        assertEquals("Image preview unavailable.\nAfter", LegacyImageProjection.limit(huge))
        val invalid = listOf(link.dropLast(1), link.replace("A+B", "%xy"), uri + "%", uri.replace("utf-8", "utf-16"))
        for (raw in invalid) {
            val section = LegacyImageProjection.prepare(raw, false, "bad")
            assertNull(section.slots.values.single().xml)
            assertFalse("data:" in section.text)
        }
        val repeated = LegacyImageProjection.prepare("$link ".repeat(8), false, "t")
        assertEquals(4, repeated.slots.size)
        assertTrue(LegacyImageProjection.UNAVAILABLE in repeated.text)
        assertFalse("data:" in repeated.text)
    }
}
