package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InlineCitationTextTest {
    @Test fun resolvesLinkedNumbersMidSentenceWithoutInterceptingOrdinaryLinks() {
        val text = buildAnnotatedString {
            append("One. ")
            withLink(LinkAnnotation.Url("https://local.example/news")) { append("1") }
            append(" Two. ")
            withLink(LinkAnnotation.Url("https://apnews.com/a")) { append("2") }
            append(" See ")
            withLink(LinkAnnotation.Url("https://apnews.com/a")) { append("the full story") }
            withLink(LinkAnnotation.Url("https://user@host.example/page")) { append("9") }
            append(" [3]")
        }
        val result = numberedCitations(text)
        assertEquals(listOf(1, 2), result.map { it.number })
        assertEquals(listOf("local.example", "apnews.com"), result.map { it.source.host })
        assertEquals(listOf("1", "2"), result.map { text.text.substring(it.start, it.end) })
    }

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

        val trailing = buildAnnotatedString {
            append("Read ")
            withLink(LinkAnnotation.Url("https://apnews.com/article/closure")) { append("the full interview") }
        }
        assertNull(trailingInlineCitations(trailing))
        assertNull(trailingInlineCitations(contextual))
        assertNull(trailingInlineCitations(unknown))
    }

    @Test
    fun capsLogosAndCountsOnlyDistinctPublishersInOverflow() {
        fun source(host: String, path: String = "") = ChatSource("https://$host/$path", host, host)
        val badges = inlineCitationBadges(
            listOf(
                source("wusf.org", "first"),
                source("wusf.usf.edu", "second"),
                source("wwe.com"),
                source("apnews.com"),
                source("reddit.com", "one"),
                source("reddit.com", "two")
            )
        )

        assertEquals(listOf("wusf.org", "wwe.com", "apnews.com"), badges.publishers.map { it.host })
        assertEquals(1, badges.overflow)
        assertEquals(4, badges.count)
    }

    @Test
    fun groupsCommaSeparatedCitationsWithoutRemovingSentencePunctuation() {
        val text = buildAnnotatedString {
            append("The investigation closed. ")
            withLink(LinkAnnotation.Url("https://apnews.com/article/closure")) { append("AP") }
            append(", ")
            withLink(LinkAnnotation.Url("https://wusf.org/report")) { append("WUSF") }
            append(".")
        }
        val run = requireNotNull(trailingInlineCitations(text))

        assertEquals("The investigation closed.", text.text.substring(0, run.start))
        assertEquals(".", text.text.substring(run.end))
        assertEquals(listOf("apnews.com", "wusf.org"), run.sources.map { it.host })
    }

    @Test
    fun leavesAnUnsupportedLinkAndItsSeparatorInPlace() {
        val text = buildAnnotatedString {
            append("See ")
            withLink(LinkAnnotation.Url("https://example.org/report")) { append("the original report") }
            append("; ")
            withLink(LinkAnnotation.Url("https://apnews.com/article/closure")) { append("AP") }
        }
        val run = requireNotNull(trailingInlineCitations(text))

        assertEquals("See the original report;", text.text.substring(0, run.start))
        assertEquals(listOf("apnews.com"), run.sources.map { it.host })
    }
}
