package dev.chungjungsoo.gptmobile.data.agent.tool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageClutterTest {
    @Test fun articleSentencesAreReturnedUnchanged() {
        val text = "Orion Example died on Thursday, July 24, 2025.  He was 71.\nShare prices fell. Email was not returned."
        assertEquals(text, PageClutter.strip(text))
    }

    @Test fun shareBarsAndStockCaptionsAreRemovedButEventCaptionsStay() {
        val page = "Orion Example has died. Share Share Facebook Copy Link copied Print Email X LinkedIn Bluesky Flipboard Pinterest Reddit " +
            "1 of 6 | Orion Example waves at a 1998 event. (AP Photo/A. Person, File) Read More " +
            "2 of 6 | Mourners arrive for the funeral on Aug. 5, 2025. (AP Photo/B. Person) His family confirmed the death."
        val cleaned = PageClutter.strip(page)
        assertFalse(cleaned.contains("Facebook"))
        assertFalse(cleaned.contains("1998"))
        assertFalse(cleaned.contains("Read More"))
        assertTrue(cleaned.contains("Mourners arrive for the funeral on Aug. 5, 2025."))
        assertTrue(cleaned.startsWith("Orion Example has died."))
        assertTrue(cleaned.endsWith("His family confirmed the death."))
    }

    @Test fun readerHeadersAndMarkdownAddressesDoNotUseExcerptSpace() {
        val page = "Title: Orion Example dies\n\nURL Source: https://news.example.org/a\n\nMarkdown Content:\n![logo](https://news.example.org/logo.png)\nOrion Example [died](https://news.example.org/b) in Tampa."
        assertEquals("Orion Example died in Tampa.", PageClutter.strip(page))
    }

    @Test fun aPageOfOnlyFurnitureIsLeftForTheReaderToJudge() {
        val bar = "Share Facebook Twitter Email Print"
        assertEquals(bar, PageClutter.strip(bar))
    }
}
