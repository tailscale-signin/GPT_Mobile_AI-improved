package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InlineCitationTextTest {
    @Test
    fun groupsTrailingPublisherLinksInReadingOrder() {
        val text = buildAnnotatedString {
            append("The investigation closed. ")
            withLink(LinkAnnotation.Url("https://apnews.com/article/closure")) { append("AP") }
            append(" ")
            withLink(LinkAnnotation.Url("https://www.wusf.org/report")) { append("WUSF") }
        }

        val citations = requireNotNull(trailingInlineCitations(text))

        assertEquals("The investigation closed.", text.text.substring(0, citations.start))
        assertEquals(listOf("apnews.com", "wusf.org"), citations.sources.map { it.host })
        assertEquals(text.length, citations.end)
    }

    @Test
    fun preservesContextualAndUnknownLinks() {
        val contextual = buildAnnotatedString {
            append("Read ")
            withLink(LinkAnnotation.Url("https://apnews.com/article/closure")) { append("the AP report") }
            append(" for details.")
        }
        val unknown = buildAnnotatedString {
            append("Read more. ")
            withLink(LinkAnnotation.Url("https://example.org/report")) { append("Report") }
        }

        assertNull(trailingInlineCitations(contextual))
        assertNull(trailingInlineCitations(unknown))
    }
}
